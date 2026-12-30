const MAX_REPORT_BYTES = 64 * 1024;
const PAIR_WINDOW_MS = 15 * 60 * 1000;
const MAX_PAIR_ATTEMPTS = 5;
const UPLOAD_WINDOW_MS = 60 * 60 * 1000;
const MAX_UPLOADS_PER_WINDOW = 5;
const MAX_CLOCK_SKEW_SECONDS = 5 * 60;

const SENSITIVE_KEYS = new Set([
  "ip", "ipaddress", "localip", "publicip", "mac", "macaddress",
  "bssid", "ssid", "serial", "serialnumber", "hostname", "host",
  "url", "uri", "authorization", "cookie", "token", "password",
  "secret", "selectedargs", "args", "packet", "payload", "headers",
  "requestbody", "networkid", "deviceid"
]);

function jsonResponse(data, status = 200) {
  return new Response(JSON.stringify(data), {
    status,
    headers: { "content-type": "application/json; charset=utf-8", "cache-control": "no-store" }
  });
}

function hex(bytes) {
  return Array.from(bytes, byte => byte.toString(16).padStart(2, "0")).join("");
}

async function sha256Hex(value) {
  const bytes = value instanceof Uint8Array ? value : new TextEncoder().encode(String(value));
  return hex(new Uint8Array(await crypto.subtle.digest("SHA-256", bytes)));
}

async function keyedHashHex(value, secret) {
  const key = await crypto.subtle.importKey(
    "raw",
    new TextEncoder().encode(secret),
    { name: "HMAC", hash: "SHA-256" },
    false,
    ["sign"]
  );
  return hex(new Uint8Array(await crypto.subtle.sign(
    "HMAC", key, new TextEncoder().encode(value)
  )));
}

function fromBase64Url(value) {
  if (!/^[A-Za-z0-9_-]+$/.test(value)) throw new Error("invalid base64url");
  const padded = value.replace(/-/g, "+").replace(/_/g, "/") + "=".repeat((4 - value.length % 4) % 4);
  const raw = atob(padded);
  return Uint8Array.from(raw, char => char.charCodeAt(0));
}

function toBase64(bytes) {
  let binary = "";
  for (let offset = 0; offset < bytes.length; offset += 0x8000) {
    binary += String.fromCharCode(...bytes.subarray(offset, offset + 0x8000));
  }
  return btoa(binary);
}

async function readLimited(request, maxBytes) {
  const reader = request.body && request.body.getReader();
  if (!reader) return new Uint8Array();
  const chunks = [];
  let total = 0;
  while (true) {
    const part = await reader.read();
    if (part.done) break;
    total += part.value.byteLength;
    if (total > maxBytes) {
      try { await reader.cancel(); } catch (_) {}
      return null;
    }
    chunks.push(part.value);
  }
  const result = new Uint8Array(total);
  let offset = 0;
  for (const chunk of chunks) {
    result.set(chunk, offset);
    offset += chunk.byteLength;
  }
  return result;
}

function constantTimeEqual(left, right) {
  if (typeof left !== "string" || typeof right !== "string" || left.length !== right.length) return false;
  let diff = 0;
  for (let i = 0; i < left.length; i++) diff |= left.charCodeAt(i) ^ right.charCodeAt(i);
  return diff === 0;
}

function cleanValue(value, key = "", depth = 0) {
  if (depth > 12) return undefined;
  const normalized = key.replace(/[^a-z0-9]/gi, "").toLowerCase();
  if (SENSITIVE_KEYS.has(normalized) ||
      normalized === "__proto__" || normalized === "prototype" || normalized === "constructor") return undefined;
  if (value === null || typeof value === "boolean") return value;
  if (typeof value === "number") return Number.isFinite(value) ? value : undefined;
  if (typeof value === "string") return value.slice(0, 512);
  if (Array.isArray(value)) {
    return value.slice(0, 100).map(item => cleanValue(item, "", depth + 1)).filter(item => item !== undefined);
  }
  if (typeof value === "object") {
    const result = Object.create(null);
    for (const [childKey, childValue] of Object.entries(value).slice(0, 100)) {
      const cleaned = cleanValue(childValue, childKey, depth + 1);
      if (cleaned !== undefined) result[childKey] = cleaned;
    }
    return result;
  }
  return undefined;
}


