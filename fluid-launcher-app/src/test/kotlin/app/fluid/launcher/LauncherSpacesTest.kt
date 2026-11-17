package app.fluid.launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LauncherSpacePolicyTest {
    private val notes = app("notes", "Notes")
    private val camera = app("camera", "Camera")
    private val maps = app("maps", "Maps")
    private val apps = listOf(notes, camera, maps)

    @Test
    fun createRejectsBlankDuplicateAndExcessiveSpaceNames() {
        assertNull(LauncherSpacePolicy.create(emptyList(), "one", "  "))
        assertNull(LauncherSpacePolicy.create(listOf(space("one", "Work")), "two", " work "))
        assertNotNull(LauncherSpacePolicy.create(emptyList(), "one", " Personal "))
        val many = (1..12).map { space("space-$it", "Space $it") }
        assertNull(LauncherSpacePolicy.create(many, "space-13", "Overflow"))
    }

    @Test
    fun eachSpaceKeepsItsOwnAppFilterAndFavoriteOrder() {
        val personal = space("personal", "Personal").copy(
            includedAppIds = listOf(notes.id, camera.id),
            favoriteIds = listOf(camera.id, notes.id),
        )
        val work = space("work", "Work").copy(
            includedAppIds = listOf(maps.id),
            favoriteIds = listOf(maps.id),
        )

        assertEquals(listOf(camera.id, notes.id), personal.favoriteIds)
        assertEquals(listOf(maps.id), work.favoriteIds)
        assertEquals(listOf(notes, camera), LauncherSpacePolicy.visibleApps(
            apps, personal, emptySet(), manageSpaceApps = false, manageHiddenApps = false,
        ))
        assertEquals(listOf(maps), LauncherSpacePolicy.visibleApps(
            apps, work, emptySet(), manageSpaceApps = false, manageHiddenApps = false,
        ))
    }

    @Test
    fun managerShowsUnassignedAppsAndMembershipRemovalDropsSpaceFavorite() {
        val personal = space("personal", "Personal").copy(
            includedAppIds = listOf(notes.id),
            favoriteIds = listOf(notes.id),
        )
        assertEquals(
            apps,
            LauncherSpacePolicy.visibleApps(
                apps, personal, emptySet(), manageSpaceApps = true, manageHiddenApps = false,
            ),
        )

        val added = LauncherSpacePolicy.toggleMembership(personal, camera.id)
        assertEquals(listOf(notes.id, camera.id), added.includedAppIds)
        val removed = LauncherSpacePolicy.toggleMembership(added, notes.id)
        assertEquals(listOf(camera.id), removed.includedAppIds)
        assertTrue(removed.favoriteIds.isEmpty())
    }

    @Test
    fun favoritingAnAppInASpaceAlsoAddsItToThatSpaceFilter() {
        val empty = space("media", "Media")
        val updated = LauncherSpacePolicy.toggleFavorite(empty, maps.id)
        assertEquals(listOf(maps.id), updated.includedAppIds)
        assertEquals(listOf(maps.id), updated.favoriteIds)
        assertTrue(LauncherSpacePolicy.toggleFavorite(updated, maps.id).favoriteIds.isEmpty())
    }

    @Test
    fun reconciliationDropsUninstalledMembershipAndFavoriteIds() {
        val stale = space("work", "Work").copy(
            includedAppIds = listOf(notes.id, "removed/.Main"),
            favoriteIds = listOf("removed/.Main", notes.id),
        )
        val result = LauncherSpacePolicy.reconcile(listOf(stale), apps).single()
        assertEquals(listOf(notes.id), result.includedAppIds)
        assertEquals(listOf(notes.id), result.favoriteIds)
    }

    @Test
    fun hiddenAppsAreExcludedFromNormalSearchAndOnlyVisibleInExplicitHiddenManager() {
        val hidden = setOf(notes.id)
        assertEquals(
            listOf(camera, maps),
            LauncherSpacePolicy.visibleApps(
                apps, null, hidden, manageSpaceApps = false, manageHiddenApps = false,
            ),
        )
        assertEquals(
            listOf(notes),
            LauncherSpacePolicy.visibleApps(
                apps, null, hidden, manageSpaceApps = false, manageHiddenApps = true,
            ),
        )
        assertEquals(emptySet<String>(), LauncherSpacePolicy.toggleHidden(hidden, notes.id))
        assertEquals(hidden + camera.id, LauncherSpacePolicy.toggleHidden(hidden, camera.id))
    }

    private fun space(id: String, name: String) = LauncherSpace(id = id, name = name)

    private fun app(id: String, name: String) = LauncherApp(
        id = "app.example.$id/app.example.$id.MainActivity",
        packageName = "app.example.$id",
        className = "app.example.$id.MainActivity",
        label = name,
        isSystemApp = false,
    )
}
