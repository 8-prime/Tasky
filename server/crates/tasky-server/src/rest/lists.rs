//! `/households/{household_id}/lists`: grocery lists, checklists and notes.

use axum::{
    Json,
    extract::{Path, State},
    http::StatusCode,
};
use sqlx::SqliteConnection;
use tasky_api::{
    ContributionData, EntityData, EntityKind, ListData, ListEntryData, ListField, ListKind,
    rest::{ChecklistEntry, GroceryContribution, ListDetail, ListSummary, NewListEntry},
};
use uuid::Uuid;

use super::{Body, Writer, all, clean, item_names, one, read};
use crate::{
    AppState,
    auth::AuthUser,
    error::{AppError, AppResult},
};

fn kind_of(list: &ListData) -> ListKind {
    list.kind.unwrap_or(ListKind::Grocery)
}

/// `GET /households/{household_id}/lists`
#[utoipa::path(
    get, path = "/api/v1/households/{household_id}/lists", tag = "lists",
    summary = "List the lists",
    security(("bearer" = [])),
    params(("household_id" = Uuid, Path, description = "Household ID")),
    responses(
        (status = 200, description = "Lists sorted by name", body = Vec<ListSummary>),
        (status = 401, body = tasky_api::ErrorBody),
        (status = 404, description = "Household not found or not a member", body = tasky_api::ErrorBody),
    )
)]
pub async fn list(
    State(state): State<AppState>,
    auth: AuthUser,
    Path(household_id): Path<Uuid>,
) -> AppResult<Json<Vec<ListSummary>>> {
    let mut tx = read(&state, &auth, household_id).await?;
    let mut lists: Vec<ListSummary> = all::<ListData>(&mut tx, household_id, EntityKind::List)
        .await?
        .into_iter()
        .map(|(id, d)| ListSummary {
            id,
            kind: kind_of(&d),
            name: d.name,
        })
        .collect();
    lists.sort_by_cached_key(|l| (l.name.to_lowercase(), l.id));
    Ok(Json(lists))
}

async fn detail(
    conn: &mut SqliteConnection,
    household_id: Uuid,
    list_id: Uuid,
) -> AppResult<ListDetail> {
    let list: ListData = one(conn, household_id, list_id, EntityKind::List).await?;
    let kind = kind_of(&list);
    let mut detail = ListDetail {
        id: list_id,
        name: list.name,
        kind,
        body: None,
        entries: None,
        contributions: None,
    };
    match kind {
        ListKind::Note => detail.body = Some(list.body.unwrap_or_default()),
        ListKind::Checklist => {
            let mut entries: Vec<ChecklistEntry> =
                all::<ListEntryData>(conn, household_id, EntityKind::ListEntry)
                    .await?
                    .into_iter()
                    .filter(|(_, e)| e.list_id == list_id)
                    .map(|(id, e)| ChecklistEntry {
                        id,
                        text: e.text,
                        checked: e.checked,
                    })
                    .collect();
            // Unchecked first, each in creation order (the sort is stable).
            entries.sort_by_key(|e| e.checked);
            detail.entries = Some(entries);
        }
        ListKind::Grocery => {
            let names = item_names(conn, household_id).await?;
            let mut lines: Vec<GroceryContribution> =
                all::<ContributionData>(conn, household_id, EntityKind::Contribution)
                    .await?
                    .into_iter()
                    .filter(|(_, c)| c.list_id == list_id && !c.archived)
                    .map(|(id, c)| GroceryContribution {
                        id,
                        item_id: c.item_id,
                        item_name: names.get(&c.item_id).cloned().unwrap_or_default(),
                        amount: c.amount,
                        unit: c.unit,
                        note: c.note,
                        purchased: c.purchased,
                        plan_entry_id: c.plan_entry_id,
                    })
                    .collect();
            lines.sort_by_cached_key(|c| (c.purchased, c.item_name.to_lowercase(), c.id));
            detail.contributions = Some(lines);
        }
    }
    Ok(detail)
}

