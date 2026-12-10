//! Wire types shared between the Tasky server and its clients.
//!
//! Every type here is annotated with `#[typeshare]`, so Kotlin models for the
//! Android app are generated straight from this file (see `/api/README.md`).
//! With the `openapi` feature, every type also derives `utoipa::ToSchema` for the server's
//! OpenAPI spec.
//!
//! Conventions:
//! - All JSON keys are `snake_case`.
//! - IDs are UUID strings. Clients generate the IDs of synced entities themselves (UUIDv7 recommended).
//! - Tagged unions are always encoded as `{"type": "<variant>", "value": <payload>}`.
//!   This matches kotlinx.serialization's default polymorphic encoding.
//! - Timestamps are Unix epoch milliseconds (`Millis`).

use serde::{Deserialize, Serialize};
use typeshare::typeshare;
use uuid::Uuid;

pub mod rest;

/// Unix epoch milliseconds. (Mapped to `Long` in Kotlin.)
pub type Millis = i64;
/// Monotonic per-household change sequence number. (Mapped to `Long` in Kotlin.)
pub type Seq = i64;
/// Money in the currency's minor unit, e.g. cents for EUR. (Mapped to `Long` in Kotlin.)
pub type MinorUnits = i64;

/// Version of the wire protocol this server speaks. Bumped whenever older apps can't work
/// with the server any more (e.g. new entity kinds they can't decode).
/// - 1: first release.
/// - 2: categories and stores.
/// - 3: recipes (steps, times, image, tags, course, cuisine, diets, difficulty, ingredient sections)
/// - 4: meal sharing between households (`/meal-shares`). Additive: apps speaking 3 still work.
/// - 5: itemized expenses (`expense_line`, `ExpenseLineField`). Apps before 5 must update: they
///   would split itemized expenses equally.
pub const API_VERSION: i32 = 5;

/// Oldest app API version this server still accepts. Requests from older apps are refused
/// with `426 client_outdated`, so the app can tell its user to update.
/// 5, because apps before 5 can't decode or ignore `expense_line`s and would split itemized
/// expenses equally, showing balances that differ from everyone else's (3 was needed for the
/// recipe field changes, `MealField::Steps` etc.).
pub const MIN_CLIENT_API_VERSION: i32 = 5;

/// Request header carrying the API version the app speaks. Requests without it count as
/// version 1 (apps from before the header existed), except requests with an API token, for which
/// a missing header means the current version. `GET /server-info` and `GET /openapi.json` work
/// without it.
pub const API_VERSION_HEADER: &str = "x-tasky-api-version";

/// Response header with the server's `API_VERSION`, on every `/api/v1` response.
pub const SERVER_API_VERSION_HEADER: &str = "x-tasky-server-api-version";

/// Response header with the server's `MIN_CLIENT_API_VERSION`, on every `/api/v1` response.
pub const MIN_CLIENT_API_VERSION_HEADER: &str = "x-tasky-min-client-api-version";

/// Namespace for deterministic (UUIDv5) IDs of contributions that come from a
/// planned meal: `uuidv5(CONTRIBUTION_NAMESPACE, "<plan_entry_id>:<meal_ingredient_id>")`.
/// If two people add the same planned meal to the list at once, they get the same IDs,
/// so the ingredients aren't counted twice.
pub const CONTRIBUTION_NAMESPACE: Uuid = Uuid::from_u128(0x6d1f_3c2a_9b8e_4f6d_a1c3_5e7b_9d2f_4a10);

/// Namespace for the IDs of the built-in categories the server creates in every household:
/// `uuidv5(CATEGORY_NAMESPACE, "<household_id>:<key>")`.
pub const CATEGORY_NAMESPACE: Uuid = Uuid::from_u128(0x3b9e_51c7_04d2_4e8a_b6f1_92c4_7d0a_e5f3);

/// The built-in categories as `(key, name)`, in the order a typical supermarket is walked
/// through. Every household starts with these (see `CategoryData::key`). Clients sort
/// categories in this order when no store layout is chosen.
pub const BUILTIN_CATEGORIES: &[(&str, &str)] = &[
    ("produce", "Fruit & vegetables"),
    ("bakery", "Bread & bakery"),
    ("meat_fish", "Meat & fish"),
    ("dairy", "Dairy & eggs"),
    ("chilled", "Chilled & deli"),
    ("breakfast", "Breakfast & spreads"),
    ("coffee_tea", "Coffee & tea"),
    ("pasta_rice", "Pasta, rice & grains"),
    ("baking", "Baking"),
    ("canned", "Canned & jarred"),
    ("condiments", "Oils, spices & sauces"),
    ("international", "International"),
    ("snacks", "Snacks & sweets"),
    ("drinks", "Drinks"),
    ("frozen", "Frozen"),
    ("household", "Household & cleaning"),
    ("personal_care", "Personal care"),
    ("baby", "Baby"),
    ("pets", "Pets"),
];

// ───────────────────────────── Errors ─────────────────────────────

/// Body of every non-2xx response.
#[typeshare]
#[cfg_attr(feature = "openapi", derive(utoipa::ToSchema))]
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
pub struct ErrorBody {
    pub error: ErrorCode,
    pub message: String,
}

#[typeshare]
#[cfg_attr(feature = "openapi", derive(utoipa::ToSchema))]
#[derive(Debug, Clone, Copy, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "snake_case")]
pub enum ErrorCode {
    BadRequest,
    Validation,
    Unauthorized,
    InvalidCredentials,
    InvalidSetupToken,
    InvalidInvite,
    Forbidden,
    NotFound,
    UsernameTaken,
    /// The app is older than `MIN_CLIENT_API_VERSION` (HTTP 426): it must be updated.
    ClientOutdated,
    Internal,
    /// A read-only API token tried to change something (HTTP 403).
    ReadOnlyToken,
    /// Recipe import: the URL isn't a valid `http`/`https` URL, or carries credentials (HTTP 400).
    InvalidUrl,
    /// Recipe import: the URL (or a redirect) points to a local, private or otherwise
    /// non-public address, which the server refuses to fetch (HTTP 400).
    BlockedAddress,
    /// Recipe import: the page couldn't be fetched (DNS, connection, timeout, error status,
    /// too many redirects) (HTTP 502).
    FetchFailed,
    /// Recipe import: the page is larger than the server reads (HTTP 502).
    TooLarge,
    /// Recipe import: the URL doesn't point to an HTML page (HTTP 422).
    NotHtml,
    /// Meal sharing: the share code is unknown or expired, or the shared meal was deleted
    /// (HTTP 404).
    InvalidShareCode,
    /// Receipt scanning: the household owner hasn't set up an OpenRouter key and model yet
    /// (HTTP 409).
    ReceiptScanningNotConfigured,
    /// Receipt scanning: OpenRouter refused the household's API key (HTTP 422).
    ProviderKeyInvalid,
    /// Receipt scanning: the household's OpenRouter credits are used up (HTTP 422).
    ProviderCreditsExhausted,
    /// Receipt scanning: the selected model doesn't exist (any more) on OpenRouter (HTTP 422).
    ModelUnavailable,
    /// Receipt scanning: OpenRouter or the model provider is busy or down, or timed out, also
    /// after a retry (HTTP 503). Try again later.
    ProviderUnavailable,
    /// Receipt scanning: the model's answer couldn't be read as a receipt (HTTP 422).
    ReceiptUnreadable,
    /// Something of the same kind is already running, e.g. another receipt of the household is
    /// being read (HTTP 409). Try again when it's done.
    Busy,
    /// Too many requests of this kind for now, e.g. receipt scans per household and hour
    /// (HTTP 429).
    RateLimited,
    /// The request body is larger than the endpoint accepts (HTTP 413).
    PayloadTooLarge,
}

