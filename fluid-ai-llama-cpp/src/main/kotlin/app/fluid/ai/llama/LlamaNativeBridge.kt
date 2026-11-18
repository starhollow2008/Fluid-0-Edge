package app.fluid.ai.llama

/** Callback invoked synchronously by the native generation worker for each decoded UTF-8 piece. */
internal fun interface NativeTokenCallback {
    /** Return false to stop generation, for example when a requested stop sequence is reached. */
    fun onToken(piece: String): Boolean
}

/** JNI entry points. Native model handles are opaque adapter-local IDs, never C++ pointers. */
internal class LlamaNativeBridge {
    init {
        System.loadLibrary("fluid_llama_jni")
    }

    external fun nativeVersion(): String

    /** Loads only GGUF metadata/vocabulary (no weight tensors) and returns architecture/tokenizer metadata. */
    external fun nativeInspectModel(path: String): Array<String?>

    /** Returns an opaque handle ID. A cancelled load throws CancellationException. */
    external fun nativeLoadModel(
        path: String,
        loadId: String,
        contextTokens: Int,
        threadCount: Int,
    ): Long

    external fun nativeBeginLoad(loadId: String)
    external fun nativeCancelLoad(loadId: String)

    /**
     * Generates on the caller's native worker thread.
     * Finish codes: 0=end-of-turn, 1=output-limit, 2=stop-sequence.
     */
    external fun nativeGenerate(
        handleId: Long,
        requestId: String,
        prompt: String,
        maxOutputTokens: Int,
        temperature: Float,
        topP: Float,
        seed: Long,
        callback: NativeTokenCallback,
    ): Int

    external fun nativeBeginRequest(requestId: String)
    external fun nativeCancelRequest(requestId: String)

    external fun nativeUnloadModel(handleId: Long)
}
