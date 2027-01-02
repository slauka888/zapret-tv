# Project handoff — Zapret TV

Last reviewed: 2027-01-02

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

- Active branch: `work/diagnostics-hardening`, head `0be4247d5d332bd7f563d4c104b3d26df8d28355`.
- Draft PR #3: https://github.com/slauka888/zapret-tv/pull/3 — open, Draft, MERGEABLE, unmerged.
- Stable `master` last confirmed SHA: `c26ef6185faca2a63138f069eec169da0e257602` (build fix only; no feature merge, no Stable release/tag created).
- Exact-SHA CI for `0be4247d5d332bd7f563d4c104b3d26df8d28355`: push run `53332687677` — success (build + Publish Developer update channel); PR run `53332693265` — success. Local unit tests 32/32 and `:app:lintRelease` passed on the same source.
- Latest published Developer prerelease is [dev-100299](https://github.com/slauka888/zapret-tv/releases/tag/dev-100299), version `1.2.0-dev.299`, versionCode `100299`, APK SHA-256 `03a457a38f0f2ba5318be0285940fd1d533c9147a204f4c8852ae31bdb577201`, target commit `0be4247d5d332bd7f563d4c104b3d26df8d28355`. Downloaded asset matches the GitHub digest; `aapt2` confirmed package `com.zapret.tv.debug`, versionCode `100299`, versionName `1.2.0-dev.299`; bundled `strategies.json` has 76 strategies including `direct`; DEX contains the new DoH/probe strings.
- PR #3 also prepares Stable versionCode `3` / versionName `1.2.0` and derives the Developer release name from the base version. Stable has not been tagged or published. Do not merge PR #3 or publish Stable without explicit user approval.
- A docs-only follow-up push publishes one more `dev-*` prerelease with the same code; verify it by its target commit and exact-SHA CI rather than by the version number in this snapshot.
- Dated sections below are historical snapshots; use this block and the newest dated section for current state.

## Developer diagnostics — active investigation

- Developer settings have one user-initiated action, **Отправить диагностику**. Stable has no diagnostics row and its endpoint is blank.
- Backend: primary Worker `zapret-tv-diagnostics`, URL `https://zapret-tv-diagnostics.grizzled-bite.workers.dev`; alternate ingress `https://zapret-tv-diagnostics-alt.grizzled-bite.workers.dev` forwards internally to the primary Worker.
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


## 2026-12-30 04:52 UTC — Pairing server configuration investigation

- Feature branch commit before this handoff refresh: `888d3b06098c0c679b1754f5e58ae78c3706f8bf`; PR #3 remains open Draft and unmerged.
- CI for that exact SHA: diagnostics Worker test step passed on both push run #264 (ID `52682078539`) and PR run (ID `52682087292`). Push run Android unit tests were still in progress at last check; do not claim full CI complete until run conclusion is successful.
- Developer diagnostics Worker version #11 (`a696360a-4d88-4c57-a444-160a3a5499f7`) was deployed to 100% traffic via deployment `64274a70-8be2-452b-b994-e4a8bc3aac70` at 2026-12-30 04:51:28 UTC. Existing secret bindings and Durable Object namespace were preserved and verified.
- New read-only endpoint: `GET /health/pairing`. It returns only a safe status (e.g. ready, GitHub HTTP status category, missing secret, invalid file, expired) and expiry timestamp when ready; it never returns credentials, pairing code, salt or digest.
- The active private control file `.control/active-pairing.json` was refreshed on diagnostics repository main at commit `6dfbca46c71a3804caad12ac8c0d13cfde0aad31`. The salted PBKDF2-HMAC-SHA256 digest for the 12-digit code was independently verified; `expiresAt=1798609628` (2026-12-30 05:47:08 UTC). Raw code is not stored in Git.
- The Developer app reported `pairing_not_configured` (HTTP 503), which occurs before code verification. Therefore the last TV failure does not prove the code was wrong or consumed. Cloudflare API confirms both secret binding names and the DO namespace exist, but binding metadata does not prove the GitHub token value is valid or has access to the private repository.
- Last required next action: retrieve the JSON body from `https://zapret-tv-diagnostics.grizzled-bite.workers.dev/health/pairing` in a user browser. Use its `pairing` status to determine whether the Worker can read the private file. If it reports a GitHub 401/403/404, repair the Worker GitHub token; do not issue more pairing codes until server status is ready.
- No Android source changed in the health endpoint commit. A Developer APK rebuild is not needed for this server-side check; Stable, signing keys, and the Draft PR remain untouched.


## 2026-12-30 05:16 UTC — Pair endpoint returns 503 despite pairing health reporting ready

- Exact TV request was observed by Cloudflare Worker v11: `POST /v1/pair`, HTTP 503, from Android OkHttp, content length 160. Both outer Worker and Durable Object events were present. This proves the TV reached the current Worker; it is not a client-side button/input failure. Do not expose the observed client IP/geolocation in user communications or project docs.
- The prior `GET /health/pairing` returned `{"ok":true,"pairing":"ready","expiresAt":1798609628}`. Active control file hash was independently verified to match the issued 12-digit code. At the last check it remained valid until 2026-12-30 05:47:08 UTC.
- Worker version #12 `bb41c399-2658-4a4d-9763-96288d902271` was deployed 100% on 2026-12-30 05:16:09 UTC (deployment `be82c813-a097-47e7-9ef3-09fabda75448`). It logs only safe reason codes for the three internal paths that return `pairing_not_configured`: missing env binding, pairing file fetch/parse status, or hash derivation exception. It never logs pairing code, digest, salt, report body or token.
- Current source commit for this logging change: `518a905365cf5a16688da305eca04086c9958d26`; its Worker test step passed in push run #52685298782, while Android tests/build were still running at last check.
- Cloudflare invocation logs are temporarily enabled with full request sampling to capture the safe error reason for one more pairing attempt. Disable observability after diagnosis. Log metadata includes client network metadata; do not repeat it.
- The last HTTP 503 occurred before the logging version was deployed. One additional attempt with the same code is needed to capture the reason. A 503 in current code path occurs before pairing code consumption, so the current code remains eligible if its expiry has not passed. Avoid issuing another code until the backend cause is fixed.


## 2026-12-30 05:32 UTC — Alternate diagnostics ingress after missing TV requests

- Branch head before this change: `118c7eaa43ef2eb4958fdce8a41b002bc6fc7e00`; PR #3 remains open Draft and unmerged. Stable `master` is untouched.
- Cloudflare primary Worker v12 `bb41c399-2658-4a4d-9763-96288d902271` remains deployed at 100%.
- Persisted events from immediately after v12 deployment contain no incoming TV `POST /v1/pair` or `POST /v1/upload`; only internal Durable Object SQL diagnostic calls. The last confirmed TV request is still the pre-v12 v11 `POST /v1/pair` that returned HTTP 503. Do not attribute that old response to v12.
- Cloudflare account has no connected DNS zones, so a custom hostname could not be attached. A reversible alternate Worker `zapret-tv-diagnostics-alt` was deployed at 100% on the account's `workers.dev` subdomain. It uses one service binding (`ORIGIN`) to forward to the primary Worker and has no copied secrets or separate storage.
- Developer build config is switched to the alternate hostname. This is a hostname-specific workaround, not proof that the user's network can reach the new hostname; the `workers.dev` suffix and Cloudflare edge are still shared.
- Observability is still temporarily enabled at 100% sampling for the next controlled verification; disable it after the route is confirmed or investigation ends. Do not expose request IP/geolocation metadata.
- Next: exact-SHA CI and Developer prerelease for this commit. If the alternate hostname also produces no Worker request, a custom domain outside `workers.dev` will be needed; the current Cloudflare account has no DNS zone to provide one.


## 2026-12-30 05:35 UTC — Pages.dev diagnostics ingress

- Cloudflare Pages project `zapret-tv-diagnostics-edge` was created; stable project hostname: `https://zapret-tv-diagnostics-edge.pages.dev`.
- Production deployment `2e272099-5964-4e63-8bcf-5c41017ab0bf` reached `deploy: success`. Production Service Binding `ORIGIN` -> primary Worker `zapret-tv-diagnostics`; no new secrets or storage resources.
- Advanced-mode `_worker.js` forwards to the primary Worker; `_routes.json` includes `/*`, excludes none, manifest is empty. The project API reports the Pages hostname and a deployment-specific hostname `https://2e272099.zapret-tv-diagnostics-edge.pages.dev`.
- Developer-only `DIAGNOSTICS_UPLOAD_URL` is now changed to the Pages hostname. Stable endpoint remains blank.
- Previous `zapret-tv-diagnostics-alt.workers.dev` alias remains available as fallback; all ingress options share the same backend.
- Deployment is verified via Cloudflare API. External HTTP reachability from TV network is not yet proven. Exact-SHA CI and Developer prerelease are required before app installation.


## 2026-12-30 05:41 UTC — CI retry after transient Maven download failures

- Exact code commit `42758cac81951f6ac8bfaae021d7354c92049dc7` completed the full PR workflow #275 successfully: Worker tests, all 24 Robolectric unit tests, lint, Developer APK build and artifact upload.
- Push workflow #274 failed twice at `testDebugUnitTest`; all 11 failing AppSmokeTest cases report `MavenArtifactFetcher` -> network `IOException` while Robolectric fetched Android runtime artifacts. The Worker test step passed in both attempts. This is a test dependency fetch failure, not an app assertion or compiler failure.
- No APK was published from the failed push run. Do not treat the PR artifact as a Developer channel release.
- The next docs-only commit triggers a fresh full push workflow and the normal Developer prerelease job. It contains no source changes beyond the already validated `42758c...` app and Pages ingress configuration.


## 2026-12-30 05:43 UTC — Robolectric dependency fallback for stable CI

- Push workflow #274 on `42758cac...` failed twice in `:app:testDebugUnitTest`: 11 of 24 AppSmokeTest cases failed while `MavenArtifactFetcher` was downloading Robolectric Android runtime artifacts; all failed cases surfaced `IOException` from `HttpURLConnection`. The same exact source commit passed all 24 tests in PR workflow #275, including lint and Developer APK build.
- Root cause was reinforced by the local build configuration: Robolectric `4.14.1` plus an explicit `robolectric.dependency.repo.url=https://repo.maven.apache.org/maven2` / repo ID forced a single Maven Central host and prevented the dependency resolver's fallback.
- Verified upstream Robolectric `4.18.1` includes a Maven Central -> Google Maven mirror fallback when the default Central repository is unavailable; upstream change `a96f28107929ad51b94d89cc1386c057c045fa07` documents Central rate limiting as the reason.
- Updated the test dependency to `4.18.1` and removed the explicit repository URL/ID override. Unit tests and Android SDK configuration otherwise unchanged. Next push run must pass exact-SHA Worker tests, all Robolectric tests, lint, Developer APK build, upload and the Developer publish job before declaring a build available.


## 2026-12-30 12:16 +03:00 — Developer diagnostics switched to direct Gmail SMTP

- Implementation commit: f65a7d934f2905300dfae75e7c9f113aaa53dd80 on work/diagnostics-hardening. PR #3 remains open Draft and unmerged; master is unchanged.
- Replaced the Android diagnostics pairing/Worker uploader with direct Gmail SMTP, a JSON attachment, and a TV setup dialog for sender/recipient plus Google App Password.
- App Password is AES-GCM encrypted using an Android Keystore key and stored as ciphertext only in private preferences.
- SMTP uses smtp.gmail.com:465 implicit TLS, certificate identity checking and bounded timeouts. SMTP follows the active local ByeDPI SOCKS5 proxy when VPN/proxy is running; there is no direct fallback after proxy failure.
- Developer settings expose Send diagnostics and Configure Gmail; Stable remains excluded. Existing DiagnosticReport sanitization is unchanged.
- Added Android Mail 1.6.8 and regression tests for address/password normalization, SMTP TLS/timeout and SOCKS properties, and JSON attachment generation.
- Previous Developer prerelease dev-100280 is still the old Worker-based APK. Do not call it the Gmail version.
- Push workflow run #52720692081 and PR workflow #52720699502 were queued/in progress when this note was first written; verify current exact-SHA workflow state before release.
- Device-side mail delivery remains untested until a Google App Password is entered locally on the TV. Never request the App Password in chat.
- Next: inspect exact-SHA CI results, resolve failures, and verify the resulting Developer prerelease asset.


### Developer-only source-set isolation

The Gmail SMTP uploader and settings dialog now live in src/debug/java; the mail dependency is debugImplementation. Stable release gets only a no-op DiagnosticsDialog stub in src/release/java, so the Stable APK does not package JavaMail or the diagnostics sender. This change is part of the same Gmail feature work and does not touch master.


## 2027-01-02 — Ревизия репозиториев, восстановление Stable и чистка PR #3

- Исходное состояние на начало сессии: `master` = `78d3e979e561085179e79c2b4717086809ef6722` (CI красный с 29.12 из-за `SingBoxPlatformInterface.kt`/`SingBoxVpnService.kt` с отсутствующим `libbox.aar`); активная ветка `work/diagnostics-hardening` = `8ec5a0d727b1bedcde75c0f89869ad4d9473c54a`; PR #3 open Draft.
- Exact-SHA CI для `8ec5a0d...`: push run #290 (ID `52722736119`) success, включая `Publish Developer update channel`; PR run #291 (ID `52722746908`) success.
- Developer prerelease `dev-100290` опубликован для `8ec5a0d...`: asset `zapret-tv-developer.apk`, размер 2 860 320 байт, SHA-256 `8bfee800a55453d7593c1465860b5d0d51415c14b3b262374c231abd7f2c55f2`. Скачанный ассет сверен по SHA-256 с метаданными GitHub Release; `aapt2 dump badging` подтвердил package `com.zapret.tv.debug`, versionCode `100290`, versionName `1.1.0-dev.290`; в DEX присутствуют `smtp.gmail.com` и `zapret-tv-gmail-smtp-v1`, `libbox` отсутствует. Это Gmail-сборка; фактическая отправка письма на ТВ не проверялась (нужен пароль приложения Google, вводится только на телевизоре).
- `master` исправлен коммитом `c26ef6185faca2a63138f069eec169da0e257602`: удалены незавершённые sing-box заготовки, `signingConfig release` подключается только при наличии `signing/keystore.properties`, workflow копирует фактический `app-release*.apk`, Robolectric обновлён до 4.18.1. CI для этого коммита нужно проверить по GitHub Actions.
- В `work/diagnostics-hardening` внесены исправления: SmartTube в настройках показывает loopback `127.0.0.1:<port>` (в VPN/прокси-режиме ByeDPI слушает только loopback); SmartTube APK выбирается по `Build.SUPPORTED_ABIS` и проверяется по SHA-256 из GitHub `digest` (потоковый хеш); `UpdateManager` при включённом `proxyMode`, но остановленном локальном прокси переходит на прямой HTTPS; удалён неиспользуемый `DiagnosticReport.qrPayload`; обновлены `docs/DIAGNOSTICS.md`, текст «О приложении» и `docs/DECISIONS.md`.
- PR #1 (`work/diagnostics-ci-observability`) устарел и конфликтует с master; его наработки вошли в PR #3. PR #2 (`fix/master-reliability`) — более старая параллельная ветка с уникальными функциями (PC Manager, кнопка «Проверить и обновить», YouTube CDN-диагностика); её publish-job публикует в тот же Developer-канал `dev-*`, поэтому публикацию из PR #2 нужно отключить до решения по ветке.
- Следующее действие: проверить exact-SHA CI и новый Developer prerelease после push этой ветки; затем физическая проверка Gmail-диагностики на ТВ (ввести пароль приложения Google на телевизоре). Stable-релиз и merge PR не выполнялись.


## 2027-01-02 — Проверка CI после исправлений

- `master` (`c26ef6185faca2a63138f069eec169da0e257602`): push run `53325886117` — success (unit tests, lint, release-сборка, artifact). Stable-релиз и теги не создавались.
- `work/diagnostics-hardening` (`6c18040cea5c91f78c650eac3ba26e315d1eea5a`): push run `53325971667` — success, включая `Publish Developer update channel`; PR checks pass. Опубликован prerelease `dev-100293` (target `6c18040...`, asset `zapret-tv-developer.apk`, 2 860 712 байт, SHA-256 `1ed06a639c62e6cafa3dbd5dc040c802608ae8cb984e1ee880ac2e8dd9873d67`). Скачанный APK сверен по SHA-256; `aapt2` подтвердил package `com.zapret.tv.debug`, versionCode `100293`, versionName `1.1.0-dev.293`; DEX содержит Gmail SMTP, `libbox` отсутствует.
- PR #1 закрыт как устаревший (наработки вошли в #3). PR #2: job публикации Developer отключён коммитом `0bcd654`; run `53326048215` — verify success, publish и release jobs skipped; новых `dev-*` релизов из PR #2 нет.
- Ветка `work/diagnostics-hardening` обновлена merge с `master` (`e6b10c4`): конфликт `.github/workflows/build.yml` разрешён в пользу ветки; для тегов `v*` добавлен шаг подготовки release-keystore из секретов (`KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`) — без них сборка на теге падает с явной ошибкой, а не публикует unsigned APK; `Prepare Stable dist` требует подписанный `app-release.apk`.
- Следующее действие: проверить exact-SHA CI и новый Developer prerelease для merge-коммита; затем физическая проверка Gmail-диагностики на ТВ (пароль приложения Google вводится только на телевизоре; перед установкой обновления выключить Zapret VPN).


## 2027-01-02 — Финальная проверка merge-коммита

- `work/diagnostics-hardening` head `488a7e54ac0989e7f0ba94a4f5ad459f2e8613cc`: push run `53326765903` — success (build + `Publish Developer update channel`), PR run `53326771333` — success. Опубликован prerelease `dev-100295` (target `488a7e5...`, asset `zapret-tv-developer.apk`, 2 860 708 байт, SHA-256 `bb4ef7cd4e98823f553d3d178edc8d4e0ba3a4225fec41fe978dbd877b33761d`); скачанный APK сверен по SHA-256, `aapt2` подтвердил package `com.zapret.tv.debug`, versionCode `100295`, versionName `1.1.0-dev.295`; DEX содержит Gmail SMTP, `libbox` отсутствует. PR #3 mergeable, остаётся Draft.
- PR #2 после изменения `master` стал конфликтующим с ним (CONFLICTING); публикация отключена, ветка открыта до решения пользователя.
- Следующее действие: решение пользователя о promotion/merge PR #3 и физическая проверка Gmail-диагностики на ТВ (перед обновлением выключить Zapret VPN; пароль приложения Google вводится только на телевизоре).



## 2027-01-02 — DoH в автотесте, googlevideo в пробах и проверка пути ISP

**Что изменено (коммит `0be4247d5d332bd7f563d4c104b3d26df8d28355`)**
- `StrategyTester`: хосты проб резолвятся через DoH (Cloudflare/Google/AdGuard по bootstrap-IP) один раз на запуск, с откатом на системный DNS; сами пробы идут через OkHttp HTTP/1.1 и SOCKS5-прокси стратегии с SNI исходного хоста. Событие диагностики `probe_dns` пишет только статус/количество/длительность.
- YouTube-пробы: в первые 6 целей добавлены `https://redirector.googlevideo.com/generate_204` и `https://manifest.googlevideo.com/generate_204`.
- `DoHClient`: перебор Cloudflare `1.1.1.1` → Google `8.8.8.8` → AdGuard `94.140.14.14` с bootstrap-IP; для каждого провайдера сначала через SOCKS5, затем напрямую; запоминание последнего успешного; проверка ID/QR ответа. Прямой fallback безопасен, потому что пакет приложения исключён из собственного VpnService через `addDisallowedApplication(packageName)`.
- `strategies.json`/`tools/gen_strategies.py`: 76 стратегий, добавлены `direct` (`-R 99`) и пресеты из hufrea/byedpi#393.
- `app/build.gradle`: Stable versionCode `3`, versionName `1.2.0`; workflow публикации Developer берёт базовую версию из `app/build.gradle` (имя релиза `1.2.0-dev.<run>`).
- Документация: `docs/DECISIONS.md`, `docs/DIAGNOSTICS.md`, `ROADMAP.md` (исправлены устаревшие утверждения про фильтрацию AAAA, дроп TCP/853 и гипотезу stateful TLS reassembly).

**Проверка**
- Локально: `:app:testDebugUnitTest` — 32 теста, 0 падений (включая новые `DnsWireTest` и `DoHClientTest`), `:app:lintRelease` — success.
- Exact-SHA CI: push run `53332687677` — success, включая `Publish Developer update channel`; PR run `53332693265` — success.
- Опубликован prerelease `dev-100299`: asset `zapret-tv-developer.apk`, 2 866 920 байт, SHA-256 `03a457a38f0f2ba5318be0285940fd1d533c9147a204f4c8852ae31bdb577201` (совпал с digest GitHub); `aapt2`: package `com.zapret.tv.debug`, versionCode `100299`, versionName `1.2.0-dev.299`.

**Что выяснено о сети (без публикации личных IP)**
- На ПК был активен ZoogVPN TUN с маршрутами `0.0.0.0/1` и `128.0.0.0/1`, поэтому обычные проверки через default route шли не через провайдера. Принудительный выход через Ethernet (`IP_UNICAST_IF`) показал: UDP:53 на роутер и публичные резолверы не отвечает, а DoH по TCP/443 через bootstrap-IP работает у всех трёх провайдеров; прямой TLS к `www.youtube.com`, `redirector.googlevideo.com`, `manifest.googlevideo.com` и реальным rr-хостам проходит (204, в т.ч. серии 10/10).
- Вывод: гипотеза «stateful TLS reassembly блокирует все локальные desync» не подтверждена; наиболее вероятная причина прежних `bestId=null` и неработающего YouTube — системный DNS в автотесте, отсутствие googlevideo в пробах и/или старая Stable-сборка на ТВ без DoH/блокировки QUIC. Тесты официального ByeDPI Windows 17.3 через default route шли через ZoogVPN и не являются доказательством поведения DPI провайдера.

**Открытые риски и следующее действие**
- Физическая проверка на ТВ ещё не выполнена. Неизвестно, какая сборка установлена на HARTENS: тег `v1.1.0` не содержит `DoHClient`/`IcmpTunnelProxy`/`QuicIcmpInterceptor`, поэтому при Stable 1.1.0 DNS/QUIC-обход на ТВ не работает независимо от стратегий.
- Нужно решение пользователя: (а) разрешить merge PR #3 в `master` и публикацию Stable `v1.2.0` (versionCode 3 > 2, тег `v1.2.0`) для обновления Stable на ТВ, или (б) установить вручную `dev-100299` (перед установкой выключить Zapret VPN; package `com.zapret.tv.debug` ставится рядом). После установки: запустить автотест, проверить в диагностике `probe_dns` = `ok` и прохождение googlevideo-проб, выбрать `direct` или лучшую стратегию, проверить YouTube; при неудаче отправить Gmail-диагностику (пароль приложения вводится только на ТВ).
- PR #2 остаётся открытым и конфликтующим; `.control/active-pairing.json` в `zapret-diagnoz` — просроченный legacy; отправка Gmail на ТВ не проверялась. Merge PR #3, Stable-тег и релиз не выполнялись.
