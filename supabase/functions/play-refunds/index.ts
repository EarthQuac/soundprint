import { client, guarded, reply } from "../_shared/request.ts";
import { play, productId } from "../play-billing/google.ts";

const uuid = /^[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}$/i;

async function receiptHash(token: string) {
  if (typeof token !== "string" || !token) throw Error("Missing token");
  const digest = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(token));
  return Array.from(new Uint8Array(digest), b => b.toString(16).padStart(2, "0")).join("");
}

Deno.serve(guarded(async (_req, body, signal) => {
  const denied = () => reply(401, { error: "invalid_challenge" });
  if (typeof body.challenge !== "string" || !uuid.test(body.challenge)) return denied();
  const admin = client(Deno.env.get("SUPABASE_URL")!, Deno.env.get("SUPABASE_SERVICE_ROLE_KEY")!, signal);
  const claim = await admin.rpc("claim_play_refund_run", { p_challenge: body.challenge });
  if (claim.error) throw Error("Cannot authenticate run");
  if (claim.data !== true) return denied();

  // Only Google can supply evidence of a refund. Never trust order state from the request.
  const api = await play(signal);
  let page: string | undefined;
  let checked = 0;
  let revoked = 0;
  const apply = async (hashes: string[]) => {
    if (!hashes.length) return;
    const saved = await admin.rpc("reconcile_play_refunds", { p_hashes: hashes });
    if (saved.error || typeof saved.data !== "number") throw Error("Cannot reconcile receipts");
    checked += hashes.length;
    revoked += saved.data;
  };

  // For a receipt predating tracking, an operator can request one lookup with a fresh
  // run challenge. Require Google's product, order, full refund and matching token.
  const verifyOrder = async (id: string) => {
    const order = await api.order(id);
    if (order.orderId !== id || order.lineItems?.length !== 1 ||
        order.lineItems[0].productId !== productId) throw Error("Wrong order");
    if (order.state === "REFUNDED") await apply([await receiptHash(order.purchaseToken)]);
  };
  if (typeof body.orderId === "string" && /^GPA\.[0-9-]{10,64}$/.test(body.orderId)) {
    await verifyOrder(body.orderId);
    return reply(200, { checked, revoked });
  }

  // Keep below Google's daily and burst quotas even for repeated full scans.
  for (let i = 0; i < 15; i++) {
    const result = await api.voids(page);
    const rows = result.voidedPurchases ?? [];
    if (!Array.isArray(rows) || rows.length > 1000) throw Error("Invalid void page");
    const hashes: string[] = [];
    for (const row of rows) {
      if (row.voidedQuantity != null) continue; // Never infer full revocation from a partial refund.
      hashes.push(await receiptHash(row.purchaseToken));
    }
    await apply(hashes);
    const next = result.tokenPagination?.nextPageToken;
    if (!next) {
      const due = await admin.rpc("next_play_order_checks");
      if (due.error || !Array.isArray(due.data)) throw Error("Order checks unavailable");
      const results = await Promise.allSettled(due.data.map(row => verifyOrder(row.order_ref)));
      if (results.some(r => r.status === "rejected")) throw Error("Incomplete order refresh");
      return reply(200, { checked, revoked, orders: results.length });
    }
    if (typeof next !== "string" || page === next) throw Error("Invalid pagination");
    page = next;
  }
  throw Error("Play refund page limit exceeded");
}));
