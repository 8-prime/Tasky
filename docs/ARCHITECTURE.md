# Tasky architecture

Tasky is a shared weekly meal planner and shopping list for a household. It has a self-hosted Rust server, an Android app and a web client served by the server.

## Product decisions

| Topic | Decision |
|---|---|
| Households | A household has any number of members. The schema allows a user in several households; v1 assumes one. |
| Permissions | Every member can see and edit everything in the household. |
| Creating a household | Needs a token from the server log: random and single-use (rotated after each use), or fixed via `TASKY_SETUP_TOKEN`. |
| Joining | Invite codes created by any member: `XXXX-XXXX`, valid for 48h, single-use. |
| Meal plan | Per day and slot (breakfast/lunch/dinner). Each entry is for one person or for the whole household. Weeks start on Monday. |
| Meals | A household catalog of known meals with optional ingredients (item + amount + unit, optionally grouped in sections) and an optional recipe: steps with section headings, prep/cook time, an image link, tags, course, cuisine, diets and difficulty. Images are links only; the server stores no files. |
| Sharing meals | Between households on the same server, as copies. A member creates a share code for a meal (`XXXX-XXXX`, reusable for 7 days); a member of another household redeems it and the server copies the meal as it is at that moment, matching ingredient items by name. The code carries no recipe data. The copy is an ordinary, editable meal; there's no link back. A read-only live view of another household's meal (or a Tasky-wide recipe list) may come later. |
| Recipe import | The server reads a recipe page (`POST /recipes/parse`): the schema.org `Recipe` JSON-LD most recipe sites publish, with ingredient lines split into amount, unit and name. It returns a draft only; the client shows it for review, matches ingredient names to items and saves the meal through sync like any other edit. Only public addresses are fetched. |
| Lists | Shared lists of three kinds: grocery ("Groceries" by default), checklist and text note. A line is an item, and its amount is the sum of its contributions, so amounts from different meals add up. Personal meals feed the shared list too. |
| Adding to the list | Explicit: per plan entry or for a whole week, and the user can untick what they already have. No pantry tracking; people check off what they already have at home. |
| Expenses | A shared expense book: who paid, and which members share the cost (equally). "Whole household" is the member list at the time. An expense can be itemized: each line (one article of a receipt) is shared by its own members, and whatever the lines don't cover is shared by the expense's members. Balances per currency are computed on the client with integer cents, by rules shared through `docs/fixtures/expense-line-split.json`; repayments are recorded as settlements. Receipts can be scanned into lines (see below). |
| Receipt scanning | A photo of a receipt is read by a vision model through OpenRouter into a draft of lines for the itemize screen; nothing is saved and Tasky doesn't keep the photo. Each household brings its own OpenRouter key and model, set by the owner (stored in plain text on the server, never sent to clients), so the operator pays nothing. One provider (OpenRouter) gives a choice of models with one hand-written client; the recommended models read the test receipts perfectly in `scripts/receipt-eval/`, whose prompt and schema the server uses unchanged. Requests ask for structured outputs and providers that don't keep data. Operators can turn the feature off (`TASKY_RECEIPT_SCANNING=false`). Not in v1: custom endpoints, an operator-wide key, key encryption. |
| Categories | Every household starts with built-in categories (fruit & vegetables, dairy, …) and can rename, delete and add its own. Categories are entities with IDs, so renaming one doesn't break anything that refers to it. Items are categorized automatically from their name on the client (English and German keywords). A category picked by hand is stored on the item and always wins; there's no stored "automatic" value, so better guessing in a newer app also improves old items. |
| Store layouts | A `store` holds the order its categories are walked in. Each phone picks the store it's shopping in (a device setting), and the list is grouped by category in that order. Planned next: item locations per store (aisle/shelf or coordinates) and a route through the store. They would be a separate entity keyed by store and item, so a store layout stays the fallback for items without a known location. |
| Versions | App and server exchange an integer API version on every request/response. A server refuses apps that are too old (`426 client_outdated`); an app stops syncing with a server that's too old. Either way the app shows who has to update and keeps local edits queued until versions fit. Scripts using an API token may leave the version header out. |
| Deleting | No confirmation dialog for deleting or clearing household data: the edit happens at once and an "Undo" snackbar stays up for about 5 s (only the latest one; an earlier delete simply stays done). Undo writes the old state back with newer clocks: deleted entities are created again (existence is an LWW register, see below), changed fields get their old values. Account-level and irreversible actions (sign out, delete account, revoke tokens) keep their confirmation. |
| Units | Metric. Converted within a dimension (g/kg, ml/l/tsp/tbsp, pcs); different dimensions are shown side by side. |
| Language | English. All strings live in Android resources. |

## Sync design

