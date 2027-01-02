# Architecture and product decision log

This is the durable record of decisions that must survive chat/session loss. Add dated entries when changing product behavior, architecture, privacy, packaging, signing, update feeds, or release process. Newer decisions supersede older ones explicitly; do not silently erase rationale.

## 2026-12-29 — Stable and Developer are isolated distribution channels

**Decision**
- Stable package: `com.zapret.tv`.
- Developer package: `com.zapret.tv.debug`.
- Each channel has its own signing identity, version progression, update feed, and release path.
- In-place Android update compatibility requires identical application ID and signing certificate and a higher versionCode.

**Reason**
A CI APK or a build with a similar version label is not enough to update an installed app. Channel separation protects the Stable installation from experimental builds.

**Consequences**
- Never replace either channel's signing key without explicit user approval and a migration plan.
- Never publish Stable from feature-branch CI.
- Developer builds may be published as GitHub prereleases only after the verified Developer workflow succeeds.
- PR artifacts are for CI/download testing; they do not by themselves imply an in-app update exists.

## 2026-12-29 — Explicit release approval is required

**Decision**
Do not merge Draft PRs, create Stable tags/releases, rotate Stable signing credentials, or publish Stable without explicit user approval.

**Reason**
These actions are externally visible and can affect installed users or make rollback difficult.

## 2026-12-29 — CI success and update availability are separate claims

**Decision**
Report build, artifact upload, prerelease publication, app update discovery, and physical device installation as separate milestones.

**Reason**
The app checks a release feed and validates release metadata; a generic Actions artifact is not discoverable through that mechanism.

## 2026-12-29 — Diagnostics remain local and user-controlled

**Decision**
Diagnostic reports are stored locally and shared only through an explicit user action. No automatic report upload or third-party telemetry endpoint.

**Reason**
Reports can include device and network operational context. Privacy minimization and user control take precedence over convenience.

## 2026-12-29 — Handoff is mandatory, live GitHub state is authoritative

**Decision**
Every meaningful session updates `docs/PROJECT_HANDOFF.md`. Every new agent session reads it, then verifies the current GitHub state.

**Reason**
Chat context can be lost and documentation snapshots can become stale. Handoff provides continuity; live repository/CI state prevents stale claims.

## Template for new decisions

### YYYY-MM-DD — Short decision title

**Context:** What problem or constraint prompted the decision?

**Decision:** What is the chosen behavior?

**Alternatives:** What reasonable options were considered?

**Consequences:** What must future contributors preserve, test, or migrate?

**Status:** Accepted / Superseded / Rejected.

## 2026-12-29 — Developer diagnostics upload uses one-time device pairing

**Decision**
- Only the Developer application ID com.zapret.tv.debug exposes report upload. Stable has no upload UI and a blank endpoint.
- The first upload requires a short-lived, one-time pairing code. The Android app generates a P-256 key pair in Android Keystore; only the public key is registered.
- Every upload is signed over a timestamp, nonce and SHA-256 report digest. The Cloudflare Durable Object checks the signature, replay window, one-time pairing consumption and per-device quotas.
- The Worker writes only into the private repository slauka888/zapret-diagnoz.
- The GitHub fine-grained token is a Worker secret with access to that repository only; it is never embedded in the APK.
- The report is user-initiated and sanitized both in the app and at the Worker boundary.

**Reason**
The ChatGPT GitHub connection does not provide runtime credentials to an installed Android app. A static secret embedded in an APK can be extracted. Per-install keys in Android Keystore and short-lived pairing reduce the risk of unauthorized uploads without placing GitHub credentials on the TV.

**Consequences**
- Worker deployment is incomplete until a repo-scoped GitHub token, one-time pairing code and expiry are configured as Worker secrets/variables.
- The one-time code is consumed atomically; additional devices need a newly provisioned code.
- Revoke a device by deleting its device record from the Durable Object storage. Rotate the Worker GitHub token when it expires or is revoked.
- Do not merge the Draft PR or publish Stable as part of this work.

**Status:** Accepted for Developer channel.


## 2026-12-29 — Pairing code is provisioned through a private hashed control file

**Decision**
- Do not require additional Cloudflare secret writes after initial Worker setup.
- Store only a per-code random salt, PBKDF2-HMAC-SHA256 digest, iteration count and expiry in .control/active-pairing.json inside the private diagnostics repository.
- The raw 12-digit one-time code is generated locally and shown once; it is never committed.
- The Worker reads the control file using the repository-scoped GitHub token, rate-limits before reading it, verifies the code, and atomically consumes the digest in Durable Object storage.

