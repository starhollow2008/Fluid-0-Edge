package app.fluid.launcher

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import app.fluid.icons.IconRenderOutput
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlin.math.abs

@Composable
internal fun LauncherScreen(
    homeStatus: HomeRoleStatus,
    setupNotice: String?,
    apps: List<LauncherApp>,
    favoriteIds: List<String>,
    query: String,
    loading: Boolean,
    iconLoader: LauncherIconLoader,
    spaces: List<LauncherSpace>,
    selectedSpaceId: String?,
    hiddenAppIds: Set<String>,
    manageSpaceApps: Boolean,
    manageHiddenApps: Boolean,
    gesturePreferences: LauncherGesturePreferences,
    shortcutTarget: LauncherApp?,
    shortcutResult: LauncherShortcutQueryResult?,
    shortcutsLoading: Boolean,
    onQueryChanged: (String) -> Unit,
    onOpenHomeRole: () -> Unit,
    onOpenHomeSettings: () -> Unit,
    onLaunch: (LauncherApp) -> Unit,
    onToggleFavorite: (LauncherApp) -> Unit,
    onMoveFavorite: (LauncherApp, Int) -> Unit,
    onSelectSpace: (String?) -> Unit,
    onCreateSpace: (String) -> Unit,
    onDeleteSpace: () -> Unit,
    onToggleSpaceAppManager: () -> Unit,
    onToggleHiddenApps: () -> Unit,
    onToggleSpaceMembership: (LauncherApp) -> Unit,
    onToggleHiddenApp: (LauncherApp) -> Unit,
    onAppInfo: (LauncherApp) -> Unit,
    onShowShortcuts: (LauncherApp) -> Unit,
    onDismissShortcuts: () -> Unit,
    onLaunchShortcut: (LauncherAppShortcut) -> Unit,
    onGesturePreferencesChanged: (LauncherGesturePreferences) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    val focusRequester = remember { FocusRequester() }
    val keyboardController = LocalSoftwareKeyboardController.current
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    var showCreateSpace by remember { mutableStateOf(false) }
    var newSpaceName by remember { mutableStateOf("") }
    var showDeleteSpaceConfirmation by remember { mutableStateOf(false) }
    var showGestureSettings by remember { mutableStateOf(false) }

    val activeSpace = remember(spaces, selectedSpaceId) {
        spaces.firstOrNull { it.id == selectedSpaceId }
    }
    val filtered = remember(apps, query) { LauncherSearch.rank(apps, query) }
    val homeSettingsActionVisible = remember(query, manageHiddenApps) {
        !manageHiddenApps && LauncherSearch.offersHomeSettings(query)
    }
    val favorites = remember(apps, favoriteIds, manageHiddenApps, manageSpaceApps) {
        if (manageHiddenApps || manageSpaceApps) emptyList()
        else favoriteIds.mapNotNull { id -> apps.firstOrNull { it.id == id } }
    }
    val showFavorites = query.isBlank() && favorites.isNotEmpty()
    val grouped = remember(filtered) { filtered.groupBy { sectionFor(it.label) }.toSortedMap() }
    val letterTargets = remember(grouped, showFavorites, query, homeSettingsActionVisible) {
        buildMap {
            var index = 0
            if (showFavorites) index += favorites.size + 1
            index += 1 // app-list heading
            if (query.isNotBlank() && homeSettingsActionVisible) index += 1
            grouped.forEach { (letter, entries) ->
                put(letter, index)
                index += 1 + entries.size
            }
        }
    }

    LaunchedEffect(query, selectedSpaceId, manageSpaceApps, manageHiddenApps) {
        listState.scrollToItem(0)
    }

    fun executeGesture(action: LauncherGestureAction) {
        if (action == LauncherGestureAction.NONE) return
        if (gesturePreferences.hapticsEnabled) {
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        }
        when (action) {
            LauncherGestureAction.NONE -> Unit
            LauncherGestureAction.FOCUS_SEARCH -> {
                focusRequester.requestFocus()
                keyboardController?.show()
            }
            LauncherGestureAction.CLEAR_SEARCH -> onQueryChanged("")
            LauncherGestureAction.TOGGLE_SPACE_APP_MANAGER -> {
                if (activeSpace != null && !manageHiddenApps) onToggleSpaceAppManager()
            }
            LauncherGestureAction.TOGGLE_HIDDEN_APPS -> onToggleHiddenApps()
        }
    }

    Column(
        modifier = Modifier.fillMaxSize().padding(horizontal = 18.dp, vertical = 18.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                // Keep drag recognition outside Android's usual 24dp edge-navigation region.
                // The rest of the launcher does not install pointer handlers on screen edges.
                .padding(horizontal = 10.dp)
                .pointerInput(gesturePreferences) {
                    var dragDistance = 0f
                    detectVerticalDragGestures(
                        onDragStart = { dragDistance = 0f },
                        onVerticalDrag = { change, amount ->
                            dragDistance += amount
                            change.consume()
                        },
                        onDragEnd = {
                            val threshold = with(density) { 48.dp.toPx() }
                            if (abs(dragDistance) >= threshold) {
                                executeGesture(
                                    if (dragDistance < 0f) gesturePreferences.swipeUp
                                    else gesturePreferences.swipeDown,
                                )
                            }
                        },
                        onDragCancel = { dragDistance = 0f },
                    )
                },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column {
                Text("Fluid Launcher", style = MaterialTheme.typography.headlineMedium)
                Text("Your home, in motion", style = MaterialTheme.typography.titleLarge)
            }
            Text(
                "Swipe ↑ / ↓",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        Text(homeStatus.description(), style = MaterialTheme.typography.bodySmall)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = onOpenHomeRole, modifier = Modifier.weight(1f)) {
                Text("Set Fluid as default Home")
            }
            OutlinedButton(onClick = onOpenHomeSettings) {
                Text("Home settings")
            }
        }
        if (setupNotice != null) Text(setupNotice, style = MaterialTheme.typography.bodySmall)

        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val allAppsDescription =
                if (selectedSpaceId == null && !manageHiddenApps) "All apps selected"
                else "Show all apps"
            if (selectedSpaceId == null && !manageHiddenApps) {
                Button(
                    onClick = { onSelectSpace(null) },
                    modifier = Modifier.semantics { contentDescription = allAppsDescription },
                ) { Text("All apps") }
            } else {
                OutlinedButton(
                    onClick = { onSelectSpace(null) },
                    modifier = Modifier.semantics { contentDescription = allAppsDescription },
                ) { Text("All apps") }
            }
            spaces.forEach { space ->
                val spaceDescription = if (space.id == selectedSpaceId && !manageHiddenApps) {
                    "Space ${space.name} selected"
                } else {
                    "Open Space ${space.name}"
                }
                if (space.id == selectedSpaceId && !manageHiddenApps) {
                    Button(
                        onClick = { onSelectSpace(space.id) },
                        modifier = Modifier.semantics { contentDescription = spaceDescription },
                    ) { Text(space.name) }
                } else {
                    OutlinedButton(
                        onClick = { onSelectSpace(space.id) },
                        modifier = Modifier.semantics { contentDescription = spaceDescription },
                    ) { Text(space.name) }
                }
            }
            OutlinedButton(
                onClick = {
                    newSpaceName = ""
                    showCreateSpace = true
                },
                enabled = spaces.size < 12,
            ) { Text("+ Space") }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (manageHiddenApps) {
                Button(onClick = onToggleHiddenApps) { Text("Done with hidden apps") }
            } else {
                OutlinedButton(onClick = onToggleHiddenApps) {
                    Text("Hidden apps (${hiddenAppIds.size})")
                }
            }
            if (activeSpace != null && !manageHiddenApps) {
                OutlinedButton(onClick = onToggleSpaceAppManager) {
                    Text(if (manageSpaceApps) "Done choosing apps" else "Manage apps")
                }
                TextButton(onClick = { showDeleteSpaceConfirmation = true }) {
                    Text("Delete Space")
                }
            }
            Spacer(Modifier.weight(1f))
            TextButton(onClick = { showGestureSettings = !showGestureSettings }) {
                Text(if (showGestureSettings) "Hide gestures" else "Gestures")
            }
        }

        if (showGestureSettings) {
            GesturePreferencePanel(gesturePreferences, onGesturePreferencesChanged)
        }

        OutlinedTextField(
            value = query,
            onValueChange = onQueryChanged,
            modifier = Modifier.fillMaxWidth().focusRequester(focusRequester),
            label = {
                Text(
                    when {
                        manageHiddenApps -> "Search hidden apps"
                        activeSpace != null -> "Search ${activeSpace.name}"
                        else -> "Search apps"
                    },
                )
            },
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { keyboardController?.hide() }),
        )

        if (loading) {
            Text("Loading installed apps…", style = MaterialTheme.typography.bodyMedium)
        } else {
            Row(modifier = Modifier.weight(1f)) {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (showFavorites) {
                        item(key = "favorites-header") { SectionHeader("Favorites") }
                        items(favorites, key = { "favorite:${it.id}" }) { app ->
                            LauncherAppRow(
                                app = app,
                                iconLoader = iconLoader,
                                favorite = true,
                                includedInSpace = activeSpace?.includedAppIds?.contains(app.id) ?: true,
                                hidden = false,
                                showReorder = true,
                                showMembershipAction = false,
                                onLaunch = { onLaunch(app) },
                                onToggleFavorite = { onToggleFavorite(app) },
                                onMoveUp = { onMoveFavorite(app, -1) },
                                onMoveDown = { onMoveFavorite(app, 1) },
                                onToggleMembership = { onToggleSpaceMembership(app) },
                                onToggleHidden = { onToggleHiddenApp(app) },
                                onAppInfo = { onAppInfo(app) },
                                onShowShortcuts = { onShowShortcuts(app) },
                                onLongPressHaptic = {
                                    if (gesturePreferences.hapticsEnabled) {
                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    }
                                },
                            )
                        }
                    }

                    item(key = "app-list-header") {
                        SectionHeader(
                            when {
                                manageHiddenApps -> "Hidden apps"
                                activeSpace != null && manageSpaceApps -> "Choose apps for ${activeSpace.name}"
                                activeSpace != null -> activeSpace.name
                                else -> "All apps"
                            },
                        )
                    }

                    if (query.isNotBlank() && homeSettingsActionVisible) {
                        item(key = "launcher-action:home-settings") {
                            Card(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable(onClick = onOpenHomeSettings),
                            ) {
                                Column(modifier = Modifier.padding(14.dp)) {
                                    Text("Open Android Home settings", style = MaterialTheme.typography.bodyLarge)
                                    Text(
                                        "Launcher setting · Android system",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }

                    grouped.forEach { (letter, entries) ->
                        item(key = "letter:$letter") { SectionHeader(letter) }
                        items(entries, key = { "app:${it.id}" }) { app ->
                            LauncherAppRow(
                                app = app,
                                iconLoader = iconLoader,
                                favorite = app.id in favoriteIds,
                                includedInSpace = activeSpace?.includedAppIds?.contains(app.id) ?: true,
                                hidden = manageHiddenApps,
                                showReorder = false,
                                showMembershipAction = activeSpace != null && manageSpaceApps && !manageHiddenApps,
                                onLaunch = { onLaunch(app) },
                                onToggleFavorite = { onToggleFavorite(app) },
                                onMoveUp = null,
                                onMoveDown = null,
                                onToggleMembership = { onToggleSpaceMembership(app) },
                                onToggleHidden = { onToggleHiddenApp(app) },
                                onAppInfo = { onAppInfo(app) },
                                onShowShortcuts = { onShowShortcuts(app) },
                                onLongPressHaptic = {
                                    if (gesturePreferences.hapticsEnabled) {
                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    }
                                },
                            )
                        }
                    }

                    if (filtered.isEmpty() && query.isBlank()) {
                        item(key = "empty-app-filter") {
                            Text(
                                when {
                                    manageHiddenApps -> "No hidden apps."
                                    activeSpace != null && manageSpaceApps ->
                                        "Choose apps from the list to add them to this Space."
                                    activeSpace != null ->
                                        "This Space is empty. Choose Manage apps to add installed apps."
                                    else -> "No launchable apps are available."
                                },
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(vertical = 12.dp),
                            )
                        }
                    } else if (filtered.isEmpty() && query.isNotBlank() && !homeSettingsActionVisible) {
                        item(key = "empty-search") {
                            Text("No matching apps", style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }

                if (query.isBlank() && grouped.isNotEmpty() && !manageHiddenApps) {
                    Spacer(modifier = Modifier.width(4.dp))
                    Column(
                        modifier = Modifier
                            .width(40.dp)
                            .verticalScroll(rememberScrollState())
                            .background(
                                MaterialTheme.colorScheme.surfaceVariant,
                                RoundedCornerShape(14.dp),
                            )
                            .padding(vertical = 4.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.SpaceEvenly,
                    ) {
                        grouped.keys.forEach { letter ->
                            Text(
                                text = letter,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier
                                    .clickable {
                                        letterTargets[letter]?.let { index ->
                                            scope.launch { listState.animateScrollToItem(index) }
                                        }
                                    }
                                    .sizeIn(minWidth = 36.dp, minHeight = 32.dp)
                                    .padding(horizontal = 4.dp, vertical = 3.dp),
                            )
                        }
                    }
                }
            }
            Text(
                when {
                    manageHiddenApps -> "${filtered.size} hidden apps"
                    activeSpace != null -> "${filtered.size} apps in ${activeSpace.name}"
                    else -> "${filtered.size} visible apps"
                },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }

    if (showCreateSpace) {
        AlertDialog(
            onDismissRequest = { showCreateSpace = false },
            title = { Text("Create Space") },
            text = {
                OutlinedTextField(
                    value = newSpaceName,
                    onValueChange = { newSpaceName = it.take(LauncherSpacePolicy.MAX_SPACE_NAME_LENGTH) },
                    label = { Text("Space name") },
                    modifier = Modifier.semantics {
                        contentDescription = "Create Space name"
                    },
                    singleLine = true,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onCreateSpace(newSpaceName)
                        showCreateSpace = false
                    },
                    enabled = LauncherSpacePolicy.normalizeSpaceName(newSpaceName).isNotBlank(),
                ) { Text("Create") }
            },
            dismissButton = {
                TextButton(onClick = { showCreateSpace = false }) { Text("Cancel") }
            },
        )
    }

    if (showDeleteSpaceConfirmation && activeSpace != null) {
        AlertDialog(
            onDismissRequest = { showDeleteSpaceConfirmation = false },
            title = { Text("Delete ${activeSpace.name}?") },
            text = {
                Text("Its app filter and favorite order will be removed. Installed apps are not affected.")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onDeleteSpace()
                        showDeleteSpaceConfirmation = false
                    },
                ) { Text("Delete Space") }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteSpaceConfirmation = false }) { Text("Cancel") }
            },
        )
    }

    if (shortcutTarget != null) {
        AlertDialog(
            onDismissRequest = onDismissShortcuts,
            title = { Text("${shortcutTarget.label} shortcuts") },
            text = {
                when {
                    shortcutsLoading -> Text("Loading shortcuts…")
                    shortcutResult == null -> Text("Shortcut information is unavailable right now.")
                    shortcutResult.status == LauncherShortcutStatus.SERVICE_UNAVAILABLE -> Text(
                        "Android's launcher shortcut service is unavailable. The app can still be opened normally.",
                    )
                    shortcutResult.status == LauncherShortcutStatus.HOST_PERMISSION_REQUIRED -> Text(
                        "Android grants shortcut access only to the current launcher or active voice interaction service. " +
                            "Set Fluid as your Home app to view this app's shortcuts.",
                    )
                    shortcutResult.status == LauncherShortcutStatus.TEMPORARILY_UNAVAILABLE -> Text(
                        "Shortcut access is temporarily unavailable. The user profile may be locked or changing Home apps. Try again when Android is ready.",
                    )
                    shortcutResult.status == LauncherShortcutStatus.QUERY_FAILED -> Text(
                        "Android could not read this app's shortcuts. This may be temporary; open the menu again to retry.",
                    )
                    shortcutResult.shortcuts.isEmpty() -> Text(
                        "This app has not published any dynamic, manifest or pinned launcher shortcuts.",
                    )
                    else -> Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        shortcutResult.shortcuts.forEach { shortcut ->
                            TextButton(
                                onClick = { onLaunchShortcut(shortcut) },
                                modifier = Modifier.fillMaxWidth(),
                            ) { Text(shortcut.label) }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = onDismissShortcuts) { Text("Close") }
            },
        )
    }
}

@Composable
private fun GesturePreferencePanel(
    preferences: LauncherGesturePreferences,
    onChange: (LauncherGesturePreferences) -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text("Header gestures", style = MaterialTheme.typography.titleSmall)
            Text(
                "Gestures are recognized only on the Launcher title area, away from system navigation edges.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            GestureActionSelector("Swipe up", preferences.swipeUp) {
                onChange(preferences.copy(swipeUp = it))
            }
            GestureActionSelector("Swipe down", preferences.swipeDown) {
                onChange(preferences.copy(swipeDown = it))
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Haptic feedback", modifier = Modifier.weight(1f))
                Switch(
                    checked = preferences.hapticsEnabled,
                    onCheckedChange = {
                        onChange(preferences.copy(hapticsEnabled = it))
                    },
                )
            }
        }
    }
}

@Composable
private fun GestureActionSelector(
    label: String,
    selected: LauncherGestureAction,
    onSelect: (LauncherGestureAction) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { expanded = true }) {
            Text("$label: ${selected.displayName()}")
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            LauncherGestureAction.entries.forEach { action ->
                DropdownMenuItem(
                    text = { Text(action.displayName()) },
                    onClick = {
                        onSelect(action)
                        expanded = false
                    },
                )
            }
        }
    }
}