function fromBase64(value) {
  if (typeof value !== "string") throw new Error("invalid base64");
  const compact = value.replace(/\s/g, "");
  if (!/^[A-Za-z0-9+/]*={0,2}$/.test(compact)) throw new Error("invalid base64");
  const raw = atob(compact);
  return Uint8Array.from(raw, char => char.charCodeAt(0));
}

const PAIRING_MIN_ITERATIONS = 50000;
const PAIRING_MAX_ITERATIONS = 300000;

export async function derivePairingCodeHash(code, saltText, iterations) {
  if (!/^[0-9]{12}$/.test(code)) throw new Error("invalid pairing code");
  if (!Number.isInteger(iterations) ||
      iterations < PAIRING_MIN_ITERATIONS ||
      iterations > PAIRING_MAX_ITERATIONS) {
    throw new Error("invalid pairing iterations");
  }
  const salt = fromBase64Url(saltText);
  if (salt.length < 16 || salt.length > 32) throw new Error("invalid pairing salt");
  const material = await crypto.subtle.importKey(
    "raw", new TextEncoder().encode(code), "PBKDF2", false, ["deriveBits"]
  );
  const digest = await crypto.subtle.deriveBits({
    name: "PBKDF2",
    hash: "SHA-256",
    salt,
    iterations
  }, material, 256);
  return hex(new Uint8Array(digest));
}

export function isValidDiagnosticReport(report) {
  return !!report &&
    typeof report === "object" &&
    report.schema === "zapret-tv-diagnostics/v1" &&
    report.app &&
    report.app.package === "com.zapret.tv.debug" &&
    typeof report.app.version === "string" &&
    report.app.version.length > 0 &&
    report.app.version.length <= 80;
}

export function sanitizeDiagnosticReport(report) {
  if (!isValidDiagnosticReport(report)) throw new Error("invalid diagnostic report");
  const clean = cleanValue(report);
  if (!clean || !clean.app || clean.app.package !== "com.zapret.tv.debug") {
    throw new Error("invalid diagnostic report");
  }
  clean.uploadedAt = new Date().toISOString();
  clean.uploadChannel = "developer";
  return clean;
}

export class DiagnosticsRegistry {
  constructor(ctx, env) {
    this.ctx = ctx;
    this.env = env;
  }

  async fetch(request) {
    const url = new URL(request.url);
    if (request.method === "GET" && url.pathname === "/health/pairing") return this.pairingHealth();
    if (request.method !== "POST") return jsonResponse({ ok: false, error: "method_not_allowed" }, 405);
    if (url.pathname === "/v1/pair") return this.pair(request);
    if (url.pathname === "/v1/upload") return this.upload(request);
    return jsonResponse({ ok: false, error: "not_found" }, 404);
  }