// ───────────────────────────── Server ─────────────────────────────

/// `GET /api/v1/server-info` (no auth). Lets the app check a server URL before signing in.
#[typeshare]
#[cfg_attr(feature = "openapi", derive(utoipa::ToSchema))]
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
pub struct ServerInfo {
    pub name: String,
    /// Release version of the server, e.g. `0.3.0`. For display only.
    pub version: String,
    /// `API_VERSION`: the wire protocol the server speaks.
    pub api_version: i32,
    /// `MIN_CLIENT_API_VERSION`: apps speaking an older protocol must update.
    /// Missing on servers from before API version 2.
    pub min_client_api_version: Option<i32>,
    #[cfg_attr(feature = "openapi", schema(value_type = i64))]
    pub server_time_ms: Millis,
}

// ───────────────────────────── Auth ─────────────────────────────

/// `POST /api/v1/auth/create-household`
#[typeshare]
#[cfg_attr(feature = "openapi", derive(utoipa::ToSchema))]
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
pub struct CreateHouseholdRequest {
    /// The setup token printed in the server log.
    pub setup_token: String,
    pub household_name: String,
    pub username: String,
    pub display_name: String,
    pub password: String,
    pub device_name: String,
}

/// `POST /api/v1/auth/join`
#[typeshare]
#[cfg_attr(feature = "openapi", derive(utoipa::ToSchema))]
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
pub struct JoinHouseholdRequest {
    /// Invite code, e.g. `K7QM-2XRD` (case-insensitive; dashes/spaces ignored).
    pub invite_code: String,
    pub username: String,
    pub display_name: String,
    pub password: String,
    pub device_name: String,
}

/// `POST /api/v1/auth/login`
#[typeshare]
#[cfg_attr(feature = "openapi", derive(utoipa::ToSchema))]
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
pub struct LoginRequest {
    pub username: String,
    pub password: String,
    pub device_name: String,
}

/// Returned by create-household, join and login.
#[typeshare]
#[cfg_attr(feature = "openapi", derive(utoipa::ToSchema))]
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
pub struct AuthResponse {
    /// Bearer token: send it as `Authorization: Bearer <token>`.
    pub session_token: String,
    pub user: User,
    pub households: Vec<Household>,
}

#[typeshare]
#[cfg_attr(feature = "openapi", derive(utoipa::ToSchema))]
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
pub struct User {
    pub id: Uuid,
    pub username: String,
    pub display_name: String,
}

/// `GET /api/v1/me`
#[typeshare]
#[cfg_attr(feature = "openapi", derive(utoipa::ToSchema))]
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
pub struct MeResponse {
    pub user: User,
    pub households: Vec<Household>,
}

/// `PATCH /api/v1/me`
#[typeshare]
#[cfg_attr(feature = "openapi", derive(utoipa::ToSchema))]
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
pub struct UpdateMeRequest {
    pub display_name: String,
}

/// `POST /api/v1/me/password`
#[typeshare]
#[cfg_attr(feature = "openapi", derive(utoipa::ToSchema))]
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
pub struct ChangePasswordRequest {
    pub current_password: String,
    pub new_password: String,
}

/// `POST /api/v1/me/delete`: deletes the account for good. See docs/API.md for what happens
/// to the household data.
#[typeshare]
#[cfg_attr(feature = "openapi", derive(utoipa::ToSchema))]
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
pub struct DeleteAccountRequest {
    /// Current password, as a confirmation.
    pub password: String,
}

/// An item from `GET /api/v1/sessions`.
#[typeshare]
#[cfg_attr(feature = "openapi", derive(utoipa::ToSchema))]
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
pub struct Session {
    pub id: Uuid,
    pub device_name: String,
    #[cfg_attr(feature = "openapi", schema(value_type = i64))]
    pub created_at_ms: Millis,
    #[cfg_attr(feature = "openapi", schema(value_type = i64))]
    pub last_seen_at_ms: Millis,
    /// True for the session that made this request.
    pub current: bool,
    /// `device` for an app sign-in, `api` for an API token (named by `device_name`).
    /// Missing on servers from before API tokens, which means `device`.
    pub kind: Option<SessionKind>,
    /// True for a read-only API token. Missing on servers from before API tokens.
    pub read_only: Option<bool>,
}

#[typeshare]
#[cfg_attr(feature = "openapi", derive(utoipa::ToSchema))]
#[derive(Debug, Clone, Copy, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "snake_case")]
pub enum SessionKind {
    /// Signed in with username and password (the app).
    Device,
    /// An API token for scripts and LLM tools (`POST /api/v1/tokens`).
    Api,
}

// ───────────────────────────── API tokens ─────────────────────────────

/// `POST /api/v1/tokens`: creates an API token for scripts and LLM tools. Needs a signed-in
/// device session; API tokens can't create tokens.
#[typeshare]
#[cfg_attr(feature = "openapi", derive(utoipa::ToSchema))]
#[cfg_attr(feature = "openapi", schema(example = json!({"name": "Recipe importer", "read_only": false})))]
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
pub struct CreateApiTokenRequest {
    /// What the token is for, e.g. "Claude recipe import". 1–100 characters.
    pub name: String,
    /// A read-only token can read everything but change nothing. Defaults to false.
    #[serde(default)]
    pub read_only: bool,
}

/// An API token (without its secret). Item of `GET /api/v1/tokens`.
#[typeshare]
#[cfg_attr(feature = "openapi", derive(utoipa::ToSchema))]
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
pub struct ApiToken {
    pub id: Uuid,
    pub name: String,
    pub read_only: bool,
    #[cfg_attr(feature = "openapi", schema(value_type = i64))]
    pub created_at_ms: Millis,
    /// Last use, to the hour.
    #[cfg_attr(feature = "openapi", schema(value_type = i64))]
    pub last_seen_at_ms: Millis,
}

