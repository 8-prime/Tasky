# Tasky

Weekly meal planning, shared shopping lists and a shared expense book for a household. A self-hosted Rust server and an Android app.

- Plan breakfast, lunch and dinner per person or for the whole household.
- Keep a catalog of known meals with ingredients (amount + unit).
- Track household expenses: who paid, who shares the cost, and who owes whom.
- Add planned meals to the shared shopping list. Amounts of the same item add up across meals.
- The list sorts itself into categories (automatically from the item name, or picked by hand) and follows the layout of the store you're in.
- Several people can edit the list at once without losing anything: entities are identified by ID and merged field by field, never by position.

Docs: [architecture & decisions](docs/ARCHITECTURE.md) · [API & sync protocol](docs/API.md) · [Google Play publishing](docs/PLAY_STORE.md)

## Run the server

### Docker

```sh
docker compose up -d
docker compose logs tasky | grep "creation token"
```

Images are published to `ghcr.io/8-prime/tasky` from `main` by CI.

### Binary

```sh
cd server
cargo build --release      # or: cargo zigbuild --release --target x86_64-unknown-linux-musl  (static binary)
./target/release/tasky-server --database /var/lib/tasky/tasky.db
```

| Flag / env | Default | |
|---|---|---|
| `--bind` / `TASKY_BIND` | `0.0.0.0:8080` | Listen address |
| `--database` / `TASKY_DATABASE` | `tasky.db` | SQLite file (created if missing) |
| `--setup-token` / `TASKY_SETUP_TOKEN` | random | Fixed, reusable household-creation token. If unset, a single-use token is logged at startup and after each use |
| `--invite-ttl-hours` / `TASKY_INVITE_TTL_HOURS` | `48` | Invite code lifetime |
| `--contact` / `TASKY_CONTACT` | – | How to reach the operator (e.g. an email), shown on `/privacy` and `/delete-account` |
| `RUST_LOG` | `info` | Log filter |

On startup the server logs:

```
INFO tasky_server::setup_token: household creation token (single use): tsk_…
```

Use that token in the app to create your household, then invite everyone else from the app.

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
../scripts/gen-api.sh      # regenerate Kotlin models after changing tasky-api (needs: cargo install typeshare-cli)
```

Layout: `server/` (Rust workspace) · `api/kotlin/` (generated models) · `docs/` · `android/` (Kotlin + Compose app, see [android/README.md](android/README.md)).
