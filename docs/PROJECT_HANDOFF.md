# Project handoff — Zapret TV

Last reviewed: 2026-12-29

## What this project is

Android TV DPI-bypass app. Main package: `com.zapret.tv`; minimum Android 7 (API 24), target SDK 34; ABIs `arm64-v8a`, `armeabi-v7a`, `x86_64`. Russian TV-first UI, ByeDPI SOCKS5 engine inside `VpnService`, strategy autotest, local diagnostics and optional APK self-update.

Known test device: HARTENS HTY-55UHD06B-S2, Android 9, 32-bit ARM (`armeabi-v7a`).

## Non-negotiable project rules

- `master` is the stable line. Do not push feature work directly to it.
- Never merge a PR, create/publish a stable release/tag, or replace the Stable signing key without the user's explicit approval.
- Keep Stable (`com.zapret.tv`) and Developer (`com.zapret.tv.debug`) channels separate.
- Never generate a replacement signing key for an already-installed channel. Android updates require the same application ID and signing certificate, plus a higher versionCode.
- An Actions artifact is only a downloadable build artifact. It is **not** automatically an in-app update. Do not claim self-update works unless the correct release/prerelease and manifest are published and the app can discover them.
- Before saying an APK is ready, check that the correct workflow run succeeded and the artifact/release asset exists.
- Before installing/updating on the TV, remind the user to stop Zapret VPN first; previous updates failed when the app's own VPN was active.
- The user prefers direct repository work and concise Russian updates. Do not offload ADB/logcat/ZIP handling to the user when GitHub/CI can do it.
- Do not expose signing material, passwords, tokens, or keystore contents in chat, logs, or documentation.

## Current repository state (reviewed 2026-12-29)

- Active work branch: `work/diagnostics-hardening`.
- Draft PR #3: https://github.com/slauka888/zapret-tv/pull/3
- PR base / unchanged Stable master SHA at last check: `78d3e979e561085179e79c2b4717086809ef6722`.
- Last functional-code head before restoring Developer updates: `9e618f9e7ac25c43493fe4e6eb5a739a47e900d4`. Current branch head must always be queried live; do not treat this documentation snapshot as the latest SHA.
- Actions run #206 on the functional-code head: success (tests, lint, debug APK, artifact upload). Artifact: `zapret-tv-1.1.0-debug`, about 2.74 MB. This confirms compilation and artifact upload only; it does **not** confirm the installed Developer channel can update.
- Documentation commits added `AGENTS.md` and this handoff. Actions run #207 for the documentation head was queued at last check; re-check before relying on its result.
- PR #3 remains Draft and unmerged. Keep it that way until the user authorizes otherwise.

## Developer update channel — restored, awaiting CI verification

The Developer self-update path was missing from the diagnostics-hardening branch and has now been restored in the current working changes.

- Installed Developer channel remains `com.zapret.tv.debug`; the old persistent Developer signing identity from the previously working channel has been restored for CI. Never replace it.
- Debug version name is `1.1.0-dev.<GitHub run number>` and manifest versionCode is `100000 + run_number`, so each published build upgrades the previous one.
- `Prefs` now selects the Developer GitHub Releases list (`/releases?per_page=20`) for debug builds and the Stable latest release for non-debug builds. A previously saved Stable default URL is migrated to the Developer feed on debug builds.
- `UpdateManager` accepts the GitHub prerelease array, selects the newest non-draft `dev-*` prerelease, requires the `zapret-tv-developer.apk` asset and its GitHub SHA-256 digest, and compares against PackageManager's installed longVersionCode.
- CI now builds/signs Developer APKs on work/fix branches and PRs, uploads the build artifact, then publishes a GitHub prerelease only for a successful push/workflow_dispatch on `work/diagnostics-hardening`. Stable publishing remains tag-only.
- Latest Developer-channel workflow commit: `8d8c552b648db263ca8737cd5701f023060a2047`. CI now cancels superseded runs and the publish job independently checks the branch head before creating a prerelease. Several earlier verification runs were started while these changes were being committed; treat them as superseded. Verify the newest push run for the final handoff commit. Do not tell the user an in-app update exists until the push run completes, the prerelease `dev-<versionCode>` contains `zapret-tv-developer.apk`, and the release API exposes a valid SHA-256 digest.
- Expected next published Developer build will have version name `1.1.0-dev.<run number>` and versionCode `100000 + run number`; the exact run number must be read from the successful push run, not guessed.
## Build and verification

Local/CI baseline:
- Unit tests: `./gradlew :app:testDebugUnitTest --console=plain`
- Lint: `./gradlew :app:lintRelease --console=plain`
- Developer/PR debug APK build currently used on this branch: `./gradlew :app:assembleDebug --console=plain`
- Native build requires Android SDK 35, build-tools 35.0.0, NDK `27.2.12479018`, CMake `3.22.1`, JDK 21 in CI.
- Robolectric downloads use Maven Central at `https://repo.maven.apache.org/maven2`.

Do not infer current state from this snapshot alone. At the start of a new session, query GitHub for the latest branch head, PR state, workflow run(s), and artifact/release assets.

## Relevant project architecture

- Kotlin app: `app/src/main/java/com/zapret/tv/`
- Native ByeDPI / JNI: `app/src/main/cpp/`
- VPN/TUN integration and packet proxy: `app/src/main/java/com/zapret/tv/services/` and `core/`
- Settings/preferences/update sources: `data/Prefs.kt`, `data/UpdateManager.kt`, `ui/SettingsScreen.kt`
- Local diagnostics: `core/DiagnosticStore.kt`, `core/DiagnosticReport.kt`, `ui/DiagnosticsDialog.kt`
- Build pipeline: `.github/workflows/build.yml`
- Update manifest generator: `tools/make_manifest.py`
- Product overview and full build instructions: `README.md`
- Technical roadmap: `ROADMAP.md`

Diagnostics are intended to stay local and privacy-safe. Do not add automatic upload of diagnostic reports; sharing is user initiated.

## Session close-out

After meaningful work, update this file with the new branch head, PR/run/artifact state, decisions, known regression, and exact next action. Keep this handoff short and factual. Also keep root `AGENTS.md` current if a non-negotiable rule changes.
