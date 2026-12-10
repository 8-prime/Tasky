//! A small hand-written OpenRouter client: chat completions with an image and a JSON schema,
//! the key check and the model list. No redirects, capped response sizes, and the provider's
//! answers are never passed on to Tasky's clients (only logged, without the key).

use std::time::Duration;

use reqwest::{
    StatusCode,
    header::{AUTHORIZATION, CONTENT_TYPE},
    redirect,
};
use serde::{Deserialize, Serialize};
use serde_json::value::RawValue;

use super::prompt::{PROMPT, SCHEMA};

/// Time for one chat completion (reading a receipt), including the answer.
pub const COMPLETION_TIMEOUT: Duration = Duration::from_secs(90);
/// Time for the key check and the model list.
const SHORT_TIMEOUT: Duration = Duration::from_secs(20);
/// Largest chat completion answer read (they are a few KB; reasoning makes them longer).
const MAX_COMPLETION_BYTES: usize = 2 * 1024 * 1024;
/// Largest model list read (a few MB for all of OpenRouter's models).
const MAX_MODELS_BYTES: usize = 32 * 1024 * 1024;
const MAX_KEY_BYTES: usize = 64 * 1024;
/// Wait before the one retry after a temporary failure.
const RETRY_DELAY: Duration = Duration::from_secs(1);
/// `max_tokens` of the request: room for reasoning models' thinking plus a long receipt.
const MAX_TOKENS: u32 = 16_000;

/// What went wrong talking to OpenRouter. The `String`s are details for the log only.
#[derive(Debug, Clone, PartialEq)]
pub enum ProviderError {
    /// 401: the key is wrong, disabled or deleted.
    KeyInvalid,
    /// 402: no credits left (or the key's credit limit is reached).
    CreditsExhausted,
    /// 404 / unknown model ID / no provider serves the model with our requirements.
    ModelUnavailable(String),
    /// 429, 5xx, timeouts, connection failures and anything unexpected.
    Unavailable(String),
    /// The answer has no usable content.
    Unreadable(String),
}

impl ProviderError {
    /// Worth one retry: rate limits, server errors, timeouts and connection problems.
    fn is_temporary(&self) -> bool {
        matches!(self, ProviderError::Unavailable(_))
    }
}

/// A model from OpenRouter's `GET /models`, with the fields Tasky looks at.
#[derive(Debug, Clone, Default, Deserialize)]
pub struct Model {
    pub id: String,
    #[serde(default)]
    pub name: String,
    #[serde(default)]
    pub pricing: Pricing,
    #[serde(default)]
    pub architecture: Architecture,
    #[serde(default)]
    pub supported_parameters: Vec<String>,
}

/// Prices in US dollars per token, as decimal strings.
#[derive(Debug, Clone, Default, Deserialize)]
pub struct Pricing {
    #[serde(default)]
    pub prompt: Option<String>,
    #[serde(default)]
    pub completion: Option<String>,
}

#[derive(Debug, Clone, Default, Deserialize)]
pub struct Architecture {
    #[serde(default)]
    pub input_modalities: Vec<String>,
}

impl Model {
    /// Can read receipts the way Tasky asks: takes images, supports structured outputs, and
    /// isn't a `:free` variant (whose providers may keep the photos).
    pub fn suitable(&self) -> bool {
        self.architecture
            .input_modalities
            .iter()
            .any(|m| m == "image")
            && self
                .supported_parameters
                .iter()
                .any(|p| p == "structured_outputs")
            && !self.id.ends_with(":free")
    }

    /// Estimated cost of one receipt (≈ 2,000 prompt + 1,500 completion tokens) in USD.
    pub fn cost_per_receipt_usd(&self) -> Option<f64> {
        let price = |p: &Option<String>| {
            p.as_deref()?
                .trim()
                .parse::<f64>()
                .ok()
                .filter(|v| v.is_finite() && *v >= 0.0)
        };
        Some(2000.0 * price(&self.pricing.prompt)? + 1500.0 * price(&self.pricing.completion)?)
    }
}

#[derive(Deserialize)]
struct ModelList {
    data: Vec<Model>,
}

