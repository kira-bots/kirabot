# Kira Android R8 / ProGuard keep rules (Issue #23)

# Kotlinx Serialization: keep serializers, companions, and @Serializable models
-keepattributes *Annotation*, InnerClasses, Signature
-keep,includedescriptorclasses class dev.kira.**$$serializer { *; }
-keepclassmembers class dev.kira.** {
    *** Companion;
}
-keepclasseswithmembers class dev.kira.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# SQLCipher Android JNI entry points
-keep class net.zetetic.** { *; }
-keep class net.sqlcipher.** { *; }
-dontwarn net.zetetic.**

# libsodium bindings + JNA (if present on classpath)
-keep class com.ionspin.kotlin.crypto.** { *; }
-keep class com.sun.jna.** { *; }
-keep class * implements com.sun.jna.** { *; }
-dontwarn com.sun.jna.**

# Ktor + OkHttp + Coroutines
-keep class io.ktor.** { *; }
-dontwarn io.ktor.**
-dontwarn okhttp3.**
-dontwarn okio.**
-keepnames class kotlinx.coroutines.internal.MainDispatcherFactory {}
-keepnames class kotlinx.coroutines.CoroutineExceptionHandler {}
-keepclassmembers class kotlinx.coroutines.** {
    volatile <fields>;
}

# SQLDelight generated queries and row types
-keep class dev.kira.core.database.db.** { *; }

# Koin reflection / factories
-keep class org.koin.** { *; }
