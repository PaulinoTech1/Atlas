# Atlas R8 / ProGuard Hardening Rules
# Keeps LiteRT 2.3.2 Tensor G5 NPU bindings, Room, Kotlin Serialization, and ZXing intact while
# stripping verbose/debug Log calls in release builds.

-keep class com.google.ai.edge.litert.** { *; }
-dontwarn com.google.ai.edge.litert.**

-keep class dev.paulinotech.atlas.tpu.** { *; }
-keep class dev.paulinotech.atlas.acquisition.nfc.AtlasHceService { *; }

# Kotlin Serialization models (HceToken, TelemetryJson)
-keepattributes *Annotation*, InnerClasses
-keepclassmembers class kotlinx.serialization.json.** { *** Companion; }
-keepclasseswithmembers class kotlinx.serialization.json.** { kotlinx.serialization.KSerializer serializer(...); }
-keep,includedescriptorclasses class dev.paulinotech.atlas.**$$serializer { *; }
-keepclassmembers class dev.paulinotech.atlas.** { *** Companion; }

# Strip debug/verbose Logcat calls in release builds (MASVS-STORAGE)
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
}

# Strip Kotlin Intrinsics parameter-name strings in release bytecode (hardens jadx inspection)
-assumenosideeffects class kotlin.jvm.internal.Intrinsics {
    public static void checkNotNullParameter(java.lang.Object, java.lang.String);
    public static void checkNotNullExpressionValue(java.lang.Object, java.lang.String);
    public static void checkExpressionValueIsNotNull(java.lang.Object, java.lang.String);
}

# Redact developer source file names in release stack traces
-renamesourcefileattribute SourceFile

# SQLCipher JNI classes (full-database AES-256 encryption)
-keep class net.zetetic.database.** { *; }
-keep class net.zetetic.database.sqlcipher.** { *; }
