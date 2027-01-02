// Execute the actual handlers with a mocked SDK boundary. No network or real credentials.
import test, { beforeEach } from "node:test";
import assert from "node:assert/strict";
import { registerHooks } from "node:module";
import { execFileSync } from "node:child_process";
import { fileURLToPath } from "node:url";
import worker from "../../cloudflare/worker.js";

const account = "10000000-0000-4000-8000-000000000001";
const session = "20000000-0000-4000-8000-000000000001";
const user = { id: account, email: "test@example.invalid", email_confirmed_at: "2026-01-01T00:00:00Z" };
const token = (sub = account, session_id = session) =>
  "header." + Buffer.from(JSON.stringify({ sub, session_id })).toString("base64url") + ".signature";
const verify = { action: "verify", email: user.email, token: "123456" };
const deletion = { action: "delete", confirmation: "SOUNDPRINT/DELETE" };
const snapshots = {
  founder_offer_enabled: true, founder_capacity: 100, founder_remaining: 27,
  has_pro: true, source: "founder", expires_at: null, server_now: "2026-12-18T10:30:00Z",
};

let sdk, calls, handler, options;
globalThis.Deno = {
  env: { get: name => name === "SUPABASE_URL" ? "https://unit.invalid" : "test-only" },
  serve: fn => { handler = fn; },
};
globalThis.createMockClient = (_url, _key, opts) => {
  options = opts;
  return sdk;
};
registerHooks({
  resolve(specifier, context, next) {
    if (specifier === "npm:jose@6.1.3") {
      return { shortCircuit: true, url: "data:text/javascript,export const createRemoteJWKSet=()=>({}),jwtVerify=async t=>t==='verified'?{payload:{sub:'real-sub',email:'test@example.invalid',email_verified:true}}:null" };
    }
    if (specifier === "npm:@supabase/supabase-js@2.120.1") {
      return { shortCircuit: true, url: "data:text/javascript,export const createClient = globalThis.createMockClient" };
    }
    return next(specifier, context);
  },
});
await import("../functions/delete-account/index.ts");
const remove = handler;
await import("../functions/account-consent/index.ts");
const consent = handler;
await import("../functions/soundprint-pro/index.ts");
const pro = handler;
await import("../functions/request-password-reset/index.ts");
const reset = handler;
const { perMinute } = await import("../functions/_shared/request.ts");

beforeEach(() => {
  calls = [];
  sdk = {
    auth: {
      getUser: async () => ({ data: { user } }),
      verifyOtp: async () => { calls.push("otp"); return { data: { user, session: {} } }; },
      signOut: async ({ scope }) => { calls.push("cleanup:" + scope); return {}; },
      resetPasswordForEmail: async () => { calls.push("reset"); return {}; },
      admin: { deleteUser: async id => { calls.push("delete:" + id); return {}; } },
    },
    rpc: async (fn, args) => {
      calls.push([fn, args]);
      switch (fn) {
        case "account_consent_current": return { data: true };
        case "authorize_soundprint_action": return { data: "allowed" };
        case "get_soundprint_pro_status": return { data: snapshots };
        case "consume_password_reset_rate_limit": return { data: true };
        case "claim_soundprint_founder_access": return { data: { claimed: true } };
        default: throw new Error("Unexpected RPC");
      }
    },
  };
});

const send = (run, body, jwt = token(), extra = {}) => run(new Request("https://unit.invalid", {
  method: "POST", body: JSON.stringify(body),
  headers: { "Content-Type": "application/json", ...(jwt && { Authorization: "Bearer " + jwt }) },
  ...extra,
}));

test("all endpoints reject invalid JSON, content types, malformed UTF-8 and streamed overflow", async () => {
  for (const fn of [pro, reset, remove]) {
    for (const payload of [null, false, [], "hello"]) assert.equal((await send(fn, payload)).status, 400);
    assert.equal((await send(fn, {}, null, { body: "{" })).status, 400);
    assert.equal((await send(fn, {}, null, { body: Uint8Array.of(0xff) })).status, 400);
    assert.equal((await send(fn, {}, null, { headers: { "Content-Type": "text/plain" } })).status, 415);
    const stream = new ReadableStream({
      start(c) { c.enqueue(new Uint8Array(4096)); c.enqueue(new Uint8Array(1)); c.close(); },
    });
    const result = await send(fn, {}, null, { body: stream, duplex: "half" });
    assert.equal(result.status, 413);
    assert.equal(result.headers.get("cache-control"), "no-store");
    assert.equal((await fn(new Request("https://unit.invalid"))).status, 405);
    assert.equal((await fn(new Request("https://unit.invalid", { method: "OPTIONS" }))).status, 200);
  }
  assert.deepEqual(calls, []);
});

