# Releasing selective data deletion

This feature has independent Android, Supabase and Cloudflare deployments. A successful Android build does not publish a Worker or apply SQL.

## Supabase

1. In the SoundPrint project, check the migration history for `selective_erasure`. Apply only [the selective erasure migration](../supabase/migrations/20261228220000_selective_erasure.sql) once. It requires the existing account_profiles, listening_history and routine_observations tables. Keep the private schema out of the exposed schemas.
2. Check that both private tables have row level security, both stale-upload triggers exist and only the service role can call `public.manage_soundprint_data` through PostgREST. The service key stays inside Supabase.
3. From the project root, use `supabase functions deploy manage-data --project-ref qyhueaxhxvmnblztrizg`. The [function](../supabase/functions/manage-data/index.ts) imports [request.ts](../supabase/functions/_shared/request.ts). Keep JWT verification enabled. Deploying the function before the SQL can interrupt sync.
4. In Auth URL configuration, retain all existing redirects and allow these exact web destinations, including the query strings.

   - `https://soundprint.anchorstuds.com/account-deletion`
   - `https://soundprint.anchorstuds.com/account-deletion?step=confirm`
   - `https://soundprint.anchorstuds.com/data-deletion`
   - `https://soundprint.anchorstuds.com/data-deletion?step=confirm`

5. In the **Magic Link** email template, use [the conditional HTML](../supabase/templates/magic-link.html). A short subject that works across all four redirects and ordinary sign-in is `SoundPrint verification code`. Keep the Confirm signup and password reset templates unchanged. Test delivery and wording with a disposable account.

## Cloudflare

The live `soundprint` Worker may have newer unrelated pages than [the repository copy](../cloudflare/worker.js). Save its current version and compare the source before deploying. Merge just the `deletionPage` renderer, the account and data routes and their trailing-slash redirects. Keep the live `htmlTemplate` for the brand image, other routes, headers, custom domain and existing public Supabase bindings. The new page expects `SUPABASE_URL` and `SUPABASE_PUBLISHABLE_KEY`. Never set a service key in the Worker.

Verify that both pages return 200 with no-store, that the select-all review lists three categories, and that a normal sign-in still uses the sign-in body. Check a non-deletion page against its prior version. Revert the Worker version if unrelated pages differ.

## Checks using disposable accounts only

- On the web, verify the first email, wait for the second code, then cancel. Data should remain. Submit the second code again in a fresh request and check that expired or reused proofs cannot erase anything.
- Choose only history. After the final phrase, the other account, routines, profile, membership and music files must remain. Reconnect a device with pending old events. Only new plays should sync.
- In Android Settings → Sensitive → Manage your data, review both account and shared-device choices. The signed-in account uses a fresh email code and typed confirmation. Confirm a single local category and check the remaining library before testing Select all.
- Account deletion is a separate choice and uses its own server function. A data proof cannot authorize account deletion.

The account reset markers contain timestamps scoped to the current account and cascade on account deletion. Device-only items must be cleared on each device. Existing exported backups are independent copies.