The core requirement is that concurrent editing of the list works. (Keep's position-based checking breaks when two people edit at once.)

- **Stable IDs.** Every entity has a UUID created on the client. Nothing is identified by its position.
- **Field-level last-writer-wins** on hybrid logical clocks (HLC). Concurrent edits to different fields both survive. For the same field, the later edit wins no matter which reaches the server first.
- **Existence is an LWW register.** Deletes leave tombstones, a newer create brings an entity back, and field writes under a tombstone are kept but hidden. This makes the final state independent of arrival order, which `final_state_is_independent_of_arrival_order` checks with randomized op orders.
- **The server orders changes.** Every change gets a per-household `seq`. Clients send their outbox and pull `seq > cursor` in one request. The WebSocket only signals that something changed (`changed` + cursor), so a missed event costs nothing: the next sync catches up.
- **Additive amounts without counters.** Amounts are never edited concurrently: each meal adds its own `contribution` entity, and the client sums them. Checking off a line marks the contributions that exist at that moment, so pasta added a second later stays open.
- **Duplicates:**
  - Contributions from a planned meal use deterministic UUIDv5 IDs, so adding the same entry twice does nothing.
  - Items with the same name (ignoring case and whitespace) are merged on the server through aliases, which clients apply.
- **Clock safety.** The server rejects HLCs more than 5 minutes ahead of it, and clients adjust their clock using `server_time_ms`.

A CRDT library (Automerge/Yrs) was deliberately not used: this data is records with fields, not text documents, and an ordering server makes everything simpler.

## Server

- Rust 2024, axum 0.8, tokio, sqlx 0.9 + SQLite (WAL), argon2id passwords, and sha256-hashed opaque session tokens.
- API tokens for scripts and LLM tools are sessions with `kind = 'api'` (and an optional `read_only` flag), so the one bearer-token extractor serves both.
- A small REST API (`/households/{id}/meals`, `/items`, `/lists`, `/plan`, `/categories`) for scripts and LLM tools. Its writes are sync ops with server-minted HLCs, applied by `sync.rs` in one transaction and announced on the live channel, so there is no second write path.
- OpenAPI 3.1 spec generated with utoipa from the handlers and the `tasky-api` types (feature `openapi`), served at `/api/v1/openapi.json` and committed as `docs/openapi.json` (a test keeps it current).
- SQLite with one write connection (no write contention) plus a read pool. Entities are stored generically (`entities` table: JSON `data` + per-field `clocks`), and each write is validated against the typed structs in `tasky-api`.
- `server/crates/tasky-api`: wire types, the single source of truth. Kotlin models are generated with typeshare (`scripts/gen-api.sh` → `api/kotlin/TaskyApi.kt`).
- `server/crates/tasky-server`: the binary plus a library, so integration tests start the real app over TCP.

```
server/crates/tasky-server/src/
  main.rs         CLI/env config, tracing, graceful shutdown
  lib.rs          AppState + build()
  routes/         auth, account (me/sessions), tokens (API tokens), household (+invites), meal_shares, sync
  openapi.rs      OpenAPI spec
  rest/           REST API for scripts/LLMs (meals, items, lists, plan); writes go through sync.rs
  recipe_import/  POST /recipes/parse: safe fetch (public addresses only), JSON-LD → draft, ingredient line parser
  receipts/       receipt scanning: OpenRouter client, prompt/schema, answer → draft, setup endpoints, limits
  sync.rs         op application (LWW), validation, change feed
  categories.rs   built-in categories, one-time upgrade of older households
  hlc.rs          HLC validation, server HLC clock for REST writes
  live.rs         per-household broadcast + WebSocket
  auth.rs         passwords, sessions and API tokens, AuthUser extractor
  setup_token.rs  household creation token
  invite.rs       invite codes
  web.rs          the embedded web client at /, browser live auth
build.rs          embeds web/dist with the `web` feature
migrations/       SQLite schema
tests/            auth, API token, REST, sync, live, recipe import, receipt scanning and OpenAPI integration tests
tests/fixtures/  trimmed recipe pages; a sample receipt with its ground truth and saved OpenRouter answers
```

## Web client

`web/`: Svelte 5, Vite and TypeScript, no other runtime dependencies. The release build is embedded into the
server binary (`--features web`, always on in the Docker image) and served at `/`: API routes and the plain HTML
pages keep priority, other GET paths fall back to `index.html`, hashed assets are cached for good and `index.html`
is revalidated. Without the feature, `/` serves a placeholder, so server-only work doesn't need Node.

- **Same origin, online only.** No server address to enter. The session token is kept in `localStorage`; the
  household's data lives in memory and a reload starts with a full sync. Edits made while the server can't be
  reached stay queued in memory (the page warns before closing with unsent changes). The Android app covers
  offline use.
- **Same protocol as the app.** `web/src/lib/sync/` ports the app's HLC, UUIDs, `OpApplier`, outbox store and
  `SyncEngine`; `web/src/lib/domain/` ports its list, unit, category, meal-planning and expense logic. Tests
  (vitest) mirror the Android unit tests. Where both must agree exactly (meal catalog search, filters and sort; expense splits), the cases
  live once in `docs/fixtures/` as JSON and both test suites run them (see `docs/fixtures/README.md`).
- **Live updates** use WebSocket subprotocols for the token and version (see API.md, "Live events").
- **Desktop layout:** sidebar navigation, wide content, keyboard shortcuts (Alt+1–5 sections, `/` search in
  meals, ← → weeks in the plan, Ctrl+S in the recipe editor), and it still works in a narrow window.
- **Meals** (`/meals`): a photo grid with a filter sidebar whose state lives in the URL query (bookmarkable);
  the filtering and sorting rules are shared with Android through `docs/fixtures/meal-filter.json`. Each meal
  has a read page (`/meals/<id>`, `?servings=` scales it, `?entry=` links it to a plan entry) and a full-page
  recipe editor (`/meals/new`, `/meals/<id>/edit`) that saves only the fields changed since it was opened.
  Meal pictures are links to other sites, so the server's CSP allows images from any http(s) origin.

## Android (next)

Native Kotlin + Jetpack Compose (Material 3), Room as the offline-first local store, an outbox of ops, OkHttp for REST and WebSocket, kotlinx.serialization with the generated models, and WorkManager for background sync. No Firebase. Distributed as an APK (GitHub releases / Obtainium). See [API.md](API.md) for the protocol and the logic the client has to implement.
