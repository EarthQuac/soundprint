import test from "node:test";
import assert from "node:assert/strict";
import { compare, localHistory } from "../compare-history.mjs";

test("historical SQL duplicates are preserved and never auto-remapped", () => {
  const local = localHistory();
  const repeated = local.filter(file => file.name === "remove_trial_residuals_from_pro_rpcs");
  assert.equal(repeated.length, 2);
  assert.equal(repeated[0].sha256, repeated[1].sha256);
  assert.equal(compare(repeated, repeated.slice(0, 1)).review[0].issue, "ambiguous_duplicate_sql");
  assert.equal(compare(local, local).matched.length, local.length);
});

test("distinguishes absent SQL evidence, hash changes, differing IDs and missing rows", () => {
  const [a, b] = localHistory();
  assert.equal(compare([a], [{ ...a, sha256: null }]).review[0].issue, "no_statement_evidence");
  assert.equal(compare([a], [{ ...a, sha256: b.sha256 }]).review[0].issue, "name_or_sql_differs");
  const shifted = compare([a], [{ ...a, version: b.version }]);
  assert.deepEqual(shifted.review.map(r => r.issue), ["matching_sql_different_id", "remote_only"]);
  assert.equal(compare([a], []).review[0].issue, "local_only");
  assert.throws(() => compare([a], [a, a]), /duplicate migration IDs/);
});
