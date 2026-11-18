package app.fluid.ai.llama

internal data class NativeGenerationResult(
    val finishCode: Int,
    val promptTokens: Int,
    val generatedTokens: Int,
)

internal interface LlamaNativeRuntime {
    fun version(): String
    fun inspectModel(path: String): LlamaGgufMetadata
    fun loadModel(path: String, loadId: String, contextTokens: Int, threadCount: Int): Long
    fun beginLoad(loadId: String)
    fun cancelLoad(loadId: String)
    fun generate(
        handleId: Long,
        requestId: String,
        prompt: String,
        maxOutputTokens: Int,
        temperature: Float,
        topP: Float,
        seed: Long,
        onToken: (String) -> Boolean,
    ): NativeGenerationResult
    fun beginRequest(requestId: String)
    fun cancelRequest(requestId: String)
    fun unloadModel(handleId: Long)
}

internal class JniLlamaNativeRuntime : LlamaNativeRuntime {
    // Load the arm64 .so only after compatibility checks have accepted this device.
    private val bridge: LlamaNativeBridge by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        LlamaNativeBridge()
    }
    override fun version(): String = bridge.nativeVersion()

    override fun inspectModel(path: String): LlamaGgufMetadata {
        val values = bridge.nativeInspectModel(path)
        if (values.size < 2) {
            throw IllegalArgumentException("Native GGUF inspection returned incomplete metadata.")
        }
        val architecture = values[0]?.takeIf(String::isNotBlank)
            ?: throw IllegalArgumentException("GGUF metadata has no general.architecture value.")
        return LlamaGgufMetadata(
            architecture = architecture,
            tokenizerModel = values[1]?.takeIf(String::isNotBlank),
        )
    }

    override fun loadModel(
        path: String,
        loadId: String,
        contextTokens: Int,
        threadCount: Int,
    ): Long = bridge.nativeLoadModel(path, loadId, contextTokens, threadCount)

    override fun beginLoad(loadId: String) = bridge.nativeBeginLoad(loadId)
    override fun cancelLoad(loadId: String) = bridge.nativeCancelLoad(loadId)

    override fun generate(
        handleId: Long,
        requestId: String,
        prompt: String,
        maxOutputTokens: Int,
        temperature: Float,
        topP: Float,
        seed: Long,
        onToken: (String) -> Boolean,
    ): NativeGenerationResult {
        val finishValues = bridge.nativeGenerate(
            handleId = handleId,
            requestId = requestId,
            prompt = prompt,
            maxOutputTokens = maxOutputTokens,
            temperature = temperature,
            topP = topP,
            seed = seed,
            callback = NativeTokenCallback { piece ->
                count++
                onToken(piece)
            },
        )
        if (finishValues.size < 3) {
            throw IllegalStateException("Native generation returned incomplete token counters.")
        }
        return NativeGenerationResult(
            finishCode = finishValues[0],
            promptTokens = finishValues[1],
            generatedTokens = finishValues[2],
        )
    }

    override fun beginRequest(requestId: String) = bridge.nativeBeginRequest(requestId)
    override fun cancelRequest(requestId: String) = bridge.nativeCancelRequest(requestId)
    override fun unloadModel(handleId: Long) = bridge.nativeUnloadModel(handleId)
}
