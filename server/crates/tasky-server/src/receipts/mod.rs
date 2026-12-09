//! Receipt scanning: members photograph a receipt and get its lines as a draft for the
//! itemize screen. The photo goes to a vision model through OpenRouter, with the API key and
//! model the household owner set up (so the operator pays nothing). Nothing is saved: the
//! client saves an expense with lines as usual.
//!
//! - [`client`]: the hand-written OpenRouter client.
//! - [`prompt`]: the prompt and JSON schema (exactly those of `scripts/receipt-eval/eval.py`).
//! - [`draft`]: the model's answer → [`ReceiptDraft`], amounts converted to cents exactly.
//! - [`sample`]: the bundled sample receipt for the `test` endpoint.
//!
//! The key is stored in plain text in `household_receipt_provider` and never leaves the
//! server: not in responses, not in the log.

pub mod client;
pub mod draft;
pub mod prompt;
pub mod sample;

use std::{
    collections::{HashMap, VecDeque},
    sync::{Arc, Mutex},
    time::{Duration, Instant},
};

use axum::{
    Json,
    body::Bytes,
    extract::{Path, State, rejection::BytesRejection},
    http::StatusCode,
};
use tasky_api::{
    ErrorCode, ReceiptDraft, ReceiptModel, ReceiptProviderSettings, ReceiptProviderTestResult,
    UpdateReceiptProviderRequest,
};
use uuid::Uuid;

use self::client::{Model, OpenRouter, ProviderError};
use crate::{
    AppState,
    auth::AuthUser,
    error::{AppError, AppResult},
    rest::Body,
    routes::household::notify_household_changed,
    util::now_ms,
};

/// Recommended models, best first: they read the test receipts perfectly in the evaluation
/// (#35). The first is the default; each one's suggested fallback is the next.
pub const RECOMMENDED_MODELS: &[&str] = &[
    "anthropic/claude-haiku-5.5",
    "google/gemini-3.5-flash-lite",
    "qwen/qwen4-35b-a3b",
];

/// Largest photo accepted by `POST …/receipts/parse`.
pub const MAX_PHOTO_BYTES: usize = 4 * 1024 * 1024;
/// Receipt scans (parse and test) per household in [`RATE_WINDOW`].
pub const MAX_SCANS_PER_WINDOW: usize = 30;
const RATE_WINDOW: Duration = Duration::from_secs(60 * 60);
/// How long OpenRouter's model list is reused.
const MODELS_TTL: Duration = Duration::from_secs(60 * 60);
const MAX_KEY_CHARS: usize = 300;
const MAX_MODEL_CHARS: usize = 200;

/// Shared state: the OpenRouter client, the cached model list and the per-household limits.
pub struct Receipts {
    client: OpenRouter,
    models: tokio::sync::Mutex<Option<(Instant, Arc<Vec<Model>>)>>,
    usage: Mutex<HashMap<Uuid, Usage>>,
}

#[derive(Default)]
struct Usage {
    busy: bool,
    recent: VecDeque<Instant>,
}

/// One running scan of a household; dropping it (also when the request is cancelled) frees
/// the household for the next one.
struct ScanSlot {
    receipts: Arc<Receipts>,
    household_id: Uuid,
}

impl Drop for ScanSlot {
    fn drop(&mut self) {
        let mut usage = self.receipts.usage.lock().unwrap();
        if let Some(u) = usage.get_mut(&self.household_id) {
            u.busy = false;
        }
    }
}

impl Receipts {
    pub fn new(openrouter_base_url: &str) -> anyhow::Result<Self> {
        Ok(Receipts {
            client: OpenRouter::new(openrouter_base_url)?,
            models: Default::default(),
            usage: Default::default(),
        })
    }

    /// One scan at a time per household (`409 busy`), at most [`MAX_SCANS_PER_WINDOW`] an
    /// hour (`429 rate_limited`).
    fn start_scan(self: &Arc<Self>, household_id: Uuid) -> AppResult<ScanSlot> {
        let now = Instant::now();
        let mut usage = self.usage.lock().unwrap();
        usage.retain(|_, u| {
            while u.recent.front().is_some_and(|t| now - *t > RATE_WINDOW) {
                u.recent.pop_front();
            }
            u.busy || !u.recent.is_empty()
        });
        let u = usage.entry(household_id).or_default();
        if u.busy {
            return Err(AppError::new(
                ErrorCode::Busy,
                "another receipt of this household is being read; try again in a moment",
            ));
        }
        if u.recent.len() >= MAX_SCANS_PER_WINDOW {
            return Err(AppError::new(
                ErrorCode::RateLimited,
                format!(
                    "this household has scanned {MAX_SCANS_PER_WINDOW} receipts in the last hour; try again later"
                ),
            ));
        }
        u.busy = true;
        u.recent.push_back(now);
        Ok(ScanSlot {
            receipts: self.clone(),
            household_id,
        })
    }

