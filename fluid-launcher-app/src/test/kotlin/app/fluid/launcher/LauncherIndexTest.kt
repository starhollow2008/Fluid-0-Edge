package app.fluid.launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LauncherSearchTest {
    private val core = LauncherApp(
        id = "app.fluid.core/app.fluid.core.CoreStatusActivity",
        packageName = "app.fluid.core",
        className = "app.fluid.core.CoreStatusActivity",
        label = "Fluid Core",
        isSystemApp = false,
    )
    private val files = LauncherApp(
        id = "app.fluid.files/app.fluid.files.FilesActivity",
        packageName = "app.fluid.files",
        className = "app.fluid.files.FilesActivity",
        label = "Fluid Files",
        isSystemApp = false,
    )
    private val settings = LauncherApp(
        id = "com.android.settings/com.android.settings.Settings",
        packageName = "com.android.settings",
        className = "com.android.settings.Settings",
        label = "Settings",
        isSystemApp = true,
    )

    @Test
    fun exactNameRanksBeforePrefixAndSubstringMatches() {
        val settingsHelper = LauncherApp(
            id = "pkg.settings-helper/pkg.settings-helper.MainActivity",
            packageName = "pkg.settings-helper",
            className = "pkg.settings-helper.MainActivity",
            label = "Settings Helper",
            isSystemApp = false,
        )
        val mySettings = LauncherApp(
            id = "pkg.my-settings/pkg.my-settings.MainActivity",
            packageName = "pkg.my-settings",
            className = "pkg.my-settings.MainActivity",
            label = "My Settings",
            isSystemApp = false,
        )
        val result = LauncherSearch.rank(
            listOf(files, mySettings, settingsHelper, settings, core),
            "settings",
        )
        assertEquals(listOf(settings, settingsHelper, mySettings), result)
    }

    @Test
    fun queryMatchesCaseInsensitivelyAndIgnoresExtraWhitespace() {
        val result = LauncherSearch.rank(
            listOf(files, core),
            "  fLuId   cOrE ",
        )
        assertEquals(listOf(core), result)
    }

    @Test
    fun queryCanMatchPackageNameWhenLabelDoesNot() {
        val result = LauncherSearch.rank(listOf(settings), "android.settings")
        assertEquals(listOf(settings), result)
    }

    @Test
    fun emptyQueryReturnsTheProvidedAlphabeticalInventory() {
        assertEquals(listOf(core, files), LauncherSearch.rank(listOf(core, files), "  "))
    }

    @Test
    fun homeSettingsActionOnlyAppearsForRelevantLocalTerms() {
        assertTrue(LauncherSearch.offersHomeSettings("home"))
        assertTrue(LauncherSearch.offersHomeSettings("launcher settings"))
        assertFalse(LauncherSearch.offersHomeSettings("fluid core"))
    }
}

class FavoriteOrderTest {
    private fun app(id: String) = LauncherApp(
        id = id,
        packageName = id.substringBefore('/'),
        className = id.substringAfter('/'),
        label = id.substringBefore('/'),
        isSystemApp = false,
    )

    @Test
    fun toggleAddsAndRemovesWithoutDuplicates() {
        val first = FavoriteOrder.toggle(emptyList(), "a/A")
        assertEquals(listOf("a/A"), first)
        assertEquals(emptyList<String>(), FavoriteOrder.toggle(first, "a/A"))
    }

    @Test
    fun movingFavoriteChangesOnlyTheRequestedPosition() {
        val initial = listOf("a/A", "b/B", "c/C")
        assertEquals(
            listOf("b/B", "a/A", "c/C"),
            FavoriteOrder.move(initial, "a/A", 1),
        )
        assertEquals(initial, FavoriteOrder.move(initial, "a/A", -1))
        assertEquals(initial, FavoriteOrder.move(initial, "missing/M", 1))
    }

    @Test
    fun reconcileRetainsOrderAndDropsUninstalledComponents() {
        val saved = listOf("b/B", "gone/G", "a/A", "b/B")
        val installed = listOf(app("a/A"), app("b/B"))
        assertEquals(
            listOf("b/B", "a/A"),
            FavoriteOrder.reconcile(saved, installed),
        )
    }

    @Test
    fun alphabeticalOrderingIsStableAndDeduplicatesComponents() {
        val alpha = app("pkg.alpha/A").copy(label = "Alpha")
        val beta = app("pkg.beta/B").copy(label = "Beta")
        assertEquals(
            listOf(alpha, beta),
            LauncherAppOrdering.stableAlphabetical(listOf(beta, alpha, alpha)),
        )
    }
}
