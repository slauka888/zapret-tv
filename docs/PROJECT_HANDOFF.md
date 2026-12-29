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
- Current branch head: `d9f17ba72034022243d101286383138baace4d27`.
- Draft PR #3: https://github.com/slauka888/zapret-tv/pull/3 — open, Draft, unmerged.
- Stable `master` last confirmed SHA: `78d3e979e561085179e79c2b4717086809ef6722`; Stable was not changed.
- Latest push CI run #248 (run ID 52597020739) and PR CI run #249 (run ID 52597031100) both passed on the current head. Worker tests, Robolectric unit tests, lint and Developer APK build passed.
- Developer prerelease: https://github.com/slauka888/zapret-tv/releases/tag/dev-100248
- Developer package: `com.zapret.tv.debug`; version `1.1.0-dev.248`; versionCode `100248`.
- APK asset: `zapret-tv-developer.apk`, 2,485,672 bytes, SHA-256 `d208dfefdf9f1c689d7e7e329379f3427040de6011006e761bd93da8438d2bb4`.
- CI artifact: `zapret-tv-developer-d9f17ba72034022243d101286383138baace4d27`, expires 2027-01-05.
- Stable build/publish jobs were skipped. Do not merge the Draft PR or publish Stable without explicit approval.

## Developer diagnostics upload — implementation deployed, GitHub credential pending

- Developer settings now show one action: **Отправить диагностику**. First use prompts for a one-time 12-digit pairing code; later uses upload directly and show a receipt ID/link or a clear error.
- Stable build has no diagnostics upload row and a blank upload endpoint; server validates package `com.zapret.tv.debug`.
- Android creates a P-256 signing key in Android Keystore. Only its public key is registered. Each upload signs timestamp, nonce and SHA-256 of the report.
- Cloudflare Worker `zapret-tv-diagnostics` is deployed on account subdomain `grizzled-bite.workers.dev`; workers.dev endpoint is enabled, previews disabled. Worker URL compiled into Developer build: `https://zapret-tv-diagnostics.grizzled-bite.workers.dev`.
- Durable Object SQLite namespace and migration `v1` are deployed. Worker tests cover Developer-only schema validation, server-side sanitization, one-time pairing, replay prevention, upload quotas, global/source pairing attempt limits and streamed request size limits.
- `RATE_LIMIT_HMAC_SECRET` is configured as a Worker secret. The raw client IP is not stored; only a keyed HMAC fingerprint is used for temporary rate-limit buckets.
- **Not yet operational for uploads:** `GITHUB_TOKEN`, `PAIRING_CODE` and `PAIRING_CODE_EXPIRES_AT` are not configured. Worker currently rejects pairing / report writes until these are supplied. Do not provide a pairing code to the TV yet.
- Required user action: create a fine-grained GitHub token restricted to repository `slauka888/zapret-diagnoz`, with Contents: Read and write only, and add it as Worker secret `GITHUB_TOKEN` in Cloudflare Dashboard. Never send the token in chat or embed it in APK. After verifying that secret exists, provision a short-lived one-time pairing code and expiry.
- Worker source and setup guide: `cloudflare/diagnostics-worker/`; operational/privacy details: `docs/DIAGNOSTICS.md`.
- Reports are explicitly user initiated, max 64 KiB, sanitized in app and Worker, rate limited to five per device per hour. GitHub token is held only as a Cloudflare Worker secret.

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
