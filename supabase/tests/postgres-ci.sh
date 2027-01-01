#!/usr/bin/env bash
# Local, disposable PostgreSQL cluster. Never connect to a linked Supabase project.
set -euo pipefail
cd "$(dirname "$0")/.."
if ! command -v initdb >/dev/null; then
  export PATH="$(pg_config --bindir):$PATH"
fi
tmp="$(mktemp -d)"
cleanup() {
  if [[ -f "$tmp/data/postmaster.pid" ]]; then pg_ctl -D "$tmp/data" -m fast stop; fi
  rm -rf "$tmp"
}
trap cleanup EXIT
# Bind only to loopback and require a random local password. This also works
# in development sandboxes that do not permit Unix-domain socket creation.
unset PGSERVICE PGSERVICEFILE PGOPTIONS PGHOSTADDR
export PGPASSWORD="$(openssl rand -hex 32)"
printf '%s\n' "$PGPASSWORD" > "$tmp/pass"
initdb -D "$tmp/data" --no-locale -E UTF8 -U postgres --auth-local=reject \
  --auth-host=scram-sha-256 --pwfile="$tmp/pass" > /dev/null
pg_ctl -D "$tmp/data" -l "$tmp/server.log" -o "-k '' -h 127.0.0.1 -p 58456" start
db() { psql -h 127.0.0.1 -p 58456 -U postgres -XqAt -v ON_ERROR_STOP=1 -d postgres "$@"; }
db < tests/bootstrap.sql
for migration in migrations/*.sql; do
  echo "Applying $migration to disposable database"
  db -1 -f - < "$migration"
done
db -f - < tests/account-consent.sql
db -f - < tests/play-billing.sql
db -f - < tests/selective_erasure.sql
db -1 -f - < tests/before-upgrade.sql
db -1 -f - < pending/edge_and_sync_guards.sql
db -1 -f - < tests/permissions.sql
# Exercise two actual concurrent connections. Keep the offer lock long enough
# for both claimants to compete for the final place.
claim="select public.claim_soundprint_founder_access('10000000-0000-4000-8000-000000000001')->>'claimed'"
db -c "update private.pro_founder_offer set capacity=1"
db -c "begin; select 1 from private.pro_founder_offer for update; select pg_sleep(2); commit" > /dev/null &
locker=$!
sleep 0.25
db -c "set role service_role; $claim" > "$tmp/a" & first=$!
db -c "set role service_role; $claim" > "$tmp/b" & second=$!
wait "$locker"
wait "$first"
wait "$second"
echo "Concurrent Founder responses: $(cat "$tmp/a") and $(cat "$tmp/b")"
[[ "$(cat "$tmp/a" "$tmp/b")" == $'true\ntrue' ]]
[[ "$(db -c 'select count(*) from private.pro_founder_claims')" == 1 ]]
[[ "$(db -c 'select count(*) from private.pro_entitlements')" == 1 ]]
echo "Concurrent Founder claims returned one durable grant"
# A transaction opened before another connection commits must see its newer grant.
# The psql client signals the test driver after establishing its transaction time.
db > "$tmp/older" <<SQL &
begin;
select now() \g /dev/null
\! touch "$tmp/started"
\! while test ! -f "$tmp/winner"; do sleep 0.05; done
set role service_role;
$claim;
commit;
SQL
older=$!
for ((n=0; n<200; n++)); do [[ -f "$tmp/started" ]] && break; sleep 0.05; done
[[ -f "$tmp/started" ]]
# Give the existing fixture grant a start time after the waiting transaction began.
db -c "update private.pro_entitlements set starts_at=clock_timestamp() where source='founder'"
touch "$tmp/winner"
wait "$older"
[[ "$(cat "$tmp/older")" == true ]]
echo "Older transaction recognized the committed Founder grant"
proof="set role service_role; select public.authorize_soundprint_action('delete','10000000-0000-4000-8000-000000000001','20000000-0000-4000-8000-000000000001',encode(sha256(convert_to('one@example.invalid','UTF8')),'hex'))"
db -c "${proof/\'delete\'/\'record\'}" | grep -qx 'allowed'
db -c "$proof" > "$tmp/c" & first=$!
db -c "$proof" > "$tmp/d" & second=$!
wait "$first"
wait "$second"
[[ "$(sort "$tmp/c" "$tmp/d")" == $'allowed\nverification_required' ]]
echo "Single-use OTP proof consumed exactly once"
