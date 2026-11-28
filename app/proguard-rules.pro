# Keep sherpa-onnx JNI classes and fields looked up by native code via reflection
-keep class com.k2fsa.sherpa.onnx.** { *; }
-keepclassmembers class com.k2fsa.sherpa.onnx.** { *; }

# Keep OkHttp / Kotlin coroutines internals clean
-dontwarn okhttp3.**
-dontwarn okio.**
