//! REST API for scripts and LLM tools: `/api/v1/households/{household_id}/{meals,items,lists,plan,categories}`.
//!
//! Reads are plain views of the synced entities (no HLCs, no tombstones). Every write becomes
//! ordinary sync ops: the server mints HLCs ([`crate::hlc::Clock`]), applies them with
//! [`sync::apply_ops`] (same validation, seqs and item dedup as for the app) in one write
//! transaction, and signals the household's live channel, so phones pick the change up at once.

pub mod items;
pub mod lists;
pub mod meals;
pub mod plan;

use std::collections::HashMap;

use axum::{
    Json,
    extract::{FromRequest, Request},
};
use serde::de::DeserializeOwned;
use sqlx::{Sqlite, SqliteConnection, Transaction};
use tasky_api::{
    EntityData, EntityKind, ErrorCode, ItemData, ItemField, LiveEventKind, Op, OpAction,
    RejectCode, RejectedOp,
};
use uuid::Uuid;

use crate::{
    AppState,
    auth::AuthUser,
    error::{AppError, AppResult},
    sync::{self, Ctx},
    util::{normalize_name, now_ms, parse_uuid},
};

/// Path segments after `/households/{household_id}/` served by this module. Requests to them
/// may leave out the version header (see `version.rs`).
pub const RESOURCES: &[&str] = &["meals", "items", "lists", "plan", "categories"];

/// JSON body whose decoding errors come back as `400 bad_request` with the usual error body.
pub struct Body<T>(pub T);

impl<S: Send + Sync, T: DeserializeOwned> FromRequest<S> for Body<T> {
    type Rejection = AppError;

    async fn from_request(req: Request, state: &S) -> AppResult<Self> {
        match Json::<T>::from_request(req, state).await {
            Ok(Json(value)) => Ok(Body(value)),
            Err(e) => Err(AppError::new(ErrorCode::BadRequest, e.body_text())),
        }
    }
}

/// Decodes a JSON value, turning errors into `400 bad_request` that say where.
pub fn decode<T: DeserializeOwned>(value: serde_json::Value, what: &str) -> AppResult<T> {
    serde_json::from_value(value)
        .map_err(|e| AppError::new(ErrorCode::BadRequest, format!("{what}: {e}")))
}

/// Trims an optional text and drops it if empty, like the app does.
pub fn clean(text: Option<String>) -> Option<String> {
    text.map(|t| t.trim().to_owned()).filter(|t| !t.is_empty())
}

// ───────────────────────────── Reading ─────────────────────────────

/// All live entities of a kind, in ID order (creation order for UUIDv7 IDs).
pub async fn all<T: DeserializeOwned>(
    conn: &mut SqliteConnection,
    household_id: Uuid,
    kind: EntityKind,
) -> AppResult<Vec<(Uuid, T)>> {
    let rows: Vec<(String, String)> = sqlx::query_as(
        "SELECT id, data FROM entities
         WHERE household_id = ? AND kind = ? AND deleted = 0 ORDER BY id",
    )
    .bind(household_id.to_string())
    .bind(kind.as_str())
    .fetch_all(&mut *conn)
    .await?;
    rows.into_iter()
        .map(|(id, data)| Ok((parse_uuid(&id)?, serde_json::from_str(&data)?)))
        .collect()
}

/// One live entity of a kind, or `404 not_found`.
pub async fn one<T: DeserializeOwned>(
    conn: &mut SqliteConnection,
    household_id: Uuid,
    id: Uuid,
    kind: EntityKind,
) -> AppResult<T> {
    let row: Option<(String,)> = sqlx::query_as(
        "SELECT data FROM entities
         WHERE id = ? AND household_id = ? AND kind = ? AND deleted = 0",
    )
    .bind(id.to_string())
    .bind(household_id.to_string())
    .bind(kind.as_str())
    .fetch_optional(&mut *conn)
    .await?;
    match row {
        Some((data,)) => Ok(serde_json::from_str(&data)?),
        None => Err(AppError::not_found(format!("{} not found", kind.as_str()))),
    }
}

/// Names of all items, deleted ones included (something may still refer to them).
pub async fn item_names(
    conn: &mut SqliteConnection,
    household_id: Uuid,
) -> AppResult<HashMap<Uuid, String>> {
    let rows: Vec<(String, String)> = sqlx::query_as(
        "SELECT id, json_extract(data, '$.name') FROM entities
         WHERE household_id = ? AND kind = 'item'",
    )
    .bind(household_id.to_string())
    .fetch_all(&mut *conn)
    .await?;
    rows.into_iter()
        .map(|(id, name)| Ok((parse_uuid(&id)?, name)))
        .collect()
}

/// Opens a read transaction after checking membership, so a response comes from one snapshot.
pub async fn read(
    state: &AppState,
    auth: &AuthUser,
    household_id: Uuid,
) -> AppResult<Transaction<'static, Sqlite>> {
    auth.require_member(state, household_id).await?;
    Ok(state.db.read.begin().await?)
}

// ───────────────────────────── Writing ─────────────────────────────

