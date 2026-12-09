# NetFeed Android release rules

-keepattributes *Annotation*,InnerClasses,EnclosingMethod
-keepattributes Signature

# Android components instantiated by the framework or manifest.
-keep class com.aleks.netfeed.MainActivity
-keep class com.aleks.netfeed.network.NetFeedForegroundService
-keep class com.aleks.netfeed.network.BootReceiver
-keep class com.aleks.netfeed.network.OutboxWorker

# WorkManager/Room/KSP generated implementations must remain discoverable.
-keep class * extends androidx.work.CoroutineWorker
-keep class * extends androidx.work.Worker
-keep class * extends androidx.room.RoomDatabase
-keep class * implements com.aleks.netfeed.db.*Dao
-keep class com.aleks.netfeed.db.**Entity
-keep class com.aleks.netfeed.db.**State

# Bouncy Castle provider and cryptographic implementation.
-keep class org.bouncycastle.** { *; }
-dontwarn org.bouncycastle.**

# Keep names used by Android Keystore and database tooling.
-keepclassmembers class com.aleks.netfeed.crypto.EphemeralCryptoManager {
    <fields>;
}

# Do not intentionally obfuscate SQL DAO method contracts.
-keepclassmembers interface com.aleks.netfeed.db.*Dao {
    *;
}
