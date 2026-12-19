# Soundprint telemetry

Soundprint uses an optional OpenTelemetry tracing SDK. Collection is disabled by default and starts only after the user enables **Share anonymous diagnostics** in Settings.

## Cloudflare deployment

The dedicated `soundprint-telemetry` Worker receives bounded JSON span batches at `/telemetry/v1/spans` and writes aggregate timing/status dimensions to the `soundprint_telemetry` Workers Analytics Engine dataset. The Android app instruments cached Pro-entitlement startup restoration, playback request dispatch, offline CLAP analysis, device and watched-folder scans, queued folder/file/URL imports, and lyrics search/discovery.

- Binding: `SOUNDPRINT_TELEMETRY`
- Dataset: `soundprint_telemetry`
- Health check: `GET /health`
- Ingest: `POST /telemetry/v1/spans`

The receiver caps request bodies at 64 KiB and batches at 50 spans. It accepts a small operation allowlist and stores operation, status, span kind, platform and duration. There is no IP-based rate limit: mobile carrier NAT can group many legitimate Soundprint users behind one address, so a blunt IP limit could block them. The payload-size and batch limits are enforced; revisit abuse controls if traffic warrants a per-install design that does not add a persistent device identifier. It deliberately drops trace IDs, arbitrary attributes, exceptions, account identifiers, device identifiers, track metadata and file paths.

Workers Analytics Engine is an aggregate time-series store, not a full-fidelity trace viewer. The current integration exports privacy-limited span measurements rather than retaining full distributed traces.

## Query example

```sql
SELECT blob1 AS operation, blob2 AS status, COUNT() AS samples,
       AVG(double1) AS average_duration_ms, MAX(double1) AS max_duration_ms
FROM soundprint_telemetry
WHERE timestamp > NOW() - INTERVAL '24' HOUR
GROUP BY operation, status
ORDER BY samples DESC
```

## Privacy and playback guarantees

- Opt-in is off by default.
- Disabling diagnostics shuts down the SDK provider and discards queued batches instead of flushing them after opt-out.
- Export runs through the OpenTelemetry batch processor, never on the playback/audio thread.
- Export failures are best-effort and must not interrupt playback or other app operations.
- Do not add song names, artists, file paths, listening history, authentication data or user identifiers to telemetry.

## Validation

The Android GitHub Actions workflow runs on pull requests to `main` and executes unit tests, debug APK assembly and Android test APK assembly. A live public Worker request could not be verified from the integration environment; deployment and the Analytics Engine binding were confirmed through the Cloudflare API. Do not treat successful deployment metadata as proof of end-to-end ingestion.
