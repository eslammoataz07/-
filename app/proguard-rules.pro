# Add project specific ProGuard rules here.
# You can control the set of applied configuration files using the
# proguardFiles setting in build.gradle.
#
# For more details, see
#   http://developer.android.com/guide/developing/tools/proguard.html

# If your project uses WebView with JS, uncomment the following
# and specify the fully qualified class name to the JavaScript interface
# class:
#-keepclassmembers class fqcn.of.javascript.interface.for.webview {
#   public *;
#}

# Uncomment this to preserve the line number information for
# debugging stack traces.
#-keepattributes SourceFile,LineNumberTable

# If you keep the line number information, uncomment this to
# hide the original source file name.
#-renamesourcefileattribute SourceFile

# Room R8 / Proguard rules
-keep class * extends androidx.room.RoomDatabase { *; }
-keep @androidx.room.Entity class * { *; }
-keep @androidx.room.Dao interface * { *; }
-keep class * extends androidx.room.migration.Migration { *; }
-dontwarn androidx.room.paging.**
-keep class com.example.data.model.** { *; }

# WorkManager R8 / Proguard rules (CoroutineWorker & ListenableWorker reflective instantiation)
-keep class * extends androidx.work.ListenableWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}
-keep class * extends androidx.work.CoroutineWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}
-keep class * extends androidx.work.InputMerger {
    public <init>();
}
-keep class * extends androidx.work.WorkerFactory { *; }

# Jetpack Credentials, Google ID, and Google Play Services Auth / Drive OAuth rules
# (Also preserves exception simpleName values inspected by translateAuthThrowable)
-keep class androidx.credentials.** { *; }
-keep class com.google.android.libraries.identity.googleid.** { *; }
-keep class com.google.android.gms.auth.** { *; }
-keep class com.google.android.gms.common.api.ApiException { *; }
-keep class com.google.android.gms.common.api.ResolvableApiException { *; }
-keep class com.google.android.gms.common.api.Status { *; }
-dontwarn androidx.credentials.**
-dontwarn com.google.android.libraries.identity.googleid.**

# Jetpack Compose & Kotlin metadata rules
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod,SourceFile,LineNumberTable
-keep class androidx.compose.runtime.** { *; }
-keepclassmembers class * {
    @androidx.compose.runtime.Composable <methods>;
}
-keep class com.example.MatgariApp { *; }
-keep class com.example.MainActivity { *; }

# Cloud Sync Engine (Google Drive Peer-to-Peer Sync, Crypto, Models, Workers, Exceptions)
-keep class com.example.cloud.** { *; }

# Moshi rules
-keepclassmembers class * {
    @com.squareup.moshi.* <methods>;
}
-dontwarn com.squareup.moshi.**

# CameraX & ML Kit Barcode Scanning R8 / Proguard rules
-keep class com.google.mlkit.vision.barcode.** { *; }
-keep class com.google.android.gms.internal.mlkit_vision_barcode.** { *; }
-keep class androidx.camera.** { *; }
-dontwarn com.google.mlkit.**

# ProfileInstaller & JankStats R8 / Proguard rules
-keep class androidx.profileinstaller.** { *; }
-keep class androidx.metrics.performance.** { *; }
-dontwarn androidx.profileinstaller.**
-dontwarn androidx.metrics.performance.**

# Keep domain models, Room DAOs/database, and core app utility/worker classes for release/releaseLocal
-keep class com.example.domain.model.** { *; }
-keep class com.example.data.local.** { *; }
-keep class com.example.util.** { *; }


