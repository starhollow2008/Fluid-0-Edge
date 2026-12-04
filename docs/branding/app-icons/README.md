# First-party app icons

The six SVG files in this directory are the scalable source artwork for Fluid Launcher, AI, Keyboard, Capture, Connect and Files. They share the droplet and sphere mark; each app has its own indicator in the gap between the two shapes. Indicator artwork uses `#F5F0FF`. The AI mark is literal `AI` lettering.

Each installable app module owns its Android application icon resources. Current modules with packaged icons are:

- `fluid-launcher-app`
- `fluid-keyboard-app`
- `fluid-capture-app`

Those modules declare adaptive launcher icons with a monochrome layer for themed icons and a legacy PNG fallback. The six SVG source files remain available for the planned apps. Fluid AI, Fluid Connect and Fluid Files do not yet have installable app modules, so their package icon integration remains pending until those modules are introduced.

These assets are app identity artwork, not an icon pack. Fluid Launcher continues to obtain installed app icons through Android package metadata and uses them as source inputs to the dimensional renderer.
