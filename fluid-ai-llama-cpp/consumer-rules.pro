# JNI entry points are called from the native library by their stable method names.
-keep class app.fluid.ai.llama.LlamaNativeBridge { *; }
-keep interface app.fluid.ai.llama.NativeTokenCallback { *; }