#[derive(Serialize)]
struct CompletionRequest<'a> {
    model: &'a str,
    #[serde(skip_serializing_if = "Option::is_none")]
    models: Option<[&'a str; 2]>,
    messages: [Message<'a>; 1],
    response_format: ResponseFormat<'a>,
    provider: ProviderPreferences,
    max_tokens: u32,
}

#[derive(Serialize)]
struct Message<'a> {
    role: &'static str,
    content: [Content<'a>; 2],
}

#[derive(Serialize)]
#[serde(tag = "type", rename_all = "snake_case")]
enum Content<'a> {
    ImageUrl { image_url: ImageUrl },
    Text { text: &'a str },
}

#[derive(Serialize)]
struct ImageUrl {
    url: String,
}

#[derive(Serialize)]
struct ResponseFormat<'a> {
    r#type: &'static str,
    json_schema: JsonSchema<'a>,
}

#[derive(Serialize)]
struct JsonSchema<'a> {
    name: &'static str,
    strict: bool,
    schema: &'a RawValue,
}

#[derive(Serialize)]
struct ProviderPreferences {
    /// Only providers that honour every parameter (here: the JSON schema).
    require_parameters: bool,
    /// Only providers that don't store or train on the photos.
    data_collection: &'static str,
}

#[derive(Deserialize)]
struct CompletionResponse {
    #[serde(default)]
    choices: Vec<Choice>,
    #[serde(default)]
    model: Option<String>,
    #[serde(default)]
    error: Option<ErrorObject>,
}

#[derive(Deserialize)]
struct Choice {
    #[serde(default)]
    message: Option<ChoiceMessage>,
    #[serde(default)]
    finish_reason: Option<String>,
}

#[derive(Deserialize)]
struct ChoiceMessage {
    #[serde(default)]
    content: Option<String>,
}

/// `{"error": {"code": 402, "message": "…"}}`, OpenRouter's error body (also sent with 200
/// when a provider fails mid-way).
#[derive(Deserialize)]
struct ErrorBody {
    error: ErrorObject,
}

#[derive(Deserialize)]
struct ErrorObject {
    #[serde(default)]
    code: Option<serde_json::Value>,
    #[serde(default)]
    message: Option<String>,
}

/// A successful completion: the model's answer and which model gave it.
#[derive(Debug)]
pub struct Completion {
    pub content: String,
    pub model: Option<String>,
}

pub struct OpenRouter {
    http: reqwest::Client,
    base: String,
}

impl OpenRouter {
    /// `base` is the API root, e.g. `https://openrouter.ai/api/v1`.
    pub fn new(base: &str) -> anyhow::Result<Self> {
        let http = reqwest::Client::builder()
            .redirect(redirect::Policy::none())
            .user_agent(concat!("Tasky/", env!("CARGO_PKG_VERSION")))
            .connect_timeout(Duration::from_secs(10))
            .build()?;
        Ok(OpenRouter {
            http,
            base: base.trim_end_matches('/').to_owned(),
        })
    }

    /// `GET /key`: fails with [`ProviderError::KeyInvalid`] unless OpenRouter knows the key.
    pub async fn check_key(&self, api_key: &str) -> Result<(), ProviderError> {
        let req = self
            .http
            .get(format!("{}/key", self.base))
            .header(AUTHORIZATION, format!("Bearer {api_key}"))
            .timeout(SHORT_TIMEOUT);
        let (status, body) = send(req, MAX_KEY_BYTES, api_key).await?;
        if !status.is_success() {
            return Err(status_error(status, &body, api_key));
        }
        Ok(())
    }

    /// `GET /models`: every model OpenRouter offers.
    pub async fn models(&self) -> Result<Vec<Model>, ProviderError> {
        let req = self
            .http
            .get(format!("{}/models", self.base))
            .timeout(SHORT_TIMEOUT);
        let (status, body) = send(req, MAX_MODELS_BYTES, "").await?;
        if !status.is_success() {
            return Err(status_error(status, &body, ""));
        }
        serde_json::from_slice::<ModelList>(&body)
            .map(|l| l.data)
            .map_err(|e| ProviderError::Unavailable(format!("unexpected model list: {e}")))
    }