  async loadPairingConfigStatus() {
    if (!this.env.GITHUB_TOKEN) return { config: null, status: "github_token_missing" };
    let response;
    try {
      response = await fetch(
        "https://api.github.com/repos/slauka888/zapret-diagnoz/contents/.control/active-pairing.json?ref=main",
        {
          method: "GET",
          headers: {
            "authorization": "Bearer " + this.env.GITHUB_TOKEN,
            "accept": "application/vnd.github+json",
            "user-agent": "Zapret-TV-Diagnostics-Worker",
            "x-github-api-version": "2022-11-28",
            "cache-control": "no-cache"
          }
        }
      );
    } catch (_) {
      return { config: null, status: "github_unreachable" };
    }
    if (!response.ok) return { config: null, status: "github_http_" + response.status };
    try {
      const file = await response.json();
      if (!file || file.encoding !== "base64" || typeof file.content !== "string") {
        return { config: null, status: "invalid_pairing_file" };
      }
      const config = JSON.parse(new TextDecoder().decode(fromBase64(file.content)));
      if (config.schema !== "zapret-diagnostics-pairing/v1" ||
          !/^[a-f0-9]{64}$/.test(config.hash || "") ||
          typeof config.salt !== "string" ||
          !Number.isInteger(config.expiresAt) ||
          !Number.isInteger(config.iterations) ||
          config.iterations < PAIRING_MIN_ITERATIONS ||
          config.iterations > PAIRING_MAX_ITERATIONS) {
        return { config: null, status: "invalid_pairing_file" };
      }
      const salt = fromBase64Url(config.salt);
      if (salt.length < 16 || salt.length > 32) {
        return { config: null, status: "invalid_pairing_file" };
      }
      return { config, status: "ready" };
    } catch (_) {
      return { config: null, status: "invalid_pairing_file" };
    }
  }

  async loadPairingConfig() {
    return (await this.loadPairingConfigStatus()).config;
  }

  async pairingHealth() {
    if (!this.env.RATE_LIMIT_HMAC_SECRET) {
      return jsonResponse({ ok: false, pairing: "rate_limit_secret_missing" }, 503);
    }
    const loaded = await this.loadPairingConfigStatus();
    if (!loaded.config) return jsonResponse({ ok: false, pairing: loaded.status }, 503);
    if (Math.floor(Date.now() / 1000) > loaded.config.expiresAt) {
      return jsonResponse({ ok: false, pairing: "expired" }, 503);
    }
    return jsonResponse({ ok: true, pairing: "ready", expiresAt: loaded.config.expiresAt });
  }

