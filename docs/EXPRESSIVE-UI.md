# Material 3 Expressive in Amity (0.4.0-alpha.1)

*Design note, first written 28 December 2026 for 0.2.0-alpha.7 and updated for the Arch console
and Phosh desktop releases. What was researched, what was built, and where it stops.*

Amity has no AndroidX and no Jetpack Compose: it is plain Java with `minSdk 28`, built with
platform widgets only. Material 3 Expressive is therefore not available as a dependency; its
principles were rebuilt in `app/src/main/java/com/amity/app/ui/Ui.java` from platform views.
Since 0.4.0-alpha.1 the app has three screens — the home screen (`MainActivity`), the Arch
console (`LinuxActivity`) and the Phosh desktop viewer (`DesktopActivity`). All three call
`Ui.init(this)` first in `onCreate`, so they share one palette, shape scale, type scale and
motion language. `DesktopActivity` is mostly a black full-screen display for the desktop, so
its chrome deliberately stays compact and dark: a translucent top bar, pill-shaped modifier
keys and tonal panels over the framebuffer.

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
- **Shape scale:** hero containers at 36 dp, cards at 28 dp, inset/notes at 22 dp, code and
  terminal boxes at 22 dp, stroke-bordered chips and input boxes at 18–28 dp, buttons and chips
  fully pill-shaped (`100`). Every button is a filled or tonal pill, 56 dp high (smaller
  inline controls in the console: 42 dp Back, 38 dp preset chips, 44 dp Run).
- **Emphasised type:** `Ui.display` (42 sp, `sans-serif-black`, tight tracking) for the home
  headline; `Ui.headline` (23 sp, heavy) for card titles and the setup status; `Ui.eyebrow`
  for small uppercase section labels; monospace type for commands, transcripts and code boxes.
- **Motion:** every button gets a press response — a quick 90 ms squeeze followed by a 340 ms
  release with `OvershootInterpolator`, the Expressive spring overshoot expressed with platform
  animators. The home screen's content column enters staggered (fade + 22 dp rise, light
  overshoot) via `Ui.animateIn`.
- **Containers:** the setup block is a primary-container gradient **hero** on the home screen
  (status dot, headline status, detail line, 8 dp progress bar, error box, primary and
  secondary pill buttons, note). The console's terminal is a deep code-surface container with a
  subtle border; preset commands sit in a horizontally scrolling row of tonal monospace pills;
  the command input is a rounded tonal box with a teal monospace prompt, the `EditText` and a
  filled **Run** pill. Status messages switch colour between the OK and WARN tokens. The device
  card, the *What this is — and isn't* card, the troubleshooting card and the upstream card are
  tonal cards with 28 dp corners.
- **Insets:** both activities draw edge-to-edge on API 30+ (`setDecorFitsSystemWindows(false)`)
  with an `OnApplyWindowInsetsListener`; the console adds the IME inset to the bottom padding
  so the input box stays above the keyboard (`adjustResize`), and on API 28–29 the status and
  navigation bars are coloured with the palette background. The light-bar appearance flags are
  cleared so system icons stay light on the dark surfaces.

## Screen by screen (0.4.0-alpha.1)

- **Home (`MainActivity`)** — brand eyebrow and ALPHA pill; display headline
  *"Arch Linux\non Android"*; one-line explanation; a pill
  `ARCH LINUX ARM · PROOT · NATIVE CPU`; the setup hero; the *Arch terminal* card with its
  description and **Open Arch console**; the *Phosh phone desktop* card (teal eyebrow
  `GNOME phone shell · Phosh · experimental`, headline, description with the honest limits and
  install size, status dot + status title/detail, indeterminate teal progress bar while
  installing, red error box, filled **Install Phosh desktop** / **Open Phosh desktop** pill and
  a tonal **Stop Phosh desktop** pill while a session runs); the *This device* card (ABI,
  Android, Memory, App storage, CPU, Page size) with READY / USABLE WITH WARNINGS / NOT READY
  summary and a warning box; the *What this is — and isn't* card; the *Troubleshooting* card
  (**Save log file…** and the path of the copy); the *Upstream* card (Arch Linux ARM, Termux
  proot, licence note); the centred footer with version and licences.
- **Console (`LinuxActivity`)** — top bar with a tonal **← Back** pill and the eyebrow
  `Amity / Arch / 0.4.0-alpha.1`; a status line (green *ready* or amber *not installed*); the
  terminal container (selectable monospace transcript, 12.5 sp, line spacing 1.12); the preset
  row (`cat /etc/os-release`, `uname -a`, `ls -la /`, `pacman -Sy`, `pacman -Syu`,
  `pacman -S fastfetch`); the prompt + input + **Run** row. While a command runs, the input,
  Run and all preset chips are disabled.

- **Desktop viewer (`DesktopActivity`)** — full-screen black display (`Theme.Amity.Display`,
  immersive, screen kept on) with `ui/VncView` filling it. Over the display: a translucent top
  bar with a tonal **← Back** pill, a one-line status label (`Starting Phosh…`,
  `Connecting to the desktop…`, `Phosh is running`, …), pill buttons **Keys** (toggles the
  extra-key row), **Pad off/on** (touchpad mode), **Hide** (collapses the controls; a small
  handle pill at the right edge brings them back) and a red-tinted **Stop** pill; a horizontally
  scrolling row of tonal monospace key pills (Esc, Tab, Ctrl, Alt, Shift, Super, Del, Enter,
  arrows, Home, End, PgUp, PgDn) where latched Ctrl/Alt/Shift/Super pills switch to the teal
  accent; and a rounded tonal panel for connecting, stopping, error and stopped states with a
  title, detail text, an optional spinner or button row and a monospace log tail (last ~1,800
  characters) on the deep code surface. The panel uses the same card, error-box and pill-button
  helpers as the rest of the app.

The OpenHarmony-era screens (`NativeActivity`, `VmActivity` with its overlay controls, keys
row and VNC view) were removed with that engine in 0.3.0-alpha.1; the viewer's overlay styling
was brought back for the Phosh desktop in 0.4.0-alpha.1 and restyled with the same toolkit.

## What is deliberately different from stock Material components

Google's Material Components for Android (`com.google.android.material`, which needs AndroidX)
had not been updated with the full Expressive component set at the time of writing; M3
Expressive components ship first in Compose. Amity does not use AndroidX, so widgets such as
the M3 Expressive button groups, loading indicator, split button, FAB menu and shape morph
are approximated with platform views rather than shipped verbatim. State-list press
backgrounds are platform `GradientDrawable`s, not Material ripple drawables. The progress bar
is the platform `ProgressBar` with tint lists.

## Files

- `ui/Ui.java` — palette, shapes, type, motion, buttons, cards, hero, insets, pills, key/value
  rows, code box, stroke backgrounds, layout helpers.
- `MainActivity.java` — home screen: header, setup hero, console card, Phosh desktop card,
  device card, reality card, log card, links, footer.
- `LinuxActivity.java` — Arch console screen: top bar, status line, terminal container, preset
  chips, prompt/input/Run row.
- `DesktopActivity.java` — Phosh desktop viewer: top bar, extra-key row, display, panels.
- `ui/VncView.java`, `vnc/*` — framebuffer view and RFB client (no styling of their own beyond
  what the activity sets on `VncView`).

## Not verified here

This workspace cannot render Android views (no running emulator or phone). The UI code is
compiled into the release APK and reviewed statically; layout, colour contrast, inset handling
and the soft-keyboard behaviour on a real device still need a visual check on a phone, including
the dynamic-colour path on Android 12+.
