# Fluid Launcher — System Specification

**Design references:** Niagara Launcher's vertical, information-first navigation; Zephium Browser's restrained spatial organization; Apple's interaction and motion principles. These are references, not pixel-copy targets.

## 1. Product intent

Fluid Launcher is a fast, typography-led Android home experience. It minimizes navigation depth and favors a readable vertical app index over a traditional multi-page icon grid. The user should reach an installed app or common action quickly, one-handed where possible.

## 2. Home surface

Default composition:

1. Large time and date block.
2. Optional contextual strip (calendar, weather or user-pinned information; never required for launch).
3. Favorites list with editable order.
4. Alphabetical application index with fast letter navigation.
5. Bottom search/command entry surface.

The default must be visually restrained. Widgets and extra information are configurable and must not overwhelm the application list.

## 3. Navigation

- Vertical app list with fast alphabetical scrubber.
- Search across installed apps, launcher actions and registered Fluid capabilities.
- Optional Spaces (for example Personal, Work, Media, Communication) with independent favorites and filters.
- User-configurable gestures and shortcuts.
- App shortcuts and long-press actions.
- Hidden-app controls and clear route back to all apps.

Suggested defaults may include swipe-up for app index, swipe-down for notification shade only where the OS gesture does not already own it, and tap/long-press on the clock for clock/calendar. Conflicting system gestures must be configurable; Fluid must not assume it can intercept reserved navigation gestures.

## 4. Search

Search is deterministic-first and available without AI. Initial providers: installed apps, app shortcuts, launcher settings, Spaces and registered capability metadata. Later providers may include contacts, files, media and messages through owner-controlled APIs.

Results must show category, source and available actions. Search ranking should be explainable and locally tunable. Semantic/AI search is optional and may enrich results but cannot delay basic name lookup.

## 5. Customization

- Favorites and ordering.
- Font scale and text weight within accessibility limits.
- Generated icon appearance: preset, depth, bevel, lighting and material intensity.
- Original-icon fallback and per-app override.
- Wallpaper-derived/accent colors.
- Light/dark/system themes.
- List density and section spacing.
- Spaces and per-space visibility.
- Gesture assignment and haptic preference.

**Fluid does not implement or distribute icon packs.** It uses each installed app's current icon as source material, derives height/depth maps and renders a dimensional variant using built-in code presets. Users customize the rendering treatment, not install collections of replacement icon artwork.

## 6. Generated app icons

See [ICON-RENDERING.md](ICON-RENDERING.md) for the complete pipeline.

The launcher obtains each app's icon from Android's package/activity metadata, normalizes it, derives reusable height and depth maps, then renders the result using code-defined presets. The source icon's recognizability, silhouette, principal colors and glyph must be preserved.

The renderer is not a generative-image workflow and must not require Fluid AI or network access. Map extraction and rendering are deterministic local image-processing operations. The original icon remains available as a fallback.

## 7. Motion and gesture behavior

- Touch-down feedback is immediate.
- A dragged sheet/list element follows the finger 1:1 while tracking.
- Preserve grab offset; do not snap an element to its center on pointer-down.
- Track release velocity and seed the settling spring with it.
- A user can interrupt/reverse an in-flight transition.
- Use projected momentum to choose snap destinations for flick-driven surfaces.
- Apply soft resistance at boundaries rather than hard stops.
- Avoid bounce on button-triggered navigation; reserve slight overshoot for momentum-driven interactions.
- Pair related movement, scaling, blur and opacity from a shared progress value.

## 8. Performance targets (initial)

- Home surface interactive promptly after process start; target cold-start display under 500 ms on the reference device.
- Tap feedback begins on touch-down, not after navigation completes.
- Search for installed apps target under 150 ms at p95 on reference hardware.
- No model initialization or network request on the launcher's startup path.
- Icon generation must not block first frame or scroll. Render visible icons incrementally and cache completed variants.
- Maintain target refresh rate (60/90/120 Hz depending on panel) under normal list and gesture workloads.

These targets require profiling on physical devices and should be revisited with measured baselines.

## 9. Android integration

Implement the home activity and required launcher intent filters/role flow. Respect system status/navigation bars, display cutouts, window insets, task/back behavior and Android's gesture navigation ownership. Do not rely on Accessibility Service for ordinary launcher operations.

## 9.1 Initial HOME application shell

The first launcher implementation is a separate `app.fluid.launcher` package. Its activity exposes both the Android HOME entry point and a normal app-launcher entry point. On Android 10/API 29 and newer it requests the HOME role through `RoleManager`; on earlier supported releases it opens the system Home settings screen. Declining the role request leaves the activity launchable as a normal app. The initial frame does not initialize Core, AI, networking or icon rendering. This is the platform shell only; the app index, favorites, search and icon pipeline remain separate implementation slices.

## 9.2 Installed-app index, favorites and deterministic search