    /// Reads a receipt photo (JPEG). Retries once after a temporary failure. Returns the
    /// model's answer, which should be JSON matching [`SCHEMA`].
    pub async fn read_receipt(
        &self,
        api_key: &str,
        model: &str,
        fallback_model: Option<&str>,
        jpeg: &[u8],
    ) -> Result<Completion, ProviderError> {
        use base64::Engine as _;
        let schema: &RawValue = serde_json::from_str(SCHEMA).expect("SCHEMA is valid JSON");
        let image = format!(
            "data:image/jpeg;base64,{}",
            base64::engine::general_purpose::STANDARD.encode(jpeg)
        );
        let request = CompletionRequest {
            model,
            models: fallback_model.map(|f| [model, f]),
            messages: [Message {
                role: "user",
                content: [
                    Content::ImageUrl {
                        image_url: ImageUrl { url: image },
                    },
                    Content::Text { text: PROMPT },
                ],
            }],
            response_format: ResponseFormat {
                r#type: "json_schema",
                json_schema: JsonSchema {
                    name: "receipt",
                    strict: true,
                    schema,
                },
            },
            provider: ProviderPreferences {
                require_parameters: true,
                data_collection: "deny",
            },
            max_tokens: MAX_TOKENS,
        };
        let body = serde_json::to_vec(&request).expect("request serializes");

        match self.complete(api_key, &body).await {
            Err(e) if e.is_temporary() => {
                tracing::info!(error = ?e, "OpenRouter failed, retrying once");
                tokio::time::sleep(RETRY_DELAY).await;
                self.complete(api_key, &body).await
            }
            other => other,
        }
    }

    async fn complete(&self, api_key: &str, body: &[u8]) -> Result<Completion, ProviderError> {
        let req = self
            .http
            .post(format!("{}/chat/completions", self.base))
            .header(AUTHORIZATION, format!("Bearer {api_key}"))
            .header(CONTENT_TYPE, "application/json")
            // OpenRouter's app attribution (shown in the key owner's activity log).
            .header("X-Title", "Tasky")
            .timeout(COMPLETION_TIMEOUT)
            .body(body.to_vec());
        let (status, body) = send(req, MAX_COMPLETION_BYTES, api_key).await?;
        if !status.is_success() {
            return Err(status_error(status, &body, api_key));
        }
        let res: CompletionResponse = serde_json::from_slice(&body)
            .map_err(|e| ProviderError::Unavailable(format!("unexpected answer: {e}")))?;
        if let Some(error) = res.error {
            let code = error
                .code
                .as_ref()
                .and_then(|c| c.as_u64().or_else(|| c.as_str()?.parse().ok()))
                .and_then(|c| u16::try_from(c).ok())
                .and_then(|c| StatusCode::from_u16(c).ok())
                .unwrap_or(StatusCode::BAD_GATEWAY);
            return Err(classify(
                code,
                &redact(error.message.as_deref().unwrap_or(""), api_key),
            ));
        }
        let choice = res
            .choices
            .into_iter()
            .next()
            .ok_or_else(|| ProviderError::Unreadable("no choices".into()))?;
        let content = choice
            .message
            .and_then(|m| m.content)
            .filter(|c| !c.trim().is_empty())
            .ok_or_else(|| {
                ProviderError::Unreadable(format!(
                    "no content (finish reason {:?})",
                    choice.finish_reason
                ))
            })?;
        Ok(Completion {
            content,
            model: res.model,
        })
    }
}

/// Sends the request and reads at most `max_bytes` of the answer.
async fn send(
    req: reqwest::RequestBuilder,
    max_bytes: usize,
    api_key: &str,
) -> Result<(StatusCode, Vec<u8>), ProviderError> {
    let failed = |what: &str, e: reqwest::Error| {
        let kind = if e.is_timeout() {
            "timed out"
        } else if e.is_connect() {
            "connection failed"
        } else {
            "failed"
        };
        // reqwest errors carry the URL, never headers; redact anyway to be sure.
        ProviderError::Unavailable(redact(&format!("{what} {kind}: {e}"), api_key))
    };
    let mut res = req.send().await.map_err(|e| failed("request", e))?;
    let status = res.status();
    if res.content_length().is_some_and(|n| n > max_bytes as u64) {
        return Err(ProviderError::Unavailable("answer too large".into()));
    }
    let mut body = Vec::new();
    while let Some(chunk) = res.chunk().await.map_err(|e| failed("reading", e))? {
        if body.len() + chunk.len() > max_bytes {
            return Err(ProviderError::Unavailable("answer too large".into()));
        }
        body.extend_from_slice(&chunk);
    }
    Ok((status, body))
}

/// An error status → [`ProviderError`], with OpenRouter's message (redacted) for the log.
fn status_error(status: StatusCode, body: &[u8], api_key: &str) -> ProviderError {
    let message = serde_json::from_slice::<ErrorBody>(body)
        .ok()
        .and_then(|b| b.error.message)
        .unwrap_or_default();
    classify(status, &redact(&message, api_key))
}

