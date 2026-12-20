const MAX_BODY_BYTES = 64 * 1024;
const MAX_SPANS_PER_REQUEST = 50;
const ALLOWED_OPERATIONS = new Set([
  "app.startup", "playback.start", "library.import", "clap.analyze",
  "lyrics.lookup", "aura.process", "network.request"
]);
const ALLOWED_STATUSES = new Set(["ok", "error", "unset"]);
const ALLOWED_KINDS = new Set(["internal", "server", "client", "producer", "consumer"]);
const ACCOUNT_ID = "0f8266fb18b241bb1ca7a89b25b972a3";

function json(data, status = 200) {
  return new Response(JSON.stringify(data), {
    status,
    headers: {
      "Content-Type": "application/json; charset=utf-8",
      "Cache-Control": "no-store",
      "X-Content-Type-Options": "nosniff"
    }
  });
}

async function readLimitedBody(request) {
  const reader = request.body?.getReader();
  if (!reader) return "";
  const chunks = [];
  let size = 0;
  while (true) {
    const { done, value } = await reader.read();
    if (done) break;
    size += value.byteLength;
    if (size > MAX_BODY_BYTES) {
      await reader.cancel();
      return null;
    }
    chunks.push(value);
  }
  const body = new Uint8Array(size);
  let offset = 0;
  for (const chunk of chunks) {
    body.set(chunk, offset);
    offset += chunk.byteLength;
  }
  return new TextDecoder().decode(body);
}

async function receiveSpans(request, env) {
  if (request.method !== "POST") return json({ error: "method_not_allowed" }, 405);
  const contentType = (request.headers.get("content-type") || "").split(";")[0].trim().toLowerCase();
  if (contentType !== "application/json") return json({ error: "unsupported_media_type" }, 415);

  const raw = await readLimitedBody(request);
  if (raw === null) return json({ error: "payload_too_large" }, 413);
  let payload;
  try { payload = JSON.parse(raw); }
  catch { return json({ error: "invalid_json" }, 400); }

  if (!payload || !Array.isArray(payload.spans) ||
      payload.spans.length < 1 || payload.spans.length > MAX_SPANS_PER_REQUEST) {
    return json({ error: "invalid_span_batch" }, 400);
  }
  const dataset = env.SOUNDPRINT_TELEMETRY;
  if (!dataset || typeof dataset.writeDataPoint !== "function") {
    return json({ error: "telemetry_storage_unavailable" }, 503);
  }

  for (const span of payload.spans) {
    if (!span || typeof span !== "object") return json({ error: "invalid_span" }, 400);
    const rawName = typeof span.name === "string" ? span.name : "";
    const name = ALLOWED_OPERATIONS.has(rawName) ? rawName : "other";
    const status = ALLOWED_STATUSES.has(span.status) ? span.status : "unset";
    const kind = ALLOWED_KINDS.has(span.kind) ? span.kind : "internal";
    const durationMs = Number(span.durationMs);
    if (!Number.isFinite(durationMs) || durationMs < 0 || durationMs > 300_000) {
      return json({ error: "invalid_duration" }, 400);
    }
    try {
      dataset.writeDataPoint({
        blobs: [name, status, kind, "android"],
        doubles: [durationMs],
        indexes: ["soundprint"]
      });
    } catch {
      return json({ error: "telemetry_write_failed" }, 503);
    }
  }
  return json({ accepted: payload.spans.length }, 202);
}

function readDashboardToken(request) {
  const header = request.headers.get("Authorization") || "";
  if (!header.startsWith("Basic ")) return null;
  try {
    const decoded = atob(header.slice(6));
    const separator = decoded.indexOf(":");
    return separator < 0 ? null : decoded.slice(separator + 1);
  } catch {
    return null;
  }
}

function dashboardUnauthorized() {
  return new Response("Dashboard access requires a Cloudflare Account Analytics Read API token.", {
    status: 401,
    headers: {
      "WWW-Authenticate": 'Basic realm="Soundprint telemetry dashboard", charset="UTF-8"',
      "Cache-Control": "no-store",
      "Content-Type": "text/plain; charset=utf-8"
    }
  });
}

