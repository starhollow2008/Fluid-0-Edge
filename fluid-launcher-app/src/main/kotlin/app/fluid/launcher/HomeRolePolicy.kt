package app.fluid.launcher

/**
 * The state needed by the launcher shell to explain whether it currently owns HOME.
 *
 * This policy is deliberately pure so API-level and role-availability edge cases can be
 * verified without assuming a particular device's Settings implementation.
 */
internal enum class HomeRoleStatus {
    DEFAULT,
    NOT_DEFAULT,
    UNAVAILABLE,
}

internal object HomeRolePolicy {
    private const val ROLE_MANAGER_API = 29

    fun resolve(
        apiLevel: Int,
        ownPackage: String,
        selectedHomePackage: String?,
        homeRoleAvailable: Boolean,
        homeRoleHeld: Boolean,
    ): HomeRoleStatus {
        if (apiLevel >= ROLE_MANAGER_API) {
            if (!homeRoleAvailable) return HomeRoleStatus.UNAVAILABLE
            return if (homeRoleHeld) HomeRoleStatus.DEFAULT else HomeRoleStatus.NOT_DEFAULT
        }

        return if (selectedHomePackage == ownPackage) {
            HomeRoleStatus.DEFAULT
        } else {
            HomeRoleStatus.NOT_DEFAULT
        }
    }
}

internal fun HomeRoleStatus.description(): String = when (this) {
    HomeRoleStatus.DEFAULT ->
        "Fluid is selected as your Home app. You can change this any time in Android settings."
    HomeRoleStatus.NOT_DEFAULT ->
        "Fluid is available as a normal app. Your current Home app stays in place until you choose Fluid."
    HomeRoleStatus.UNAVAILABLE ->
        "This device does not expose the Android Home role request. Use Home settings to choose a launcher."
}
