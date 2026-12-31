# Native methods are called through JNI by name.
-keep class com.pawar47.detailzoom.engine.NativeEngine { *; }
-keepclasseswithmembernames class * {
    native <methods>;
}
# The native pipeline looks up onProgress(String, float) reflectively.
-keep interface com.pawar47.detailzoom.engine.NativeProgressCallback { *; }
-keep class * implements com.pawar47.detailzoom.engine.NativeProgressCallback { *; }
