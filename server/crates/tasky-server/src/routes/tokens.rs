//! API tokens for scripts and LLM tools. They are sessions of kind `api`, so every route that
//! takes a bearer token accepts them. Only a signed-in device can manage them.

use axum::{
    Json,
    extract::{Path, State},
    http::StatusCode,
};
use tasky_api::{ApiToken, CreateApiTokenRequest, CreateApiTokenResponse, SessionKind};
use uuid::Uuid;

use crate::{
    AppState,
    auth::{AuthUser, insert_session, validate_name},
    error::{AppError, AppResult},
    util::{now_ms, parse_uuid},
};

/// Longest token name.
pub const MAX_TOKEN_NAME: usize = 100;

/// `POST /api/v1/tokens`
#[utoipa::path(
    post, path = "/api/v1/tokens", summary = "Create an API token", tag = "tokens", security(("bearer" = [])),
    description = "Creates an API token. The token is returned only here. Needs a device session (the app).",
    request_body = CreateApiTokenRequest,
    responses((status = 200, body = CreateApiTokenResponse), (status = 400, description = "Invalid input (`validation`, `bad_request`)", body = tasky_api::ErrorBody), (status = 401, description = "Missing, unknown or revoked token", body = tasky_api::ErrorBody), (status = 403, description = "`forbidden`: not allowed with an API token", body = tasky_api::ErrorBody))
)]
pub async fn create(
    State(state): State<AppState>,
    auth: AuthUser,
    Json(req): Json<CreateApiTokenRequest>,
) -> AppResult<Json<CreateApiTokenResponse>> {
    auth.require_device("create API tokens")?;
    let name = validate_name(&req.name, "token name", MAX_TOKEN_NAME)?;
    let mut conn = state.db.write.acquire().await?;
    let (id, token) = insert_session(
        &mut conn,
        auth.user_id,
        &name,
        SessionKind::Api,
        req.read_only,
    )
    .await?;
    let now = now_ms();
    tracing::info!(user_id = %auth.user_id, token_id = %id, "API token created");
    Ok(Json(CreateApiTokenResponse {
        token,
        api_token: ApiToken {
            id,
            name,
            read_only: req.read_only,
            created_at_ms: now,
            last_seen_at_ms: now,
        },
    }))
}

/// `GET /api/v1/tokens`: the caller's API tokens, newest first.
#[utoipa::path(
    get, path = "/api/v1/tokens", summary = "List API tokens", tag = "tokens", security(("bearer" = [])),
    responses((status = 200, body = Vec<ApiToken>), (status = 401, description = "Missing, unknown or revoked token", body = tasky_api::ErrorBody), (status = 403, description = "`forbidden`: not allowed with an API token", body = tasky_api::ErrorBody))
)]
pub async fn list(State(state): State<AppState>, auth: AuthUser) -> AppResult<Json<Vec<ApiToken>>> {
    auth.require_device("list API tokens")?;
    let rows: Vec<(String, String, bool, i64, i64)> = sqlx::query_as(
        "SELECT id, device_name, read_only, created_at, last_seen_at FROM sessions
         WHERE user_id = ? AND kind = 'api' ORDER BY created_at DESC",
    )
    .bind(auth.user_id.to_string())
    .fetch_all(&state.db.read)
    .await?;
    let tokens = rows
        .into_iter()
        .map(|(id, name, read_only, created_at_ms, last_seen_at_ms)| {
            Ok(ApiToken {
                id: parse_uuid(&id)?,
                name,
                read_only,
                created_at_ms,
                last_seen_at_ms,
            })
        })
        .collect::<anyhow::Result<_>>()?;
    Ok(Json(tokens))
}

/// `DELETE /api/v1/tokens/{token_id}`: revokes one of the caller's API tokens.
#[utoipa::path(
    delete, path = "/api/v1/tokens/{token_id}", summary = "Revoke an API token", tag = "tokens", security(("bearer" = [])),
    params(("token_id" = Uuid, Path, description = "API token ID")),
    responses((status = 204, description = "Revoked"), (status = 401, description = "Missing, unknown or revoked token", body = tasky_api::ErrorBody), (status = 403, description = "`forbidden`: not allowed with an API token", body = tasky_api::ErrorBody), (status = 404, body = tasky_api::ErrorBody))
)]
pub async fn revoke(
    State(state): State<AppState>,
    auth: AuthUser,
    Path(token_id): Path<Uuid>,
) -> AppResult<StatusCode> {
    auth.require_device("revoke API tokens")?;
    let result = sqlx::query("DELETE FROM sessions WHERE id = ? AND user_id = ? AND kind = 'api'")
        .bind(token_id.to_string())
        .bind(auth.user_id.to_string())
        .execute(&state.db.write)
        .await?;
    if result.rows_affected() == 0 {
        return Err(AppError::not_found("API token not found"));
    }
    Ok(StatusCode::NO_CONTENT)
}
