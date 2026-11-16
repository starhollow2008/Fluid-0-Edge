# Fluid Icon Rendering — System Specification

**Owner:** Fluid Launcher / shared rendering module  
**Approach:** Derive per-app maps from existing 2D app icons and render dimensional variants from code-defined presets.  
**Explicit non-goal:** Fluid will not create, install, manage or distribute icon packs.

## 1. Product intent

Fluid should give installed applications a coherent dimensional visual treatment without replacing their identity with a third-party icon pack. The original app icon is the source image. Fluid derives approximate height and depth information from that image and renders a new presentation on demand using deterministic code presets.

This is an image-processing and rendering pipeline, not a generative image model. It must work offline, must not require Fluid AI, and must preserve the recognizable silhouette, glyph and principal colors of the source icon.

## 2. Inputs and normalization

Obtain the app icon from Android package/activity metadata using the platform's supported APIs. Handle adaptive icons, legacy bitmap icons, vector drawables and monochrome/themed variants where available.

Normalize the source into a canonical working representation:
- predictable square canvas and safe inset;
- retained alpha/transparency;
- consistent color space and resolution;
- separated foreground/background layers when the source provides them (for example adaptive icon layers);
- source fingerprint and package/version metadata.

Do not scrape icon assets from network stores or bundle replacement artwork. The application-provided icon remains the authoritative source and must be refreshed when package metadata changes.

## 3. Map extraction

For ordinary flat 2D icons, physical depth is not present in the source. Fluid therefore creates **estimated maps**, not claims of recovered true 3D geometry. The extraction process should generate:

### 3.1 Silhouette / alpha map
Use source alpha and mask boundaries to determine the shape and edge falloff. For opaque legacy icons, derive a foreground mask using configurable background separation and edge/region heuristics, but retain a confidence score and fall back when segmentation is unreliable.

### 3.2 Height map
Create a grayscale height field from available layer separation, silhouette distance-to-edge, edge/shape cues and luminance/region heuristics. The height field controls extrusion and bevel transitions. It must be smoothed without erasing small, meaningful glyph features.

### 3.3 Depth map
Create a normalized depth/relief field describing estimated raised, recessed and flat regions. Prefer real layer ordering where adaptive foreground/background layers exist. For flattened artwork, infer only conservative relief from boundaries, contrast and local structure. Store confidence so the renderer can reduce or disable depth on ambiguous images.

### 3.4 Optional normal map
A normal map may be derived from the height field for lighting calculations. It is a renderer intermediate, not a requirement for the first MVP.

All map generation is deterministic and local. Do not invoke a vision LLM to infer maps. A future learned segmentation model may be evaluated as an optional local enhancement, but must never be required for the base pipeline.

## 4. Code-defined rendering presets

The renderer consumes the normalized source, maps and a preset. Presets are code/config definitions, not downloadable icon packs or per-app replacement images.

A preset may define:
- extrusion depth and direction;
- bevel width and profile;
- material response and roughness;
- key-light direction, intensity and softness;
- ambient occlusion strength;
- shadow offset, softness and opacity;
- edge highlights;
- color treatment (preserve source, restrained tint or adaptive surface);
- background and mask behavior;
- small-size simplification thresholds.

Initial preset families may explore restrained ceramic, enamel, satin metal and translucent/glass-like finishes. These are rendering parameters only; do not hardcode app-specific logos or recreate proprietary brand marks.

## 5. Rendering pipeline

```text
Android PackageManager icon
          │
          ▼
Normalize drawable / layers
          │
          ▼
Foreground + alpha extraction
          │
          ▼
Height map + estimated depth map
          │
          ▼
Select code-defined preset
          │
          ▼
Dimensional renderer
          │
          ▼
Raster output at requested size
          │
          ▼
Launcher icon surface + cache
```

Separate the map extractor from the renderer. The renderer must accept a stable map format so presets and rendering backends can evolve without repeating extraction.

Provide a renderer abstraction:
- hardware-accelerated shader path when supported;
- compatible Canvas/bitmap fallback for older devices;
- deterministic software fallback for tests and unsupported hardware.

An optional Android shader implementation can use platform-supported runtime shader capabilities, but the feature must not require a specific API level without a declared fallback.

## 5.1 Initial deterministic implementation module

The first implementation lives in the `:fluid-icon-rendering` Android library and has no Fluid AI, network or icon-pack dependency.

- `PackageManagerIconSource` obtains the current activity/application Drawable through Android's PackageManager APIs.
- `DrawableIconNormalizer` draws adaptive, bitmap and vector Drawable sources into a bounded square ARGB bitmap and derives a SHA-256 fingerprint from canonical pixels.
- `IconMapExtractor` creates a source-alpha or conservative corner-background silhouette, a normalized height field and an estimated depth field. It records a confidence score and rejects unsupported/ambiguous segmentation so the caller can retain the original.
- `SoftwareDimensionalIconRenderer` provides two built-in deterministic material presets: ceramic and satin metal. It uses a bounded software raster path rather than requiring a GPU shader API.
- `IconMapCache` reuses source maps across output sizes and presets, keyed by package/component, normalized-pixel fingerprint and algorithm version.
- `IconRenderCache` uses complete source/preset/renderer/output-size identity, byte-bounded LRU eviction and per-key in-flight work sharing. The original bitmap is returned synchronously; generated rasters are delivered through the supplied executor. A request can cancel its subscription, and shared work is interrupted when its last subscriber leaves.
- Source/map/raster work checks thread interruption within pixel loops. The bitmap input, map dimensions, output dimensions, worker count and cache capacities are bounded.

