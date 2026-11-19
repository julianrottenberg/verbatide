# sherpa-onnx: libsherpa-onnx-jni.so finds its Kotlin config classes, their
# fields and the result classes by name through JNI. R8 must not rename,
# remove or inline any of them, or the recognizer fails at load time with
# NoSuchFieldError / ClassNotFoundException deep in native code.
-keep class com.k2fsa.sherpa.onnx.** { *; }
-keepclassmembers class com.k2fsa.sherpa.onnx.** { native <methods>; }

# Accessibility service and activities are referenced from the manifest
# (kept by AAPT rules). Nothing in the app uses reflection on its own classes.

# Tink (used by androidx.security-crypto for the encrypted key store) refers
# to Error Prone annotations that are compile-time only and not shipped.
-dontwarn com.google.errorprone.annotations.**