    /// OpenRouter's model list, cached for an hour. A stale list is used if OpenRouter can't
    /// be reached.
    async fn model_list(&self) -> AppResult<Arc<Vec<Model>>> {
        let mut cache = self.models.lock().await;
        if let Some((at, models)) = &*cache
            && at.elapsed() < MODELS_TTL
        {
            return Ok(models.clone());
        }
        match self.client.models().await {
            Ok(models) => {
                let models = Arc::new(models);
                *cache = Some((Instant::now(), models.clone()));
                Ok(models)
            }
            Err(e) => {
                tracing::warn!(error = ?e, "couldn't load OpenRouter's model list");
                match &*cache {
                    Some((_, models)) => Ok(models.clone()),
                    None => Err(e.into()),
                }
            }
        }
    }
}

impl From<ProviderError> for AppError {
    /// User-facing messages only; the details stay in the log.
    fn from(e: ProviderError) -> Self {
        match e {
            ProviderError::KeyInvalid => AppError::new(
                ErrorCode::ProviderKeyInvalid,
                "The household's OpenRouter key is invalid",
            ),
            ProviderError::CreditsExhausted => AppError::new(
                ErrorCode::ProviderCreditsExhausted,
                "The household's OpenRouter credits are used up",
            ),
            ProviderError::ModelUnavailable(_) => AppError::new(
                ErrorCode::ModelUnavailable,
                "The selected model is no longer available",
            ),
            ProviderError::Unavailable(_) => AppError::new(
                ErrorCode::ProviderUnavailable,
                "Receipt scanning is temporarily unavailable",
            ),
            ProviderError::Unreadable(_) => unreadable(),
        }
    }
}

fn unreadable() -> AppError {
    AppError::new(ErrorCode::ReceiptUnreadable, "Couldn't read the receipt")
}

/// The household's stored setup.
struct Provider {
    api_key: String,
    model: String,
    fallback_model: Option<String>,
}

async fn load_provider(state: &AppState, household_id: Uuid) -> AppResult<Option<Provider>> {
    let row: Option<(String, String, Option<String>)> = sqlx::query_as(
        "SELECT api_key, model, fallback_model FROM household_receipt_provider
         WHERE household_id = ?",
    )
    .bind(household_id.to_string())
    .fetch_optional(&state.db.read)
    .await?;
    Ok(row.map(|(api_key, model, fallback_model)| Provider {
        api_key,
        model,
        fallback_model,
    }))
}

/// Whether members of the household can scan receipts (for `HouseholdDetails`).
pub async fn scanning_available(state: &AppState, household_id: Uuid) -> AppResult<bool> {
    if !state.config.receipt_scanning {
        return Ok(false);
    }
    let found: Option<(i64,)> =
        sqlx::query_as("SELECT 1 FROM household_receipt_provider WHERE household_id = ?")
            .bind(household_id.to_string())
            .fetch_optional(&state.db.read)
            .await?;
    Ok(found.is_some())
}

fn require_enabled(state: &AppState) -> AppResult<()> {
    if !state.config.receipt_scanning {
        return Err(AppError::not_found(
            "receipt scanning is turned off on this server",
        ));
    }
    Ok(())
}

/// `sk-or-v1-…dad`: enough to recognize the key, useless to anyone else.
pub fn key_hint(key: &str) -> String {
    let chars: Vec<char> = key.chars().collect();
    if chars.len() < 16 {
        return "…".into();
    }
    let start: String = chars[..6].iter().collect();
    let end: String = chars[chars.len() - 3..].iter().collect();
    format!("{start}…{end}")
}

fn settings(provider: Option<Provider>) -> ReceiptProviderSettings {
    match provider {
        None => ReceiptProviderSettings::default(),
        Some(p) => ReceiptProviderSettings {
            configured: true,
            key_hint: Some(key_hint(&p.api_key)),
            model: Some(p.model),
            fallback_model: p.fallback_model,
        },
    }
}

