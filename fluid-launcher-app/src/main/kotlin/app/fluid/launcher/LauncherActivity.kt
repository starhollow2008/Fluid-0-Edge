package app.fluid.launcher

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.app.role.RoleManager
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.verticalScroll
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat

/**
 * First Fluid Launcher shell.
 *
 * It remains a normal launchable activity until the user explicitly selects it as HOME.
 * The activity does not start Core, AI, network work, or icon generation on its first frame.
 */
class LauncherActivity : ComponentActivity() {
    private var homeRoleStatus by mutableStateOf(HomeRoleStatus.NOT_DEFAULT)
    private var setupNotice by mutableStateOf<String?>(null)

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

        // Draw edge-to-edge, then keep content inside safe drawing insets so cutouts and
        // system bars cannot cover the controls. Back behavior remains Android's default.
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = android.graphics.Color.TRANSPARENT
        window.navigationBarColor = android.graphics.Color.TRANSPARENT
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = true
            isAppearanceLightNavigationBars = true
        }

        setContent {
            MaterialTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background,
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .windowInsetsPadding(WindowInsets.safeDrawing)
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 24.dp, vertical = 28.dp),
                        verticalArrangement = Arrangement.spacedBy(18.dp),
                    ) {
                        Text(
                            text = "Fluid Launcher",
                            style = MaterialTheme.typography.displaySmall,
                        )
                        Text(
                            text = "Your home, in motion",
                            style = MaterialTheme.typography.headlineSmall,
                        )
                        Text(
                            text = "A quieter starting point for the apps and actions you use.",
                            style = MaterialTheme.typography.bodyLarge,
                        )

                        Card(modifier = Modifier.fillMaxWidth()) {
                            Column(
                                modifier = Modifier.padding(20.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Text(
                                    text = "Home app status",
                                    style = MaterialTheme.typography.titleMedium,
                                )
                                Text(
                                    text = homeRoleStatus.description(),
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                            }
                        }

                        Button(
                            onClick = ::requestHomeRole,
                            modifier = Modifier.fillMaxWidth(),
                            enabled = homeRoleStatus != HomeRoleStatus.DEFAULT,
                        ) {
                            Text(
                                if (homeRoleStatus == HomeRoleStatus.DEFAULT) {
                                    "Fluid is your default Home app"
                                } else {
                                    "Set Fluid as default Home"
                                },
                            )
                        }

                        OutlinedButton(
                            onClick = ::openHomeSettings,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("Open Android Home settings")
                        }

                        setupNotice?.let { notice ->
                            Text(
                                text = notice,
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }

                        Text(
                            text = "Your app index, favorites and search will appear here. " +
                                "This starter surface works independently of Fluid Core and AI.",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
            }
        }

        refreshHomeRoleStatus()
    }

    override fun onResume() {
        super.onResume()
        refreshHomeRoleStatus()
    }

    private fun refreshHomeRoleStatus() {
        val roleManager = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            getSystemService(RoleManager::class.java)
        } else {
            null
        }

        val roleAvailable = if (roleManager != null) {
            roleManager.isRoleAvailable(RoleManager.ROLE_HOME)
        } else {
            false
        }
        val roleHeld = if (roleManager != null) {
            roleManager.isRoleHeld(RoleManager.ROLE_HOME)
        } else {
            false
        }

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
