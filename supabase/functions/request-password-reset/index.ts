import { client, guarded, perMinute, reply } from "../_shared/request.ts";

const allowReset = perMinute(60);

Deno.serve(guarded(async (_req, body, signal) => {
  const email = typeof body.email === "string" ? body.email.trim().toLowerCase() : "";
  if (!/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(email) || email.length > 320) {
    return reply(400, { message: "Enter a valid email address." });
  }

  if (!allowReset()) return reply(429, { message: "Please wait before requesting another password reset." });
  const url = Deno.env.get("SUPABASE_URL");
  const anonKey = Deno.env.get("SUPABASE_ANON_KEY") ?? Deno.env.get("SUPABASE_PUBLISHABLE_KEY");
  const serviceKey = Deno.env.get("SUPABASE_SERVICE_ROLE_KEY");
  if (!url || !anonKey || !serviceKey) {
    console.error("Password reset function is missing Supabase environment variables.");
    return reply(503, { message: "Password reset is temporarily unavailable. Please try again." });
  }

  const hmacKey = await crypto.subtle.importKey(
    "raw",
    new TextEncoder().encode(serviceKey),
    { name: "HMAC", hash: "SHA-256" },
    false,
    ["sign"],
  );
  const emailHash = Array.from(
    new Uint8Array(await crypto.subtle.sign("HMAC", hmacKey, new TextEncoder().encode(email))),
    (byte) => byte.toString(16).padStart(2, "0"),
  ).join("");
  const admin = client(url, serviceKey, signal);
  const { data: allowed, error: rateLimitError } = await admin.rpc(
    "consume_password_reset_rate_limit",
    { p_email_hash: emailHash },
  );
  if (rateLimitError || typeof allowed !== "boolean") {
    console.error("Password reset rate limit check failed.");
    return reply(503, { message: "Password reset is temporarily unavailable. Please try again." });
  }
  if (!allowed) {
    return reply(429, { message: "Please wait before requesting another password reset." });
  }

  const auth = client(url, anonKey, signal);
  const { error } = await auth.auth.resetPasswordForEmail(email, {
    redirectTo: "https://soundprint.anchorstuds.com/reset-password",
  });
  if (error) {
    // Do not disclose recipient-specific provider errors or log email details.
    console.error("Password reset request unavailable.");
    return reply(503, { message: "Password reset is temporarily unavailable. Please try again." });
  }

  // Supabase Auth deliberately acknowledges unknown addresses the same way.
  return reply(200, { sent: true });
}));
