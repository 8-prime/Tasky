//! Types of the REST API for scripts and LLM tools under
//! `/api/v1/households/{household_id}/…` (meals, items, lists, plan, categories).
//!
//! These are plain views of the synced entities: IDs and fields, no HLCs, no tombstones.
//! Writes become normal synced changes, so the app sees them right away. The app itself uses
//! the sync protocol, so these types are not exported to Kotlin.

use serde::{Deserialize, Deserializer, Serialize};
use uuid::Uuid;

use crate::{ListKind, MealSlot};

/// Distinguishes a missing field (`None`: leave unchanged) from `null` (`Some(None)`: clear it).
fn double_option<'de, D, T>(de: D) -> Result<Option<Option<T>>, D::Error>
where
    D: Deserializer<'de>,
    T: Deserialize<'de>,
{
    Option::<T>::deserialize(de).map(Some)
}

fn default_servings() -> i32 {
    2
}

// ───────────────────────────── Items & categories ─────────────────────────────

/// A grocery item of the household catalog. Names are unique ignoring case and spaces.
#[cfg_attr(feature = "openapi", derive(utoipa::ToSchema))]
#[cfg_attr(feature = "openapi", schema(example = json!({
    "id": "0193a4f1-c2d0-7000-8000-000000000010", "name": "Spaghetti",
    "default_unit": "g", "category_id": null
})))]
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
pub struct Item {
    pub id: Uuid,
    pub name: String,
    pub default_unit: Option<String>,
    /// Category picked by hand (see `GET /categories`); null means automatic from the name.
    pub category_id: Option<Uuid>,
}

/// `POST /items`. If an item with this name exists (ignoring case and spaces), it is returned
/// instead, and `default_unit` / `category_id` fill in what it doesn't have yet.
#[cfg_attr(feature = "openapi", derive(utoipa::ToSchema))]
#[cfg_attr(feature = "openapi", schema(example = json!({
    "name": "Parmesan", "default_unit": "g", "category_id": null
})))]
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
pub struct NewItem {
    /// 1–200 characters.
    pub name: String,
    #[serde(default)]
    pub default_unit: Option<String>,
    #[serde(default)]
    pub category_id: Option<Uuid>,
}

/// A section of a shop, e.g. "Dairy & eggs".
#[cfg_attr(feature = "openapi", derive(utoipa::ToSchema))]
#[cfg_attr(feature = "openapi", schema(example = json!({
    "id": "5c1b8f0e-3a52-5d0e-9f1b-6f1e2b7c9a01", "name": "Dairy & eggs", "key": "dairy"
})))]
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
pub struct Category {
    pub id: Uuid,
    pub name: String,
    /// Built-in category key (`dairy`), null for categories people added.
    pub key: Option<String>,
}

// ───────────────────────────── Meals ─────────────────────────────

/// A meal of the household catalog with its ingredients.
#[cfg_attr(feature = "openapi", derive(utoipa::ToSchema))]
#[cfg_attr(feature = "openapi", schema(example = json!({
    "id": "0193a4f1-c2d0-7000-8000-000000000001", "name": "Spaghetti carbonara",
    "default_servings": 2, "notes": "Don't scramble the eggs.", "url": null,
    "ingredients": [
        {"id": "0193a4f1-c2d0-7000-8000-000000000002", "item_id": "0193a4f1-c2d0-7000-8000-000000000010",
         "item_name": "Spaghetti", "amount": 200.0, "unit": "g", "note": null}
    ]
})))]
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
pub struct Meal {
    pub id: Uuid,
    pub name: String,
    /// Servings the ingredient amounts are written for.
    pub default_servings: i32,
    pub notes: Option<String>,
    pub url: Option<String>,
    pub ingredients: Vec<Ingredient>,
}

#[cfg_attr(feature = "openapi", derive(utoipa::ToSchema))]
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
pub struct Ingredient {
    pub id: Uuid,
    pub item_id: Uuid,
    pub item_name: String,
    pub amount: Option<f64>,
    pub unit: Option<String>,
    pub note: Option<String>,
}

