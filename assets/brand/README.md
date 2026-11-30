# Brand assets

| File | Use |
|---|---|
| `icon.svg` | Master icon on the 108×108 adaptive-icon canvas (visible area 18..90) |
| `icon-foreground.svg` | The house alone, transparent background (adaptive icon foreground) |
| `favicon.svg` | The visible area as a rounded tile, for the web client |
| `play-store-icon.png` | 512×512 Play Store icon (visible area, square; Play rounds the corners) |

The Android launcher icon is `android/app/src/main/res/drawable/ic_launcher_foreground.xml` on
`@color/ic_launcher_background`. VectorDrawable has no masks, so there the check mark is the
outline of the master's stroke cut out of the house with an even-odd fill. Keep both in sync.

## Palette

| | Hex | Role |
|---|---|---|
| Deep teal | `#26413C` | Primary in light mode (top bars, buttons) |
| Sage | `#8AB0AB` | Primary in dark mode, base of the light secondary containers |
| Lime | `#C8E087` | Accent (FAB, checked boxes, active tab). Never text on light backgrounds |
| Raspberry | `#B9314F` | Brand (icon, splash), tertiary |
| Paper | `#F6F4EE` | The house in the icon |

The full Material color schemes are in `android/app/src/main/java/dev/tasky/android/ui/theme/Theme.kt`.

## Rendering the PNG

Rendered with headless Chromium (any renderer that supports SVG masks works, e.g. `rsvg-convert` or Inkscape):

```sh
sed 's|viewBox="0 0 108 108"|viewBox="18 18 72 72"|' assets/brand/icon.svg > /tmp/play.svg
chromium --headless --hide-scrollbars --window-size=512,512 --screenshot=/tmp/play.png file:///tmp/play.svg
magick /tmp/play.png -strip -alpha off assets/brand/play-store-icon.png
```