Adaptive icons are currently normalized through the platform Drawable drawing contract into one canonical raster; separate adaptive foreground/background depth modeling is not yet implemented. The corner-background estimator is intentionally conservative and may return an original-icon fallback for complex opaque artwork. The software presets are initial treatments, not physically accurate recovered 3D geometry.

Robolectric tests cover adaptive, bitmap and vector Drawable normalization, deterministic maps, oversized/recycled/ambiguous inputs, the two rendering presets, source fallbacks, cache identity, memory bounds, in-flight deduplication and cancellation. These tests do not replace physical-device visual/thermal profiling or launcher scroll-frame measurements.

## 6. Identity and legibility

- Preserve the source icon's essential silhouette and glyph.
- Preserve principal brand colors by default.
- Do not add visual details that imply an unrelated logo or app identity.
- Keep enough contrast at small launcher sizes.
- Simplify or reduce effects when details collapse at small resolutions.
- Preserve a clear original-icon fallback for unsupported or low-confidence inputs.
- Allow per-app override to use original artwork.

Generated output is a presentation of the installed app icon, not a replacement app identity.

## 7. Runtime generation and cache

Map extraction and rendering must not block the launcher's first frame, scrolling or touch handling.

- Run extraction/rendering off the main thread.
- Prioritize visible and favorite apps; defer off-screen apps.
- Reuse maps across output sizes and presets.
- Cache raster variants by package/component identity, source icon fingerprint, map algorithm version, preset ID/version, renderer version and output size.
- Invalidate cache when the app icon/version or relevant renderer/preset version changes.
- Bound cache size and use an eviction policy.
- Deduplicate concurrent requests for the same icon.
- Return original icon immediately while a generated result is prepared.
- Cancel work for icons no longer needed when practical.

Do not generate every possible size/preset at installation time. Generate the variants actually requested by the active launcher configuration.

### 7.1 Launcher runtime integration

The launcher requests icons from the rows currently composed by its lazy list; off-screen apps are not eagerly rasterized. Favorites are listed before the alphabetical index and receive the higher-priority source-load queue class. The source loader uses a bounded two-worker pool, and repeated requests for the same component/package revision share one normalized source load. The dimensional map/render caches continue to deduplicate work by their complete cache keys.

The row's placeholder initial remains visible while Android's activity icon is fetched and normalized off the main thread. As soon as the normalized source bitmap is ready, it is published to the row; dimensional rendering then replaces it asynchronously, or the original bitmap remains as the safe fallback. A row leaving composition cancels its subscription. Shared rendering continues only while at least one row remains subscribed.

The normalized-source cache is bounded to 4 MiB; the map and raster caches use their independently bounded LRU capacities (8 MiB and 24 MiB by default). Source cache identity includes component ID, requested size and the package's `lastUpdateTime`; that version is also incorporated into the map/raster fingerprint. Preset, map-algorithm, renderer and output-size versions remain part of downstream cache identity. An app update therefore produces a cache miss rather than reusing an earlier package revision; obsolete entries age out under the byte-bounded LRU.

The launcher integration is covered by Robolectric tests for off-main source loading, duplicate-source sharing, source-version invalidation and cancellation. These are correctness tests, not device-performance measurements. Physical-device launch/frame-time, scroll jank, peak temporary memory and cache-hit measurements have **not** yet been recorded; do not treat the performance acceptance criteria as complete until they are captured on the target Android devices.

## 8. User controls

Launcher settings should expose:
- generated icons enabled/disabled;
- preset selection;
- dimensional depth/intensity;
- material/light intensity;
- original-icon fallback behavior;
- per-app original/generated override;
- cache clear/rebuild.

There is no icon-pack browser, icon-pack import/export format or third-party icon-pack marketplace.

## 9. Accessibility and system integration

Generated icons must remain decorative app representations; launcher labels and accessible names come from Android application metadata. Screen readers must announce the app name, not visual rendering details.

Support themed/monochrome icon contexts where Android requests them. Do not force colored dimensional rendering when the system surface requires a monochrome treatment. Respect contrast and user-selected appearance settings.

Reduced motion does not disable static dimensional rendering, but any animated icon material/lighting response must obey Fluid's reduced-motion settings.

## 10. Privacy and security

- Process app icons locally.
- Do not upload package inventory, source icons or generated maps.
- Avoid storing unnecessary app labels or metadata in the icon cache.
- Treat source drawable/image parsing as untrusted input; bound dimensions, decode time and memory.
- Do not execute content embedded in source assets.

## 11. Performance targets

Initial targets to benchmark and tune:
- no synchronous decoding/map extraction on the UI thread;
- original icon is available immediately;
- only visible/high-priority icons are generated first;
- cached variants should be inexpensive to retrieve;
- scrolling performance must remain at the device's target refresh rate;
- extraction and rendering must be cancellable and memory-bounded.

Record generation latency, cache hit rate, peak temporary memory and frame-time impact on low-, mid- and high-tier devices.

## 12. MVP acceptance criteria

- [ ] Reads installed application icons through Android APIs.
- [ ] Handles adaptive, bitmap and vector drawable inputs.
- [ ] Generates a stable silhouette/alpha map.
- [ ] Generates height and estimated depth maps with confidence/fallback behavior.
- [ ] Renders at least two distinct code-defined dimensional presets.
- [ ] Preserves source identity and provides original-icon fallback.
- [ ] Generates output asynchronously and caches by complete source/preset/renderer identity.
- [ ] Invalidates cache after source icon changes.
- [ ] Does not block launcher startup or scrolling.
- [ ] Does not use network access or Fluid AI.
- [ ] No icon-pack management or distribution functionality exists.
