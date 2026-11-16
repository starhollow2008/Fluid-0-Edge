package app.fluid.sample.client

import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.uiAutomator
import org.junit.Assert.assertTrue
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
        clearAppData("app.fluid.sample.client")
        startApp("app.fluid.sample.client")

        onElement(30_000) {
            textAsString().orEmpty().contains("Core state: Connected")
        }

        onElement(10_000) {
            textAsString() == "Invoke fluid.sample.echo"
        }.click()

        onElement(20_000) {
            textAsString().orEmpty().contains("scope.denied")
        }
    }

    @Test
    fun unknownCapabilityReturnsTypedUnavailableFailure() = uiAutomator {
        clearAppData("app.fluid.sample.client")
        startApp("app.fluid.sample.client")

        onElement(30_000) {
            textAsString().orEmpty().contains("Core state: Connected")
        }

        onElement(10_000) {
            textAsString().orEmpty().contains("Invoke unregistered capability")
        }.click()

        onElement(20_000) {
            textAsString().orEmpty().contains("capability.unknown")
        }
    }

    @Test
    fun clientRemainsUsableWhenCorePackageIsUnavailable() = uiAutomator {
        val disableResult = executeShellCommand("pm disable-user --user 0 app.fluid.core")
        assertTrue(
            "Core must be disabled for the unavailable-path test: $disableResult",
            disableResult.contains("disabled-user"),
        )

        try {
            clearAppData("app.fluid.sample.client")
            startApp("app.fluid.sample.client")

            // The client retries a bounded number of times before settling at Unavailable.
            onElement(60_000) {
                textAsString().orEmpty().contains("Core state: Unavailable")
            }
            onElement(10_000) {
                textAsString() == "Invoke fluid.sample.echo"
            }.click()
            onElement(20_000) {
                textAsString().orEmpty().contains("core.unavailable")
            }
        } finally {
            // Restore the clean-emulator package state even if the assertion fails.
            executeShellCommand("pm enable --user 0 app.fluid.core")
        }
    }

    @Test
    fun largeProviderContentIsStreamedThroughAContentUriFileDescriptor() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val uri = Uri.parse("content://app.fluid.sample.provider.large/report.txt")
        assertTrue("Provider should declare a text MIME type", context.contentResolver.getType(uri) == "text/plain")

        val descriptor = requireNotNull(context.contentResolver.openFileDescriptor(uri, "r")) {
            "Sample Provider should return a read-only pipe descriptor"
        }
        val prefix = ByteArray(256)
        var prefixBytes = 0
        var totalBytes = 0

        ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { stream ->
            val buffer = ByteArray(8 * 1024)
            while (true) {
                val read = stream.read(buffer)
                if (read < 0) break
                if (read == 0) continue
                if (prefixBytes < prefix.size) {
                    val copyCount = minOf(read, prefix.size - prefixBytes)
                    buffer.copyInto(prefix, destinationOffset = prefixBytes, startIndex = 0, endIndex = copyCount)
                    prefixBytes += copyCount
                }
                totalBytes += read
            }
        }

        val preview = prefix.copyOf(prefixBytes).toString(Charsets.UTF_8)
        assertTrue("Expected at least 200 KiB through the file descriptor, got $totalBytes bytes", totalBytes >= 200 * 1024)
        assertTrue("Expected the generated provider content, got: $preview", preview.contains("Fluid large-content transport verification line"))
    }

    private fun executeShellCommand(command: String): String {
        val descriptor = InstrumentationRegistry.getInstrumentation()
            .uiAutomation.executeShellCommand(command)
        return ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { stream ->
            stream.readBytes().toString(Charsets.UTF_8).trim()
        }
    }
}
