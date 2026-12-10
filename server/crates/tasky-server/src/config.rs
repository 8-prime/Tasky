use std::net::SocketAddr;

use clap::Args;

/// Server settings (command-line flags or `TASKY_*` environment variables).
#[derive(Debug, Clone, Args)]
pub struct Config {
    /// Address to listen on.
    #[arg(long, env = "TASKY_BIND", default_value = "0.0.0.0:8080")]
    pub bind: SocketAddr,

    /// Path to the SQLite database file (created if missing).
    #[arg(long, env = "TASKY_DATABASE", default_value = "tasky.db")]
    pub database: String,

    /// Fixed household-creation token. If unset, a random single-use token is
    /// generated at startup (and after each use) and written to the log.
    #[arg(long, env = "TASKY_SETUP_TOKEN", hide_env_values = true)]
    pub setup_token: Option<String>,

    /// How long invite codes stay valid, in hours.
    #[arg(long, env = "TASKY_INVITE_TTL_HOURS", default_value_t = 48)]
    pub invite_ttl_hours: i64,

    /// How to reach whoever runs this server (e.g. an email address). Shown on the
    /// `/privacy` and `/delete-account` pages.
    #[arg(long, env = "TASKY_CONTACT")]
    pub contact: Option<String>,

    /// Let recipe import fetch pages on loopback, private and other non-public addresses.
    /// Off by default: members could otherwise make the server reach into its own network.
    /// Only for tests or a self-hoster who imports from a recipe server on their LAN.
    #[arg(
        long,
        env = "TASKY_RECIPE_IMPORT_ALLOW_PRIVATE",
        default_value_t = false
    )]
    pub recipe_import_allow_private: bool,

    /// Let household owners set up receipt scanning (photos read by a model through
    /// OpenRouter, with the household's own key). On by default; `false` turns it off for
    /// every household.
    #[arg(
        long,
        env = "TASKY_RECEIPT_SCANNING",
        default_value_t = true,
        action = clap::ArgAction::Set
    )]
    pub receipt_scanning: bool,

    /// OpenRouter API base URL. Only for tests, which point it at a local stand-in.
    #[arg(
        long,
        env = "TASKY_OPENROUTER_BASE_URL",
        default_value = "https://openrouter.ai/api/v1",
        hide = true
    )]
    pub openrouter_base_url: String,
}
