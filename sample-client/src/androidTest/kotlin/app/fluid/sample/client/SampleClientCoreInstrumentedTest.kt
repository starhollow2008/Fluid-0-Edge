package app.fluid.sample.client

import android.content.Intent
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import org.junit.Assert.assertNotNull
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
    private val instrumentation
        get() = InstrumentationRegistry.getInstrumentation()
    private val device
        get() = UiDevice.getInstance(instrumentation)

    @Test
    fun clientConnectsToCoreAndDisplaysFailClosedScopeDenial() {
        launchClient()

        assertVisible("Core state: Connected")
        clickVisible("Invoke fluid.sample.echo")
        assertVisible("scope.denied")
    }

    @Test
    fun unknownCapabilityReturnsTypedUnavailableFailure() {
        launchClient()

        assertVisible("Core state: Connected")
        clickVisible("Invoke unregistered capability")
        assertVisible("capability.unknown")
    }

    @Test
    fun clientRemainsUsableWhenCorePackageIsUnavailable() {
        val disableResult = device.executeShellCommand(
            "pm disable-user --user 0 app.fluid.core",
        )
        assertTrue(
            "Core must be disabled for the unavailable-path test: $disableResult",
            disableResult.contains("disabled-user"),
        )

        try {
            launchClient()
            assertVisible("Core state: Unavailable", timeoutMs = 60_000)
            clickVisible("Invoke fluid.sample.echo")
            assertVisible("core.unavailable")
        } finally {
            // Restore the clean-emulator package state even if an assertion fails.
            device.executeShellCommand("pm enable --user 0 app.fluid.core")
        }
    }

    @Test
    fun largeProviderContentIsStreamedThroughAContentUriFileDescriptor() {
        val context = instrumentation.targetContext
        val uri = Uri.parse("content://app.fluid.sample.provider.large/report.txt")
        assertTrue(
            "Provider should declare a text MIME type",
            context.contentResolver.getType(uri) == "text/plain",
        )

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
                    buffer.copyInto(
                        prefix,
                        destinationOffset = prefixBytes,
                        startIndex = 0,
                        endIndex = copyCount,
                    )
                    prefixBytes += copyCount
                }
                totalBytes += read
            }
        }

        val preview = prefix.copyOf(prefixBytes).toString(Charsets.UTF_8)
        assertTrue(
            "Expected at least 200 KiB through the file descriptor, got $totalBytes bytes",
            totalBytes >= 200 * 1024,
        )
        assertTrue(
            "Expected generated provider content, got: $preview",
            preview.contains("Fluid large-content transport verification line"),
        )
    }

    private fun launchClient() {
        // Do not run `pm clear` here: instrumentation runs in the target package process,
        // and clearing the target package kills the test runner itself. CLEAR_TASK resets
        // the activity task without terminating instrumentation or altering app data.
        val launchIntent: Intent = requireNotNull(
            instrumentation.targetContext.packageManager
                .getLaunchIntentForPackage("app.fluid.sample.client"),
        ) { "Sample Client must declare a launchable activity" }
        instrumentation.startActivitySync(
            launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
        )
    }

    private fun assertVisible(text: String, timeoutMs: Long = 20_000): UiObject2 {
        val selector = By.textContains(text)
        assertTrue("Timed out waiting for UI text: $text", device.wait(Until.hasObject(selector), timeoutMs))
        return assertNotNullAndReturn(device.findObject(selector), text)
    }

    private fun clickVisible(text: String) {
        assertVisible(text).click()
    }

    private fun assertNotNullAndReturn(element: UiObject2?, description: String): UiObject2 {
        assertNotNull("Expected visible UI element: $description", element)
        return requireNotNull(element)
    }
}
