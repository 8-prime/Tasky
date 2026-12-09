//! Receipt scanning against a local stand-in for OpenRouter (no network). The stand-in
//! replays saved OpenRouter answers from `tests/fixtures/receipts/responses/` (their `raw`
//! field) and the error bodies OpenRouter sends.

mod common;

use std::{
    collections::VecDeque,
    sync::{Arc, Mutex},
    time::Duration,
};

use axum::{
    Json, Router,
    extract::State,
    http::{HeaderMap, StatusCode as AxumStatus},
    response::IntoResponse,
    routing::{get, post},
};
use common::*;
use reqwest::StatusCode;
use serde_json::{Value, json};
use tasky_api::*;
use tokio::sync::Notify;

const KEY: &str = "sk-or-test-key-for-tasky-tests-one";
const OTHER_KEY: &str = "sk-or-test-key-for-tasky-tests-two";
const HAIKU: &str = "anthropic/claude-haiku-5.5";
const GEMINI: &str = "google/gemini-3.5-flash-lite";
const QWEN: &str = "qwen/qwen4-35b-a3b";
const SAMPLE: &[u8] = include_bytes!("fixtures/receipts/rewe-bremen.jpg");
/// Text the stand-in puts in its error bodies; must never reach Tasky's clients.
const PROVIDER_DETAIL: &str = "upstream-detail-7f3a";

fn fixture(name: &str) -> String {
    let path = format!(
        "{}/tests/fixtures/receipts/responses/{name}.json",
        env!("CARGO_MANIFEST_DIR")
    );
    let saved: Value = serde_json::from_str(&std::fs::read_to_string(path).unwrap()).unwrap();
    saved["raw"].to_string()
}

fn error_body(code: u16, message: &str) -> String {
    json!({"error": {"code": code, "message": format!("{message} ({PROVIDER_DETAIL})")}})
        .to_string()
}

/// A chat completion answer with the given content.
fn answer(content: &str) -> String {
    json!({
        "id": "gen-1", "object": "chat.completion", "model": HAIKU,
        "choices": [{"index": 0, "finish_reason": "stop", "message": {"role": "assistant", "content": content}}]
    })
    .to_string()
}

#[derive(Default)]
struct StubState {
    /// Answers to the next chat completions, in order. Empty: 500.
    answers: Mutex<VecDeque<(u16, String)>>,
    /// Chat completion requests received: (Authorization header, body).
    requests: Mutex<Vec<(String, Value)>>,
    /// When set, chat completions wait for it before answering.
    gate: Mutex<Option<Arc<Notify>>>,
    received: Notify,
}

struct Stub {
    base: String,
    state: Arc<StubState>,
}

impl Stub {
    async fn start() -> Self {
        let state = Arc::new(StubState::default());
        let app = Router::new()
            .route("/api/v1/key", get(stub_key))
            .route("/api/v1/models", get(stub_models))
            .route("/api/v1/chat/completions", post(stub_completion))
            .layer(axum::extract::DefaultBodyLimit::disable())
            .with_state(state.clone());
        let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr = listener.local_addr().unwrap();
        tokio::spawn(async move { axum::serve(listener, app).await.unwrap() });
        Stub {
            base: format!("http://{addr}/api/v1"),
            state,
        }
    }

    fn queue(&self, status: u16, body: String) {
        self.state.answers.lock().unwrap().push_back((status, body));
    }

    fn requests(&self) -> Vec<(String, Value)> {
        self.state.requests.lock().unwrap().clone()
    }
}

async fn stub_key(headers: HeaderMap) -> impl IntoResponse {
    let auth = headers
        .get("authorization")
        .and_then(|v| v.to_str().ok())
        .unwrap_or("");
    if auth == format!("Bearer {KEY}") || auth == format!("Bearer {OTHER_KEY}") {
        (
            AxumStatus::OK,
            json!({"data": {"label": "sk-or-v1-012...dad", "limit": 5, "usage": 0.1}}).to_string(),
        )
    } else {
        (AxumStatus::UNAUTHORIZED, error_body(401, "User not found."))
    }
}

