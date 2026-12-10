use argon2::{
    Argon2,
    password_hash::{PasswordHasher, PasswordVerifier, phc::PasswordHash},
};
use axum::{
    extract::{FromRequestParts, OptionalFromRequestParts},
    http::request::Parts,
};
use sqlx::SqliteConnection;
use tasky_api::{ErrorCode, Household, SessionKind};
use uuid::Uuid;

use crate::{
    AppState,
    error::{AppError, AppResult},
    util::{now_ms, parse_uuid, random_token, sha256_hex},
};

pub const MIN_PASSWORD_LEN: usize = 8;
const LAST_SEEN_RESOLUTION_MS: i64 = 60 * 60 * 1000;

pub async fn hash_password(password: String) -> AppResult<String> {
    tokio::task::spawn_blocking(move || {
        Argon2::default()
            .hash_password(password.as_bytes())
            .map(|h| h.to_string())
            .map_err(|e| anyhow::anyhow!("hashing password: {e}"))
    })
    .await
    .map_err(anyhow::Error::from)?
    .map_err(AppError::from)
}

pub async fn verify_password(password: String, hash: String) -> AppResult<bool> {
    let ok = tokio::task::spawn_blocking(move || {
        PasswordHash::new(&hash)
            .map(|parsed| {
                Argon2::default()
                    .verify_password(password.as_bytes(), &parsed)
                    .is_ok()
            })
            .unwrap_or(false)
    })
    .await
    .map_err(anyhow::Error::from)?;
    Ok(ok)
}

/// Prefix of app session tokens.
pub const SESSION_TOKEN_PREFIX: &str = "tsk_s_";
/// Prefix of API tokens. The version check uses it to tell API clients from apps without a
/// database lookup (see `version.rs`); what a token may do always comes from the database.
pub const API_TOKEN_PREFIX: &str = "tsk_a_";

/// Creates a session for `user_id` and returns the bearer token (only its hash is stored).
pub async fn create_session(
    conn: &mut SqliteConnection,
    user_id: Uuid,
    device_name: &str,
) -> AppResult<String> {
    let (_, token) = insert_session(
        conn,
        user_id,
        &clean_device_name(device_name),
        SessionKind::Device,
        false,
    )
    .await?;
    Ok(token)
}

/// Stores a new session or API token and returns its ID and bearer token.
pub async fn insert_session(
    conn: &mut SqliteConnection,
    user_id: Uuid,
    name: &str,
    kind: SessionKind,
    read_only: bool,
) -> AppResult<(Uuid, String)> {
    let prefix = match kind {
        SessionKind::Device => SESSION_TOKEN_PREFIX,
        SessionKind::Api => API_TOKEN_PREFIX,
    };
    let token = random_token(prefix, 32);
    let id = Uuid::now_v7();
    let now = now_ms();
    sqlx::query(
        "INSERT INTO sessions (id, user_id, token_hash, device_name, created_at, last_seen_at, kind, read_only)
         VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
    )
    .bind(id.to_string())
    .bind(user_id.to_string())
    .bind(sha256_hex(&token))
    .bind(name)
    .bind(now)
    .bind(now)
    .bind(session_kind_str(kind))
    .bind(read_only)
    .execute(&mut *conn)
    .await?;
    Ok((id, token))
}

pub fn session_kind_str(kind: SessionKind) -> &'static str {
    match kind {
        SessionKind::Device => "device",
        SessionKind::Api => "api",
    }
}

pub fn parse_session_kind(kind: &str) -> SessionKind {
    match kind {
        "api" => SessionKind::Api,
        _ => SessionKind::Device,
    }
}

fn clean_device_name(name: &str) -> String {
    let name = name.trim();
    if name.is_empty() {
        "Unknown device".to_owned()
    } else {
        name.chars().take(100).collect()
    }
}

pub async fn households_of(
    conn: &mut SqliteConnection,
    user_id: Uuid,
) -> AppResult<Vec<Household>> {
    let rows: Vec<(String, String)> = sqlx::query_as(
        "SELECT h.id, h.name FROM households h
         JOIN memberships m ON m.household_id = h.id
         WHERE m.user_id = ? ORDER BY m.joined_at",
    )
    .bind(user_id.to_string())
    .fetch_all(&mut *conn)
    .await?;
    rows.into_iter()
        .map(|(id, name)| {
            Ok(Household {
                id: parse_uuid(&id)?,
                name,
            })
        })
        .collect()
}

/// The bearer token of a request, if any.
pub fn bearer_token(headers: &axum::http::HeaderMap) -> Option<&str> {
    headers
        .get(axum::http::header::AUTHORIZATION)
        .and_then(|v| v.to_str().ok())
        .and_then(|v| v.strip_prefix("Bearer "))
        .map(str::trim)
}

/// An authenticated request (from `Authorization: Bearer <token>`): an app session or an
/// API token.
#[derive(Debug, Clone, Copy)]
pub struct AuthUser {
    pub user_id: Uuid,
    pub session_id: Uuid,
    pub kind: SessionKind,
    /// Read-only API token: every write is refused with `403 read_only_token`.
    pub read_only: bool,
}

impl FromRequestParts<AppState> for AuthUser {
    type Rejection = AppError;

