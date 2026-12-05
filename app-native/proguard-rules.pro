# OkHttp 在 release 下需要保留的可选依赖告警抑制
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
-keepattributes Signature,InnerClasses,EnclosingMethod
-keep class com.oldphone.aihub.chat.data.** { *; }
