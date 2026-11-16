package app.fluid.ai.backend

import app.fluid.ai.catalog.ModelTask

/** Base for expected backend, model compatibility and lifecycle failures. */
sealed class BackendException(
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause)

class UnsupportedModelException(
    val inspection: ModelInspection,
) : BackendException(
    inspection.issues.joinToString(
        prefix = "Model ${inspection.modelId} is unsupported: ",
        separator = "; ",
    ) { it.description },
)

class UnsupportedTaskException(
    val task: ModelTask,
) : BackendException("The backend or loaded model does not support task $task.")

class UnsupportedContextLengthException(
    val requestedTokens: Int,
    val maximumTokens: Int,
) : BackendException(
    "Requested context length $requestedTokens exceeds the supported limit $maximumTokens.",
)

class MemoryBudgetExceededException(
    val estimate: BackendMemoryEstimate,
) : BackendException(
    "Estimated inference peak ${estimate.estimatedPeakBytes} bytes exceeds the available " +
        "budget of ${estimate.availableBudgetBytes} bytes.",
)

class ModelNotLoadedException(
    val modelId: LoadedModelId,
) : BackendException("Model instance ${modelId.value} is not loaded by this backend.")

class BackendBusyException(
    val modelId: LoadedModelId,
    val activeRequests: Set<InferenceRequestId>,
) : BackendException(
    "Model instance ${modelId.value} has ${activeRequests.size} active inference request(s).",
)

class BackendClosedException : BackendException("Inference backend has been shut down.")

class BackendLoadException(
    message: String,
    cause: Throwable? = null,
) : BackendException(message, cause)

class BackendInferenceException(
    message: String,
    cause: Throwable? = null,
) : BackendException(message, cause)
