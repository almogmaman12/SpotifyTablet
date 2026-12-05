# Add project specific ProGuard rules here.
# You can control the set of applied configuration files using the
# proguardFiles setting in build.gradle.
#
# For more details, see
#   http://developer.android.com/guide/developing/tools/proguard.html

# If your project uses WebView with JS, uncomment the following
# and specify the fully qualified class name to the JavaScript interface
# class:
#-keepclassmembers class fqcn.of.javascript.interface.for.webview {
#   public *;
#}

# Uncomment this to preserve the line number information for
# debugging stack traces.
#-keepattributes SourceFile,LineNumberTable

# If you keep the line number information, uncomment this to
# hide the original source file name.
#-renamesourcefileattribute SourceFile

# JSON provider and on-disk cache payloads use reflection and existing field names.
-keepattributes Signature,InnerClasses,EnclosingMethod,*Annotation*,SourceFile,LineNumberTable
-keep,allowoptimization class com.almog.spotifytablet.lyrics.mobile.network.** { *; }
-keep,allowoptimization class com.almog.spotifytablet.lyrics.mobile.core.NextLyricsBackend$* { *; }
-keep,allowoptimization class com.almog.spotifytablet.lyrics.mobile.translation.** { *; }
-keep,allowoptimization class com.almog.spotifytablet.lyrics.model.** { *; }
-keep,allowoptimization class com.almog.spotifytablet.lyrics.mobile.models.** { *; }
-keepclassmembers class * { @android.webkit.JavascriptInterface <methods>; }
-keep class com.almog.spotifytablet.lyrics.web.SpicyJsBridge { *; }
# Preserve dictionary classes loaded indirectly by Kuromoji.
-keep class com.atilika.kuromoji.** { *; }

# OkHttp detects these optional JVM TLS implementations reflectively. Android uses its
# platform TLS stack; none of these providers is installed or selected by this app.
-dontwarn org.bouncycastle.jsse.BCSSLParameters
-dontwarn org.bouncycastle.jsse.BCSSLSocket
-dontwarn org.bouncycastle.jsse.provider.BouncyCastleJsseProvider
-dontwarn org.conscrypt.Conscrypt
-dontwarn org.conscrypt.Conscrypt$Version
-dontwarn org.conscrypt.ConscryptHostnameVerifier
-dontwarn org.openjsse.javax.net.ssl.SSLParameters
-dontwarn org.openjsse.javax.net.ssl.SSLSocket
-dontwarn org.openjsse.net.ssl.OpenJSSE
