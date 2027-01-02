import test from "node:test";
import assert from "node:assert/strict";
import alternateIngress from "./alt-ingress.js";
import pagesIngress from "./pages-ingress.js";
import {
  DiagnosticsRegistry,
  derivePairingCodeHash,
  isValidDiagnosticReport,
  sanitizeDiagnosticReport
} from "./worker.js";

class MemoryStorage {
  constructor() { this.values = new Map(); }
  async get(key) { return this.values.get(key); }
  async put(key, value) { this.values.set(key, structuredClone(value)); }
  async delete(key) { return this.values.delete(key); }
  async transaction(callback) { return callback(); }
}
const makeRegistry = env => new DiagnosticsRegistry({ storage: new MemoryStorage() }, env);
const validReport = () => ({
  schema: "zapret-tv-diagnostics/v1",
  app: { version: "1.1.0-dev.1", versionCode: 100001, package: "com.zapret.tv.debug" },
  device: { manufacturer: "Test", model: "TV", android: "9", api: 28, abi: "armeabi-v7a" },
  network: "wifi",
  state: { vpn: "RUNNING", ipv6: false, selectedStrategy: "flowseal", selectedArgs: "--secret=example" },
  events: [{ event: "probe_1", status: "failed", ssid: "private", ipAddress: "192.0.2.1" }]
});
const b64url = bytes => Buffer.from(bytes).toString("base64url");
const hex = bytes => Buffer.from(bytes).toString("hex");
const PAIRING_SECRET = "unit-test-rate-limit-secret-which-is-long-enough";

async function makePairingConfig(code, expiresAt = Math.floor(Date.now() / 1000) + 3600, iterations = 50000) {
  const salt = b64url(crypto.getRandomValues(new Uint8Array(16)));
  const hash = await derivePairingCodeHash(code, salt, iterations);
  return {
    schema: "zapret-diagnostics-pairing/v1",
    salt,
    hash,
    iterations,
    expiresAt
  };
}
function pairingFileResponse(config) {
  const packed = Buffer.from(JSON.stringify(config), "utf8").toString("base64");
  const content = packed.match(/.{1,60}/g).join("\n");
  return new Response(JSON.stringify({
    sha: "pairing-config-blob-sha",
    encoding: "base64",
    content
  }), { status: 200, headers: { "content-type": "application/json" } });
}
function pairEnvironment() {
  return {
    GITHUB_TOKEN: "unit-test-token",
    RATE_LIMIT_HMAC_SECRET: PAIRING_SECRET
  };
}
function makePairRequest(code, publicKey, ip = "test-ip") {
  return new Request("https://registry/v1/pair", {
    method: "POST",
    headers: { "content-type": "application/json", "X-Client-IP-Hash": ip },
    body: JSON.stringify({ code, publicKey })
  });
}
async function makeDeviceKey() {
  const pair = await crypto.subtle.generateKey(
    { name: "ECDSA", namedCurve: "P-256" }, true, ["sign", "verify"]
  );
  return { pair, publicKey: b64url(await crypto.subtle.exportKey("spki", pair.publicKey)) };
}

test("accepts only Developer diagnostic reports", () => {
  assert.equal(isValidDiagnosticReport(validReport()), true);
  const stable = validReport();
  stable.app.package = "com.zapret.tv";
  assert.equal(isValidDiagnosticReport(stable), false);
});

test("sanitizes fields that could expose identifiers or strategy arguments", () => {
  const clean = sanitizeDiagnosticReport(validReport());
  assert.equal(clean.state.selectedStrategy, "flowseal");
  assert.equal("selectedArgs" in clean.state, false);
  assert.equal("ssid" in clean.events[0], false);
  assert.equal("ipAddress" in clean.events[0], false);
  assert.equal(clean.uploadChannel, "developer");
  assert.equal(typeof clean.uploadedAt, "string");
});

test("rejects malformed or non-object reports", () => {
  assert.throws(() => sanitizeDiagnosticReport(null));
  assert.throws(() => sanitizeDiagnosticReport({ schema: "other" }));
});

