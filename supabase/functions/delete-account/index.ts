import { authorize, bearer, client, guarded, reply } from "../_shared/request.ts";

Deno.serve(guarded(async (request, body, signal) => {
  const accessToken = bearer(request);
  if (!accessToken) return reply(401, { code: "unauthorized", message: "Sign in to continue." });
  if (body.action !== "verify" && body.action !== "delete") {
    return reply(400, { code: "invalid_action", message: "Choose a valid account action." });
  }
  if (body.action === "delete" && body.confirmation !== "SOUNDPRINT/DELETE") {
    return reply(400, { code: "confirmation_required", message: "Type SOUNDPRINT/DELETE exactly to confirm." });
  }

  const supabaseUrl = Deno.env.get("SUPABASE_URL");
  const serviceRoleKey = Deno.env.get("SUPABASE_SERVICE_ROLE_KEY");
  const anonKey = Deno.env.get("SUPABASE_ANON_KEY") ?? Deno.env.get("SUPABASE_PUBLISHABLE_KEY");
  if (!supabaseUrl || !serviceRoleKey || !anonKey) {
    return reply(503, { code: "server_configuration_error", message: "Account deletion is temporarily unavailable." });
  }

  const admin = client(supabaseUrl, serviceRoleKey, signal);
  const { data: { user }, error: userError } = await admin.auth.getUser(accessToken);
  if (userError && (!userError.status || userError.status >= 500)) {
    return reply(503, { code: "auth_unavailable" });
  }
  if (userError || !user) {
    return reply(401, { code: "unauthorized", message: "Your session is invalid. Sign in again." });
  }
  if (!user.email || !user.email_confirmed_at) {
    return reply(403, { code: "email_not_verified", message: "Verify the account email before deleting this account." });
  }
  const email = user.email.trim().toLowerCase();
  if (body.action === "verify") {
    if (typeof body.email !== "string" || body.email.trim().toLowerCase() !== email) {
      return reply(403, { code: "email_mismatch", message: "Enter the email address associated with this SoundPrint account." });
    }
    const token = typeof body.token === "string" ? body.token.trim() : "";
    if (!/^\d{6}$/.test(token)) {
      return reply(400, { code: "invalid_code", message: "Enter the six-digit verification code." });
    }

    const denied = await authorize(admin, accessToken, user.id, "verify", email);
    if (denied) return denied;
    const verifier = client(supabaseUrl, anonKey, signal);
    const { data: verified, error: verifyError } = await verifier.auth.verifyOtp({ email, token, type: "email" });
    // Supabase issues a new login session when verifying email OTP. Close only
    // that temporary session, leaving the caller's original session untouched.
    if (verified.session) {
      const { error } = await verifier.auth.signOut({ scope: "local" });
      if (error) return reply(503, { code: "verification_cleanup_failed" });
    }
    if (verifyError && (!verifyError.status || verifyError.status >= 500)) {
      return reply(503, { code: "verification_unavailable" });
    }
    if (verifyError || !verified.session || verified.user?.id !== user.id ||
      verified.user.email?.trim().toLowerCase() !== email) {
      return reply(verifyError?.status === 429 ? 429 : 400, {
        code: "verification_failed", message: "That code is invalid or expired. Request a new six-digit code and try again.",
      });
    }
    const rejected = await authorize(admin, accessToken, user.id, "record", email);
    if (rejected) return rejected;
    return reply(200, { success: true, verified: true, expires_in_seconds: 600 });
  }

  // Consume atomically before invoking the irreversible API. If the provider
  // fails, a retry requires fresh OTP proof. Never authorize via user metadata.
  const denied = await authorize(admin, accessToken, user.id, "delete", email);
  if (denied) return denied;
  const { error: deleteError } = await admin.auth.admin.deleteUser(user.id);
  if (deleteError) {
    console.error("Account deletion failed.");
    return reply(503, { code: "delete_failed", message: "We couldn't delete the account. Verify your email again." });
  }
  return reply(200, { success: true, message: "Your SoundPrint account has been permanently deleted." });
}));