async function dashboardData(request, env) {
  const token = readDashboardToken(request);
  if (!token) return dashboardUnauthorized();

  const url = new URL(request.url);
  const range = url.searchParams.get("range") || "24h";
  const ranges = { "24h": "'24' HOUR", "7d": "'7' DAY", "30d": "'30' DAY" };
  if (!ranges[range]) return json({ error: "invalid_range" }, 400);

  const endpoint = "https://api.cloudflare.com/client/v4/accounts/" + (env.ACCOUNT_ID || ACCOUNT_ID) + "/analytics_engine/sql";
  const headers = { "Authorization": "Bearer " + token, "Content-Type": "text/plain" };
  const summarySql =
    "SELECT blob1 AS operation, blob2 AS status, COUNT() AS samples, " +
    "ROUND(AVG(double1), 1) AS average_duration_ms, MAX(double1) AS max_duration_ms " +
    "FROM soundprint_telemetry WHERE timestamp > NOW() - INTERVAL " + ranges[range] + " " +
    "GROUP BY operation, status ORDER BY samples DESC FORMAT JSON";
  const trendSql =
    "SELECT toStartOfHour(timestamp) AS hour, COUNT() AS samples, " +
    "ROUND(AVG(double1), 1) AS average_duration_ms " +
    "FROM soundprint_telemetry WHERE timestamp > NOW() - INTERVAL " + ranges[range] + " " +
    "GROUP BY hour ORDER BY hour FORMAT JSON";

  try {
    const [summaryResponse, trendResponse] = await Promise.all([
      fetch(endpoint, { method: "POST", headers, body: summarySql }),
      fetch(endpoint, { method: "POST", headers, body: trendSql })
    ]);
    if (!summaryResponse.ok || !trendResponse.ok) {
      return json({ error: "analytics_query_failed", status: summaryResponse.status !== 200 ? summaryResponse.status : trendResponse.status }, 502);
    }
    const [summary, trend] = await Promise.all([summaryResponse.json(), trendResponse.json()]);
    if (summary.success === false || trend.success === false) {
      return json({ error: "analytics_query_failed" }, 502);
    }
    return json({
      range,
      summary: summary.data || [],
      trend: trend.data || [],
      refreshedAt: new Date().toISOString()
    });
  } catch {
    return json({ error: "analytics_unavailable" }, 502);
  }
}

