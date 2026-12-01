//! `/households/{household_id}/items` and `/categories`.

use axum::{
    Json,
    extract::{Path, State},
    http::StatusCode,
};
use tasky_api::{
    BUILTIN_CATEGORIES, CategoryData, EntityKind, ItemData,
    rest::{Category, Item, NewItem},
};
use uuid::Uuid;

use super::{Body, Writer, all, one, read};
use crate::{AppState, auth::AuthUser, error::AppResult};

fn view(id: Uuid, d: ItemData) -> Item {
    Item {
        id,
        name: d.name,
        default_unit: d.default_unit,
        category_id: d.category_id,
    }
}

/// `GET /households/{household_id}/items`
#[utoipa::path(
    get, path = "/api/v1/households/{household_id}/items", tag = "items",
    summary = "List the item catalog",
    security(("bearer" = [])),
    params(("household_id" = Uuid, Path, description = "Household ID")),
    responses(
        (status = 200, description = "Items sorted by name", body = Vec<Item>),
        (status = 401, body = tasky_api::ErrorBody),
        (status = 404, description = "Household not found or not a member", body = tasky_api::ErrorBody),
    )
)]
pub async fn list(
    State(state): State<AppState>,
    auth: AuthUser,
    Path(household_id): Path<Uuid>,
) -> AppResult<Json<Vec<Item>>> {
    let mut tx = read(&state, &auth, household_id).await?;
    let mut items: Vec<Item> = all::<ItemData>(&mut tx, household_id, EntityKind::Item)
        .await?
        .into_iter()
        .map(|(id, d)| view(id, d))
        .collect();
    items.sort_by_cached_key(|i| (i.name.to_lowercase(), i.id));
    Ok(Json(items))
}

/// `POST /households/{household_id}/items`
#[utoipa::path(
    post, path = "/api/v1/households/{household_id}/items", tag = "items",
    summary = "Create an item (or get the existing one)",
    description = "Names are unique ignoring case and spaces. If the item exists it is returned \
with 200, and `default_unit` / `category_id` are filled in where it has none; otherwise it is \
created (201).",
    security(("bearer" = [])),
    params(("household_id" = Uuid, Path, description = "Household ID")),
    request_body = NewItem,
    responses(
        (status = 201, description = "Created", body = Item),
        (status = 200, description = "Already existed", body = Item),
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
    Body(input): Body<NewItem>,
) -> AppResult<(StatusCode, Json<Item>)> {
    let mut w = Writer::begin(&state, &auth, household_id).await?;
    let (id, created) = w
        .resolve_item(&input.name, input.default_unit, input.category_id, "item")
        .await?;
    let item: ItemData = one(w.conn(), household_id, id, EntityKind::Item).await?;
    w.commit().await?;
    let status = if created {
        StatusCode::CREATED
    } else {
        StatusCode::OK
    };
    Ok((status, Json(view(id, item))))
}

/// `GET /households/{household_id}/categories`
#[utoipa::path(
    get, path = "/api/v1/households/{household_id}/categories", tag = "items",
    summary = "List categories",
    description = "Built-in categories in their default (supermarket) order, then the \
household's own by name. Use the IDs as an item's `category_id`.",
    security(("bearer" = [])),
    params(("household_id" = Uuid, Path, description = "Household ID")),
    responses(
        (status = 200, body = Vec<Category>),
        (status = 401, body = tasky_api::ErrorBody),
        (status = 404, description = "Household not found or not a member", body = tasky_api::ErrorBody),
    )
)]
pub async fn categories(
    State(state): State<AppState>,
    auth: AuthUser,
    Path(household_id): Path<Uuid>,
) -> AppResult<Json<Vec<Category>>> {
    let mut tx = read(&state, &auth, household_id).await?;
    let mut categories: Vec<Category> =
        all::<CategoryData>(&mut tx, household_id, EntityKind::Category)
            .await?
            .into_iter()
            .map(|(id, d)| Category {
                id,
                name: d.name,
                key: d.key,
            })
            .collect();
    let builtin_rank = |c: &Category| {
        c.key
            .as_deref()
            .and_then(|k| BUILTIN_CATEGORIES.iter().position(|(key, _)| *key == k))
            .unwrap_or(usize::MAX)
    };
    categories.sort_by_cached_key(|c| (builtin_rank(c), c.name.to_lowercase(), c.id));
    Ok(Json(categories))
}
