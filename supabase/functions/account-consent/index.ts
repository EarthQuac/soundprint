import { createRemoteJWKSet, jwtVerify } from "npm:jose@6.1.3";
import { bearer, client, guarded, perMinute, reply } from "../_shared/request.ts";

const keys = createRemoteJWKSet(new URL("https://www.googleapis.com/oauth2/v3/certs"));
const googleLimit = perMinute(120);
const denied = () => reply(401, { error: "invalid_session" });

Deno.serve(guarded(async (req, body, signal) => {
  const admin = client(Deno.env.get("SUPABASE_URL")!, Deno.env.get("SUPABASE_SERVICE_ROLE_KEY")!, signal);
  if (body.action === "google") {
    if (!googleLimit()) return reply(429, { error: "rate_limited" });
    if (typeof body.token !== "string") return denied();
    const verified = await jwtVerify(body.token, keys, {
      algorithms: ["RS256"],
      issuer: ["accounts.google.com", "https://accounts.google.com"],
      audience: "7349252000-0goptimqt4c6o65b9fhht19fm4s7d3me.apps.googleusercontent.com",
      requiredClaims: ["sub", "exp", "iat"], maxTokenAge: "5m",
    }).catch(() => null);
    if (!verified?.payload.sub || typeof verified.payload.email !== "string" || verified.payload.email_verified !== true) return denied();
    const { data, error } = await admin.rpc("google_signup_gate", {
      p_subject: verified.payload.sub, p_email: verified.payload.email, p_proof: body.proof ?? null,
    });
    if (error) return reply(403, { error: "confirmation_required" });
    return reply(200, { ready: data === true });
  }
  const jwt = bearer(req);
  if (!jwt) return denied();
  const { data, error } = await admin.auth.getUser(jwt);
  if (error || !data.user) return denied();
  const p_owner = data.user.id;
  if (body.action !== "accept" && body.action !== "status") return reply(400, { error: "invalid_action" });
  const result = body.action === "accept"
    ? await admin.rpc("accept_account_consent", { p_owner, p_proof: body.proof ?? null })
    : typeof body.revision === "string"
    ? await admin.rpc("consent_for_policy", { p_owner, p_revision: body.revision })
    : await admin.rpc("account_consent_current", { p_owner });
  if (result.error) return reply(403, { error: "confirmation_required" });
  return reply(200, { ready: result.data === true });
}));