const DASHBOARD_HTML = `<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>Soundprint · Diagnostics</title>
<style>
:root{color-scheme:dark;--bg:#0c0e12;--panel:#151922;--line:#252c38;--muted:#8d98aa;--text:#edf1f7;--accent:#a5e36b;--red:#ff827c}
*{box-sizing:border-box}body{margin:0;background:var(--bg);color:var(--text);font:15px/1.5 Inter,ui-sans-serif,system-ui,-apple-system,sans-serif}
main{max-width:1120px;margin:auto;padding:36px 22px 64px}.top{display:flex;align-items:center;justify-content:space-between;gap:18px;flex-wrap:wrap}
.eyebrow{font-size:11px;letter-spacing:.16em;text-transform:uppercase;color:var(--accent);font-weight:700}
h1{font-size:30px;letter-spacing:-.04em;margin:5px 0}.sub{color:var(--muted);margin:0}
select,button{background:var(--panel);border:1px solid var(--line);color:var(--text);border-radius:9px;padding:10px 13px;font:inherit}
button{cursor:pointer}button:hover{border-color:var(--accent)}
.grid{display:grid;grid-template-columns:repeat(3,minmax(0,1fr));gap:14px;margin:28px 0}
.card,.section{background:var(--panel);border:1px solid var(--line);border-radius:14px;padding:19px}
.metric-label{font-size:12px;color:var(--muted)}.metric{font-size:27px;font-weight:700;letter-spacing:-.04em;margin-top:7px}
.section{margin-top:15px}.section-head{display:flex;align-items:center;justify-content:space-between;gap:12px;margin-bottom:15px}
h2{font-size:16px;margin:0}.hint{font-size:12px;color:var(--muted)}
table{width:100%;border-collapse:collapse;font-size:13px}th{text-align:left;color:var(--muted);font-weight:500;padding:10px 8px;border-bottom:1px solid var(--line)}
td{padding:12px 8px;border-bottom:1px solid var(--line)}tr:last-child td{border:0}.pill{display:inline-block;padding:3px 8px;border-radius:20px;background:#25301f;color:var(--accent);font-size:11px}
.pill.error{background:#392222;color:var(--red)}.chart{height:190px;display:flex;align-items:end;gap:5px;padding:12px 0 24px;overflow:hidden}
.bar-wrap{flex:1;min-width:3px;height:100%;display:flex;align-items:end;position:relative}.bar{width:100%;min-height:2px;background:var(--accent);border-radius:4px 4px 1px 1px;opacity:.85}
.bar-wrap span{position:absolute;top:calc(100% + 5px);left:50%;transform:translateX(-50%);font-size:9px;color:var(--muted);white-space:nowrap}
.empty{color:var(--muted);padding:25px 8px;text-align:center}.footer{color:var(--muted);font-size:12px;margin-top:18px}
@media(max-width:650px){main{padding:25px 14px}.grid{grid-template-columns:1fr;gap:9px}.metric{font-size:24px}.section{padding:13px;overflow-x:auto}table{min-width:520px}}
</style>
</head>
<body><main>
<header class="top"><div><div class="eyebrow">Soundprint · Cloud diagnostics</div><h1>Telemetry overview</h1><p class="sub">Anonymous app performance measurements. No listening history or track details.</p></div>
<div style="display:flex;gap:8px"><select id="range" aria-label="Time range"><option value="24h">Last 24 hours</option><option value="7d">Last 7 days</option><option value="30d">Last 30 days</option></select><button id="refresh">Refresh</button></div></header>
<div class="grid">
<div class="card"><div class="metric-label">Recorded operations</div><div class="metric" id="samples">—</div></div>
<div class="card"><div class="metric-label">Average duration</div><div class="metric" id="average">—</div></div>
<div class="card"><div class="metric-label">Reported errors</div><div class="metric" id="errors">—</div></div>
</div>
<section class="section"><div class="section-head"><h2>Activity over time</h2><span class="hint" id="trendHint">Hourly samples</span></div><div class="chart" id="chart"><div class="empty">Loading…</div></div></section>
<section class="section"><div class="section-head"><h2>Operations</h2><span class="hint">Grouped by operation and status</span></div>
<table><thead><tr><th>Operation</th><th>Status</th><th>Samples</th><th>Avg. duration</th><th>Max duration</th></tr></thead><tbody id="rows"><tr><td colspan="5" class="empty">Loading…</td></tr></tbody></table></section>
<p class="footer" id="updated">Waiting for data…</p>
</main>
<script>
const $=id=>document.getElementById(id);
function number(value){return Number(value||0).toLocaleString()}
function duration(value){return Number(value||0).toFixed(1)+" ms"}
function render(data){
 const rows=data.summary||[],trend=data.trend||[];
 const total=rows.reduce((n,r)=>n+Number(r.samples||0),0);
 const weighted=rows.reduce((n,r)=>n+Number(r.average_duration_ms||0)*Number(r.samples||0),0);
 const errors=rows.filter(r=>r.status==="error").reduce((n,r)=>n+Number(r.samples||0),0);
 $("samples").textContent=number(total);$("average").textContent=total?duration(weighted/total):"—";$("errors").textContent=number(errors);
 $("rows").innerHTML=rows.length?rows.map(r=>"<tr><td>"+String(r.operation||"other").replace(/[&<>"]/g,c=>({"&":"&amp;","<":"&lt;",">":"&gt;",'"':"&quot;"}[c]))+"</td><td><span class='pill "+(r.status==="error"?"error":"")+"'>"+r.status+"</span></td><td>"+number(r.samples)+"</td><td>"+duration(r.average_duration_ms)+"</td><td>"+duration(r.max_duration_ms)+"</td></tr>").join(""):"<tr><td colspan='5' class='empty'>No telemetry received in this period. Enable Share anonymous diagnostics in Soundprint and use the app.</td></tr>";
 const max=Math.max(1,...trend.map(r=>Number(r.samples||0)));
 $("chart").innerHTML=trend.length?trend.map((r,i)=>"<div class='bar-wrap'><div class='bar' style='height:"+Math.max(2,Number(r.samples||0)/max*100)+"%'></div>"+(i%Math.max(1,Math.ceil(trend.length/8))===0?"<span>"+new Date(r.hour).toLocaleDateString(undefined,{month:'short',day:'numeric'})+"</span>":"")+"</div>").join(""):"<div class='empty'>No activity yet for this period.</div>";
 $("updated").textContent="Updated "+new Date(data.refreshedAt).toLocaleString()+" · Data is aggregated in Cloudflare Analytics Engine.";
}
async function load(){
 $("refresh").disabled=true;$("updated").textContent="Refreshing…";
 try{const response=await fetch("/dashboard/data?range="+encodeURIComponent($("range").value),{cache:"no-store"});
 if(response.status===401){$("updated").textContent="Authentication required. Reload and enter your Account Analytics Read token.";return}
 const data=await response.json();if(!response.ok)throw new Error(data.error||"Query failed");render(data);
 }catch(e){$("updated").textContent="Couldn't load telemetry: "+e.message}
 finally{$("refresh").disabled=false}
}
$("refresh").addEventListener("click",load);$("range").addEventListener("change",load);load();
</script></body></html>`;

export default {
  async fetch(request, env) {
    const url = new URL(request.url);
    if (url.pathname === "/telemetry/v1/spans") return receiveSpans(request, env);
    if (url.pathname === "/health") {
      return request.method === "GET"
        ? json({ service: "soundprint-telemetry", status: "ok" })
        : json({ error: "method_not_allowed" }, 405);
    }
    if (url.pathname === "/" || url.pathname === "/dashboard" || url.pathname === "/dashboard/") {
      if (!readDashboardToken(request)) return dashboardUnauthorized();
      return new Response(DASHBOARD_HTML, {
        headers: { "Content-Type": "text/html; charset=utf-8", "Cache-Control": "no-store", "X-Content-Type-Options": "nosniff" }
      });
    }
    if (url.pathname === "/dashboard/data") {
      if (request.method !== "GET") return json({ error: "method_not_allowed" }, 405);
      return dashboardData(request, env);
    }
    return json({ error: "not_found" }, 404);
  }
};