test("public availability only exposes totals, authenticated status only exposes personal fields", async () => {
  const availability = await send(pro, { action: "founder-availability", p_user_id: account }, null);
  assert.deepEqual(await availability.json(), {
    ok: true, availability: { founder_offer_enabled: true, founder_capacity: 100, founder_remaining: 27 },
  });
  assert.equal(calls[0][1].p_user_id, null);
  assert.equal((await send(pro, { action: "status" }, null)).status, 401);
  const status = await send(pro, { action: "status", user_id: "wrong" });
  assert.deepEqual(await status.json(), {
    ok: true, status: { has_pro: true, source: "founder", expires_at: null, server_now: snapshots.server_now },
  });
  assert.equal(calls.at(-1)[1].p_user_id, account);
  assert.equal(options.auth.persistSession, false);
  assert.equal(options.auth.autoRefreshToken, false);
});

test("invalid status is unavailable, never a fabricated free entitlement or empty offer", async () => {
  sdk.rpc = async name => ({ data: name === "authorize_soundprint_action" ? "allowed" : name === "account_consent_current" ? true : {} });
  for (const action of ["status", "founder-availability", "claim-founder"]) {
    assert.equal((await send(pro, { action })).status, 503);
  }
});

test("reject changed session, malformed token, unverified identity and account spoofing", async () => {
  for (const bad of [null, "invalid", token("someone-else"), token(account, "bad"), "a".repeat(9000)]) {
    assert.equal((await send(remove, deletion, bad)).status, 401);
    assert.equal((await send(pro, { action: "claim-founder" }, bad)).status, 401);
  }
  sdk.auth.getUser = async () => ({ data: { user: { ...user, email_confirmed_at: null } } });
  assert.equal((await send(pro, { action: "claim-founder" })).status, 403);
  assert.equal((await send(remove, verify)).status, 403);
  assert.deepEqual(calls, []);
});

test("provider outages don't masquerade as invalid sessions", async () => {
  sdk.auth.getUser = async () => ({ data: { user: null }, error: { status: 503 } });
  assert.equal((await send(pro, { action: "status" })).status, 503);
  assert.equal((await send(remove, deletion)).status, 503);
});

test("rate limits stop claims, verification, deletion and recovery before mutation", async () => {
  sdk.rpc = async name => ({ data: name === "consume_password_reset_rate_limit" ? false : "rate_limited" });
  for (const [fn, payload] of [[pro, { action: "claim-founder" }], [remove, verify], [remove, deletion], [reset, { email: user.email }]]) {
    assert.equal((await send(fn, payload)).status, 429);
  }
  assert.deepEqual(calls, []);
  const admit = perMinute(2);
  assert.deepEqual([admit(), admit(), admit()], [true, true, false]);
});

test("claim never accepts client-selected identity", async () => {
  const response = await send(pro, { action: "claim-founder", user_id: "other" });
  assert.equal(response.status, 200);
  assert.deepEqual(calls.at(-1), ["claim_soundprint_founder_access", { p_user_id: account }]);
});

test("OTP verification binds account and session, closes the temporary session, then records the proof", async () => {
  assert.equal((await send(remove, { ...verify, email: "wrong@example.invalid" })).status, 403);
  assert.equal((await send(remove, { ...verify, token: "1234" })).status, 400);
  const response = await send(remove, verify);
  assert.deepEqual(await response.json(), { success: true, verified: true, expires_in_seconds: 600 });
  assert.deepEqual(calls.map(c => typeof c === "string" ? c : c[1].p_action), ["verify", "otp", "cleanup:local", "record"]);
  for (const [, args] of calls.filter(Array.isArray)) {
    assert.equal(args.p_session_id, session);
    assert.equal(args.p_user_id, account);
    assert.match(args.p_email_hash, /^[0-9a-f]{64}$/);
  }
});