/// Reads a photo with the household's setup, within the household's limits.
async fn scan(
    state: &AppState,
    household_id: Uuid,
    jpeg: &[u8],
) -> AppResult<(ReceiptDraft, Duration)> {
    let provider = load_provider(state, household_id).await?.ok_or_else(|| {
        AppError::new(
            ErrorCode::ReceiptScanningNotConfigured,
            "receipt scanning isn't set up for this household; the owner can set it up in the household settings",
        )
    })?;
    let _slot = state.receipts.start_scan(household_id)?;
    let started = Instant::now();
    let result = state
        .receipts
        .client
        .read_receipt(
            &provider.api_key,
            &provider.model,
            provider.fallback_model.as_deref(),
            jpeg,
        )
        .await;
    let elapsed = started.elapsed();
    let completion = match result {
        Ok(c) => c,
        Err(e) => {
            tracing::warn!(%household_id, model = %provider.model, error = ?e, "reading a receipt failed");
            return Err(e.into());
        }
    };
    let draft = draft::parse(&completion.content).map_err(|e| {
        tracing::warn!(%household_id, model = ?completion.model, error = %e, "the model's answer isn't a receipt");
        unreadable()
    })?;
    tracing::info!(
        %household_id, model = ?completion.model, lines = draft.lines.len(),
        sum_mismatch_minor = ?draft.sum_mismatch_minor, seconds = elapsed.as_secs_f64(),
        "receipt read"
    );
    Ok((draft, elapsed))
}

const ERRORS_401_404: &str = "Missing, unknown or revoked token";

/// `GET /api/v1/households/{household_id}/receipt-provider`
#[utoipa::path(
    get, path = "/api/v1/households/{household_id}/receipt-provider", summary = "Receipt scanning setup", tag = "receipts",
    security(("bearer" = [])), params(("household_id" = Uuid, Path, description = "Household ID")),
    description = "Any member. Shows the model and a hint of the key (`sk-or-…dad`), never the key.",
    responses(
        (status = 200, body = ReceiptProviderSettings),
        (status = 401, description = ERRORS_401_404, body = tasky_api::ErrorBody),
        (status = 404, description = "Household not found or not a member, or receipt scanning is turned off on this server", body = tasky_api::ErrorBody),
    )
)]
pub async fn get_provider(
    State(state): State<AppState>,
    auth: AuthUser,
    Path(household_id): Path<Uuid>,
) -> AppResult<Json<ReceiptProviderSettings>> {
    require_enabled(&state)?;
    auth.require_member(&state, household_id).await?;
    Ok(Json(settings(load_provider(&state, household_id).await?)))
}

