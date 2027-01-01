// Node 24, no credentials or network. Run the deployed handler with SDK and Google boundaries replaced.
import test, { beforeEach } from "node:test";
import assert from "node:assert/strict";
import { registerHooks } from "node:module";
const user = "10000000-0000-4000-8000-000000000001";
const session = "20000000-0000-4000-8000-000000000001";
const playId = "30000000-0000-4000-8000-000000000001";
const jwt = "a." + Buffer.from(JSON.stringify({ sub: user, session_id: session })).toString("base64url") + ".b";
const productId = "soundprint_pro_lifetime";
const packageName = "com.anchorstudios.soundprint";
const purchaseToken = "unit_purchase_token";
let consent, handler, order, purchase, grant, active, pushAllowed;
globalThis.Deno = { env: { get: () => "test" }, serve: fn => { handler = fn; } };
globalThis.mockSdk = () => ({
  auth: { getUser: async () => ({ data: { user: { id: user } } }) },
  rpc: async (name, args) => {
    if (name === "account_consent_current") {
      assert.deepEqual(args, { p_owner: user });
      return consent;
    }
    if (name === "soundprint_play_account") {
      assert.deepEqual(args, { p_user: user, p_session: session });
      return { data: playId };
    }
    if (name === "get_soundprint_pro_status") return { data: { has_pro: active } };
    if (name === "remember_play_order") {
      assert.match(args.p_hash, /^[a-f0-9]{64}$/);
      order.push(args.p_order);
      return { error: null };
    }
    assert.equal(name, "soundprint_play_receipt");
    assert.equal(args.p_play_id, playId);
    assert.match(args.p_hash, /^[a-f0-9]{64}$/);
    order.push(args.p_voided ? "revoke" : "grant");
    return { data: grant };
  }
});
globalThis.mockGoogle = {
  play: async () => ({
    read: async token => { assert.equal(token, purchaseToken); order.push("lookup"); return purchase; },
    acknowledge: async () => { order.push("ack"); }
  }),
  trustedPush: async () => pushAllowed, packageName, productId
};
registerHooks({ resolve(specifier, context, next) {
  const code = specifier.startsWith("npm:@supabase/") ? "export const createClient = globalThis.mockSdk"
    : specifier === "./google.ts" ? "export const {play, trustedPush, packageName, productId} = globalThis.mockGoogle" : null;
  return code ? { shortCircuit: true, url: "data:text/javascript," + encodeURIComponent(code) } : next(specifier, context);
}});
await import("../functions/play-billing/index.ts");
beforeEach(() => {
  consent = { data: true };
  order = []; grant = "recorded"; active = false; pushAllowed = false;
  purchase = { productLineItem: [{ productId }], obfuscatedExternalAccountId: playId,
    purchaseStateContext: { purchaseState: "PURCHASED" }, acknowledgementState: "ACKNOWLEDGEMENT_STATE_PENDING" };
});
function send(body = { action: "verify", purchaseToken }, token = jwt) {
  return handler(new Request("https://test.invalid", { method: "POST", body: JSON.stringify(body),
    headers: { authorization: "Bearer " + token, "content-type": "application/json" } }));
}
test("checkout and verification require current consent before contacting Play", async () => {
  for (consent of [{ data: false }, { error: { message: "unavailable" } }]) {
    assert.equal((await send({ action: "prepare" })).status, 403);
    assert.equal((await send()).status, 403);
    assert.deepEqual(order, []);
  }
});
test("requires sign-in and binds checkout to the verified session", async () => {
  assert.equal((await send(undefined, "")).status, 401);
  assert.deepEqual(await (await send({ action: "prepare", user: "other" })).json(), { ok: true, playId });
  active = true;
  assert.deepEqual(await (await send({ action: "prepare" })).json(), { ok: true, entitled: true });
});
test("durable grant precedes acknowledgement, already acknowledged restore skips ack", async () => {
  assert.equal((await send()).status, 200);
  purchase.acknowledgementState = "ACKNOWLEDGEMENT_STATE_ACKNOWLEDGED";
  assert.equal((await send()).status, 200);
  assert.deepEqual(order, ["lookup","grant","ack","lookup","grant"]);
});
test("database failure cannot acknowledge a purchase", async () => {
  grant = null;
  assert.equal((await send()).status, 503);
  assert.deepEqual(order, ["lookup","grant"]);
});
test("pending, foreign account, wrong product never grant", async () => {
  purchase.purchaseStateContext.purchaseState = "PENDING";
  assert.equal((await send()).status, 409);
  purchase.purchaseStateContext.purchaseState = "PURCHASED";
  purchase.obfuscatedExternalAccountId = session;
  assert.equal((await send()).status, 409);
  purchase.productLineItem[0].productId = "other";
  assert.equal((await send()).status, 400);
  assert.deepEqual(order, ["lookup","lookup","lookup"]);
});
test("push must authenticate and a cancellation is independently checked with Google", async () => {
  const event = { packageName, voidedPurchaseNotification: { productType: 2, purchaseToken } };
  const body = { message: { data: Buffer.from(JSON.stringify(event)).toString("base64") } };
  assert.equal((await send(body)).status, 401);
  pushAllowed = true;
  purchase.purchaseStateContext.purchaseState = "CANCELLED";
  grant = "voided";
  assert.equal((await send(body)).status, 200);
  assert.deepEqual(order, ["lookup","revoke"]);
});
test("a stale delivery cannot acknowledge an already voided token", async () => {
  grant = "voided";
  assert.equal((await (await send()).json()).voided, true);
  assert.deepEqual(order, ["lookup","grant"]);
});
test("only the Google-verified order reference enters automatic rechecks", async () => {
  purchase.orderId = "GPA.11111111111";
  assert.equal((await send({action:"verify", purchaseToken, orderId:"untrusted"})).status, 200);
  assert.deepEqual(order, ["lookup","grant","GPA.11111111111","ack"]);
});
