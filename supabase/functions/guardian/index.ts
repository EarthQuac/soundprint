import { client, guarded, perMinute, reply } from "../_shared/request.ts";

const uuid = /^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/;
const address = (s: unknown) => typeof s === "string" && s.length <= 254 &&
  /^[^\s@<>;,]+@[^\s@<>;,]+\.[^\s@<>;,]+$/.test(s) ? s.trim().toLowerCase() : "";
const allowMail = perMinute(20);
const reviewPage = "https://soundprint.anchorstuds.com/guardian";

Deno.serve(guarded(async (_req, body, signal) => {
  const bad = () => reply(400, { error: "invalid_request" });
  const action = body.action;
  if (typeof action !== "string" || !["send","cancel","status","approve","decline"].includes(action)) return bad();
  const decision = action === "approve" || action === "decline";
  const id = decision ? body.token : body.request;
  if (typeof id !== "string" || !uuid.test(id)) return bad();
  const child = address(body.child), guardian = address(body.guardian);
  const key = Deno.env.get("RESEND_API_KEY"), from = Deno.env.get("GUARDIAN_FROM");
  if (action === "send") {
    if (!child || !guardian || child === guardian) return bad();
    if (!key || !from) return reply(503,{error:"mail_unavailable"});
    if (!allowMail()) return reply(429,{error:"wait"});
    // Check the public page before creating or replacing a one-use link.
    const page = await fetch(reviewPage, { signal, redirect:"error", cache:"no-store" });
    if (!page.ok || !(await page.text()).includes("/functions/v1/guardian")) {
      return reply(503,{error:"review_unavailable"});
    }
  }
  const admin = client(Deno.env.get("SUPABASE_URL")!,Deno.env.get("SUPABASE_SERVICE_ROLE_KEY")!,signal);
  const token = crypto.randomUUID();
  const {data,error} = await admin.rpc("guardian_action",{
    op:action, handle:id, child, guardian, link:token
  });
  if (error) return reply(503,{error:"unavailable"});
  if (data === "limited") return reply(429,{error:"wait"});
  if (action === "send" && data === "waiting") {
    const response = await fetch("https://api.resend.com/emails",{
      method:"POST",signal,redirect:"error",
      headers:{"Content-Type":"application/json",Authorization:"Bearer "+key},
      body:JSON.stringify({from,to:[guardian],subject:"Review a SoundPrint account request",
        text:"Someone using "+child+" asked you to approve a SoundPrint account as their parent or guardian. Review the request within 24 hours. Opening the link does not approve it. If you don’t know them, ignore this email.\n\n"+reviewPage+"#"+token})
    });
    if (!response.ok) return reply(503,{error:"mail_unavailable"});
  }
  return reply(200,{state:data});
}));