  async pair(request) {
    const ipHash = request.headers.get("X-Client-IP-Hash") || "unknown";
    const declaredLength = Number(request.headers.get("content-length") || "0");
    if (declaredLength > 4096) return jsonResponse({ ok: false, error: "request_too_large" }, 413);

    let pairBytes;
    try {
      pairBytes = await readLimited(request, 4096);
    } catch (_) {
      return jsonResponse({ ok: false, error: "invalid_json" }, 400);
    }
    if (pairBytes === null) return jsonResponse({ ok: false, error: "request_too_large" }, 413);
    let input;
    try {
      input = JSON.parse(new TextDecoder().decode(pairBytes));
    } catch (_) {
      return jsonResponse({ ok: false, error: "invalid_json" }, 400);
    }
    const code = typeof input.code === "string" ? input.code : "";
    const publicKeyText = typeof input.publicKey === "string" ? input.publicKey : "";
    if (!/^[0-9]{12}$/.test(code) || publicKeyText.length > 512) {
      return jsonResponse({ ok: false, error: "invalid_pairing_request" }, 400);
    }

    let publicKeyBytes;
    try {
      publicKeyBytes = fromBase64Url(publicKeyText);
      await crypto.subtle.importKey(
        "spki", publicKeyBytes, { name: "ECDSA", namedCurve: "P-256" }, false, ["verify"]
      );
    } catch (_) {
      return jsonResponse({ ok: false, error: "invalid_device_key" }, 400);
    }
    const deviceId = await sha256Hex(publicKeyBytes);
    const deviceKey = "device:" + deviceId;
    const attemptKey = "pair-attempts:" + ipHash;
    const now = Date.now();

    // Apply rate limits before making an authenticated GitHub read.
    const attemptGate = await this.ctx.storage.transaction(async () => {
      const existing = await this.ctx.storage.get(deviceKey);
      if (existing) {
        if (existing.publicKey === publicKeyText) {
          return { ok: true, alreadyPaired: true, body: { ok: true, deviceId } };
        }
        return { ok: false, status: 409, body: { ok: false, error: "device_conflict" } };
      }

      const globalAttemptKey = "pair-attempts:global";
      const globalAttempts = (await this.ctx.storage.get(globalAttemptKey) || [])
        .filter(at => now - at < PAIR_WINDOW_MS);
      if (globalAttempts.length >= 20) {
        return { ok: false, status: 429, body: { ok: false, error: "pairing_rate_limited" } };
      }
      globalAttempts.push(now);
      await this.ctx.storage.put(globalAttemptKey, globalAttempts);

      const attempts = (await this.ctx.storage.get(attemptKey) || [])
        .filter(at => now - at < PAIR_WINDOW_MS);
      if (attempts.length >= MAX_PAIR_ATTEMPTS) {
        return { ok: false, status: 429, body: { ok: false, error: "pairing_rate_limited" } };
      }
      attempts.push(now);
      await this.ctx.storage.put(attemptKey, attempts);
      return { ok: true, alreadyPaired: false };
    });
    if (attemptGate.alreadyPaired) return jsonResponse(attemptGate.body, 200);
    if (!attemptGate.ok) return jsonResponse(attemptGate.body, attemptGate.status);

    if (!this.env.GITHUB_TOKEN || !this.env.RATE_LIMIT_HMAC_SECRET) {
      console.error("pairing_config_blocked", {
        githubTokenPresent: Boolean(this.env.GITHUB_TOKEN),
        rateLimitSecretPresent: Boolean(this.env.RATE_LIMIT_HMAC_SECRET)
      });
      return jsonResponse({ ok: false, error: "pairing_not_configured" }, 503);
    }
    const configStatus = await this.loadPairingConfigStatus();
    if (!configStatus.config) {
      console.error("pairing_config_load_failed", { reason: configStatus.status });
      return jsonResponse({ ok: false, error: "pairing_not_configured" }, 503);
    }
    const config = configStatus.config;
    const nowSeconds = Math.floor(now / 1000);
    if (nowSeconds > config.expiresAt) {
      return jsonResponse({ ok: false, error: "pairing_code_invalid" }, 410);
    }

    let submittedHash;
    try {
      submittedHash = await derivePairingCodeHash(code, config.salt, config.iterations);
    } catch (error) {
      console.error("pairing_hash_derivation_failed", {
        errorName: error && typeof error.name === "string" ? error.name : "Error"
      });
      return jsonResponse({ ok: false, error: "pairing_not_configured" }, 503);
    }
    if (!constantTimeEqual(submittedHash, config.hash)) {
      return jsonResponse({ ok: false, error: "pairing_code_invalid" }, 401);
    }

    const outcome = await this.ctx.storage.transaction(async () => {
      const existing = await this.ctx.storage.get(deviceKey);
      if (existing) {
        if (existing.publicKey === publicKeyText) {
          return { status: 200, body: { ok: true, deviceId } };
        }
        return { status: 409, body: { ok: false, error: "device_conflict" } };
      }
      if (await this.ctx.storage.get("pairing-used:" + config.hash)) {
        return { status: 409, body: { ok: false, error: "pairing_code_used" } };
      }
      if (Math.floor(Date.now() / 1000) > config.expiresAt) {
        return { status: 410, body: { ok: false, error: "pairing_code_invalid" } };
      }

      await this.ctx.storage.put("pairing-used:" + config.hash, { usedAt: Date.now(), deviceId });
      await this.ctx.storage.put(deviceKey, {
        publicKey: publicKeyText,
        pairedAt: Date.now(),
        uploadWindowStart: 0,
        uploadCount: 0,
        nonces: []
      });
      await this.ctx.storage.delete(attemptKey);
      return { status: 200, body: { ok: true, deviceId } };
    });
    return jsonResponse(outcome.body, outcome.status);
  }

