# Xunting ProGuard Rules
# 说明：当前 release 的 isMinifyEnabled = false，以下规则不会生效；
# 保留并在后续开启 R8 混淆/裁剪时用于回归验证，避免 Ktor/HiveMQ/Serialization 隐性闪退。
-keepattributes *Annotation*
-keep class com.xunting.data.db.** { *; }
-keep class com.xunting.domain.compiler.** { *; }

# --- Kotlinx Serialization ---
-keepattributes RuntimeVisibleAnnotations,AnnotationDefault,InnerClasses,EnclosingMethod,Signature
-keep,includedescriptorclasses class com.xunting.**$$serializer { *; }
-keepclassmembers class com.xunting.** {
    *** Companion;
}
-keepclasseswithmembers class com.xunting.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep @kotlinx.serialization.Serializable class com.xunting.** { *; }

# --- Room（实体与 DAO 已通过 com.xunting.data.db.** 全量保留） ---
-keep class * extends androidx.room.RoomDatabase { *; }
-keep @androidx.room.Entity class * { *; }

# --- Ktor / Netty / HiveMQ MQTT ---
-keep class io.ktor.** { *; }
-keep class com.hivemq.** { *; }
-dontwarn io.ktor.**
-dontwarn io.netty.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.slf4j.**
-dontwarn reactor.blockhound.**
-dontwarn com.google.errorprone.annotations.**

# --- Media3 / Jellyfin FFmpeg 软解扩展 ---
-keep class org.jellyfin.media3.** { *; }
-keep class androidx.media3.decoder.ffmpeg.** { *; }
