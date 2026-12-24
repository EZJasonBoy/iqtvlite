# Keep Android manifest components (Activities, Providers, Receivers) and reflection-bound NanoHTTPD/Conscrypt classes;
# allow R8 to shrink and optimize unused code inside tv.iqtvlite.legacy.
-keep public class * extends android.app.Activity
-keep public class * extends android.content.BroadcastReceiver
-keep public class * extends android.content.ContentProvider
-keep class fi.iki.elonen.** { *; }
-keep class org.conscrypt.** { *; }
-dontwarn org.codehaus.mojo.animal_sniffer.IgnoreJRERequirement
-dontwarn javax.annotation.**
-dontwarn okio.**
-dontwarn okhttp3.**
# Conscrypt's Android 4.x socket adapters reference framework classes absent from android.jar.
-dontwarn com.android.org.conscrypt.SSLParametersImpl
-dontwarn org.apache.harmony.xnet.provider.jsse.SSLParametersImpl
