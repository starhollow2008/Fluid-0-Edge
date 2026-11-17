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
        // CI resets CAMERA before instrumentation starts. Do not revoke it from this
        // process: Android terminates the target UID when a runtime permission changes,
        // which also terminates the in-process instrumentation runner.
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
    fun deniedPermissionStateIsRecheckedWhenActivityResumes() {
        ActivityScenario.launch(CameraPreviewActivity::class.java).use { scenario ->
            assertTrue(
                "Capture screen did not start in the denied-permission state",
                device.wait(
                    Until.hasObject(By.text("Camera permission is required for live preview.")),
                    8_000,
                ),
            )

            scenario.moveToState(Lifecycle.State.STARTED)
            scenario.moveToState(Lifecycle.State.RESUMED)

            assertTrue(
                "Denied permission state was not retained after Activity resume",
                device.wait(
                    Until.hasObject(By.text("Camera permission is unavailable. Grant it to resume preview.")),
                    8_000,
                ),
            )
            assertTrue(device.hasObject(By.text("Grant camera permission")))
        }
    }
}