/// A set of changes made through the REST API: one write transaction in which every change is
/// applied as a sync op right away, so later steps see earlier ones.
pub struct Writer<'a> {
    state: &'a AppState,
    tx: Transaction<'static, Sqlite>,
    ctx: Ctx,
    changed: bool,
}

impl<'a> Writer<'a> {
    /// Checks membership and write access, then starts the transaction.
    pub async fn begin(
        state: &'a AppState,
        auth: &AuthUser,
        household_id: Uuid,
    ) -> AppResult<Writer<'a>> {
        auth.require_member(state, household_id).await?;
        auth.require_write()?;
        Ok(Writer {
            state,
            tx: state.db.write.begin().await?,
            ctx: Ctx {
                household_id,
                user_id: auth.user_id,
                now_ms: now_ms(),
            },
            changed: false,
        })
    }

    pub fn household_id(&self) -> Uuid {
        self.ctx.household_id
    }

    /// The transaction, for reads that must see this writer's changes.
    pub fn conn(&mut self) -> &mut SqliteConnection {
        &mut self.tx
    }

    /// Newest HLC on an entity (its existence or any field), so a new op can beat it.
    async fn newest_clock(&mut self, id: Uuid) -> AppResult<Option<String>> {
        let row: Option<(String, String)> =
            sqlx::query_as("SELECT alive_hlc, clocks FROM entities WHERE id = ?")
                .bind(id.to_string())
                .fetch_optional(&mut *self.tx)
                .await?;
        let Some((alive, clocks)) = row else {
            return Ok(None);
        };
        let clocks: HashMap<String, String> = serde_json::from_str(&clocks)?;
        Ok(clocks.into_values().chain([alive]).max())
    }

    /// Applies one op to `entity_id`. A rejection aborts the whole request; `what` says which
    /// part of the input caused it.
    pub async fn apply(&mut self, entity_id: Uuid, action: OpAction, what: &str) -> AppResult<()> {
        let floor = self.newest_clock(entity_id).await?;
        let op = Op {
            entity_id,
            hlc: self.state.clock.after(floor.as_deref()),
            action,
        };
        let outcome = sync::apply_ops(&mut self.tx, &self.ctx, std::slice::from_ref(&op)).await?;
        if let Some(rejected) = outcome.rejected.into_iter().next() {
            return Err(rejection(rejected, what));
        }
        self.changed |= outcome.changed;
        Ok(())
    }

    /// Creates an entity with a new ID and returns the ID.
    pub async fn create(&mut self, data: EntityData, what: &str) -> AppResult<Uuid> {
        let id = Uuid::now_v7();
        self.apply(id, OpAction::Create(data), what).await?;
        Ok(id)
    }

    pub async fn delete(&mut self, id: Uuid, kind: EntityKind, what: &str) -> AppResult<()> {
        self.apply(id, OpAction::Delete(kind), what).await
    }

    /// Finds a live item by name (ignoring case and spaces) or creates it. Like the app, an
    /// existing item gets `default_unit` / `category_id` only where it has none yet.
    /// Returns the item ID and whether it was created.
    pub async fn resolve_item(
        &mut self,
        name: &str,
        default_unit: Option<String>,
        category_id: Option<Uuid>,
        what: &str,
    ) -> AppResult<(Uuid, bool)> {
        let name = name.trim();
        if name.is_empty() {
            return Err(AppError::validation(format!(
                "{what}: item name must not be empty"
            )));
        }
        let default_unit = clean(default_unit);
        let existing = sync::find_item_by_name(&mut self.tx, &self.ctx, &normalize_name(name))
            .await
            .map_err(AppError::from)?;
        let Some(id) = existing else {
            let data = EntityData::Item(ItemData {
                name: name.to_owned(),
                category: None,
                default_unit,
                category_id,
            });
            return Ok((self.create(data, what).await?, true));
        };
        let item: ItemData = one(&mut self.tx, self.ctx.household_id, id, EntityKind::Item).await?;
        if item.category_id.is_none() && category_id.is_some() {
            let set = OpAction::SetItem(ItemField::CategoryId(category_id));
            self.apply(id, set, what).await?;
        }
        if item.default_unit.is_none() && default_unit.is_some() {
            let set = OpAction::SetItem(ItemField::DefaultUnit(default_unit));
            self.apply(id, set, what).await?;
        }
        Ok((id, false))
    }

    /// Commits and, if anything changed, tells connected apps to sync.
    pub async fn commit(mut self) -> AppResult<()> {
        let cursor = sync::current_seq(&mut self.tx, self.ctx.household_id).await?;
        self.tx.commit().await?;
        if self.changed {
            self.state
                .live
                .publish(self.ctx.household_id, LiveEventKind::Changed, cursor);
        }
        Ok(())
    }
}

fn rejection(rejected: RejectedOp, what: &str) -> AppError {
    let message = format!("{what}: {}", rejected.message);
    match rejected.code {
        RejectCode::NotFound => AppError::not_found(message),
        RejectCode::Validation | RejectCode::InvalidReference | RejectCode::KindMismatch => {
            AppError::validation(message)
        }
        RejectCode::InvalidHlc | RejectCode::ClockSkew => {
            AppError::Internal(anyhow::anyhow!("server HLC rejected: {message}"))
        }
    }
}
