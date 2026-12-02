# UniFFI generated bindings use JNA reflection; keep them intact.
-keep class uniffi.** { *; }
-keep class com.sun.jna.** { *; }
-keepclassmembers class * extends com.sun.jna.* { public *; }

# JNA's desktop helpers (`com.sun.jna.Native$AWT`) reference java.awt.*, which
# does not exist on Android. Because the keep rules above keep all of JNA, R8
# (full mode, the AGP 8 default) treats those references as missing classes and
# fails :app:minifyReleaseWithR8. The AWT code paths are never reached on
# Android, so suppress just those warnings (the same rules AGP generates in
# app/build/outputs/mapping/release/missing_rules.txt). Scoped to java.awt so
# genuinely missing JNA classes still fail the build.
-dontwarn java.awt.Component
-dontwarn java.awt.GraphicsEnvironment
-dontwarn java.awt.HeadlessException
-dontwarn java.awt.Window
