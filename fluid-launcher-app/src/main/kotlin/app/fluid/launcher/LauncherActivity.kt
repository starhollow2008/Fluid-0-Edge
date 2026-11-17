package app.fluid.launcher

import android.app.role.RoleManager
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Intent
import android.content.pm.LauncherApps
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.core.view.WindowCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

/**
 * Native HOME host with local app inventory, independent Spaces, hidden-app policy and gestures.
 * Inventory and shortcut queries run off the main thread. All user customization remains private
 * to the Launcher package and ordinary app discovery never depends on Fluid Core or AI.
 */
class LauncherActivity : ComponentActivity() {
    private var homeRoleStatus by mutableStateOf(HomeRoleStatus.NOT_DEFAULT)
    private var setupNotice by mutableStateOf<String?>(null)
    private var installedApps by mutableStateOf<List<LauncherApp>>(emptyList())
    private var favoriteIds by mutableStateOf<List<String>>(emptyList())
    private var searchQuery by mutableStateOf("")
    private var loadingApps by mutableStateOf(true)

    private var spaces by mutableStateOf<List<LauncherSpace>>(emptyList())
    private var selectedSpaceId by mutableStateOf<String?>(null)
    private var hiddenAppIds by mutableStateOf<Set<String>>(emptySet())
    private var manageSpaceApps by mutableStateOf(false)
    private var manageHiddenApps by mutableStateOf(false)
    private var gesturePreferences by mutableStateOf(LauncherGesturePreferences())

    private var shortcutTarget by mutableStateOf<LauncherApp?>(null)
    private var shortcutResult by mutableStateOf<LauncherShortcutQueryResult?>(null)
    private var shortcutsLoading by mutableStateOf(false)

    private lateinit var favoriteStore: FavoriteStore
    private lateinit var iconLoader: LauncherIconLoader
    private lateinit var customizationStore: LauncherCustomizationStore
    private lateinit var shortcutSource: LauncherShortcutSource
    private var inventoryRefreshJob: Job? = null
    private var shortcutQueryJob: Job? = null

    private val homeRoleRequest =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            refreshHomeRoleStatus()
            setupNotice = if (homeRoleStatus == HomeRoleStatus.DEFAULT) {
                "Fluid is now your Home app."
            } else {
                "No change was made. Your existing Home app remains available."
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        favoriteStore = SharedPreferencesFavoriteStore(applicationContext)
        favoriteIds = favoriteStore.load()
        iconLoader = LauncherIconLoader(packageManager, ContextCompat.getMainExecutor(this))
        customizationStore = SharedPreferencesLauncherCustomizationStore(applicationContext)
        shortcutSource = LauncherShortcutSource(
            getSystemService(LauncherApps::class.java),
            Process.myUserHandle(),
        )
        spaces = customizationStore.loadSpaces()
        hiddenAppIds = customizationStore.loadHiddenAppIds()
        gesturePreferences = customizationStore.loadGesturePreferences()

        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = android.graphics.Color.TRANSPARENT
        window.navigationBarColor = android.graphics.Color.TRANSPARENT
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = true
            isAppearanceLightNavigationBars = true
        }

