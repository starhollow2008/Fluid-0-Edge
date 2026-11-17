package app.fluid.ai.memory

data class ActualMemoryTelemetry(
    val modelId: String,
    val estimatedInferenceBytes: Long,
    val actualPeakInferenceBytes: Long,
    val overEstimateBytes: Long,
    val exceededEstimate: Boolean,
    val observedAtEpochMillis: Long,
) {
    init {
        require(modelId.isNotBlank())
        require(estimatedInferenceBytes >= 0L)
        require(actualPeakInferenceBytes >= 0L)
        require(overEstimateBytes >= 0L)
        require(observedAtEpochMillis >= 0L)
        require(exceededEstimate == (overEstimateBytes > 0L))
    }

    companion object {
        fun record(
            modelId: String,
            estimate: MemoryEstimate,
            actualPeakInferenceBytes: Long,
            observedAtEpochMillis: Long,
        ): ActualMemoryTelemetry {
            require(actualPeakInferenceBytes >= 0L)
            val over = (actualPeakInferenceBytes - estimate.requiredInferenceBytes).coerceAtLeast(0L)
            return ActualMemoryTelemetry(
                modelId = modelId,
                estimatedInferenceBytes = estimate.requiredInferenceBytes,
                actualPeakInferenceBytes = actualPeakInferenceBytes,
                overEstimateBytes = over,
                exceededEstimate = over > 0L,
                observedAtEpochMillis = observedAtEpochMillis,
            )
        }
    }
}
