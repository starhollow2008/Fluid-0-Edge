# Fluid Design and Motion Specification

**Visual references:** Niagara Launcher, Zephium Browser and Apple's interaction/motion design principles. The goal is a distinct Fluid identity, not a visual clone.

## 1. Design foundations

The interface should feel calm, immediate, physical and information-first. Typography and spatial organization carry hierarchy; decoration is restrained. Minimalism is not the goal by itself: remove steps and ambiguity, not useful information.

Principles:
1. **Purpose:** every surface and animation has a reason.
2. **Agency:** actions are reversible where practical; users retain control.
3. **Responsibility:** request the minimum permission at the moment it is needed.
4. **Familiarity:** similar controls behave consistently.
5. **Flexibility:** adapt to screen size, text scale, input mode and ability.
6. **Simplicity:** make the common path obvious and advanced options discoverable.
7. **Craft:** details, alignment, typography and performance are deliberate.
8. **Delight:** emerges from the other principles rather than decorative effects.

## 2. Typography and hierarchy

- Prefer platform system fonts unless a specific typeface is justified.
- Large display text uses tighter tracking and compact leading.
- Body text uses comfortable leading and near-neutral tracking.
- Build hierarchy from size, weight, spacing and contrast together.
- Respect Android font scaling and accessibility font size.
- Avoid fixed-height layouts that clip larger text.

## 3. Materials and depth

Use translucent materials selectively for floating navigation, search surfaces, toolbars and sheets. Material weight communicates hierarchy. Do not stack multiple translucent layers where contrast collapses. Keep text legible over variable backgrounds with adaptive contrast and a solid fallback.

Large modal sheets use scrims and background de-emphasis. Non-blocking contextual panels may float without a scrim when the underlying task should remain visible. Honor system contrast and reduced-transparency preferences.

## 4. Motion model

Use spring-based animation for interruptible navigation and touch-driven surfaces. Default motion should be critically damped or otherwise settle without decorative overshoot. Slight under-damping belongs to momentum-driven flicks and physical release, not ordinary button navigation.

Initial design parameters (to be calibrated on device):
- small movement: response 0.2–0.3 s, damping ratio around 1.0;
- general transition: response 0.3–0.4 s, damping ratio around 1.0;
- edge-attached sheet: response around 0.3 s, damping ratio around 0.8;
- momentum release: damping ratio around 0.8, seeded by release velocity.

Response is not a fixed duration. Motion implementation should preserve current presentation value and velocity when retargeted.

## 5. Gesture contract

Every gesture-driven component has:
- **Track phase:** while contact is down, rendered position follows input 1:1 with no easing/spring.
- **Release phase:** on lift, settle with a spring seeded with measured release velocity.
- **Interruption:** user can catch, redirect or reverse motion at any point.
- **Boundary resistance:** apply rubber-banding rather than a hard stop.
- **Intent arbitration:** resolve nested scroll/drag gestures with small thresholds and explicit axis ownership.
- **Cancellation:** dragging away or platform cancellation must safely cancel the action.

Preserve grab offset. Do not snap an object to center on pointer-down. Use one shared progress value for sheet position, scrim opacity and background scale so they cannot drift apart.

## 6. Feedback

- Show press feedback on touch-down, not only after click/release.
- Match haptic/audio feedback to the event that caused it.
- Reserve haptics for meaningful events such as snap, commit, success or error.
- Avoid redundant or continuous feedback.
- Controls should have sufficiently large hit areas, with 44–48 dp as a preferred baseline where layout permits.

## 7. Spatial consistency

Enter and exit paths should be symmetrical. Menus and popovers should originate near their trigger. A surface dismissed by a swipe should leave along the axis that revealed it. Intermediate motion should communicate the destination rather than feel like an unrelated interpolation.

## 8. Generated icon visual language

Fluid does not ship icon packs. It transforms each app's own 2D icon into a coherent dimensional treatment using derived height/depth maps and code-defined rendering presets. The output should feel like the source icon gaining material, depth and lighting—not like a different logo.

Preset design should be systematic: shared bevel, extrusion, light direction, shadow softness and material response. Preserve source identity and brand colors. Avoid excessive reflections, glow or depth that reduces small-size legibility. The same preset must render consistently across icons and devices, with graceful fallback to the original source.

The detailed map derivation, cache key and renderer requirements are defined in [ICON-RENDERING.md](ICON-RENDERING.md).

## 9. Accessibility and platform adaptation

- Reduced motion: retain direct manipulation while down, but reduce release flings/bounce and use brief opacity/position settling.
- Reduced transparency: increase surface opacity and remove or reduce blur.
- High contrast: use strong foreground/background separation and defined edges.
- Dynamic text: layouts must reflow.
- Screen readers: all actions need semantic labels and non-gesture paths.
- Keyboard/mouse and touch should coexist; gate hover visuals by actual input capability.

Web-specific CSS advice in the source inspiration must be translated into native Android equivalents; do not copy browser-only APIs into the Android app architecture.

## 10. Performance requirements

- Prefer transform/alpha/compositor-friendly properties.
- Avoid per-pointer-move recomposition; use motion primitives or direct render-layer updates.
- Avoid unbounded blur and overdraw.
- Profile 60/90/120 Hz hardware separately.
- Test on physical devices, including older hardware, rotation, keyboard-visible states and reduced-motion mode.
- Generate icon maps and output variants asynchronously; cache by source fingerprint, preset ID and renderer version. Never decode/derive every installed icon on the main thread.

## 11. Review checklist

- [ ] Press feedback begins on touch-down.
- [ ] Dragged elements track touch 1:1.
- [ ] Release velocity is carried into settling.
- [ ] Mid-flight transitions can be interrupted/reversed.
- [ ] Related overlay/background values share one progress source.
- [ ] Boundaries resist smoothly.
- [ ] Reduced motion/transparency/contrast are supported.
- [ ] Text scales without clipping.
- [ ] Generated icons remain recognizable at launcher display sizes.
- [ ] Real-device testing is recorded.
