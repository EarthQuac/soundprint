import { bearer, client, guarded, reply } from "../_shared/request.ts";
import { packageName, play, productId, trustedPush } from "./google.ts";

const uuid = /^[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}$/i;
const unavailable = () => reply(503, { error: "billing_unavailable" });
const denied = () => reply(401, { error: "invalid_session" });
const done = () => reply(200, { ok: true });

Deno.serve(guarded(async (req, body, signal) => {
  const jwt = bearer(req);
  if (!jwt) return denied();
  const url = Deno.env.get("SUPABASE_URL");
  const key = Deno.env.get("SUPABASE_SERVICE_ROLE_KEY");
  if (!url || !key) return unavailable();
  const admin = client(url, key, signal);
  let expected: string | undefined;
  let token = body.purchaseToken;
  const push = "message" in body;
  if (push) {
    if (!await trustedPush(jwt)) return denied();
    const message = body.message as { data: string };
    const event = JSON.parse(atob(message.data));
    if (event.packageName !== packageName || event.testNotification) return done();
    if (event.oneTimeProductNotification?.sku === productId) {
      token = event.oneTimeProductNotification.purchaseToken;
    } else if (event.voidedPurchaseNotification?.productType === 2) {
      token = event.voidedPurchaseNotification.purchaseToken;
    } else return done();
  } else {
    if (body.action !== "prepare" && body.action !== "verify") return reply(400, { error: "bad_action" });
    const { data, error } = await admin.auth.getUser(jwt);
    if (error || !data.user || data.user.is_anonymous) return denied();
    const user = data.user.id;
    const claims = JSON.parse(atob(jwt.split(".")[1].replace(/-/g, "+").replace(/_/g, "/")));
    if (claims.sub !== user || !uuid.test(claims.session_id)) return denied();
    const consent = await admin.rpc("account_consent_current", { p_owner: user });
    if (consent.error || consent.data !== true) return reply(403, { error: "confirmation_required" });
    const account = await admin.rpc("soundprint_play_account", { p_user: user, p_session: claims.session_id });
    if (account.error) return account.error.code === "42501" ? denied() : unavailable();
    if (!account.data) return reply(429, { error: "rate_limited" });
    expected = String(account.data);
    if (body.action === "prepare") {
      const status = await admin.rpc("get_soundprint_pro_status", { p_user_id: user });
      if (status.error || typeof status.data?.has_pro !== "boolean") return unavailable();
      if (status.data.has_pro) return reply(200, { ok: true, entitled: true });
      // Fail closed before opening checkout when the merchant has not configured verification.
      await play(signal);
      return reply(200, { ok: true, playId: expected });
    }
  }

  if (typeof token !== "string" || !/^[A-Za-z0-9_.:=-]{8,2048}$/.test(token)) {
    return reply(400, { error: "bad_token" });
  }
  // A notification only triggers a lookup. Never trust client or message state.
  const api = await play(signal);
  const purchase = await api.read(token);
  const item = purchase.productLineItem?.[0];
  if (purchase.productLineItem?.length !== 1 || item?.productId !== productId ||
      item.productOfferDetails?.rentOfferDetails || (item.productOfferDetails?.quantity ?? 1) !== 1) {
    return push ? done() : reply(400, { error: "wrong_product" });
  }
  const binding = purchase.obfuscatedExternalAccountId;
  if (!uuid.test(binding) || (!push && binding !== expected)) {
    return push ? done() : reply(409, { error: "wrong_account" });
  }
  const state = purchase.purchaseStateContext?.purchaseState;
  if (state === "PENDING") return push ? done() : reply(409, { error: "pending" });
  if (state !== "PURCHASED" && state !== "CANCELLED") return unavailable();
  const voided = state === "CANCELLED" || item.productOfferDetails?.refundableQuantity === 0 ||
    item.productOfferDetails?.consumptionState === "CONSUMPTION_STATE_CONSUMED";
  const ack = purchase.acknowledgementState;
  if (!voided && ack !== "ACKNOWLEDGEMENT_STATE_PENDING" &&
      ack !== "ACKNOWLEDGEMENT_STATE_ACKNOWLEDGED") return unavailable();
  const digest = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(token));
  const hash = Array.from(new Uint8Array(digest), b => b.toString(16).padStart(2, "0")).join("");
  const saved = await admin.rpc("soundprint_play_receipt", {
    p_play_id: binding, p_hash: hash, p_voided: voided,
  });
  if (saved.error) return unavailable();
  if (saved.data === "voided") return push ? done() : reply(200, { ok: true, voided: true });
  if (saved.data !== "recorded" || voided) {
    return push && saved.data === "unknown_account" ? done() : unavailable();
  }
  if (typeof purchase.orderId === "string" && purchase.orderId) {
    const tracked = await admin.rpc("remember_play_order", { p_hash: hash, p_order: purchase.orderId });
    // Tracking is redundant with RTDN and the void list. Do not block acknowledgement.
    if (tracked.error) console.error("Play order tracking unavailable");
  }
  // Never consume lifetime access. Redelivery retries acknowledgement after a transient failure.
  if (ack === "ACKNOWLEDGEMENT_STATE_PENDING") await api.acknowledge(token);
  return done();
}));
