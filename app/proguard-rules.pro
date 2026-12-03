# R8 rules for the release build. Library rules (Room, OkHttp, kotlinx.serialization, ML Kit, CameraX, Compose, DataStore, coroutines)
# ship inside their artifacts; only what the app itself reaches by name, from native code or through JNA is kept here.

# Vosk talks to libvosk through JNA, which finds classes, fields and callbacks by name.
-keep class com.sun.jna.** { *; }
-keepclassmembers class * extends com.sun.jna.** { public *; }
-keep class org.vosk.** { *; }
-dontwarn java.awt.**

# Native method names are looked up by libvrmtex (vrmtex_jni.cpp); the class must keep its name and its external functions.
-keepclasseswithmembernames class * { native <methods>; }
-keep class com.rishitgoklani.hermes_front_mobile.engine.vrmgl.Etc2Encoder { *; }

# Tool schemas, skill ids and avatar JSON are plain strings, but the audit and API logs print class names in error messages people read: keep stack traces useful.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# The virtual screen host is started by class name in its own process (app_process), never referenced from the app's code.
-keep class com.rishitgoklani.hermes_front_mobile.data.vscreen.host.VScreenHostMain { public static void main(java.lang.String[]); }
