import test from "node:test";
import assert from "node:assert/strict";
import { registerHooks } from "node:module";
import { createHash } from "node:crypto";

const challenge = "10000000-0000-4000-8000-000000000001";
let due = [], orderState;
let handler, calls, pages, allowed, fail;
globalThis.Deno = { env: { get: () => "test" }, serve: fn => { handler = fn; } };
globalThis.mockRefundClient = () => ({
  rpc: async (name, args) => {
    if (name === "claim_play_refund_run") {
      assert.equal(args.p_challenge, challenge);
      return { data: allowed };
    }
    if (name === "next_play_order_checks") return {data: due};
    assert.equal(name, "reconcile_play_refunds");
    calls.push(args.p_hashes);
    return fail ? { error: {} } : { data: args.p_hashes.length };
  }
});
globalThis.mockRefundApi = async () => ({
  order: async id => ({ orderId:id, state:orderState, lineItems:[{productId:"soundprint_pro_lifetime"}], purchaseToken:"order-token" }),
  voids: async page => {
    calls.push(page ?? "first");
    return pages.shift();
  }
});
registerHooks({ resolve(specifier, context, next) {
  const code = specifier.startsWith("npm:@supabase/") ? "export const createClient = globalThis.mockRefundClient"
    : specifier === "../play-billing/google.ts" ? "export const play = globalThis.mockRefundApi, productId = \"soundprint_pro_lifetime\"" : null;
  return code ? { shortCircuit: true, url: "data:text/javascript," + encodeURIComponent(code) } : next(specifier, context);
}});
await import("../functions/play-refunds/index.ts");
const send = body => handler(new Request("https://example.org", {
  method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify(body)
}));
test("reject unauthenticated and expired requests before querying Play", async () => {
  calls = []; allowed = false;
  assert.equal((await send({})).status, 401);
  assert.equal((await send({challenge})).status, 401);
  assert.deepEqual(calls, []);
});
test("only reconcile Google full voids, hash before RPC and follow pagination", async () => {
  calls = []; allowed = true; fail = false;
  pages = [{voidedPurchases:[{purchaseToken:"partial",voidedQuantity:1}],tokenPagination:{nextPageToken:"next"}},
    {voidedPurchases:[{purchaseToken:"google-token"}]}];
  const res = await send({challenge,purchaseToken:"untrusted"});
  assert.deepEqual(await res.json(), {checked:1,revoked:1,orders:0});
  assert.deepEqual(calls, ["first","next",[createHash("sha256").update("google-token").digest("hex")]]);
});
test("empty Google list does not remove any access, DB failure is retryable", async () => {
  calls = []; allowed = true; fail = true;
  pages = [{},{voidedPurchases:[{purchaseToken:"google-token"}]}];
  assert.deepEqual(await (await send({challenge})).json(), {checked:0,revoked:0,orders:0});
  assert.deepEqual(calls, ["first"]);
  assert.equal((await send({challenge})).status, 503);
});
test("order checks only act on a completed full refund", async () => {
  allowed = true; fail = false; due = [{order_ref:"GPA.11111111111"}];
  for (const state of ["PENDING_REFUND","PARTIALLY_REFUNDED","PROCESSED","REFUNDED"]) {
    orderState = state; pages = [{}]; calls = [];
    const res = await (await send({challenge})).json();
    assert.equal(res.orders, 1);
    assert.equal(res.revoked, state === "REFUNDED" ? 1 : 0);
    if (state === "REFUNDED") assert.deepEqual(calls[1], [createHash("sha256").update("order-token").digest("hex")]);
  }
});
