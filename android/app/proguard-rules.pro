# Rules for the "release" and "schnell" build types (R8 on, not debuggable). Libraries bring their own consumer
# rules (Room, WorkManager, MSAL, Play Services, OkHttp, Compose); only what they do not cover is here.

# Angus Mail / Jakarta Mail: providers and protocols are found by name from META-INF
# (javamail.providers, javamail.address.map, mailcap) and loaded by reflection.
-keep class org.eclipse.angus.mail.** { *; }
-keep class jakarta.mail.** { *; }
-keep class jakarta.activation.** { *; }
-keepnames class * implements jakarta.mail.Provider
-dontwarn org.eclipse.angus.mail.**
-dontwarn jakarta.mail.**
-dontwarn jakarta.activation.**

# Stack traces in the shared test log stay readable.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# MSAL brings Nimbus JOSE; it only touches Tink for Ed25519, X25519 and XChaCha20-Poly1305
# (optional curves and ciphers). MSAL sign-in uses RSA/AES, so the missing classes are never reached.
-dontwarn com.google.crypto.tink.subtle.Ed25519Sign**
-dontwarn com.google.crypto.tink.subtle.Ed25519Verify
-dontwarn com.google.crypto.tink.subtle.X25519
-dontwarn com.google.crypto.tink.subtle.XChaCha20Poly1305

# The fetch log and many log lines name an unexpected error by its class (javaClass.simpleName). Without this R8 renames
# the classes and the log reads "error-sp2", which changes from build to build.
-keepnames class * extends java.lang.Throwable