/// Returned once by `POST /api/v1/tokens`. The server only keeps a hash of `token`.
#[typeshare]
#[cfg_attr(feature = "openapi", derive(utoipa::ToSchema))]
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
pub struct CreateApiTokenResponse {
    /// Bearer token: send it as `Authorization: Bearer <token>`. Starts with `tsk_a_`.
    pub token: String,
    pub api_token: ApiToken,
}

// ───────────────────────────── Household ─────────────────────────────

#[typeshare]
#[cfg_attr(feature = "openapi", derive(utoipa::ToSchema))]
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
pub struct Household {
    pub id: Uuid,
    pub name: String,
}

#[typeshare]
#[cfg_attr(feature = "openapi", derive(utoipa::ToSchema))]
#[derive(Debug, Clone, Copy, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "snake_case")]
pub enum Role {
    Owner,
    Member,
}

#[typeshare]
#[cfg_attr(feature = "openapi", derive(utoipa::ToSchema))]
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
pub struct Member {
    pub user_id: Uuid,
    pub username: String,
    pub display_name: String,
    pub role: Role,
    #[cfg_attr(feature = "openapi", schema(value_type = i64))]
    pub joined_at_ms: Millis,
}

/// `GET /api/v1/households/{household_id}`
#[typeshare]
#[cfg_attr(feature = "openapi", derive(utoipa::ToSchema))]
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
pub struct HouseholdDetails {
    pub household: Household,
    pub members: Vec<Member>,
    /// Members can scan receipts (`POST /households/{household_id}/receipts/parse`): the
    /// owner has set up a receipt provider and the server has receipt scanning enabled.
    #[serde(default)]
    pub receipt_scanning: bool,
}

/// `PATCH /api/v1/households/{household_id}`
#[typeshare]
#[cfg_attr(feature = "openapi", derive(utoipa::ToSchema))]
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
pub struct UpdateHouseholdRequest {
    pub name: String,
}

/// `POST /api/v1/households/{household_id}/invites`
#[typeshare]
#[cfg_attr(feature = "openapi", derive(utoipa::ToSchema))]
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
pub struct InviteResponse {
    /// Single-use code, formatted `XXXX-XXXX`.
    pub code: String,
    #[cfg_attr(feature = "openapi", schema(value_type = i64))]
    pub expires_at_ms: Millis,
}

// ───────────────────────────── Meal sharing ─────────────────────────────

/// `POST /api/v1/households/{household_id}/meal-shares`: share a meal with other households
/// on this server.
#[typeshare]
#[cfg_attr(feature = "openapi", derive(utoipa::ToSchema))]
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
pub struct CreateMealShareRequest {
    pub meal_id: Uuid,
}

/// A code another household redeems to get a copy of the meal. The code only refers to the
/// meal on the server; it carries no recipe data.
#[typeshare]
#[cfg_attr(feature = "openapi", derive(utoipa::ToSchema))]
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
pub struct MealShareResponse {
    /// Code formatted `XXXX-XXXX`. Can be redeemed any number of times until it expires.
    pub code: String,
    #[cfg_attr(feature = "openapi", schema(value_type = i64))]
    pub expires_at_ms: Millis,
}

/// `POST /api/v1/households/{household_id}/meal-shares/redeem`
#[typeshare]
#[cfg_attr(feature = "openapi", derive(utoipa::ToSchema))]
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
pub struct RedeemMealShareRequest {
    pub code: String,
}

/// The copy made in the redeeming household. It arrives through sync like any other change.
#[typeshare]
#[cfg_attr(feature = "openapi", derive(utoipa::ToSchema))]
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
pub struct RedeemMealShareResponse {
    pub meal_id: Uuid,
    pub name: String,
}

// ───────────────────────────── Synced entities ─────────────────────────────

#[typeshare]
#[cfg_attr(feature = "openapi", derive(utoipa::ToSchema))]
#[derive(Debug, Clone, Copy, Serialize, Deserialize, PartialEq, Eq, Hash)]
#[serde(rename_all = "snake_case")]
pub enum EntityKind {
    Item,
    List,
    Contribution,
    Meal,
    MealIngredient,
    PlanEntry,
    ListEntry,
    Expense,
    Category,
    Store,
    ExpenseLine,
}

impl EntityKind {
    pub fn as_str(self) -> &'static str {
        match self {
            EntityKind::Item => "item",
            EntityKind::List => "list",
            EntityKind::Contribution => "contribution",
            EntityKind::Meal => "meal",
            EntityKind::MealIngredient => "meal_ingredient",
            EntityKind::PlanEntry => "plan_entry",
            EntityKind::ListEntry => "list_entry",
            EntityKind::Expense => "expense",
            EntityKind::Category => "category",
            EntityKind::Store => "store",
            EntityKind::ExpenseLine => "expense_line",
        }
    }

    pub fn parse(s: &str) -> Option<Self> {
        Some(match s {
            "item" => EntityKind::Item,
            "list" => EntityKind::List,
            "contribution" => EntityKind::Contribution,
            "meal" => EntityKind::Meal,
            "meal_ingredient" => EntityKind::MealIngredient,
            "plan_entry" => EntityKind::PlanEntry,
            "list_entry" => EntityKind::ListEntry,
            "expense" => EntityKind::Expense,
            "category" => EntityKind::Category,
            "store" => EntityKind::Store,
            "expense_line" => EntityKind::ExpenseLine,
            _ => return None,
        })
    }
}

/// A grocery item in the household catalog ("Tomatoes", "Milk").
/// The server keeps at most one live item per name, compared case- and whitespace-insensitively.
#[typeshare]
#[cfg_attr(feature = "openapi", derive(utoipa::ToSchema))]
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
pub struct ItemData {
    pub name: String,
    /// Legacy free-text category from before category entities. The server converted it to
    /// `category_id` once; current clients ignore it and never set it.
    pub category: Option<String>,
    /// Unit suggested when this item is added (see the recommended unit codes in docs/API.md).
    pub default_unit: Option<String>,
    /// Category chosen by a person. Null means "automatic": clients derive the category from
    /// the name (see docs/API.md, "Categories"), so a manual choice always wins.
    pub category_id: Option<Uuid>,
}

