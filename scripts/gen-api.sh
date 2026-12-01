#!/usr/bin/env bash
# Regenerates the client API models from server/crates/tasky-api:
# Kotlin for the Android app, TypeScript for the web client.
# Requires: cargo install typeshare-cli
set -euo pipefail
cd "$(dirname "$0")/.."
typeshare --lang kotlin -c typeshare.toml -o api/kotlin/TaskyApi.kt server/crates/tasky-api
echo "wrote api/kotlin/TaskyApi.kt"
typeshare --lang typescript -c typeshare.toml -o web/src/lib/api/tasky-api.ts server/crates/tasky-api
echo "wrote web/src/lib/api/tasky-api.ts"