async fn stub_models() -> Json<Value> {
    let model = |id: &str, name: &str, modalities: &[&str], params: &[&str], prompt: &str| {
        json!({
            "id": id, "name": name,
            "pricing": {"prompt": prompt, "completion": "0.000005", "image": "0"},
            "architecture": {"input_modalities": modalities, "output_modalities": ["text"]},
            "supported_parameters": params,
        })
    };
    let vision = ["text", "image"];
    let structured = ["max_tokens", "response_format", "structured_outputs"];
    Json(json!({"data": [
        model("zeta/vision-pro", "Zeta: Vision Pro", &vision, &structured, "0.000002"),
        model(QWEN, "Qwen: Qwen4 35B A3B", &vision, &structured, "0.0000002"),
        model("alpha/text-only", "Alpha: Text Only", &["text"], &structured, "0.000001"),
        model("beta/vision:free", "Beta: Vision (free)", &vision, &structured, "0"),
        model("gamma/no-schema", "Gamma: No Schema", &vision, &["max_tokens", "response_format"], "0.000001"),
        model(HAIKU, "Anthropic: Claude Haiku 5.5", &vision, &structured, "0.000001"),
        model("delta/vision", "Delta: Vision", &vision, &structured, "-1"),
        model(GEMINI, "Google: Gemini 3.5 Flash Lite", &vision, &structured, "0.0000001"),
    ]}))
}

async fn stub_completion(
    State(state): State<Arc<StubState>>,
    headers: HeaderMap,
    Json(body): Json<Value>,
) -> impl IntoResponse {
    let auth = headers
        .get("authorization")
        .and_then(|v| v.to_str().ok())
        .unwrap_or("")
        .to_owned();
    state.requests.lock().unwrap().push((auth, body));
    state.received.notify_one();
    let gate = state.gate.lock().unwrap().clone();
    if let Some(gate) = gate {
        gate.notified().await;
    }
    let (status, body) = state
        .answers
        .lock()
        .unwrap()
        .pop_front()
        .unwrap_or((500, error_body(500, "nothing queued")));
    (AxumStatus::from_u16(status).unwrap(), body)
}

struct Setup {
    s: TestServer,
    stub: Stub,
    owner: TestUser,
    member: TestUser,
}

async fn setup_with(configure: impl FnOnce(&mut tasky_server::Config)) -> Setup {
    let stub = Stub::start().await;
    let base = stub.base.clone();
    let s = TestServer::start_with(|c| {
        c.openrouter_base_url = base;
        configure(c);
    })
    .await;
    let owner = s.create_household("anna").await;
    let member = s.join(&owner, "ben").await;
    Setup {
        s,
        stub,
        owner,
        member,
    }
}

async fn setup() -> Setup {
    setup_with(|_| {}).await
}

fn provider_path(user: &TestUser) -> String {
    format!("/households/{}/receipt-provider", user.household)
}

fn parse_path(user: &TestUser) -> String {
    format!("/households/{}/receipts/parse", user.household)
}

impl Setup {
    /// The owner sets up `HAIKU` with `KEY` (and the fallback, if given).
    async fn configure(&self, fallback: Option<&str>) {
        let (status, body) = self
            .s
            .raw(
                "PUT",
                Some(&self.owner.token),
                &provider_path(&self.owner),
                Some(json!({"api_key": KEY, "model": HAIKU, "fallback_model": fallback})),
            )
            .await;
        assert_eq!(status, StatusCode::OK, "{body}");
    }

    async fn upload(&self, user: &TestUser, photo: Vec<u8>) -> (StatusCode, String) {
        let res = self
            .s
            .http
            .post(self.s.url(&parse_path(user)))
            .bearer_auth(&user.token)
            .header("content-type", "image/jpeg")
            .body(photo)
            .send()
            .await
            .unwrap();
        (res.status(), res.text().await.unwrap())
    }

    async fn parse(&self, user: &TestUser) -> Result<ReceiptDraft, (StatusCode, ErrorBody)> {
        let (status, text) = self.upload(user, SAMPLE.to_vec()).await;
        assert!(!text.contains(KEY));
        assert!(!text.contains(PROVIDER_DETAIL), "{text}");
        if status.is_success() {
            Ok(serde_json::from_str(&text).unwrap())
        } else {
            Err((status, serde_json::from_str(&text).unwrap()))
        }
    }

    async fn test_provider(&self) -> (StatusCode, Value) {
        self.s
            .raw(
                "POST",
                Some(&self.owner.token),
                &format!("{}/test", provider_path(&self.owner)),
                None,
            )
            .await
    }

    async fn details(&self, user: &TestUser) -> HouseholdDetails {
        self.s
            .get(&user.token, &format!("/households/{}", user.household))
            .await
            .unwrap()
    }
}

fn lines(draft: &ReceiptDraft) -> Vec<(&str, i64)> {
    draft
        .lines
        .iter()
        .map(|l| (l.name.as_str(), l.amount_minor))
        .collect()
}