test("pairs from a salted GitHub config, consumes the code once and permits same-device retry", async () => {
  const code = "123456789012";
  const config = await makePairingConfig(code);
  const registry = makeRegistry(pairEnvironment());
  const { publicKey } = await makeDeviceKey();
  const originalFetch = globalThis.fetch;
  let reads = 0;
  globalThis.fetch = async (url, init = {}) => {
    assert.match(String(url), /zapret-diagnoz\/contents\/\.control\/active-pairing\.json/);
    assert.equal(init.method, "GET");
    reads++;
    return pairingFileResponse(config);
  };
  try {
    const first = await registry.fetch(makePairRequest(code, publicKey));
    const firstBody = await first.json();
    assert.equal(first.status, 200);
    assert.equal(firstBody.ok, true);

    const retry = await registry.fetch(makePairRequest(code, publicKey));
    assert.equal(retry.status, 200);
    assert.equal((await retry.json()).deviceId, firstBody.deviceId);
    assert.equal(reads, 1, "idempotent retry must not reread or consume another attempt");

    const other = await makeDeviceKey();
    const reused = await registry.fetch(makePairRequest(code, other.publicKey));
    assert.equal(reused.status, 409);
    assert.equal((await reused.json()).error, "pairing_code_used");
  } finally {
    globalThis.fetch = originalFetch;
  }
});

test("rejects expired and incorrect pairing codes", async () => {
  const expiredConfig = await makePairingConfig("123456789012", Math.floor(Date.now() / 1000) - 1);
  const originalFetch = globalThis.fetch;
  globalThis.fetch = async () => pairingFileResponse(expiredConfig);
  try {
    const expiredRegistry = makeRegistry(pairEnvironment());
    const { publicKey } = await makeDeviceKey();
    const expired = await expiredRegistry.fetch(makePairRequest("123456789012", publicKey));
    assert.equal(expired.status, 410);
    assert.equal((await expired.json()).error, "pairing_code_invalid");

    const activeConfig = await makePairingConfig("123456789012");
    globalThis.fetch = async () => pairingFileResponse(activeConfig);
    const wrongRegistry = makeRegistry(pairEnvironment());
    const wrongKey = await makeDeviceKey();
    const wrong = await wrongRegistry.fetch(makePairRequest("000000000000", wrongKey.publicKey));
    assert.equal(wrong.status, 401);
    assert.equal((await wrong.json()).error, "pairing_code_invalid");
  } finally {
    globalThis.fetch = originalFetch;
  }
});

test("reports pairing not configured when the private control file is unavailable", async () => {
  const originalFetch = globalThis.fetch;
  globalThis.fetch = async () => new Response("not found", { status: 404 });
  try {
    const registry = makeRegistry(pairEnvironment());
    const { publicKey } = await makeDeviceKey();
    const response = await registry.fetch(makePairRequest("123456789012", publicKey));
    assert.equal(response.status, 503);
    assert.equal((await response.json()).error, "pairing_not_configured");
  } finally {
    globalThis.fetch = originalFetch;
  }
});