  async upload(request) {
    if (!this.env.GITHUB_TOKEN) {
      return jsonResponse({ ok: false, error: "github_not_configured" }, 503);
    }
    const declaredLength = Number(request.headers.get("content-length") || "0");
    if (declaredLength > MAX_REPORT_BYTES) {
      return jsonResponse({ ok: false, error: "report_too_large" }, 413);
    }

    let body;
    try {
      body = await readLimited(request, MAX_REPORT_BYTES);
    } catch (_) {
      return jsonResponse({ ok: false, error: "invalid_body" }, 400);
    }
    if (body === null) return jsonResponse({ ok: false, error: "report_too_large" }, 413);
    if (body.length === 0) return jsonResponse({ ok: false, error: "invalid_body" }, 400);

    const deviceId = request.headers.get("X-Zapret-Device") || "";
    const timestampText = request.headers.get("X-Zapret-Timestamp") || "";
    const nonce = request.headers.get("X-Zapret-Nonce") || "";
    const signatureText = request.headers.get("X-Zapret-Signature") || "";
    if (!/^[a-f0-9]{64}$/.test(deviceId) ||
        !/^[0-9]{10,12}$/.test(timestampText) ||
        !/^[A-Za-z0-9_-]{20,24}$/.test(nonce)) {
      return jsonResponse({ ok: false, error: "invalid_signature_headers" }, 400);
    }

    const nowSeconds = Math.floor(Date.now() / 1000);
    const timestamp = Number(timestampText);
    if (!Number.isFinite(timestamp) || Math.abs(nowSeconds - timestamp) > MAX_CLOCK_SKEW_SECONDS) {
      return jsonResponse({ ok: false, error: "request_expired" }, 401);
    }

    let report;
    try {
      report = JSON.parse(new TextDecoder().decode(body));
      if (!isValidDiagnosticReport(report)) throw new Error("invalid report");
    } catch (_) {
      return jsonResponse({ ok: false, error: "invalid_diagnostic_report" }, 400);
    }

    const deviceKey = "device:" + deviceId;
    const device = await this.ctx.storage.get(deviceKey);
    if (!device) return jsonResponse({ ok: false, error: "device_not_registered" }, 401);

    let signature;
    let publicKey;
    try {
      signature = fromBase64Url(signatureText);
      if (signature.length !== 64) throw new Error("invalid signature length");
      publicKey = await crypto.subtle.importKey(
        "spki", fromBase64Url(device.publicKey),
        { name: "ECDSA", namedCurve: "P-256" }, false, ["verify"]
      );
    } catch (_) {
      return jsonResponse({ ok: false, error: "invalid_signature" }, 401);
    }

    const digest = await sha256Hex(body);
    const canonical = "zapret-diagnostics-v1\n" + timestampText + "\n" + nonce + "\n" + digest;
    let validSignature = false;
    try {
      validSignature = await crypto.subtle.verify(
        { name: "ECDSA", hash: "SHA-256" },
        publicKey,
        signature,
        new TextEncoder().encode(canonical)
      );
    } catch (_) {}
    if (!validSignature) return jsonResponse({ ok: false, error: "invalid_signature" }, 401);

    let cleanReport;
    try {
      cleanReport = sanitizeDiagnosticReport(report);
    } catch (_) {
      return jsonResponse({ ok: false, error: "invalid_diagnostic_report" }, 400);
    }
    const reportText = JSON.stringify(cleanReport, null, 2);
    const reportBytes = new TextEncoder().encode(reportText);
    if (reportBytes.length > MAX_REPORT_BYTES) {
      return jsonResponse({ ok: false, error: "report_too_large" }, 413);
    }

    const now = Date.now();
    const uploadGate = await this.ctx.storage.transaction(async () => {
      const current = await this.ctx.storage.get(deviceKey);
      if (!current || current.publicKey !== device.publicKey) return { error: "device_not_registered", status: 401 };
      const windowStart = Math.floor(now / UPLOAD_WINDOW_MS) * UPLOAD_WINDOW_MS;
      const count = current.uploadWindowStart === windowStart ? current.uploadCount : 0;
      const nonces = (current.nonces || []).filter(item => now - item.at < 10 * 60 * 1000);
      if (nonces.some(item => item.value === nonce)) return { error: "replay_detected", status: 409 };
      if (count >= MAX_UPLOADS_PER_WINDOW) return { error: "upload_rate_limited", status: 429 };
      nonces.push({ value: nonce, at: now });
      current.uploadWindowStart = windowStart;
      current.uploadCount = count + 1;
      current.nonces = nonces.slice(-128);
      await this.ctx.storage.put(deviceKey, current);
      return { ok: true };
    });
    if (!uploadGate.ok) {
      return jsonResponse({ ok: false, error: uploadGate.error }, uploadGate.status);
    }

    const date = new Date(now);
    const yyyy = date.getUTCFullYear();
    const mm = String(date.getUTCMonth() + 1).padStart(2, "0");
    const dd = String(date.getUTCDate()).padStart(2, "0");
    const stamp = date.toISOString().replace(/[:.]/g, "-");
    const shortNonce = nonce.slice(0, 8);
    const path = "reports/" + yyyy + "/" + mm + "/" + dd + "/" +
      stamp + "-" + deviceId.slice(0, 12) + "-" + shortNonce + ".json";
    const ghBody = {
      message: "Add Zapret TV Developer diagnostic report",
      branch: "main",
      content: toBase64(reportBytes)
    };

    let githubResponse;
    try {
      githubResponse = await fetch("https://api.github.com/repos/slauka888/zapret-diagnoz/contents/" + path, {
        method: "PUT",
        headers: {
          "authorization": "Bearer " + this.env.GITHUB_TOKEN,
          "accept": "application/vnd.github+json",
          "content-type": "application/json",
          "user-agent": "Zapret-TV-Diagnostics-Worker",
          "x-github-api-version": "2022-11-28"
        },
        body: JSON.stringify(ghBody)
      });
    } catch (_) {
      return jsonResponse({ ok: false, error: "github_write_failed" }, 502);
    }
    if (!githubResponse.ok) {
      return jsonResponse({ ok: false, error: "github_write_failed" }, 502);
    }
    const githubResult = await githubResponse.json().catch(() => ({}));
    const htmlUrl = githubResult.content && githubResult.content.html_url;
    if (typeof htmlUrl !== "string" ||
        !htmlUrl.startsWith("https://github.com/slauka888/zapret-diagnoz/")) {
      return jsonResponse({ ok: false, error: "github_write_failed" }, 502);
    }
    return jsonResponse({
      ok: true,
      reportId: path,
      url: htmlUrl,
      commit: githubResult.commit && githubResult.commit.sha
    });
  }
}

