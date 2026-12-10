# Tasky

Weekly meal planning, shared shopping lists and a shared expense book for a household. A self-hosted Rust server, an Android app and a web client for the desktop.

- Plan breakfast, lunch and dinner per person or for the whole household.
- Keep a catalog of known meals with ingredients (amount + unit).
- Track household expenses: who paid, who shares the cost, and who owes whom.
- Add planned meals to the shared shopping list. Amounts of the same item add up across meals.
- The list sorts itself into categories (automatically from the item name, or picked by hand) and follows the layout of the store you're in.
- Several people can edit the list at once without losing anything: entities are identified by ID and merged field by field, never by position.

Docs: [architecture & decisions](docs/ARCHITECTURE.md) · [API & sync protocol](docs/API.md) · [Releases & branches](docs/RELEASING.md) · [Google Play publishing](docs/PLAY_STORE.md)

## Run the server

### Docker

```sh
docker compose up -d
docker compose logs tasky | grep "creation token"
```

Images are published to `ghcr.io/8-prime/tasky` by CI: `:latest` and `:X.Y.Z` for releases, `:edge` from `develop`.

### Binary

```sh
(cd web && npm ci && npm run build)   # the web client, embedded with --features web
cd server
cargo build --release --features web  # or: cargo zigbuild --release --features web --target x86_64-unknown-linux-musl  (static binary)
./target/release/tasky-server --database /var/lib/tasky/tasky.db
```

Without `--features web` the server works the same for the apps, and `/` only says that the web client isn't part of the build.

| Flag / env | Default | |
|---|---|---|
| `--bind` / `TASKY_BIND` | `0.0.0.0:8080` | Listen address |
| `--database` / `TASKY_DATABASE` | `tasky.db` | SQLite file (created if missing) |
| `--setup-token` / `TASKY_SETUP_TOKEN` | random | Fixed, reusable household-creation token. If unset, a single-use token is logged at startup and after each use |
| `--invite-ttl-hours` / `TASKY_INVITE_TTL_HOURS` | `48` | Invite code lifetime |
| `--contact` / `TASKY_CONTACT` | – | How to reach the operator (e.g. an email), shown on `/privacy` and `/delete-account` |
| `--recipe-import-allow-private` / `TASKY_RECIPE_IMPORT_ALLOW_PRIVATE` | `false` | Let recipe import fetch pages on local and private addresses (e.g. a recipe server on your LAN). Off by default, so members can't make the server reach into its own network |
| `--receipt-scanning` / `TASKY_RECEIPT_SCANNING` | `true` | Let household owners set up receipt scanning (see below). `false` turns it off for every household |
| `RUST_LOG` | `info` | Log filter |

On startup the server logs:

```
INFO tasky_server::setup_token: household creation token (single use): tsk_…
```

Use that token in the app (or the web client) to create your household, then invite everyone else from the app.

**Web client:** open the server's address in a browser (e.g. `https://tasky.example.com/`). It is the same household as on the phones, built for the desktop: lists, meals, the week plan, expenses and settings, with live updates. It works online only and stores nothing but the sign-in in the browser; the Android app is the one for offline use.

![The web client's grocery list](docs/screenshots/web-lists.png)

**Receipt scanning:** members can photograph a receipt to get its lines for an itemized expense. The photo is read by an AI model through [OpenRouter](https://openrouter.ai) with the household's **own** OpenRouter key and model, which the household owner sets up in the app, so the operator pays nothing. Tasky doesn't keep the photos. The keys are stored **in plain text** in the database (never shown to members or sent to the apps), so recommend owners to give their key a credit limit on OpenRouter. Turn the feature off with `TASKY_RECEIPT_SCANNING=false`.

**Public pages:** `/privacy` (privacy policy) and `/delete-account` (delete an account with username and password, without the app). App stores link to both.

**Demo account** for app-store reviewers: `tasky-server seed-demo` creates the user `playreview` (and `playreview-partner`) in a "Demo household" full of sample data. Running it again resets everything a reviewer changed. With Docker: `docker compose exec -e TASKY_DEMO_PASSWORD=… tasky tasky-server seed-demo`.

**TLS:** Android blocks plain HTTP by default, so put the server behind a reverse proxy with HTTPS (WebSockets must be passed through). For example, with Caddy:

```
tasky.example.com {
    reverse_proxy localhost:8080
}
```

**Backups:** everything is in the one SQLite file. Use `sqlite3 tasky.db ".backup tasky-backup.db"` while the server is running, or copy the file while it's stopped.

## Development

```sh
cd server
cargo test                 # unit + integration tests (real server over TCP)
cargo clippy --all-targets
../scripts/gen-api.sh      # regenerate the Kotlin and TypeScript models after changing tasky-api (needs: cargo install typeshare-cli)
```

### Web client

Svelte 5 + Vite + TypeScript in `web/`. It talks to the server it was loaded from (`/api/v1`), so there is no server address to enter.

```sh
cd server && TASKY_SETUP_TOKEN=dev cargo run      # API on http://127.0.0.1:8080
cd web && npm install && npm run dev             # http://localhost:5173, proxies /api (and the live WebSocket) to it
npm run check                                    # svelte-check + TypeScript
npm test                                         # vitest: HLC, op application, sync engine, aliases, domain logic
npm run build                                    # web/dist, which `cargo build --features web` embeds
```

`TASKY_SERVER=http://host:port npm run dev` points the dev server at another API. The sync core (`web/src/lib/sync/`) and domain logic (`web/src/lib/domain/`) are ports of the Android app's `sync/` and `domain/` packages; keep them in step.

Layout: `server/` (Rust workspace) · `web/` (Svelte web client) · `api/kotlin/` (generated models) · `docs/` · `android/` (Kotlin + Compose app, see [android/README.md](android/README.md)).
