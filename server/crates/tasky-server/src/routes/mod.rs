mod account;
mod auth;
mod household;
mod pages;
mod sync;

use axum::{
    Json, Router,
    routing::{delete, get, post},
};
use tasky_api::{API_VERSION, MIN_CLIENT_API_VERSION, ServerInfo};

use crate::{AppState, live, util::now_ms, version, web};

pub fn router(state: AppState) -> Router {
    let api = Router::new()
        .route("/server-info", get(server_info))
        .route("/auth/create-household", post(auth::create_household))
        .route("/auth/join", post(auth::join))
        .route("/auth/login", post(auth::login))
        .route("/auth/logout", post(auth::logout))
        .route("/me", get(account::me).patch(account::update_me))
        .route("/me/password", post(account::change_password))
        .route("/me/delete", post(account::delete_account))
        .route("/sessions", get(account::sessions))
        .route("/sessions/{session_id}", delete(account::revoke_session))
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

async fn server_info() -> Json<ServerInfo> {
    Json(ServerInfo {
        name: "tasky".into(),
        version: env!("CARGO_PKG_VERSION").into(),
        api_version: API_VERSION,
        min_client_api_version: Some(MIN_CLIENT_API_VERSION),
        server_time_ms: now_ms(),
    })
}