test("mismatched OTP account and absent proof cannot delete", async () => {
  sdk.auth.verifyOtp = async () => ({ data: { user: { ...user, id: "other" }, session: {} } });
  assert.equal((await send(remove, verify)).status, 400);
  assert.equal(calls.length, 2);
  assert.equal((await send(remove, { action: "delete", confirmation: "yes" })).status, 400);
  sdk.rpc = async () => ({ data: "verification_required" });
  assert.equal((await send(remove, deletion)).status, 401);
  assert.equal(calls.length, 2);
});

test("only successful proof consumption permits delete; never claim deletion after failure", async () => {
  const response = await send(remove, { ...deletion, user_id: "other" });
  assert.equal((await response.json()).success, true);
  assert.equal(calls[0][1].p_action, "delete");
  assert.equal(calls[1], "delete:" + account);
  sdk.auth.admin.deleteUser = async () => ({ error: { message: "private detail" } });
  const failed = await send(remove, deletion);
  assert.equal(failed.status, 503);
  assert.doesNotMatch(await failed.text(), /private detail|success/);
});

test("recovery admission uses a keyed hash, reports provider failure and never echoes details", async () => {
  assert.equal((await send(reset, { email: "invalid" })).status, 400);
  assert.equal((await send(reset, { email: user.email })).status, 200);
  assert.match(calls[0][1].p_email_hash, /^[0-9a-f]{64}$/);
  assert.equal(calls[1], "reset");
  sdk.auth.resetPasswordForEmail = async () => ({ error: { message: user.email } });
  const failed = await send(reset, { email: user.email });
  assert.equal(failed.status, 503);
  assert.doesNotMatch(await failed.text(), /sent|example.invalid/);
});

test("cancellation interrupts an unfinished upload and releases all eight isolate slots", async () => {
  const controller = new AbortController();
  const blocked = Array.from({ length: 8 }, () => send(remove, {}, null, {
    body: new ReadableStream({}), signal: controller.signal, duplex: "half",
  }));
  assert.equal((await send(remove, verify)).status, 429);
  controller.abort();
  for (const response of await Promise.all(blocked)) assert.equal(response.status, 504);
  assert.equal((await send(remove, verify)).status, 200);
});

test("web deletion uses direct Auth requests and checks server proof before confirmation", async () => {
  const response = await worker.fetch(new Request("https://unit.invalid/account-deletion"),
    { SUPABASE_URL: "https://auth.invalid", SUPABASE_PUBLISHABLE_KEY: "test-only" });
  const html = await response.text();
  assert.equal(response.status, 200);
  assert.ok(!html.includes('src="https://esm.sh') && !html.includes('from "https://esm.sh'));
  assert.ok(html.includes('/auth/v1/verify') && html.includes('href="/data-deletion"'));
  assert.match(html, /proof\?\.verified !== true/);
  assert.match(html, /proof\?\.expires_in_seconds !== 600/);
  assert.equal(response.headers.get("cache-control"), "no-store");
});

await import("../functions/manage-data/index.ts");
const manage = handler;
test("selective erasure refuses account deletion, missing proof and invalid choices",async()=>{
  for(const categories of [[],["account"],["history","history"],["all"],["unknown"]]){
    assert.equal((await send(manage,{...verify,categories})).status,400);
  }
  assert.equal((await send(manage,{action:"erase",categories:["history"],confirmation:"DELETE DATA"})).status,400);
  assert.equal((await send(manage,deletion)).status,400);
  assert.deepEqual(calls,[]);
});
test("data proof uses verified identity and original session and never calls deleteUser",async()=>{
  sdk.rpc=async(fn,args)=>{
    assert.equal(fn,"manage_soundprint_data");
    assert.equal(args.p_user,account);
    assert.equal(args.p_session,session);
    assert.deepEqual(args.p_categories,["history","profile"]);
    if(args.p_action==="record") return {data:{proof:session}};
    assert.equal(args.p_proof,session);
    return {data:{owner:account,history:123,routines:0,profile:123}};
  };
  const categories=["profile","history"];
  const result=await send(manage,{...verify,categories});
  assert.equal(result.status,200);
  const {proof}=await result.json();
  assert.equal((await send(manage,{action:"erase",categories,proof,confirmation:"DELETE DATA"})).status,200);
  assert.deepEqual(calls,["otp","cleanup:local"]);
  sdk.auth.verifyOtp=async()=>({data:{user:{...user,id:session},session:{}}});
  assert.equal((await send(manage,{...verify,categories})).status,400);
});

