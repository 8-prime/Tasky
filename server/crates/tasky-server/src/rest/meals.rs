//! `/households/{household_id}/meals`: the meal catalog with ingredients inline.

use std::collections::HashMap;

use axum::{
    Json,
    extract::{Path, State},
    http::StatusCode,
};
use serde_json::Value;
use sqlx::SqliteConnection;
use tasky_api::{
    EntityData, EntityKind, MealData, MealField, MealIngredientData, MealIngredientField, OpAction,
    PlanEntryData, PlanEntryField,
    rest::{CreatedMeals, Ingredient, Meal, MealUpdate, NewIngredient, NewMeal, NewMeals},
};
use uuid::Uuid;

use super::{Body, Writer, all, clean, decode, item_names, one, read};
use crate::{
    AppState,
    auth::AuthUser,
    error::{AppError, AppResult},
};

/// Most meals per `POST /meals`.
pub const MAX_MEALS_PER_REQUEST: usize = 200;
/// Most ingredients per meal in one request.
pub const MAX_INGREDIENTS: usize = 200;

/// Meals with their ingredients, sorted by name. `only` limits it to one meal.
async fn load(
    conn: &mut SqliteConnection,
    household_id: Uuid,
    only: Option<Uuid>,
) -> AppResult<Vec<Meal>> {
    let meals: Vec<(Uuid, MealData)> = match only {
        Some(id) => vec![(id, one(conn, household_id, id, EntityKind::Meal).await?)],
        None => all(conn, household_id, EntityKind::Meal).await?,
    };
    let names = item_names(conn, household_id).await?;
    let mut ingredients: HashMap<Uuid, Vec<Ingredient>> = HashMap::new();
    for (id, d) in all::<MealIngredientData>(conn, household_id, EntityKind::MealIngredient).await?
    {
        if only.is_some_and(|m| m != d.meal_id) {
            continue;
        }
        ingredients.entry(d.meal_id).or_default().push(Ingredient {
            id,
            item_id: d.item_id,
            item_name: names.get(&d.item_id).cloned().unwrap_or_default(),
            amount: d.amount,
            unit: d.unit,
            note: d.note,
        });
    }
    let mut meals: Vec<Meal> = meals
        .into_iter()
        .map(|(id, d)| Meal {
            id,
            name: d.name,
            default_servings: d.default_servings,
            notes: d.notes,
            url: d.url,
            ingredients: ingredients.remove(&id).unwrap_or_default(),
        })
        .collect();
    meals.sort_by_cached_key(|m| (m.name.to_lowercase(), m.id));
    Ok(meals)
}

async fn load_one(conn: &mut SqliteConnection, household_id: Uuid, id: Uuid) -> AppResult<Meal> {
    Ok(load(conn, household_id, Some(id)).await?.remove(0))
}

/// `GET /households/{household_id}/meals`
#[utoipa::path(
    get, path = "/api/v1/households/{household_id}/meals", tag = "meals",
    summary = "List meals with their ingredients",
    security(("bearer" = [])),
    params(("household_id" = Uuid, Path, description = "Household ID")),
    responses(
        (status = 200, body = Vec<Meal>),
        (status = 401, body = tasky_api::ErrorBody),
        (status = 404, description = "Household not found or not a member", body = tasky_api::ErrorBody),
    )
)]
pub async fn list(
    State(state): State<AppState>,
    auth: AuthUser,
    Path(household_id): Path<Uuid>,
) -> AppResult<Json<Vec<Meal>>> {
    let mut tx = read(&state, &auth, household_id).await?;
    Ok(Json(load(&mut tx, household_id, None).await?))
}

/// `GET /households/{household_id}/meals/{meal_id}`
#[utoipa::path(
    get, path = "/api/v1/households/{household_id}/meals/{meal_id}", tag = "meals",
    summary = "Get a meal",
    security(("bearer" = [])),
    params(
        ("household_id" = Uuid, Path, description = "Household ID"),
        ("meal_id" = Uuid, Path, description = "Meal ID"),
    ),
    responses(
        (status = 200, body = Meal),
        (status = 401, body = tasky_api::ErrorBody),
        (status = 404, description = "No such meal or household", body = tasky_api::ErrorBody),
    )
)]
pub async fn get(
    State(state): State<AppState>,
    auth: AuthUser,
    Path((household_id, meal_id)): Path<(Uuid, Uuid)>,
) -> AppResult<Json<Meal>> {
    let mut tx = read(&state, &auth, household_id).await?;
    Ok(Json(load_one(&mut tx, household_id, meal_id).await?))
}

