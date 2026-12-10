//! Tasky server library: exposes [`build`] so tests can run the full app in-process.

pub mod auth;
pub mod categories;
pub mod config;
pub mod db;
pub mod deletion;
pub mod demo;
pub mod error;
pub mod hlc;
pub mod invite;
pub mod live;
pub mod openapi;
pub mod receipts;
pub mod recipe_import;
pub mod recipe_pdf;
pub mod rest;
pub mod routes;
pub mod setup_token;
pub mod sync;
pub mod util;
pub mod version;
pub mod web;

use std::sync::Arc;

use axum::Router;
use tokio::sync::watch;

pub use config::Config;

#[derive(Clone)]
pub struct AppState {
    pub db: db::Db,
    pub config: Arc<Config>,
    pub setup_token: Arc<setup_token::SetupToken>,
    pub live: Arc<live::LiveHub>,
    /// HLCs for changes made through the REST API.
    pub clock: Arc<hlc::Clock>,
    /// Receipt scanning: OpenRouter client, model list cache, per-household limits.
    pub receipts: Arc<receipts::Receipts>,
    /// Flips to `true` on shutdown so long-lived WebSocket connections close.
    pub shutdown: watch::Receiver<bool>,
}

/// Opens the database, runs migrations and builds the router.
/// Returns the state (for tests) and the sender that triggers shutdown.
pub async fn build(config: Config) -> anyhow::Result<(Router, AppState, watch::Sender<bool>)> {
    let db = db::Db::open(&config.database).await?;
    categories::upgrade_households(&db).await?;
    let (shutdown_tx, shutdown_rx) = watch::channel(false);
    let state = AppState {
        db,
        receipts: Arc::new(receipts::Receipts::new(&config.openrouter_base_url)?),
        setup_token: Arc::new(setup_token::SetupToken::new(config.setup_token.clone())),
        config: Arc::new(config),
        live: Arc::new(live::LiveHub::default()),
        clock: Arc::new(hlc::Clock::new("api")),
        shutdown: shutdown_rx,
    };
    Ok((routes::router(state.clone()), state, shutdown_tx))
}
