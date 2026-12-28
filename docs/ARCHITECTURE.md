# Amity architecture

Amity is deliberately small: plain Java (no AndroidX), two foreground services, one display
activity, a native console activity, and pure-Java helpers in `core/` that are unit-tested on
the host JVM. It has two engines: the **native engine** (individual OpenHarmony programs via
`ohshim`) and the **VM engine** (the full OpenHarmony desktop via QEMU/TCG).

## Design principles

1. **Say what is really happening.** OpenHarmony runs in a QEMU VM with TCG software emulation.
   The UI, README and this document all say so; `DeviceReport.warnings()` always adds a TCG-only
   warning and KVM is never requested on the QEMU command line.
2. **Pin everything, verify on the device.** The image URL, byte length and SHA-256 and the engine
   SHA-256 are compiled into `AmityConfig`; the engine is verified at build time by
   `scripts/fetch-engine.sh`, the image at run time by `SetupService`.
3. **Stay inside the app sandbox.** No root, no Android permission beyond network, wake lock,
   foreground service and notifications. Everything lives in app-private storage. QEMU exposes
   its display and control channel only through Unix sockets in that private directory.
4. **Fail safely and resumably.** Downloads resume, a mismatched checksum deletes the archive
   rather than leaving poison on disk, and archive extraction refuses anything that would escape
   the staging directory.

## Components

| Component | Responsibility |
| --- | --- |
| `MainActivity` | Home screen, restyled with the Material 3 Expressive toolkit (`ui/Ui.java`). Polls `Setup` and `Vm` snapshots, shows the hero setup card, device report, native engine card (console + M1 test), VM resource pickers, gate check, reality card, log export and links. |
| `NativeActivity` | Native console (M2 groundwork): runs one guest program per invocation through `NativeBackend` and shows its output. |
| `core/NativeBackend` | Native engine facade: presets, command parsing (`CommandLine`), execution, honest outcomes. Accepts only `/system/bin` programs. |
| `core/NativeGuest` | Materialises the guest root from `system.img` incrementally (shell + musl loader, then per-program `DT_NEEDED` chains via `ElfNeeded`), and runs the shim (M1 test and generic `exec`). |
| `core/ElfNeeded` | Pure-Java ELF64 reader for `PT_INTERP`, `DT_NEEDED`, `DT_SONAME`. |
| `SetupService` | Foreground service of type `dataSync`. Runs the setup pipeline on a worker thread and posts progress to the notification and to `Setup`. |
| `VmService` | Foreground service of type `specialUse` (subtype: runs a local VM for development and testing). Starts QEMU, holds a partial wake lock, pumps its output into `Vm`'s bounded log tail, handles stop requests. |
| `VmActivity` | VM screen. Opens the VNC Unix socket, runs `RfbClient` on a connection thread, forwards input, renders panels (connecting, stopping, error, stopped) with the QEMU log tail. |
| `core/Downloader` | Redirect-aware HTTP(S) client; resumable download with retries; SHA-256 helper; `SHA256SUMS` parser. |
| `core/TarExtractor` | Streaming `.tar.gz` extraction (Commons Compress) with traversal, symlink and hard-link checks; picks the single top-level image directory. |
| `core/QemuCommand` | Builds the QEMU argv and kernel command line; mirrors the upstream launcher. |
| `core/ImageStore` | All app-private paths, the `.amity-ready` marker, install checks. |
| `core/EngineAssets` | Copies bundled keymaps to `files/qemu-share` once per app update and writes `resolv.conf` for slirp. |
| `core/DeviceReport` | Hardware/OS snapshot: ABI, RAM, free storage, page size, phantom-process setting, warnings. |
| `core/Setup`, `core/Vm` | Process-wide, synchronized state snapshots that the activities poll (no binders). |
| `ui/Ui` | Material 3 Expressive toolkit built from platform views: dynamic wallpaper colour (API 31+) with M3 dark baseline fallback, tonal surfaces, shape scale, display/headline type, spring press + staggered entrance motion, pill buttons, cards, hero container. |
| `ui/VncView` | Framebuffer view (`Bitmap` + `Canvas`), touch/touchpad/pinch gestures, soft-keyboard input connection, RFB mouse/key events. |
| `vnc/RfbClient`, `vnc/Keysyms`, `vnc/Modifiers`, `LocalConn` | RFB 3.3/3.8 client over a local socket, keysyms, modifier state machine. Adapted from Qemu_Android. |

## State and threading

- `Setup` and `Vm` hold `volatile` immutable snapshots. Activities poll them from the main
  looper (MainActivity every 350 ms, VmActivity every 500 ms while its panel is visible).
- `SetupService` does all work on one worker thread; `VmService` owns the QEMU `Process` and
  one log-pump thread; `VmActivity` runs `RfbClient.run()` on a connection thread and posts UI
  callbacks to the main looper.
- `VmActivity` uses a **generation counter**: every connect attempt captures the current value
  and every callback checks `isCurrent(gen)` (not destroyed, resumed, same generation) plus
  `rfb == ref[0]`. Leaving the activity (`onStop`) cancels the connection without touching the
  VM; returning (`onStart`) reconnects if the VM is meant to be running.