/// `POST /households/{household_id}/meals`
#[utoipa::path(
    post, path = "/api/v1/households/{household_id}/meals", tag = "meals",
    summary = "Create one meal or many",
    description = "Send one `NewMeal` object, or an array of them to seed many recipes at once \
(up to 200, all or nothing). Ingredients name their item; items are matched by name ignoring case \
and spaces, and created when missing. Answers with the created meal, or an array for an array.",
    security(("bearer" = [])),
    params(("household_id" = Uuid, Path, description = "Household ID")),
    request_body = NewMeals,
    responses(
        (status = 201, body = CreatedMeals),
        (status = 400, description = "`bad_request` or `validation`, naming the offending meal / ingredient", body = tasky_api::ErrorBody),
        (status = 401, body = tasky_api::ErrorBody),
        (status = 403, description = "`read_only_token`", body = tasky_api::ErrorBody),
        (status = 404, description = "Household not found or not a member", body = tasky_api::ErrorBody),
    )
)]
pub async fn create(
    State(state): State<AppState>,
    auth: AuthUser,
    Path(household_id): Path<Uuid>,
    Body(body): Body<Value>,
) -> AppResult<(StatusCode, Json<CreatedMeals>)> {
    // Decoded by hand so errors can say which meal is wrong.
    let (inputs, many) = match body {
        Value::Array(items) => {
            if items.len() > MAX_MEALS_PER_REQUEST {
                return Err(AppError::validation(format!(
                    "at most {MAX_MEALS_PER_REQUEST} meals per request"
                )));
            }
            let meals = items
                .into_iter()
                .enumerate()
                .map(|(i, v)| decode::<NewMeal>(v, &format!("meal [{i}]")))
                .collect::<AppResult<Vec<_>>>()?;
            (meals, true)
        }
        other => (vec![decode::<NewMeal>(other, "meal")?], false),
    };

    let mut w = Writer::begin(&state, &auth, household_id).await?;
    let mut ids = Vec::with_capacity(inputs.len());
    for (i, input) in inputs.into_iter().enumerate() {
        let what = if many {
            format!("meal [{i}] ({})", input.name.trim())
        } else {
            "meal".to_owned()
        };
        ids.push(create_meal(&mut w, input, &what).await?);
    }
    let mut meals = Vec::with_capacity(ids.len());
    for id in ids {
        meals.push(load_one(w.conn(), household_id, id).await?);
    }
    w.commit().await?;
    let created = if many {
        CreatedMeals::Many(meals)
    } else {
        CreatedMeals::One(meals.remove(0))
    };
    Ok((StatusCode::CREATED, Json(created)))
}

async fn create_meal(w: &mut Writer<'_>, input: NewMeal, what: &str) -> AppResult<Uuid> {
    check_ingredient_count(&input.ingredients, what)?;
    let data = EntityData::Meal(MealData {
        name: input.name.trim().to_owned(),
        default_servings: input.default_servings,
        notes: clean(input.notes),
        url: clean(input.url),
    });
    let meal_id = w.create(data, what).await?;
    for (i, ingredient) in input.ingredients.into_iter().enumerate() {
        add_ingredient(w, meal_id, ingredient, &format!("{what}: ingredient [{i}]")).await?;
    }
    Ok(meal_id)
}

fn check_ingredient_count(ingredients: &[NewIngredient], what: &str) -> AppResult<()> {
    if ingredients.len() > MAX_INGREDIENTS {
        return Err(AppError::validation(format!(
            "{what}: at most {MAX_INGREDIENTS} ingredients"
        )));
    }
    Ok(())
}

async fn add_ingredient(
    w: &mut Writer<'_>,
    meal_id: Uuid,
    input: NewIngredient,
    what: &str,
) -> AppResult<()> {
    let unit = clean(input.unit);
    let (item_id, _) = w
        .resolve_item(&input.item_name, unit.clone(), None, what)
        .await?;
    let data = EntityData::MealIngredient(MealIngredientData {
        meal_id,
        item_id,
        amount: input.amount,
        unit,
        note: clean(input.note),
    });
    w.create(data, what).await?;
    Ok(())
}

/// `PATCH /households/{household_id}/meals/{meal_id}`
#[utoipa::path(
    patch, path = "/api/v1/households/{household_id}/meals/{meal_id}", tag = "meals",
    summary = "Update a meal",
    description = "Only the fields sent change; `null` clears `notes` / `url`. `ingredients` \
replaces the whole list: ingredients whose item is no longer listed are deleted, new ones are \
added, and the rest are updated in place (matched by item).",
    security(("bearer" = [])),
    params(
        ("household_id" = Uuid, Path, description = "Household ID"),
        ("meal_id" = Uuid, Path, description = "Meal ID"),
    ),
    request_body = MealUpdate,
    responses(
        (status = 200, body = Meal),
        (status = 400, body = tasky_api::ErrorBody),
        (status = 401, body = tasky_api::ErrorBody),
        (status = 403, description = "`read_only_token`", body = tasky_api::ErrorBody),
        (status = 404, description = "No such meal or household", body = tasky_api::ErrorBody),
    )
)]
pub async fn update(
    State(state): State<AppState>,
    auth: AuthUser,
    Path((household_id, meal_id)): Path<(Uuid, Uuid)>,
    Body(input): Body<MealUpdate>,
) -> AppResult<Json<Meal>> {
    let mut w = Writer::begin(&state, &auth, household_id).await?;
    let cur: MealData = one(w.conn(), household_id, meal_id, EntityKind::Meal).await?;

    let mut sets = Vec::new();
    if let Some(name) = input.name.map(|n| n.trim().to_owned())
        && name != cur.name
    {
        sets.push(MealField::Name(name));
    }
    if let Some(servings) = input.default_servings
        && servings != cur.default_servings
    {
        sets.push(MealField::DefaultServings(servings));
    }
    if let Some(notes) = input.notes.map(clean)
        && notes != cur.notes
    {
        sets.push(MealField::Notes(notes));
    }
    if let Some(url) = input.url.map(clean)
        && url != cur.url
    {
        sets.push(MealField::Url(url));
    }
    for set in sets {
        w.apply(meal_id, OpAction::SetMeal(set), "meal").await?;
    }

    if let Some(ingredients) = input.ingredients {
        check_ingredient_count(&ingredients, "meal")?;
        replace_ingredients(&mut w, meal_id, ingredients).await?;
    }

    let meal = load_one(w.conn(), household_id, meal_id).await?;
    w.commit().await?;
    Ok(Json(meal))
}