**Reason**
The Cloudflare control-plane integration can verify existing secret bindings but may block secret-write operations. A private hashed control file avoids exposing the code in Git while using the already-configured repository-scoped GitHub credential.

**Consequences**
- The token must have Contents: Read and write for only slauka888/zapret-diagnoz.
- A new pairing config replaces .control/active-pairing.json; consumed digests remain blocked by Durable Object storage.
- The app protocol and Android Keystore keys are unchanged; no APK update is required for this backend-only change.

**Status:** Accepted for Developer diagnostics.


## 2026-12-30 — Route Developer diagnostics through the active local ByeDPI SOCKS5 proxy

**Context**
The Android VpnService excludes the app package from its own TUN. Diagnostics requests made by OkHttp therefore bypass the VPN/TUN path and can fail on networks where the direct route to the Worker is unavailable, even while the user's ByeDPI engine is running.

**Decision**
- When the Developer app's VPN is running, send both pairing and report-upload HTTP requests through the local ByeDPI SOCKS5 listener on 127.0.0.1:1080.
- When standalone proxy mode is running, use the configured local SOCKS5 port.
- When neither local proxy is running, preserve the existing direct connection behavior.
- Do not retry a failed proxy request automatically over direct networking; a request may have reached the server even if its response was lost, and a duplicate upload/pairing attempt would be ambiguous.
- Surface DNS, TLS, timeout, refused-connection and reset failures as distinct user-facing messages without exposing raw host, IP or exception text.

**Consequences**
- Keep diagnostics user-initiated and Developer-only.
- Test wrapped network exceptions and the active-proxy routing behavior.
- Stable networking, package identity, signing and update channel remain unchanged.

**Status:** Accepted for Developer diagnostics.


## 2026-12-30 — Expose a credential-safe diagnostics pairing health status

**Decision**
- Provide a read-only `GET /health/pairing` endpoint to check whether the Worker has a valid active pairing configuration.
- Return only a coarse reason code and expiry when ready. Never return the code, salt, digest, token, or private repository contents.
- Keep detailed runtime logging disabled; the endpoint performs a single bounded read of the small private control file.

**Reason**
The Android client intentionally maps several backend setup failures to one privacy-safe message. During setup, that message did not distinguish an expired/invalid configuration from a missing or unauthorized GitHub repository token. A minimal health response permits diagnosis without collecting device identifiers or request data.

**Consequences**
- Use the endpoint only for operational diagnosis; do not treat HTTP health as proof that a pairing code has been accepted by the TV.
- Repair Worker bindings or private-repository token access based on the returned status, then refresh the pairing code only after the endpoint reports `ready`.

**Status:** Accepted for Developer diagnostics.


## 2026-12-30 — Alternate hostname for Developer diagnostics ingress

**Context**
The primary `workers.dev` hostname received an earlier request on the pre-v12 Worker, but the later TV attempt did not produce an incoming Worker event after v12 was deployed. The precise failure before the edge is not yet known.

**Decision**
- Keep the primary diagnostics Worker and its Durable Object registry unchanged.
- Add a second account `workers.dev` hostname using a tiny Worker and an internal Cloudflare Service Binding to the primary Worker.
- Point only the Developer APK at the alternate hostname. Keep Stable endpoint blank.
- Do not duplicate secrets, device registry state, pairing configuration, or upload logic in the alias.

**Reason**
A distinct hostname may avoid filtering tied to the original Worker hostname while preserving the same authenticated backend and data store.

**Consequences**
- This is only a hostname-specific workaround. It will not bypass filtering of the entire `workers.dev` suffix or Cloudflare edge.
- A real custom domain requires a DNS zone on the Cloudflare account; none is currently connected.
- If the alternate route also fails before the Worker, provision a custom domain or a different hosting provider before asking the user to repeat diagnostics.

**Status:** Accepted for Developer diagnostics only.


## 2026-12-30 — Use Pages.dev as the Developer diagnostics public ingress

**Context**
The primary and alternate Worker hostnames both use the `workers.dev` suffix. A filter may target that suffix rather than a single hostname; this Cloudflare account has no connected DNS zone available for a custom hostname.

