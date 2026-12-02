# R8 DEX optimization and obfuscation rules
-repackageclasses 'o'
-allowaccessmodification
-renamesourcefileattribute SourceFile
-keepattributes SourceFile,LineNumberTable,*Annotation*,Signature,InnerClasses,EnclosingMethod

# Strip verbose/debug logging calls in release DEX
-assumenosideeffects class android.util.Log {
    public static boolean isLoggable(java.lang.String, int);
    public static int v(...);
    public static int d(...);
    public static int i(...);
}

# OkHttp optional TLS providers not bundled on Android
-dontwarn org.bouncycastle.jsse.BCSSLParameters
-dontwarn org.bouncycastle.jsse.BCSSLSocket
-dontwarn org.bouncycastle.jsse.provider.BouncyCastleJsseProvider
-dontwarn org.conscrypt.Conscrypt$Version
-dontwarn org.conscrypt.Conscrypt
-dontwarn org.conscrypt.ConscryptHostnameVerifier
-dontwarn org.openjsse.javax.net.ssl.SSLParameters
-dontwarn org.openjsse.javax.net.ssl.SSLSocket
-dontwarn org.openjsse.net.ssl.OpenJSSE

# Android for Cars App Library (Bundler & CarHardwareManager rely on reflection & annotations)
-keep @androidx.car.app.annotations.CarProtocol class * { *; }
-keep @androidx.car.app.annotations.KeepFields class * { *; }
-keep class androidx.car.app.annotations.** { *; }
-keep class androidx.car.app.model.** { *; }
-keep class androidx.car.app.navigation.model.** { *; }
-keep class androidx.car.app.hardware.** { *; }
-keep class androidx.car.app.serialization.** { *; }
-keep class androidx.car.app.CarAppPermissionActivity { *; }
-keep class androidx.car.app.CarAppMetadataHolderService { *; }
-keep class com.example.car.SingletrackCarAppService { *; }

