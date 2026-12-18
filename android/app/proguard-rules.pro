# JNI symbols are resolved by the existing tv.iqtvlite.app.RustBridge class name.
-keep class tv.iqtvlite.app.RustBridge { *; }
-keepnames class tv.iqtvlite.app.EpgData
-keepnames class tv.iqtvlite.app.EpgProgram
-keepattributes Signature,InnerClasses,EnclosingMethod
