import { authorize, bearer, client, guarded, perMinute, reply } from "../_shared/request.ts";

const allowAvailability = perMinute(120);

Deno.serve(guarded(async (req, body, signal) => {
  if (body.action !== "founder-availability" && body.action !== "status" && body.action !== "claim-founder") {
    return reply(400, { error: "unknown_action" });
  }

  const url = Deno.env.get("SUPABASE_URL");
  const anonKey = Deno.env.get("SUPABASE_ANON_KEY") ?? Deno.env.get("SUPABASE_PUBLISHABLE_KEY");
  const serviceKey = Deno.env.get("SUPABASE_SERVICE_ROLE_KEY");
  if (!url || !anonKey || !serviceKey) {
    console.error("Missing required Supabase function environment variables.");
    return reply(503, { error: "service_unavailable" });
  }

  const admin = client(url, serviceKey, signal);

  // Public, read-only availability: deliberately returns no account or entitlement details.
  if (body.action === "founder-availability") {
    if (!allowAvailability()) return reply(429, { error: "rate_limited" });
    const { data, error } = await admin.rpc("get_soundprint_pro_status", {
      p_user_id: null,
    });
    if (error || !data || typeof data.founder_offer_enabled !== "boolean" ||
      !Number.isInteger(data.founder_capacity) || !Number.isInteger(data.founder_remaining) ||
      data.founder_capacity < 1 || data.founder_remaining < 0 || data.founder_remaining > data.founder_capacity) {
      console.error("Founder availability RPC failed.");
      return reply(503, { error: "status_unavailable" });
    }
    const status = data as Record<string, unknown>;
    return reply(200, {
      ok: true,
      availability: {
        founder_offer_enabled: status.founder_offer_enabled === true,
        founder_capacity: Number(status.founder_capacity ?? 100),
        founder_remaining: Number(status.founder_remaining ?? 0),
      },
    });
  }

  const token = bearer(req);
  if (!token) return reply(401, { error: "authentication_required" });
  const authClient = client(url, anonKey, signal);
  const { data: authData, error: authError } = await authClient.auth.getUser(token);
  if (authError?.status === 429) return reply(429, { error: "rate_limited" });
  if (authError && (!authError.status || authError.status >= 500)) {
    return reply(503, { error: "service_unavailable" });
  }
  if (authError || !authData.user) return reply(401, { error: "invalid_session" });

  const user = authData.user;
  if (body.action === "claim-founder" && !user.email_confirmed_at) {
    return reply(403, { error: "verified_email_required" });
  }
  const denied = await authorize(admin, token, user.id, body.action);
  if (denied) return denied;
  const consent = await admin.rpc("account_consent_current", { p_owner: user.id });
  if (consent.error || consent.data !== true) return reply(403, { error: "confirmation_required" });
  if (body.action === "status") {
    const { data, error } = await admin.rpc("get_soundprint_pro_status", {
      p_user_id: user.id,
    });
    if (error || !data || typeof data.has_pro !== "boolean" ||
      !Number.isFinite(Date.parse(data.server_now)) ||
      (data.has_pro && (typeof data.source !== "string" || !data.source)) ||
      (data.expires_at !== null && !Number.isFinite(Date.parse(data.expires_at)))) {
      console.error("Pro status RPC failed.");
      return reply(503, { error: "status_unavailable" });
    }
    const status = data as Record<string, unknown>;
    // The authenticated Android status parser only needs these personal entitlement fields.
    // Founder offer aggregates are returned exclusively by the separate public availability action.
    return reply(200, {
      ok: true,
      status: {
        has_pro: status.has_pro,
        source: status.source,
        expires_at: status.expires_at,
        server_now: status.server_now,
      },
    });
  }

  const { data, error } = await admin.rpc("claim_soundprint_founder_access", {
    p_user_id: user.id,
  });
  if (error || !data || typeof data.claimed !== "boolean") {
    const rejected = error?.code === "42501";
    console.error("Founder claim RPC failed.");
    return reply(rejected ? 403 : 503, {
      error: rejected ? "verified_email_required" : "founder_claim_unavailable",
    });
  }
  return reply(200, { ok: true, result: data });
}));
