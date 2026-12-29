import test from "node:test";
import assert from "node:assert/strict";
import { DiagnosticsRegistry, isValidDiagnosticReport, sanitizeDiagnosticReport } from "./worker.js";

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

test("pairing consumes the code once and permits an idempotent retry for the same device key", async () => {
  const code = "123456789012";
  const registry = makeRegistry({
    PAIRING_CODE: code,
    PAIRING_CODE_EXPIRES_AT: String(Math.floor(Date.now() / 1000) + 3600)
  });
  const pair = await crypto.subtle.generateKey(
    { name: "ECDSA", namedCurve: "P-256" }, true, ["sign", "verify"]
  );
  const publicKey = b64url(await crypto.subtle.exportKey("spki", pair.publicKey));
  const makeRequest = body => new Request("https://registry/v1/pair", {
    method: "POST",
    headers: { "content-type": "application/json", "X-Client-IP-Hash": "test-ip" },
    body: JSON.stringify(body)
  });

  const first = await registry.fetch(makeRequest({ code, publicKey }));
  const firstBody = await first.json();
  assert.equal(first.status, 200);
  assert.equal(firstBody.ok, true);

  const retry = await registry.fetch(makeRequest({ code, publicKey }));
  assert.equal(retry.status, 200);
  assert.equal((await retry.json()).deviceId, firstBody.deviceId);

  const otherPair = await crypto.subtle.generateKey(
    { name: "ECDSA", namedCurve: "P-256" }, true, ["sign", "verify"]
  );
  const otherKey = b64url(await crypto.subtle.exportKey("spki", otherPair.publicKey));
  const reused = await registry.fetch(makeRequest({ code, publicKey: otherKey }));
  assert.equal(reused.status, 409);
  assert.equal((await reused.json()).error, "pairing_code_used");
});

test("rejects repeated upload signatures and applies a per-device hourly quota", async () => {
  const code = "123456789012";
  const pair = await crypto.subtle.generateKey(
    { name: "ECDSA", namedCurve: "P-256" }, true, ["sign", "verify"]
  );
  const publicKey = b64url(await crypto.subtle.exportKey("spki", pair.publicKey));
  const registry = makeRegistry({
    PAIRING_CODE: code,
    PAIRING_CODE_EXPIRES_AT: String(Math.floor(Date.now() / 1000) + 3600),
    GITHUB_TOKEN: "unit-test-token"
  });
  const pairing = await registry.fetch(new Request("https://registry/v1/pair", {
    method: "POST",
    headers: { "content-type": "application/json", "X-Client-IP-Hash": "test-ip" },
    body: JSON.stringify({ code, publicKey })
  }));
  const paired = await pairing.json();
  assert.equal(pairing.status, 200);

  const originalFetch = globalThis.fetch;
  let githubWrites = 0;
  globalThis.fetch = async () => {
    githubWrites++;
    return new Response(JSON.stringify({
      content: { html_url: "https://github.com/slauka888/zapret-diagnoz/blob/main/reports/test.json" },
      commit: { sha: "test-commit" }
    }), { status: 201, headers: { "content-type": "application/json" } });
  };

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

  try {
    const firstNonce = crypto.getRandomValues(new Uint8Array(16));
    const firstRequest = await makeUpload(firstNonce);
    const first = await registry.fetch(firstRequest);
    assert.equal(first.status, 200);
    assert.equal((await first.json()).ok, true);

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

test("limits distributed pairing attempts with a global window", async () => {
  const code = "123456789012";
  const registry = makeRegistry({
    PAIRING_CODE: code,
    PAIRING_CODE_EXPIRES_AT: String(Math.floor(Date.now() / 1000) + 3600)
  });
  const pair = await crypto.subtle.generateKey(
    { name: "ECDSA", namedCurve: "P-256" }, true, ["sign", "verify"]
  );
  const publicKey = b64url(await crypto.subtle.exportKey("spki", pair.publicKey));
  for (let i = 0; i < 20; i++) {
    const response = await registry.fetch(new Request("https://registry/v1/pair", {
      method: "POST",
      headers: {
        "content-type": "application/json",
        "X-Client-IP-Hash": "source-" + i
      },
      body: JSON.stringify({ code: "000000000000", publicKey })
    }));
    assert.equal(response.status, 401);
  }
  const blocked = await registry.fetch(new Request("https://registry/v1/pair", {
    method: "POST",
    headers: { "content-type": "application/json", "X-Client-IP-Hash": "another-source" },
    body: JSON.stringify({ code, publicKey })
  }));
  assert.equal(blocked.status, 429);
  assert.equal((await blocked.json()).error, "pairing_rate_limited");
});

test("rejects oversized request bodies even when Content-Length is absent", async () => {
  const registry = makeRegistry({
    GITHUB_TOKEN: "unit-test-token"
  });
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
