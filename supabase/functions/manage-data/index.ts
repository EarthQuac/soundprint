import { bearer, client, guarded, reply } from "../_shared/request.ts";

const categories = new Set(["history","routines","profile","offline","analysis","corrections","playlists","smart","favorites"]);
const uuid = /^[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}$/i;
Deno.serve(guarded(async (request, body, signal) => {
  const jwt = bearer(request);
  if (!jwt) return reply(401, { error: "sign_in" });
  const { action, token, proof } = body;
  if (action !== "verify" && action !== "erase" && action !== "status") return reply(400, { error: "invalid_action" });
  const selected = action === "status" ? [] : body.categories;
  if (!Array.isArray(selected) || (action !== "status" && !selected.length) ||
      selected.length > categories.size || new Set(selected).size !== selected.length ||
      !selected.every(x => typeof x === "string" && categories.has(x))) return reply(400, { error: "invalid_selection" });
  if (action === "erase" && (body.confirmation !== "DELETE DATA" || typeof proof !== "string" || !uuid.test(proof))) {
    return reply(400, { error: "confirmation_required" });
  }
  const url = Deno.env.get("SUPABASE_URL");
  const service = Deno.env.get("SUPABASE_SERVICE_ROLE_KEY");
  const key = Deno.env.get("SUPABASE_ANON_KEY") ?? Deno.env.get("SUPABASE_PUBLISHABLE_KEY");
  if (!url || !service || !key) return reply(503, { error: "configuration" });
  const admin = client(url, service, signal);
  const { data: { user }, error } = await admin.auth.getUser(jwt);
  if (error || !user?.email_confirmed_at || !user.email) return reply(401, { error: "sign_in" });
  const email = user.email.trim().toLowerCase();
  // Parse only after validation. The RPC also checks the session and email.
  const claims = JSON.parse(atob(jwt.split(".")[1].replace(/-/g, "+").replace(/_/g, "/")));
  if (claims.sub !== user.id || !uuid.test(claims.session_id)) return reply(401, { error: "sign_in" });
  if (action === "verify") {
    if (typeof token !== "string" || !/^\d{6}$/.test(token)) return reply(400, { error: "invalid_code" });
    const verifier = client(url, key, signal);
    const { data, error: failed } = await verifier.auth.verifyOtp({ email, token, type: "email" });
    if (data.session) {
      const cleanup = await verifier.auth.signOut({ scope: "local" });
      if (cleanup.error) return reply(503, { error: "cleanup" });
    }
    if (failed || !data.session || data.user?.id !== user.id || data.user.email?.toLowerCase() !== email) {
      return reply(failed?.status === 429 ? 429 : 400, { error: "invalid_code" });
    }
  }
  const { data, error: dbError } = await admin.rpc("manage_soundprint_data", {
    p_user: user.id, p_session: claims.session_id, p_email: email, p_categories: selected.sort(),
    p_action: action === "verify" ? "record" : action, p_proof: action === "erase" ? proof : null,
  });
  if (dbError || !data) return reply(503, { error: "unavailable" });
  if (data.error) return reply(401, { error: data.error });
  if (action === "verify") {
    if (!uuid.test(data.proof)) return reply(503, { error: "unavailable" });
    return reply(200, { success: true, proof: data.proof, expires_in_seconds: 300 });
  }
  if (data.owner !== user.id || !["history","routines","profile"].every(k => Number.isSafeInteger(data[k]))) {
    return reply(503, { error: "unavailable" });
  }
  return reply(200, { success: true, ...data, categories: selected });
}));