#[tokio::test]
async fn owner_sets_up_and_members_see_it_without_the_key() {
    let t = setup().await;
    let (s, owner, member) = (&t.s, &t.owner, &t.member);
    let mut bodies = Vec::new();

    let (status, body) = s
        .raw("GET", Some(&member.token), &provider_path(member), None)
        .await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(
        body,
        json!({"configured": false, "model": null, "fallback_model": null, "key_hint": null})
    );
    assert!(!t.details(member).await.receipt_scanning);

    // Members can't set it up, remove it, test it or list models.
    let put = json!({"api_key": KEY, "model": HAIKU});
    for (method, path, body) in [
        ("PUT", provider_path(member), Some(put.clone())),
        ("DELETE", provider_path(member), None),
        ("POST", format!("{}/test", provider_path(member)), None),
        ("GET", format!("{}/models", provider_path(member)), None),
    ] {
        let (status, err) = s.raw(method, Some(&member.token), &path, body).await;
        assert_eq!(status, StatusCode::FORBIDDEN, "{method} {path}");
        assert_eq!(err["error"], "forbidden");
    }
    // Nor can strangers, or the owner with an API token.
    let stranger = s.create_household("carl").await;
    let (status, _) = s
        .raw(
            "PUT",
            Some(&stranger.token),
            &provider_path(owner),
            Some(put.clone()),
        )
        .await;
    assert_eq!(status, StatusCode::NOT_FOUND);
    let api = s.create_token(owner, "script", false).await;
    let (status, err) = s
        .raw(
            "PUT",
            Some(&api.token),
            &provider_path(owner),
            Some(put.clone()),
        )
        .await;
    assert_eq!(
        (status, err["error"].as_str()),
        (StatusCode::FORBIDDEN, Some("forbidden"))
    );

    // A wrong key, an unknown model and models that can't read receipts are refused.
    let (status, err) = s
        .raw(
            "PUT",
            Some(&owner.token),
            &provider_path(owner),
            Some(json!({"api_key": "sk-or-v1-wrong", "model": HAIKU})),
        )
        .await;
    assert_eq!(
        (status, err["error"].as_str()),
        (
            StatusCode::UNPROCESSABLE_ENTITY,
            Some("provider_key_invalid")
        )
    );
    assert_eq!(err["message"], "The household's OpenRouter key is invalid");
    bodies.push(err.to_string());
    let (status, err) = s
        .raw(
            "PUT",
            Some(&owner.token),
            &provider_path(owner),
            Some(json!({"model": HAIKU})),
        )
        .await;
    assert_eq!(
        (status, err["error"].as_str()),
        (StatusCode::BAD_REQUEST, Some("validation"))
    );
    for (model, code) in [
        ("nobody/nothing", "model_unavailable"),
        ("alpha/text-only", "validation"),
        ("gamma/no-schema", "validation"),
        ("beta/vision:free", "validation"),
    ] {
        let (_, err) = s
            .raw(
                "PUT",
                Some(&owner.token),
                &provider_path(owner),
                Some(json!({"api_key": KEY, "model": HAIKU, "fallback_model": model})),
            )
            .await;
        assert_eq!(err["error"], code, "{model}");
        bodies.push(err.to_string());
    }
    let (status, _) = s
        .raw("GET", Some(&member.token), &provider_path(member), None)
        .await;
    assert_eq!(status, StatusCode::OK);
    assert!(!t.details(member).await.receipt_scanning);

    // Set up.
    let (status, body) = s
        .raw(
            "PUT",
            Some(&owner.token),
            &provider_path(owner),
            Some(json!({"api_key": format!(" {KEY} "), "model": HAIKU, "fallback_model": GEMINI})),
        )
        .await;
    assert_eq!(status, StatusCode::OK, "{body}");
    assert_eq!(
        body,
        json!({"configured": true, "model": HAIKU, "fallback_model": GEMINI, "key_hint": "sk-or-…one"})
    );
    bodies.push(body.to_string());
    let (_, body) = s
        .raw("GET", Some(&member.token), &provider_path(member), None)
        .await;
    assert_eq!(body["key_hint"], "sk-or-…one");
    bodies.push(body.to_string());
    assert!(t.details(member).await.receipt_scanning);
    assert!(t.details(owner).await.receipt_scanning);
    bodies.push(serde_json::to_string(&t.details(member).await).unwrap());

    // Changing only the model keeps the key.
    let (status, body) = s
        .raw(
            "PUT",
            Some(&owner.token),
            &provider_path(owner),
            Some(json!({"model": QWEN})),
        )
        .await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(
        body,
        json!({"configured": true, "model": QWEN, "fallback_model": null, "key_hint": "sk-or-…one"})
    );
    let (key,): (String,) = sqlx::query_as("SELECT api_key FROM household_receipt_provider")
        .fetch_one(&s.state.db.read)
        .await
        .unwrap();
    assert_eq!(key, KEY);
    // A new key replaces it.
    let (_, body) = s
        .raw(
            "PUT",
            Some(&owner.token),
            &provider_path(owner),
            Some(json!({"api_key": OTHER_KEY, "model": HAIKU})),
        )
        .await;
    assert_eq!(body["key_hint"], "sk-or-…two");
    t.configure(None).await;

    // Models: suitable ones only, recommended first.
    let (status, body) = s
        .raw(
            "GET",
            Some(&owner.token),
            &format!("{}/models", provider_path(owner)),
            None,
        )
        .await;
    assert_eq!(status, StatusCode::OK);
    bodies.push(body.to_string());
    let models: Vec<ReceiptModel> = serde_json::from_value(body).unwrap();
    let ids: Vec<&str> = models.iter().map(|m| m.id.as_str()).collect();
    assert_eq!(
        ids,
        [HAIKU, GEMINI, QWEN, "delta/vision", "zeta/vision-pro"]
    );
    assert!(models[..3].iter().all(|m| m.recommended));
    assert!(
        models[3..]
            .iter()
            .all(|m| !m.recommended && m.suggested_fallback.is_none())
    );
    assert_eq!(models[0].suggested_fallback.as_deref(), Some(GEMINI));
    assert_eq!(models[2].suggested_fallback.as_deref(), Some(HAIKU));
    let haiku_cost = models[0].cost_per_receipt_usd.unwrap();
    assert!((haiku_cost - 0.0095).abs() < 1e-9, "{haiku_cost}");
    assert_eq!(models[3].cost_per_receipt_usd, None);
    assert_eq!(models[0].name, "Anthropic: Claude Haiku 5.5");

    // The owner removes it.
    let (status, _) = s
        .raw("DELETE", Some(&owner.token), &provider_path(owner), None)
        .await;
    assert_eq!(status, StatusCode::NO_CONTENT);
    let (_, body) = s
        .raw("GET", Some(&member.token), &provider_path(member), None)
        .await;
    assert_eq!(body["configured"], false);
    assert!(!t.details(member).await.receipt_scanning);
    let err = t.parse(member).await.unwrap_err();
    assert_eq!(err.0, StatusCode::CONFLICT);
    assert_eq!(err.1.error, ErrorCode::ReceiptScanningNotConfigured);

    for body in bodies {
        assert!(!body.contains(KEY) && !body.contains(OTHER_KEY), "{body}");
        assert!(!body.contains(&KEY[10..30]), "{body}");
        assert!(!body.contains(PROVIDER_DETAIL), "{body}");
    }
}