/// `GET /households/{household_id}/lists/{list_id}`
#[utoipa::path(
    get, path = "/api/v1/households/{household_id}/lists/{list_id}", tag = "lists",
    summary = "Get a list with its contents",
    description = "A checklist comes with `entries`, a grocery list with `contributions` (open \
ones first; cleared ones are left out), a note with `body`.",
    security(("bearer" = [])),
    params(
        ("household_id" = Uuid, Path, description = "Household ID"),
        ("list_id" = Uuid, Path, description = "List ID"),
    ),
    responses(
        (status = 200, body = ListDetail),
        (status = 401, body = tasky_api::ErrorBody),
        (status = 404, description = "No such list or household", body = tasky_api::ErrorBody),
    )
)]
pub async fn get(
    State(state): State<AppState>,
    auth: AuthUser,
    Path((household_id, list_id)): Path<(Uuid, Uuid)>,
) -> AppResult<Json<ListDetail>> {
    let mut tx = read(&state, &auth, household_id).await?;
    Ok(Json(detail(&mut tx, household_id, list_id).await?))
}

/// `POST /households/{household_id}/lists/{list_id}/entries`
#[utoipa::path(
    post, path = "/api/v1/households/{household_id}/lists/{list_id}/entries", tag = "lists",
    summary = "Add to a list",
    description = "Grocery list: adds the item `item_name` (or `text`) with `amount` / `unit` / \
`note`, creating the item if needed; amounts add up with what's already on the list. \
Checklist: adds an unchecked line `text`. Note: appends `text` as a new line. \
Answers with the whole list.",
    security(("bearer" = [])),
    params(
        ("household_id" = Uuid, Path, description = "Household ID"),
        ("list_id" = Uuid, Path, description = "List ID"),
    ),
    request_body = NewListEntry,
    responses(
        (status = 201, body = ListDetail),
        (status = 400, body = tasky_api::ErrorBody),
        (status = 401, body = tasky_api::ErrorBody),
        (status = 403, description = "`read_only_token`", body = tasky_api::ErrorBody),
        (status = 404, description = "No such list or household", body = tasky_api::ErrorBody),
    )
)]
pub async fn add_entry(
    State(state): State<AppState>,
    auth: AuthUser,
    Path((household_id, list_id)): Path<(Uuid, Uuid)>,
    Body(input): Body<NewListEntry>,
) -> AppResult<(StatusCode, Json<ListDetail>)> {
    let mut w = Writer::begin(&state, &auth, household_id).await?;
    let list: ListData = one(w.conn(), household_id, list_id, EntityKind::List).await?;
    let NewListEntry {
        text,
        item_name,
        amount,
        unit,
        note,
    } = input;
    let text = clean(text);
    let item_name = clean(item_name);
    let required = |value: Option<String>, field: &str| {
        value.ok_or_else(|| AppError::validation(format!("{field} must not be empty")))
    };

    match kind_of(&list) {
        ListKind::Grocery => {
            let name = required(item_name.or(text), "item_name")?;
            let unit = clean(unit);
            let (item_id, _) = w.resolve_item(&name, unit.clone(), None, "entry").await?;
            let data = EntityData::Contribution(ContributionData {
                list_id,
                item_id,
                amount,
                unit,
                plan_entry_id: None,
                note: clean(note),
                purchased: false,
                purchased_by: None,
                archived: false,
            });
            w.create(data, "entry").await?;
        }
        ListKind::Checklist => {
            let text = required(text.or(item_name), "text")?;
            let data = EntityData::ListEntry(ListEntryData {
                list_id,
                text,
                checked: false,
                checked_by: None,
            });
            w.create(data, "entry").await?;
        }
        ListKind::Note => {
            let text = required(text.or(item_name), "text")?;
            let body = match list.body.unwrap_or_default() {
                b if b.trim().is_empty() => text,
                b if b.ends_with('\n') => format!("{b}{text}"),
                b => format!("{b}\n{text}"),
            };
            let set = tasky_api::OpAction::SetList(ListField::Body(Some(body)));
            w.apply(list_id, set, "note").await?;
        }
    }
    let detail = detail(w.conn(), household_id, list_id).await?;
    w.commit().await?;
    Ok((StatusCode::CREATED, Json(detail)))
}
