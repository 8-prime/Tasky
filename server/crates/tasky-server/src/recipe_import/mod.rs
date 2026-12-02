//! `POST /api/v1/recipes/parse`: reads a recipe from a web page into a draft for the client
//! to review. Nothing is saved; the client saves the meal through sync or the REST API.
//!
//! - [`fetch`]: fetching a member-supplied URL safely (public addresses only, limits).
//! - [`extract`]: schema.org `Recipe` JSON-LD → [`RecipeDraft`], with a title/image fallback.
//! - [`ingredient`]: splitting ingredient lines into amount, unit, name and note.
//! - [`html`]: the little HTML reading this needs.

pub mod extract;
pub mod fetch;
pub mod html;
pub mod ingredient;

use axum::{Json, extract::State};
use tasky_api::{ErrorCode, ParseRecipeRequest, RecipeDraft};

use crate::{
    AppState,
    auth::AuthUser,
    error::{AppError, AppResult},
    rest::Body,
};

impl From<fetch::FetchError> for AppError {
    fn from(e: fetch::FetchError) -> Self {
        use fetch::FetchError::*;
        let code = match &e {
            InvalidUrl(_) => ErrorCode::InvalidUrl,
            Blocked(_) => ErrorCode::BlockedAddress,
            Failed(_) => ErrorCode::FetchFailed,
            TooLarge => ErrorCode::TooLarge,
            NotHtml(_) => ErrorCode::NotHtml,
        };
        AppError::new(code, e.to_string())
    }
}

/// `POST /api/v1/recipes/parse`
#[utoipa::path(
    post, path = "/api/v1/recipes/parse", summary = "Read a recipe from a web page", tag = "recipes",
    security(("bearer" = [])),
    description = "Fetches the page and reads its schema.org `Recipe` (JSON-LD): name, servings, times, \
image, tags, course, cuisine, diets, steps and ingredient lines split into amount, unit, name and note. \
Pages without one give `recipe_found: false` with only the title and preview image. \
**Nothing is saved**: show the draft for review, then save it as a meal (sync, or `POST /households/{household_id}/meals` \
with `default_servings` = `servings`, `url` = `source_url`, and each ingredient as `item_name` = `name`). \
Only public `http`/`https` pages; at most 3 MB, 10 seconds and 5 redirects. Works with any token, read-only ones included.",
    request_body = ParseRecipeRequest,
    responses(
        (status = 200, body = RecipeDraft),
        (status = 400, description = "`bad_request`; `invalid_url`: not an http(s) URL, or with credentials; `blocked_address`: the URL or a redirect points to a local or private address", body = tasky_api::ErrorBody),
        (status = 401, description = "Missing, unknown or revoked token", body = tasky_api::ErrorBody),
        (status = 422, description = "`not_html`: the URL isn't a web page", body = tasky_api::ErrorBody),
        (status = 502, description = "`fetch_failed`: the page couldn't be loaded (error status, timeout, too many redirects…); `too_large`: over 3 MB", body = tasky_api::ErrorBody),
    )
)]
pub async fn parse(
    State(state): State<AppState>,
    auth: AuthUser,
    Body(req): Body<ParseRecipeRequest>,
) -> AppResult<Json<RecipeDraft>> {
    let url = fetch::parse_url(&req.url)?;
    let host = url.host_str().unwrap_or_default().to_owned();
    let result = fetch::fetch(url, state.config.recipe_import_allow_private).await;
    if let Err(e) = &result {
        tracing::info!(user_id = %auth.user_id, %host, error = %e, "recipe import failed");
    }
    let page = result?;
    let draft = tokio::task::spawn_blocking(move || extract::draft(&page.html, &page.url))
        .await
        .map_err(|e| AppError::Internal(e.into()))?;
    tracing::info!(
        user_id = %auth.user_id, %host, recipe_found = draft.recipe_found,
        ingredients = draft.ingredients.len(), steps = draft.steps.len(), "recipe imported"
    );
    Ok(Json(draft))
}