#[tokio::test]
async fn members_scan_receipts() {
    let t = setup().await;
    t.configure(None).await;
    t.stub.queue(200, fixture("ok-claude-haiku-5.5"));

    let draft = t.parse(&t.member).await.unwrap();
    assert_eq!(draft.currency, "EUR");
    assert_eq!(draft.total_minor, 9865);
    assert_eq!(draft.sum_mismatch_minor, None);
    assert_eq!(draft.lines.len(), 44);
    let got = lines(&draft);
    assert_eq!(got[0], ("STEAKHUEFTE", 1016));
    assert_eq!(got[2], ("HAHNCHSALATCURRY", 420));
    assert_eq!(got[43], ("LEERGUT EINWEG", -125));
    let truth: Value =
        serde_json::from_str(include_str!("fixtures/receipts/rewe-bremen.json")).unwrap();
    let want: Vec<i64> = truth["lines"]
        .as_array()
        .unwrap()
        .iter()
        .map(|l| l[1].as_i64().unwrap())
        .collect();
    assert_eq!(got.iter().map(|l| l.1).collect::<Vec<_>>(), want);

    // The request OpenRouter got: the eval's prompt, schema and settings, and no fallback list.
    let requests = t.stub.requests();
    assert_eq!(requests.len(), 1);
    let (auth, req) = &requests[0];
    assert_eq!(auth, &format!("Bearer {KEY}"));
    assert_eq!(req["model"], HAIKU);
    assert!(req.get("models").is_none());
    assert_eq!(req["max_tokens"], 16000);
    assert_eq!(
        req["provider"],
        json!({"require_parameters": true, "data_collection": "deny"})
    );
    assert_eq!(req["response_format"]["type"], "json_schema");
    assert_eq!(req["response_format"]["json_schema"]["name"], "receipt");
    assert_eq!(req["response_format"]["json_schema"]["strict"], true);
    assert_eq!(
        req["response_format"]["json_schema"]["schema"],
        serde_json::from_str::<Value>(tasky_server::receipts::prompt::SCHEMA).unwrap()
    );
    let content = &req["messages"][0]["content"];
    assert_eq!(req["messages"][0]["role"], "user");
    assert_eq!(
        content[1],
        json!({"type": "text", "text": tasky_server::receipts::prompt::PROMPT})
    );
    let url = content[0]["image_url"]["url"].as_str().unwrap();
    use base64::Engine as _;
    let expected = format!(
        "data:image/jpeg;base64,{}",
        base64::engine::general_purpose::STANDARD.encode(SAMPLE)
    );
    assert!(url == expected, "image data URL differs");

    // With a fallback, both models go along.
    t.configure(Some(GEMINI)).await;
    t.stub.queue(200, fixture("ok-claude-haiku-5.5"));
    t.parse(&t.owner).await.unwrap();
    let (_, req) = t.stub.requests().pop().unwrap();
    assert_eq!(req["model"], HAIKU);
    assert_eq!(req["models"], json!([HAIKU, GEMINI]));

    // Also with an API token, but not a read-only one.
    let rw = t.s.create_token(&t.member, "rw", false).await;
    t.stub.queue(200, fixture("ok-claude-haiku-5.5"));
    t.parse(&with_token(&t.member, &rw.token)).await.unwrap();
    let ro = t.s.create_token(&t.member, "ro", true).await;
    let err = t
        .parse(&with_token(&t.member, &ro.token))
        .await
        .unwrap_err();
    assert_eq!(err.1.error, ErrorCode::ReadOnlyToken);
    // Not in other households.
    let stranger = t.s.create_household("carl").await;
    let (status, _) =
        t.s.http
            .post(t.s.url(&parse_path(&t.member)))
            .bearer_auth(&stranger.token)
            .body(SAMPLE.to_vec())
            .send()
            .await
            .map(|r| (r.status(), ()))
            .unwrap();
    assert_eq!(status, StatusCode::NOT_FOUND);
}