/// `PUT /api/v1/households/{household_id}/receipt-provider`
#[utoipa::path(
    put, path = "/api/v1/households/{household_id}/receipt-provider", summary = "Set up receipt scanning", tag = "receipts",
    security(("bearer" = [])), params(("household_id" = Uuid, Path, description = "Household ID")),
    description = "Owner only, from a signed-in device. Checks the key with OpenRouter and that both models exist, \
accept images and support structured outputs (see `…/receipt-provider/models`). Leave out `api_key` to keep the stored one. \
The key is stored in plain text on the server; give it a credit limit on OpenRouter.",
    request_body = UpdateReceiptProviderRequest,
    responses(
        (status = 200, body = ReceiptProviderSettings),
        (status = 400, description = "`validation`: missing key, a model that can't read images or doesn't support structured outputs; `bad_request`", body = tasky_api::ErrorBody),
        (status = 401, description = ERRORS_401_404, body = tasky_api::ErrorBody),
        (status = 403, description = "`forbidden`: not the owner, or an API token; `read_only_token`", body = tasky_api::ErrorBody),
        (status = 404, description = "Household not found or not a member, or receipt scanning is turned off on this server", body = tasky_api::ErrorBody),
        (status = 422, description = "`provider_key_invalid`: OpenRouter refused the key; `model_unavailable`: no such model", body = tasky_api::ErrorBody),
        (status = 503, description = "`provider_unavailable`: OpenRouter couldn't be reached", body = tasky_api::ErrorBody),
    )
)]
pub async fn put_provider(
    State(state): State<AppState>,
    auth: AuthUser,
    Path(household_id): Path<Uuid>,
    Body(req): Body<UpdateReceiptProviderRequest>,
) -> AppResult<Json<ReceiptProviderSettings>> {
    require_enabled(&state)?;
    auth.require_write()?;
    auth.require_device("set up receipt scanning")?;
    auth.require_owner(&state, household_id, "set up receipt scanning")
        .await?;

    let model = validate_model(&req.model, "model")?;
    let fallback_model = match req.fallback_model.as_deref().map(str::trim) {
        None | Some("") => None,
        Some(f) => Some(validate_model(f, "fallback_model")?).filter(|f| *f != model),
    };
    let api_key = match req.api_key.as_deref().map(str::trim) {
        Some(key) if !key.is_empty() => {
            if key.chars().count() > MAX_KEY_CHARS || !key.chars().all(|c| c.is_ascii_graphic()) {
                return Err(AppError::validation(
                    "api_key doesn't look like an OpenRouter key",
                ));
            }
            key.to_owned()
        }
        _ => load_provider(&state, household_id)
            .await?
            .map(|p| p.api_key)
            .ok_or_else(|| AppError::validation("api_key is required"))?,
    };

    state
        .receipts
        .client
        .check_key(&api_key)
        .await
        .map_err(|e| {
            tracing::info!(%household_id, error = ?e, "OpenRouter key check failed");
            AppError::from(e)
        })?;
    let models = state.receipts.model_list().await?;
    for id in std::iter::once(&model).chain(&fallback_model) {
        let Some(m) = models.iter().find(|m| m.id == *id) else {
            return Err(AppError::new(
                ErrorCode::ModelUnavailable,
                format!("OpenRouter has no model {id}"),
            ));
        };
        if !m.suitable() {
            return Err(AppError::validation(format!(
                "{id} can't read receipts: it must accept images and support structured outputs (and not be a :free variant)"
            )));
        }
    }

    sqlx::query(
        "INSERT INTO household_receipt_provider
             (household_id, api_key, model, fallback_model, updated_at, updated_by)
         VALUES (?, ?, ?, ?, ?, ?)
         ON CONFLICT (household_id) DO UPDATE SET api_key = excluded.api_key,
             model = excluded.model, fallback_model = excluded.fallback_model,
             updated_at = excluded.updated_at, updated_by = excluded.updated_by",
    )
    .bind(household_id.to_string())
    .bind(&api_key)
    .bind(&model)
    .bind(&fallback_model)
    .bind(now_ms())
    .bind(auth.user_id.to_string())
    .execute(&state.db.write)
    .await?;
    tracing::info!(%household_id, user_id = %auth.user_id, %model, ?fallback_model, "receipt scanning set up");
    notify_household_changed(&state, household_id).await?;
    Ok(Json(settings(Some(Provider {
        api_key,
        model,
        fallback_model,
    }))))
}

fn validate_model(id: &str, field: &str) -> AppResult<String> {
    let id = id.trim();
    if id.is_empty() || id.chars().count() > MAX_MODEL_CHARS {
        return Err(AppError::validation(format!(
            "{field} must be an OpenRouter model ID"
        )));
    }
    Ok(id.to_owned())
}

/// `DELETE /api/v1/households/{household_id}/receipt-provider`
#[utoipa::path(
    delete, path = "/api/v1/households/{household_id}/receipt-provider", summary = "Turn receipt scanning off", tag = "receipts",
    security(("bearer" = [])), params(("household_id" = Uuid, Path, description = "Household ID")),
    description = "Owner only, from a signed-in device. Deletes the stored key and model.",
    responses(
        (status = 204, description = "Removed (also if nothing was set up)"),
        (status = 401, description = ERRORS_401_404, body = tasky_api::ErrorBody),
        (status = 403, description = "`forbidden`: not the owner, or an API token; `read_only_token`", body = tasky_api::ErrorBody),
        (status = 404, description = "Household not found or not a member, or receipt scanning is turned off on this server", body = tasky_api::ErrorBody),
    )
)]
pub async fn delete_provider(
    State(state): State<AppState>,
    auth: AuthUser,
    Path(household_id): Path<Uuid>,
) -> AppResult<StatusCode> {
    require_enabled(&state)?;
    auth.require_write()?;
    auth.require_device("turn off receipt scanning")?;
    auth.require_owner(&state, household_id, "turn off receipt scanning")
        .await?;
    let result = sqlx::query("DELETE FROM household_receipt_provider WHERE household_id = ?")
        .bind(household_id.to_string())
        .execute(&state.db.write)
        .await?;
    if result.rows_affected() > 0 {
        tracing::info!(%household_id, user_id = %auth.user_id, "receipt scanning removed");
        notify_household_changed(&state, household_id).await?;
    }
    Ok(StatusCode::NO_CONTENT)
}

