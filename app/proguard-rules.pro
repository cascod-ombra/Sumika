# Sumika R8 rules. The rules that keep the extension API live in source-api/consumer-proguard.pro.

# Extensions are separate APKs compiled against the app's class and member names: renaming anything
# they can reach would break them only in release builds. Shrinking and optimisation stay on.
-dontobfuscate

# kotlinx.serialization models (store index, backups, download queue).
-keepattributes *Annotation*, InnerClasses
-keepclassmembers class io.github.cascodombra.sumika.** {
    *** Companion;
}
-keepclasseswithmembers class io.github.cascodombra.sumika.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# WorkManager instantiates workers by class name.
-keep class * extends androidx.work.ListenableWorker { <init>(android.content.Context, androidx.work.WorkerParameters); }

-dontwarn androidx.window.extensions.**
-dontwarn androidx.window.sidecar.**