fn classify(status: StatusCode, message: &str) -> ProviderError {
    let detail = format!("HTTP {}: {}", status.as_u16(), truncate(message, 300));
    match status.as_u16() {
        401 => ProviderError::KeyInvalid,
        402 => ProviderError::CreditsExhausted,
        404 => ProviderError::ModelUnavailable(detail),
        // "x is not a valid model ID"
        400 if message.to_ascii_lowercase().contains("model") => {
            ProviderError::ModelUnavailable(detail)
        }
        _ => ProviderError::Unavailable(detail),
    }
}

/// Removes the key from text that might end up in the log.
fn redact(text: &str, api_key: &str) -> String {
    if api_key.is_empty() {
        text.to_owned()
    } else {
        text.replace(api_key, "[key]")
    }
}

fn truncate(s: &str, max_chars: usize) -> String {
    s.chars().take(max_chars).collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn classifies_errors() {
        assert_eq!(
            classify(StatusCode::UNAUTHORIZED, ""),
            ProviderError::KeyInvalid
        );
        assert_eq!(
            classify(StatusCode::PAYMENT_REQUIRED, ""),
            ProviderError::CreditsExhausted
        );
        assert!(matches!(
            classify(StatusCode::NOT_FOUND, "No endpoints found"),
            ProviderError::ModelUnavailable(_)
        ));
        assert!(matches!(
            classify(StatusCode::BAD_REQUEST, "foo/bar is not a valid model ID"),
            ProviderError::ModelUnavailable(_)
        ));
        assert!(classify(StatusCode::TOO_MANY_REQUESTS, "").is_temporary());
        assert!(classify(StatusCode::BAD_GATEWAY, "").is_temporary());
    }

    #[test]
    fn estimates_cost_and_suitability() {
        let model: Model = serde_json::from_value(serde_json::json!({
            "id": "anthropic/claude-haiku-5.5", "name": "Claude Haiku 5.5",
            "pricing": {"prompt": "0.000001", "completion": "0.000005"},
            "architecture": {"input_modalities": ["text", "image"]},
            "supported_parameters": ["max_tokens", "structured_outputs"]
        }))
        .unwrap();
        assert!(model.suitable());
        assert!((model.cost_per_receipt_usd().unwrap() - 0.0095).abs() < 1e-12);

        let free = Model {
            id: "x/y:free".into(),
            ..model.clone()
        };
        assert!(!free.suitable());
        let text_only = Model {
            architecture: Architecture::default(),
            ..model
        };
        assert!(!text_only.suitable());
    }

    #[test]
    fn request_body_has_the_eval_shape() {
        let schema: &RawValue = serde_json::from_str(SCHEMA).unwrap();
        let request = CompletionRequest {
            model: "a/b",
            models: Some(["a/b", "c/d"]),
            messages: [Message {
                role: "user",
                content: [
                    Content::ImageUrl {
                        image_url: ImageUrl {
                            url: "data:image/jpeg;base64,AA==".into(),
                        },
                    },
                    Content::Text { text: PROMPT },
                ],
            }],
            response_format: ResponseFormat {
                r#type: "json_schema",
                json_schema: JsonSchema {
                    name: "receipt",
                    strict: true,
                    schema,
                },
            },
            provider: ProviderPreferences {
                require_parameters: true,
                data_collection: "deny",
            },
            max_tokens: MAX_TOKENS,
        };
        let json = serde_json::to_string(&request).unwrap();
        // The schema goes out byte for byte.
        assert!(json.contains(&format!("\"schema\":{SCHEMA}")));
        let v: serde_json::Value = serde_json::from_str(&json).unwrap();
        assert_eq!(v["messages"][0]["content"][0]["type"], "image_url");
        assert_eq!(
            v["messages"][0]["content"][0]["image_url"]["url"],
            "data:image/jpeg;base64,AA=="
        );
        assert_eq!(v["messages"][0]["content"][1]["type"], "text");
        assert_eq!(v["messages"][0]["content"][1]["text"], PROMPT);
        assert_eq!(v["response_format"]["type"], "json_schema");
        assert_eq!(v["response_format"]["json_schema"]["strict"], true);
        assert_eq!(v["provider"]["data_collection"], "deny");
        assert_eq!(v["provider"]["require_parameters"], true);
        assert_eq!(v["max_tokens"], 16000);
        assert_eq!(v["models"], serde_json::json!(["a/b", "c/d"]));
    }
}