        setContent {
            val activeSpace = spaces.firstOrNull { it.id == selectedSpaceId }
            val visibleApps = LauncherSpacePolicy.visibleApps(
                apps = installedApps,
                space = activeSpace,
                hiddenAppIds = hiddenAppIds,
                manageSpaceApps = manageSpaceApps,
                manageHiddenApps = manageHiddenApps,
            )
            MaterialTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background,
                ) {
                    LauncherScreen(
                        homeStatus = homeRoleStatus,
                        setupNotice = setupNotice,
                        apps = visibleApps,
                        favoriteIds = activeSpace?.favoriteIds ?: favoriteIds,
                        query = searchQuery,
                        loading = loadingApps,
                        iconLoader = iconLoader,
                        spaces = spaces,
                        selectedSpaceId = selectedSpaceId,
                        hiddenAppIds = hiddenAppIds,
                        manageSpaceApps = manageSpaceApps,
                        manageHiddenApps = manageHiddenApps,
                        gesturePreferences = gesturePreferences,
                        shortcutTarget = shortcutTarget,
                        shortcutResult = shortcutResult,
                        shortcutsLoading = shortcutsLoading,
                        onQueryChanged = { searchQuery = it },
                        onOpenHomeRole = ::requestHomeRole,
                        onOpenHomeSettings = ::openHomeSettings,
                        onLaunch = ::launchApp,
                        onToggleFavorite = ::toggleFavorite,
                        onMoveFavorite = ::moveFavorite,
                        onSelectSpace = ::selectSpace,
                        onCreateSpace = ::createSpace,
                        onDeleteSpace = ::deleteSelectedSpace,
                        onToggleSpaceAppManager = { manageSpaceApps = !manageSpaceApps },
                        onToggleHiddenApps = ::toggleHiddenAppManager,
                        onToggleSpaceMembership = ::toggleSpaceMembership,
                        onToggleHiddenApp = ::toggleHiddenApp,
                        onAppInfo = ::openAppInfo,
                        onShowShortcuts = ::showAppShortcuts,
                        onDismissShortcuts = ::dismissShortcuts,
                        onLaunchShortcut = ::launchShortcut,
                        onGesturePreferencesChanged = ::updateGesturePreferences,
                    )
                }
            }
        }
        refreshHomeRoleStatus()
    }

    override fun onResume() {
        super.onResume()
        refreshHomeRoleStatus()
        refreshInstalledApps()
    }

    override fun onDestroy() {
        inventoryRefreshJob?.cancel()
        shortcutQueryJob?.cancel()
        iconLoader.close()
        super.onDestroy()
    }

    private fun refreshInstalledApps() {
        inventoryRefreshJob?.cancel()
        inventoryRefreshJob = lifecycleScope.launch {
            loadingApps = installedApps.isEmpty()
            val result = withContext(Dispatchers.IO) {
                LauncherAppInventory(packageManager, packageName).load()
            }
            if (isFinishing || isDestroyed) return@launch

            installedApps = result
            // Reconcile the current in-memory state, not a stale preference snapshot. A refresh
            // can finish after the user creates a Space or changes favorites/hidden apps.
            val reconciledGlobalFavorites = FavoriteOrder.reconcile(favoriteIds, result)
            favoriteIds = reconciledGlobalFavorites
            favoriteStore.save(reconciledGlobalFavorites)

            val installedIds = result.mapTo(hashSetOf()) { it.id }
            spaces = LauncherSpacePolicy.reconcile(spaces, result)
            customizationStore.saveSpaces(spaces)
            hiddenAppIds = hiddenAppIds.intersect(installedIds)
            customizationStore.saveHiddenAppIds(hiddenAppIds)
            if (selectedSpaceId != null && spaces.none { it.id == selectedSpaceId }) {
                selectedSpaceId = null
                manageSpaceApps = false
            }
            loadingApps = false
        }
    }

    private fun activeSpace(): LauncherSpace? =
        spaces.firstOrNull { it.id == selectedSpaceId }

    private fun persistSpaces(updated: List<LauncherSpace>) {
        spaces = updated
        customizationStore.saveSpaces(updated)
    }

    private fun updateSpace(updated: LauncherSpace) {
        persistSpaces(spaces.map { if (it.id == updated.id) updated else it })
    }

    private fun toggleFavorite(app: LauncherApp) {
        val space = activeSpace()
        if (space == null) {
            val updated = FavoriteOrder.toggle(favoriteIds, app.id)
            favoriteIds = updated
            favoriteStore.save(updated)
        } else {
            updateSpace(LauncherSpacePolicy.toggleFavorite(space, app.id))
        }
    }

    private fun moveFavorite(app: LauncherApp, offset: Int) {
        val space = activeSpace()
        if (space == null) {
            val updated = FavoriteOrder.move(favoriteIds, app.id, offset)
            if (updated != favoriteIds) {
                favoriteIds = updated
                favoriteStore.save(updated)
            }
        } else {
            updateSpace(LauncherSpacePolicy.moveFavorite(space, app.id, offset))
        }
    }

    private fun selectSpace(id: String?) {
        selectedSpaceId = id?.takeIf { candidate -> spaces.any { it.id == candidate } }
        manageSpaceApps = false
        manageHiddenApps = false
        searchQuery = ""
        setupNotice = null
    }

    private fun createSpace(rawName: String) {
        val created = LauncherSpacePolicy.create(
            existing = spaces,
            id = "space-${UUID.randomUUID()}",
            rawName = rawName,
        )
        if (created == null) {
            setupNotice = "Choose a unique Space name. Up to 12 Spaces are supported."
            return
        }
        persistSpaces(spaces + created)
        selectedSpaceId = created.id
        manageSpaceApps = true
        manageHiddenApps = false
        searchQuery = ""
        setupNotice = "Space created. Choose installed apps to add to it."
    }

    private fun deleteSelectedSpace() {
        val id = selectedSpaceId ?: return
        persistSpaces(spaces.filterNot { it.id == id })
        selectedSpaceId = null
        manageSpaceApps = false
        manageHiddenApps = false
        searchQuery = ""
        setupNotice = "Space deleted. Installed apps and their data were not changed."
    }

    private fun toggleSpaceMembership(app: LauncherApp) {
        val space = activeSpace() ?: return
        updateSpace(LauncherSpacePolicy.toggleMembership(space, app.id))
    }

    private fun toggleHiddenApp(app: LauncherApp) {
        hiddenAppIds = LauncherSpacePolicy.toggleHidden(hiddenAppIds, app.id)
        customizationStore.saveHiddenAppIds(hiddenAppIds)
        setupNotice = if (app.id in hiddenAppIds) {
            "${app.label} is hidden from Launcher search and normal app lists."
        } else {
            "${app.label} is visible in Launcher again."
        }
    }

    private fun toggleHiddenAppManager() {
        manageHiddenApps = !manageHiddenApps
        manageSpaceApps = false
        searchQuery = ""
    }

    private fun updateGesturePreferences(updated: LauncherGesturePreferences) {
        gesturePreferences = updated
        customizationStore.saveGesturePreferences(updated)
    }

    private fun launchApp(app: LauncherApp) {
        val intent = Intent(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_LAUNCHER)
            .setComponent(ComponentName(app.packageName, app.className))
        try {
            startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            setupNotice = "${app.label} is no longer available. The app index will refresh."
            refreshInstalledApps()
        } catch (_: SecurityException) {
            setupNotice = "Android did not allow ${app.label} to open. The app index will refresh."
            refreshInstalledApps()
        }
    }

    private fun openAppInfo(app: LauncherApp) {
        val intent = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.fromParts("package", app.packageName, null),
        )
        runCatching { startActivity(intent) }
            .onFailure { setupNotice = "Android app information could not be opened for ${app.label}." }
    }

    private fun showAppShortcuts(app: LauncherApp) {
        shortcutQueryJob?.cancel()
        shortcutTarget = app
        shortcutResult = null
        shortcutsLoading = true
        shortcutQueryJob = lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                shortcutSource.query(app)
            }
            if (shortcutTarget?.id == app.id && !isFinishing && !isDestroyed) {
                shortcutResult = result
                shortcutsLoading = false
            }
        }
    }

    private fun dismissShortcuts() {
        shortcutQueryJob?.cancel()
        shortcutTarget = null
        shortcutResult = null
        shortcutsLoading = false
    }

    private fun launchShortcut(shortcut: LauncherAppShortcut) {
        if (shortcutSource.launch(shortcut)) {
            dismissShortcuts()
        } else {
            setupNotice = "Android could not launch this app shortcut. The app itself remains available."
        }
    }

    private fun refreshHomeRoleStatus() {
        val roleManager = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            getSystemService(RoleManager::class.java)
        } else {
            null
        }

        val roleAvailable = roleManager?.isRoleAvailable(RoleManager.ROLE_HOME) == true
        val roleHeld = roleManager?.isRoleHeld(RoleManager.ROLE_HOME) == true
        homeRoleStatus = HomeRolePolicy.resolve(
            apiLevel = Build.VERSION.SDK_INT,
            ownPackage = packageName,
            selectedHomePackage = if (roleManager == null) currentHomePackage() else null,
            homeRoleAvailable = roleAvailable,
            homeRoleHeld = roleHeld,
        )
    }

    private fun currentHomePackage(): String? {
        val homeIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        return packageManager
            .resolveActivity(homeIntent, android.content.pm.PackageManager.MATCH_DEFAULT_ONLY)
            ?.activityInfo
            ?.packageName
    }

    private fun requestHomeRole() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val roleManager = getSystemService(RoleManager::class.java)
            if (roleManager != null && roleManager.isRoleAvailable(RoleManager.ROLE_HOME)) {
                if (roleManager.isRoleHeld(RoleManager.ROLE_HOME)) {
                    refreshHomeRoleStatus()
                    return
                }
                homeRoleRequest.launch(roleManager.createRequestRoleIntent(RoleManager.ROLE_HOME))
                return
            }
            setupNotice = "The Home role is unavailable here. Opening Android Home settings instead."
        }
        openHomeSettings()
    }

    private fun openHomeSettings() {
        val actions = listOf(
            Settings.ACTION_HOME_SETTINGS,
            Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS,
            Settings.ACTION_SETTINGS,
        )
        val settingsIntent = actions
            .asSequence()
            .map(::Intent)
            .firstOrNull { it.resolveActivity(packageManager) != null }

        if (settingsIntent == null) {
            setupNotice = "Android did not provide a Home settings screen on this device."
            return
        }

        try {
            startActivity(settingsIntent)
        } catch (_: ActivityNotFoundException) {
            setupNotice = "Android Home settings could not be opened. Fluid remains available as a normal app."
        }
    }
}
