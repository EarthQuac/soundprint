package digital.anchorstudio.soundprint

import android.content.Context
import io.opentelemetry.api.common.AttributeKey
import io.opentelemetry.api.common.Attributes
import io.opentelemetry.api.trace.Span
import io.opentelemetry.api.trace.StatusCode
import io.opentelemetry.sdk.OpenTelemetrySdk
import io.opentelemetry.sdk.common.CompletableResultCode
import io.opentelemetry.sdk.resources.Resource
import io.opentelemetry.sdk.trace.SdkTracerProvider
import io.opentelemetry.sdk.trace.data.SpanData
import io.opentelemetry.sdk.trace.export.BatchSpanProcessor
import io.opentelemetry.sdk.trace.export.SpanExporter
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.TimeUnit
import org.json.JSONArray
import org.json.JSONObject

/**
 * Optional, privacy-limited OpenTelemetry tracing for Soundprint.
 *
 * Export runs on the SDK batch worker, never on the playback or UI thread. Only allowlisted
 * operation names, span status, kind and duration are sent. Trace IDs, attributes, exceptions,
 * user/account data, track metadata and file paths are omitted.
 */
internal object SoundprintTelemetry {
    private const val PREFS = "soundprint_telemetry"
    private const val ENABLED_KEY = "enabled"
    private const val ENDPOINT = "https://soundprint-telemetry.alphatichie.workers.dev/telemetry/v1/spans"

    private val lock = Any()
    @Volatile private var sdk: OpenTelemetrySdk? = null
    @Volatile private var collectionEnabled = false
    @Volatile private var tracer = io.opentelemetry.api.trace.TracerProvider.noop().get("soundprint")

    private val allowedOperations = setOf(
        "app.startup", "playback.start", "library.import", "clap.analyze",
        "lyrics.lookup", "aura.process", "network.request"
    )

    fun isEnabled(context: Context): Boolean =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(ENABLED_KEY, false)

    fun setEnabled(context: Context, enabled: Boolean) {
        val app = context.applicationContext
        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(ENABLED_KEY, enabled).apply()

        synchronized(lock) {
            // Set this before shutdown: BatchSpanProcessor flushes during shutdown, and
            // queued spans must be discarded rather than exported after the user opts out.
            collectionEnabled = enabled
            if (enabled) {
                if (sdk != null) return
                val resource = Resource.getDefault().merge(
                    Resource.create(
                        Attributes.builder()
                            .put(AttributeKey.stringKey("service.name"), "soundprint-android")
                            .put(AttributeKey.stringKey("service.version"), BuildConfig.VERSION_NAME)
                            .build()
                    )
                )
                val provider = SdkTracerProvider.builder()
                    .setResource(resource)
                    .addSpanProcessor(
                        BatchSpanProcessor.builder(CloudflareSpanExporter())
                            .setScheduleDelay(30, TimeUnit.SECONDS)
                            .setMaxQueueSize(128)
                            .setMaxExportBatchSize(50)
                            .setExporterTimeout(3, TimeUnit.SECONDS)
                            .build()
                    )
                    .build()
                val created = OpenTelemetrySdk.builder().setTracerProvider(provider).build()
                sdk = created
                tracer = created.getTracer("soundprint")
            } else {
                val previous = sdk
                sdk = null
                tracer = io.opentelemetry.api.trace.TracerProvider.noop().get("soundprint")
                previous?.getSdkTracerProvider()?.shutdown()
            }
        }
    }

    fun startSpan(operation: String): Span? {
        if (sdk == null) return null
        val safeName = operation.takeIf { it in allowedOperations } ?: "other"
        return runCatching { tracer.spanBuilder(safeName).startSpan() }.getOrNull()
    }

    fun <T> record(operation: String, block: () -> T): T {
        val span = startSpan(operation)
        return try {
            block()
        } catch (error: Throwable) {
            span?.recordException(error)
            span?.setStatus(StatusCode.ERROR)
            throw error
        } finally {
            span?.end()
        }
    }

    suspend fun <T> recordSuspend(operation: String, block: suspend () -> T): T {
        val span = startSpan(operation)
        return try {
            block()
        } catch (error: Throwable) {
            span?.recordException(error)
            span?.setStatus(StatusCode.ERROR)
            throw error
        } finally {
            span?.end()
        }
    }

    private class CloudflareSpanExporter : SpanExporter {
        override fun export(spans: MutableCollection<SpanData>): CompletableResultCode {
            if (!OnlineAccess.adult || !collectionEnabled || spans.isEmpty()) return CompletableResultCode.ofSuccess()
            var connection: HttpURLConnection? = null
            return try {
                val payload = JSONObject().put("spans", JSONArray().apply {
                    spans.forEach { span ->
                        val status = when (span.status.statusCode) {
                            StatusCode.ERROR -> "error"
                            StatusCode.OK -> "ok"
                            else -> "unset"
                        }
                        val kind = span.kind.name.lowercase(Locale.ROOT)
                        val durationMs = ((span.endEpochNanos - span.startEpochNanos).coerceAtLeast(0L)) / 1_000_000.0
                        val operation = span.name.takeIf { it in allowedOperations } ?: "other"
                        put(JSONObject()
                            .put("name", operation)
                            .put("status", status)
                            .put("kind", kind)
                            .put("durationMs", durationMs))
                    }
                })
                connection = (URL(ENDPOINT).openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 3_000
                    readTimeout = 3_000
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json")
                    setRequestProperty("Accept", "application/json")
                    setRequestProperty("Cache-Control", "no-store")
                }
                connection.outputStream.use {
                    it.write(payload.toString().toByteArray(StandardCharsets.UTF_8))
                }
                if (connection.responseCode in 200..299) CompletableResultCode.ofSuccess()
                else CompletableResultCode.ofFailure()
            } catch (_: Exception) {
                // Diagnostics are best-effort. Export failures never escape into app work.
                CompletableResultCode.ofFailure()
            } finally {
                connection?.disconnect()
            }
        }

        override fun flush(): CompletableResultCode = CompletableResultCode.ofSuccess()
        override fun shutdown(): CompletableResultCode = CompletableResultCode.ofSuccess()
    }
}
