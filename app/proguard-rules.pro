# 发版体积精简（用户要求 minify + shrinkResources）。

# kotlinx-serialization：@Serializable 模型与 serializer() 反射入口（app UiState + core DTO）
-keepattributes *Annotation*, InnerClasses, Signature
-dontnote kotlinx.serialization.**
-keepclassmembers class kotlinx.serialization.json.** { *** Companion; }
-keepclasseswithmembers class kotlinx.serialization.json.** { kotlinx.serialization.KSerializer serializer(...); }
-keep,includedescriptorclasses class com.mar.miwidget.**$$serializer { *; }
-keepclassmembers class com.mar.miwidget.** { *** Companion; }
-keepclasseswithmembers class com.mar.miwidget.** { kotlinx.serialization.KSerializer serializer(...); }

# Glance ActionCallback 经反射实例化
-keep class * implements androidx.glance.action.ActionCallback { *; <init>(); <init>(...); }

# Glance 间接依赖 WorkManager/Room，保留其反射创建的数据库实现。
-keep class androidx.work.impl.WorkDatabase_Impl { *; }
-keep class * extends androidx.room.RoomDatabase { *; }

# Glance / AppWidget 组件经 Manifest 注册，AGP 自动 keep；保险起见保留 receiver 子类
-keep class * extends android.appwidget.AppWidgetProvider { *; }
-keep class * extends android.content.BroadcastReceiver { *; }

# OkHttp / Okio 自带 consumer rules，无需手写；勿添加过度 keep。
-keep class * extends androidx.glance.appwidget.GlanceAppWidget { *; }