#[tokio::test]
async fn imperfect_answers_are_still_drafts() {
    let t = setup().await;
    t.configure(None).await;

    // Prices shifted by one line: a valid draft whose sum still matches.
    t.stub.queue(200, fixture("shifted-gemini-3.1-flash-lite"));
    let draft = t.parse(&t.member).await.unwrap();
    assert_eq!(draft.lines.len(), 44);
    assert_eq!(draft.lines[0].amount_minor, 579);
    assert_eq!(draft.sum_mismatch_minor, None);
    assert_eq!(draft.date.as_deref(), Some("2023-11-28"));

    // Two wrong amounts.
    t.stub.queue(200, fixture("wrong-amounts-gpt-6-luna"));
    let draft = t.parse(&t.member).await.unwrap();
    assert_eq!(draft.lines.len(), 44);
    assert_eq!(draft.lines[4].amount_minor, 399);

    // No lines at all: the whole total is unaccounted for.
    t.stub.queue(200, fixture("empty-gpt-5-nano"));
    let draft = t.parse(&t.member).await.unwrap();
    assert!(draft.lines.is_empty());
    assert_eq!(draft.total_minor, 9865);
    assert_eq!(draft.sum_mismatch_minor, Some(-9865));

    // A line of 0.00 is dropped; a missing line shows as a mismatch.
    t.stub.queue(
        200,
        answer(
            r#"{"merchant": "REWE", "date": "2026-11-28", "currency": "EUR", "total": 11.41,
            "lines": [{"name": "STEAKHUEFTE", "amount": 10.16}, {"name": "TUETE", "amount": 0.00},
                      {"name": "LEERGUT", "amount": -1.25}]}"#,
        ),
    );
    let draft = t.parse(&t.member).await.unwrap();
    assert_eq!(lines(&draft), [("STEAKHUEFTE", 1016), ("LEERGUT", -125)]);
    assert_eq!(draft.sum_mismatch_minor, Some(891 - 1141));
    assert_eq!(draft.merchant.as_deref(), Some("REWE"));
}

