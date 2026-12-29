# 本工程 0 依赖、几乎不用反射, 保留规则即可; 供将来开启 minify 时使用
-keepattributes SourceFile,LineNumberTable
-keepattributes *Annotation*

# 保留 Android 组件入口
-keep public class * extends android.app.Service
-keep public class * extends android.app.Activity
-keep public class * extends android.content.BroadcastReceiver

# 反射/隐藏 API 相关(MediaSessionManager 探测代码)
-keep class android.media.session.** { *; }
-dontwarn android.media.session.**
