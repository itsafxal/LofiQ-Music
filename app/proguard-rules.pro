# LofiQ ProGuard / R8 Optimization & Security Hardening Rules

# Preserve source debug metadata safely without exposing unused reflection targets
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod,Exceptions

# Strip debug-only logging calls cleanly in release builds
-assumenosideeffects class android.util.Log {
    public static int d(...);
    public static int v(...);
}

# Hilt / Dagger DI (including EntryPoint interfaces used by Workers/FCM/Widgets)
-keepclassmembers class * {
    @dagger.hilt.* <init>(...);
}
-keep @dagger.hilt.EntryPoint interface * { *; }
-keep class dagger.hilt.** { *; }
-keep class javax.inject.** { *; }

# WorkManager CoroutineWorker / ListenableWorker subclasses
-keep class * extends androidx.work.ListenableWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}

# Jetpack Compose & Adaptive Navigation State Models
-keepclassmembers class * implements android.os.Parcelable {
    public static final ** CREATOR;
}

# Kotlinx Serialization (tightly scoped to @Serializable types and Companions)
-dontnote kotlinx.serialization.SerializationKt
-keepclassmembers @kotlinx.serialization.Serializable class * {
    *** Companion;
}
-keepclasseswithmembers class * {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep @kotlinx.serialization.Serializable class com.lofiq.** { *; }

# Room Database Entities, DAOs & Database Subclasses
-keepclassmembers class * {
    @androidx.room.* <methods>;
}
-keep class * extends androidx.room.RoomDatabase
-dontwarn androidx.room.paging.**

# AndroidX Media3, ExoPlayer Playback Engine & Custom Float32 DSP
-keep class androidx.media3.exoplayer.** { *; }
-keep class androidx.media3.session.** { *; }
-keep class androidx.media3.datasource.** { *; }
-keep class * extends androidx.media3.common.audio.BaseAudioProcessor { *; }
-keep class com.lofiq.core.audio.dsp.LofiQDspAudioProcessor { *; }
-keep class com.lofiq.core.audio.pipeline.** { *; }
-dontwarn androidx.media3.**

# Preserve WebView JavascriptInterface bridges in release builds
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}

# OkHttp & Conscrypt/TLS
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**

# Coil Image Loader
-keep class coil.util.** { *; }
-dontwarn coil.**

# Firebase Auth, Firestore, Messaging, Play Integrity App Check & Google Sign-In / Credentials
-keep class com.google.firebase.auth.** { *; }
-keep class com.google.firebase.firestore.** { *; }
-keep class com.google.firebase.messaging.** { *; }
-keep class com.google.firebase.remoteconfig.** { *; }
-keep class com.google.firebase.appcheck.** { *; }
-keep class androidx.credentials.** { *; }
-keep class com.google.android.libraries.identity.googleid.** { *; }
-keep class com.google.android.gms.auth.api.signin.** { *; }
-dontwarn androidx.credentials.**
-dontwarn com.google.firebase.**
-dontwarn com.google.android.gms.**

# WebView @JavascriptInterface bridges (SpotifyTokenManager.TokenBridge)
-keepclassmembers class com.lofiq.data.spotify.SpotifyTokenManager$TokenBridge {
    @android.webkit.JavascriptInterface <methods>;
}

# AndroidKeyStore / Security Primitives
-keepclassmembers class com.lofiq.core.security.AndroidKeyStoreAesGcmCipher { *; }

# Pure-Java LAME MP3 encoder (jump3r.mp3 / mpg packages only; jump3r.lowlevel desktop javax.sound wrappers unused)
-keep class de.sciss.jump3r.mp3.** { *; }
-keep class de.sciss.jump3r.mpg.** { *; }
-dontwarn javax.sound.sampled.**
-dontwarn de.sciss.jump3r.lowlevel.**
