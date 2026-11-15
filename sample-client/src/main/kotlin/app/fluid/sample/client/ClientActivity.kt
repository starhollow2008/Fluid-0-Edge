package app.fluid.sample.client

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import app.fluid.core.CapabilityId
import app.fluid.core.CapabilityRequest
import app.fluid.core.CapabilityResult
import app.fluid.core.ErrorCategory
import app.fluid.core.client.CoreConnectionState
import app.fluid.core.client.FluidCoreClient
import app.fluid.core.client.usable
import kotlinx.coroutines.launch

/**
 * Sample client: demonstrates discovery, invocation, denial handling and graceful behavior
 * when Core is missing. This is the reference integration every Fluid application copies.
 */
class ClientActivity : ComponentActivity() {

    private lateinit var client: FluidCoreClient

    private var logLines by mutableStateOf(listOf("Ready."))
    private var input by mutableStateOf("hello fluid")

    private fun log(line: String) {
        logLines = (logLines + line).takeLast(LOG_LIMIT)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        client = FluidCoreClient(this)

        setContent {
            MaterialTheme {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(24.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text("Fluid Sample Client", style = MaterialTheme.typography.headlineSmall)

                    val state = client.state.value
                    Text(
                        text = "Core state: ${state::class.simpleName}" +
                            if (state is CoreConnectionState.Connected) " (${state.version})" else "",
                        style = MaterialTheme.typography.bodyMedium,
                    )

                    OutlinedTextField(
                        value = input,
                        onValueChange = { input = it },
                        label = { Text("Input") },
                        modifier = Modifier.fillMaxWidth(),
                    )

                    Button(onClick = { invokeCapability("fluid.sample.echo") }) {
                        Text("Invoke fluid.sample.echo")
                    }
                    Button(onClick = { invokeCapability("fluid.sample.reverse") }) {
                        Text("Invoke fluid.sample.reverse")
                    }
                    Button(onClick = { invokeCapability("fluid.capture.qr.decode") }) {
                        Text("Invoke unregistered capability (expect typed failure)")
                    }
                    Button(onClick = { invokeCapability("fluid.sample.large") }) {
                        Text("Invoke large-content capability (URI handoff)")
                    }

                    Text("Log:", style = MaterialTheme.typography.titleMedium)
                    logLines.forEach { line ->
                        Text(line, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }

    private fun invokeCapability(capabilityId: String) {
        lifecycleScope.launch {
            log("→ $capabilityId")
            val result = client.invoke(
                CapabilityRequest(
                    capabilityId = CapabilityId(capabilityId),
                    arguments = mapOf("text" to input),
                ),
            )
            when (result) {
                is CapabilityResult.Success -> log("✓ ${result.data}")
                is CapabilityResult.ContentUri -> {
                    // Large-content path: read bytes through the resolver, not Binder.
                    try {
                        val bytes = contentResolver.openInputStream(android.net.Uri.parse(result.uri))
                            ?.use { stream -> stream.readBytes() }?.size ?: 0
                        log("✓ content ${result.mimeType}: $bytes bytes via URI (${result.sizeBytes} declared)")
                    } catch (e: Exception) {
                        log("✗ content read failed: ${e.javaClass.simpleName}")
                    }
                }
                is CapabilityResult.Failure -> when (result.error.category) {
                    ErrorCategory.PERMISSION_DENIED ->
                        log("✗ denied: ${result.error.code} — request the scope from the user")
                    ErrorCategory.CAPABILITY_UNAVAILABLE ->
                        log("✗ unavailable: ${result.error.code} — Core missing or capability down")
                    ErrorCategory.UNSUPPORTED_VERSION ->
                        log("✗ incompatible: ${result.error.code} — upgrade Core")
                    else -> log("✗ ${result.error.category}: ${result.error.code}")
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        // Lifecycle-aware: connect in foreground, disconnect in background (bounded delivery).
        client.start()
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                client.state.collect { state ->
                    when (state) {
                        is CoreConnectionState.Connected -> log("Core connected (${state.version})")
                        CoreConnectionState.Unavailable -> log("Core unavailable — app continues with local defaults")
                        is CoreConnectionState.Incompatible ->
                            log("Core incompatible: supports ${state.supportedByService}")
                        is CoreConnectionState.Connecting -> log("Connecting… attempt ${state.attempt}")
                        CoreConnectionState.Reconnecting -> log("Core died — reconnecting")
                    }
                }
            }
        }
    }

    override fun onStop() {
        client.stop()
        super.onStop()
    }

    companion object {
        const val LOG_LIMIT = 40
    }
}
