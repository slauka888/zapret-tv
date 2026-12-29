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
- Latest source head before this handoff update: `688a423efebb775df393206f854429e86d2f754e`.
- Draft PR #3: https://github.com/slauka888/zapret-tv/pull/3 — open, Draft, unmerged.
- Stable `master` last confirmed SHA: `78d3e979e561085179e79c2b4717086809ef6722`; Stable was not changed.
- Push CI run #256 (run ID 52605036772) failed in Robolectric because MavenArtifactFetcher encountered an external HTTP I/O error while downloading Android test artifacts. The diagnostics Worker test step passed and Kotlin compilation completed.
- PR CI run #257 (run ID 52605045929) passed Robolectric tests; lint and Developer APK artifact upload were still running at the time of this snapshot. Recheck live Actions state before claiming a build is ready.
- Latest published Developer prerelease remains [dev-100250](https://github.com/slauka888/zapret-tv/releases/tag/dev-100250), package `com.zapret.tv.debug`, version `1.1.0-dev.250`, versionCode `100250`, APK SHA-256 `94d0d15d95f7d99c6d26a935dc7da2391d3e788d51bacc2d9ae94e47bf88a603`.
- Stable build/publish jobs were skipped. Do not merge the Draft PR or publish Stable without explicit approval.

## Developer diagnostics upload — backend deployed, physical TV test pending

- Developer settings expose one action: **Отправить диагностику**. The first use asks for a one-time 12-digit code; later uploads use the registered Android Keystore P-256 key and show a receipt ID/link or a clear error.
- Stable has no diagnostics row and its upload endpoint is blank; both app and Worker validate `com.zapret.tv.debug`.
- Android keeps the private signing key in Android Keystore. Uploads sign timestamp, nonce and SHA-256 of the report. The report is sanitized in the app and again at the Worker.
- Cloudflare Worker `zapret-tv-diagnostics` is deployed at `https://zapret-tv-diagnostics.grizzled-bite.workers.dev`, version 5 (version ID `5570451a-a1cd-46fa-870b-e7a53ea5e5f0`). Its Durable Object namespace `417dc63e807e433191a8a5086f46aa58` remains bound.
- Cloudflare confirms Worker secrets `GITHUB_TOKEN` and `RATE_LIMIT_HMAC_SECRET` are present as `secret_text`; no plain-text GitHub token variable remains.
- The private repository `slauka888/zapret-diagnoz` contains `.control/active-pairing.json` with only a salted PBKDF2-HMAC-SHA256 digest, salt, iteration count and expiry. The 12-digit code itself is not committed. Worker reads this file with the repository-scoped GitHub token and atomically consumes the digest in Durable Object storage.
- Worker tests cover Developer-only schema validation, server-side sanitization, hashed one-time pairing, expiry, replay prevention, upload quotas, global/source pairing attempt limits and streamed request size limits. Node Worker tests passed in the latest push/PR runs.
- Pairing file was created on the private repo main branch. The code is short-lived; recheck expiry before handing it to the TV. Do not log or commit the raw code.
- Reports are user-initiated only, limited to 64 KiB and five uploads per device per hour. No automatic telemetry.
- The remaining milestone is a real TV pairing + upload followed by verification that a JSON report appears under `reports/YYYY/MM/DD/` in the private repository.

## Build and verification

Local/CI baseline:
- Diagnostics Worker tests: `node --test cloudflare/diagnostics-worker/worker.test.mjs`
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
