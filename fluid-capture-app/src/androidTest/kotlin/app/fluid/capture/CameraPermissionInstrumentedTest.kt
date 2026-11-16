package app.fluid.capture

import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CameraPermissionInstrumentedTest {
    private val device: UiDevice
        get() = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())

    @Test
    fun deniedCameraPermissionShowsSafeFallbackAndExplicitGrantAction() {
        device.executeShellCommand("pm revoke app.fluid.capture android.permission.CAMERA")

        ActivityScenario.launch(CameraPreviewActivity::class.java).use {
            assertTrue(
                "Permission explanation was not shown",
                device.wait(
                    Until.hasObject(By.text("Camera permission is required for live preview.")),
                    8_000,
                ),
            )
            assertTrue(
                "Camera permission action was not shown",
                device.hasObject(By.text("Grant camera permission")),
            )
        }
    }

    @Test
    fun cameraPermissionRevocationIsDetectedWhenActivityResumes() {
        device.executeShellCommand("pm grant app.fluid.capture android.permission.CAMERA")

        ActivityScenario.launch(CameraPreviewActivity::class.java).use { scenario ->
            assertTrue(
                "Capture screen did not open",
                device.wait(Until.hasObject(By.text("Camera preview")), 8_000),
            )

            // Revoke while the Activity is alive, then force a pause/resume so the
            // lifecycle observer re-reads PackageManager rather than trusting stale state.
            device.executeShellCommand("pm revoke app.fluid.capture android.permission.CAMERA")
            scenario.moveToState(Lifecycle.State.STARTED)
            scenario.moveToState(Lifecycle.State.RESUMED)

            assertTrue(
                "Permission revocation was not reflected after resume",
                device.wait(
                    Until.hasObject(By.text("Camera permission is unavailable. Grant it to resume preview.")),
                    8_000,
                ),
            )
            assertTrue(device.hasObject(By.text("Grant camera permission")))
        }
    }
}
