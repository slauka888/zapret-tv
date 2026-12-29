# Project handoff — Zapret TV

Last reviewed: 2026-12-30

## What this project is

Android TV DPI-bypass app. Main package: `com.zapret.tv`; Developer package: `com.zapret.tv.debug`; minimum Android 7 (API 24), target SDK 34; ABIs `arm64-v8a`, `armeabi-v7a`, `x86_64`. Russian TV-first UI, ByeDPI SOCKS5 engine inside `VpnService`, strategy autotest, diagnostics and optional APK self-update.

Known test device: HARTENS HTY-55UHD06B-S2, Android 9, 32-bit ARM (`armeabi-v7a`).

## Non-negotiable project rules

- `master` is the Stable line. Do not push feature work directly to it.
- Never merge a PR, create/publish a Stable release/tag, or replace the Stable signing key without explicit user approval.
- Keep Stable (`com.zapret.tv`) and Developer (`com.zapret.tv.debug`) channels separate.
- Never generate a replacement signing key for an already-installed channel.
- An Actions artifact is not an in-app update; verify the prerelease, asset digest, package/version and exact-SHA CI before saying OTA is ready.
- Before any TV update, remind the user to stop Zapret VPN using the main power control. After installation, a test of the new diagnostics routing requires Zapret VPN/proxy to be running.
- Do not offload ADB/logcat/archive work to the user if repository and CI tools can do it.
- Never expose signing material, passwords, tokens, or keystore contents.

## Live repository state

- Active branch: `work/diagnostics-hardening`.
- Diagnostics network fix commit: `c119d8d05ca66f9667112a11ed8c706381a3d88f`.
- Draft PR #3: https://github.com/slauka888/zapret-tv/pull/3 — open, Draft, unmerged.
- Stable `master` last confirmed SHA: `78d3e979e561085179e79c2b4717086809ef6722`; Stable has not been changed.
- Push workflow run #260 (run ID `52618855445`) for fix commit `c119d8d05ca66f9667112a11ed8c706381a3d88f` was in progress at this snapshot. Worker test step passed; Android SDK setup was still running. Do not report Developer APK as ready until exact-head CI and publish job succeed.
- Latest published Developer prerelease is [dev-100258](https://github.com/slauka888/zapret-tv/releases/tag/dev-100258), version `1.1.0-dev.258`, versionCode `100258`, APK SHA-256 `98b68a17e65d6cf5334c84155221430166276713a65932824dadbd11237304dc`, target commit `b8fc006d1090dbb9bad214b475c1753829441011`.
- Stable build/publish jobs were skipped. Do not merge PR #3 or publish Stable.

## Developer diagnostics — active investigation

- Developer settings have one user-initiated action, **Отправить диагностику**. Stable has no diagnostics row and its endpoint is blank.
- Backend: Worker `zapret-tv-diagnostics`, URL `https://zapret-tv-diagnostics.grizzled-bite.workers.dev`, latest deployed Worker version #10 (`56a2f656-d5a7-4eab-9bd3-e9a11fd551ed`).
- Worker bindings: Durable Object `REGISTRY` namespace `417dc63e807e433191a8a5086f46aa58`, secrets `GITHUB_TOKEN` and `RATE_LIMIT_HMAC_SECRET` are present as `secret_text`.
- Pairing control file exists in private repo `slauka888/zapret-diagnoz` at `.control/active-pairing.json`; it stores only a salted PBKDF2 digest, salt, iteration count and expiry, never the raw code.
- The private diagnostics repo had no `reports/YYYY/MM/DD/` entries at the last check. It is unknown whether the TV's pairing stage succeeded before its upload failed; do not assume the one-time code is unused. Check pairing expiry and issue a new code only if the app prompts again.
- Cloudflare invocation/persisted logs were not enabled; observability queries returned no request events. Therefore the exact historical TV request/response cannot be reconstructed, and do not claim it definitely did or did not reach Worker.
- APK 258's URL is correct. Its uploader used direct OkHttp networking. The VPN service calls `addDisallowedApplication(packageName)`, so the app's own traffic bypasses its VpnService TUN. This explains why diagnostics could miss the local ByeDPI route while VPN appeared active; it is a code-level defect, though the exact cause of the prior network exception is not proven by server logs.
- Commit `c119d8d05ca66f9667112a11ed8c706381a3d88f` changes Developer diagnostics: while VPN is RUNNING use local SOCKS5 `127.0.0.1:1080`; while standalone proxy is RUNNING use `Prefs.proxyPort`; otherwise keep direct behavior. No silent direct retry after a failed proxied request. It also maps DNS/TLS/timeout/connect/reset errors to distinct messages.
- Added `DiagnosticsUploaderNetworkTest.kt` covering wrapped DNS, TLS, proxy timeout, refused local proxy and connection reset cases.
- Next: verify CI for this change, publish Developer prerelease only after success, then physically test the upload. If pair succeeded earlier, the updated app should skip code entry; if not, it will prompt for a new code.

## Build and verification

- Diagnostics Worker tests: `node --test cloudflare/diagnostics-worker/worker.test.mjs`
- Unit tests: `./gradlew :app:testDebugUnitTest --console=plain`
- Lint: `./gradlew :app:lintRelease --console=plain`
- Developer APK: `./gradlew :app:assembleDebug --console=plain`
- CI uses JDK 21, Android platform 35, build-tools 35.0.0, NDK `27.2.12479018`, CMake `3.22.1`.
- Re-query live branch, PR, exact-SHA Actions, artifact and Release state at the start of each session.

## Relevant architecture

- Kotlin app: `app/src/main/java/com/zapret/tv/`
- Native ByeDPI / JNI: `app/src/main/cpp/`
- VPN/TUN and proxy: `app/src/main/java/com/zapret/tv/services/` and `core/`
- Diagnostics: `core/DiagnosticsUploader.kt`, `core/DiagnosticReport.kt`, `ui/DiagnosticsDialog.kt`
- Worker: `cloudflare/diagnostics-worker/worker.js`
- CI: `.github/workflows/build.yml`

Diagnostics remain user-initiated and Developer-only. No automatic telemetry/report upload. Never merge the Draft PR or alter Stable without explicit approval.
