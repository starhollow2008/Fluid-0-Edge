package app.fluid.launcher

import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.app.role.RoleManager
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Native HOME host with a local installed-app index. Inventory refresh and metadata lookup run
 * away from the UI thread; favorites remain owned by this application in private preferences.
 */
class LauncherActivity : ComponentActivity() {
    private var homeRoleStatus by mutableStateOf(HomeRoleStatus.NOT_DEFAULT)
    private var setupNotice by androidx.compose.runtime.mutableStateOf<String?>(null)
    private var installedApps by androidx.compose.runtime.mutableStateOf<List<LauncherApp>>(emptyList())
    private var favoriteIds by androidx.compose.runtime.mutableStateOf<List<String>>(emptyList())
    private var searchQuery by mutableStateOf("")
    private var loadingApps by mutableStateOf(true)

    private lateinit var favoriteStore: FavoriteStore
    private lateinit var iconLoader: LauncherIconLoader
    private var inventoryRefreshJob: Job? = null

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
        iconLoader = LauncherIconLoader(packageManager, ContextCompat.getMainExecutor(this))

        androidx.core.view.WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = android.graphics.Color.TRANSPARENT
        window.navigationBarColor = android.graphics.Color.TRANSPARENT
        androidx.core.view.WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = true
            isAppearanceLightNavigationBars = true
        }

        setContent {
            MaterialTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background,
                ) {
                    LauncherScreen(
                        homeStatus = homeRoleStatus,
                        setupNotice = setupNotice,
                        apps = installedApps,
                        favoriteIds = favoriteIds,
                        query = searchQuery,
                        loading = loadingApps,
                        iconLoader = iconLoader,
                        onQueryChanged = { searchQuery = it },
                        onOpenHomeRole = ::requestHomeRole,
                        onOpenHomeSettings = ::openHomeSettings,
                        onLaunch = ::launchApp,
                        onToggleFavorite = ::toggleFavorite,
                        onMoveFavorite = ::moveFavorite,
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
            val reconciled = FavoriteOrder.reconcile(favoriteStore.load(), result)
            favoriteIds = reconciled
            favoriteStore.save(reconciled)
            loadingApps = false
        }
    }

    private fun toggleFavorite(app: LauncherApp) {
        val updated = FavoriteOrder.toggle(favoriteIds, app.id)
        favoriteIds = updated
        favoriteStore.save(updated)
    }

    private fun moveFavorite(app: LauncherApp, offset: Int) {
        val updated = FavoriteOrder.move(favoriteIds, app.id, offset)
        if (updated != favoriteIds) {
            favoriteIds = updated
            favoriteStore.save(updated)
        }
    }

    private fun launchApp(app: LauncherApp) {
        val intent = Intent(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_LAUNCHER)
            .setComponent(ComponentName(app.packageName, app.className))
        try {
            startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            // The app may have been removed/disabled after the inventory snapshot.
            setupNotice = "${app.label} is no longer available. The app index will refresh."
            refreshInstalledApps()
        } catch (_: SecurityException) {
            setupNotice = "Android did not allow ${app.label} to open. The app index will refresh."
            refreshInstalledApps()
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
