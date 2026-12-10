# Branches and releases

- **`develop`** is the default branch. Feature branches start from it and are merged back into it by pull request.
- **`main`** only moves on releases. Every commit on it is a released version, tagged `vX.Y.Z`.

The version lives in [`VERSION`](../VERSION). Between releases, `develop` carries the next version with a `-dev` suffix (say `0.7.0-dev` after 0.6.0 ships), so builds from `develop` never claim to be the last release. `scripts/version.sh set X.Y.Z` writes it there and into `server/Cargo.toml`, `server/Cargo.lock`, `web/package.json` and `web/package-lock.json`. The server CI fails if those files disagree. The Android `versionName` is read from `VERSION`. Its `versionCode` is the commit count of `HEAD`, so it grows with every merge.

| Push | CI |
|---|---|
| Pull request | Tests, lint and builds for whatever changed |
| `develop` | The same, then the Docker image `:edge` (and Play internal testing, if configured) |
| Tag `vX.Y.Z` | Docker images `:X.Y.Z`, `:X.Y` and `:latest`. If the Android signing secrets are set: Play closed testing plus the signed APK and AAB on the GitHub Release |

## Cutting a release

1. On `develop`, set the release version (drop the `-dev`, or pick another number if the changes call for it) and push it:
   ```sh
   scripts/version.sh set 0.6.0
   git commit -am "Release 0.6.0" && git push
   ```
2. Open a pull request from `develop` into `main` and merge it with a **merge commit**. Don't squash or rebase: `main` has to contain `develop`'s commits so that the commit count, and so the `versionCode`, keeps growing, and so that `develop` can fast-forward afterwards.
3. Tag the merge commit and push the tag:
   ```sh
   git switch main && git pull
   git tag v0.6.0 && git push origin v0.6.0
   ```
4. Bring `develop` up to the release: `git switch develop && git merge --ff-only main && git push`.
5. Start the next version on `develop` straight away, usually the next minor:
   ```sh
   scripts/version.sh set 0.7.0-dev
   git commit -am "Start 0.7.0-dev" && git push
   ```

### Without CI secrets

If the `play` environment has no signing secrets, the Android release job is skipped. The APK and AAB are then built locally from the tag, signed with the key in `~/.config/tasky-android/`:

```sh
git switch --detach v0.6.0
cd android && ./gradlew clean bundleRelease assembleRelease
mkdir -p ../dist && cp app/build/outputs/apk/release/app-release.apk ../dist/tasky-0.6.0.apk \
  && cp app/build/outputs/bundle/release/app-release.aab ../dist/tasky-0.6.0.aab
apksigner verify --print-certs ../dist/tasky-0.6.0.apk   # from $ANDROID_HOME/build-tools/<version>/
gh release create v0.6.0 ../dist/tasky-0.6.0.apk ../dist/tasky-0.6.0.aab --title "Tasky 0.6.0" --generate-notes
```

The AAB is the file for Play Console (Testing → Create new release). The APK is for sideloading and Obtainium.
