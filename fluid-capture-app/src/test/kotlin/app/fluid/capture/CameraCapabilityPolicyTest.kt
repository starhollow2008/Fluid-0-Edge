package app.fluid.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CameraCapabilityPolicyTest {
    private fun camera(
        id: String,
        facing: CameraLensFacing,
    ) = CameraCapabilities(
        cameraId = id,
        lensFacing = facing,
        hasFlashUnit = false,
        jpegResolutions = emptyList(),
        videoStabilizationModes = emptySet(),
        focalLengthsMm = emptyList(),
    )

    @Test
    fun `default camera prefers a rear lens without assuming its ID`() {
        val front = camera("4", CameraLensFacing.FRONT)
        val rear = camera("19", CameraLensFacing.BACK)

        assertEquals(rear, CameraCapabilityPolicy.defaultCamera(listOf(front, rear)))
    }

    @Test
    fun `default camera falls back to first reported camera when no rear lens exists`() {
        val external = camera("usb0", CameraLensFacing.EXTERNAL)
        val front = camera("front0", CameraLensFacing.FRONT)

        assertEquals(external, CameraCapabilityPolicy.defaultCamera(listOf(external, front)))
    }

    @Test
    fun `no camera is represented as unavailable instead of fabricated hardware`() {
        assertNull(CameraCapabilityPolicy.defaultCamera(emptyList()))
    }

    @Test
    fun `resolution options are unique and largest first`() {
        val expected = listOf(
            CameraResolution(4_000, 3_000),
            CameraResolution(1_920, 1_080),
            CameraResolution(1_280, 720),
        )

        assertEquals(
            expected,
            CameraCapabilityPolicy.normalizeResolutions(
                listOf(
                    CameraResolution(1_280, 720),
                    CameraResolution(4_000, 3_000),
                    CameraResolution(1_920, 1_080),
                    CameraResolution(4_000, 3_000),
                ),
            ),
        )
    }

    @Test
    fun `stabilization is only reported when a mode is present`() {
        assertFalse(CameraCapabilityPolicy.supportsVideoStabilization(emptySet()))
        assertFalse(CameraCapabilityPolicy.supportsVideoStabilization(setOf(0)))
        assertTrue(CameraCapabilityPolicy.supportsVideoStabilization(setOf(1)))
    }
}
