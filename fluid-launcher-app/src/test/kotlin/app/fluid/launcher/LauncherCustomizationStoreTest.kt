package app.fluid.launcher

import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LauncherCustomizationStoreTest {
    private val context: Context
        get() = RuntimeEnvironment.getApplication()

    @Test
    fun spacesFiltersFavoriteOrderHiddenAppsAndGesturePreferencesSurviveReload() {
        val store = SharedPreferencesLauncherCustomizationStore(context)
        val personal = LauncherSpace(
            id = "space-personal",
            name = "Personal",
            includedAppIds = listOf("a/.Main", "b/.Main"),
            favoriteIds = listOf("b/.Main", "a/.Main"),
        )
        val work = LauncherSpace(
            id = "space-work",
            name = "Work",
            includedAppIds = listOf("c/.Main"),
            favoriteIds = listOf("c/.Main"),
        )
        val hidden = setOf("secret/.Main")
        val gestures = LauncherGesturePreferences(
            swipeUp = LauncherGestureAction.TOGGLE_HIDDEN_APPS,
            swipeDown = LauncherGestureAction.TOGGLE_SPACE_APP_MANAGER,
            hapticsEnabled = false,
        )

        store.saveSpaces(listOf(personal, work))
        store.saveHiddenAppIds(hidden)
        store.saveGesturePreferences(gestures)

        val reloaded = SharedPreferencesLauncherCustomizationStore(context)
        assertEquals(listOf(personal, work), reloaded.loadSpaces())
        assertEquals(hidden, reloaded.loadHiddenAppIds())
        assertEquals(gestures, reloaded.loadGesturePreferences())
    }

    @Test
    fun malformedSpaceJsonFallsBackToAnEmptySpaceList() {
        context.getSharedPreferences("fluid_launcher_customization_v1", Context.MODE_PRIVATE)
            .edit()
            .putString("spaces_json_v1", "{bad json")
            .commit()

        assertTrue(SharedPreferencesLauncherCustomizationStore(context).loadSpaces().isEmpty())
    }
}