/// Makes the meal's ingredients match `wanted`, reusing existing ingredients of the same item.
async fn replace_ingredients(
    w: &mut Writer<'_>,
    meal_id: Uuid,
    wanted: Vec<NewIngredient>,
) -> AppResult<()> {
    let household_id = w.household_id();
    let mut current: Vec<(Uuid, MealIngredientData)> =
        all::<MealIngredientData>(w.conn(), household_id, EntityKind::MealIngredient)
            .await?
            .into_iter()
            .filter(|(_, d)| d.meal_id == meal_id)
            .collect();

    for (i, input) in wanted.into_iter().enumerate() {
        let what = format!("ingredient [{i}]");
        let unit = clean(input.unit);
        let note = clean(input.note);
        let (item_id, _) = w
            .resolve_item(&input.item_name, unit.clone(), None, &what)
            .await?;
        let Some(pos) = current.iter().position(|(_, d)| d.item_id == item_id) else {
            let data = EntityData::MealIngredient(MealIngredientData {
                meal_id,
                item_id,
                amount: input.amount,
                unit,
                note,
            });
            w.create(data, &what).await?;
            continue;
        };
        let (id, cur) = current.remove(pos);
        let mut sets = Vec::new();
        if input.amount != cur.amount {
            sets.push(MealIngredientField::Amount(input.amount));
        }
        if unit != cur.unit {
            sets.push(MealIngredientField::Unit(unit));
        }
        if note != cur.note {
            sets.push(MealIngredientField::Note(note));
        }
        for set in sets {
            w.apply(id, OpAction::SetMealIngredient(set), &what).await?;
        }
    }

    for (id, _) in current {
        w.delete(id, EntityKind::MealIngredient, "ingredient")
            .await?;
    }
    Ok(())
}

/// `DELETE /households/{household_id}/meals/{meal_id}`
#[utoipa::path(
    delete, path = "/api/v1/households/{household_id}/meals/{meal_id}", tag = "meals",
    summary = "Delete a meal",
    description = "Deletes the meal and its ingredients. Plan entries that used it keep its name \
as free text, as in the app.",
    security(("bearer" = [])),
    params(
        ("household_id" = Uuid, Path, description = "Household ID"),
        ("meal_id" = Uuid, Path, description = "Meal ID"),
    ),
    responses(
        (status = 204, description = "Deleted"),
        (status = 401, body = tasky_api::ErrorBody),
        (status = 403, description = "`read_only_token`", body = tasky_api::ErrorBody),
        (status = 404, description = "No such meal or household", body = tasky_api::ErrorBody),
    )
)]
pub async fn delete(
    State(state): State<AppState>,
    auth: AuthUser,
    Path((household_id, meal_id)): Path<(Uuid, Uuid)>,
) -> AppResult<StatusCode> {
    let mut w = Writer::begin(&state, &auth, household_id).await?;
    let meal: MealData = one(w.conn(), household_id, meal_id, EntityKind::Meal).await?;

    let entries = all::<PlanEntryData>(w.conn(), household_id, EntityKind::PlanEntry).await?;
    for (id, entry) in entries
        .into_iter()
        .filter(|(_, e)| e.meal_id == Some(meal_id))
    {
        if entry
            .free_text
            .as_deref()
            .is_none_or(|t| t.trim().is_empty())
        {
            let name: String = meal.name.chars().take(200).collect();
            let set = OpAction::SetPlanEntry(PlanEntryField::FreeText(Some(name)));
            w.apply(id, set, "plan entry").await?;
        }
        let set = OpAction::SetPlanEntry(PlanEntryField::MealId(None));
        w.apply(id, set, "plan entry").await?;
    }
    let ingredients =
        all::<MealIngredientData>(w.conn(), household_id, EntityKind::MealIngredient).await?;
    for (id, _) in ingredients
        .into_iter()
        .filter(|(_, d)| d.meal_id == meal_id)
    {
        w.delete(id, EntityKind::MealIngredient, "ingredient")
            .await?;
    }
    w.delete(meal_id, EntityKind::Meal, "meal").await?;
    w.commit().await?;
    Ok(StatusCode::NO_CONTENT)
}
