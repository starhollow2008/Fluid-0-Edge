package app.fluid.capture

import android.content.Context
import android.graphics.ImageFormat
import android.os.Build
import android.hardware.camera2.CameraCharacteristics
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.CameraState
import androidx.camera.core.CameraUnavailableException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.Observer

enum class CameraPreviewPhase {
    LOADING,
    READY,
    UNAVAILABLE,
    ERROR,
}

data class CameraPreviewUiState(
    val phase: CameraPreviewPhase,
    val message: String,
    val cameras: List<CameraCapabilities> = emptyList(),
    val selectedCameraId: String? = null,
)

/**
 * Owns one CameraX Preview use case and binds it to the Activity lifecycle.
 *
 * CameraX stops the use case when the owner leaves the foreground. [release] unbinds the
 * use case when the Compose surface is removed or permission is revoked, without unbinding
 * unrelated use cases from the provider.
 */
@OptIn(ExperimentalCamera2Interop::class)
internal class CameraPreviewController(
    context: Context,
    private val lifecycleOwner: LifecycleOwner,
    private val previewView: PreviewView,
    private val onStateChanged: (CameraPreviewUiState) -> Unit,
) {
    private val appContext = context.applicationContext
    private val mainExecutor = ContextCompat.getMainExecutor(context)

    @Volatile
    private var released = false

    private var provider: ProcessCameraProvider? = null
    private var previewUseCase: Preview? = null
    private var observedCameraInfo: androidx.camera.core.CameraInfo? = null
    private var cameraStateObserver: Observer<CameraState>? = null

    fun bind(preferredCameraId: String?) {
        emit(
            CameraPreviewUiState(
                phase = CameraPreviewPhase.LOADING,
                message = "Discovering cameras…",
            ),
        )

        val providerFuture = try {
            ProcessCameraProvider.getInstance(appContext)
        } catch (error: Exception) {
            emitError("Camera service could not be initialized", error)
            return
        }

        providerFuture.addListener(
            {
                if (released) return@addListener
                try {
                    val cameraProvider = providerFuture.get()
                    if (released) return@addListener
                    provider = cameraProvider

                    val cameraInfos = cameraProvider.availableCameraInfos
                    val capabilities = cameraInfos.mapNotNull { info ->
                        try {
                            info.toCapabilities()
                        } catch (_: Exception) {
                            // A device may expose incomplete characteristics for one camera.
                            // Keep other usable cameras in the list instead of failing globally.
                            null
                        }
                    }

                    val selected = preferredCameraId
                        ?.let { id -> capabilities.firstOrNull { it.cameraId == id } }
                        ?: CameraCapabilityPolicy.defaultCamera(capabilities)

                    if (selected == null) {
                        emit(
                            CameraPreviewUiState(
                                phase = CameraPreviewPhase.UNAVAILABLE,
                                message = "No compatible camera is currently available.",
                                cameras = capabilities,
                            ),
                        )
                        return@addListener
                    }

                    val selector = CameraSelector.Builder()
                        .addCameraFilter { available ->
                            available.filter { info ->
                                Camera2CameraInfo.from(info).cameraId == selected.cameraId
                            }
                        }
                        .build()

                    val preview = Preview.Builder().build().apply {
                        setSurfaceProvider(previewView.surfaceProvider)
                    }

                    val camera: Camera = try {
                        cameraProvider.bindToLifecycle(
                            lifecycleOwner,
                            selector,
                            preview,
                        )
                    } catch (error: CameraUnavailableException) {
                        emit(
                            CameraPreviewUiState(
                                phase = CameraPreviewPhase.UNAVAILABLE,
                                message = "Camera is busy or unavailable: ${error.message ?: "interrupted"}",
                                cameras = capabilities,
                                selectedCameraId = selected.cameraId,
                            ),
                        )
                        return@addListener
                    } catch (error: Exception) {
                        emitError(
                            "Camera preview could not be started",
                            error,
                            capabilities,
                            selected.cameraId,
                        )
                        return@addListener
                    }

                    previewUseCase = preview
                    emit(
                        CameraPreviewUiState(
                            phase = CameraPreviewPhase.LOADING,
                            message = "Waiting for camera preview to open…",
                            cameras = capabilities,
                            selectedCameraId = selected.cameraId,
                        ),
                    )

                    // CameraX reports opening, recovery, interruption and physical removal
                    // through CameraState. Mark READY only after the camera reaches OPEN.
                    val info = camera.cameraInfo
                    val observer = Observer<CameraState> { state ->
                        if (released) return@Observer
                        val cameraError = state.error
                        if (cameraError != null) {
                            val message = "Camera interrupted (code ${cameraError.code}): " +
                                (cameraError.cause?.message ?: "camera unavailable")
                            if (cameraError.code == CameraState.ERROR_CAMERA_REMOVED) {
                                // A removed USB/external camera is terminal in CameraX 1.6+.
                                // Unbind its use case and refresh the remaining camera list.
                                stopActivePreview()
                                val remaining = try {
                                    provider?.availableCameraInfos
                                        ?.mapNotNull { info -> runCatching { info.toCapabilities() }.getOrNull() }
                                        .orEmpty()
                                        .filterNot { it.cameraId == selected.cameraId }
                                } catch (_: Exception) {
                                    capabilities.filterNot { it.cameraId == selected.cameraId }
                                }
                                emit(
                                    CameraPreviewUiState(
                                        phase = CameraPreviewPhase.UNAVAILABLE,
                                        message = "Camera was removed. Select another available lens.",
                                        cameras = remaining,
                                    ),
                                )
                            } else {
                                emit(
                                    CameraPreviewUiState(
                                        phase = CameraPreviewPhase.UNAVAILABLE,
                                        message = message,
                                        cameras = capabilities,
                                        selectedCameraId = selected.cameraId,
                                    ),
                                )
                            }
                        } else {
                            when (state.type) {
                                CameraState.Type.OPEN -> emit(
                                    CameraPreviewUiState(
                                        phase = CameraPreviewPhase.READY,
                                        message = "Live camera preview",
                                        cameras = capabilities,
                                        selectedCameraId = selected.cameraId,
                                    ),
                                )
                                CameraState.Type.OPENING,
                                CameraState.Type.PENDING_OPEN -> emit(
                                    CameraPreviewUiState(
                                        phase = CameraPreviewPhase.LOADING,
                                        message = "Opening camera…",
                                        cameras = capabilities,
                                        selectedCameraId = selected.cameraId,
                                    ),
                                )
                                CameraState.Type.CLOSING,
                                CameraState.Type.CLOSED -> emit(
                                    CameraPreviewUiState(
                                        phase = CameraPreviewPhase.LOADING,
                                        message = "Waiting for camera…",
                                        cameras = capabilities,
                                        selectedCameraId = selected.cameraId,
                                    ),
                                )
                            }
                        }
                    }
                    observedCameraInfo = info
                    cameraStateObserver = observer
                    info.cameraState.observe(lifecycleOwner, observer)
                } catch (error: Exception) {
                    emitError("Camera service is unavailable", error)
                }
            },
            mainExecutor,
        )
    }

    fun release() {
        released = true
        stopActivePreview()
    }

    /** Removes this controller's observer and use case without affecting other CameraX clients. */
    private fun stopActivePreview() {
        val currentInfo = observedCameraInfo
        val currentObserver = cameraStateObserver
        observedCameraInfo = null
        cameraStateObserver = null
        if (currentInfo != null && currentObserver != null) {
            currentInfo.cameraState.removeObserver(currentObserver)
        }

        val currentProvider = provider
        val currentPreview = previewUseCase
        previewUseCase = null
        if (currentProvider != null && currentPreview != null) {
            try {
                currentProvider.unbind(currentPreview)
            } catch (_: Exception) {
                // Lifecycle teardown is best-effort; CameraX also releases on owner destruction.
            }
        }
    }

    private fun emitError(
        heading: String,
        error: Throwable,
        cameras: List<CameraCapabilities> = emptyList(),
        selectedCameraId: String? = null,
    ) {
        emit(
            CameraPreviewUiState(
                phase = CameraPreviewPhase.ERROR,
                message = "$heading: ${error.message ?: error.javaClass.simpleName}",
                cameras = cameras,
                selectedCameraId = selectedCameraId,
            ),
        )
    }

    private fun emit(state: CameraPreviewUiState) {
        if (!released) onStateChanged(state)
    }

    private fun androidx.camera.core.CameraInfo.toCapabilities(): CameraCapabilities {
        val camera2Info = Camera2CameraInfo.from(this)
        val facingValue = camera2Info.getCameraCharacteristic(CameraCharacteristics.LENS_FACING)
        val lensFacing = when (facingValue) {
            CameraCharacteristics.LENS_FACING_BACK -> CameraLensFacing.BACK
            CameraCharacteristics.LENS_FACING_FRONT -> CameraLensFacing.FRONT
            else -> if (
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
                facingValue == CameraCharacteristics.LENS_FACING_EXTERNAL
            ) {
                CameraLensFacing.EXTERNAL
            } else {
                CameraLensFacing.UNKNOWN
            }
        }

        val streamConfigurationMap = camera2Info.getCameraCharacteristic(
            CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP,
        )
        val resolutions = streamConfigurationMap
            ?.getOutputSizes(ImageFormat.JPEG)
            ?.map { size -> CameraResolution(size.width, size.height) }
            .orEmpty()

        val stabilizationModes = camera2Info.getCameraCharacteristic(
            CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES,
        )?.toSet().orEmpty()

        val focalLengths = camera2Info.getCameraCharacteristic(
            CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS,
        )?.toList().orEmpty()

        return CameraCapabilities(
            cameraId = camera2Info.cameraId,
            lensFacing = lensFacing,
            hasFlashUnit = hasFlashUnit(),
            jpegResolutions = CameraCapabilityPolicy.normalizeResolutions(resolutions),
            videoStabilizationModes = stabilizationModes,
            focalLengthsMm = focalLengths,
        )
    }
}