/// A section of a shop, e.g. "Dairy & eggs". Every household starts with the built-in ones
/// (`BUILTIN_CATEGORIES`); members can rename them, delete them and add their own.
#[typeshare]
#[cfg_attr(feature = "openapi", derive(utoipa::ToSchema))]
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
pub struct CategoryData {
    pub name: String,
    /// Built-in category this is (`"dairy"`), which automatic categorization maps names to.
    /// Null for categories people created. Set on create; can't be changed later.
    pub key: Option<String>,
}

/// A shop the household goes to, with the order its categories are laid out in, so the list
/// can be sorted along the way through the store.
#[typeshare]
#[cfg_attr(feature = "openapi", derive(utoipa::ToSchema))]
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
pub struct StoreData {
    pub name: String,
    /// Category IDs in walking order. Categories missing here come after these, in the
    /// default order. Replaced as a whole when edited. May mention deleted categories.
    pub category_order: Vec<Uuid>,
}

/// What a list holds. The kind is chosen when the list is created and can't be changed later.
#[typeshare]
#[cfg_attr(feature = "openapi", derive(utoipa::ToSchema))]
#[derive(Debug, Clone, Copy, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "snake_case")]
pub enum ListKind {
    /// Shopping list: lines are catalog items with amounts summed from contributions.
    Grocery,
    /// Plain to-do style checklist made of `list_entry`s.
    Checklist,
    /// Free-text note stored in `body`.
    Note,
}

/// A shared list, e.g. "Groceries". Each new household gets one grocery list automatically.
#[typeshare]
#[cfg_attr(feature = "openapi", derive(utoipa::ToSchema))]
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
pub struct ListData {
    pub name: String,
    /// Missing or null means `grocery` (lists created before kinds existed).
    pub kind: Option<ListKind>,
    /// Text of a `note` list. Unused for other kinds.
    pub body: Option<String>,
}

/// One line of a `checklist` list.
#[typeshare]
#[cfg_attr(feature = "openapi", derive(utoipa::ToSchema))]
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
pub struct ListEntryData {
    pub list_id: Uuid,
    pub text: String,
    pub checked: bool,
    /// Set by the server to whoever last set `checked = true`. Client values are ignored.
    pub checked_by: Option<Uuid>,
}

/// One reason an item is on a list. A list line `(list_id, item_id)` is the sum of its
/// contributions that are not purchased and not archived.
#[typeshare]
#[cfg_attr(feature = "openapi", derive(utoipa::ToSchema))]
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
pub struct ContributionData {
    pub list_id: Uuid,
    pub item_id: Uuid,
    pub amount: Option<f64>,
    pub unit: Option<String>,
    /// Set when this came from a planned meal; null for items added by hand.
    pub plan_entry_id: Option<Uuid>,
    pub note: Option<String>,
    pub purchased: bool,
    /// Set by the server to whoever last set `purchased = true`. Client values are ignored.
    pub purchased_by: Option<Uuid>,
    /// True once removed by "clear checked". Hidden from the list.
    pub archived: bool,
}

/// A known meal in the household catalog, optionally with a full recipe.
///
/// The recipe fields came with API version 3. Meals stored before have none of them, so they
/// all default to empty.
#[typeshare]
#[cfg_attr(feature = "openapi", derive(utoipa::ToSchema))]
#[derive(Debug, Clone, Default, Serialize, Deserialize, PartialEq)]
pub struct MealData {
    pub name: String,
    /// Number of servings the ingredient amounts are written for.
    pub default_servings: i32,
    pub notes: Option<String>,
    /// Where the recipe comes from.
    pub url: Option<String>,
    /// Recipe steps in order. Replaced as a whole when edited.
    #[serde(default)]
    pub steps: Vec<RecipeStep>,
    /// Preparation time in minutes.
    #[serde(default)]
    pub prep_minutes: Option<i32>,
    /// Cooking (or baking) time in minutes.
    #[serde(default)]
    pub cook_minutes: Option<i32>,
    /// Link to a picture of the dish. The server doesn't store images.
    #[serde(default)]
    pub image_url: Option<String>,
    /// Free-form tags, e.g. "kid-friendly", "meal prep".
    #[serde(default)]
    pub tags: Vec<String>,
    /// Courses, free text. Suggested: Main, Side, Dessert, Breakfast, Soup, Salad, Snack,
    /// Baking, Drink. (schema.org `recipeCategory`.)
    #[serde(default)]
    pub course: Vec<String>,
    /// Cuisine, free text, e.g. "Italian". (schema.org `recipeCuisine`.)
    #[serde(default)]
    pub cuisine: Option<String>,
    /// Diets the meal suits.
    #[serde(default)]
    pub diets: Vec<Diet>,
    #[serde(default)]
    pub difficulty: Option<RecipeDifficulty>,
}

/// One step of a recipe.
#[typeshare]
#[cfg_attr(feature = "openapi", derive(utoipa::ToSchema))]
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
pub struct RecipeStep {
    pub text: String,
    /// Heading of the part of the recipe this step starts or belongs to, e.g. "For the sauce".
    #[serde(default)]
    pub section: Option<String>,
}

/// A diet a meal suits.
#[typeshare]
#[cfg_attr(feature = "openapi", derive(utoipa::ToSchema))]
#[derive(Debug, Clone, Copy, Serialize, Deserialize, PartialEq, Eq, Hash)]
#[serde(rename_all = "snake_case")]
pub enum Diet {
    Vegetarian,
    Vegan,
    Pescatarian,
    GlutenFree,
    DairyFree,
}

/// How hard a recipe is to cook. (Not named `Difficulty`, which would clash with the
/// `MealField::Difficulty` variant in the generated Kotlin.)
#[typeshare]
#[cfg_attr(feature = "openapi", derive(utoipa::ToSchema))]
#[derive(Debug, Clone, Copy, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "snake_case")]
pub enum RecipeDifficulty {
    Easy,
    Medium,
    Hard,
}

/// One ingredient of a meal.
#[typeshare]
#[cfg_attr(feature = "openapi", derive(utoipa::ToSchema))]
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
pub struct MealIngredientData {
    pub meal_id: Uuid,
    pub item_id: Uuid,
    pub amount: Option<f64>,
    pub unit: Option<String>,
    pub note: Option<String>,
    /// Group the ingredient belongs to, e.g. "Dough". Null for ungrouped ingredients.
    #[serde(default)]
    pub section: Option<String>,
}

#[typeshare]
#[cfg_attr(feature = "openapi", derive(utoipa::ToSchema))]
#[derive(Debug, Clone, Copy, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "snake_case")]
pub enum MealSlot {
    Breakfast,
    Lunch,
    Dinner,
}