/// An ingredient to write. `item_name` names a catalog item (matched ignoring case and
/// spaces); a new item is created if there is none.
#[cfg_attr(feature = "openapi", derive(utoipa::ToSchema))]
#[cfg_attr(feature = "openapi", schema(example = json!({
    "item_name": "Spaghetti", "amount": 200, "unit": "g", "note": null
})))]
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
pub struct NewIngredient {
    pub item_name: String,
    /// 0 to 1e9.
    #[serde(default)]
    pub amount: Option<f64>,
    /// `g`, `kg`, `ml`, `l`, `tsp`, `tbsp`, `pcs`, or free text (≤32 characters).
    #[serde(default)]
    pub unit: Option<String>,
    #[serde(default)]
    pub note: Option<String>,
}

/// `POST /meals` (one object, or an array of them).
#[cfg_attr(feature = "openapi", derive(utoipa::ToSchema))]
#[cfg_attr(feature = "openapi", schema(example = json!({
    "name": "Spaghetti carbonara", "default_servings": 2,
    "notes": "Cook the pasta, fry the guanciale, mix eggs and cheese off the heat.",
    "url": "https://example.com/carbonara",
    "ingredients": [
        {"item_name": "Spaghetti", "amount": 200, "unit": "g"},
        {"item_name": "Guanciale", "amount": 100, "unit": "g"},
        {"item_name": "Eggs", "amount": 2, "unit": "pcs"},
        {"item_name": "Pecorino", "amount": 50, "unit": "g", "note": "grated"}
    ]
})))]
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
pub struct NewMeal {
    /// 1–200 characters.
    pub name: String,
    /// 1–1000. Defaults to 2.
    #[serde(default = "default_servings")]
    pub default_servings: i32,
    /// Free text, e.g. the recipe steps (≤10000 characters).
    #[serde(default)]
    pub notes: Option<String>,
    #[serde(default)]
    pub url: Option<String>,
    #[serde(default)]
    pub ingredients: Vec<NewIngredient>,
}

/// Body of `POST /meals`: one meal or an array of meals (created all or nothing).
#[cfg_attr(feature = "openapi", derive(utoipa::ToSchema))]
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
#[serde(untagged)]
pub enum NewMeals {
    One(NewMeal),
    Many(Vec<NewMeal>),
}

/// Answer of `POST /meals`: a meal for one object, an array for an array.
#[cfg_attr(feature = "openapi", derive(utoipa::ToSchema))]
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
#[serde(untagged)]
pub enum CreatedMeals {
    One(Meal),
    Many(Vec<Meal>),
}

/// `PATCH /meals/{id}`: only the fields present change. `null` clears `notes` / `url`.
/// `ingredients`, when present, replaces the whole list: ingredients for items no longer
/// listed are deleted, new ones added, and the others updated in place.
#[cfg_attr(feature = "openapi", derive(utoipa::ToSchema))]
#[cfg_attr(feature = "openapi", schema(example = json!({
    "default_servings": 4,
    "ingredients": [
        {"item_name": "Spaghetti", "amount": 400, "unit": "g"},
        {"item_name": "Bacon", "amount": 200, "unit": "g"}
    ]
})))]
#[derive(Debug, Clone, Default, Serialize, Deserialize, PartialEq)]
pub struct MealUpdate {
    #[serde(default)]
    pub name: Option<String>,
    #[serde(default)]
    pub default_servings: Option<i32>,
    #[serde(default, deserialize_with = "double_option")]
    #[cfg_attr(feature = "openapi", schema(value_type = Option<String>))]
    pub notes: Option<Option<String>>,
    #[serde(default, deserialize_with = "double_option")]
    #[cfg_attr(feature = "openapi", schema(value_type = Option<String>))]
    pub url: Option<Option<String>>,
    #[serde(default)]
    pub ingredients: Option<Vec<NewIngredient>>,
}

// ───────────────────────────── Lists ─────────────────────────────

/// A list without its contents. Item of `GET /lists`.
#[cfg_attr(feature = "openapi", derive(utoipa::ToSchema))]
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
pub struct ListSummary {
    pub id: Uuid,
    pub name: String,
    pub kind: ListKind,
}

