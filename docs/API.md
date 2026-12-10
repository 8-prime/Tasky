# Tasky API (v1)

The server's HTTP + WebSocket contract, written for client authors (the Android app and the web client).
The Rust types in [`server/crates/tasky-api/src/lib.rs`](../server/crates/tasky-api/src/lib.rs) are the source of truth.
Kotlin models generated from them are in [`api/kotlin/TaskyApi.kt`](../api/kotlin/TaskyApi.kt), TypeScript models for the web client in [`web/src/lib/api/tasky-api.ts`](../web/src/lib/api/tasky-api.ts) (regenerate both with `scripts/gen-api.sh`).
A machine-readable OpenAPI 3.1 spec is served at `GET /api/v1/openapi.json` (copy: [`openapi.json`](openapi.json)).

## Conventions

- Base path: `https://<host>/api/v1`. JSON request and response bodies, with `snake_case` keys.
- **Version:** send `X-Tasky-Api-Version: <API version the app speaks>` with every request (see "Versions").
- **Auth:** send `Authorization: Bearer <session_token>`. Tokens never expire on their own. They end on logout, when the session is revoked, or when the password changes (which signs out every other session, API tokens included). Scripts use [API tokens](#api-tokens) the same way.
- **IDs** are UUID strings. Clients create the IDs of synced entities themselves (UUIDv7 recommended).
- **Timestamps** are Unix epoch milliseconds (`*_ms`, type `Long`).
- **Tagged unions** are always `{"type": "<variant>", "value": <payload>}`. This matches kotlinx.serialization's default polymorphic encoding (`classDiscriminator = "type"`), so the generated sealed classes decode as-is.
- Optional fields may be left out or sent as `null`. Use `Json { ignoreUnknownKeys = true }` on the client so it keeps working when new fields are added.
- **Errors:** every non-2xx response has the body `{"error": ErrorCode, "message": "human readable"}`.

| HTTP | `error` | When |
|---|---|---|
| 400 | `bad_request`, `validation` | Malformed or invalid input |
| 401 | `unauthorized` | Missing, unknown or revoked session token → go to sign-in |
| 401 | `invalid_credentials` | Wrong username/password |
| 403 | `invalid_setup_token` | Wrong household-creation token |
| 403 | `invalid_invite` | Invite code unknown, used or expired |
| 403 | `forbidden` | Not allowed with an API token (see [API tokens](#api-tokens)) |
| 403 | `read_only_token` | A read-only API token tried to change something |
| 404 | `not_found` | Includes households you're not a member of |
| 409 | `username_taken` | |
| 400 | `invalid_url`, `blocked_address` | [Recipe import](#importing-recipes): not an `http(s)` URL, or a local/private address |
| 422 | `not_html` | Recipe import: the URL isn't a web page |
| 502 | `fetch_failed`, `too_large` | Recipe import: the page couldn't be loaded, or is over 3 MB |
| 426 | `client_outdated` | The app's API version is older than the server accepts: the app must be updated |
| 500 | `internal` | |

## Versions

The wire protocol has an integer API version (`API_VERSION` in `tasky-api`, `ApiVersions.APP` in the app). It goes up
whenever older apps can't work with the server any more, e.g. when a new entity kind appears that they can't decode.

| API version | Change |
|---|---|
| 1 | First release. |
| 2 | Categories and stores; version headers and `client_outdated`. |
| 3 | Recipes: steps, prep/cook times, image, tags, course, cuisine, diets, difficulty on `meal`; `section` on `meal_ingredient`. Apps before 3 can't decode the new field changes, so the server refuses them. |
| 4 | Meal sharing (`/households/{hid}/meal-shares`). Only new endpoints: apps speaking 3 keep working and needn't bump, and the app and web client still send 3. |
| 5 | Itemized expenses: the `expense_line` entity (`set_expense_line`). The minimum client version is 5: an older app would split itemized expenses equally and show wrong balances, so the server refuses apps below 5. The web client and the Android app send 5 and need a server with 5. |

- **App → server:** every request carries `X-Tasky-Api-Version`. A missing header counts as version 1.
  Requests below the server's `MIN_CLIENT_API_VERSION` get `426 client_outdated` (except `GET /server-info`
  and `GET /openapi.json`), so an old app learns it must update instead of failing to read data.
- **Scripts and LLM tools** don't speak the sync protocol's versions and needn't send the header: on requests
  with an API token (`Bearer tsk_a_…`) a missing header counts as the current version. App sessions
  (`tsk_s_…`) keep the rule above, so apps behave exactly as before. The same goes for requests to the
  [REST API](#rest-api-for-scripts-and-llms) (`/households/{hid}/meals` etc.), whatever token they carry,
  since apps don't use it. A header that is sent is always checked.
- **Server → app:** every `/api/v1` response carries `X-Tasky-Server-Api-Version` and
  `X-Tasky-Min-Client-Api-Version`; `ServerInfo` has the same as `api_version` and `min_client_api_version`
  (missing on servers before version 2, which means 1).
- **The app** checks `GET /server-info` before its first other request and re-evaluates the headers on every
  response. If the server needs a newer app, or the server is older than the app's `ApiVersions.MIN_SERVER`,
  it stops syncing (edits stay in the outbox, so nothing is sent to a server that might reject it), shows a banner
  saying who has to update, and resumes on its own once versions fit. Responses without the headers (e.g. a
  proxy's error page) don't change the verdict.
- **Releasing a breaking change:** bump `API_VERSION` (and usually `MIN_CLIENT_API_VERSION`) in `tasky-api`,
  and `ApiVersions.APP` / `MIN_SERVER` in the app. Additive changes old apps can live with don't need a bump.

## Endpoints

| Method & path | Auth | Request → Response |
|---|---|---|
| `GET /healthz` (no `/api/v1` prefix) | – | `ok` |
| `GET /server-info` | – | → `ServerInfo` (use to validate a server URL and check versions; works without the version header) |
| `POST /auth/create-household` | – | `CreateHouseholdRequest` → `AuthResponse` |
| `POST /auth/join` | – | `JoinHouseholdRequest` → `AuthResponse` |
| `POST /auth/login` | – | `LoginRequest` → `AuthResponse` |
| `POST /auth/logout` | ✓ | → empty 200 |
| `GET /me` | ✓ | → `MeResponse` |
| `PATCH /me` | ✓ | `UpdateMeRequest` → `MeResponse` |
| `POST /me/password` | ✓ | `ChangePasswordRequest` → 204 |
| `POST /me/delete` | ✓ | `DeleteAccountRequest` → 204 (see [Deleting an account](#deleting-an-account)) |
| `GET /openapi.json` | – | → OpenAPI 3.1 spec of `/api/v1` (works without the version header) |
| `GET /sessions` | ✓ | → `[Session]` (devices and API tokens, see `kind`) |
| `DELETE /sessions/{id}` | device | → 204 (own sessions only) |
| `POST /tokens` | device | `CreateApiTokenRequest` → `CreateApiTokenResponse` (see [API tokens](#api-tokens)) |
| `GET /tokens` | device | → `[ApiToken]` (your API tokens) |
| `DELETE /tokens/{id}` | device | → 204 (own API tokens only) |
| `GET /households/{hid}` | member | → `HouseholdDetails` (name, members, `receipt_scanning`) |
| `PATCH /households/{hid}` | member | `UpdateHouseholdRequest` → `HouseholdDetails` |
| `POST /households/{hid}/invites` | member | (empty body) → `InviteResponse` |
| `POST /households/{hid}/meal-shares` | member | `CreateMealShareRequest` → 201 `MealShareResponse` (see [Sharing meals](#sharing-meals)) |
| `POST /households/{hid}/meal-shares/redeem` | member | `RedeemMealShareRequest` → 201 `RedeemMealShareResponse` |
| `POST /households/{hid}/sync` | member | `SyncRequest` → `SyncResponse` |
| `GET /households/{hid}/live` | member | WebSocket upgrade, streams `LiveEvent` |
| `/households/{hid}/meals`, `/items`, `/categories`, `/lists`, `/plan` | member | [REST API for scripts and LLMs](#rest-api-for-scripts-and-llms) |
| `POST /recipes/parse` | ✓ | `ParseRecipeRequest` → `RecipeDraft` (see [Importing recipes](#importing-recipes); nothing is saved) |
| `GET /households/{hid}/receipt-provider` | member | → `ReceiptProviderSettings` (see [Receipt scanning](#receipt-scanning)) |
| `PUT /households/{hid}/receipt-provider` | owner, device | `UpdateReceiptProviderRequest` → `ReceiptProviderSettings` |
| `DELETE /households/{hid}/receipt-provider` | owner, device | → 204 |
| `GET /households/{hid}/receipt-provider/models` | owner | → `[ReceiptModel]` |
| `POST /households/{hid}/receipt-provider/test` | owner | (empty body) → `ReceiptProviderTestResult` |
| `POST /households/{hid}/receipts/parse` | member | JPEG body → `ReceiptDraft` (nothing is saved) |

Every member can edit everything in their household. There are no per-entity permissions. "owner" (only the
receipt scanning setup) means the household's owner; other members get `403 forbidden`.
"device" means a signed-in app session: API tokens get `403 forbidden` there, and on `PATCH /me`,
`POST /me/password`, `POST /me/delete`, `POST /households/{hid}/invites`, and on `POST /auth/create-household` /
`POST /auth/join` when sent with an API token.

### API tokens

API tokens let a script or an LLM tool read and change household data as you, without your password.

- **Create** one from a signed-in session: `POST /tokens {"name": "Recipe importer", "read_only": false}`.
  The response holds the token (`tsk_a_…`) once; the server only stores its hash. Names are 1–100 characters.
- **Use** it like a session token: `Authorization: Bearer tsk_a_…`. It works on every route except account and
  access management (tokens, sessions, password, profile, invites, account deletion, creating or joining
  households), which answer `403 forbidden`. No version header needed (see "Versions").
- **Read-only** tokens (`"read_only": true`) can read everything, including sync without ops and the live
  feed, but every write answers `403 read_only_token`: sync requests with ops and every changing route.
- **List and revoke:** `GET /tokens`, `DELETE /tokens/{id}`. Tokens also appear in `GET /sessions` with
  `kind = "api"` (the name is in `device_name`), so revoking them there works too. `POST /auth/logout` with an
  API token revokes that token. Changing the password revokes all of them.
- Tokens are sessions under the hood: `Session.kind` is `device` or `api` and `Session.read_only` is set
  (both missing on older servers).

```sh
# Sign in once to get a session token, then create an API token with it.
SESSION=$(curl -s https://tasky.example.com/api/v1/auth/login \
  -H 'X-Tasky-Api-Version: 3' -H 'Content-Type: application/json' \
  -d '{"username": "anna", "password": "…", "device_name": "laptop"}' | jq -r .session_token)
TOKEN=$(curl -s https://tasky.example.com/api/v1/tokens \
  -H 'X-Tasky-Api-Version: 3' -H "Authorization: Bearer $SESSION" -H 'Content-Type: application/json' \
  -d '{"name": "Recipe importer"}' | jq -r .token)
curl -s https://tasky.example.com/api/v1/me -H "Authorization: Bearer $TOKEN"
```

### Onboarding

1. **Create a household:** the server writes a token to its log at startup (`household creation token (single use): tsk_…`). It works once; after use a new one is logged. If the admin set `TASKY_SETUP_TOKEN`, that fixed token works every time instead. The user enters server URL, token, household name, username, display name and password.
2. **Invite others:** any member calls `POST /households/{hid}/invites` and gets a code like `K7QM-2XRD`, valid for 48h and usable once. Show it as text and as a QR code. A suggested QR payload is `tasky://join?server=<url>&code=<code>`.
3. **Join:** the new person enters server URL, invite code, username, display name and password. Codes ignore case, dashes and spaces, and treat look-alike characters (O/0, I/L/1) as the same.
4. **Log in** on another device with username and password.

Rules:
- Usernames: 3–32 characters from `[A-Za-z0-9._-]`, case-insensitively unique.
- Passwords: at least 8 characters.
- Display names: 1–64 characters.

`AuthResponse.households` lists the user's households. v1 has exactly one household per user.

### Deleting an account

`POST /me/delete` with the current password (wrong password → 401 `invalid_credentials`, the session stays valid).
The same is available without the app on the HTML page `GET/POST /delete-account` (username + password).

- Removed: the user (username, display name, password hash), all their sessions, invites they created, and plan entries owned by them (deleted as tombstones, so other devices drop them on the next sync).
- If they were the last member, the household and everything in it are deleted.
- Otherwise shared data stays. If no owner is left, the longest-standing member becomes owner. Members get `household_changed` and `changed` live events.
- Expenses keep the deleted user's ID in `paid_by` / `split_among` so balances don't change. That ID is no longer in `HouseholdDetails.members`; show it as an unknown person. Edits to such an expense that still name the deleted user are rejected (`invalid_reference`), because only current members are valid.

### Sharing meals

Meals are shared between households on the same server as **copies**:

1. A member of the sharing household creates a code for a meal: `POST /households/{hid}/meal-shares
   {"meal_id": …}` → `{"code": "XXXX-XXXX", "expires_at_ms": …}`. The code only refers to the meal on the
   server and carries no recipe data. It can be redeemed any number of times for 7 days. Codes are forgiving
   like invite codes (case, dashes and spaces don't matter; O/0 and I/L/1 count as the same).
2. A member of another household redeems it: `POST /households/{hid}/meal-shares/redeem {"code": …}` →
   `201 {"meal_id": …, "name": …}`. The server creates a new meal in the redeeming household from the meal
   **as it is now**: all recipe fields and the ingredients. Ingredient items are matched by name (ignoring case
   and spaces) and created when missing, like the REST API does. The new meal arrives through sync like any
   other change, so apps sync and then open `meal_id`.

The copy is an ordinary meal of the receiving household: editable, and independent of the original. A code
that is unknown or expired, or whose meal was deleted, gets `404 invalid_share_code`. Read-only API tokens get
`403 read_only_token` on both calls.

## Data model (synced entities)

| Kind | Fields | Notes |
|---|---|---|
| `item` | `name`, `category_id?`, `default_unit?`, `category?` (legacy) | Household catalog of groceries. Names are unique ignoring case and whitespace (see aliases). `category_id` is a category picked by hand; null means automatic (see "Categories"). `category` is the old free-text category: the server converted it once, and clients ignore it. |
| `category` | `name`, `key?` | A section of a shop. Every household starts with the built-in categories; `key` names which one (`dairy`), null for categories people added. The key is set on create and can't be changed. |
| `store` | `name`, `category_order` | A shop and the order its categories are laid out in (category IDs, walking order). |
| `list` | `name`, `kind?` (`grocery`/`checklist`/`note`), `body?` | Every new household gets a "Groceries" grocery list. A missing `kind` means `grocery`. The kind is set on create and can't be changed. `body` is the text of a `note`. |
| `list_entry` | `list_id`, `text`, `checked`, `checked_by?` | One line of a `checklist` list. `checked_by` is set by the server. |
| `contribution` | `list_id`, `item_id`, `amount?`, `unit?`, `plan_entry_id?`, `note?`, `purchased`, `purchased_by?`, `archived` | One reason an item is on a list. |
| `meal` | `name`, `default_servings`, `notes?`, `url?`, `steps`, `prep_minutes?`, `cook_minutes?`, `image_url?`, `tags`, `course`, `cuisine?`, `diets`, `difficulty?` | Known-meals catalog, optionally with a recipe. `steps` is a list of `{text, section?}` (`section` is a heading like "For the sauce"), replaced as a whole when edited. `course` (schema.org `recipeCategory`) and `cuisine` (`recipeCuisine`) are free text; suggested courses are Main, Side, Dessert, Breakfast, Soup, Salad, Snack, Baking, Drink. `diets` is a list of `vegetarian`/`vegan`/`pescatarian`/`gluten_free`/`dairy_free`; `difficulty` is `easy`/`medium`/`hard`. `image_url` is only a link: the server stores no images. The lists default to empty, so meals from before API version 3 read as meals without a recipe. |
| `meal_ingredient` | `meal_id`, `item_id`, `amount?`, `unit?`, `note?`, `section?` | Ingredients of a meal. `section` groups them ("Dough"). |
| `plan_entry` | `date` (`YYYY-MM-DD`), `slot` (`breakfast`/`lunch`/`dinner`), `owner_user_id?`, `meal_id?`, `free_text?`, `servings?`, `note?` | `owner_user_id = null` means a household meal. Needs `meal_id` or `free_text`. |
| `expense` | `description`, `amount_minor`, `currency`, `date`, `paid_by`, `split_among`, `category?`, `note?`, `kind?` (`expense`/`settlement`) | One entry of the expense book. Money is an integer in the currency's minor unit (cents). A missing `kind` means `expense`; it's set on create and can't be changed. |
| `expense_line` | `expense_id`, `name`, `amount_minor`, `split_among`, `position` | One line of an itemized expense (e.g. one article on a receipt), shared by its own `split_among`; see "Expenses". `amount_minor` is in the expense's currency and negative for returns, deposit refunds and discounts. Lines are shown by ascending `position`, ties broken by id. `expense_id` is set on create (there's no `set_expense_line / expense_id`). Settlements have no lines. |

Validation limits:
- **Names:** 1–200 characters, and not blank.
- **Checklist entry text:** 1–1000 characters, and not blank. **Note body:** ≤100000 characters.
- **Category:** ≤64 characters (the legacy item `category` and expense `category`). **Category name:** 1–64 characters, not blank; `key` ≤32 characters.
- **Store:** `name` 1–200 characters, not blank; `category_order` ≤500 category IDs without duplicates.
- **Unit:** ≤32 characters.
- **Notes:** ≤1000 characters (meal notes ≤10000).
- **URL:** ≤2000 characters (also `image_url`).
- **Recipes:** ≤200 `steps`, each `text` 1–5000 characters and not blank, `section` ≤200; `prep_minutes` / `cook_minutes` 0–100000; `tags` and `course` ≤50 entries of 1–64 characters, not blank; `cuisine` ≤64; `diets` without duplicates. Ingredient `section` ≤200.
- **free_text:** ≤200 characters.
- **Amount:** finite, 0 to 1e9.
- **Servings:** 1–1000.
- **Expenses:** `description` 1–200 characters and not blank; `amount_minor` 1 to 10¹²; `currency` exactly three uppercase letters (ISO 4217); `split_among` 1–100 members without duplicates. A settlement has exactly one entry in `split_among`, and it isn't `paid_by`.
- **Expense lines:** `name` 1–200 characters and not blank; `amount_minor` not 0, at most 10¹² either way; `split_among` 1–100 members without duplicates (they needn't be in the expense's `split_among`); `expense_id` an expense that isn't a settlement. The lines' sum isn't checked against the expense: the rest may be negative.
- **References:** must point to an entity of the right kind in the same household. `owner_user_id`, `paid_by` and everyone in `split_among` (of an expense or a line) must be members.

### Shopping list semantics (computed on the client)

A **list line** is `(list_id, item_id)`. Its contributions are all `contribution`s with that pair where `deleted = false` and `archived = false`.

- **Open amount:** the sum of `amount` over contributions with `purchased = false`, grouped by unit dimension:
  - **Mass:** `g`, `kg` (base `g`).
  - **Volume:** `ml`, `l`, `tsp` (5 ml), `tbsp` (15 ml) (base `ml`).
  - **Count:** `pcs`.
  - **Anything else** (`can`, `pinch`, `bunch`…) is its own group, keyed by the exact unit text.
  - Show the groups side by side, e.g. `750 g + 2 pcs`. Convert to a nicer unit for display (`1.2 kg`). Contributions with no amount count toward the line but add no quantity.
- **Line is checked** when it has contributions and all of them are `purchased`. Checked lines go to the bottom.
- **Check a line:** send `set_contribution / purchased = true` for every currently unpurchased contribution of that line. If someone else adds a contribution at the same moment, the line reappears with only the new amount, which is the intended behaviour.
- **Uncheck a line:** send `purchased = false` for the line's purchased (non-archived) contributions.
- **Clear checked:** send `archived = true` for all purchased contributions of the list.
- **Already have it at home:** the user just checks the line off. There's no pantry tracking.
- **Sort:** by category in the order of the chosen store (see "Categories"), then by name. Lines with no category ("Other") come last.
- **Show who checked:** `purchased_by` (set by the server).

### Categories and store layouts (computed on the client)

- **Built-in categories.** The server creates these in every household, with IDs
  `uuidv5(CATEGORY_NAMESPACE, "<household_id>:<key>")`, `CATEGORY_NAMESPACE = 3b9e51c7-04d2-4e8a-b6f1-92c47d0ae5f3`.
  The list and default order is `BUILTIN_CATEGORIES` in `tasky-api`:
  `produce`, `bakery`, `meat_fish`, `dairy`, `chilled`, `breakfast`, `coffee_tea`, `pasta_rice`, `baking`, `canned`,
  `condiments`, `international`, `snacks`, `drinks`, `frozen`, `household`, `personal_care`, `baby`, `pets`.
  Members can rename or delete them and add their own (`key = null`).
- **An item's category:**
  1. `category_id`, if set and the category still exists: someone picked it by hand. Since item names are unique
     in the household, the choice applies everywhere the item is used.
  2. Otherwise automatic: the client guesses a built-in key from the name and uses the live category with that
     key. The Android app's rules are in `domain/Categorizer.kt` (English and German keywords; the last word of
     a name decides, and German compounds match by their ending, so "Hafermilch" is `dairy`).
     Different app versions may guess differently; a manual choice always wins.
  3. Otherwise "Other".
  Set `category_id` back to `null` to return an item to automatic.
- **Default order** (no store chosen): built-in categories in the order above, then the household's own
  categories by name, then "Other".
- **Store order:** the store's `category_order` first, skipping IDs of deleted categories, then every category
  it doesn't list, in the default order, then "Other". `category_order` is replaced as a whole when edited
  (`set_store / category_order`), so the last edit wins. An empty order means the default order.
- **Which store** a phone is shopping in is a device setting, not synced: two people can shop in different stores
  from the same list.
- **Deleting a category:** also set `category_id = null` on items that use it. Store layouts may keep its ID.
- **Compatibility:** apps from before categories can't decode `category` and `store` entities, so this is API
  version 2 and the server refuses older apps (see "Versions"). When a server from before categories is upgraded, it adds the built-in categories to
  every household once at startup and turns each item's free-text `category` into a `category_id` (a built-in
  category if the text means one, like "Produce" or "Getränke", otherwise a new category with that name).

### Checklists and notes

- **Checklist** (`kind = checklist`): its lines are `list_entry` records with free text, not catalog items. They have no amounts, they don't appear in grocery autocomplete, and they're never merged by name.
  - Check or uncheck an entry with `set_list_entry / checked`. The server records who checked it in `checked_by`.
  - "Clear checked" deletes the checked entries.
  - Order: unchecked first, in creation order (UUIDv7 ids sort by time), then checked.
- **Note** (`kind = note`): the text lives in the list's `body`, set with `set_list / body`. Edits are last-writer-wins on the whole text, so when two people edit the same note at the same moment, the later save wins. Save while typing with a debounce of about 1 s, and on leaving the screen.
- **Compatibility:** apps from before list kinds can't decode `list_entry` and treat every list as a grocery list. Update all phones together with the server.

### Meal planning (computed on the client)

- Weeks start on **Monday**.
- **Default servings:** `servings ?: (owner_user_id == null ? household member count : 1)`.
- **Add to list** (for one plan entry or a whole week): for each `meal_ingredient` of the entry's meal, create a contribution with:
  - `amount = ingredient.amount * servings / meal.default_servings`,
  - `unit = ingredient.unit ?: item.default_unit`,
  - `plan_entry_id = entry.id`.

  Personal meals go on the shared list too. Let the user untick ingredients they already have before adding.
- **Add a meal to the list without planning it** (meal catalog or meal page): the same amounts and units for the
  chosen `servings` (`meal.default_servings` from the catalog), but `plan_entry_id = null` and fresh UUIDv7 contribution
  IDs, so adding the meal twice adds it twice.
- **Contribution IDs from plan entries are deterministic:**
  `uuidv5(CONTRIBUTION_NAMESPACE, "<plan_entry_id>:<meal_ingredient_id>")`, with `CONTRIBUTION_NAMESPACE = 6d1f3c2a-9b8e-4f6d-a1c3-5e7b9d2f4a10`.
  So two people adding the same entry produce the same contribution instead of doubling it.
  Test vector: entry `00000000-0000-0000-0000-000000000001`, ingredient `…0002` → `79f48edd-396a-5e27-b339-9c3997d57a61`.
- **Deleting a plan entry:** also delete its contributions that are not yet purchased.

### Expenses (computed on the client)

The server only stores entries; balances are derived from them. Every client must use these exact integer rules so all phones show the same numbers, to the cent.

- **Shares of an entry:** its lines are the live `expense_line`s with its `expense_id` (none for an entry that
  isn't itemized, and none for settlements).
  1. The remainder is `amount_minor − Σ line amount_minor`. It may be zero or negative (e.g. a discount on the
     whole receipt); without lines it's the whole amount.
  2. The groups are every line (its `amount_minor`, its `split_among`) and the remainder (the remainder, the
     entry's `split_among`), skipping the remainder if it's 0. Members of a line needn't be in the entry's
     `split_among`. The members are everyone in the entry's or any line's `split_among`.
  3. A member's exact share is the sum of `amount / |members of the group|` over the groups they're in. Compute it
     in integers: `D` = lcm of the groups' sizes, `N(m)` = Σ `amount · D / size` over m's groups. `D · amount` can
     exceed 2⁵³, so use arbitrary-precision (`BigInt`) or overflow-checked integers.
  4. Round **once per entry**, not per line (otherwise the odd cents of many lines all land on the same person):
     `f(m) = floor(N(m) / D)` towards −∞ and `r(m) = N(m) − f(m)·D`. The `k = amount_minor − Σ f(m)` members
     with the largest `r(m)` get `f(m) + 1`, ties broken by ascending id (as strings); the others get `f(m)`.
     `0 ≤ k <` number of members, the shares add up to `amount_minor`, and each is within a cent of exact.
  5. An entry member without lines can end up with a share of 0, or below 0 when the remainder is negative.

  Without lines this is the plain equal split: each of the `n` people gets `amount_minor / n`, and the first
  `amount_minor % n` by ascending id get one more. Example: 1000 between `c`, `a`, `b` → `a` 334, `b` 333, `c` 333.

  The cases in `docs/fixtures/expense-line-split.json` pin this down; every client must pass them.
- **Balances** are kept per `currency` and never converted. For each entry, `paid_by` gets `+amount_minor` and each person with a share gets `−share`. Positive means the household owes them; the balances of a currency sum to zero.
- **Settlements** (`kind = settlement`): `paid_by` paid `split_among[0]` back. They use the same balance rule, which is what moves debts back to zero, but they don't count as spending.
- **"The whole household"** is stored as the list of members at the time of entry, not as a flag, so people who join later don't owe old bills.
- **Suggested repayments** (optional, for a "settle up" screen): repeatedly let the member who owes most pay the member who is owed most, `min` of the two amounts, breaking ties by id.
- **Spending** for a period: the sum of `amount_minor` of non-settlement entries in it, per currency.
- **Deleting an entry:** also delete its lines, in the same batch (undo writes the entry back first, then its
  lines). A line whose expense is deleted or unknown, e.g. one added on a device that was offline at the time, is
  accepted by the server but ignored for display and balances.
- **Editing a settlement's people:** the server validates after every op, so swapping payer and recipient can't be done field by field (the intermediate state pays someone back to themselves). Delete the entry and create a new one instead.
- **Compatibility:** apps from before expenses can't decode `expense` entities. Update all phones together with the server.
  Lines came with API version 5, and the server requires 5: an older app would ignore lines, split an itemized
  entry equally and show different balances.

## REST API for scripts and LLMs

A small JSON API over the household data, for scripts and LLM tools that shouldn't have to speak the sync
protocol. It lives under `/api/v1/households/{hid}/…`; every route is in the OpenAPI spec
(`GET /api/v1/openapi.json`) with examples. Use an [API token](#api-tokens); no version header needed.

- **Reads** are plain views: IDs and fields, no HLCs; deleted entities are left out.
- **Writes** become normal synced changes: the server stamps them with its own HLCs (newer than the entity's
  existing clocks, so they win over earlier edits), applies them with the same validation and item
  deduplication as sync, and signals `changed` on the live channel, so phones update at once. One request is
  one transaction: if any part is invalid, nothing is applied and the answer says which part.
- **Items by name.** Wherever an item is named (`item_name`), it's matched against the catalog ignoring case
  and extra spaces (`" spaghetti "` = `Spaghetti`) and created if missing. Like the app, a unit or category
  given with an existing item only fills in what the item doesn't have yet.
- Errors use the usual `{"error", "message"}` body: `400 bad_request` (malformed JSON), `400 validation`,
  `403 read_only_token`, `404 not_found` (also for households you're not a member of).

| Method & path (under `/households/{hid}`) | Request → Response |
|---|---|
| `GET /meals` | → `[Meal]`, sorted by name, ingredients inline |
| `POST /meals` | `NewMeal` or `[NewMeal]` (≤200, all or nothing) → 201 `Meal` or `[Meal]` |
| `GET /meals/{id}` | → `Meal` |
| `GET /meals/{id}/pdf` | → `application/pdf`: the recipe typeset as an A4 cookbook page (Typst, bundled New Computer Modern font), sent as a download named after the meal. The photo is fetched from `image_url` with the same checks as recipe import and left out if it can't be loaded. |
| `PATCH /meals/{id}` | `MealUpdate` → `Meal`. Only fields sent change; `null` clears an optional field (`notes`, `url`, `prep_minutes`, `cook_minutes`, `image_url`, `cuisine`, `difficulty`), and lists (`steps`, `tags`, `course`, `diets`) are replaced whole (`[]` empties one). `ingredients` replaces the list: kept items keep their ingredient (updated in place), missing ones are deleted, new ones added. |
| `DELETE /meals/{id}` | → 204. Deletes its ingredients; plan entries that used it keep its name as `free_text`. |
| `GET /items` | → `[Item]` (`id`, `name`, `default_unit`, `category_id`) |
| `POST /items` | `{name, default_unit?, category_id?}` → 201 new `Item`, or 200 with the existing one |
| `GET /categories` | → `[Category]` (`id`, `name`, `key`), built-in order first |
| `GET /lists` | → `[{id, name, kind}]` |
| `GET /lists/{id}` | → list with `entries` (checklist), `contributions` (grocery, not cleared) or `body` (note) |
| `POST /lists/{id}/entries` | grocery: `{item_name, amount?, unit?, note?}` adds a contribution; checklist: `{text}` adds an unchecked entry; note: `{text}` appends a line → 201 with the list |
| `GET /plan?from=YYYY-MM-DD&to=YYYY-MM-DD` | → `[PlanEntry]` in the range (inclusive, ≤366 days), by date and slot |
| `POST /plan` | `{date, slot, meal_id?, free_text?, servings?, owner_user_id?, note?}` → 201 `PlanEntry` |
| `DELETE /plan/{id}` | → 204. Also removes its contributions that aren't checked off. |

A `Meal` is `{id, name, default_servings, notes, url, steps, prep_minutes, cook_minutes, image_url, tags, course,
cuisine, diets, difficulty, ingredients: [{id, item_id, item_name, amount, unit, note, section}]}`. When writing,
text is trimmed, blank and repeated tags/courses are dropped, and repeated diets are merged.
`POST /plan` doesn't add the meal's ingredients to the grocery list; that's left to the app (or add them with
`POST /lists/{id}/entries`).

```sh
API=https://tasky.example.com/api/v1
# 1. Create a token once, from a signed-in session (see "API tokens").
TOKEN=$(curl -s $API/tokens -H 'X-Tasky-Api-Version: 3' -H "Authorization: Bearer $SESSION" \
  -H 'Content-Type: application/json' -d '{"name": "Recipe importer"}' | jq -r .token)
AUTH="Authorization: Bearer $TOKEN"
HH=$(curl -s $API/me -H "$AUTH" | jq -r '.households[0].id')

# 2. Seed recipes (one object or an array).
curl -s $API/households/$HH/meals -H "$AUTH" -H 'Content-Type: application/json' -d '[
  {"name": "Spaghetti carbonara", "default_servings": 2, "notes": "Mix eggs and cheese off the heat.",
   "ingredients": [{"item_name": "Spaghetti", "amount": 200, "unit": "g"},
                   {"item_name": "Guanciale", "amount": 100, "unit": "g"},
                   {"item_name": "Eggs", "amount": 2, "unit": "pcs"}]},
  {"name": "Omelette", "default_servings": 1,
   "ingredients": [{"item_name": "eggs", "amount": 3, "unit": "pcs"}]}
]'

# 3. Change a recipe: replace its ingredients.
curl -s -X PATCH $API/households/$HH/meals/$MEAL -H "$AUTH" -H 'Content-Type: application/json' \
  -d '{"default_servings": 4, "ingredients": [{"item_name": "Spaghetti", "amount": 400, "unit": "g"}]}'

# 4. Plan it, and put something on the grocery list.
curl -s $API/households/$HH/plan -H "$AUTH" -H 'Content-Type: application/json' \
  -d "{\"date\": \"2026-12-07\", \"slot\": \"dinner\", \"meal_id\": \"$MEAL\"}"
curl -s "$API/households/$HH/plan?from=2026-12-07&to=2026-12-13" -H "$AUTH"
LIST=$(curl -s $API/households/$HH/lists -H "$AUTH" | jq -r '.[] | select(.kind == "grocery") | .id' | head -1)
curl -s $API/households/$HH/lists/$LIST/entries -H "$AUTH" -H 'Content-Type: application/json' \
  -d '{"item_name": "Milk", "amount": 1, "unit": "l"}'
```

### Seeding a complete recipe

One `POST /meals` call carries a whole recipe: steps with section headings, times, classification and grouped
ingredients. This is the shape to ask an LLM for when it turns a recipe page or a photo into Tasky data
(the OpenAPI spec has the same as the `NewMeal` example).

```sh
curl -s $API/households/$HH/meals -H "$AUTH" -H 'Content-Type: application/json' -d '{
  "name": "Lasagne al forno",
  "default_servings": 6,
  "url": "https://example.com/lasagne",
  "image_url": "https://example.com/lasagne.jpg",
  "notes": "Tastes even better the next day.",
  "prep_minutes": 45,
  "cook_minutes": 120,
  "course": ["Main"],
  "cuisine": "Italian",
  "diets": [],
  "difficulty": "medium",
  "tags": ["meal prep", "freezes well"],
  "steps": [
    {"text": "Brown the minced beef with onion, carrot and celery.", "section": "Ragù"},
    {"text": "Add the tomatoes and simmer for 90 minutes.", "section": "Ragù"},
    {"text": "Melt the butter, stir in the flour, then whisk in the milk until thick.", "section": "Béchamel"},
    {"text": "Layer pasta sheets, ragù and béchamel; finish with parmesan.", "section": "Assembly"},
    {"text": "Bake at 180 °C for 30 minutes and rest for 10 before cutting.", "section": "Assembly"}
  ],
  "ingredients": [
    {"item_name": "Minced beef", "amount": 500, "unit": "g", "section": "Ragù"},
    {"item_name": "Onion", "amount": 1, "unit": "pcs", "section": "Ragù"},
    {"item_name": "Chopped tomatoes", "amount": 800, "unit": "g", "section": "Ragù"},
    {"item_name": "Butter", "amount": 50, "unit": "g", "section": "Béchamel"},
    {"item_name": "Flour", "amount": 50, "unit": "g", "section": "Béchamel"},
    {"item_name": "Milk", "amount": 750, "unit": "ml", "section": "Béchamel"},
    {"item_name": "Lasagne sheets", "amount": 250, "unit": "g", "section": "Assembly"},
    {"item_name": "Parmesan", "amount": 60, "unit": "g", "note": "grated", "section": "Assembly"}
  ]
}'
```

Every recipe field is optional: a meal can start as just a name and gain steps later with
`PATCH /meals/{id}` (e.g. `{"steps": [...], "cook_minutes": 40}`). Steps without a `section` belong to no heading.

## Importing recipes

`POST /recipes/parse {"url": "https://…"}` reads a recipe page and returns a `RecipeDraft`. **Nothing is saved.**
The client shows the draft for review, lets the user match ingredient names to items of the household (matching
is the client's job), and then saves the meal as usual: through sync, or with `POST /households/{hid}/meals`.
Any token works, read-only API tokens included; apps send the version header as everywhere.

The server reads the page's schema.org `Recipe` (`<script type="application/ld+json">`, also inside `@graph`
or arrays):

| Draft field | From | Notes |
|---|---|---|
| `recipe_found` | | `false` if the page has no `Recipe`: then only `name` (from `og:title` or `<title>`), `image_url` (`og:image`) and `source_url` are set |
| `source_url` | final URL | after redirects; the page's `<link rel="canonical">` if it has one |
| `name` | `name` | |
| `servings` | `recipeYield` | first number: `"4 servings"`, `["4", "4 portions"]`, `"Serves 4-6"` → 4 |
| `prep_minutes`, `cook_minutes` | `prepTime`, `cookTime` | ISO 8601 (`PT1H15M` → 75). Without `cookTime`, `cook_minutes` is `totalTime` minus `prepTime` (or `totalTime` when there's no prep time) |
| `image_url` | `image` | first usable one: a URL, an array, or an `ImageObject` |
| `tags` | `keywords` | trimmed, deduplicated, without the recipe's name, course and cuisine; at most 10 |
| `course`, `cuisine` | `recipeCategory`, `recipeCuisine` | cuisine: the first one |
| `diets` | `suitableForDiet` | `VegetarianDiet`, `VeganDiet`, `GlutenFreeDiet` (others are ignored) |
| `difficulty` | | always `null` (not in schema.org) |
| `steps` | `recipeInstructions` | text, string arrays, `HowToStep`, `HowToSection` (its `name` becomes the steps' `section`); HTML removed, numbering like `1.` dropped |
| `ingredients` | `recipeIngredient` | each line split (below); a line like `For the sauce:` sets the `section` of the lines after it |

**Ingredient lines** become `{raw, amount, unit, name, note, section}`:

- `amount`: whole numbers, decimals with `.` or `,` (a comma is always a decimal mark), `1/2`, `1 1/2`, `½`,
  `1½`. For a range (`2-3`, `2 to 3`, `2 bis 3`) the **upper** bound, so the shopping list has enough.
- `unit`: one of the [recommended codes](#recommended-unit-codes) where it maps (`EL`/`Esslöffel`/`tablespoons`
  → `tbsp`, `TL` → `tsp`, `grams`/`Gramm` → `g`, `Stück` → `pcs`; `cl`/`dl` are converted to `ml`), otherwise a
  short English unit: `cup`, `oz`, `lb`, `pinch` (`Prise`, `Msp.`), `can` (`Dose`), `clove` (`Zehe`), `bunch`
  (`Bund`), `pack` (`Pck.`), `slice`, `sprig`, `stick`, `jar`, `cube`, `sheet`, `dash`, `drop`, `handful`…
  `null` when the line has none ("2 eggs"; apps count that as pieces).
- `note`: text in parentheses and after the first comma ("1 onion, finely chopped" → `onion` + `finely
  chopped`).
- A line that can't be split keeps its whole text as `name`, without an amount.

**Safety and limits.** Only `http`/`https` URLs without credentials. The server resolves the host itself and
refuses loopback, private, link-local (cloud metadata), CGNAT, unique-local, multicast and other non-public
addresses (`400 blocked_address`), for the URL and every redirect (at most 5), and connects only to the address it
checked. 10 seconds and 3 MB per page, HTML only. Self-hosters can allow local addresses with
`TASKY_RECIPE_IMPORT_ALLOW_PRIVATE=true`.

**From a script or LLM tool:** parse, review or adjust, then create the meal.

```sh
DRAFT=$(curl -s $API/recipes/parse -H "$AUTH" -H 'Content-Type: application/json' \
  -d '{"url": "https://example.com/recipes/lasagne"}')
echo "$DRAFT" | jq '{name, recipe_found, ingredients: [.ingredients[] | .raw]}'

# Turn the draft into a NewMeal: servings → default_servings, source_url → url, ingredient name → item_name.
echo "$DRAFT" | jq '{
    name, url: .source_url, default_servings: (.servings // 2),
    prep_minutes, cook_minutes, image_url, tags, course, cuisine, diets, steps,
    ingredients: [.ingredients[] | {item_name: .name, amount, unit, note, section}]
  }' | curl -s $API/households/$HH/meals -H "$AUTH" -H 'Content-Type: application/json' -d @-
```

An LLM can do the review step in between: fix item names to match `GET /households/{hid}/items`, drop lines
like "salt to taste", or fill in what the page didn't have.

## Receipt scanning

Members photograph a receipt and get its lines as a **draft** for the itemize screen; nothing is saved. The photo
is read by a vision model through [OpenRouter](https://openrouter.ai), with the API key and model the household
**owner** set up, so each household pays for its own scans (well under a cent each with the recommended models).
`HouseholdDetails.receipt_scanning` says whether members can scan: the owner has set it up and the server has it
enabled. Operators can turn it off for everyone (`TASKY_RECEIPT_SCANNING=false`); then every endpoint below
answers `404 not_found` and `receipt_scanning` is `false`.

**Setup (owner).** `GET /households/{hid}/receipt-provider/models` lists OpenRouter's models that accept images
and support structured outputs (no `:free` variants): the recommended ones first (`anthropic/claude-haiku-5.5`,
the default, then `google/gemini-3.5-flash-lite` and `qwen/qwen4-35b-a3b`), each with a `suggested_fallback`, then
the rest by name, all with `cost_per_receipt_usd` (≈ 2,000 prompt + 1,500 completion tokens at the listed
prices). Then:

```sh
curl -X PUT $API/households/$HH/receipt-provider -H "$AUTH" -H 'Content-Type: application/json' \
  -d '{"api_key": "sk-or-v1-…", "model": "anthropic/claude-haiku-5.5", "fallback_model": "google/gemini-3.5-flash-lite"}'
# → {"configured": true, "model": "anthropic/claude-haiku-5.5", "fallback_model": "google/gemini-3.5-flash-lite", "key_hint": "sk-or-…dad"}
curl -X POST $API/households/$HH/receipt-provider/test -H "$AUTH"
# → {"ok": true, "lines_matched": 44, "lines_expected": 44, "seconds": 8.1}
```

`PUT` checks the key with OpenRouter (`422 provider_key_invalid`) and that both models exist
(`422 model_unavailable`) and can read receipts (`400 validation`). Leave out `api_key` to change only the models.
It needs the app (API tokens get `403 forbidden`), as does `DELETE`. The key is stored in plain text on the server
and never sent back: `GET` (any member) shows only `key_hint`. `test` reads a sample receipt bundled with the
server (44 lines with deposits and returns) and compares it with the known lines; `ok` means every line and the
total are right. It costs one scan.

**Scanning (members).** Send the photo as the body, JPEG, at most 4 MB (scale it to about 2,000 pixels on the
long side):

```sh
curl -X POST $API/households/$HH/receipts/parse -H "$AUTH" -H 'Content-Type: image/jpeg' --data-binary @receipt.jpg
```

```json
{
  "merchant": "REWE", "date": "2026-11-28", "currency": "EUR", "total_minor": 9865,
  "lines": [{"name": "STEAKHUEFTE", "amount_minor": 1016}, …, {"name": "LEERGUT EINWEG", "amount_minor": -125}],
  "sum_mismatch_minor": null
}
```

- Lines are in receipt order with the text as printed; deposits (PFAND) and returns or discounts (negative) are
  lines of their own, lines of 0.00 are left out. Amounts are converted to minor units exactly.
- `sum_mismatch_minor` is the sum of the lines minus the total when they differ: a hint that a line was misread
  or missed. Show it; the user fixes the lines or the total.
- `date` is `YYYY-MM-DD` or `null`; `currency` is the code on the receipt, `EUR` when there is none.
- It takes a few seconds, up to about 3 minutes in the worst case (90 s per try, one retry). One scan at a time
  per household (`409 busy`) and 30 per household and hour (`429 rate_limited`). Read-only API tokens can't scan.

| Error | When | Show |
|---|---|---|
| `409 receipt_scanning_not_configured` | the owner hasn't set it up | ask the owner |
| `413 payload_too_large`, `400 validation` | over 4 MB, or not a JPEG | |
| `422 provider_key_invalid` | OpenRouter refuses the key | "The household's OpenRouter key is invalid" |
| `422 provider_credits_exhausted` | no credits left on the key | "The household's OpenRouter credits are used up" |
| `422 model_unavailable` | the model is gone | "The selected model is no longer available" |
| `503 provider_unavailable` | rate limits, server errors or timeouts, also after one retry | "Receipt scanning is temporarily unavailable" |
| `422 receipt_unreadable` | the answer isn't a receipt | "Couldn't read the receipt" |

The server sends the request with `provider.data_collection = "deny"` (only providers that don't store or train on
the data) and `require_parameters` (only providers that honour the JSON schema). The prompt and schema are those of
`scripts/receipt-eval/eval.py`, which evaluates models on the test receipts.

## Sync protocol

Design goals:
- No position-based identity: every change targets an entity by UUID.
- Field-level last-writer-wins, so concurrent edits to different fields never conflict.
- Offline-first clients: the result doesn't depend on the order ops reach the server.

### Ops

An op changes one entity:

```json
{
  "entity_id": "0193a4f1-c2d0-7000-8000-000000000001",
  "hlc": "0193a4f1c2d0-0000-7f3a9c01e5b24d88",
  "action": {"type": "create", "value": {"type": "item", "value": {"name": "Milk", "category_id": null, "default_unit": "l"}}}
}
```

| `action.type` | `action.value` | Effect |
|---|---|---|
| `create` | `EntityData` (`{"type": kind, "value": {...all fields}}`) | Creates the entity. If it exists, each field is set by LWW. Brings back a deleted entity if the create is newer than the delete. |
| `delete` | kind, e.g. `"contribution"` | Tombstones the entity, if newer than its last create/delete. |
| `set_item` | `{"type": "name" \| "category_id" \| "default_unit" \| "category", "value": …}` | Sets one field (LWW). `category` is legacy. |
| `set_list` | `name`, `body` | |
| `set_list_entry` | `list_id`, `text`, `checked` | `checked_by` is set by the server. |
| `set_contribution` | `list_id`, `amount`, `unit`, `note`, `purchased`, `archived` | `purchased_by` is set by the server. |
| `set_meal` | `name`, `default_servings`, `notes`, `url` | |
| `set_meal_ingredient` | `item_id`, `amount`, `unit`, `note` | |
| `set_plan_entry` | `date`, `slot`, `owner_user_id`, `meal_id`, `free_text`, `servings`, `note` | |
| `set_category` | `name` | The `key` can't be changed. |
| `set_store` | `name`, `category_order` | `category_order` is replaced as a whole. |
| `set_expense` | `description`, `amount_minor`, `currency`, `date`, `paid_by`, `split_among`, `category`, `note` | `split_among` is replaced as a whole. |
| `set_expense_line` | `name`, `amount_minor`, `split_among`, `position` | `split_among` is replaced as a whole. `expense_id` can't be changed. |

To clear an optional field, send `"value": null`.

Set ops on a deleted entity are stored but stay hidden; they show up again if the entity is brought back.

### HLC (hybrid logical clock)

Format: `<12 lowercase hex: unix ms>-<4 lowercase hex: counter>-<node>`. `node` is 1–32 characters of `[a-z0-9]`, random per app install, e.g. `0193a4f1c2d0-0000-7f3a9c01e5b24d88`. Because the first two parts are fixed width, comparing the strings compares the timestamps.

Generate a timestamp for each local edit:
```
now = system ms + serverOffset          // serverOffset ≈ server_time_ms - local time, refreshed on every sync
if now > last.ms: last = (now, 0)
else:             last = (last.ms, last.counter + 1)
hlc = format(last.ms, last.counter, node)
```
Ops in a single user action, like "check line" or a create, can share one HLC per entity. Make sure each new edit to the same field gets a larger HLC than the previous one.

The server rejects ops more than 5 minutes ahead of its clock (`clock_skew`). Using the server offset above prevents that.

### `POST /households/{hid}/sync`

```json
{"since": 41, "ops": [ /* outbox, oldest first */ ], "limit": 500}
```

The server applies `ops` in order, all in one transaction, then returns every change with `seq > since`:

```json
{
  "changes": [{"id": "…", "seq": 42, "deleted": false, "data": {"type": "item", "value": {…}}, "updated_by": "…", "updated_at_ms": 1794054187732}],
  "aliases": [{"alias_id": "…", "target_id": "…", "seq": 43}],
  "rejected": [{"index": 3, "entity_id": "…", "code": "validation", "message": "name must not be empty"}],
  "cursor": 43,
  "has_more": false,
  "full_resync": false,
  "server_time_ms": 1794054187733
}
```

- `changes` hold the **full current state** of each entity, oldest first, including the effects of your own ops. Upsert each into the local store by `id`, and mark it deleted when `deleted` is true. A full sync (`since = 0`) never includes tombstones.
- Ops that aren't in `rejected` were applied, or ignored because they were stale. Either way the server has them, so **drop the whole sent batch from the outbox**. Rejected ops are dropped too. The next state from the server corrects any optimistic local value. Log them, and show a message for `validation` / `invalid_reference`.
- `has_more`: call again right away with `since = cursor`, and no ops needed.
- `full_resync`: the server's state is older than your cursor (e.g. it was restored from a backup). Wipe all synced local data but **keep the outbox**, then apply `changes` as a fresh full sync.
- `aliases`: someone else had already created an item with the same name. The server merged your item into theirs. Locally, replace `alias_id` with `target_id` in every `item_id` and delete the alias item. The server also maps alias IDs in any later ops, so queued ops that still use the old ID are fine.

`rejected.code` values: `invalid_hlc`, `clock_skew`, `not_found` (set op for an unknown entity), `kind_mismatch`, `invalid_reference`, `validation`.

Limits: 5000 ops per request. `limit` defaults to 500, max 2000.

### Recommended client algorithm

- **Local store** (Room) is the only thing the UI reads.
- **Outbox:** a table of pending ops, oldest first. Every user edit:
  1. updates the local entity optimistically,
  2. appends the op(s) to the outbox,
  3. schedules a sync.
- **Applying server state** without losing pending edits: after storing `changes`, re-apply the outbox ops still pending (sent after this request started) on top. A simple approach is to keep a "server state" row plus an "overlay" from pending ops, or to re-run the pending ops locally after each sync.
- **Sync triggers:**
  - app start and resume,
  - after local edits (debounce about 300 ms),
  - on `changed` live events with `cursor > local cursor`,
  - when the network comes back (WorkManager with a network constraint),
  - a slow periodic fallback while the app is open.
- **Live updates:** keep `GET /households/{hid}/live` open while the app is in the foreground, using OkHttp WebSocket with the `Authorization` header. Reconnect with backoff.

### Live events (WebSocket)

Text frames containing `LiveEvent`:

```json
{"kind": "hello", "cursor": 42}
{"kind": "changed", "cursor": 57}
{"kind": "household_changed", "cursor": 57}
```

- `hello` arrives once, right after connecting.
- `changed`: synced entities changed. Sync if `cursor` is greater than yours. Events don't carry data.
- `household_changed`: the name or member list changed. Refetch `GET /households/{hid}`.

The server pings every 30 seconds. Client messages are ignored.

**Browsers** can't set headers on a WebSocket. They offer the version and token as subprotocols instead:
`new WebSocket(url, ["tasky", "tasky.v3", "tasky.bearer.<session_token>"])`. The server turns `tasky.v<N>` into
`X-Tasky-Api-Version` and `tasky.bearer.<token>` into `Authorization` (only when those headers are missing), and
answers with the subprotocol `tasky`. Clients that send the headers, like the Android app, are unaffected.

## Recommended unit codes

`g`, `kg`, `ml`, `l`, `tsp`, `tbsp`, `pcs`. Anything else is stored as free text and not converted. Offer the codes in a picker and allow custom text.