#[tokio::test]
async fn provider_errors_become_tasky_errors() {
    let t = setup().await;
    t.configure(None).await;
    let cases = [
        (
            401,
            ErrorCode::ProviderKeyInvalid,
            StatusCode::UNPROCESSABLE_ENTITY,
            "The household's OpenRouter key is invalid",
        ),
        (
            402,
            ErrorCode::ProviderCreditsExhausted,
            StatusCode::UNPROCESSABLE_ENTITY,
            "The household's OpenRouter credits are used up",
        ),
        (
            404,
            ErrorCode::ModelUnavailable,
            StatusCode::UNPROCESSABLE_ENTITY,
            "The selected model is no longer available",
        ),
    ];
    for (upstream, code, status, message) in cases {
        t.stub.queue(upstream, error_body(upstream, "nope"));
        let before = t.stub.requests().len();
        let err = t.parse(&t.member).await.unwrap_err();
        assert_eq!((err.0, err.1.error), (status, code), "{upstream}");
        assert_eq!(err.1.message, message);
        assert_eq!(
            t.stub.requests().len(),
            before + 1,
            "no retry after {upstream}"
        );
    }
    // An unknown model ID comes as 400.
    t.stub.queue(
        400,
        error_body(400, "nobody/nothing is not a valid model ID"),
    );
    assert_eq!(
        t.parse(&t.member).await.unwrap_err().1.error,
        ErrorCode::ModelUnavailable
    );
    // Errors inside a 200 answer.
    t.stub.queue(200, error_body(402, "Insufficient credits"));
    assert_eq!(
        t.parse(&t.member).await.unwrap_err().1.error,
        ErrorCode::ProviderCreditsExhausted
    );

    // Temporary failures are retried once.
    for upstream in [429, 500, 502, 503] {
        let before = t.stub.requests().len();
        t.stub.queue(upstream, error_body(upstream, "busy"));
        t.stub.queue(upstream, error_body(upstream, "busy"));
        let err = t.parse(&t.member).await.unwrap_err();
        assert_eq!(
            (err.0, err.1.error),
            (
                StatusCode::SERVICE_UNAVAILABLE,
                ErrorCode::ProviderUnavailable
            )
        );
        assert_eq!(err.1.message, "Receipt scanning is temporarily unavailable");
        assert_eq!(
            t.stub.requests().len(),
            before + 2,
            "one retry after {upstream}"
        );
    }
    t.stub.queue(429, error_body(429, "rate limited"));
    t.stub.queue(200, fixture("ok-claude-haiku-5.5"));
    assert_eq!(t.parse(&t.member).await.unwrap().lines.len(), 44);

    // Answers that aren't receipts.
    for content in [
        "Sorry, I can't read this receipt.",
        r#"{"merchant": null, "lines": [{"name": "A", "amount": 1}]}"#,
        r#"{"total": "98,65", "lines": []}"#,
        r#"{"total": 1e40, "lines": []}"#,
    ] {
        t.stub.queue(200, answer(content));
        let err = t.parse(&t.member).await.unwrap_err();
        assert_eq!(
            (err.0, err.1.error),
            (
                StatusCode::UNPROCESSABLE_ENTITY,
                ErrorCode::ReceiptUnreadable
            ),
            "{content}"
        );
        assert_eq!(err.1.message, "Couldn't read the receipt");
    }
    t.stub.queue(
        200,
        json!({"choices": [{"message": {"content": null}, "finish_reason": "length"}]}).to_string(),
    );
    assert_eq!(
        t.parse(&t.member).await.unwrap_err().1.error,
        ErrorCode::ReceiptUnreadable
    );
}