export default {
  async fetch(request, env) {
    const url = new URL(request.url);
    if (request.method === "GET" && url.pathname === "/health") {
      return jsonResponse({ ok: true, service: "zapret-tv-diagnostics" });
    }
    if (request.method === "GET" && url.pathname === "/health/pairing") {
      const id = env.REGISTRY.idFromName("zapret-diagnoz-global");
      return env.REGISTRY.get(id).fetch(new Request("https://registry/health/pairing"));
    }
    if (request.method !== "POST" ||
        (url.pathname !== "/v1/pair" && url.pathname !== "/v1/upload")) {
      return jsonResponse({ ok: false, error: "not_found" }, 404);
    }
    const headers = new Headers(request.headers);
    if (url.pathname === "/v1/pair") {
      if (!env.RATE_LIMIT_HMAC_SECRET) {
        return jsonResponse({ ok: false, error: "pairing_not_configured" }, 503);
      }
      const ip = request.headers.get("CF-Connecting-IP") || "unknown";
      const ipHash = await keyedHashHex(ip, env.RATE_LIMIT_HMAC_SECRET);
      headers.set("X-Client-IP-Hash", ipHash);
    }
    const forwarded = new Request("https://registry" + url.pathname, {
      method: request.method,
      headers,
      body: request.body
    });
    const id = env.REGISTRY.idFromName("zapret-diagnoz-global");
    return env.REGISTRY.get(id).fetch(forwarded);
  }
};
