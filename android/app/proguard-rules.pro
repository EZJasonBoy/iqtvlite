# JNI symbols are resolved by the existing tv.iqtvlite.app.RustBridge class name.
-keep class tv.iqtvlite.app.RustBridge { *; }
-keepnames class tv.iqtvlite.app.EpgData
-keepnames class tv.iqtvlite.app.EpgProgram
-keepclassmembers class tv.iqtvlite.app.WebViewStageView$WebPlaybackJsBridge {
    @android.webkit.JavascriptInterface <methods>;
}
-keepattributes Signature,InnerClasses,EnclosingMethod,JavascriptInterface