/// `GET /api/v1/households/{household_id}/receipt-provider/models`
#[utoipa::path(
    get, path = "/api/v1/households/{household_id}/receipt-provider/models", summary = "Models that can read receipts", tag = "receipts",
    security(("bearer" = [])), params(("household_id" = Uuid, Path, description = "Household ID")),
    description = "Owner only. OpenRouter's models that accept images and support structured outputs (no `:free` variants), \
recommended ones first (the default first of all), the rest by name. Each with an estimated cost per receipt. \
OpenRouter's list is cached for an hour.",
    responses(
        (status = 200, body = Vec<ReceiptModel>),
        (status = 401, description = ERRORS_401_404, body = tasky_api::ErrorBody),
        (status = 403, description = "`forbidden`: not the owner", body = tasky_api::ErrorBody),
        (status = 404, description = "Household not found or not a member, or receipt scanning is turned off on this server", body = tasky_api::ErrorBody),
        (status = 503, description = "`provider_unavailable`: OpenRouter couldn't be reached", body = tasky_api::ErrorBody),
    )
)]
pub async fn models(
    State(state): State<AppState>,
    auth: AuthUser,
    Path(household_id): Path<Uuid>,
) -> AppResult<Json<Vec<ReceiptModel>>> {
    require_enabled(&state)?;
    auth.require_owner(&state, household_id, "choose the receipt model")
        .await?;
    let all = state.receipts.model_list().await?;
    Ok(Json(model_choices(&all)))
}

/// Suitable models, recommended ones first in [`RECOMMENDED_MODELS`] order, then by name.
pub fn model_choices(all: &[Model]) -> Vec<ReceiptModel> {
    let rank = |id: &str| RECOMMENDED_MODELS.iter().position(|r| *r == id);
    let mut models: Vec<&Model> = all.iter().filter(|m| m.suitable()).collect();
    models.sort_by(|a, b| {
        let key = |m: &Model| (rank(&m.id).unwrap_or(usize::MAX), m.name.to_lowercase());
        key(a).cmp(&key(b)).then_with(|| a.id.cmp(&b.id))
    });
    models.dedup_by(|a, b| a.id == b.id);
    models
        .into_iter()
        .map(|m| {
            let rank = rank(&m.id);
            ReceiptModel {
                id: m.id.clone(),
                name: if m.name.is_empty() {
                    m.id.clone()
                } else {
                    m.name.clone()
                },
                recommended: rank.is_some(),
                suggested_fallback: rank
                    .map(|i| RECOMMENDED_MODELS[(i + 1) % RECOMMENDED_MODELS.len()].to_owned()),
                cost_per_receipt_usd: m.cost_per_receipt_usd(),
            }
        })
        .collect()
}

/// `POST /api/v1/households/{household_id}/receipt-provider/test`
#[utoipa::path(
    post, path = "/api/v1/households/{household_id}/receipt-provider/test", summary = "Try the setup on a sample receipt", tag = "receipts",
    security(("bearer" = [])), params(("household_id" = Uuid, Path, description = "Household ID")),
    description = "Owner only. Reads the sample receipt bundled with the server (a REWE receipt with 44 lines) with the \
household's stored key and model and compares the result with its known lines. `ok`: every line and the total right. \
Costs one receipt on the household's key and counts towards the hourly limit.",
    responses(
        (status = 200, body = ReceiptProviderTestResult),
        (status = 401, description = ERRORS_401_404, body = tasky_api::ErrorBody),
        (status = 403, description = "`forbidden`: not the owner; `read_only_token`", body = tasky_api::ErrorBody),
        (status = 404, description = "Household not found or not a member, or receipt scanning is turned off on this server", body = tasky_api::ErrorBody),
        (status = 409, description = "`receipt_scanning_not_configured`; `busy`: another receipt of the household is being read", body = tasky_api::ErrorBody),
        (status = 422, description = "`provider_key_invalid`, `provider_credits_exhausted`, `model_unavailable`", body = tasky_api::ErrorBody),
        (status = 429, description = "`rate_limited`: too many receipts this hour", body = tasky_api::ErrorBody),
        (status = 503, description = "`provider_unavailable`: OpenRouter or the model provider failed, also after a retry", body = tasky_api::ErrorBody),
    )
)]
pub async fn test(
    State(state): State<AppState>,
    auth: AuthUser,
    Path(household_id): Path<Uuid>,
) -> AppResult<Json<ReceiptProviderTestResult>> {
    require_enabled(&state)?;
    auth.require_write()?;
    auth.require_owner(&state, household_id, "test receipt scanning")
        .await?;
    let truth = &*sample::TRUTH;
    let started = Instant::now();
    let (score, elapsed) = match scan(&state, household_id, sample::JPEG).await {
        Ok((draft, elapsed)) => (sample::score(&draft, truth), elapsed),
        Err(AppError::Api(ErrorCode::ReceiptUnreadable, _)) => (
            sample::Score {
                lines_matched: 0,
                lines_expected: truth.lines.len(),
                ok: false,
            },
            started.elapsed(),
        ),
        Err(e) => return Err(e),
    };
    tracing::info!(%household_id, ok = score.ok, lines_matched = score.lines_matched, "receipt scanning tested");
    Ok(Json(ReceiptProviderTestResult {
        ok: score.ok,
        lines_matched: score.lines_matched as i32,
        lines_expected: score.lines_expected as i32,
        seconds: (elapsed.as_secs_f64() * 10.0).round() / 10.0,
    }))
}

