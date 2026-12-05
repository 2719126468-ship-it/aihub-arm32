# GeckoView 深度依赖 JNI 反查与反射，release 也必须关混淆（build.gradle 已设 minifyEnabled false）。
# 这里额外保留内核用到的所有类，防止有人后续打开 minify 时静默炸掉。
-keep class org.mozilla.geckoview.** { *; }
-keep class org.mozilla.gecko.** { *; }
-keepclassmembers class * implements org.mozilla.geckoview.GeckoSession$ProgressDelegate { *; }
-keepclassmembers class * implements org.mozilla.geckoview.GeckoSession$NavigationDelegate { *; }
-keepclassmembers class * implements org.mozilla.geckoview.GeckoSession$ContentDelegate { *; }
-keepclassmembers class * implements org.mozilla.geckoview.GeckoSession$PermissionDelegate { *; }
-keepclassmembers class * implements org.mozilla.geckoview.GeckoSession$PromptDelegate { *; }
-keepattributes SourceFile,LineNumberTable