test("rejects repeated upload signatures and applies a per-device hourly quota", async () => {
  const code = "123456789012";
  const config = await makePairingConfig(code);
  const { pair, publicKey } = await makeDeviceKey();
  const registry = makeRegistry(pairEnvironment());
  const originalFetch = globalThis.fetch;
  let githubWrites = 0;
  globalThis.fetch = async (url, init = {}) => {
    if (String(url).includes("/contents/.control/active-pairing.json")) {
      return pairingFileResponse(config);
    }
    if (init.method === "PUT" && String(url).includes("/contents/reports/")) {
      githubWrites++;
      return new Response(JSON.stringify({
        content: { html_url: "https://github.com/slauka888/zapret-diagnoz/blob/main/reports/test.json" },
        commit: { sha: "test-commit" }
      }), { status: 201, headers: { "content-type": "application/json" } });
    }
    return new Response("unexpected mock request", { status: 500 });
  };

  try {
    const pairing = await registry.fetch(makePairRequest(code, publicKey));
    const paired = await pairing.json();
    assert.equal(pairing.status, 200);

    const makeUpload = async nonceBytes => {
      const body = JSON.stringify(validReport());
      const bodyBytes = new TextEncoder().encode(body);
      const digest = hex(await crypto.subtle.digest("SHA-256", bodyBytes));
      const timestamp = String(Math.floor(Date.now() / 1000));
      const nonce = b64url(nonceBytes);
      const canonical = "zapret-diagnostics-v1\n" + timestamp + "\n" + nonce + "\n" + digest;
      const signature = b64url(await crypto.subtle.sign(
        { name: "ECDSA", hash: "SHA-256" },
        pair.privateKey,
        new TextEncoder().encode(canonical)
      ));
      return new Request("https://registry/v1/upload", {
        method: "POST",
        headers: {
          "content-type": "application/json",
          "X-Zapret-Device": paired.deviceId,
          "X-Zapret-Timestamp": timestamp,
          "X-Zapret-Nonce": nonce,
          "X-Zapret-Signature": signature
        },
        body
      });
    };

    const firstNonce = crypto.getRandomValues(new Uint8Array(16));
    const first = await registry.fetch(await makeUpload(firstNonce));
    assert.equal(first.status, 200);
    const firstBody = await first.json();
    assert.equal(firstBody.ok, true);
    assert.match(firstBody.url, /^https:\/\/github\.com\/slauka888\/zapret-diagnoz\//);

    const replay = await registry.fetch(await makeUpload(firstNonce));
    assert.equal(replay.status, 409);
    assert.equal((await replay.json()).error, "replay_detected");

    for (let i = 1; i < 5; i++) {
      const response = await registry.fetch(await makeUpload(crypto.getRandomValues(new Uint8Array(16))));
      assert.equal(response.status, 200);
    }
    const overQuota = await registry.fetch(await makeUpload(crypto.getRandomValues(new Uint8Array(16))));
    assert.equal(overQuota.status, 429);
    assert.equal((await overQuota.json()).error, "upload_rate_limited");
    assert.equal(githubWrites, 5);
  } finally {
    globalThis.fetch = originalFetch;
  }
});

test("limits distributed pairing attempts with a global window before expensive hash checks", async () => {
  const config = await makePairingConfig("123456789012");
  const registry = makeRegistry(pairEnvironment());
  const { publicKey } = await makeDeviceKey();
  const originalFetch = globalThis.fetch;
  let githubReads = 0;
  globalThis.fetch = async () => {
    githubReads++;
    return pairingFileResponse(config);
  };
  try {
    for (let i = 0; i < 20; i++) {
      const response = await registry.fetch(makePairRequest("000000000000", publicKey, "source-" + i));
      assert.equal(response.status, 401);
    }
    const blocked = await registry.fetch(makePairRequest("123456789012", publicKey, "another-source"));
    assert.equal(blocked.status, 429);
    assert.equal((await blocked.json()).error, "pairing_rate_limited");
    assert.equal(githubReads, 20);
  } finally {
    globalThis.fetch = originalFetch;
  }
});

test("rejects oversized request bodies even when Content-Length is absent", async () => {
  const registry = makeRegistry(pairEnvironment());
  const oversizedPair = await registry.fetch(new Request("https://registry/v1/pair", {
    method: "POST",
    headers: { "content-type": "application/json", "X-Client-IP-Hash": "test-ip" },
    body: JSON.stringify({ code: "123456789012", publicKey: "A".repeat(5000) })
  }));
  assert.equal(oversizedPair.status, 413);

  const oversizedReport = await registry.fetch(new Request("https://registry/v1/upload", {
    method: "POST",
    headers: { "content-type": "application/json" },
    body: "x".repeat(64 * 1024 + 1)
  }));
  assert.equal(oversizedReport.status, 413);
});

test("truncates deeply nested values and strips prototype-mutating keys", () => {
  const source = validReport();
  let nested = { retained: "safe" };
  for (let i = 0; i < 20; i++) nested = { child: nested };
  source.deep = nested;
  source.state.constructor = { polluted: true };
  source.state.__proto__ = { injected: true };
  const clean = sanitizeDiagnosticReport(source);
  let cursor = clean.deep;
  let depth = 0;
  while (cursor && cursor.child) {
    cursor = cursor.child;
    depth++;
    assert.ok(depth <= 11, "sanitized nesting must stop at 12 levels");
  }
  assert.equal(cursor.child, undefined);
  assert.equal("constructor" in clean.state, false);
  assert.doesNotThrow(() => JSON.stringify(clean));
  assert.equal(Object.getPrototypeOf(clean.state), null);
});

test("reports safe pairing health without exposing credentials or the code", async () => {
  const config = await makePairingConfig("123456789012");
  const originalFetch = globalThis.fetch;
  try {
    const missingToken = makeRegistry({ RATE_LIMIT_HMAC_SECRET: PAIRING_SECRET });
    let response = await missingToken.fetch(new Request("https://registry/health/pairing"));
    assert.equal((await response.json()).pairing, "github_token_missing");

    const missingRateSecret = makeRegistry({ GITHUB_TOKEN: "unit-test-token" });
    response = await missingRateSecret.fetch(new Request("https://registry/health/pairing"));
    assert.equal((await response.json()).pairing, "rate_limit_secret_missing");

    globalThis.fetch = async () => new Response("forbidden", { status: 403 });
    const forbidden = makeRegistry(pairEnvironment());
    response = await forbidden.fetch(new Request("https://registry/health/pairing"));
    assert.equal(response.status, 503);
    assert.equal((await response.json()).pairing, "github_http_403");

    globalThis.fetch = async () => pairingFileResponse(config);
    const ready = makeRegistry(pairEnvironment());
    response = await ready.fetch(new Request("https://registry/health/pairing"));
    const body = await response.json();
    assert.equal(response.status, 200);
    assert.equal(body.pairing, "ready");
    assert.equal("hash" in body, false);
    assert.equal("salt" in body, false);
  } finally {
    globalThis.fetch = originalFetch;
  }
});


test("alternate ingress forwards requests to the primary Worker service binding", async () => {
  const incoming = new Request("https://alternate.example/v1/upload", {
    method: "POST",
    headers: { "content-type": "application/json" },
    body: JSON.stringify({ marker: "forwarded" })
  });
  let forwarded;
  const origin = {
    async fetch(request) {
      forwarded = request;
      return new Response(JSON.stringify({ ok: true }), {
        status: 200,
        headers: { "content-type": "application/json" }
      });
    }
  };

  const response = await alternateIngress.fetch(incoming, { ORIGIN: origin });
  assert.equal(response.status, 200);
  assert.equal(forwarded.method, "POST");
  assert.equal(new URL(forwarded.url).pathname, "/v1/upload");
  assert.deepEqual(await forwarded.json(), { marker: "forwarded" });
});


test("Pages ingress forwards requests through its service binding", async () => {
  const incoming = new Request("https://pages.example/v1/pair", {
    method: "POST",
    headers: { "content-type": "application/json" },
    body: JSON.stringify({ code: "000000000000", publicKey: "test-key" })
  });
  let forwarded;
  const origin = {
    async fetch(request) {
      forwarded = request;
      return new Response(JSON.stringify({ ok: true }), {
        status: 200,
        headers: { "content-type": "application/json" }
      });
    }
  };
  const response = await pagesIngress.fetch(incoming, { ORIGIN: origin });
  assert.equal(response.status, 200);
  assert.equal(forwarded.method, "POST");
  assert.equal(new URL(forwarded.url).pathname, "/v1/pair");
  assert.deepEqual(await forwarded.json(), { code: "000000000000", publicKey: "test-key" });
});
