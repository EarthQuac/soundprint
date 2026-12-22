import { createClient } from "npm:@supabase/supabase-js@2.120.1";

export const headers = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Headers": "authorization, x-client-info, apikey, content-type",
  "Access-Control-Allow-Methods": "POST, OPTIONS",
  "Content-Type": "application/json; charset=utf-8",
  "Cache-Control": "no-store",
  "X-Content-Type-Options": "nosniff",
};

export function reply(status: number, body: Record<string, unknown>) {
  return new Response(JSON.stringify(body), { status, headers });
}

export function client(url: string, key: string, signal: AbortSignal) {
  return createClient(url, key, {
    auth: { persistSession: false, autoRefreshToken: false, detectSessionInUrl: false },
    global: {
      fetch: (input, init) => {
        const upstream = init?.signal ?? (input instanceof Request ? input.signal : null);
        return fetch(input, {
          ...init,
          signal: upstream ? AbortSignal.any([signal, upstream]) : signal,
          redirect: "error",
        });
      },
    },
  });
}

type Body = Record<string, unknown>;
const maxBytes = 4096; // A 320-character address, even JSON-escaped, plus action and OTP.
async function readObject(request: Request, signal: AbortSignal): Promise<Body | Response> {
  if (request.headers.get("Content-Type")?.split(";")[0].trim().toLowerCase() !== "application/json") {
    return reply(415, { error: "json_required" });
  }
  const tooLarge = () => reply(413, { error: "body_too_large" });
  if (Number(request.headers.get("Content-Length")) > maxBytes) return tooLarge();
  const reader = request.body?.getReader();
  if (!reader) return reply(400, { error: "invalid_body" });
  const stop = () => {
    reader.cancel().catch(() => console.warn("Request stream already closed."));
  };
  signal.addEventListener("abort", stop, { once: true });
  try {
    const bytes = new Uint8Array(maxBytes);
    let count = 0;
    for (;;) {
      signal.throwIfAborted();
      const { done, value } = await reader.read();
      signal.throwIfAborted();
      if (done) break;
      if (value.byteLength > maxBytes - count) {
        stop();
        return tooLarge();
      }
      bytes.set(value, count);
      count += value.byteLength;
    }
    const obj = JSON.parse(new TextDecoder("utf-8", { fatal: true }).decode(bytes.subarray(0, count)));
    if (obj && typeof obj === "object" && !Array.isArray(obj)) return obj;
  } catch (error) {
    if (signal.aborted || !(error instanceof SyntaxError || error instanceof TypeError)) throw error;
  } finally {
    signal.removeEventListener("abort", stop);
    reader.releaseLock();
  }
  return reply(400, { error: "invalid_body" });
}

// Each request runs its Auth and PostgREST calls in sequence. Never build an unbounded wait queue.
let active = 0;
export function guarded(handler: (request: Request, body: Body, signal: AbortSignal) => Promise<Response>) {
  return async (request: Request) => {
    if (request.method === "OPTIONS") return new Response("ok", { headers });
    if (request.method !== "POST") return reply(405, { error: "method_not_allowed" });
    if (active >= 8) return reply(429, { error: "busy" });
    const signal = AbortSignal.any([request.signal, AbortSignal.timeout(25_000)]);
    active++;
    try {
      const body = await readObject(request, signal);
      if (body instanceof Response) return body;
      signal.throwIfAborted();
      return await handler(request, body, signal);
    } catch {
      if (!signal.aborted) console.error("Edge request failed.");
      return reply(signal.aborted ? 504 : 503, { error: "service_unavailable" });
    } finally {
      active--;
    }
  };
}

export function bearer(req: Request) {
  const value = req.headers.get("Authorization") ?? "";
  return value.length <= 8192 ? /^Bearer ([\w-]+\.[\w-]+\.[\w-]+)$/i.exec(value)?.[1] : undefined;
}

// Caller must have validated this same JWT with Auth.getUser first. The database
// checks that the session is still active and belongs to this exact account.
export async function authorize(
  admin: ReturnType<typeof client>, token: string, userId: string,
  action: "verify" | "record" | "delete" | "claim-founder" | "status",
  email?: string,
): Promise<Response | null> {
  const invalid = () => reply(401, { code: "unauthorized", error: "invalid_session" });
  let session: string;
  try {
    const part = token.split(".")[1].replace(/-/g, "+").replace(/_/g, "/");
    const payload = JSON.parse(atob(part));
    if (payload.sub !== userId || typeof payload.session_id !== "string" ||
      !/^[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}$/i.test(payload.session_id)) return invalid();
    session = payload.session_id;
  } catch {
    return invalid();
  }
  const hash = email && new Uint8Array(await crypto.subtle.digest("SHA-256", new TextEncoder().encode(email)));
  const { data, error } = await admin.rpc("authorize_soundprint_action", {
    p_action: action, p_user_id: userId, p_session_id: session,
    p_email_hash: hash ? Array.from(hash, b => b.toString(16).padStart(2, "0")).join("") : null,
  });
  if (!error) {
    if (data === "allowed") return null;
    if (data === "rate_limited") return reply(429, { error: "rate_limited" });
    if (data === "verification_required") return reply(401, { code: "recent_verification_required" });
    if (data === "invalid_session") return invalid();
  }
  return reply(503, { error: "service_unavailable" });
}

// Coarse overload protection only. Authenticated actions and password-reset
// targets also have shared, transactional database limits across isolates.
export function perMinute(maximum: number) {
  let startsAt = 0;
  let requests = 0;
  return () => {
    const now = Date.now();
    if (now - startsAt >= 60_000 || now < startsAt) {
      startsAt = now;
      requests = 0;
    }
    return ++requests <= maximum;
  };
}
