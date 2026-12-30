# Preserve zstd-jni native bindings
-keep class com.github.luben.zstd.** { *; }

# Preserve Shizuku / libsu IPC & AIDL
-keep class com.mooddsu.app.IPrivilegedService** { *; }
-keep class android.gsi.** { *; }
-keep class com.mooddsu.app.service.** { *; }
-keep class rikka.shizuku.** { *; }
-keep class com.topjohnwu.superuser.** { *; }

# Preserve kotlinx.serialization models
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** { *** Companion; }
-keepclasseswithmembers class kotlinx.serialization.json.** { kotlinx.serialization.KSerializer serializer(...); }
-keep,includedescriptorclasses class com.mooddsu.app.data.remote.**$$serializer { *; }
-keepclassmembers class com.mooddsu.app.data.remote.** { *** Companion; }