// Exercise the script the Worker actually returns, with a synthetic clock and no external connections.
async function deletionBrowser(dataOnly, firstStatus = 200, validProof = true) {
  const path = dataOnly ? "/data-deletion" : "/account-deletion";
  const page = await worker.fetch(new Request("https://unit.invalid" + path),
    { SUPABASE_URL: "https://auth.invalid", SUPABASE_PUBLISHABLE_KEY: "test" });
  const html = await page.text();
  assert.equal(page.status, 200);
  assert.equal(page.headers.get("cache-control"), "no-store");
  assert.ok(!html.includes(dataOnly ? "/functions/v1/delete-account" : "/functions/v1/manage-data"));
  const elements = Object.fromEntries([...html.matchAll(/ id="([^"]+)"/g)].map(([, id]) =>
    [id, { value: "", focus() {}, replaceChildren() {}, append() {} }]));
  const choices = [...html.matchAll(/value="([^"]+)" data-choice="([^"]+)"/g)].map(([, value, choice]) =>
    ({ value, dataset: { choice }, checked: false }));
  const dom = {
    getElementById: id => elements[id], querySelectorAll: () => choices, createElement: () => ({})
  };
  const requests = [];
  const request = async (url, init) => {
    const body = JSON.parse(init.body || "{}");
    requests.push({ url, body, headers: init.headers });
    if (url.includes("/otp")) return { status: firstStatus, ok: firstStatus === 200 };
    const response = url.endsWith("/verify") ? { user, access_token: "temporary" }
      : body.action === "verify" ? (validProof ? { success: true, verified: true, proof: session,
          expires_in_seconds: dataOnly ? 300 : 600 } : { success: true })
      : { success: true, owner: user.id, categories: body.categories };
    return { status: 200, ok: true, json: async () => response };
  };
  let now = 10000, tick;
  const script = html.match(/<script>([\s\S]*?)<\/script>/)[1];
  new Function("window", "document", "fetch", "setInterval", "Date", script)(
    { addEventListener() {} }, dom, request, fn => { tick = fn; }, { now: () => now });
  const submit = async () => {
    elements.flow.onsubmit({ preventDefault() {} });
    await new Promise(resolve => setImmediate(resolve));
  };
  if (dataOnly) {
    assert.equal(elements.next.disabled, true);
    elements.all.checked = true;
    elements.all.onchange();
  }
  elements.email.value = user.email;
  await submit();
  assert.equal(requests[0].body.create_user, false);
  assert.equal(elements.heading.textContent, "Check your email");
  if (firstStatus !== 200) return;
  elements.code.value = "123456";
  await submit();
  assert.equal(elements.next.disabled, true);
  now += 60000;
  tick();
  await submit();
  assert.ok(decodeURIComponent(requests[0].url).endsWith(path));
  assert.ok(decodeURIComponent(requests.at(-1).url).endsWith(path + "?step=confirm"));
  elements.code.value = "234567";
  await submit();
  assert.equal(requests.at(-1).body.action, "verify");
  assert.equal(requests.at(-1).headers.Authorization, "Bearer temporary");
  assert.equal(elements.review.hidden, !validProof);
  if (!validProof) return;
  elements.phrase.value = dataOnly ? "SOUNDPRINT/DELETE" : "DELETE DATA";
  elements.phrase.oninput();
  assert.equal(elements.next.disabled, true);
  elements.phrase.value = dataOnly ? "DELETE DATA" : "SOUNDPRINT/DELETE";
  elements.phrase.oninput();
  await submit();
  assert.equal(elements.done.hidden, false);
  const final = requests.at(-2).body;
  assert.equal(final.action, dataOnly ? "erase" : "delete");
  if (dataOnly) {
    assert.deepEqual(final.categories, ["history", "profile", "routines"]);
    assert.equal(final.proof, session);
  }
  assert.ok(requests.at(-1).url.endsWith("/logout?scope=local"));
}

test("web select all requires two codes then a separate phrase and keeps the account", () => deletionBrowser(true));
test("web account confirmation uses its own route and phrase", () => deletionBrowser(false));
test("web refuses incomplete verification responses", () => deletionBrowser(true, 200, false));
test("web shows the same first step for an unregistered address", () => deletionBrowser(false, 422));