#[tokio::test]
async fn test_endpoint_scores_the_sample_receipt() {
    let t = setup().await;
    let (status, err) = t.test_provider().await;
    assert_eq!(
        (status, err["error"].as_str()),
        (
            StatusCode::CONFLICT,
            Some("receipt_scanning_not_configured")
        )
    );
    t.configure(None).await;

    t.stub.queue(200, fixture("ok-claude-haiku-5.5"));
    let (status, body) = t.test_provider().await;
    assert_eq!(status, StatusCode::OK, "{body}");
    let result: ReceiptProviderTestResult = serde_json::from_value(body).unwrap();
    assert!(result.ok);
    assert_eq!((result.lines_matched, result.lines_expected), (44, 44));
    assert!(result.seconds >= 0.0);
    // It sends the bundled sample.
    let (_, req) = t.stub.requests().pop().unwrap();
    assert!(
        req["messages"][0]["content"][0]["image_url"]["url"]
            .as_str()
            .unwrap()
            .len()
            > 400_000
    );

    t.stub.queue(200, fixture("wrong-amounts-gpt-6-luna"));
    let result: ReceiptProviderTestResult =
        serde_json::from_value(t.test_provider().await.1).unwrap();
    assert!(!result.ok);
    assert_eq!(result.lines_matched, 42);

    t.stub.queue(200, fixture("shifted-gemini-3.1-flash-lite"));
    let result: ReceiptProviderTestResult =
        serde_json::from_value(t.test_provider().await.1).unwrap();
    assert!(!result.ok);
    assert!(result.lines_matched < 10);

    t.stub.queue(200, fixture("empty-gpt-5-nano"));
    let result: ReceiptProviderTestResult =
        serde_json::from_value(t.test_provider().await.1).unwrap();
    assert_eq!((result.ok, result.lines_matched), (false, 0));

    t.stub.queue(200, answer("no receipt here"));
    let result: ReceiptProviderTestResult =
        serde_json::from_value(t.test_provider().await.1).unwrap();
    assert_eq!((result.ok, result.lines_matched), (false, 0));

    t.stub.queue(401, error_body(401, "User not found."));
    let (status, err) = t.test_provider().await;
    assert_eq!(
        (status, err["error"].as_str()),
        (
            StatusCode::UNPROCESSABLE_ENTITY,
            Some("provider_key_invalid")
        )
    );
    assert!(!err.to_string().contains(KEY));
}

#[tokio::test]
async fn uploads_are_checked() {
    let t = setup().await;
    t.configure(None).await;

    let (status, body) = t.upload(&t.member, vec![0xFF; 4 * 1024 * 1024 + 1]).await;
    assert_eq!(status, StatusCode::PAYLOAD_TOO_LARGE, "{body}");
    let err: ErrorBody = serde_json::from_str(&body).unwrap();
    assert_eq!(err.error, ErrorCode::PayloadTooLarge);

    let (status, body) = t.upload(&t.member, b"\x89PNG\r\n\x1a\n....".to_vec()).await;
    assert_eq!(status, StatusCode::BAD_REQUEST);
    assert_eq!(
        serde_json::from_str::<ErrorBody>(&body).unwrap().error,
        ErrorCode::Validation
    );
    let (status, _) = t.upload(&t.member, Vec::new()).await;
    assert_eq!(status, StatusCode::BAD_REQUEST);
    assert!(t.stub.requests().is_empty());

    // Exactly 4 MB is fine.
    let mut photo = SAMPLE.to_vec();
    photo.resize(4 * 1024 * 1024, 0);
    t.stub.queue(200, fixture("ok-claude-haiku-5.5"));
    let (status, body) = t.upload(&t.member, photo).await;
    assert_eq!(status, StatusCode::OK, "{body}");
}

#[tokio::test]
async fn one_scan_at_a_time_and_thirty_an_hour() {
    let t = Arc::new(setup().await);
    t.configure(None).await;

    let gate = Arc::new(Notify::new());
    *t.stub.state.gate.lock().unwrap() = Some(gate.clone());
    t.stub.queue(200, fixture("ok-claude-haiku-5.5"));
    let first = {
        let t = t.clone();
        tokio::spawn(async move { t.parse(&t.member).await })
    };
    tokio::time::timeout(Duration::from_secs(10), t.stub.state.received.notified())
        .await
        .expect("first scan reaches OpenRouter");

    // The same household waits; others don't.
    let err = t.parse(&t.owner).await.unwrap_err();
    assert_eq!(
        (err.0, err.1.error),
        (StatusCode::CONFLICT, ErrorCode::Busy)
    );
    let (status, err) = t.test_provider().await;
    assert_eq!(
        (status, err["error"].as_str()),
        (StatusCode::CONFLICT, Some("busy"))
    );

    *t.stub.state.gate.lock().unwrap() = None;
    gate.notify_one();
    assert_eq!(first.await.unwrap().unwrap().lines.len(), 44);

    // 30 an hour (failed scans count too): 1 so far.
    for _ in 1..30 {
        t.stub.queue(
            200,
            answer(
                r#"{"merchant": null, "date": null, "currency": "EUR", "total": 1, "lines": []}"#,
            ),
        );
        t.parse(&t.member).await.unwrap();
    }
    let before = t.stub.requests().len();
    let err = t.parse(&t.member).await.unwrap_err();
    assert_eq!(
        (err.0, err.1.error),
        (StatusCode::TOO_MANY_REQUESTS, ErrorCode::RateLimited)
    );
    assert_eq!(t.stub.requests().len(), before);

    // Another household is unaffected.
    let other = t.s.create_household("dora").await;
    let (status, _) =
        t.s.raw(
            "PUT",
            Some(&other.token),
            &provider_path(&other),
            Some(json!({"api_key": KEY, "model": HAIKU})),
        )
        .await;
    assert_eq!(status, StatusCode::OK);
    t.stub.queue(200, fixture("ok-claude-haiku-5.5"));
    t.parse(&other).await.unwrap();
}

