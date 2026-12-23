# Single R8 configuration for the release build (referenced by app/build.gradle.kts).

# ---- Keep rules for reflection, JNI and persisted class names ----
# Preserve metadata used by Kotlin reflection and kotlinx.serialization.
-keepattributes RuntimeVisibleAnnotations,RuntimeInvisibleAnnotations,AnnotationDefault,Signature,InnerClasses,EnclosingMethod

# Kotlin serialization generates serializer implementations and companion entry points.
-keep @kotlinx.serialization.Serializable class * { *; }
-keep class **$$serializer { *; }
-keepclassmembers class **$Companion { public ** serializer(...); }

# Future workers need the same persisted names and reflection constructor.
-keep,allowoptimization class digital.anchorstudio.soundprint.** extends androidx.work.ListenableWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}

# WorkManager instantiates workers by their persisted class names after process recreation.
-keep class digital.anchorstudio.soundprint.ClapMoodScanWorker { *; }
-keep class digital.anchorstudio.soundprint.TwinSenseScanWorker { *; }
-keep class digital.anchorstudio.soundprint.SoundprintMusicImportWorker { *; }

# ONNX Runtime bridges Java wrappers to native code through JNI.
-keep class ai.onnxruntime.** { *; }
-keepclasseswithmembernames,includedescriptorclasses class * { native <methods>; }

# WorkManager persists worker class names and reflectively recreates these workers after process death.
-keep class digital.anchorstudio.soundprint.ListeningStatsSyncWorker { *; }
-keep class digital.anchorstudio.soundprint.RoutineIntelligenceSyncWorker { *; }
-keep class digital.anchorstudio.soundprint.SoundprintIntelligenceWorker { *; }

# Jaudiotagger discovers format readers and tag implementations reflectively.
-keep class org.jaudiotagger.** { *; }

# ---- Missing-class suppressions ----
# Narrow suppressions for optional classes absent from the Android runtime classpath.
# Generated from the R8 missing-class report for the release build on 13970edd.
-dontwarn com.google.auto.value.AutoValue
-dontwarn com.google.auto.value.AutoValue$Builder
-dontwarn io.opentelemetry.api.incubator.ExtendedOpenTelemetry
-dontwarn io.opentelemetry.api.incubator.common.ContextAttributes
-dontwarn io.opentelemetry.api.incubator.config.ConfigProvider
-dontwarn io.opentelemetry.api.incubator.logs.ExtendedLogger
-dontwarn io.opentelemetry.api.incubator.metrics.BoundDoubleHistogram
-dontwarn io.opentelemetry.api.incubator.metrics.BoundLongCounter
-dontwarn io.opentelemetry.api.incubator.metrics.BoundLongUpDownCounter
-dontwarn io.opentelemetry.api.incubator.metrics.ExtendedDoubleGaugeBuilder
-dontwarn io.opentelemetry.api.incubator.metrics.ExtendedDoubleHistogram
-dontwarn io.opentelemetry.api.incubator.metrics.ExtendedDoubleHistogramBuilder
-dontwarn io.opentelemetry.api.incubator.metrics.ExtendedLongCounter
-dontwarn io.opentelemetry.api.incubator.metrics.ExtendedLongCounterBuilder
-dontwarn io.opentelemetry.api.incubator.metrics.ExtendedLongGaugeBuilder
-dontwarn io.opentelemetry.api.incubator.metrics.ExtendedLongUpDownCounter
-dontwarn io.opentelemetry.api.incubator.metrics.ExtendedLongUpDownCounterBuilder
-dontwarn io.opentelemetry.api.incubator.trace.ExtendedSpanBuilder
-dontwarn io.opentelemetry.api.incubator.trace.ExtendedTracer
