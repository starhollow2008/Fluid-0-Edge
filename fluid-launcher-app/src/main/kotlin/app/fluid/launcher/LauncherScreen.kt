package app.fluid.launcher

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import app.fluid.icons.IconRenderOutput
import kotlinx.coroutines.launch
import androidx.compose.runtime.rememberCoroutineScope

@Composable
internal fun LauncherScreen(
    homeStatus: HomeRoleStatus,
    setupNotice: String?,
    apps: List<LauncherApp>,
    favoriteIds: List<String>,
    query: String,
    loading: Boolean,
    iconLoader: LauncherIconLoader,
    onQueryChanged: (String) -> Unit,
    onOpenHomeRole: () -> Unit,
    onOpenHomeSettings: () -> Unit,
    onLaunch: (LauncherApp) -> Unit,
    onToggleFavorite: (LauncherApp) -> Unit,
    onMoveFavorite: (LauncherApp, Int) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    val filtered = remember(apps, query) { LauncherSearch.rank(apps, query) }
    val homeSettingsActionVisible = remember(query) { LauncherSearch.offersHomeSettings(query) }
    val favorites = remember(apps, favoriteIds) {
        favoriteIds.mapNotNull { id -> apps.firstOrNull { it.id == id } }
    }
    val grouped = remember(filtered, query) {
        if (query.isBlank()) filtered.groupBy { sectionFor(it.label) }.toSortedMap()
        else filtered.groupBy { sectionFor(it.label) }.toSortedMap()
    }
    val letterTargets = remember(grouped, favorites, query) {
        buildMap {
            var index = 0
            if (query.isBlank() && favorites.isNotEmpty()) index += favorites.size + 1
            if (query.isBlank()) index += 1 // "All apps" heading
            grouped.forEach { (letter, items) ->
                put(letter, index)
                index += 1 + items.size
            }
        }
    }

    LaunchedEffect(query) {
        listState.scrollToItem(0)
    }

    Column(
        modifier = Modifier.fillMaxSize().padding(horizontal = 18.dp, vertical = 18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Fluid Launcher", style = MaterialTheme.typography.headlineMedium)
        Text("Your home, in motion", style = MaterialTheme.typography.titleLarge)

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                homeStatus.description(),
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.weight(1f),
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = onOpenHomeRole, modifier = Modifier.weight(1f)) {
                Text("Set Fluid as default Home")
            }
            OutlinedButton(onClick = onOpenHomeSettings) {
                Text("Home settings")
            }
        }
        if (setupNotice != null) Text(setupNotice, style = MaterialTheme.typography.bodySmall)

        OutlinedTextField(
            value = query,
            onValueChange = onQueryChanged,
            modifier = Modifier.fillMaxWidth(),
            label = { Text("Search apps") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { /* results are already filtered */ }),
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
                    if (query.isBlank() && favorites.isNotEmpty()) {
                        item(key = "favorites-header") {
                            SectionHeader("Favorites")
                        }
                        items(favorites, key = { "favorite:${it.id}" }) { app ->
                            LauncherAppRow(
                                app = app,
                                favorite = true,
                                iconLoader = iconLoader,
                                onLaunch = { onLaunch(app) },
                                onToggleFavorite = { onToggleFavorite(app) },
                                onMoveUp = { onMoveFavorite(app, -1) },
                                onMoveDown = { onMoveFavorite(app, 1) },
                                showReorder = true,
                            )
                        }
                    }

                    if (query.isBlank()) {
                        item(key = "all-apps-header") { SectionHeader("All apps") }
                    } else {
                        item(key = "search-results-header") {
                            SectionHeader(
                                if (filtered.isEmpty() && !homeSettingsActionVisible) "No matching apps" else "Search results",
                            )
                        }
                    }

                    if (query.isNotBlank() && homeSettingsActionVisible) {
                        item(key = "launcher-action:home-settings") {
                            Card(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable(onClick = onOpenHomeSettings),
                            ) {
                                Column(modifier = Modifier.padding(14.dp)) {
                                    Text(
                                        "Open Android Home settings",
                                        style = MaterialTheme.typography.bodyLarge,
                                    )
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
                        item(key = "letter:$letter") {
                            SectionHeader(letter)
                        }
                        items(entries, key = { "app:${it.id}" }) { app ->
                            LauncherAppRow(
                                app = app,
                                favorite = app.id in favoriteIds,
                                iconLoader = iconLoader,
                                onLaunch = { onLaunch(app) },
                                onToggleFavorite = { onToggleFavorite(app) },
                                showReorder = false,
                            )
                        }
                    }
                }

                if (query.isBlank() && grouped.isNotEmpty()) {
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
                if (query.isBlank()) "${apps.size} installed apps" else "${filtered.size} results",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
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

@Composable
private fun LauncherAppRow(
    app: LauncherApp,
    favorite: Boolean,
    iconLoader: LauncherIconLoader,
    onLaunch: () -> Unit,
    onToggleFavorite: () -> Unit,
    onMoveUp: (() -> Unit)? = null,
    onMoveDown: (() -> Unit)? = null,
    showReorder: Boolean,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            LauncherAppIcon(app = app, favorite = favorite, iconLoader = iconLoader)
            Column(
                modifier = Modifier.weight(1f).clickable(onClick = onLaunch),
                verticalArrangement = Arrangement.Center,
            ) {
                Text(app.label, style = MaterialTheme.typography.bodyLarge)
                Text(
                    app.packageName,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            TextButton(
                onClick = onToggleFavorite,
                modifier = Modifier.semantics {
                    contentDescription = if (favorite) {
                        "Remove ${app.label} from favorites"
                    } else {
                        "Add ${app.label} to favorites"
                    }
                },
            ) {
                Text(if (favorite) "★" else "☆")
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
        }
    }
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
