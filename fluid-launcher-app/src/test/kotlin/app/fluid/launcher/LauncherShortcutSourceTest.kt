package app.fluid.launcher

import android.content.ComponentName
import android.content.pm.LauncherApps
import android.content.pm.ShortcutInfo
import android.os.Process
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LauncherShortcutSourceTest {
    private val context
        get() = RuntimeEnvironment.getApplication()
    private val user
        get() = Process.myUserHandle()

    @Test
    fun queryRequiresCurrentLauncherHostPermission() {
        val access = FakeShortcutAccess().apply { hostPermission = false }
        val result = source(access).query(app())

        assertEquals(LauncherShortcutStatus.HOST_PERMISSION_REQUIRED, result.status)
        assertTrue(result.shortcuts.isEmpty())
        assertFalse(access.queryCalled)
    }

    @Test
    fun queryRequestsDynamicManifestAndThisLaunchersPinnedShortcuts() {
        val access = FakeShortcutAccess().apply {
            shortcuts = listOf(
                shortcut("z", "Z", "Zulu"),
                shortcut("a", "A", "Alpha"),
            )
        }

        val result = source(access).query(app())

        assertEquals(LauncherShortcutStatus.AVAILABLE, result.status)
        assertEquals(listOf("Alpha", "Zulu"), result.shortcuts.map { it.label })
        assertEquals(
            LauncherApps.ShortcutQuery.FLAG_MATCH_DYNAMIC or
                LauncherApps.ShortcutQuery.FLAG_MATCH_MANIFEST or
                LauncherApps.ShortcutQuery.FLAG_MATCH_PINNED,
            access.queryFlags,
        )
        assertEquals(context.packageName, access.requestedPackage)
        assertEquals(
            ComponentName(context.packageName, "${context.packageName}.MainActivity"),
            access.requestedActivity,
        )
        assertEquals(user, access.requestedUser)
    }

    @Test
    fun anEmptySuccessfulQueryIsDifferentFromAnAndroidQueryFailure() {
        val empty = source(FakeShortcutAccess()).query(app())
        val failedAccess = FakeShortcutAccess().apply {
            queryFailure = IllegalStateException("profile locked")
        }
        val failed = source(failedAccess).query(app())

        assertEquals(LauncherShortcutStatus.AVAILABLE, empty.status)
        assertTrue(empty.shortcuts.isEmpty())
        assertEquals(LauncherShortcutStatus.QUERY_FAILED, failed.status)
        assertTrue(failed.shortcuts.isEmpty())
    }

    @Test
    fun hostPermissionCheckFailureIsReportedAsTemporaryUnavailability() {
        val access = FakeShortcutAccess().apply {
            permissionFailure = IllegalStateException("user locked")
        }

        val result = source(access).query(app())

        assertEquals(LauncherShortcutStatus.TEMPORARILY_UNAVAILABLE, result.status)
        assertFalse(access.queryCalled)
    }

    @Test
    fun launchRechecksHostPermissionAndReportsPlatformFailure() {
        val access = FakeShortcutAccess()
        val source = source(access)
        val target = LauncherAppShortcut(context.packageName, "compose", "Compose", "Compose")

        access.hostPermission = false
        assertFalse(source.launch(target))
        assertFalse(access.launchCalled)

        access.hostPermission = true
        assertTrue(source.launch(target))
        assertTrue(access.launchCalled)
        assertEquals(context.packageName, access.launchedPackage)
        assertEquals("compose", access.launchedShortcutId)

        access.launchFailure = IllegalStateException("shortcut removed")
        assertFalse(source.launch(target))
    }

    private fun source(access: FakeShortcutAccess) =
        LauncherShortcutSource.withAccessForTest(access, user)

    private fun app(): LauncherApp {
        val packageName = context.packageName
        val className = "$packageName.MainActivity"
        return LauncherApp(
            id = "$packageName/$className",
            packageName = packageName,
            className = className,
            label = "Test app",
            isSystemApp = false,
        )
    }

    private fun shortcut(id: String, shortLabel: String, longLabel: String) =
        ShortcutInfo.Builder(context, id)
            .setActivity(ComponentName(context.packageName, "${context.packageName}.MainActivity"))
            .setShortLabel(shortLabel)
            .setLongLabel(longLabel)
            .build()

    private class FakeShortcutAccess : LauncherShortcutAccess {
        var hostPermission = true
        var permissionFailure: RuntimeException? = null
        var queryFailure: RuntimeException? = null
        var launchFailure: RuntimeException? = null
        var shortcuts: List<ShortcutInfo> = emptyList()
        var queryCalled = false
        var queryFlags = 0
        var requestedPackage: String? = null
        var requestedActivity: ComponentName? = null
        var requestedUser: android.os.UserHandle? = null
        var launchCalled = false
        var launchedPackage: String? = null
        var launchedShortcutId: String? = null

        override fun hasShortcutHostPermission(): Boolean {
            permissionFailure?.let { throw it }
            return hostPermission
        }

        override fun getShortcuts(
            packageName: String,
            activity: ComponentName,
            queryFlags: Int,
            user: android.os.UserHandle,
        ): List<ShortcutInfo> {
            queryCalled = true
            requestedPackage = packageName
            requestedActivity = activity
            requestedUser = user
            this.queryFlags = queryFlags
            queryFailure?.let { throw it }
            return shortcuts
        }

        override fun startShortcut(
            packageName: String,
            shortcutId: String,
            user: android.os.UserHandle,
        ) {
            launchFailure?.let { throw it }
            launchCalled = true
            launchedPackage = packageName
            launchedShortcutId = shortcutId
        }
    }
}