/// A meal planned for a given day and slot.
#[typeshare]
#[cfg_attr(feature = "openapi", derive(utoipa::ToSchema))]
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
pub struct PlanEntryData {
    /// Calendar date `YYYY-MM-DD`. Weeks start on Monday.
    pub date: String,
    pub slot: MealSlot,
    /// The person this meal is for; null means a household meal for everyone.
    pub owner_user_id: Option<Uuid>,
    /// A meal from the catalog. At least one of `meal_id` / `free_text` must be set.
    pub meal_id: Option<Uuid>,
    /// Ad-hoc meal name when not using the catalog ("Leftovers").
    pub free_text: Option<String>,
    /// Servings to cook. Defaults to the household size (household meals) or 1 (personal).
    pub servings: Option<i32>,
    pub note: Option<String>,
}

/// What an expense record is. Set on create; can't be changed later.
#[typeshare]
#[cfg_attr(feature = "openapi", derive(utoipa::ToSchema))]
#[derive(Debug, Clone, Copy, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "snake_case")]
pub enum ExpenseKind {
    /// Money spent for the household (or some of its members).
    Expense,
    /// A repayment between two members: `paid_by` paid `split_among[0]` back.
    Settlement,
}

/// One entry in the household's expense book.
///
/// Balances follow from the entries alone: `paid_by` is credited `amount_minor`, and each
/// member of `split_among` is debited an equal share (see docs/API.md for the exact rounding).
/// A settlement uses the same rule, which is why it moves debt back. An itemized expense has
/// `expense_line`s: each line is shared by its own members, and only the rest of the amount is
/// split among `split_among` (see `ExpenseLineData`).
#[typeshare]
#[cfg_attr(feature = "openapi", derive(utoipa::ToSchema))]
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
pub struct ExpenseData {
    /// What it was for, e.g. "Rent" or "Weekly shop".
    pub description: String,
    /// Total paid, in minor units of `currency` (cents for EUR). Greater than zero.
    #[cfg_attr(feature = "openapi", schema(value_type = i64))]
    pub amount_minor: MinorUnits,
    /// ISO 4217 code, uppercase, e.g. "EUR". Balances are kept per currency.
    pub currency: String,
    /// Calendar date `YYYY-MM-DD` of the purchase.
    pub date: String,
    /// The member who paid.
    pub paid_by: Uuid,
    /// Members who share the cost equally. Not empty, no duplicates. "The whole household" is
    /// stored as the list of members at the time, so people who join later don't owe old bills.
    pub split_among: Vec<Uuid>,
    /// Free text for grouping, e.g. "Groceries" or "Utilities".
    pub category: Option<String>,
    pub note: Option<String>,
    /// Missing or null means `expense`.
    pub kind: Option<ExpenseKind>,
}

/// One line of an itemized expense, e.g. one article on a receipt. Settlements have no lines.
///
/// Each line's `amount_minor` is split equally among the line's `split_among`; whatever the
/// lines don't cover (the expense's `amount_minor` minus the sum of its lines, which may be
/// negative) is split among the expense's `split_among`. The exact rules and rounding are in
/// docs/API.md and `docs/fixtures/expense-line-split.json`.
#[typeshare]
#[cfg_attr(feature = "openapi", derive(utoipa::ToSchema))]
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
pub struct ExpenseLineData {
    /// The expense this line belongs to. Set on create; can't be changed later.
    pub expense_id: Uuid,
    /// What it was, e.g. "Shampoo". 1–200 characters.
    pub name: String,
    /// Price in minor units of the expense's currency. Not zero; negative for returns,
    /// bottle deposit refunds and discounts.
    #[cfg_attr(feature = "openapi", schema(value_type = i64))]
    pub amount_minor: MinorUnits,
    /// Members who share this line equally. Not empty, no duplicates. They needn't be in the
    /// expense's `split_among`.
    pub split_among: Vec<Uuid>,
    /// Display order within the expense, ascending; ties are broken by line ID.
    pub position: i32,
}

/// Full data of a synced entity, tagged by kind:
/// `{"type": "item", "value": {"name": "Milk", ...}}`.
#[typeshare]
#[cfg_attr(feature = "openapi", derive(utoipa::ToSchema))]
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
#[serde(tag = "type", content = "value", rename_all = "snake_case")]
pub enum EntityData {
    Item(ItemData),
    List(ListData),
    Contribution(ContributionData),
    Meal(MealData),
    MealIngredient(MealIngredientData),
    PlanEntry(PlanEntryData),
    ListEntry(ListEntryData),
    Expense(ExpenseData),
    Category(CategoryData),
    Store(StoreData),
    ExpenseLine(ExpenseLineData),
}

impl EntityData {
    pub fn kind(&self) -> EntityKind {
        match self {
            EntityData::Item(_) => EntityKind::Item,
            EntityData::List(_) => EntityKind::List,
            EntityData::Contribution(_) => EntityKind::Contribution,
            EntityData::Meal(_) => EntityKind::Meal,
            EntityData::MealIngredient(_) => EntityKind::MealIngredient,
            EntityData::PlanEntry(_) => EntityKind::PlanEntry,
            EntityData::ListEntry(_) => EntityKind::ListEntry,
            EntityData::Expense(_) => EntityKind::Expense,
            EntityData::Category(_) => EntityKind::Category,
            EntityData::Store(_) => EntityKind::Store,
            EntityData::ExpenseLine(_) => EntityKind::ExpenseLine,
        }
    }
}

// ───────────── Field updates (one field per op, last-writer-wins) ─────────────
// Each variant's `type` matches the field name in the corresponding `*Data` struct.

#[typeshare]
#[cfg_attr(feature = "openapi", derive(utoipa::ToSchema))]
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
#[serde(tag = "type", content = "value", rename_all = "snake_case")]
pub enum ItemField {
    Name(String),
    /// Legacy, see `ItemData::category`.
    Category(Option<String>),
    DefaultUnit(Option<String>),
    /// Set a category by hand, or `null` to go back to automatic.
    CategoryId(Option<Uuid>),
}

#[typeshare]
#[cfg_attr(feature = "openapi", derive(utoipa::ToSchema))]
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
#[serde(tag = "type", content = "value", rename_all = "snake_case")]
pub enum CategoryField {
    Name(String),
}

#[typeshare]
#[cfg_attr(feature = "openapi", derive(utoipa::ToSchema))]
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
#[serde(tag = "type", content = "value", rename_all = "snake_case")]
pub enum StoreField {
    Name(String),
    CategoryOrder(Vec<Uuid>),
}

#[typeshare]
#[cfg_attr(feature = "openapi", derive(utoipa::ToSchema))]
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
#[serde(tag = "type", content = "value", rename_all = "snake_case")]
pub enum ListField {
    Name(String),
    Body(Option<String>),
}

