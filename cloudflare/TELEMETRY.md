# Soundprint telemetry

Soundprint uses an optional OpenTelemetry tracing SDK. Collection is disabled by default and starts only after the user enables **Share anonymous diagnostics** in Settings.

## Cloudflare deployment

The dedicated `soundprint-telemetry` Worker receives bounded JSON span batches at `/telemetry/v1/spans` and writes aggregate timing/status dimensions to the `soundprint_telemetry` Workers Analytics Engine dataset. The Android app instruments cached Pro-entitlement startup restoration, playback request dispatch, offline CLAP analysis, device and watched-folder scans, queued folder/file/URL imports, and lyrics search/discovery.

- Binding: `SOUNDPRINT_TELEMETRY`
- Dataset: `soundprint_telemetry`
- Health check: `GET /health`
- Ingest: `POST /telemetry/v1/spans`
- Dashboard: `/dashboard`

The receiver caps request bodies at 64 KiB and batches at 50 spans. It accepts a small operation allowlist and stores operation, status, span kind, platform and duration. It deliberately drops trace IDs, arbitrary attributes, exceptions, account identifiers, device identifiers, track metadata and file paths.

## Viewing telemetry

Open `https://soundprint-telemetry.alphatichie.workers.dev/dashboard`. The dashboard uses the Cloudflare Workers Analytics Engine SQL API and does not store the API token. Your browser will ask for HTTP Basic authentication: enter `soundprint` as the username and a Cloudflare API token with **Account / Account Analytics / Read** permission as the password. The token is sent only to the dashboard Worker, which forwards it to Cloudflare's SQL API. Do not put the token in a URL or share it.

The dashboard shows total recorded operations, weighted average duration, error count, hourly activity, and operation/status breakdowns over 24 hours, 7 days or 30 days. It only displays aggregate measurements.

## Privacy and playback guarantees

- Opt-in is off by default.
- Disabling diagnostics shuts down the SDK provider and discards queued batches instead of flushing them after opt-out.
- Export runs through the OpenTelemetry batch processor, never on the playback/audio thread.
- Export failures are best-effort and must not interrupt playback or other app operations.
- Do not add song names, artists, file paths, listening history, authentication data or user identifiers to telemetry.

## Validation

The Android GitHub Actions workflow runs on pull requests to `main` and executes unit tests, debug APK assembly and Android test APK assembly. A live public Worker request still needs end-to-end verification after deployment. Analytics Engine stores aggregate measurements, not full-fidelity distributed traces.
