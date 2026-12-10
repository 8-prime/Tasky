pub(crate) mod account;
pub(crate) mod auth;
pub(crate) mod household;
pub(crate) mod meal_shares;
mod pages;
pub(crate) mod sync;
pub(crate) mod tokens;

use axum::{
    Json, Router,
    extract::DefaultBodyLimit,
    http::header,
    response::IntoResponse,
    routing::{delete, get, post},
};
use tasky_api::{API_VERSION, MIN_CLIENT_API_VERSION, ServerInfo};

use crate::{AppState, live, receipts, recipe_import, rest, util::now_ms, version, web};

pub fn router(state: AppState) -> Router {
    let api = Router::new()
        .route("/server-info", get(server_info))
        .route("/openapi.json", get(openapi_json))
        .route("/auth/create-household", post(auth::create_household))
        .route("/auth/join", post(auth::join))
        .route("/auth/login", post(auth::login))
        .route("/auth/logout", post(auth::logout))
        .route("/me", get(account::me).patch(account::update_me))
        .route("/me/password", post(account::change_password))
        .route("/me/delete", post(account::delete_account))
        .route("/sessions", get(account::sessions))
        .route("/sessions/{session_id}", delete(account::revoke_session))
        .route("/tokens", get(tokens::list).post(tokens::create))
        .route("/tokens/{token_id}", delete(tokens::revoke))
        .route(
            "/households/{household_id}",
            get(household::get).patch(household::update),
        )
        .route(
            "/households/{household_id}/invites",
            post(household::create_invite),
        )
        .route("/households/{household_id}/sync", post(sync::sync))
        .route("/households/{household_id}/live", get(live::live))
        .route("/recipes/parse", post(recipe_import::parse))
        .route(
            "/households/{household_id}/meal-shares",
            post(meal_shares::create),
        )
        .route(
            "/households/{household_id}/meal-shares/redeem",
            post(meal_shares::redeem),
        )
        .route(
            "/households/{household_id}/receipt-provider",
            get(receipts::get_provider)
                .put(receipts::put_provider)
                .delete(receipts::delete_provider),
        )
        .route(
            "/households/{household_id}/receipt-provider/models",
            get(receipts::models),
        )
        .route(
            "/households/{household_id}/receipt-provider/test",
            post(receipts::test),
        )
        .route(
            "/households/{household_id}/receipts/parse",
            post(receipts::parse).layer(DefaultBodyLimit::max(receipts::MAX_PHOTO_BYTES)),
        )
        // REST API for scripts and LLM tools (see rest/mod.rs).
        .route(
            "/households/{household_id}/meals",
            get(rest::meals::list).post(rest::meals::create),
        )
        .route(
            "/households/{household_id}/meals/{meal_id}",
            get(rest::meals::get)
                .patch(rest::meals::update)
                .delete(rest::meals::delete),
        )
        .route(
            "/households/{household_id}/meals/{meal_id}/pdf",
            get(rest::meals::pdf),
        )
        .route(
            "/households/{household_id}/items",
            get(rest::items::list).post(rest::items::create),
        )
        .route(
            "/households/{household_id}/categories",
            get(rest::items::categories),
        )
        .route("/households/{household_id}/lists", get(rest::lists::list))
        .route(
            "/households/{household_id}/lists/{list_id}",
            get(rest::lists::get),
        )
        .route(
            "/households/{household_id}/lists/{list_id}/entries",
            post(rest::lists::add_entry),
        )
        .route(
            "/households/{household_id}/plan",
            get(rest::plan::list).post(rest::plan::create),
        )
        .route(
            "/households/{household_id}/plan/{entry_id}",
            delete(rest::plan::delete),
        )
        .layer(axum::middleware::from_fn(version::check));

    Router::new()
        .route("/healthz", get(|| async { "ok" }))
        .route("/privacy", get(pages::privacy))
        .route(
            "/delete-account",
            get(pages::delete_account_form).post(pages::delete_account),
        )
        .nest("/api/v1", api)
        // Everything else is the web client (see `web`).
        .fallback(web::serve)
        .layer(axum::middleware::from_fn(web::browser_live_auth))
        .layer(tower_http::trace::TraceLayer::new_for_http())
        .with_state(state)
}

#[utoipa::path(
    get, path = "/api/v1/server-info", summary = "Server name and API versions", tag = "server",
    description = "No auth, and works without the version header.",
    responses((status = 200, body = ServerInfo))
)]
pub async fn server_info() -> Json<ServerInfo> {
    Json(ServerInfo {
        name: "tasky".into(),
        version: env!("CARGO_PKG_VERSION").into(),
        api_version: API_VERSION,
        min_client_api_version: Some(MIN_CLIENT_API_VERSION),
        server_time_ms: now_ms(),
    })
}

#[utoipa::path(
    get, path = "/api/v1/openapi.json", summary = "This OpenAPI spec", tag = "server",
    description = "No auth, and works without the version header.",
    responses((status = 200, description = "OpenAPI 3.1 document", content_type = "application/json"))
)]
pub async fn openapi_json() -> impl IntoResponse {
    (
        [(header::CONTENT_TYPE, "application/json")],
        crate::openapi::spec_json(),
    )
}