#[typeshare]
#[cfg_attr(feature = "openapi", derive(utoipa::ToSchema))]
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
#[serde(tag = "type", content = "value", rename_all = "snake_case")]
pub enum ListEntryField {
    ListId(Uuid),
    Text(String),
    /// Check (true) or uncheck (false). The server sets `checked_by` to match.
    Checked(bool),
}

#[typeshare]
#[cfg_attr(feature = "openapi", derive(utoipa::ToSchema))]
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
#[serde(tag = "type", content = "value", rename_all = "snake_case")]
pub enum ContributionField {
    ListId(Uuid),
    Amount(Option<f64>),
    Unit(Option<String>),
    Note(Option<String>),
    /// Check (true) or uncheck (false). The server sets `purchased_by` to match.
    Purchased(bool),
    Archived(bool),
}

#[typeshare]
#[cfg_attr(feature = "openapi", derive(utoipa::ToSchema))]
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
#[serde(tag = "type", content = "value", rename_all = "snake_case")]
pub enum MealField {
    Name(String),
    DefaultServings(i32),
    Notes(Option<String>),
    Url(Option<String>),
    /// Replaces all steps.
    Steps(Vec<RecipeStep>),
    PrepMinutes(Option<i32>),
    CookMinutes(Option<i32>),
    ImageUrl(Option<String>),
    Tags(Vec<String>),
    Course(Vec<String>),
    Cuisine(Option<String>),
    Diets(Vec<Diet>),
    Difficulty(Option<RecipeDifficulty>),
}

#[typeshare]
#[cfg_attr(feature = "openapi", derive(utoipa::ToSchema))]
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
#[serde(tag = "type", content = "value", rename_all = "snake_case")]
pub enum MealIngredientField {
    ItemId(Uuid),
    Amount(Option<f64>),
    Unit(Option<String>),
    Note(Option<String>),
    Section(Option<String>),
}

#[typeshare]
#[cfg_attr(feature = "openapi", derive(utoipa::ToSchema))]
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
#[serde(tag = "type", content = "value", rename_all = "snake_case")]
pub enum PlanEntryField {
    Date(String),
    Slot(MealSlot),
    OwnerUserId(Option<Uuid>),
    MealId(Option<Uuid>),
    FreeText(Option<String>),
    Servings(Option<i32>),
    Note(Option<String>),
}

#[typeshare]
#[cfg_attr(feature = "openapi", derive(utoipa::ToSchema))]
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
#[serde(tag = "type", content = "value", rename_all = "snake_case")]
pub enum ExpenseField {
    Description(String),
    #[cfg_attr(feature = "openapi", schema(value_type = i64))]
    AmountMinor(MinorUnits),
    Currency(String),
    Date(String),
    PaidBy(Uuid),
    SplitAmong(Vec<Uuid>),
    Category(Option<String>),
    Note(Option<String>),
}

/// There's no `expense_id` variant: a line stays with its expense.
#[typeshare]
#[cfg_attr(feature = "openapi", derive(utoipa::ToSchema))]
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
#[serde(tag = "type", content = "value", rename_all = "snake_case")]
pub enum ExpenseLineField {
    Name(String),
    #[cfg_attr(feature = "openapi", schema(value_type = i64))]
    AmountMinor(MinorUnits),
    SplitAmong(Vec<Uuid>),
    Position(i32),
}

// ───────────────────────────── Sync protocol ─────────────────────────────

/// What an op does to its entity.
#[typeshare]
#[cfg_attr(feature = "openapi", derive(utoipa::ToSchema))]
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
#[serde(tag = "type", content = "value", rename_all = "snake_case")]
#[allow(clippy::large_enum_variant)] // wire type; `Create` carries a whole meal with its recipe
pub enum OpAction {
    /// Create the entity with all its fields. If it already exists, each field is set by
    /// last-writer-wins. If it was deleted, a newer create brings it back.
    Create(EntityData),
    /// Delete the entity. It's kept as a tombstone so other devices learn about the delete.
    Delete(EntityKind),
    SetItem(ItemField),
    SetList(ListField),
    SetContribution(ContributionField),
    SetMeal(MealField),
    SetMealIngredient(MealIngredientField),
    SetPlanEntry(PlanEntryField),
    SetListEntry(ListEntryField),
    SetExpense(ExpenseField),
    SetCategory(CategoryField),
    SetStore(StoreField),
    SetExpenseLine(ExpenseLineField),
}

/// A single change made by a client. Applying an op twice has no extra effect,
/// so clients can retry a batch freely.
#[typeshare]
#[cfg_attr(feature = "openapi", derive(utoipa::ToSchema))]
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
pub struct Op {
    pub entity_id: Uuid,
    /// Hybrid logical clock timestamp, `<12 hex ms>-<4 hex counter>-<node id>`,
    /// e.g. `0193a4f1c2d0-0000-7f3a9c01e5b24d88`. Lowercase. Compared as a string.
    pub hlc: String,
    pub action: OpAction,
}

/// `POST /api/v1/households/{household_id}/sync`: sends local ops and pulls remote changes in one round trip.
#[typeshare]
#[cfg_attr(feature = "openapi", derive(utoipa::ToSchema))]
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
pub struct SyncRequest {
    /// Last `cursor` this client received (0 for a full sync).
    #[cfg_attr(feature = "openapi", schema(value_type = i64))]
    pub since: Seq,
    /// Ops to apply, in the order they were made locally. May be empty.
    #[serde(default)]
    pub ops: Vec<Op>,
    /// Maximum number of changes to return (default 500, max 2000).
    pub limit: Option<i32>,
}

#[typeshare]
#[cfg_attr(feature = "openapi", derive(utoipa::ToSchema))]
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
pub struct SyncResponse {
    /// Entities changed after `since`, oldest first. Includes the client's own applied ops.
    pub changes: Vec<Entity>,
    /// Items merged into an existing item with the same name since `since`.
    /// Clients must replace `alias_id` with `target_id` wherever it's used.
    pub aliases: Vec<ItemAlias>,
    /// Ops from this request that were refused. Every other op was applied, or ignored as
    /// stale, so drop it from the outbox.
    pub rejected: Vec<RejectedOp>,
    /// Use as `since` in the next request.
    #[cfg_attr(feature = "openapi", schema(value_type = i64))]
    pub cursor: Seq,
    /// True if more changes are waiting: sync again right away.
    pub has_more: bool,
    /// True if `since` was ahead of the server (e.g. the server was restored from a backup).
    /// The response is then a full sync from 0: the client must drop all synced local data
    /// (keeping its pending outbox) before applying `changes`.
    pub full_resync: bool,
    #[cfg_attr(feature = "openapi", schema(value_type = i64))]
    pub server_time_ms: Millis,
}