test("public privacy policy exposes every topic with working section links", async () => {
  const response = await worker.fetch(new Request("https://soundprint.anchorstuds.com/privacy"), {});
  assert.equal(response.status, 200);
  const html = await response.text();
  assert.match(html, /Effective 2 January 2027/);
  assert.doesNotMatch(html, /draft|under review/i);
  assert.match(html, /aged 13 and older/);
  assert.match(html, /purchase token/);
  assert.equal((html.match(/<h3>/g) || []).length, 23);
  const sections = [...html.matchAll(/<section id="([^"]+)"/g)].map(match => match[1]);
  assert.equal(new Set(sections).size, 8);
  for (const id of sections) assert.ok(html.includes('href="#' + id + '"'));
  for (const route of ["account-deletion", "data-deletion"]) {
    assert.ok(html.includes('href="/' + route + '"'));
  }
});

test("public terms use the chapter reader and distinguish Founder Access from Play billing", async () => {
  const response = await worker.fetch(new Request("https://soundprint.anchorstuds.com/terms"), {});
  assert.equal(response.status, 200);
  const html = await response.text();
  assert.match(html, /Terms of Service/);
  assert.match(html, /Effective 2 January 2027/);
  assert.doesNotMatch(html, /draft|under review/i);
  assert.match(html, /Google Play Billing/);
  assert.match(html, /aged 13 or older/);
  assert.match(html, /lifetime Pro access/);
  assert.match(html, /href="https:\/\/soundprint\.anchorstuds\.com\/privacy"/);
  assert.equal((html.match(/<h3>/g) || []).length, 26);
  for (const id of ["agreement", "library", "features", "account", "access", "billing", "conduct", "rights"]) {
    assert.ok(html.includes('href="#' + id + '"'));
    assert.ok(html.includes('<section id="' + id + '"'));
  }
});

test("recovery scripts are served inline with a fresh nonce and Supabase-only connections", async () => {
  const env = { SUPABASE_URL: "https://test.supabase.co", SUPABASE_PUBLISHABLE_KEY: "sb_publishable_test" };
  const fetchPage = () => worker.fetch(new Request("https://soundprint.anchorstuds.com/reset-password"), env);
  const response = await fetchPage();
  assert.equal(response.status, 200);
  const html = await response.text();
  const policy = response.headers.get("content-security-policy");
  const nonce = policy.match(/script-src 'nonce-([a-f0-9]+)';/)[1];
  assert.equal(html.match(/<script\b/g).length, 2);
  assert.equal(html.split('<script nonce="' + nonce + '"').length, 3);
  assert.doesNotMatch(html, /esm\.sh|fonts\.googleapis|fonts\.gstatic|<script[^>]*\bsrc=|__AUTH_SCRIPT__|__SUPABASE_CONFIG__/i);
  assert.ok(policy.endsWith("connect-src " + env.SUPABASE_URL));
  assert.equal(response.headers.get("referrer-policy"), "no-referrer");
  assert.equal(response.headers.get("cache-control"), "no-store");
  assert.notEqual((await fetchPage()).headers.get("content-security-policy"), policy);
  env.SUPABASE_PUBLISHABLE_KEY = "sb_secret_invalid";
  assert.equal((await fetchPage()).status, 503);
});