    async fn from_request_parts(parts: &mut Parts, state: &AppState) -> AppResult<Self> {
        let token = bearer_token(&parts.headers).ok_or_else(AppError::unauthorized)?;

        let row: Option<(String, String, i64, String, bool)> = sqlx::query_as(
            "SELECT id, user_id, last_seen_at, kind, read_only FROM sessions WHERE token_hash = ?",
        )
        .bind(sha256_hex(token))
        .fetch_optional(&state.db.read)
        .await?;
        let (session_id, user_id, last_seen, kind, read_only) =
            row.ok_or_else(AppError::unauthorized)?;

        let now = now_ms();
        if now - last_seen > LAST_SEEN_RESOLUTION_MS {
            sqlx::query("UPDATE sessions SET last_seen_at = ? WHERE id = ?")
                .bind(now)
                .bind(&session_id)
                .execute(&state.db.write)
                .await?;
        }

        Ok(AuthUser {
            user_id: parse_uuid(&user_id)?,
            session_id: parse_uuid(&session_id)?,
            kind: parse_session_kind(&kind),
            read_only,
        })
    }
}

/// `Option<AuthUser>`: `None` without a valid bearer token, for routes that don't need one.
impl OptionalFromRequestParts<AppState> for AuthUser {
    type Rejection = AppError;

    async fn from_request_parts(parts: &mut Parts, state: &AppState) -> AppResult<Option<Self>> {
        match <AuthUser as FromRequestParts<AppState>>::from_request_parts(parts, state).await {
            Ok(user) => Ok(Some(user)),
            Err(AppError::Api(ErrorCode::Unauthorized, _)) => Ok(None),
            Err(e) => Err(e),
        }
    }
}

impl AuthUser {
    pub fn is_api_token(&self) -> bool {
        self.kind == SessionKind::Api
    }

    /// Fails with `403 read_only_token` for read-only API tokens. Call before any write.
    pub fn require_write(&self) -> AppResult<()> {
        if self.read_only {
            return Err(AppError::new(
                ErrorCode::ReadOnlyToken,
                "this API token is read-only",
            ));
        }
        Ok(())
    }

    /// Fails with `403 forbidden` for API tokens: account and access management (tokens,
    /// password, profile, invites, account deletion) needs a signed-in device.
    pub fn require_device(&self, what: &str) -> AppResult<()> {
        if self.is_api_token() {
            return Err(forbidden_for_api_tokens(what));
        }
        Ok(())
    }

    /// Fails with 404 unless the user belongs to the household (so other households' IDs aren't revealed).
    pub async fn require_member(&self, state: &AppState, household_id: Uuid) -> AppResult<()> {
        let found: Option<(i64,)> =
            sqlx::query_as("SELECT 1 FROM memberships WHERE household_id = ? AND user_id = ?")
                .bind(household_id.to_string())
                .bind(self.user_id.to_string())
                .fetch_optional(&state.db.read)
                .await?;
        match found {
            Some(_) => Ok(()),
            None => Err(AppError::not_found("household not found")),
        }
    }

    /// Like [`Self::require_member`], and fails with `403 forbidden` unless the user owns the
    /// household.
    pub async fn require_owner(
        &self,
        state: &AppState,
        household_id: Uuid,
        what: &str,
    ) -> AppResult<()> {
        let role: Option<(String,)> =
            sqlx::query_as("SELECT role FROM memberships WHERE household_id = ? AND user_id = ?")
                .bind(household_id.to_string())
                .bind(self.user_id.to_string())
                .fetch_optional(&state.db.read)
                .await?;
        match role {
            Some((role,)) if role == "owner" => Ok(()),
            Some(_) => Err(AppError::new(
                ErrorCode::Forbidden,
                format!("only the household owner can {what}"),
            )),
            None => Err(AppError::not_found("household not found")),
        }
    }
}

pub fn validate_username(username: &str) -> AppResult<String> {
    let username = username.trim();
    let ok_len = (3..=32).contains(&username.chars().count());
    let ok_chars = username
        .chars()
        .all(|c| c.is_ascii_alphanumeric() || "._-".contains(c));
    if !ok_len || !ok_chars {
        return Err(AppError::validation(
            "username must be 3-32 characters of letters, digits, '.', '_' or '-'",
        ));
    }
    Ok(username.to_owned())
}

pub fn validate_password(password: &str) -> AppResult<()> {
    if password.chars().count() < MIN_PASSWORD_LEN {
        return Err(AppError::validation(format!(
            "password must be at least {MIN_PASSWORD_LEN} characters"
        )));
    }
    if password.len() > 1024 {
        return Err(AppError::validation("password is too long"));
    }
    Ok(())
}

pub fn validate_display_name(name: &str) -> AppResult<String> {
    validate_name(name, "display name", 64)
}

pub fn validate_name(name: &str, what: &str, max: usize) -> AppResult<String> {
    let name = name.trim();
    if name.is_empty() {
        return Err(AppError::validation(format!("{what} must not be empty")));
    }
    if name.chars().count() > max {
        return Err(AppError::validation(format!(
            "{what} must be at most {max} characters"
        )));
    }
    Ok(name.to_owned())
}

pub fn forbidden_for_api_tokens(what: &str) -> AppError {
    AppError::new(
        ErrorCode::Forbidden,
        format!("API tokens can't {what}; use the app"),
    )
}

pub fn invalid_credentials() -> AppError {
    AppError::new(
        ErrorCode::InvalidCredentials,
        "invalid username or password",
    )
}