- If QEMU exits, its VNC socket closes (often an `EOFException` in `RfbClient`) slightly before
  `VmService` reaps the process. `VmActivity.onDisconnected` therefore waits 900 ms before
  deciding: VM no longer running → "OpenHarmony stopped" panel; still running → protocol error
  panel with *Retry connection*.

## Setup pipeline (`SetupService`)

1. **Preflight** — skip if already installed; require `arm64-v8a`; compute
   `free + partialArchiveLength`; require at least `MIN_FREE_BYTES` = 6 GiB.
2. **Checksum gate** — fetch `SHA256SUMS` from the pinned release (3 attempts), extract the line
   for the asset (exact file name preferred over a path suffix), compare with the pinned SHA-256.
   If upstream no longer lists the same hash, stop before downloading anything.
3. **Download** — `Downloader.downloadResumable` to `files/downloads/<asset>.part`:
   - explicit redirect handling (up to 8 hops), 30 s connect / 60 s read timeouts;
   - `Range: bytes=<existing>-` when a partial file exists;
   - a `200` answer to a ranged request truncates the file and starts from zero;
   - `HTTP 416` deletes the stale partial file so the next attempt starts clean;
   - short responses retry/resume, up to 8 attempts with backoff; progress feeds `Setup` and the
     notification.
4. **Verify** — SHA-256 of the complete archive; mismatch deletes the partial file and fails.
5. **Extract** — to `files/ohos-staging` via `TarExtractor` (4.84 GB, 2,398 files):
   - paths are normalised and entries escaping the destination (`..`, absolute paths after
     stripping leading slashes, symlinks whose target leaves the destination) are rejected;
   - hard links are created only when the target is an already-extracted regular file inside the
     destination (otherwise copied or skipped); symlinks are re-created only when their resolved
     target stays inside the destination;
   - PAX/GNU long names are handled by Commons Compress; the archive itself is trusted only after
     its pinned SHA-256 matched, and the 8 required image files are checked after extraction;
   - the image root is the top-level directory containing the most required image files (plus
     `launch/`), so a wrapper directory in the archive is handled.
6. **Install** — the staging root is renamed (same filesystem, no copy) to
   `files/ohos-image/<root>`, then `.amity-ready` is written with release, asset, SHA-256, root
   name, file count, uncompressed bytes and install time. Only after that are the archive and
   staging directory deleted.
7. **Errors** — staging is removed; the partial archive is kept when it is still trustworthy (the
   downloader resumes it next time).

`ImageStore.isInstalled()` re-checks the marker against the pinned release and hash, the root
directory name, and the presence of all required image files.

## Storage layout

| Path (under app data) | Contents |
| --- | --- |
| `files/downloads/<asset>.part` | In-progress or completed archive (deleted after install) |
| `files/ohos-staging/` | Extraction target (deleted after install or on error) |
| `files/ohos-image/<root>/` | Installed image: `images/{Image,ramdisk.img,updater.img,system.img,vendor.img,sys_prod.img,chip_prod.img,userdata.img}`, `launch/`, docs, etc. |
| `files/ohos-image/.amity-ready` | Marker described above |
| `files/qemu-share/` | Keymaps copied from APK assets (`keymaps/`, `.stamp`) |
| `files/run/` | `vnc.sock`, `qmp.sock`, `serial.log` (recreated for each run) |
| `files/resolv.conf` | DNS servers from the active Android network (fallback 1.1.1.1 / 8.8.8.8), for slirp |
| `cache/qemu-tmp/` | `TMPDIR` for QEMU |

## Engine packaging and launch

- `scripts/fetch-engine.sh` downloads the pinned Qemu_Android release, checks SHA-256, extracts
  it in a cache directory and copies `bin/qemu-system-aarch64` to
  `app/src/main/jniLibs/arm64-v8a/libqemu-system-aarch64.so` and `share/qemu/keymaps/` to
  `app/src/main/assets/qemu/keymaps/`. Both destinations are git-ignored.
- `useLegacyPackaging = true` plus the `.so` name make Android extract the binary into
  `nativeLibraryDir` with the app's executable SELinux label. No JNI code loads it; `VmService`
  executes it with `ProcessBuilder`.
- On first run after an install/update, `EngineAssets.ensureData()` copies the keymaps to
  `files/qemu-share/` (stamped with `lastUpdateTime:versionName:engineSha256`).
- `QemuCommand.build()` produces (with `-L files/qemu-share` and the QEMU binary first):
  `-name`, `-machine virt`, `-cpu cortex-a57`, `-smp N`, `-m <MB>M`, `-accel tcg`, `-kernel` /
  `-initrd` from the image, `-audiodev none,id=ohos_audio`, `es1370`, `virtio-gpu-pci,xres,yres`,
  `-vnc unix:<run>/vnc.sock`, `-qmp unix:<run>/qmp.sock,server=on,wait=off`, `-monitor none`,
  file chardev `ser0` → `serial.log` as `-serial`, virtio tablet/keyboard, rng, netdev/slirp
  user network with fixed MAC `12:22:33:44:55:66` (no `hostfwd`), `-k en-us`, and the six
  drives in upstream order: updater, system, vendor, sys_prod, chip_prod, userdata (first three
  with `file.locking=off`). The kernel `/append` is copied verbatim from the upstream launcher,
  including the `ohos.required_mount.*` device mapping (`userdata` `vda`, `chip_prod` `vdb`,
  `sys_prod` `vdc`, `vendor` `vdd`, `system` `vde`).