test("public homepage keeps recovery callbacks and policy links", async () => {
  const get = (path, method = "GET") => worker.fetch(new Request("https://soundprint.anchorstuds.com/" + path, { method }), {});
  const page = await get("");
  assert.equal(page.status, 200);
  const html = await page.text();
  assert.match(html, /Your music/);
  assert.match(html, /href="\/privacy"/);
  assert.match(html, /href="\/terms"/);
  assert.ok(page.headers.get("content-security-policy").includes("nonce-" + html.match(/nonce="([^"]+)"/)[1]));
  assert.equal((await get("?code=sample")).headers.get("location"), "https://soundprint.anchorstuds.com/reset-password?code=sample");
  assert.equal((await get("reset-password/")).headers.get("location"), "https://soundprint.anchorstuds.com/reset-password");
  assert.equal((await get("", "HEAD")).body, null);
  assert.equal((await get("", "POST")).status, 405);
});

test("consent uses verified identities, not supplied account ids", async () => {
  sdk.rpc = async (name, args) => { calls.push([name, args]); return { data: true }; };
  assert.equal((await send(consent, { action: "accept" }, null)).status, 401);
  assert.equal((await send(consent, { action: "google", token: "invalid" }, null)).status, 401);
  assert.deepEqual(calls, []);
  const proof = { revision: "2027-01-02", privacy: true, terms: true };
  assert.equal((await send(consent, { action: "google", token: "verified", sub: "other", proof }, null)).status, 200);
  assert.deepEqual(calls.pop(), ["google_signup_gate", { p_subject: "real-sub", p_email: user.email, p_proof: proof }]);
  assert.equal((await send(consent, { action: "accept", owner: "other", proof })).status, 200);
  assert.deepEqual(calls.pop(), ["accept_account_consent", { p_owner: account, p_proof: proof }]);
});

test("legacy accounts cannot use Pro until confirmed", async () => {
  sdk.rpc = async name => ({ data: name === "authorize_soundprint_action" ? "allowed" : false });
  for (const action of ["status", "claim-founder"]) {
    assert.equal((await send(pro, { action })).status, 403);
  }
});

test("Android, public pages and server consent share the release revision", () => {
  const check = fileURLToPath(new URL("../../scripts/check_policy_release.py", import.meta.url));
  execFileSync("python3", [check, "2027-01-02"]);
});

test("both public pages carry the same account, lifetime and closure terms", async () => {
  for (const route of ["privacy", "terms"]) {
    const html = await (await worker.fetch(new Request("https://soundprint.anchorstuds.com/" + route), {})).text();
    assert.doesNotMatch(html, /age range|adult confirmation/i);
    assert.doesNotMatch(html, /18 or older to create or use an account/);
    assert.match(html, /13 to 17 need approval from a parent or legal guardian/);
    assert.match(html, /Children under 13 cannot create accounts/);
    assert.match(html, /24 hours/);
    assert.match(html, /Lifetime means for as long as we offer SoundPrint Pro/);
    assert.match(html, /at least 60 days/);
    assert.match(html, /reasonable notice where practical/);
    assert.match(html, /Your local music stays with you/);
    assert.match(html, /Listening history, cloud sync and routine learning are optional and off by default\./);
    assert.doesNotMatch(html, /earlier versions|in updated versions|consent to overseas processing|separately consent to processing|ask separately for your consent/i);
    if (route === "privacy") assert.match(html, /Processing outside Zimbabwe/);
    assert.match(html, /Your statutory rights and refunds are unaffected/);
    if (route === "privacy") assert.match(html, /We aim to respond within 30 days/);
    else assert.match(html, /reasonable backups would have prevented the loss/);
  }
});

await import("../functions/guardian/index.ts");
const guardianHandler = handler;
test("guardian mail waits for an explicit decision and uses a separate link", async () => {
  const request = crypto.randomUUID();
  const body = { action:"send", request, child:"child@example.invalid",guardian:"guardian@example.invalid" };
  const originalFetch = globalThis.fetch;
  let mailed, link;
  sdk.rpc = async (fn,args) => {
    assert.equal(fn,"guardian_action");
    if (args.op==="send") {
      assert.equal(args.handle,request);
      link=args.link;
      return {data:"waiting"};
    }
    assert.equal(args.op,"approve");
    assert.equal(args.handle,link);
    return {data:"approved"};
  };
  globalThis.fetch = async (_url, options) => {
    if (_url === "https://soundprint.anchorstuds.com/guardian") return new Response("/functions/v1/guardian");
    mailed = JSON.parse(options.body);
    return new Response("{}");
  };
  try {
    assert.equal((await send(guardianHandler,{...body,guardian:body.child},null)).status,400);
    assert.equal((await send(guardianHandler,{...body,request:"invalid"},null)).status,400);
    assert.deepEqual(await (await send(guardianHandler,body,null)).json(),{state:"waiting"});
    assert.deepEqual(mailed.to,[body.guardian]);
    assert.ok(mailed.text.includes("/guardian#"+link));
    assert.ok(!mailed.text.includes(request));
    assert.equal((await send(guardianHandler,{action:"approve",request},null)).status,400);
    assert.deepEqual(await (await send(guardianHandler,{action:"approve",token:link},null)).json(),{state:"approved"});
  } finally {globalThis.fetch=originalFetch;}
});
test("missing guardian settings and rejected mail never report a successful send", async () => {
  const body = { action: "send", request: crypto.randomUUID(),
    child: "teen@example.invalid", guardian: "guardian@example.invalid" };
  const originalGet = Deno.env.get;
  const originalFetch = globalThis.fetch;
  const urls = [];
  globalThis.fetch = async url => {
    urls.push(url);
    return url === "https://soundprint.anchorstuds.com/guardian"
      ? new Response("/functions/v1/guardian")
      : new Response("private provider detail", {status: 403});
  };
  async function expectFailure() {
    const response = await send(guardianHandler, body, null);
    assert.equal(response.status, 503);
    assert.deepEqual(await response.json(), {error: "mail_unavailable"});
  }
  try {
    for (const missing of ["RESEND_API_KEY", "GUARDIAN_FROM"]) {
      Deno.env.get = name => name === missing ? undefined : originalGet(name);
      await expectFailure();
    }
    assert.deepEqual(urls, []);
    assert.deepEqual(calls, []);
    Deno.env.get = originalGet;
    sdk.rpc = async () => ({data: "waiting"});
    await expectFailure();
    assert.deepEqual(urls, ["https://soundprint.anchorstuds.com/guardian", "https://api.resend.com/emails"]);
  } finally {
    Deno.env.get = originalGet;
    globalThis.fetch = originalFetch;
  }
});
test("status and back cancellation never send mail",async()=>{
  const request=crypto.randomUUID();
  sdk.rpc=async (fn,args)=>{
    assert.equal(args.handle,request);
    return {data:args.op==="status"?"waiting":"canceled"};
  };
  for(const [action,state] of [["status","waiting"],["cancel","canceled"]])
    assert.deepEqual(await (await send(guardianHandler,{action,request},null)).json(),{state});
});
test("guardian landing page is private and requires a deliberate decision",async()=>{
  const r=await worker.fetch(new Request("https://soundprint.anchorstuds.com/guardian"),
    {SUPABASE_URL:"https://unit.invalid",SUPABASE_PUBLISHABLE_KEY:"sb_publishable_test"});
  assert.equal(r.headers.get("Cache-Control"),"no-store");
  assert.equal(r.headers.get("Referrer-Policy"),"no-referrer");
  const html=await r.text();
  assert.match(html,/Approve account/);
  assert.match(html,/Decline/);
  assert.match(html,/onclick=.*decide\("approve"\)/);
});

test("a missing review page never sends a broken link", async () => {
  const original = globalThis.fetch;
  const urls = [];
  globalThis.fetch = async url => { urls.push(url); return new Response("missing", {status:404}); };
  try {
    const r = await send(guardianHandler, {action:"send",request:crypto.randomUUID(),
      child:"teen@example.invalid",guardian:"parent@example.invalid"},null);
    assert.equal(r.status,503);
    assert.deepEqual(urls,["https://soundprint.anchorstuds.com/guardian"]);
    assert.deepEqual(calls,[]);
  } finally { globalThis.fetch = original; }
});

test("guardian page never embeds server credentials",async()=>{
  const r=await worker.fetch(new Request("https://soundprint.anchorstuds.com/guardian"),
    {SUPABASE_URL:"https://unit.invalid",SUPABASE_PUBLISHABLE_KEY:"sb_secret_fake"});
  assert.equal(r.status,503);
  assert.doesNotMatch(await r.text(), /sb_secret/);
});
test("Worker preserves both published SoundPrint credential associations",async()=>{
  const r=await worker.fetch(new Request("https://soundprint.anchorstuds.com/.well-known/assetlinks.json"),{});
  const [entry]=await r.json();
  assert.equal(entry.target.package_name,"com.anchorstudios.soundprint");
  assert.deepEqual(entry.target.sha256_cert_fingerprints,[
    "E5:A7:D9:56:F8:06:6C:C9:B7:7B:7E:0E:EF:86:4F:C0:2F:90:F3:01:EF:E2:18:7B:05:39:6E:B6:B5:B4:3C:E2",
    "50:11:32:2D:73:23:B4:F1:F6:63:CF:01:56:43:34:57:59:E2:A3:E9:67:6D:08:B7:34:67:A7:64:25:27:A5:40"
  ]);
});