**Decision**
- Use a Cloudflare Pages project hostname under `pages.dev` as the Developer APK's public ingress.
- Route all request paths to a minimal advanced-mode Pages Function and forward internally through Service Binding `ORIGIN` to the existing diagnostics Worker.
- Keep pairing, Durable Object state, secrets, rate limiting and GitHub writes exclusively in the primary Worker.
- Keep the Stable application's endpoint blank.

**Reason**
A different public domain suffix is a stronger route test than merely changing the hostname within `workers.dev`, without duplicating credentials or device state.

**Consequences**
- Keep `pages-ingress.js` a transparent request proxy and test method/path/body preservation.
- Successful Cloudflare deployment does not prove reachability from the user's network; require a real client attempt before declaring the issue solved.
- If Pages is blocked too, use a custom domain or another hosting provider.

**Status:** Accepted for Developer diagnostics only.


## 2026-12-30 — Preserve Robolectric's repository fallback in CI

**Context**
Robolectric `4.14.1` was configured with a forced Maven Central URL. Push CI repeatedly failed while fetching Android runtime artifacts with `MavenArtifactFetcher` I/O exceptions, while a PR run on the same app source completed all tests.

**Decision**
- Upgrade the test dependency to Robolectric `4.18.1`, whose Maven dependency resolver falls back from Maven Central to Google's mirror.
- Remove the explicit `robolectric.dependency.repo.url` and `repo.id` test system properties so Robolectric can select its normal repository list and fallback.
- Keep all Robolectric tests enabled; do not skip smoke tests to make CI green.

**Reason**
The upstream resolver change directly addresses Maven Central rate limiting and preserves checksum-verified downloads from the alternate mirror.

**Consequences**
- The first CI attempt after this change verifies compatibility with the current Android Gradle Plugin / Gradle toolchain and all existing app smoke tests.
- No production application behavior or packaged runtime dependencies are changed; this is test-only dependency configuration.

**Status:** Accepted for Developer CI.


## 2026-12-30 — Send Developer diagnostics directly through Gmail SMTP

**Context**
The Worker pairing and hosted report-ingress flow required separately configured services and repeated one-time codes. The user requested that the TV send diagnostic reports directly to their Gmail mailbox.

**Decision**
- Developer-only diagnostics send a user-initiated email using Gmail SMTP at smtp.gmail.com:465 with implicit TLS and server identity checks.
- The sender authenticates with a Google App Password entered on the TV. The report is attached as zapret-tv-diagnostics.json; the recipient defaults to the sender address and can be changed in settings.
- The app encrypts the App Password with AES-GCM using a non-exportable Android Keystore key. Only ciphertext and IV are stored in private app preferences. No password is embedded in the APK, repository, diagnostics report, CI or chat.
- When local ByeDPI SOCKS5 is running, the SMTP session uses that proxy. Otherwise it connects directly. There is no automatic direct retry after a proxied failure.
- The new Android app path does not use the Cloudflare Worker, Supabase, GitHub token, pairing code, or private diagnostics repository. Their existing infrastructure is not modified by this code change.
- Stable package com.zapret.tv has no diagnostics UI or SMTP credentials. Developer package remains com.zapret.tv.debug.

**Alternatives**
Google Sign-In/OAuth requires OAuth client setup and an interactive token lifecycle. The App Password route was selected for this TV-only workflow and can be revoked by the account owner.

**Consequences**
- Google App Passwords require 2-Step Verification and may be unavailable for accounts using only security keys, some organization accounts, or Advanced Protection. Never ask the user to paste this password in chat; it is entered only on the TV.
- CI tests validate configuration, TLS settings, proxy routing properties and MIME attachment construction. CI must never send a real email or contain a real credential.
- SMTP acceptance means Gmail accepted the message for delivery; it does not prove inbox delivery.

**Status:** Accepted for Developer diagnostics; supersedes the Worker pairing/upload decisions for the Android app path.


**Stable isolation addendum (2026-12-30):** The Gmail sender and configuration dialog are compiled only from the Android debug source set; JavaMail is a debugImplementation dependency. Stable release has a no-op UI stub, so it does not package the mail library or sender implementation.


## 2027-01-02 — SmartTube на том же ТВ использует loopback-адрес SOCKS5

**Context**
В настройках для SmartTube показывался LAN-IP телевизора. В режимах VPN и локального прокси ByeDPI слушает только `127.0.0.1`, поэтому LAN-адрес мог не работать. SmartTube запускается на том же телевизоре, где работает Zapret TV.

