# kotlinx.serialization：@Serializable 类的合成 serializer 与 Companion 必须保留
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.**
-keepclassmembers class **$$serializer { *; }
-keepclasseswithmembers class ** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.keke.telecomflow.**$$serializer { *; }
-keepclassmembers class com.keke.telecomflow.data.model.** {
    *** Companion;
    kotlinx.serialization.KSerializer serializer(...);
}

# OkHttp / Okio：反射与平台探测
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
-keepclassmembers class okhttp3.internal.platform.** { *; }

# Glance / Compose：Glance 通过反射找 AppWidget 入口与 ActionCallback
-keep class androidx.glance.appwidget.** { *; }
-keep class com.keke.telecomflow.widget.** { *; }
-dontwarn androidx.compose.**

# WorkManager：Worker 由类名反射实例化
-keep class * extends androidx.work.ListenableWorker { <init>(...); }
-keepnames class com.keke.telecomflow.worker.RefreshWorker
