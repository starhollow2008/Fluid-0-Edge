package app.fluid.sample.client

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.uiAutomator
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Cross-package emulator tests for the Sample Client -> Fluid Core Binder boundary.
 *
 * CI installs the Core host and first-party provider on a clean API 35 emulator before
 * running this instrumentation target. The default policy is deliberately deny-by-default:
 * an installed provider is not sufficient to grant a caller its required Fluid scope.
 */
@RunWith(AndroidJUnit4::class)
class SampleClientCoreInstrumentedTest {

    @Test
    fun clientConnectsToCoreAndDisplaysFailClosedScopeDenial() = uiAutomator {
        startApp("app.fluid.sample.client")

        onElement(30_000) {
            textAsString().contains("Core state: Connected")
        }

        onElement(10_000) {
            textAsString() == "Invoke fluid.sample.echo"
        }.click()

        onElement(20_000) {
            textAsString().contains("scope.denied")
        }
    }

    @Test
    fun unknownCapabilityReturnsTypedUnavailableFailure() = uiAutomator {
        startApp("app.fluid.sample.client")

        onElement(30_000) {
            textAsString().contains("Core state: Connected")
        }

        onElement(10_000) {
            textAsString().contains("Invoke unregistered capability")
        }.click()

        onElement(20_000) {
            textAsString().contains("capability.unknown")
        }
    }
}
