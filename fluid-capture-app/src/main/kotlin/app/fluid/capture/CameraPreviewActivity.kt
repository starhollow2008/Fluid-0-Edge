package app.fluid.capture

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import java.util.Locale
import androidx.compose.ui.viewinterop.AndroidView
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner

class CameraPreviewActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        setContent {
            MaterialTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    CameraPreviewScreen()
                }
            }
        }
    }
}

@Composable
private fun CameraPreviewScreen() {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var hasCameraPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.CAMERA,
            ) == PackageManager.PERMISSION_GRANTED,
        )
    }
    var selectedCameraId by remember { mutableStateOf<String?>(null) }
    var previewState by remember {
        mutableStateOf(
            CameraPreviewUiState(
                phase = if (hasCameraPermission) {
                    CameraPreviewPhase.LOADING
                } else {
                    CameraPreviewPhase.UNAVAILABLE
                },
                message = if (hasCameraPermission) {
                    "Preparing camera…"
                } else {
                    "Camera permission is required for live preview.",
                },
            ),
        )
    }

    val permissionRequest = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        hasCameraPermission = granted
        previewState = if (granted) {
            CameraPreviewUiState(CameraPreviewPhase.LOADING, "Preparing camera…")
        } else {
            CameraPreviewUiState(
                CameraPreviewPhase.UNAVAILABLE,
                "Camera permission was not granted. Other Capture tools can remain available.",
            )
        }
    }

    // Permission can be revoked in Android settings while this Activity is backgrounded.
    // Re-check on every resume instead of assuming the original grant remains valid.
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                val granted = ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.CAMERA,
                ) == PackageManager.PERMISSION_GRANTED
                hasCameraPermission = granted
                if (!granted) {
                    selectedCameraId = null
                    previewState = CameraPreviewUiState(
                        CameraPreviewPhase.UNAVAILABLE,
                        "Camera permission is unavailable. Grant it to resume preview.",
                    )
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val previewView = remember {
        PreviewView(context).apply {
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
            scaleType = PreviewView.ScaleType.FILL_CENTER
        }
    }

    if (hasCameraPermission) {
        DisposableEffect(lifecycleOwner, selectedCameraId) {
            val controller = CameraPreviewController(
                context = context,
                lifecycleOwner = lifecycleOwner,
                previewView = previewView,
                onStateChanged = { state -> previewState = state },
            )
            controller.bind(selectedCameraId)
            onDispose { controller.release() }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .padding(horizontal = 20.dp, vertical = 28.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text("Fluid Capture", style = MaterialTheme.typography.headlineMedium)
        Text("Camera preview", style = MaterialTheme.typography.titleLarge)
        Text(previewState.message, style = MaterialTheme.typography.bodyMedium)

        if (!hasCameraPermission) {
            Button(onClick = { permissionRequest.launch(Manifest.permission.CAMERA) }) {
                Text("Grant camera permission")
            }
        } else {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(3f / 4f),
            ) {
                // Keep PreviewView attached while CameraX opens so its SurfaceProvider is
                // available before binding completes.
                AndroidView(
                    factory = { previewView },
                    modifier = Modifier.fillMaxSize(),
                )
                if (previewState.phase != CameraPreviewPhase.READY) {
                    Surface(
                        modifier = Modifier.fillMaxSize(),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.96f),
                    ) {
                        Column(
                            modifier = Modifier.padding(20.dp),
                            verticalArrangement = Arrangement.Center,
                        ) {
                            Text(
                                when (previewState.phase) {
                                    CameraPreviewPhase.LOADING -> "Starting preview…"
                                    CameraPreviewPhase.UNAVAILABLE -> "Camera unavailable"
                                    CameraPreviewPhase.ERROR -> "Preview error"
                                    CameraPreviewPhase.READY -> "Camera active"
                                },
                                style = MaterialTheme.typography.titleMedium,
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(previewState.message, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }

            if (previewState.cameras.isNotEmpty()) {
                Text("Available lenses", style = MaterialTheme.typography.titleMedium)
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    previewState.cameras.forEach { camera ->
                        OutlinedButton(
                            enabled = camera.cameraId != previewState.selectedCameraId,
                            onClick = { selectedCameraId = camera.cameraId },
                        ) {
                            Text(
                                camera.lensFacing.displayName() +
                                    " · " + camera.cameraId,
                            )
                        }
                    }
                }
            }

            val selected = previewState.cameras.firstOrNull {
                it.cameraId == previewState.selectedCameraId
            }
            if (selected != null) {
                Text("Detected capabilities", style = MaterialTheme.typography.titleMedium)
                Text("Lens: ${selected.lensFacing.displayName()}")
                Text("Flash: ${if (selected.hasFlashUnit) "available" else "not available"}")
                val visibleSizes = selected.jpegResolutions.take(8)
                val hiddenSizeCount = (selected.jpegResolutions.size - visibleSizes.size).coerceAtLeast(0)
                Text(
                    "JPEG output sizes: " +
                        visibleSizes.joinToString { it.label }.ifBlank { "not reported" } +
                        if (hiddenSizeCount > 0) " (+$hiddenSizeCount more)" else "",
                )
                val stabilization = selected.videoStabilizationModes.sorted().joinToString { mode ->
                    when (mode) {
                        0 -> "off"
                        1 -> "on"
                        2 -> "preview"
                        else -> "mode $mode"
                    }
                }.ifBlank { "not reported" }
                Text("Video stabilization modes: $stabilization")
                Text(
                    "Focal lengths: " +
                        selected.focalLengthsMm.joinToString { String.format(Locale.ROOT, "%.1f mm", it) }
                            .ifBlank { "not reported" },
                )
            }
        }

        Text(
            "Options above come from the currently reported camera characteristics. " +
                "Unsupported controls are omitted rather than assumed.",
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

private fun CameraLensFacing.displayName(): String = when (this) {
    CameraLensFacing.BACK -> "Back"
    CameraLensFacing.FRONT -> "Front"
    CameraLensFacing.EXTERNAL -> "External"
    CameraLensFacing.UNKNOWN -> "Unknown"
}
