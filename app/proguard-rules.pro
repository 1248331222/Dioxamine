# Preserve JavascriptInterface methods on DioxaminePluginBridge from R8 obfuscation/stripping
-keepclassmembers class io.github.rhythmcache.dioxamine.plugin.DioxaminePluginBridge {
    @android.webkit.JavascriptInterface <methods>;
}

# Bouncy Castle Provider reflection rules (required for adb-kt key generation & TLS)
-keep class org.bouncycastle.jcajce.provider.** { *; }
-keep class org.bouncycastle.jce.provider.** { *; }
-dontwarn org.bouncycastle.**

# JNI method names are resolved by exact class/method name; R8 must not rename them.
-keep class io.github.rhythmcache.dioxamine.plugin.NativeXz { *; }

# Local PTY JNI entry points are resolved by exact class/method names.
-keep class io.github.rhythmcache.dioxamine.adb.shell.LocalPtyNative { *; }