/// Current state of a synced entity.
#[typeshare]
#[cfg_attr(feature = "openapi", derive(utoipa::ToSchema))]
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
pub struct Entity {
    pub id: Uuid,
    #[cfg_attr(feature = "openapi", schema(value_type = i64))]
    pub seq: Seq,
    /// Tombstone. Never returned on a full sync (`since = 0`).
    pub deleted: bool,
    pub data: EntityData,
    pub updated_by: Option<Uuid>,
    #[cfg_attr(feature = "openapi", schema(value_type = i64))]
    pub updated_at_ms: Millis,
}

#[typeshare]
#[cfg_attr(feature = "openapi", derive(utoipa::ToSchema))]
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
pub struct ItemAlias {
    pub alias_id: Uuid,
    pub target_id: Uuid,
    #[cfg_attr(feature = "openapi", schema(value_type = i64))]
    pub seq: Seq,
}

#[typeshare]
#[cfg_attr(feature = "openapi", derive(utoipa::ToSchema))]
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
pub struct RejectedOp {
    /// Position of the op in `SyncRequest.ops`.
    pub index: i32,
    pub entity_id: Uuid,
    pub code: RejectCode,
    pub message: String,
}

#[typeshare]
#[cfg_attr(feature = "openapi", derive(utoipa::ToSchema))]
#[derive(Debug, Clone, Copy, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "snake_case")]
pub enum RejectCode {
    /// `hlc` is not well formed.
    InvalidHlc,
    /// `hlc` is more than 5 minutes ahead of server time. Correct the clock using `server_time_ms`.
    ClockSkew,
    /// The entity doesn't exist in this household (for set ops).
    NotFound,
    /// The entity exists but has a different kind than the op expects.
    KindMismatch,
    /// A referenced entity or user doesn't exist in this household.
    InvalidReference,
    /// The resulting entity would be invalid (e.g. empty name).
    Validation,
}

// ───────────────────────────── Live updates ─────────────────────────────

/// Message pushed over `GET /api/v1/households/{household_id}/live` (WebSocket).
/// Events are only signals: on `changed`, call sync if `cursor` is newer than yours.
#[typeshare]
#[cfg_attr(feature = "openapi", derive(utoipa::ToSchema))]
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
pub struct LiveEvent {
    pub kind: LiveEventKind,
    /// The household's latest change sequence number.
    #[cfg_attr(feature = "openapi", schema(value_type = i64))]
    pub cursor: Seq,
}

#[typeshare]
#[cfg_attr(feature = "openapi", derive(utoipa::ToSchema))]
#[derive(Debug, Clone, Copy, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "snake_case")]
pub enum LiveEventKind {
    /// Sent once right after connecting.
    Hello,
    /// Synced entities changed.
    Changed,
    /// Household name or members changed: refetch `GET /households/{id}`.
    HouseholdChanged,
}

// ───────────────────────────── Recipe import ─────────────────────────────

/// `POST /api/v1/recipes/parse`: the page to read a recipe from.
#[typeshare]
#[cfg_attr(feature = "openapi", derive(utoipa::ToSchema))]
#[cfg_attr(feature = "openapi", schema(example = json!({"url": "https://example.com/recipes/lasagne"})))]
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
pub struct ParseRecipeRequest {
    /// `http` or `https` URL of a recipe page.
    pub url: String,
}

/// A recipe read from a web page, for the user to review. Nothing is saved: the client shows
/// it, lets the user fix it and match ingredients to items, then saves a meal as usual
/// (sync, or `POST /households/{household_id}/meals`).
#[typeshare]
#[cfg_attr(feature = "openapi", derive(utoipa::ToSchema))]
#[cfg_attr(feature = "openapi", schema(example = json!({
    "recipe_found": true,
    "source_url": "https://example.com/recipes/lasagne",
    "name": "Lasagne al forno",
    "servings": 6,
    "prep_minutes": 45,
    "cook_minutes": 120,
    "image_url": "https://example.com/images/lasagne.jpg",
    "tags": ["meal prep"],
    "course": ["Main"],
    "cuisine": "Italian",
    "diets": [],
    "difficulty": null,
    "steps": [
        {"text": "Brown the minced beef with the onion.", "section": "Ragù"},
        {"text": "Layer pasta, ragù and béchamel.", "section": "Assembly"}
    ],
    "ingredients": [
        {"raw": "500 g minced beef", "amount": 500.0, "unit": "g", "name": "minced beef", "note": null, "section": null},
        {"raw": "1 onion, finely chopped", "amount": 1.0, "unit": null, "name": "onion", "note": "finely chopped", "section": null}
    ]
})))]
#[derive(Debug, Clone, Default, Serialize, Deserialize, PartialEq)]
pub struct RecipeDraft {
    /// True if the page had a schema.org `Recipe` (JSON-LD). If false, only `name`,
    /// `image_url` and `source_url` are filled in (from the page title and preview image).
    pub recipe_found: bool,
    /// The page's address after redirects, or its canonical URL. Save it as the meal's `url`.
    pub source_url: String,
    /// Recipe name. Empty if the page has no usable title.
    pub name: String,
    /// Servings the ingredient amounts are for (`recipeYield`). Save as `default_servings`.
    pub servings: Option<i32>,
    pub prep_minutes: Option<i32>,
    /// Cooking time. Falls back to the total time minus the prep time when the page only has
    /// a total time.
    pub cook_minutes: Option<i32>,
    pub image_url: Option<String>,
    /// From `keywords`: trimmed, deduplicated, at most 10.
    pub tags: Vec<String>,
    pub course: Vec<String>,
    pub cuisine: Option<String>,
    pub diets: Vec<Diet>,
    /// Not part of schema.org, so always null for now.
    pub difficulty: Option<RecipeDifficulty>,
    pub steps: Vec<RecipeStep>,
    pub ingredients: Vec<IngredientDraft>,
}

/// One ingredient line of an imported recipe, split into amount, unit and name. Matching the
/// name to an item of the household is left to the client.
#[typeshare]
#[cfg_attr(feature = "openapi", derive(utoipa::ToSchema))]
#[derive(Debug, Clone, Default, Serialize, Deserialize, PartialEq)]
pub struct IngredientDraft {
    /// The line as written on the page (HTML removed, spaces collapsed).
    pub raw: String,
    /// For a range (`2-3`), the upper bound.
    pub amount: Option<f64>,
    /// A recommended unit code (`g`, `kg`, `ml`, `l`, `tsp`, `tbsp`, `pcs`) where the page's
    /// unit maps to one, otherwise a short English unit (`cup`, `pinch`, `can`, `clove`…).
    /// Null when the line has no unit (e.g. "2 eggs").
    pub unit: Option<String>,
    /// What to buy, e.g. "onion". The whole line if it couldn't be split.
    pub name: String,
    /// Text after a comma or in parentheses, e.g. "finely chopped".
    pub note: Option<String>,
    /// Ingredient group from a heading line like "For the sauce:".
    pub section: Option<String>,
}

