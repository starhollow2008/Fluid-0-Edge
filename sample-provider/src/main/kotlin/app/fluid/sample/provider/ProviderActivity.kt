package app.fluid.sample.provider

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/**
 * Provider status activity. Capabilities are declared in the manifest and executed by
 * Fluid Core's service on the provider's behalf; this activity only shows registration state.
 */
class ProviderActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                Column(
                    modifier = Modifier.fillMaxSize().padding(24.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text("Fluid Sample Provider", style = MaterialTheme.typography.headlineSmall)
                    Text("Capabilities declared:")
                    Text("• fluid.sample.echo — echoes its input")
                    Text("• fluid.sample.reverse — reverses its input")
                    Text(
                        "Fluid Core executes these on this package's behalf after verifying " +
                            "its identity. Revoke the provider in Core settings to disable.",
                    )
                }
            }
        }
    }
}
