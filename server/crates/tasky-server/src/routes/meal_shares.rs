//! Sharing meals between households on this server: a member creates a share code for a meal,
//! and a member of another household redeems it to get an editable copy. The copy is made
//! from the meal as it is when the code is redeemed. Later edits on either side stay separate.

use axum::{
    Json,
    extract::{Path, State},
    http::StatusCode,
};
use tasky_api::{
    CreateMealShareRequest, EntityKind, ErrorCode, MealData, MealShareResponse,
    RedeemMealShareRequest, RedeemMealShareResponse,
    rest::{NewIngredient, NewMeal},
};
use uuid::Uuid;

use crate::{
    AppState,
    auth::AuthUser,
    error::{AppError, AppResult},
    invite::{generate_invite_code, hash_invite_code},
    rest::{Body, Writer, meals, one},
    util::{now_ms, parse_uuid},
};

/// How long a share code can be redeemed.
pub const SHARE_TTL_MS: i64 = 7 * 24 * 60 * 60 * 1000;

fn invalid_code() -> AppError {
    AppError::new(
        ErrorCode::InvalidShareCode,
        "this share code is unknown or expired, or the recipe was deleted",
    )
}

/// `POST /api/v1/households/{household_id}/meal-shares`
#[utoipa::path(
    post, path = "/api/v1/households/{household_id}/meal-shares", tag = "meal-shares",
    summary = "Create a share code for a meal",
    description = "Any member of another household on this server can redeem the code (any number \
of times, for 7 days) to get their own copy of the meal. The code carries no recipe data; the copy \
is made from the meal as it is when the code is redeemed.",
    security(("bearer" = [])),
    params(("household_id" = Uuid, Path, description = "Household ID")),
    request_body = CreateMealShareRequest,
    responses(
        (status = 201, body = MealShareResponse),
        (status = 401, body = tasky_api::ErrorBody),
        (status = 403, description = "`read_only_token`", body = tasky_api::ErrorBody),
        (status = 404, description = "No such meal or household", body = tasky_api::ErrorBody),
    )
)]
pub async fn create(
    State(state): State<AppState>,
    auth: AuthUser,
    Path(household_id): Path<Uuid>,
    Body(req): Body<CreateMealShareRequest>,
) -> AppResult<(StatusCode, Json<MealShareResponse>)> {
    auth.require_member(&state, household_id).await?;
    auth.require_write()?;
    let mut tx = state.db.write.begin().await?;
    let _: MealData = one(&mut tx, household_id, req.meal_id, EntityKind::Meal).await?;
    let now = now_ms();
    sqlx::query("DELETE FROM meal_shares WHERE expires_at <= ?")
        .bind(now)
        .execute(&mut *tx)
        .await?;
    let code = generate_invite_code();
    let expires_at_ms = now + SHARE_TTL_MS;
    sqlx::query(
        "INSERT INTO meal_shares (code_hash, household_id, meal_id, created_by, created_at, expires_at)
         VALUES (?, ?, ?, ?, ?, ?)",
    )
    .bind(hash_invite_code(&code))
    .bind(household_id.to_string())
    .bind(req.meal_id.to_string())
    .bind(auth.user_id.to_string())
    .bind(now)
    .bind(expires_at_ms)
    .execute(&mut *tx)
    .await?;
    tx.commit().await?;
    Ok((
        StatusCode::CREATED,
        Json(MealShareResponse {
            code,
            expires_at_ms,
        }),
    ))
}

/// `POST /api/v1/households/{household_id}/meal-shares/redeem`
#[utoipa::path(
    post, path = "/api/v1/households/{household_id}/meal-shares/redeem", tag = "meal-shares",
    summary = "Copy a shared meal into this household",
    description = "Creates a new meal in this household from the meal the code refers to, with all \
recipe fields and ingredients. Ingredient items are matched by name (ignoring case and spaces) and \
created when missing. The copy is a normal meal: it syncs to the app and can be edited freely.",
    security(("bearer" = [])),
    params(("household_id" = Uuid, Path, description = "Household ID of the receiving household")),
    request_body = RedeemMealShareRequest,
    responses(
        (status = 201, body = RedeemMealShareResponse),
        (status = 401, body = tasky_api::ErrorBody),
        (status = 403, description = "`read_only_token`", body = tasky_api::ErrorBody),
        (status = 404, description = "`invalid_share_code`, or household not found or not a member", body = tasky_api::ErrorBody),
    )
)]
pub async fn redeem(
    State(state): State<AppState>,
    auth: AuthUser,
    Path(household_id): Path<Uuid>,
    Body(req): Body<RedeemMealShareRequest>,
) -> AppResult<(StatusCode, Json<RedeemMealShareResponse>)> {
    let mut w = Writer::begin(&state, &auth, household_id).await?;
    let row: Option<(String, String)> = sqlx::query_as(
        "SELECT household_id, meal_id FROM meal_shares WHERE code_hash = ? AND expires_at > ?",
    )
    .bind(hash_invite_code(&req.code))
    .bind(now_ms())
    .fetch_optional(w.conn())
    .await?;
    let (source_household, source_meal) = row.ok_or_else(invalid_code)?;
    let source_household = parse_uuid(&source_household)?;
    let source_meal = parse_uuid(&source_meal)?;
    // Read inside the write transaction, so the copy is one consistent snapshot.
    let meal = match meals::load_one(w.conn(), source_household, source_meal).await {
        Ok(meal) => meal,
        Err(AppError::Api(ErrorCode::NotFound, _)) => return Err(invalid_code()),
        Err(e) => return Err(e),
    };
    let name = meal.name.clone();
    let input = NewMeal {
        name: meal.name,
        default_servings: meal.default_servings,
        notes: meal.notes,
        url: meal.url,
        steps: meal.steps,
        prep_minutes: meal.prep_minutes,
        cook_minutes: meal.cook_minutes,
        image_url: meal.image_url,
        tags: meal.tags,
        course: meal.course,
        cuisine: meal.cuisine,
        diets: meal.diets,
        difficulty: meal.difficulty,
        ingredients: meal
            .ingredients
            .into_iter()
            // An ingredient whose item is gone has no name to match by.
            .filter(|i| !i.item_name.trim().is_empty())
            .map(|i| NewIngredient {
                item_name: i.item_name,
                amount: i.amount,
                unit: i.unit,
                note: i.note,
                section: i.section,
            })
            .collect(),
    };
    let meal_id = meals::create_meal(&mut w, input, "shared meal").await?;
    w.commit().await?;
    Ok((
        StatusCode::CREATED,
        Json(RedeemMealShareResponse { meal_id, name }),
    ))
}
