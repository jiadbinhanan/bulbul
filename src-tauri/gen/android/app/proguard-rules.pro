# Add project specific ProGuard rules here.
# You can control the set of applied configuration files using the
# proguardFiles setting in build.gradle.

# Swaralipi JNI Bridge & Rust Interop models
-keep class com.swaralipi.app.SwaralipiBridge { *; }
-keep class com.swaralipi.app.SwaralipiConfig { *; }
-keep class com.swaralipi.app.ProcessAudioOptions { *; }
-keep class com.swaralipi.app.ProcessAudioResult { *; }
-keep class com.swaralipi.app.ContextModeItem { *; }
-keep class com.swaralipi.app.VocabProfileItem { *; }
-keep class com.swaralipi.app.HistoryItem { *; }

# Background Services, IME & Native Audio
-keep class com.swaralipi.app.SwaralipiInputMethodService { *; }
-keep class com.swaralipi.app.SwaralipiForegroundService { *; }
-keep class com.swaralipi.app.AudioRecorder { *; }
-keep class com.swaralipi.app.MainActivity { *; }
