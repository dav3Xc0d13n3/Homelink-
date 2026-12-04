# HomeLink R8 / ProGuard keep rules

# Preserve manifest-referenced application, activity, and VPN services
-keep class com.example.HomeLinkApplication { *; }
-keep class com.example.MainActivity { *; }
-keep class com.example.vpn.HomeLinkVpnService { *; }
-keep class com.wireguard.android.backend.GoBackend$VpnService { *; }

# Keep WireGuard tunnel JNI entry points and crypto classes
-keep class com.wireguard.android.backend.** { *; }
-keep class com.wireguard.crypto.** { *; }
-keep class com.wireguard.config.** { *; }

# OkHttp optional JVM TLS providers not bundled on Android
-dontwarn org.bouncycastle.jsse.**
-dontwarn org.conscrypt.**
-dontwarn org.openjsse.**
