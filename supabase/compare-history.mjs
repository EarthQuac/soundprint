// Offline, diagnostic only. No network, writes, migration replay or ledger edits.
import { createHash } from "node:crypto";
import { readdirSync, readFileSync } from "node:fs";

export function localHistory() {
  const directory = new URL("migrations/", import.meta.url);
  return readdirSync(directory).filter(file => file.endsWith(".sql")).sort().map(file => {
    const [, version, name] = /^(\d+)_(.+)\.sql$/.exec(file) ?? [];
    if (!version) throw new Error("Unrecognized migration file");
    const sql = readFileSync(new URL(file, directory), "utf8").replaceAll("\r\n", "\n")
      .replace(/^[ \t\r\n]+|[ \t\r\n]+$/g, "");
    return { version, name, sha256: createHash("sha256").update(sql).digest("hex") };
  });
}

export function compare(local, remote) {
  for (const group of [local, remote]) {
    if (!Array.isArray(group) || group.some(row => !row || typeof row.version !== "string" ||
      !/^\d+$/.test(row.version) || !(typeof row.name === "string" || row.name === null) ||
      !(row.sha256 === null || /^[0-9a-f]{64}$/.test(row.sha256))) ||
      new Set(group.map(row => row.version)).size !== group.length) {
      throw new Error("Missing fields, invalid hashes or duplicate migration IDs");
    }
  }
  const matched = [];
  const review = [];
  for (const file of local) {
    const live = remote.find(row => row.version === file.version);
    if (live) {
      if (live.sha256 && live.sha256 === file.sha256 && live.name === file.name) {
        matched.push(file.version);
      } else {
        review.push({ local: file.version, issue: live.sha256 ? "name_or_sql_differs" : "no_statement_evidence" });
      }
    } else {
      const candidates = remote.filter(row => row.sha256 && row.sha256 === file.sha256);
      review.push({
        local: file.version,
        issue: !candidates.length ? "local_only" :
          candidates.length > 1 || local.filter(row => row.sha256 === file.sha256).length > 1
            ? "ambiguous_duplicate_sql" : "matching_sql_different_id",
        candidates: candidates.map(row => row.version),
      });
    }
  }
  for (const live of remote) {
    if (!local.some(row => row.version === live.version)) review.push({ remote: live.version, issue: "remote_only" });
  }
  return { matched, review };
}

if (import.meta.main) {
  try {
    const result = compare(localHistory(), JSON.parse(readFileSync(0, "utf8")));
    console.log(JSON.stringify(result, null, 2));
    if (result.review.length) process.exitCode = 1;
  } catch {
    console.error("Cannot compare migration history. Supply the JSON array from migration-evidence.sql on stdin.");
    process.exitCode = 2;
  }
}
