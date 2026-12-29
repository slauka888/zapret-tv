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
- Last functional-code head before documentation-only commits: `9e618f9e7ac25c43493fe4e6eb5a739a47e900d4`. The current branch head must always be queried live; do not treat this documentation snapshot as the latest SHA.
- Actions run #206 on the functional-code head: success (tests, lint, debug APK, artifact upload). Artifact: `zapret-tv-1.1.0-debug`, about 2.74 MB. This confirms compilation and artifact upload only; it does **not** confirm the installed Developer channel can update.
- Documentation commits added `AGENTS.md` and this handoff. Actions run #207 for the documentation head was queued at last check; re-check before relying on its result.
- PR #3 remains Draft and unmerged. Keep it that way until the user authorizes otherwise.

## Critical update-channel regression to fix

The user currently has Developer build `1.1.0-dev.184` installed and expects in-app update checking to find subsequent Developer builds.

The current `work/diagnostics-hardening` branch has accidentally lost the Developer update-channel integration:

1. Its current `.github/workflows/build.yml` builds `assembleDebug` on pull requests and uploads `zapret-tv-1.1.0-debug.apk` as an Actions artifact. There is no `publish-developer` job.
2. Its current `app/build.gradle` applies `applicationIdSuffix ".debug"` and `versionNameSuffix "-debug"`, but does not configure the persistent Developer signing key or monotonically increasing Developer versionCode.
3. Its current `Prefs.apkManifestUrl` defaults to an empty string; current `UpdateManager.checkApkManifest()` only handles a JSON object / latest-release object and does not parse the Developer prerelease list.
4. Therefore the current successful Actions artifact is **not** an update that build 184 can discover or reliably install over.

A previously working Developer-channel implementation exists in commit `40ce46085d48aa657c76eca1fc821b6f42bf05aa` on branch `fix/master-reliability` (Actions run #184 / Developer build 184). Inspect it as a reference before implementing; do not blindly copy the whole old branch over newer work.

The previously working channel had these coupled requirements:

- Same Developer application ID: `com.zapret.tv.debug`.
- Persistent Developer-only signing identity; preserve it exactly for updates. It is separate from the production Stable key and must never sign Stable releases.
- Developer versionName pattern: `1.1.0-dev.<run-number>`.
- Monotonic Developer versionCode: `100000 + run_number` (also applied to the APK manifest/variant output).
- CI publishes a GitHub prerelease with tag `dev-<versionCode>`, `prerelease: true`, `make_latest: false`, and asset name `zapret-tv-developer.apk`.
- Developer app checks `https://api.github.com/repos/slauka888/zapret-tv/releases?per_page=20`, selects the newest non-draft prerelease whose tag starts `dev-`, and requires GitHub's SHA-256 asset digest before offering the APK.
- Stable channel remains separate and reads the Stable latest release / its own manifest.

When restoring the channel, port only the necessary pieces into the current diagnostics-hardening branch and add tests. Check the Android versionCode actually installed from PackageManager (debug output overrides matter); do not compare only with the base Gradle `versionCode`. Ensure GitHub Actions has the needed write permission only in the publish job. Verify that the same Developer key is retained; never replace it to get a green build.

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
