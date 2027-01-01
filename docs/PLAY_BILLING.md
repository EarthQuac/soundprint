# Soundprint lifetime Pro rollout

The Android app requires a Soundprint account for purchases. Free playback is independent of Play Billing. Founder Access keeps its existing separate claim flow. Deleting the Soundprint account deletes its purchase binding. A new account cannot automatically take over the purchase, even if its email address matches.

## Play Console

1. Build the main branch with [SoundPrint Play tester AAB](https://github.com/EarthQuac/soundprint/actions/workflows/play-testers.yml). Confirm package `com.anchorstudios.soundprint`, version code 9 (raise it if already uploaded) and the merged `com.android.vending.BILLING` permission. Upload the signed bundle to internal testing. Do not distribute to production yet.
2. In Monetize with Play → Products → One-time products, create `soundprint_pro_lifetime` named **Soundprint Pro Lifetime**. Description — “Unlock Soundprint Pro features for life with one payment.” Configure one Buy option, ID `lifetime`, base USD 9.99. Review converted prices, countries and taxes. Disable multiple quantities and avoid rental options, extra offers or subscriptions. The client requires a single eligible offer. Make the option active for testing.
3. Add the purchasing Google account to both the testing track and License testing. Install from the Play opt-in link. Only use test payment methods for verification.

## Server configuration

The migration `20261230191708_play_lifetime.sql` and function `play-billing` run independently of the pending account-management changes. Keep the deployed migration history intact. The handler validates either a Supabase session or Google OIDC itself. Deploy the shared request module together with the handler.

1. Enable the [Google Play Android Developer API](https://developers.google.com/android-publisher/getting_started) in Google Cloud. Create a dedicated service account. Invite its email in Play Console under Users and permissions for Soundprint only. Grant View financial data, orders, and cancellation survey responses and Manage orders and subscriptions.
2. Store its complete JSON credential in [Supabase Edge Function secrets](https://supabase.com/dashboard/project/qyhueaxhxvmnblztrizg/functions/secrets) as `PLAY_SERVICE_ACCOUNT_JSON`. Never paste the credential into chat, Android resources, logs, or Git. Missing credentials block new checkout. An OAuth token alone cannot prove Play Console permissions. Test a full purchase.
3. Configure [real-time developer notifications](https://developer.android.com/google/play/billing/getting-ready) for one-time products and voided purchases. Create a Pub/Sub topic, grant Publisher on that topic to `google-play-developer-notifications@system.gserviceaccount.com`, and enter the full topic in Play Console. Use a wrapped authenticated push subscription. Use a dedicated push identity, grant the Pub/Sub service agent permission to mint its OIDC tokens, and set `PLAY_PUSH_EMAIL` in Supabase to the push identity email. Set both endpoint and audience to `https://qyhueaxhxvmnblztrizg.supabase.co/functions/v1/play-billing`. Send a test notification and check for HTTP 200. Monitor retries and dead letters. Keep RTDN enabled for immediate delivery. The scheduled worker also checks for missed refunds while the purchaser is offline.

## Refund reconciliation

Apply both January 1 refund migrations, deploy `play-refunds` with the shared request helper and Play client, then deploy `play-billing`. Run `supabase/ops/schedule_play_refunds.sql` as postgres only in the linked SoundPrint project. Confirm the scheduled function returns HTTP 200 and inspect the aggregate counts in the pg_net response. The job uses a 90-second single-use database challenge. Never put the service-role key in a cron command.

Every five minutes the worker rereads Google’s rolling 30-day full void list for one-time products. It also checks up to five active orders per run, oldest check first. New verified purchases and restores save Google's order reference on the private receipt. A completed full refund must match a stored purchase-token hash. No raw purchase tokens are retained. Founder access and other purchases remain independent. Account deletion cascades to receipts.

Check for non-200 responses, especially if the void list approaches 15 pages per run or calls time out. Increase capacity or add a persistent cursor before reaching that limit. For an older receipt missing its order reference, a trusted operator can include an `orderId` in a one-off challenged run. The worker independently verifies the order with Google. Do not edit grants manually.

## Release checks

- Run `node --test supabase/tests/*.test.mjs` with Node 24 and `bash supabase/tests/postgres-ci.sh` on a disposable PostgreSQL installation. Run Android unit tests and release compilation.
- Signed out, verify that tapping Buy or Restore opens sign-in and offline playback stays usable. Sign in with a free account. Verify local currency, purchase cancellation, declined payment, and pending → completed and pending → cancelled.
- Complete a license-test payment. Check Play order acknowledgement, a single lifetime entitlement, the Pro unlock and offline playback. Reinstall and restore with the same accounts. Switch Soundprint accounts and confirm the other account cannot claim that Play purchase.
- Refund **and revoke** the test order. Check successful push delivery and refresh online. Only the associated lifetime grant should be revoked. Check that a separate Founder grant still works. Test another purchase after refund.
- Keep production disabled until checkout, acknowledgement and refund delivery have passed. The purchase token is sent to Google for verification and only its hash is retained in the receipt table. Never log receipt bodies.