The initial app-index implementation queries `ACTION_MAIN` + `CATEGORY_LAUNCHER` through PackageManager. The manifest declares the matching narrow package-visibility query; do not request `QUERY_ALL_PACKAGES`. Fluid Launcher excludes its own package, resolves the launchable component for each package, de-duplicates packages, and sorts labels deterministically. Inventory reads and label resolution execute on an IO dispatcher and refresh when the Activity resumes so install/uninstall changes are reflected without restarting the launcher.

Favorites are an ordered list of flattened package/activity component IDs in the Launcher's private SharedPreferences. The app exposes explicit add/remove and move-up/move-down actions, reconciles stale entries against the current installed inventory, and keeps the order across Activity/process recreation. This data remains local to the Launcher package.

Search is deterministic and offline: exact app-name matches rank before prefixes, word-prefix matches, substring matches and package-name matches. A small local action provider also exposes Android Home settings for relevant Home/launcher/settings queries. Alphabetical sections and a letter index allow direct navigation; the list, search and controls use system text scaling and scroll rather than fixed-height content.

The launcher queries dynamic, manifest and shortcuts pinned by this launcher through `LauncherApps.getShortcuts()` when Android grants shortcut-host access. `hasShortcutHostPermission()` is the authority check: Android grants access to the current launcher (or default launcher when no current launcher is set) and the active voice interaction service. Fluid does not request or attempt to bypass that access. When access is unavailable, revoked, or temporarily blocked by a locked profile, the app index and ordinary app launch remain available and the shortcut surface explains the unavailable state. A successful empty query is distinguished from a failed query. The launcher does not use `FLAG_MATCH_PINNED_BY_ANY_LAUNCHER`, which is reserved for the selected assistant or callers with the system `ACCESS_SHORTCUTS` permission. Fluid Core capability metadata remains an optional later provider; missing Core must not affect installed-app lookup. Spaces, hidden-app policy and contextual/semantic search are implemented as separate launcher customization behavior.

## 9.3 Spaces, app actions and gesture customization

The initial Spaces implementation stores user configuration in Launcher-private versioned preferences. Each Space owns an independent ordered favorite list and an explicit set of included launchable component IDs. All apps is represented by the unfiltered global view and retains its existing global favorites. A new Space starts empty, is named locally, and supports up to 12 entries; removing it only removes Launcher configuration and does not uninstall or modify source applications.

Hidden-app policy is global to Launcher and applied before normal app search/list ranking. The hidden-app manager is the explicit restore path; hidden entries are not returned by ordinary search or favorite suggestions. Uninstalled component IDs are reconciled away from Space membership/favorites and hidden-app records.

Long-pressing an app row opens the same action menu as the visible More actions control. It does not invoke the app launch callback. The menu exposes favorite and Space membership changes, hide/restore, Android app information, and published Android shortcuts. Shortcut metadata is queried only when Android grants Launcher shortcut-host permission (normally while Fluid is the active/default launcher); unavailable host access is reported without affecting ordinary app launching. Dynamic, manifest and pinned shortcuts are retrieved through `LauncherApps`, and their owning app remains responsible for the shortcut data and target.

Gesture actions are configurable independently for header swipe-up and swipe-down, with a separate haptics toggle. The first set of actions is limited to search focus/clear, Space app management, hidden-app manager and no-op. Recognition is attached only to the inset Launcher header surface, not the app list or bottom display edges. Every gesture action also has a visible button or text-field path, so gesture recognition is optional rather than required for operation. Android retains ownership of system navigation gestures.

The preferences are process-persistent and do not depend on Fluid Core, AI, accessibility services or network services. Robolectric tests cover settings serialization, isolation, filtering, membership reconciliation and hidden-app policy; API 35 UI tests cover independent Space filters/favorites after Activity recreation, hidden-app restore, long-press non-launch behavior, and configured header gestures. Physical navigation-edge behavior, device haptics and OEM shortcut-host eligibility remain device validation gates.

## 10. Privacy

App inventory and source icons are processed locally. Contextual suggestions are opt-in and should avoid uploading installed-app inventory. Search providers must declare the data scopes they need. Hidden apps must not leak through suggestions when hidden-app policy says to exclude them.

## 11. MVP acceptance criteria

- [ ] Can request and hold the Android home role where eligible.
- [ ] Displays installed applications in a stable alphabetical list.
- [ ] Favorites are reorderable and persist across process restart.
- [ ] Search returns installed apps without AI or network access.
- [ ] Long-press exposes app actions without accidental launch.
- [ ] App index and list remain usable at large system font sizes.
- [ ] Generated dimensional icons preserve app identity and have original-icon fallback.
- [ ] Icon extraction/rendering does not block launcher startup or scrolling.
- [ ] No icon-pack installation, management or distribution feature exists.
- [ ] No icon-pack installation, management or distribution feature exists.
- [ ] Gesture transitions are interruptible and tested on physical touch hardware.
- [ ] Launcher remains functional while Fluid Core and Fluid AI are stopped.
