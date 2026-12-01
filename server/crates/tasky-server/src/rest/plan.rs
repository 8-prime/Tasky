//! `/households/{household_id}/plan`: the meal plan.

use std::collections::HashMap;

use axum::{
    Json,
    extract::{Path, Query, State, rejection::QueryRejection},
    http::StatusCode,
};
use chrono::NaiveDate;
use serde::Deserialize;
use sqlx::SqliteConnection;
use tasky_api::{
    ContributionData, EntityData, EntityKind, ErrorCode, MealData, MealSlot, PlanEntryData,
    rest::{NewPlanEntry, PlanEntry},
};
use uuid::Uuid;

use super::{Body, Writer, all, clean, one, read};
use crate::{
    AppState,
    auth::AuthUser,
    error::{AppError, AppResult},
};

/// Longest range `GET /plan` returns, in days.
pub const MAX_RANGE_DAYS: i64 = 366;

/// Query of `GET /plan`.
#[derive(Debug, Deserialize, utoipa::IntoParams)]
#[into_params(parameter_in = Query)]
pub struct PlanRange {
    /// First day, `YYYY-MM-DD`.
    pub from: String,
    /// Last day (inclusive), `YYYY-MM-DD`. At most 366 days after `from`.
    pub to: String,
}

fn slot_rank(slot: MealSlot) -> u8 {
    match slot {
        MealSlot::Breakfast => 0,
        MealSlot::Lunch => 1,
        MealSlot::Dinner => 2,
    }
}

async fn meal_names(
    conn: &mut SqliteConnection,
    household_id: Uuid,
) -> AppResult<HashMap<Uuid, String>> {
    Ok(all::<MealData>(conn, household_id, EntityKind::Meal)
        .await?
        .into_iter()
        .map(|(id, m)| (id, m.name))
        .collect())
}

fn view(id: Uuid, e: PlanEntryData, meals: &HashMap<Uuid, String>) -> PlanEntry {
    PlanEntry {
        id,
        meal_name: e.meal_id.and_then(|m| meals.get(&m).cloned()),
        date: e.date,
        slot: e.slot,
        meal_id: e.meal_id,
        free_text: e.free_text,
        servings: e.servings,
        owner_user_id: e.owner_user_id,
        note: e.note,
    }
}

fn parse_date(value: &str, field: &str) -> AppResult<NaiveDate> {
    NaiveDate::parse_from_str(value, "%Y-%m-%d")
        .map_err(|_| AppError::validation(format!("{field} must be YYYY-MM-DD")))
}

/// `GET /households/{household_id}/plan?from=…&to=…`
#[utoipa::path(
    get, path = "/api/v1/households/{household_id}/plan", tag = "plan",
    summary = "List planned meals in a date range",
    security(("bearer" = [])),
    params(("household_id" = Uuid, Path, description = "Household ID"), PlanRange),
    responses(
        (status = 200, description = "Entries sorted by date and slot", body = Vec<PlanEntry>),
        (status = 400, body = tasky_api::ErrorBody),
        (status = 401, body = tasky_api::ErrorBody),
        (status = 404, description = "Household not found or not a member", body = tasky_api::ErrorBody),
    )
)]
pub async fn list(
    State(state): State<AppState>,
    auth: AuthUser,
    Path(household_id): Path<Uuid>,
    range: Result<Query<PlanRange>, QueryRejection>,
) -> AppResult<Json<Vec<PlanEntry>>> {
    let Query(range) = range.map_err(|e| AppError::new(ErrorCode::BadRequest, e.body_text()))?;
    let from = parse_date(&range.from, "from")?;
    let to = parse_date(&range.to, "to")?;
    if to < from || (to - from).num_days() > MAX_RANGE_DAYS {
        return Err(AppError::validation(format!(
            "to must be from 0 to {MAX_RANGE_DAYS} days after from"
        )));
    }
    let mut tx = read(&state, &auth, household_id).await?;
    let meals = meal_names(&mut tx, household_id).await?;
    let mut entries: Vec<PlanEntry> =
        all::<PlanEntryData>(&mut tx, household_id, EntityKind::PlanEntry)
            .await?
            .into_iter()
            .filter(|(_, e)| {
                NaiveDate::parse_from_str(&e.date, "%Y-%m-%d").is_ok_and(|d| d >= from && d <= to)
            })
            .map(|(id, e)| view(id, e, &meals))
            .collect();
    entries.sort_by(|a, b| {
        (&a.date, slot_rank(a.slot), a.id).cmp(&(&b.date, slot_rank(b.slot), b.id))
    });
    Ok(Json(entries))
}

