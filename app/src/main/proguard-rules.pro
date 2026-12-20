# Preserve metadata used by Kotlin reflection and kotlinx.serialization.
-keepattributes RuntimeVisibleAnnotations,RuntimeInvisibleAnnotations,AnnotationDefault,Signature,InnerClasses,EnclosingMethod

# Kotlin serialization generates serializer implementations and companion entry points.
-keep @kotlinx.serialization.Serializable class * { *; }
-keep class **$$serializer { *; }
-keepclassmembers class **$Companion { public static ** serializer(...); }

# WorkManager instantiates workers by their persisted class names after process recreation.
-keep class digital.anchorstudio.soundprint.ClapMoodScanWorker { *; }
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