#[tokio::test]
async fn operator_can_turn_receipt_scanning_off() {
    let t = setup_with(|c| c.receipt_scanning = false).await;
    let (s, owner) = (&t.s, &t.owner);
    // Even a stored setup (e.g. from before) is ignored.
    sqlx::query(
        "INSERT INTO household_receipt_provider (household_id, api_key, model, updated_at, updated_by)
         VALUES (?, ?, ?, 0, ?)",
    )
    .bind(owner.household.to_string())
    .bind(KEY)
    .bind(HAIKU)
    .bind(owner.user.id.to_string())
    .execute(&s.state.db.write)
    .await
    .unwrap();
    assert!(!t.details(owner).await.receipt_scanning);
    for (method, path) in [
        ("GET", provider_path(owner)),
        ("PUT", provider_path(owner)),
        ("DELETE", provider_path(owner)),
        ("GET", format!("{}/models", provider_path(owner))),
        ("POST", format!("{}/test", provider_path(owner))),
        ("POST", parse_path(owner)),
    ] {
        let body = (method == "PUT").then(|| json!({"api_key": KEY, "model": HAIKU}));
        let (status, err) = s.raw(method, Some(&owner.token), &path, body).await;
        assert_eq!(
            (status, err["error"].as_str()),
            (StatusCode::NOT_FOUND, Some("not_found")),
            "{method} {path}"
        );
    }
    let err = t.parse(owner).await.unwrap_err();
    assert_eq!(err.0, StatusCode::NOT_FOUND);
    assert!(t.stub.requests().is_empty());
}

#[tokio::test]
async fn deleting_the_household_removes_the_key() {
    let t = setup().await;
    t.configure(None).await;
    let count = |s: &TestServer| {
        let pool = s.state.db.read.clone();
        async move {
            let (n,): (i64,) = sqlx::query_as("SELECT COUNT(*) FROM household_receipt_provider")
                .fetch_one(&pool)
                .await
                .unwrap();
            n
        }
    };
    // The owner leaves: the household and its setup stay with the member, now the owner.
    delete_account(&t.s, &t.owner).await;
    assert_eq!(count(&t.s).await, 1);
    let (status, _) =
        t.s.raw(
            "DELETE",
            Some(&t.member.token),
            &provider_path(&t.member),
            None,
        )
        .await;
    assert_eq!(status, StatusCode::NO_CONTENT);
    let (status, _) =
        t.s.raw(
            "PUT",
            Some(&t.member.token),
            &provider_path(&t.member),
            Some(json!({"api_key": KEY, "model": HAIKU})),
        )
        .await;
    assert_eq!(status, StatusCode::OK);
    // The last member leaves: the household goes, and the key with it.
    delete_account(&t.s, &t.member).await;
    assert_eq!(count(&t.s).await, 0);
}

async fn delete_account(s: &TestServer, user: &TestUser) {
    s.post::<_, ()>(
        Some(&user.token),
        "/me/delete",
        &DeleteAccountRequest {
            password: "correct horse".into(),
        },
    )
    .await
    .unwrap();
}

#[tokio::test]
async fn privacy_page_mentions_receipt_photos_when_enabled() {
    let privacy = |s: &TestServer| {
        let req = s.http.get(format!("{}/privacy", s.base));
        async move { req.send().await.unwrap().text().await.unwrap() }
    };
    let on = TestServer::start().await;
    let html = privacy(&on).await;
    assert!(html.contains("Receipt scanning"));
    assert!(html.contains("OpenRouter"));
    assert!(html.contains("not stored by Tasky"));
    let off = TestServer::start_with(|c| c.receipt_scanning = false).await;
    let html = privacy(&off).await;
    assert!(!html.contains("OpenRouter"));
    assert!(html.contains("Privacy policy"));
}