**Decision**
- Для SmartTube всегда показывать `127.0.0.1:<port>`: в режиме локального прокси используется `Prefs.proxyPort`, иначе `ZapretVpnService.PROXY_PORT`.
- LAN-IP оставить только для отображения режима `proxyOnly`, где прокси слушает `0.0.0.0`.

**Consequences**
- Подсказка в «Настройках» и на главном экране совпадает.
- При смене порта прокси в настройках адрес для SmartTube обновляется автоматически.

**Status:** Accepted.


## 2027-01-02 — Проверка SmartTube APK по SHA-256 из GitHub Releases API

**Context**
GitHub Releases API отдаёт поле `digest` (SHA-256) для ассетов релиза. Прежний загрузчик проверял только ZIP-заголовок и выбирал ассет по устаревшему `Build.CPU_ABI`.

**Decision**
- Выбирать ассет по `Build.SUPPORTED_ABIS`, при отсутствии совпадения — universal APK.
- Требовать корректный `sha256:` digest из метаданных релиза и сверять с ним скачанный файл потоковым SHA-256 до установки.
- При несовпадении digest временный файл удаляется и установка не предлагается.

**Consequences**
- Загрузка без валидного digest из API отклоняется.
- Хеш считается потоково (буфер 64 КБ), без чтения APK целиком в память.

**Status:** Accepted.


## 2027-01-02 — DoH для автотеста, googlevideo в пробах и мультипровайдерный DoH

**Context**
На сети пользователя системный DNS (UDP:53 на роутер и публичные резолверы) не отвечает, тогда как DoH по TCP/443 через bootstrap-IP работает у Cloudflare (1.1.1.1), Google (8.8.8.8) и AdGuard (94.140.14.14). Прежний автотест открывал `https://www.youtube.com/generate_204` через `HttpURLConnection` с системным DNS, поэтому все стратегии получали DNS-ошибки и `bestId=null`, а пробы вообще не включали googlevideo — главный узел видеопотока. Проверка с принудительным выходом через Ethernet (в обход локального ZoogVPN на ПК) показала, что прямой TLS к `www.youtube.com`, `redirector.googlevideo.com`, `manifest.googlevideo.com` и реальным rr-хостам проходит; утверждение ROADMAP о «stateful TLS reassembly, блокирующем все desync» не подтверждено. Также возможно, что на ТВ установлена старая Stable-сборка без DoH и блокировки QUIC.

**Decision**
- Автотест резолвит хосты проб через DoH (Cloudflare/Google/AdGuard с bootstrap-IP) один раз на запуск, с откатом на системный DNS; пробы идут через OkHttp HTTP/1.1 с SOCKS5-прокси стратегии и SNI исходного хоста. Результат резолвинга пишется в диагностику событием `probe_dns` без имён хостов.
- В набор проб YouTube в первые 6 целей добавлены `https://redirector.googlevideo.com/generate_204` и `https://manifest.googlevideo.com/generate_204` (проверено: отвечают 204).
- `DoHClient` перебирает Cloudflare/Google/AdGuard с bootstrap-IP, для каждого провайдера сначала через локальный SOCKS5, затем напрямую; запоминает последний успешный провайдер и проверяет ID/QR DNS-ответа. Прямой запрос безопасен: пакет приложения исключён из собственного VpnService через `addDisallowedApplication(packageName)`.
- В `strategies.json` добавлены `direct` (`-R 99`, прокси без модификации пакетов) и стратегии сообщества из hufrea/byedpi#393; генератор `tools/gen_strategies.py` синхронизирован.
- ROADMAP и документация обновлены: гипотеза о stateful TLS reassembly помечена как неподтверждённая, устаревшие пункты про фильтрацию AAAA и дроп TCP/853 исправлены.

**Consequences**
- Автотест перестаёт валить все стратегии из-за неработающего системного DNS; при рабочем прямом TLS выбирается `direct`, при блокировке TLS — рабочая desync-стратегия.
- DoH в VPN-режиме продолжает работать, даже если выбранная стратегия ломает HTTPS к DNS-провайдеру через SOCKS.
- Работоспособность на реальном ТВ ещё нужно подтвердить физически; Stable-релиз и merge PR требуют явного разрешения пользователя.

**Status:** Accepted for work/diagnostics-hardening; requires TV verification and explicit approval for Stable.
