# SoundPrint backend rollout

## Release gate

The local history contains two identical `remove_trial_residuals_from_pro_rpcs` files and three retired no-op files. Those facts cannot establish which versions the hosted project ran. Keep every existing migration intact. Do not run a database push, replay SQL or repair migration history based on a name or matching checksum alone.

1. With read access to the configured SoundPrint project, run `migration-evidence.sql` in a read-only session. Pass the resulting JSON array to `node supabase/compare-history.mjs` on standard input. It compares version, name and SHA-256 of the SQL after normalizing line endings and outer whitespace. No network access is needed for comparison. Exit 1 means review required. Exit 2 means unusable evidence.
2. Investigate every difference against the hosted definitions, applied statements and project history. SQL splitting, comments and the retired migrations can produce different hashes. Verify table ownership, grants, policies, exposed views, functions, triggers and Storage policies against the project before any rollout. Resolve discrepancies in source only when the evidence supports the mapping. Hosted history changes need explicit authorization.
3. After reconciliation, use `supabase migration new edge_and_sync_guards` locally for a fresh forward migration containing the reviewed `pending/edge_and_sync_guards.sql`. Update the disposable upgrade fixture to seed immediately before that migration and apply the file once. Test on a disposable Supabase installation before requesting rollout approval. The listening-history index may require a write maintenance window.
4. Only after separate approval, apply the migration before deploying the three Edge Functions. Pro and deletion fail closed without the new authorization RPC. Verify its privileges, Auth session fields, OTP behavior, reset delivery and the Android and web flows in staging. Deploy the web deletion page after the Edge handlers. Old account-wide verification stamps no longer grant deletion authority. A new OTP is required.

## Bounds and behavior

The three handlers accept JSON objects up to 4,096 bytes to accommodate the 320-character email limit even with JSON escapes. Bearer headers are limited to 8,192 characters. Each isolate accepts eight concurrent calls without waiting in a queue, with one upstream request at a time per caller. The overall 25-second timeout leaves five seconds before the Android 30-second read deadline. Handlers do not schedule retries. OTP verification creates a temporary Auth session which the function signs out locally.

Per account, database admission allows 60 status requests and six Founder claims per minute. Five OTP attempts and three deletion attempts are permitted in ten minutes, matching the proof lifetime. Proofs bind the account, email and live session. A failed deletion after consumption requires a new proof. The original password-reset budget remains one admission per minute and five per 24 hours per email, with cleanup limited to 100 stale records per admission. Coarse isolate budgets of 120 public availability requests and 60 reset requests per minute limit bursts on each isolate. They cannot enforce a distributed IP quota. Validate these budgets against real traffic before rollout.

## Local verification

Run `node --test supabase/tests/*.test.mjs` with Node 24. The Edge tests execute the actual handlers with the SDK boundary mocked. Run `bash supabase/tests/postgres-ci.sh` as an unprivileged user with PostgreSQL server tools, psql and OpenSSL installed. It starts and removes a disposable loopback cluster on port 58456. Its minimal Auth fixture exercises SQL and RLS, without reproducing the hosted Auth service or gateway.
