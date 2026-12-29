# Zapret TV diagnostics Worker

This Worker is the only network entry point used by the Developer APK. It writes
reports only to the private repository slauka888/zapret-diagnoz and has no access
to the Zapret TV source repository.

## Required configuration

Deploy this Worker under the name zapret-tv-diagnostics, then configure these
Worker secrets. Never put either value in the APK or in Git:

- GITHUB_TOKEN: a fine-grained GitHub token with access to only
  slauka888/zapret-diagnoz, repository permission Contents: Read and write,
  and an expiration date. This is not the ChatGPT GitHub connection token.
- PAIRING_CODE: one randomly generated 12-digit, single-use pairing code.
- RATE_LIMIT_HMAC_SECRET: independent random secret (at least 32 random bytes) used to HMAC the source IP for temporary rate-limit buckets. Raw IP addresses are never stored.
- PAIRING_CODE_EXPIRES_AT: Unix timestamp (seconds) after which the pairing
  code is rejected. Set it to a short window, such as 30–60 minutes.

Example commands from this directory after wrangler login:

    npx wrangler deploy
    npx wrangler secret put GITHUB_TOKEN
    npx wrangler secret put PAIRING_CODE
    npx wrangler secret put RATE_LIMIT_HMAC_SECRET
    npx wrangler secret put PAIRING_CODE_EXPIRES_AT

Set the pairing-code secret and expiry before making the code available to the
TV. The code is consumed atomically on first successful pairing. Failed attempts
are limited to five per source IP and 20 attempts globally per 15 minutes. IP values are stored only as an HMAC fingerprint keyed by a Worker secret. Additional devices require a
new code; rotate PAIRING_CODE and update the expiry. Used codes cannot be reused.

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