/// A list with its contents, depending on its kind: `entries` for a checklist,
/// `contributions` for a grocery list (what's on it, not cleared yet), `body` for a note.
#[cfg_attr(feature = "openapi", derive(utoipa::ToSchema))]
#[cfg_attr(feature = "openapi", schema(example = json!({
    "id": "0193a4f1-c2d0-7000-8000-000000000020", "name": "Groceries", "kind": "grocery",
    "contributions": [
        {"id": "0193a4f1-c2d0-7000-8000-000000000021", "item_id": "0193a4f1-c2d0-7000-8000-000000000010",
         "item_name": "Spaghetti", "amount": 500.0, "unit": "g", "note": null, "purchased": false,
         "plan_entry_id": null}
    ]
})))]
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
pub struct ListDetail {
    pub id: Uuid,
    pub name: String,
    pub kind: ListKind,
    /// Text of a note.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub body: Option<String>,
    /// Lines of a checklist, unchecked first.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub entries: Option<Vec<ChecklistEntry>>,
    /// Contributions of a grocery list. A line's amount is the sum of the open contributions
    /// of its item (see docs/API.md, "Shopping list semantics").
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub contributions: Option<Vec<GroceryContribution>>,
}

#[cfg_attr(feature = "openapi", derive(utoipa::ToSchema))]
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
pub struct ChecklistEntry {
    pub id: Uuid,
    pub text: String,
    pub checked: bool,
}

#[cfg_attr(feature = "openapi", derive(utoipa::ToSchema))]
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
pub struct GroceryContribution {
    pub id: Uuid,
    pub item_id: Uuid,
    pub item_name: String,
    pub amount: Option<f64>,
    pub unit: Option<String>,
    pub note: Option<String>,
    /// Checked off.
    pub purchased: bool,
    /// Set when it came from a planned meal.
    pub plan_entry_id: Option<Uuid>,
}

/// `POST /lists/{id}/entries`. What happens depends on the list's kind:
/// - grocery: adds `item_name` (or `text`) with `amount` / `unit` / `note`, creating the item
///   if the catalog doesn't have it;
/// - checklist: adds an unchecked line `text` (or `item_name`);
/// - note: appends `text` (or `item_name`) as a new line of the body.
#[cfg_attr(feature = "openapi", derive(utoipa::ToSchema))]
#[cfg_attr(feature = "openapi", schema(example = json!({
    "item_name": "Milk", "amount": 2, "unit": "l"
})))]
#[derive(Debug, Clone, Default, Serialize, Deserialize, PartialEq)]
pub struct NewListEntry {
    #[serde(default)]
    pub text: Option<String>,
    #[serde(default)]
    pub item_name: Option<String>,
    #[serde(default)]
    pub amount: Option<f64>,
    #[serde(default)]
    pub unit: Option<String>,
    #[serde(default)]
    pub note: Option<String>,
}

// ───────────────────────────── Plan ─────────────────────────────

/// A planned meal.
#[cfg_attr(feature = "openapi", derive(utoipa::ToSchema))]
#[cfg_attr(feature = "openapi", schema(example = json!({
    "id": "0193a4f1-c2d0-7000-8000-000000000030", "date": "2026-12-07", "slot": "dinner",
    "meal_id": "0193a4f1-c2d0-7000-8000-000000000001", "meal_name": "Spaghetti carbonara",
    "free_text": null, "servings": 4, "owner_user_id": null, "note": null
})))]
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
pub struct PlanEntry {
    pub id: Uuid,
    /// `YYYY-MM-DD`.
    pub date: String,
    pub slot: MealSlot,
    pub meal_id: Option<Uuid>,
    /// Name of `meal_id`, for convenience.
    pub meal_name: Option<String>,
    pub free_text: Option<String>,
    /// Null means the default: household size for household meals, 1 for personal ones.
    pub servings: Option<i32>,
    /// The member this meal is for; null for the whole household.
    pub owner_user_id: Option<Uuid>,
    pub note: Option<String>,
}

/// `POST /plan`. Needs `meal_id` or `free_text`.
#[cfg_attr(feature = "openapi", derive(utoipa::ToSchema))]
#[cfg_attr(feature = "openapi", schema(example = json!({
    "date": "2026-12-07", "slot": "dinner",
    "meal_id": "0193a4f1-c2d0-7000-8000-000000000001", "servings": 4
})))]
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
pub struct NewPlanEntry {
    /// `YYYY-MM-DD`.
    pub date: String,
    pub slot: MealSlot,
    #[serde(default)]
    pub meal_id: Option<Uuid>,
    /// Ad-hoc meal name ("Leftovers"), ≤200 characters.
    #[serde(default)]
    pub free_text: Option<String>,
    /// 1–1000.
    #[serde(default)]
    pub servings: Option<i32>,
    /// A member, or null for the whole household.
    #[serde(default)]
    pub owner_user_id: Option<Uuid>,
    #[serde(default)]
    pub note: Option<String>,
}