/// `POST /api/v1/households/{household_id}/receipts/parse`
#[utoipa::path(
    post, path = "/api/v1/households/{household_id}/receipts/parse", summary = "Read a receipt photo", tag = "receipts",
    security(("bearer" = [])), params(("household_id" = Uuid, Path, description = "Household ID")),
    description = "Any member. The body is the photo as JPEG (at most 4 MB; scale it down to about 2,000 pixels on the long side). \
It is sent to OpenRouter and the model the household owner chose, and not stored by Tasky. Returns the lines as a draft: \
**nothing is saved**; show it for review, then save an expense with lines as usual. One receipt at a time per household, \
about 30 an hour. Takes up to a few minutes in the worst case (one retry after a temporary failure).",
    request_body(content = Vec<u8>, content_type = "image/jpeg", description = "The receipt photo"),
    responses(
        (status = 200, body = ReceiptDraft),
        (status = 400, description = "`validation`: not a JPEG or empty", body = tasky_api::ErrorBody),
        (status = 401, description = ERRORS_401_404, body = tasky_api::ErrorBody),
        (status = 403, description = "`read_only_token`", body = tasky_api::ErrorBody),
        (status = 404, description = "Household not found or not a member, or receipt scanning is turned off on this server", body = tasky_api::ErrorBody),
        (status = 409, description = "`receipt_scanning_not_configured`: the owner hasn't set it up; `busy`: another receipt of the household is being read", body = tasky_api::ErrorBody),
        (status = 413, description = "`payload_too_large`: the photo is over 4 MB", body = tasky_api::ErrorBody),
        (status = 422, description = "`receipt_unreadable`: the model's answer couldn't be read; `provider_key_invalid`, `provider_credits_exhausted`, `model_unavailable`: the owner must fix the setup", body = tasky_api::ErrorBody),
        (status = 429, description = "`rate_limited`: too many receipts this hour", body = tasky_api::ErrorBody),
        (status = 503, description = "`provider_unavailable`: OpenRouter or the model provider failed, also after a retry", body = tasky_api::ErrorBody),
    )
)]
pub async fn parse(
    State(state): State<AppState>,
    auth: AuthUser,
    Path(household_id): Path<Uuid>,
    body: Result<Bytes, BytesRejection>,
) -> AppResult<Json<ReceiptDraft>> {
    require_enabled(&state)?;
    auth.require_write()?;
    auth.require_member(&state, household_id).await?;
    let photo = body.map_err(|e| {
        if e.status() == StatusCode::PAYLOAD_TOO_LARGE {
            AppError::new(
                ErrorCode::PayloadTooLarge,
                format!(
                    "the photo must be at most {} MB",
                    MAX_PHOTO_BYTES / 1024 / 1024
                ),
            )
        } else {
            AppError::new(ErrorCode::BadRequest, e.body_text())
        }
    })?;
    if !photo.starts_with(&[0xFF, 0xD8, 0xFF]) {
        return Err(AppError::validation("the photo must be a JPEG"));
    }
    let (draft, _) = scan(&state, household_id, &photo).await?;
    Ok(Json(draft))
}
