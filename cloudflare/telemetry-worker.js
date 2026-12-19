const MAX_BODY_BYTES = 64 * 1024;
const MAX_SPANS_PER_REQUEST = 50;
const ALLOWED_OPERATIONS = new Set([
  "app.startup", "playback.start", "library.import", "clap.analyze",
  "lyrics.lookup", "aura.process", "network.request"
]);
const ALLOWED_STATUSES = new Set(["ok", "error", "unset"]);
const ALLOWED_KINDS = new Set(["internal", "server", "client", "producer", "consumer"]);

function json(data, status = 200) {
  return new Response(JSON.stringify(data), {
    status,
    headers: {
      "Content-Type": "application/json; charset=utf-8",
      "Cache-Control": "no-store",
      "X-Content-Type-Options": "nosniff"
    }
  });
}

async function readLimitedBody(request) {
  const reader = request.body?.getReader();
  if (!reader) return "";
  const chunks = [];
  let size = 0;
  while (true) {
    const { done, value } = await reader.read();
    if (done) break;
    size += value.byteLength;
    if (size > MAX_BODY_BYTES) {
      await reader.cancel();
      return null;
    }
    chunks.push(value);
  }
  const body = new Uint8Array(size);
  let offset = 0;
  for (const chunk of chunks) {
    body.set(chunk, offset);
    offset += chunk.byteLength;
  }
  return new TextDecoder().decode(body);
}

async function receiveSpans(request, env) {
  if (request.method !== "POST") return json({ error: "method_not_allowed" }, 405);
  const contentType = (request.headers.get("content-type") || "").split(";")[0].trim().toLowerCase();
  if (contentType !== "application/json") return json({ error: "unsupported_media_type" }, 415);

  const raw = await readLimitedBody(request);
  if (raw === null) return json({ error: "payload_too_large" }, 413);
  let payload;
  try { payload = JSON.parse(raw); }
  catch { return json({ error: "invalid_json" }, 400); }

  if (!payload || !Array.isArray(payload.spans) ||
      payload.spans.length < 1 || payload.spans.length > MAX_SPANS_PER_REQUEST) {
    return json({ error: "invalid_span_batch" }, 400);
  }
  const dataset = env.SOUNDPRINT_TELEMETRY;
  if (!dataset || typeof dataset.writeDataPoint !== "function") {
    return json({ error: "telemetry_storage_unavailable" }, 503);
  }

  for (const span of payload.spans) {
    if (!span || typeof span !== "object") return json({ error: "invalid_span" }, 400);
    const rawName = typeof span.name === "string" ? span.name : "";
    const name = ALLOWED_OPERATIONS.has(rawName) ? rawName : "other";
    const status = ALLOWED_STATUSES.has(span.status) ? span.status : "unset";
    const kind = ALLOWED_KINDS.has(span.kind) ? span.kind : "internal";
    const durationMs = Number(span.durationMs);
    if (!Number.isFinite(durationMs) || durationMs < 0 || durationMs > 300_000) {
      return json({ error: "invalid_duration" }, 400);
    }
    try {
      // Analytics Engine writes are non-blocking; raw payloads and identifiers are never stored.
      dataset.writeDataPoint({
        blobs: [name, status, kind, "android"],
        doubles: [durationMs],
        indexes: ["soundprint"]
      });
    } catch {
      return json({ error: "telemetry_write_failed" }, 503);
    }
  }
  return json({ accepted: payload.spans.length }, 202);
}

export default {
  async fetch(request, env) {
    const url = new URL(request.url);
    if (url.pathname === "/telemetry/v1/spans") return receiveSpans(request, env);
    if (url.pathname === "/health") {
      return request.method === "GET"
        ? json({ service: "soundprint-telemetry", status: "ok" })
        : json({ error: "method_not_allowed" }, 405);
    }
    return json({ error: "not_found" }, 404);
  }
};
