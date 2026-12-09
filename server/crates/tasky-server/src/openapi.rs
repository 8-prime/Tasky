//! OpenAPI 3.1 description of `/api/v1`, generated from the handlers and the `tasky-api` types.
//! Served at `GET /api/v1/openapi.json`; a copy is committed as `docs/openapi.json` and a test
//! fails when it is out of date (`UPDATE_OPENAPI=1 cargo test` rewrites it).

use std::sync::LazyLock;

use tasky_api::API_VERSION;
use utoipa::{
    Modify, OpenApi,
    openapi::security::{HttpAuthScheme, HttpBuilder, SecurityScheme},
};

use crate::{live, receipts, recipe_import, rest, routes};

const DESCRIPTION: &str = "\
Self-hosted shared meal planner and shopping list. Full protocol notes: docs/API.md.

**Auth:** `Authorization: Bearer <token>`. Tokens are app sessions (`tsk_s_…`, from login) or \
API tokens (`tsk_a_…`, created with `POST /api/v1/tokens` from a signed-in session). An API \
token acts as its user in every household they belong to. It can't manage tokens, sessions, \
the password, the profile, invites or the account (`403 forbidden`); a read-only token can't \
change anything (`403 read_only_token`).

**REST API:** `/api/v1/households/{household_id}/meals`, `/items`, `/categories`, `/lists` and \
`/plan` are plain JSON views of the household data for scripts and LLM tools. Writes become \
normal synced changes, so the app shows them at once. Get the household ID from `GET /api/v1/me`.

**Recipe import:** `POST /api/v1/recipes/parse {\"url\": …}` reads a recipe page into a draft \
without saving anything; save it with `POST /api/v1/households/{household_id}/meals`.

**Receipt scanning:** the household owner sets up an OpenRouter key and model with \
`PUT /api/v1/households/{household_id}/receipt-provider`; members then send receipt photos (JPEG) to \
`POST /api/v1/households/{household_id}/receipts/parse` and get the lines as a draft, without saving anything.

**Sharing meals:** `POST /api/v1/households/{household_id}/meal-shares {\"meal_id\": …}` returns a \
code; another household on this server redeems it with \
`POST /api/v1/households/{household_id}/meal-shares/redeem {\"code\": …}` and gets its own copy.

**Versions:** the app sends `X-Tasky-Api-Version` on every request. Requests with an API token, \
and requests to the REST API, don't need it (a missing header counts as the current version). Every response carries \
`X-Tasky-Server-Api-Version` and `X-Tasky-Min-Client-Api-Version`.

**Errors:** every non-2xx response has the body `{\"error\": ErrorCode, \"message\": \"…\"}`.";

#[derive(OpenApi)]
#[openapi(
    info(title = "Tasky API", description = DESCRIPTION),
    paths(
        routes::server_info,
        routes::openapi_json,
        routes::auth::create_household,
        routes::auth::join,
        routes::auth::login,
        routes::auth::logout,
        routes::account::me,
        routes::account::update_me,
        routes::account::change_password,
        routes::account::delete_account,
        routes::account::sessions,
        routes::account::revoke_session,
        routes::tokens::create,
        routes::tokens::list,
        routes::tokens::revoke,
        routes::household::get,
        routes::household::update,
        routes::household::create_invite,
        routes::meal_shares::create,
        routes::meal_shares::redeem,
        routes::sync::sync,
        live::live,
        rest::meals::list,
        rest::meals::create,
        rest::meals::get,
        rest::meals::pdf,
        rest::meals::update,
        rest::meals::delete,
        rest::items::list,
        rest::items::create,
        rest::items::categories,
        rest::lists::list,
        rest::lists::get,
        rest::lists::add_entry,
        rest::plan::list,
        rest::plan::create,
        rest::plan::delete,
        recipe_import::parse,
        receipts::get_provider,
        receipts::put_provider,
        receipts::delete_provider,
        receipts::models,
        receipts::test,
        receipts::parse,
    ),
    modifiers(&BearerAuth),
    tags(
        (name = "server", description = "Server information"),
        (name = "auth", description = "Households, accounts and sign-in"),
        (name = "account", description = "The signed-in user and their sessions"),
        (name = "tokens", description = "API tokens for scripts and LLM tools"),
        (name = "household", description = "Household details and invites"),
        (name = "meal-shares", description = "Sharing meals with other households on this server (as copies)"),
        (name = "sync", description = "Sync protocol used by the app"),
        (name = "meals", description = "REST API for scripts and LLM tools: meals with ingredients"),
        (name = "items", description = "REST API for scripts and LLM tools: item catalog and categories"),
        (name = "lists", description = "REST API for scripts and LLM tools: lists"),
        (name = "plan", description = "REST API for scripts and LLM tools: meal plan"),
        (name = "recipes", description = "Reading recipes from web pages (drafts, nothing is saved)"),
        (name = "receipts", description = "Reading receipt photos with the household's OpenRouter key (drafts, nothing is saved)"),
    )
)]
struct ApiDoc;

struct BearerAuth;

impl Modify for BearerAuth {
    fn modify(&self, openapi: &mut utoipa::openapi::OpenApi) {
        let components = openapi.components.get_or_insert_with(Default::default);
        components.add_security_scheme(
            "bearer",
            SecurityScheme::Http(
                HttpBuilder::new()
                    .scheme(HttpAuthScheme::Bearer)
                    .description(Some(
                        "App session token (`tsk_s_…`) or API token (`tsk_a_…`)",
                    ))
                    .build(),
            ),
        );
    }
}

/// The spec. `info.version` is the wire `API_VERSION`, not the release version, so the spec
/// only changes when the API does.
pub fn spec() -> utoipa::openapi::OpenApi {
    let mut doc = ApiDoc::openapi();
    doc.info.version = API_VERSION.to_string();
    doc
}

/// The spec as pretty-printed JSON, built once.
pub fn spec_json() -> &'static str {
    static JSON: LazyLock<String> =
        LazyLock::new(|| spec().to_pretty_json().expect("OpenAPI spec serializes"));
    &JSON
}
