#!/usr/bin/env bash
# The release version lives in /VERSION; the Android build reads it, and this script keeps the
# server crates and the web client in step with it.
#
#   scripts/version.sh                print the current version
#   scripts/version.sh set 0.5.0      write it to VERSION, server/Cargo.toml + Cargo.lock, web/package.json + lock
#   scripts/version.sh set 0.6.0-dev  the same, for develop right after a release (see docs/RELEASING.md)
#   scripts/version.sh check [v0.5.0] fail unless all of those (and the tag, if given) agree
set -euo pipefail
root="$(cd "$(dirname "$0")/.." && pwd)"
cd "$root"

current() { tr -d '[:space:]' < VERSION; }
cargo_version() { sed -n '/^\[workspace.package\]/,/^\[/s/^version = "\(.*\)"/\1/p' server/Cargo.toml; }
lock_version() { awk -v n="$1" '$0 == "name = \"" n "\"" { getline; gsub(/version = |"/, ""); print; exit }' server/Cargo.lock; }
npm_version() { sed -n 's/^  "version": "\(.*\)",$/\1/p' "$1" | head -1; }

case "${1:-}" in
  "")
    current
    ;;
  set)
    v="${2:?usage: scripts/version.sh set X.Y.Z[-dev]}"
    [[ "$v" =~ ^[0-9]+\.[0-9]+\.[0-9]+(-dev)?$ ]] || { echo "not a version: $v (expected X.Y.Z or X.Y.Z-dev)" >&2; exit 1; }
    echo "$v" > VERSION
    sed -i '/^\[workspace.package\]/,/^\[/s/^version = ".*"/version = "'"$v"'"/' server/Cargo.toml
    for crate in tasky-api tasky-server; do
      awk -v n="$crate" -v v="$v" '{ print } $0 == "name = \"" n "\"" { getline; print "version = \"" v "\"" }' \
        server/Cargo.lock > server/Cargo.lock.tmp && mv server/Cargo.lock.tmp server/Cargo.lock
    done
    (cd web && npm version "$v" --no-git-tag-version --allow-same-version > /dev/null)
    "$0" check
    ;;
  check)
    v="$(current)"
    ok=true
    expect() { if [[ "$2" != "$v" ]]; then echo "::error::$1 says '$2', VERSION says '$v' (fix with scripts/version.sh set $v)"; ok=false; fi; }
    expect server/Cargo.toml "$(cargo_version)"
    expect "server/Cargo.lock (tasky-api)" "$(lock_version tasky-api)"
    expect "server/Cargo.lock (tasky-server)" "$(lock_version tasky-server)"
    expect web/package.json "$(npm_version web/package.json)"
    expect web/package-lock.json "$(npm_version web/package-lock.json)"
    if [[ -n "${2:-}" ]]; then expect "tag $2" "${2#v}"; fi
    $ok && echo "version $v"
    $ok
    ;;
  *)
    sed -n '5,8p' "$0" >&2
    exit 2
    ;;
esac