// ───────────────────────────── Receipt scanning ─────────────────────────────

/// `GET /api/v1/households/{household_id}/receipt-provider`: the household's receipt
/// scanning setup. The API key itself never leaves the server.
#[typeshare]
#[cfg_attr(feature = "openapi", derive(utoipa::ToSchema))]
#[cfg_attr(feature = "openapi", schema(example = json!({
    "configured": true,
    "model": "anthropic/claude-haiku-5.5",
    "fallback_model": "google/gemini-3.5-flash-lite",
    "key_hint": "sk-or-…dad"
})))]
#[derive(Debug, Clone, Default, Serialize, Deserialize, PartialEq)]
pub struct ReceiptProviderSettings {
    /// An OpenRouter key and model are set up.
    pub configured: bool,
    /// OpenRouter model ID, e.g. `anthropic/claude-haiku-5.5`. Null when not configured.
    pub model: Option<String>,
    /// Model OpenRouter tries when the first one fails.
    pub fallback_model: Option<String>,
    /// The start and end of the key, e.g. `sk-or-…dad`, to recognize it.
    pub key_hint: Option<String>,
}

/// `PUT /api/v1/households/{household_id}/receipt-provider` (owner only).
#[typeshare]
#[cfg_attr(feature = "openapi", derive(utoipa::ToSchema))]
#[cfg_attr(feature = "openapi", schema(example = json!({
    "api_key": "sk-or-v1-…",
    "model": "anthropic/claude-haiku-5.5",
    "fallback_model": "google/gemini-3.5-flash-lite"
})))]
#[derive(Debug, Clone, Default, Serialize, Deserialize, PartialEq)]
pub struct UpdateReceiptProviderRequest {
    /// OpenRouter API key. Leave it out to keep the stored one (e.g. to change only the model).
    #[serde(default)]
    pub api_key: Option<String>,
    /// OpenRouter model ID. Must accept images and support structured outputs.
    pub model: String,
    /// Optional second model, tried by OpenRouter when the first one fails.
    #[serde(default)]
    pub fallback_model: Option<String>,
}

/// A model for reading receipts, from `GET /api/v1/households/{household_id}/receipt-provider/models`.
#[typeshare]
#[cfg_attr(feature = "openapi", derive(utoipa::ToSchema))]
#[cfg_attr(feature = "openapi", schema(example = json!({
    "id": "anthropic/claude-haiku-5.5",
    "name": "Anthropic: Claude Haiku 5.5",
    "recommended": true,
    "suggested_fallback": "google/gemini-3.5-flash-lite",
    "cost_per_receipt_usd": 0.0095
})))]
#[derive(Debug, Clone, Default, Serialize, Deserialize, PartialEq)]
pub struct ReceiptModel {
    /// OpenRouter model ID.
    pub id: String,
    /// Display name from OpenRouter.
    pub name: String,
    /// Read the test receipts reliably in Tasky's evaluation. Recommended models come first,
    /// the default one first of all.
    pub recommended: bool,
    /// For recommended models: a good fallback model (the next recommended one).
    pub suggested_fallback: Option<String>,
    /// Estimated cost of reading one receipt in US dollars (about 2,000 prompt and 1,500
    /// completion tokens at OpenRouter's listed prices). Null if OpenRouter lists no prices.
    pub cost_per_receipt_usd: Option<f64>,
}

/// `POST /api/v1/households/{household_id}/receipt-provider/test`: the bundled sample receipt
/// read with the household's settings.
#[typeshare]
#[cfg_attr(feature = "openapi", derive(utoipa::ToSchema))]
#[cfg_attr(feature = "openapi", schema(example = json!({
    "ok": true, "lines_matched": 44, "lines_expected": 44, "seconds": 8.1
})))]
#[derive(Debug, Clone, Default, Serialize, Deserialize, PartialEq)]
pub struct ReceiptProviderTestResult {
    /// Every line (name and amount) and the total were read right.
    pub ok: bool,
    /// Lines of the sample receipt read right (same amount, similar name).
    pub lines_matched: i32,
    pub lines_expected: i32,
    /// How long the model took.
    pub seconds: f64,
}

/// A receipt read from a photo (`POST /api/v1/households/{household_id}/receipts/parse`),
/// for the user to review. Nothing is saved: the client shows it in the itemize screen and
/// saves an expense with lines as usual.
#[typeshare]
#[cfg_attr(feature = "openapi", derive(utoipa::ToSchema))]
#[cfg_attr(feature = "openapi", schema(example = json!({
    "merchant": "REWE",
    "date": "2026-11-28",
    "currency": "EUR",
    "total_minor": 1291,
    "lines": [
        {"name": "STEAKHUEFTE", "amount_minor": 1016},
        {"name": "PFAND 0,25 EURO", "amount_minor": 25},
        {"name": "LEERGUT EINWEG", "amount_minor": -125}
    ],
    "sum_mismatch_minor": -375
})))]
#[derive(Debug, Clone, Default, Serialize, Deserialize, PartialEq)]
pub struct ReceiptDraft {
    /// Shop name, if the model read one.
    pub merchant: Option<String>,
    /// Purchase date `YYYY-MM-DD`, when legible.
    pub date: Option<String>,
    /// ISO 4217 code (uppercase) as read from the receipt; `EUR` when it shows none.
    pub currency: String,
    /// The final amount paid, in minor units of `currency`.
    #[cfg_attr(feature = "openapi", schema(value_type = i64))]
    pub total_minor: MinorUnits,
    /// Priced lines in receipt order. Lines of 0.00 are left out. Names are 1–200 characters.
    pub lines: Vec<ReceiptDraftLine>,
    /// Sum of the lines minus the total, when they differ: a hint that a line was misread or
    /// missed. Null when they match.
    #[cfg_attr(feature = "openapi", schema(value_type = Option<i64>))]
    pub sum_mismatch_minor: Option<MinorUnits>,
}

/// One line of a [`ReceiptDraft`].
#[typeshare]
#[cfg_attr(feature = "openapi", derive(utoipa::ToSchema))]
#[derive(Debug, Clone, Default, Serialize, Deserialize, PartialEq)]
pub struct ReceiptDraftLine {
    /// Item text as printed.
    pub name: String,
    /// Line total in minor units; negative for returns, deposit refunds and discounts. Not 0.
    #[cfg_attr(feature = "openapi", schema(value_type = i64))]
    pub amount_minor: MinorUnits,
}
