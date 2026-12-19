# Soundprint telemetry

Soundprint uses an optional OpenTelemetry tracing SDK. Collection is disabled by default and starts only after the user enables **Share anonymous diagnostics** in Settings.

## Cloudflare deployment

The dedicated `soundprint-telemetry` Worker receives bounded JSON span batches at `/telemetry/v1/spans` and writes aggregate timing/status dimensions to the `soundprint_telemetry` Workers Analytics Engine dataset.

- Binding: `SOUNDPRINT_TELEMETRY`
- Dataset: `soundprint_telemetry`
- Health check: `GET /health`
- Ingest: `POST /telemetry/v1/spans`

The receiver caps request bodies at 64 KiB and batches at 50 spans. It accepts a small operation allowlist and stores operation, status, span kind, platform and duration. It deliberately drops trace IDs, arbitrary attributes, exceptions, account identifiers, device identifiers, track metadata and file paths.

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
- Disabling diagnostics shuts down the SDK provider.
- Export runs through the OpenTelemetry batch processor, never on the playback/audio thread.
- Export failures are best-effort and must not interrupt playback or other app operations.
- Do not add song names, artists, file paths, listening history, authentication data or user identifiers to telemetry.
