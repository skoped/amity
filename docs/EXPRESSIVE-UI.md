# Material 3 Expressive in Amity (0.2.0-alpha.7)

*Design note, 28 December 2026. What was researched, what was built, and where it stops.*

Amity has no AndroidX and no Jetpack Compose: it is plain Java with `minSdk 28`, built with
platform widgets only. Material 3 Expressive is therefore not available as a dependency; its
principles were rebuilt in `app/src/main/java/com/amity/app/ui/Ui.java` from platform views.

## What the research says (Google, 2025)

Sources: [Start building with Material 3 Expressive](https://m3.material.io/blog/building-with-m3-expressive)
(13 May 2025) and the Material 3 motion guidance at <https://m3.material.io/styles/motion/overview>.

- **M3 Expressive is an evolution of M3, not "M4".** It adds a motion-physics system, new
  components and design tactics for emotionally impactful screens rather than replacing M3.
- **Motion springs replace duration curves for expressive moves.** Springs are defined by
  damping and stiffness; expressive schemes deliberately overshoot a little so interactions
  feel alive. Material separates *spatial* springs (where a thing moves) from *effects*
  springs (size, colour, alpha) and ships fast / default / slow token speeds.
- **Shape is a first-class system.** Material publishes a 35-shape library and shape morphing;
  screens are encouraged to vary corner treatment (large rounded cards next to pill buttons and
  circular accents) instead of using one radius everywhere.
- **Colour is vibrant and tonal.** Dynamic colour comes from the user's wallpaper
  (Material You); tonal surfaces step up in lightness as content gains prominence, with
  primary / primary-container / surface-container roles instead of a flat dark background.
- **Typography is emphasised.** Large, heavy display and headline styles carry hierarchy at a
  glance; body copy stays quiet.
- **The practical tactics:** vary shapes, use rich tonal contrast and containers, emphasise key
  type, group content in clear containers, and use fluid, spring-like motion.

## What Amity implements

`Ui.init(Context)` builds a dark Expressive palette once per activity:

- **Dynamic colour on Android 12+ (API 31):** uses the platform's `system_accent1_*`,
  `system_accent3_*`, `system_neutral1_*` and `system_neutral2_*` tonal palettes (the same
  wallpaper-derived colours Material You exposes; no extra dependency). Surfaces are tonal
  neutrals tinted with the accent; primary, secondary buttons and the hero gradient are built
  from the accent tones. On older Android versions, or if a system colour is missing, the
  palette falls back to the M3 dark baseline (purple primary `#D0BCFF` on `#141218`).
- **Shape scale:** hero containers at 36 dp, cards at 28 dp, inset/notes at 22 dp, code boxes
  at 16 dp, buttons and chips fully pill-shaped (`100`). Every button is a filled or tonal
  pill, 56 dp high.
- **Emphasised type:** `Ui.display` (42 sp, `sans-serif-black`, tight tracking) for the home
  headline and console hero; `Ui.headline` (23 sp, heavy) for card titles; `Ui.eyebrow` for
  small uppercase section labels; monospace code blocks on a deep container.
- **Motion:** every button and VM overlay control gets a press response — a quick 90 ms
  squeeze followed by a 340 ms release with `OvershootInterpolator`, the Expressive spring
  overshoot expressed with platform animators. Home and console cards enter staggered
  (fade + 22 dp rise, light overshoot) via `Ui.animateIn`.
- **Containers:** the setup/status block is a primary-container gradient hero on the home
  screen; the native console has its own hero, tonal cards for ready-made commands, a custom
  command editor and a persistent output container. The VM screen's overlays, keys and log
  use the same palette and pill/card radii.

## What is deliberately different from stock Material components

Google's Material Components for Android (`com.google.android.material`, which needs AndroidX)
had not been updated with the full Expressive component set at the time of writing; M3
Expressive components ship first in Compose. Amity does not use AndroidX, so widgets such as
the M3 Expressive button groups, loading indicator, split button, FAB menu and shape morph
are approximated with platform views rather than shipped verbatim. State-list press
backgrounds are platform `GradientDrawable`s, not Material ripple drawables.

## Files

- `ui/Ui.java` — palette, shapes, type, motion, buttons, cards, hero, insets, pills, code box.
- `MainActivity.java` — home screen restyled and reordered: hero status, native engine card
  (console + M1 test), desktop VM card, gate card, reality card, log and links cards.
- `NativeActivity.java` — native console screen (M2 groundwork).
- `VmActivity.java` — VM overlay restyled with the dynamic palette and pill controls.

## Not verified here

This workspace cannot render Android views (no arm64 phone or running emulator). The UI code
is compiled into the release APK and reviewed statically; layout and colour contrast on a real
device still need a visual check on the user's phone, including the dynamic-colour path on
Android 12+.