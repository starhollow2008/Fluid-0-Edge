package app.fluid.launcher

import org.junit.Assert.assertEquals
import org.junit.Test

class HomeRolePolicyTest {
    @Test
    fun legacyAndroidRecognizesTheSelectedHomePackage() {
        assertEquals(
            HomeRoleStatus.DEFAULT,
            HomeRolePolicy.resolve(
                apiLevel = 28,
                ownPackage = "app.fluid.launcher",
                selectedHomePackage = "app.fluid.launcher",
                homeRoleAvailable = false,
                homeRoleHeld = false,
            ),
        )
    }

    @Test
    fun legacyAndroidKeepsAnotherHomeAppAsTheFallback() {
        assertEquals(
            HomeRoleStatus.NOT_DEFAULT,
            HomeRolePolicy.resolve(
                apiLevel = 28,
                ownPackage = "app.fluid.launcher",
                selectedHomePackage = "com.android.launcher",
                homeRoleAvailable = false,
                homeRoleHeld = false,
            ),
        )
    }

    @Test
    fun modernAndroidUsesTheRoleManagerResult() {
        assertEquals(
            HomeRoleStatus.DEFAULT,
            HomeRolePolicy.resolve(
                apiLevel = 35,
                ownPackage = "app.fluid.launcher",
                selectedHomePackage = "com.android.launcher",
                homeRoleAvailable = true,
                homeRoleHeld = true,
            ),
        )
        assertEquals(
            HomeRoleStatus.NOT_DEFAULT,
            HomeRolePolicy.resolve(
                apiLevel = 35,
                ownPackage = "app.fluid.launcher",
                selectedHomePackage = "app.fluid.launcher",
                homeRoleAvailable = true,
                homeRoleHeld = false,
            ),
        )
    }

    @Test
    fun unavailableRoleIsReportedInsteadOfAssumingEligibility() {
        assertEquals(
            HomeRoleStatus.UNAVAILABLE,
            HomeRolePolicy.resolve(
                apiLevel = 35,
                ownPackage = "app.fluid.launcher",
                selectedHomePackage = null,
                homeRoleAvailable = false,
                homeRoleHeld = false,
            ),
        )
    }
}
