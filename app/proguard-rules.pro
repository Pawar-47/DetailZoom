# Native methods are called through JNI by name.
-keep class com.pawar47.detailzoom.engine.NativeEngine { *; }
-keepclasseswithmembernames class * {
    native <methods>;
}