private fun LauncherGestureAction.displayName(): String = when (this) {
    LauncherGestureAction.NONE -> "Do nothing"
    LauncherGestureAction.FOCUS_SEARCH -> "Focus search"
    LauncherGestureAction.CLEAR_SEARCH -> "Clear search"
    LauncherGestureAction.TOGGLE_SPACE_APP_MANAGER -> "Manage Space apps"
    LauncherGestureAction.TOGGLE_HIDDEN_APPS -> "Show hidden apps"
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun LauncherAppRow(
    app: LauncherApp,
    favorite: Boolean,
    iconLoader: LauncherIconLoader,
    includedInSpace: Boolean,
    hidden: Boolean,
    showReorder: Boolean,
    showMembershipAction: Boolean,
    onLaunch: () -> Unit,
    onToggleFavorite: () -> Unit,
    onMoveUp: (() -> Unit)?,
    onMoveDown: (() -> Unit)?,
    onToggleMembership: () -> Unit,
    onToggleHidden: () -> Unit,
    onAppInfo: () -> Unit,
    onShowShortcuts: () -> Unit,
    onLongPressHaptic: () -> Unit,
) {
    var menuExpanded by remember(app.id) { mutableStateOf(false) }
    Card(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            LauncherAppIcon(app = app, favorite = favorite, iconLoader = iconLoader)
            Column(
                modifier = Modifier
                    .weight(1f)
                    .semantics(mergeDescendants = true) {
                        contentDescription = "App actions for ${app.label}"
                    }
                    .combinedClickable(
                        onClick = onLaunch,
                        onLongClickLabel = "Show app actions",
                        onLongClick = {
                            onLongPressHaptic()
                            menuExpanded = true
                        },
                    ),
                verticalArrangement = Arrangement.Center,
            ) {
                Text(app.label, style = MaterialTheme.typography.bodyLarge)
                Text(
                    app.packageName,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (showMembershipAction) {
                TextButton(
                    onClick = onToggleMembership,
                    modifier = Modifier.semantics {
                        contentDescription = if (includedInSpace) {
                            "Remove ${app.label} from this Space"
                        } else {
                            "Add ${app.label} to this Space"
                        }
                    },
                ) { Text(if (includedInSpace) "Remove" else "Add") }
            }
            if (!hidden) {
                TextButton(
                    onClick = onToggleFavorite,
                    modifier = Modifier.semantics {
                        contentDescription = if (favorite) {
                            "Remove ${app.label} from favorites"
                        } else {
                            "Add ${app.label} to favorites"
                        }
                    },
                ) { Text(if (favorite) "★" else "☆") }
            }
            if (showReorder) {
                TextButton(
                    onClick = { onMoveUp?.invoke() },
                    modifier = Modifier.semantics { contentDescription = "Move ${app.label} up" },
                ) { Text("↑") }
                TextButton(
                    onClick = { onMoveDown?.invoke() },
                    modifier = Modifier.semantics { contentDescription = "Move ${app.label} down" },
                ) { Text("↓") }
            }
            Box {
                TextButton(
                    onClick = { menuExpanded = true },
                    modifier = Modifier.semantics {
                        contentDescription = "More actions for ${app.label}"
                    },
                ) { Text("⋮") }
                DropdownMenu(
                    expanded = menuExpanded,
                    onDismissRequest = { menuExpanded = false },
                ) {
                    if (!hidden) {
                        DropdownMenuItem(
                            text = { Text(if (favorite) "Remove from favorites" else "Add to favorites") },
                            onClick = {
                                onToggleFavorite()
                                menuExpanded = false
                            },
                        )
                    }
                    if (showMembershipAction) {
                        DropdownMenuItem(
                            text = {
                                Text(if (includedInSpace) "Remove from this Space" else "Add to this Space")
                            },
                            onClick = {
                                onToggleMembership()
                                menuExpanded = false
                            },
                        )
                    }
                    DropdownMenuItem(
                        text = { Text(if (hidden) "Restore app" else "Hide app") },
                        onClick = {
                            onToggleHidden()
                            menuExpanded = false
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("App shortcuts") },
                        onClick = {
                            onShowShortcuts()
                            menuExpanded = false
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("App info") },
                        onClick = {
                            onAppInfo()
                            menuExpanded = false
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun SectionHeader(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface)
            .padding(top = 8.dp, bottom = 4.dp),
    )
}

private fun sectionFor(label: String): String {
    val initial = label.trim().firstOrNull()?.uppercaseChar() ?: return "#"
    return if (initial in 'A'..'Z') initial.toString() else "#"
}

@Composable
private fun LauncherAppIcon(
    app: LauncherApp,
    favorite: Boolean,
    iconLoader: LauncherIconLoader,
) {
    var output by remember(app.id, app.packageLastUpdateTime) {
        mutableStateOf<IconRenderOutput?>(null)
    }

    DisposableEffect(iconLoader, app.id, app.packageLastUpdateTime) {
        val request = iconLoader.request(app, favorite) { next -> output = next }
        onDispose { request.cancel() }
    }

    val bitmap = output?.bitmap?.takeUnless { it.isRecycled }
    if (bitmap != null) {
        Image(
            bitmap = bitmap.asImageBitmap(),
            contentDescription = null,
            contentScale = ContentScale.Fit,
            modifier = Modifier
                .width(38.dp)
                .height(38.dp)
                .clip(RoundedCornerShape(10.dp)),
        )
    } else {
        Box(
            modifier = Modifier
                .width(38.dp)
                .height(38.dp)
                .background(MaterialTheme.colorScheme.secondaryContainer, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Text(app.initial, fontWeight = FontWeight.SemiBold)
        }
    }
}