- Differences from the upstream launcher are intentional and limited to Android: Unix sockets
  instead of TCP for VNC/QMP, serial output to a file, no HDC host-forward, no helper/monitor
  Python processes, no KVM/HVF attempt, and `-audiodev none`.

## Display and input path

- `VmActivity` connects `LocalSocket` to `files/run/vnc.sock` (retrying up to 20 s) and hands the
  streams to `RfbClient`.
- Handshake: RFB 3.8 (or 3.3 fallback), security type None only (QEMU is launched without a VNC
  password and the socket is private), shared session, `SetPixelFormat` 32 bpp little-endian
  `0x00RRGGBB`, `SetEncodings` = CopyRect, Raw, DesktopSize, QEMU extended key events
  (`-258`). If QEMU acknowledges the extension, keys are sent as PC scancodes with QEMU key
  numbers (layout independent); otherwise plain keysyms are used.
- `RfbClient` keeps an ARGB `int[]` framebuffer, applies Raw and CopyRect rectangles in place,
  reallocates on DesktopSize, and always re-requests an incremental update for the current size
  after each `FramebufferUpdate`. `onResize` fires before `onConnected` so the view can allocate.
- `VncView` renders the framebuffer with zoom/pan, maps gestures to RFB pointer buttons
  (left/middle/right and wheel), and maps soft-keyboard keys to keysyms through `Modifiers`
  (held, one-shot, locked) — modifiers are real key-down events in the guest.
- The "Keys" button opens the soft keyboard and the extra-keys row in `VmActivity`; both bars
  sit above the display and are hidden together with "Hide".

## Foreground services and Android versions

- `SetupService` starts in the foreground immediately (`dataSync` on API 29+, plain on 28),
  updates its notification at most every 500 ms, and stops itself in `finally`.
- `VmService` calls `startForeground(..., FOREGROUND_SERVICE_TYPE_SPECIAL_USE)` on API 34+,
  posts a low-importance ongoing notification with a Stop action, and holds a partial wake lock
  while QEMU runs. Stop calls `Process.destroy()`, waits 5 s, then `destroyForcibly()`.
- `POST_NOTIFICATIONS` is requested once on API 33+ when the user first starts setup or the VM;
  the foreground services still start if it is denied.
- The release build targets SDK 36 and is debug-signed; `android:usesCleartextTraffic="false"`,
  no exported services, `VmActivity` is not exported.

## Tests

`app/src/test/java` (JUnit 4, run on the host JVM, 27 tests):

- `DownloaderTest` — checksum parsing and exact-name preference, pinned constants, SHA-256 test
  vector, redirects and HTTP errors, resume from a partial file, restart when Range is ignored,
  retry/resume after a truncated response, recovery from HTTP 416. Uses a tiny nested
  `ServerSocket` HTTP server so no extra dependency is needed.
- `TarExtractorTest` — valid extraction, root selection and counters, hard links, traversal
  rejection, absolute path containment, escaping-symlink rejection, long paths.
- `QemuCommandTest` — machine/CPU/TCG flags, no KVM/HVF, drive order and locking, kernel cmdline,
  local sockets, no host-forward, input validation.
- `ModifiersTest` — one-shot, lock, held chord, reset.
- `RfbClientTest` — full RFB 3.8 session with Raw, CopyRect, DesktopSize, bell, cut text and
  QEMU extended keys; RFB 3.3 handshake; authentication rejection; close idempotence.

Not covered by tests (needs a device): QEMU actually starting under Android's app sandbox,
foreground-service restrictions on OEM ROMs, real VNC rendering, input and the layout of the VM
screen.

## Known weak spots / next steps

- Real-device verification is the top priority; there is no substitute for logs from phones.
- Storage headroom at the 6 GiB threshold is about 0.1 GiB at peak (archive + staging). A device
  that is nearly full can still fail mid-extraction; the error path removes staging and keeps a
  complete archive only if its checksum already passed.
- `dataSync` foreground services are time-limited on recent Android versions; setup usually
  finishes well inside the limit, but a very slow connection could in principle be cut off.
- The QMP socket is created and removed but not used by the app yet (useful later for clean
  shutdown or status queries).
- No audio backend, no HDR/GPU acceleration (the bundled QEMU is built without OpenGL/virglrenderer,
  so the phone's GPU cannot be passed to the guest), no snapshots. Since 0.2.0-alpha.6 the engine
  runs with `-accel tcg,thread=multi,tb-size=512` and `cache=unsafe` on the writable disks.