/// `POST /households/{household_id}/plan`
#[utoipa::path(
    post, path = "/api/v1/households/{household_id}/plan", tag = "plan",
    summary = "Plan a meal",
    description = "Needs `meal_id` (from `GET /meals`) or `free_text`. `owner_user_id` null \
plans it for the whole household. Adding its ingredients to the grocery list is left to the app.",
    security(("bearer" = [])),
    params(("household_id" = Uuid, Path, description = "Household ID")),
    request_body = NewPlanEntry,
    responses(
        (status = 201, body = PlanEntry),
        (status = 400, body = tasky_api::ErrorBody),
        (status = 401, body = tasky_api::ErrorBody),
        (status = 403, description = "`read_only_token`", body = tasky_api::ErrorBody),
        (status = 404, description = "Household not found or not a member", body = tasky_api::ErrorBody),
    )
)]
pub async fn create(
    State(state): State<AppState>,
    auth: AuthUser,
    Path(household_id): Path<Uuid>,
    Body(input): Body<NewPlanEntry>,
) -> AppResult<(StatusCode, Json<PlanEntry>)> {
    let mut w = Writer::begin(&state, &auth, household_id).await?;
    let data = PlanEntryData {
        date: input.date.trim().to_owned(),
        slot: input.slot,
        owner_user_id: input.owner_user_id,
        meal_id: input.meal_id,
        free_text: clean(input.free_text),
        servings: input.servings,
        note: clean(input.note),
    };
    let id = w.create(EntityData::PlanEntry(data), "plan entry").await?;
    let entry: PlanEntryData = one(w.conn(), household_id, id, EntityKind::PlanEntry).await?;
    let meals = meal_names(w.conn(), household_id).await?;
    w.commit().await?;
    Ok((StatusCode::CREATED, Json(view(id, entry, &meals))))
}

/// `DELETE /households/{household_id}/plan/{entry_id}`
#[utoipa::path(
    delete, path = "/api/v1/households/{household_id}/plan/{entry_id}", tag = "plan",
    summary = "Remove a planned meal",
    description = "Also removes what it put on a list and isn't checked off yet, as in the app.",
    security(("bearer" = [])),
    params(
        ("household_id" = Uuid, Path, description = "Household ID"),
        ("entry_id" = Uuid, Path, description = "Plan entry ID"),
    ),
    responses(
        (status = 204, description = "Deleted"),
        (status = 401, body = tasky_api::ErrorBody),
        (status = 403, description = "`read_only_token`", body = tasky_api::ErrorBody),
        (status = 404, description = "No such plan entry or household", body = tasky_api::ErrorBody),
    )
)]
pub async fn delete(
    State(state): State<AppState>,
    auth: AuthUser,
    Path((household_id, entry_id)): Path<(Uuid, Uuid)>,
) -> AppResult<StatusCode> {
    let mut w = Writer::begin(&state, &auth, household_id).await?;
    let _: PlanEntryData = one(w.conn(), household_id, entry_id, EntityKind::PlanEntry).await?;
    let contributions =
        all::<ContributionData>(w.conn(), household_id, EntityKind::Contribution).await?;
    for (id, _) in contributions
        .into_iter()
        .filter(|(_, c)| c.plan_entry_id == Some(entry_id) && !c.purchased)
    {
        w.delete(id, EntityKind::Contribution, "contribution")
            .await?;
    }
    w.delete(entry_id, EntityKind::PlanEntry, "plan entry")
        .await?;
    w.commit().await?;
    Ok(StatusCode::NO_CONTENT)
}
