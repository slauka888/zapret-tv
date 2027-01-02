> **Legacy:** начиная с 2026-12-30 Android-приложение отправляет диагностику напрямую через Gmail SMTP и не использует этот Worker, pairing-код или приватный репозиторий `slauka888/zapret-diagnoz`. Код и инструкция сохранены как устаревшая инфраструктура.

# Zapret TV diagnostics Worker

The primary Worker writes reports only to the private repository slauka888/zapret-diagnoz and has no access to the Zapret TV source repository. The Developer APK uses `https://zapret-tv-diagnostics-edge.pages.dev` as its public ingress. Cloudflare Pages Functions forwards requests through a Service Binding to the primary Worker; it has no GitHub token, Durable Object storage, or independent report logic. A second `workers.dev` Worker alias is retained only as an unused fallback.

## Required configuration

Deploy this Worker under the name zapret-tv-diagnostics, then configure these
Worker secrets. Never put either value in the APK or in Git:

- GITHUB_TOKEN: a fine-grained GitHub token with access to only
  slauka888/zapret-diagnoz, repository permission Contents: Read and write,
  and an expiration date. This is not the ChatGPT GitHub connection token.
- RATE_LIMIT_HMAC_SECRET: independent random secret (at least 32 random bytes) used to HMAC the source IP for temporary rate-limit buckets. Raw IP addresses are never stored.

A one-time pairing challenge is stored as a salted PBKDF2-HMAC-SHA256 hash in the
private diagnostics repository at .control/active-pairing.json. The numeric code
itself is never committed. The Worker reads this small file through its
repository-scoped GitHub token, validates a 12-digit code, and atomically
consumes it in Durable Object storage.

Example commands from this directory after wrangler login:

    npx wrangler deploy
    npx wrangler secret put GITHUB_TOKEN
    npx wrangler secret put RATE_LIMIT_HMAC_SECRET

Generate a pairing file and one-time code with:

    python3 create_pairing_config.py --output active-pairing.json --ttl-minutes 60

Commit only the generated JSON file to slauka888/zapret-diagnoz at
.control/active-pairing.json on branch main. Give the 12-digit code to the TV
owner over a separate private channel; never commit, log, or include the code
in the file. The code is consumed atomically on first successful pairing.
Failed attempts are limited to five per source IP and 20 attempts globally per
15 minutes. IP values are stored only as an HMAC fingerprint keyed by a Worker
secret. Additional devices require a new pairing file and a new code; used
codes cannot be reused.

## Protocol

- GET /health: non-sensitive health response.
- POST /v1/pair: one-time code + P-256 public key. The Worker stores the public
  key and consumes the code. The Android private key remains in Android Keystore.
- POST /v1/upload: raw JSON report, signed using ECDSA P-256. The signature
  covers the Unix timestamp, random nonce and SHA-256 body digest.

The Durable Object atomically enforces one-time code use, replay protection and
a per-device limit of five uploads per hour. Reports are limited to 64 KiB,
validated as com.zapret.tv.debug, sanitized again server-side, and committed
under reports/YYYY/MM/DD/ in the private diagnostics repository.

No CORS wildcard is enabled because the client is a native Android application.
No telemetry or unattended upload exists. The user must press the diagnostics
button explicitly.

## Revocation and rotation

Revoke an individual device by deleting its device:<device-id> record from the
Durable Object storage in the Cloudflare dashboard. To add another device,
provision a fresh 12-digit code and a future expiry. Rotate GITHUB_TOKEN when
it expires or is revoked. Never place secrets in issues, logs or this repository.


## Alternate ingress

The alternate ingress is deployed from `wrangler-alt.toml` and `alt-ingress.js`. It must remain a simple request forwarder using the `ORIGIN` service binding to `zapret-tv-diagnostics`. It shares the primary Worker's Durable Object, GitHub secret, and rate-limit secret through an internal service invocation; do not copy secrets or create a second registry.

This alternate hostname can help when filtering targets only the original Worker hostname. It still uses the account's `workers.dev` domain; if the entire `workers.dev` domain or Cloudflare edge is blocked, a custom domain on a connected Cloudflare zone will be required. The current account has no connected DNS zones.


## Pages ingress deployment

- Pages project: `zapret-tv-diagnostics-edge`, production hostname `zapret-tv-diagnostics-edge.pages.dev`.
- Production Service Binding: `ORIGIN` -> `zapret-tv-diagnostics` (production).
- Advanced-mode `_worker.js` source is kept in `pages-ingress.js`; `pages-routes.json` sends all request paths through that function. Deploy direct uploads with `manifest: {}` and these two files. The project has no Git repository connection, static assets, or secrets.
- This uses the separate `pages.dev` suffix. Pairing, device keys, quotas, rate limiting and report storage remain in the primary Worker and existing Durable Object/private repository.
- The Cloudflare Pages API reported the production deployment stage as successful. User-network reachability has not yet been physically verified.
