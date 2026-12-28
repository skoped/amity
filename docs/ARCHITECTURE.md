# Amity architecture

Amity is deliberately small: plain Java (no AndroidX), three foreground services, three
activities (home, console and the Phosh desktop viewer), and pure-Java helpers in `core/` that
are unit-tested on the host JVM. It runs the **Arch Linux ARM userland through proot**, directly
on the phone's CPU. There is no virtual machine, no CPU emulation, no OpenHarmony code and no
persistent shell. On top of the userland it can optionally run the **Phosh phone desktop**
(software-rendered, inside the same proot sandbox) and show it through an in-app RFB/VNC viewer.

## Design principles

1. **Say what is really happening.** The Arch userland runs natively on the phone's CPU, but it
   is not a booted Linux: Android's kernel stays in charge, there is no systemd, no drivers and
   no boot. The optional Phosh desktop is a software-rendered shell (Xvfb, x11vnc, phoc,
   squeekboard, phosh) started by the app inside the same proot sandbox — not a booted desktop,
   with no GPU acceleration and no audio. The home screen's *What this is — and isn't* card, the
   console banner, the README and this document all say so. Amity passes no fake
   `--kernel-release` to proot, so `uname -a` shows the phone's real kernel.
2. **Pin everything, verify on the device.** The rootfs asset name, byte length, SHA-256 and
   mirror URLs are compiled into `AmityConfig`; the proot package URLs and SHA-256 values are
   pinned in both `AmityConfig` and `scripts/fetch-proot.sh`. proot and its libraries are
   verified at build time, the rootfs at run time (mirror size probe, then SHA-256).
3. **Stay inside the app sandbox.** No root, no `chroot`, no Android permission beyond what the
   app uses (INTERNET, FOREGROUND_SERVICE, FOREGROUND_SERVICE_DATA_SYNC,
   FOREGROUND_SERVICE_SPECIAL_USE, POST_NOTIFICATIONS). Everything lives in app-private storage;
   nothing is shared with other apps and nothing is uploaded. The desktop's VNC socket is bound
   to 127.0.0.1 inside the phone only, without a password, and is never exposed to the network.
4. **Fail safely and resumably.** Downloads resume; a mismatched checksum deletes the archive
   instead of leaving poison on disk; archive extraction refuses anything that would escape the
   staging directory; a changed upstream "latest" tarball stops setup before a single byte is
   downloaded.

## Components

| Component | Responsibility |
| --- | --- |
| `MainActivity` | Home screen in the Material 3 Expressive toolkit (`ui/Ui.java`): header, setup hero card (state, progress, error, primary/secondary buttons), *Arch terminal* card, *Phosh phone desktop* card (install/session state, error box, Install/Open and Stop buttons), device report, *What this is — and isn't* card, troubleshooting log export, upstream links. Polls `Setup` every 350 ms and refreshes the device report every 2.5 s while resumed. |
| `DesktopActivity` | Full-screen Phosh desktop viewer (`Theme.Amity.Display`, immersive, screen kept on): top bar (Back, status, Keys, Pad off/on, Hide, Stop), scrollable extra-key row (Esc, Tab, Ctrl, Alt, Shift, Super, Del, Enter, arrows, Home, End, PgUp, PgDn), `ui/VncView` display, touchpad mode, and connecting/error/stopped panels with a tail of the desktop log. Connects to `127.0.0.1:5950` through `vnc/RfbClient`. Back finishes the activity and leaves the session running. |
| `DesktopInstallService` | Foreground service of type `dataSync`, no timeout. Runs the generated `install.sh` in one proot process, streams its output into `Desktop`'s install log, turns the current line into `Desktop.Install.progress` and the notification (at most every 500 ms), then writes the desktop marker when the six required programs exist. |
| `DesktopService` | Foreground service of type `specialUse` with a partial wakelock for the whole session. Runs `session.sh` under `dbus-run-session` in one proot process, pumps its output into the session log, and keeps a notification with a **Stop** action. |
| `core/Desktop` | Pure-Java constants, generated `INSTALL_SCRIPT`, `PHOC_INI` and `SESSION_SCRIPT`, guest paths, marker rules (`isInstalled`, `requiredPresent`, `writeMarker`, `readMarker`), and the process-wide install/session state the UI polls. |
| `ui/VncView` | Framebuffer view: draws `int[]` RGB frames scaled to fit, sends touch, drag, long-press, mouse and touchpad input and key events to an `RfbClient` sink, and renders modifier state. |
| `vnc/RfbClient`, `vnc/Modifiers`, `vnc/Keysyms` | RFB 3.8 client (handshake, Raw and CopyRect encodings, DesktopSize resize, QEMU extended key events when the server accepts them, pointer events), modifier-key state with a listener, X11 keysym constants. Adapted from Qemu_Android (GPL-2.0-or-later). |
| `LinuxActivity` | Arch console: transcript (`SpannableStringBuilder`, capped at 120,000 characters), horizontal row of preset command chips, input box with prompt + `EditText` + **Run**, status line. Runs one command at a time through `CommandRunner` and shows output, exit code and duration. |
| `SetupService` | Foreground service of type `dataSync`. Runs the setup pipeline on one worker thread and posts progress to the notification and to `Setup`. |
| `core/AmityConfig` | Compile-time constants: app version, rootfs asset / size / SHA-256 / mirror URLs, Termux package paths / versions / SHA-256, `MIN_FREE_BYTES` = 6 GiB. |
| `core/ArchRootfs` | All installation paths under `files/linux/`, the `.amity-rootfs` marker, required root files, staging proot's files out of `nativeLibraryDir`, writing `etc/resolv.conf`, safe recursive delete. |
| `core/Proot` | Pure-Java argv and environment for one proot command: packaged lib names, guest `PATH`, timeout rule (120 s; 900 s when the line contains `pacman`). |
| `core/ShellSession` | Working-directory bookkeeping: recognition of `cd`/`clear`, path normalisation, `~` = `/root`, existence check against the rootfs (with `/proc`, `/dev`, `/sys` accepted as bound host directories), prompt string. |
| `core/CommandRunner` | Starts proot with `ProcessBuilder`, merges stdout and stderr, closes stdin, keeps a bounded tail of output (48 K characters), enforces the timeout with `destroyForcibly()`, returns a `Result` (exit code, output, timed-out flag, duration). |
| `core/Downloader` | Redirect-aware HTTP(S) client (up to 8 hops): `probeSize` (one-byte `Range` request), resumable download with retries, SHA-256 helper, `SHA256SUMS`-style checksum parser. |
| `core/TarExtractor` | Streaming `.tar.gz` extraction (Commons Compress) with traversal, symlink and hard-link containment checks; preserves the execute bit; finds the root inside the extracted tree. |
| `core/DeviceReport` | Hardware/OS snapshot: ABI, Android version, RAM, free storage, cores, page size, installed flag; blockers and warnings. |
| `core/Setup` | Process-wide, synchronized state snapshot that the UI polls (no binders). |
| `core/TroubleshootingLog` | Plain-text layout of the saved log (header + `== title ==` sections). No Android APIs, so it is unit-tested. |
| `ui/Ui` | Material 3 Expressive toolkit built from platform views: dynamic wallpaper colour (API 31+) with M3 dark baseline fallback, tonal surfaces, shape scale, display/headline type, spring press + staggered entrance motion, pill buttons, cards, hero container, inset helpers. |

## State and threading

- `Setup` holds one `volatile` immutable `State` snapshot (`status` IDLE/RUNNING/DONE/ERROR,
  `phase`, `message`, `done`, `total`, `indeterminate`). `MainActivity` polls it from the
  main looper every 350 ms and refreshes the device report every 2,500 ms; both callbacks are
  removed in `onPause`.
- `SetupService` does all work on one worker thread (`amity-setup`); the notification is
  updated at most every 500 ms. `onDestroy` interrupts the worker (the downloader checks the
  interrupt flag in its read loop and throws `InterruptedIOException`).
- `LinuxActivity` starts a new thread (`amity-console`) per command. `CommandRunner` runs one
  daemon reader thread (`amity-cmd-reader`) for the merged output stream. The result is posted
  back with `runOnUiThread`. `FLAG_KEEP_SCREEN_ON` is set while a command runs. Input and
  preset chips are disabled while busy; a second command cannot start.
- The last command is saved to `SharedPreferences` (`amity_troubleshooting`) from the worker
  thread before the UI is updated: `console_command`, `console_exit`, `console_timeout`,
  `console_ms`, `console_output` (first 8,000 characters plus a truncation marker).
- `Desktop` holds two more synchronized process-wide states: the session (`running`, `pid`,
  `exitCode`, `startedAt`, `serial` plus a 48 K-character session log) and `Desktop.Install`
  (`IDLE`/`RUNNING`/`DONE`/`ERROR`, `phase`, `message` plus a 48 K-character install log).
  `DesktopService` runs its proot session on the `amity-desktop` worker thread and settles the
  session state on the main thread (`finishSession`), so the viewer never sees the desktop as
  stopped between one session ending and the next starting. A start request that arrives while a
  session is still stopping sets `restartRequested` and launches the next session directly. A
  session the user stopped on purpose is recorded with exit code 0.
- The transcript keeps only the last 120,000 characters; when it is trimmed, the cut is moved
  to the next line break (at most 400 characters further) so escape sequences are not left
  half-way.

## Setup pipeline (`SetupService`)

0. **Stage proot's files** — copy `libproot-loader.so` → `files/linux/proot/loader`,
   `libtalloc.so` → `files/linux/lib/libtalloc.so.2`, `libandroid-shmem.so` →
   `files/linux/lib/libandroid-shmem.so`, and create `tmp/` and `l2s/`. This happens first: if
   the APK was packaged without the proot files, setup fails before anything is downloaded.
1. **Preflight** — if already installed, report done; require `arm64-v8a`; compute
   `free + partialArchiveLength`; require at least `MIN_FREE_BYTES` = 6 GiB.
2. **Mirror probe** — try each URL in `ROOTFS_URLS` in order. `Downloader.probeSize` sends
   `Range: bytes=0-0` and reads the total from `Content-Range` (or `Content-Length` when the
   server ignores the range). A mirror is accepted when the size is unknown (`-1`) or equals
   the pinned 829,367,415 bytes. If every mirror failed and at least one reported a different
   size, setup stops with *"The upstream Arch Linux ARM tarball has changed (the mirror reports
   N bytes; this build pins 829367415). For your safety the download was not started. Install a
   newer Amity build."* — nobody spends 800 MB to then fail the checksum.
3. **Download** — `Downloader.downloadResumable` to
   `files/linux/ArchLinuxARM-aarch64-latest.tar.gz.part`:
   - explicit redirect handling (up to 8 hops), 30 s connect / 60 s read timeouts, 128 KB buffer;
   - `Range: bytes=<existing>-` when a partial file exists; a `200` answer truncates the file
     and starts from zero; `HTTP 416` deletes the stale partial file;
   - a short download (fewer bytes than the pinned size) is retried/resumed, up to 8 attempts
     with backoff `min(10 s, 1.5 s × attempt)`; progress feeds `Setup` and the notification.
4. **Verify** — SHA-256 of the complete archive must equal the pinned hash; a mismatch deletes
   the partial file and fails with *"The downloaded rootfs failed its SHA-256 check and was
   removed."*
5. **Extract** — into `files/linux/staging` via `TarExtractor` (about 2 GB, 49,000+ entries):
   - entry names are normalised: `./` prefix and leading slashes stripped, any `..` component
     rejected, and the canonical target must stay inside the staging directory;
   - directories are created; device nodes and FIFOs are skipped (the official rootfs has none);
   - symlinks: an absolute target is treated as a path inside the guest root (= the staging
     directory) and must resolve inside it; a symlink that escapes is an error. If the file
     system cannot create symlinks at all, the entry is skipped;
   - hard links: the target is normalised the same way and must be an existing file (regular
     file or symlink, checked without following links) inside staging; `Files.createLink` is
     tried first and a copy is made if the file system refuses hard links; a missing target is
     an error;
   - regular files are copied; if the archive entry has any execute bit, the extracted file is
     made executable, because Android's kernel enforces the execute bit when proot runs a guest
     program and Java creates files without it. Content bytes and the file count are counted;
     progress is reported at most every 300 ms;
   - PAX/GNU long names are handled by Commons Compress. The archive is trusted only after its
     pinned SHA-256 matched. `ArchRootfs.pickRoot` then returns the staging directory itself if
     it holds the required files (`usr/bin/pacman`, `usr/bin/bash`, `usr/bin/env`,
     `etc/pacman.conf`, `usr/lib/ld-linux-aarch64.so.1`) — as the official tarball does — or a
     valid child directory.
6. **Install** — any old `files/linux/rootfs` is deleted and the extracted root is renamed into
   place (same file system, no copy). `ArchRootfs.writeResolvConf()` deletes the rootfs's
   `etc/resolv.conf` symlink (which points into systemd's runtime directory and would dangle)
   and writes a plain file with `nameserver 8.8.8.8` and `nameserver 8.8.4.4`. Then
   `.amity-rootfs` is written with `version`, `source`, `sha256`, `files`, `bytes` and
   `installed` (UTC). Only after that are the staging directory and the archive deleted; a
   cleanup failure there does not turn a successful install into an error.
7. **Errors** — staging is removed; the partial archive is kept when it is still trustworthy so
   the next retry resumes it. An interrupted setup reports *"Setup was interrupted. Tap Retry
   setup to continue; the partial download is kept when possible."*

`ArchRootfs.isInstalled()` is true only when the marker file exists **and** all five required
root files are present.

## Storage layout

| Path (under app data, `files/`) | Contents |
| --- | --- |
| `linux/rootfs/` | Installed Arch Linux ARM root: `usr/`, `etc/`, `var/`, … (about 2 GB) |
| `linux/rootfs/.amity-rootfs` | Marker written after a verified, checked extraction |
| `linux/rootfs/etc/resolv.conf` | Plain file with 8.8.8.8 and 8.8.4.4 (replaces the systemd symlink) |
| `linux/staging/` | Extraction target (deleted after install or on error) |
| `linux/ArchLinuxARM-aarch64-latest.tar.gz.part` | In-progress or completed archive (deleted after install) |
| `linux/lib/libtalloc.so.2`, `linux/lib/libandroid-shmem.so` | Runtime libraries for the proot binary (`LD_LIBRARY_PATH`) |
| `linux/proot/loader` | proot's guest loader (`PROOT_LOADER`) |
| `linux/tmp/` | `PROOT_TMP_DIR` — proot's temporary files |
| `linux/l2s/` | `PROOT_L2S_DIR` — storage of the `--link2symlink` extension |
| `linux/desktop-marker` | Marker written after a successful Phosh install (`version`, `target=phosh`, `packages`, `installed`); deleted by rootfs reinstall |
| `linux/rootfs/tmp/amity-desktop/` | Guest-side run directory: `install.sh`, `session.sh`, `phoc.ini`, the children's logs (`xvfb.log`, `x11vnc.log`, `phoc.log`, `squeekboard.log`, `phosh.log`) and the `runtime/` XDG runtime directory (mode 700) |
| `Android/data/com.amity.app/files/logs/amity-log.txt` | Copy of the most recently exported troubleshooting log (external files dir) |

Installing the Phosh desktop adds about 2.7 GB of packages to `linux/rootfs/` (on top of the
roughly 2 GB base rootfs); `Desktop.MIN_FREE_BYTES` is 5 GiB.

## proot packaging and launch

- `scripts/fetch-proot.sh` downloads three pinned Termux packages from
  `https://packages-cf.termux.dev/apt/termux-main/pool/main/` into
  `${TMPDIR:-/tmp}/amity-proot-5.1.107.106`, checks each `.deb` against its SHA-256, and
  extracts only the needed members (with `ar p … data.tar.xz | tar -xJ`, or a small Python
  `ar` reader when `ar` is not installed, as in Git Bash). It installs them into
  `app/src/main/jniLibs/arm64-v8a/` (git-ignored):

  | File in the APK | Comes from (inside the Termux package) | Staged at run time as |
  | --- | --- | --- |
  | `libproot.so` | `proot_5.1.107.106_aarch64.deb`: `bin/proot` | run in place from `nativeLibraryDir` |
  | `libproot-loader.so` | same: `libexec/proot/loader` | `files/linux/proot/loader` |
  | `libtalloc.so` | `libtalloc_2.6.0_aarch64.deb`: `lib/libtalloc.so.2.6.0` | `files/linux/lib/libtalloc.so.2` |
  | `libandroid-shmem.so` | `libandroid-shmem_0.7_aarch64.deb`: `lib/libandroid-shmem.so` | `files/linux/lib/libandroid-shmem.so` |

- Android extracts only files named `lib*.so` from the APK, and only `nativeLibraryDir` is
  executable for an app. `useLegacyPackaging = true` plus the `.so` names therefore make
  Android extract all four files into `nativeLibraryDir` with the app's executable label.
  `libproot.so` is an executable, not a JNI library; nothing loads it with `System.loadLibrary`.
- The Termux proot binary links against `libtalloc.so.2` and `libandroid-shmem.so` and has
  Termux's loader path and temporary directory compiled in. `ArchRootfs.stageProotFiles` copies
  the loader and both libraries to the names and places proot expects, and
  `Proot.environment` points proot at them:

  ```
  LD_LIBRARY_PATH = files/linux/lib
  PROOT_LOADER    = files/linux/proot/loader
  PROOT_TMP_DIR   = files/linux/tmp
  PROOT_L2S_DIR   = files/linux/l2s
  ```

  The proot process environment is cleared first, so nothing from Android leaks in.
- `Proot.argv(fs, prootBinary, cwd, command)` builds the full command line (the bindings and the
  clean environment follow proot-distro, the proven Termux setup for an Arch Linux ARM rootfs
  on an unrooted phone):

  ```
  <nativeLibraryDir>/libproot.so
    --kill-on-exit --link2symlink --root-id
    --rootfs=<files/linux/rootfs> --cwd=<current guest directory>
    --bind=/dev --bind=/dev/urandom:/dev/random
    --bind=/proc --bind=/proc/self/fd:/dev/fd
    --bind=/proc/self/fd/0:/dev/stdin --bind=/proc/self/fd/1:/dev/stdout --bind=/proc/self/fd/2:/dev/stderr
    --bind=/sys
    /usr/bin/env -i HOME=/root LANG=C.UTF-8
      PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin
      TERM=xterm-256color TMPDIR=/tmp
    /bin/bash -lc "<command>"
  ```

  - `--root-id`: the guest sees uid/gid 0 (a fake identity; the Android sandbox is unchanged).
  - `--link2symlink`: emulates hard links with symlinks kept in `PROOT_L2S_DIR`, so package
    installs that create hard links work in app storage.
  - `--kill-on-exit`: guest processes are killed when proot exits or is killed — this is what
    makes the timeout effective.
  - `--rootfs`, `--cwd`: the installed rootfs and the directory Amity remembers.
  - binds: Android's `/dev`, `/proc` and `/sys` are exposed to the guest, plus `/dev/urandom`
    as `/dev/random` and the standard streams under `/dev/fd`, `/dev/stdin`, `/dev/stdout`,
    `/dev/stderr`. No other host path is visible.
  - no `--kernel-release`: `uname -a` reports the phone's actual Android kernel.
  - `env -i` starts bash with only the five variables above; `-l` loads `/etc/profile`, `-c`
    runs the single command line.
- `Proot.timeoutSeconds(command)`: 900 s (`PACMAN_TIMEOUT_SECONDS`) when the trimmed line
  contains `pacman`, otherwise 120 s (`COMMAND_TIMEOUT_SECONDS`).

## Console pipeline (`LinuxActivity`, `ShellSession`, `CommandRunner`)

1. **Input** — a preset chip or the Run button (or the keyboard's Go action) calls
   `submitLine(line)`. The line is trimmed; an empty line is ignored.
2. **Local commands** — `clear` empties the transcript. A line recognised by
   `ShellSession.isCd` (`cd`, `cd …`, `cd<TAB>…`; not `cdrom`) is handled in Java:
   `cdArgument` takes the text after `cd`, `resolveCd` resolves quotes, blank/`~` → `/root`,
   `~/…`, absolute and relative paths, `.`, `..` and repeated slashes without ever going above
   `/`. `cwdExists` checks the rootfs directory, except that `/proc`, `/dev` and `/sys` (bound
   from the host) are accepted without looking at the rootfs. Failure prints
   `cd: <arg>: No such file or directory`; the prompt `root@amity:<dir># ` is updated
   (`~` for `/root` and `~/…` below it).
3. **Not installed** — any other line prints *"Arch Linux ARM is not installed yet. Go back to
   Amity and tap "Set up Arch Linux ARM"."* and is not run.
4. **Running** — `startCommand` echoes the prompt and the line, disables input, sets
   `FLAG_KEEP_SCREEN_ON` and starts a worker thread that builds `Proot.argv` and
   `Proot.environment` and calls
   `CommandRunner.run(argv, env, files/linux, timeoutSeconds × 1000)`. A `RuntimeException`
   while building or starting becomes `Result(NOT_STARTED = -1, "Could not start proot: …")`.
5. **`CommandRunner.run`**:
   - `ProcessBuilder` with the argv, working directory `files/linux`, `redirectErrorStream(true)`,
     and the process environment replaced by the passed map;
   - stdin is **closed immediately**, so commands that read from stdin cannot hang;
   - a daemon reader thread decodes the merged stream as UTF-8 and appends it to a synchronized
     `Tail(48 × 1024)` that keeps only the most recent characters; when anything was dropped,
     the text starts with `[... earlier output dropped ...]\n`;
   - `waitFor(timeout)`; on expiry the process is destroyed forcibly (`destroyForcibly()`,
     repeating after 3 s if needed) and the result is marked timed out. proot's `--kill-on-exit`
     and tracing take the guest command down with it; `ProcessHandle`/`descendants()` are not
     used because they need a newer API level than `minSdk 28`;
   - after the process ends the reader is joined for up to 2 s; exit code is `TIMED_OUT` (-2),
     the real exit code, or `NOT_STARTED` (-1).
6. **Result** — the last command is saved for the log (see *State and threading*), then
   `showResult` appends the output (or `(no output)`) and one of
   `[exit code N · X s]`, `[stopped after N s: the command was taking too long]`,
   `[exit: could not start]`. Input and preset chips are enabled again only if the rootfs is
   installed, and `FLAG_KEEP_SCREEN_ON` is cleared.

## Phosh desktop pipeline (`DesktopInstallService`, `DesktopService`, `DesktopActivity`)

**Why this design.** An unrooted app has no DRM device and no Wayland compositor, and proot
cannot give a compositor a DRM backend. Phosh, however, is a Wayland client of Phoc, and Phoc
(wlroots) has an X11 backend that renders with pixman entirely on the CPU. So the whole desktop
fits in one proot process: a virtual X display (Xvfb) → x11vnc exports it on loopback →
phoc runs as a Wayland compositor on that X display → squeekboard and phosh connect to phoc's
Wayland socket → the app reads the VNC stream with its own RFB client and draws it in a
`View`. Everything stays inside the app sandbox; the only socket is `127.0.0.1:5950`.
GNOME Shell's own mobile mode is not packaged for Arch Linux ARM; Phosh is the GNOME-based
phone shell that is.

### Install (`DesktopInstallService`)

1. **Preflight** — base rootfs installed (`ArchRootfs.isInstalled()`), arm64-v8a device,
   `libproot.so` present, at least 5 GiB free (`StatFs` on `getFilesDir()`).
2. **Stage** — `ArchRootfs.stageProotFiles` and `Desktop.prepareInstallFiles` write
   `linux/rootfs/tmp/amity-desktop/install.sh`.
3. **Run** — one proot process: `Proot.argv(fs, prootBinary, "/root", Desktop.installCommand())`
   with `exec /bin/bash /tmp/amity-desktop/install.sh`. The script:
   - `pacman-key --init` and `pacman-key --populate archlinuxarm archlinux` (the fresh rootfs
     has no `/etc/pacman.d/gnupg`; both keyrings ship with it);
   - a full `pacman -Syu --noconfirm`, adding `--ignore` for every installed
     `linux-aarch64`/`linux-firmware` package: the rootfs snapshot is older than the ALARM
     repositories (soname bumps such as openssl 3.6 → 4.1), so a partial-upgrade-free full
     upgrade is required before installing anything. The kernel and firmware packages are
     irrelevant here and kept so the upgrade does not try to replace them;
   - `pacman -S --noconfirm --needed` with `Desktop.PACKAGES`: phosh, phoc, squeekboard,
     phosh-mobile-settings, gnome-console, xorg-server-xvfb, x11vnc, xkeyboard-config, dbus,
     mesa, xdg-desktop-portal-phosh (closure: 526 packages, ~523 MB download, ~2.65 GB installed
     at the time of writing);
   - `pacman -Scc --noconfirm` to drop the downloaded packages and the package cache;
   - a check that every `Desktop.REQUIRED_PROGRAMS` path (`/usr/bin/phoc`,
     `/usr/lib/phosh/phosh`, `/usr/bin/squeekboard`, `/usr/bin/Xvfb`, `/usr/bin/x11vnc`,
     `/usr/bin/dbus-run-session`) is executable.
   Each failing step exits with its own code (10–14), and the log line `[amity-desktop-install] …`
   marks each phase.
4. **Progress** — the service reads the merged output as UTF-8, appends it to the install log
   (48 K-character tail), strips ANSI escapes, cuts each line to 180 characters and publishes
   the latest line to `Desktop.Install.progress` and the notification (≤ 2 updates/s).
5. **Done** — on exit code 0 with all programs present, `Desktop.writeMarker` writes
   `files/linux/desktop-marker` and `Desktop.Install.done` is set. Anything else sets
   `Desktop.Install.fail` with a message; packages already downloaded stay in pacman's cache so
   a retry continues from there. There is no overall timeout.
6. `Desktop.isInstalled(fs)` = base `fs.isInstalled()` **and** the desktop marker **and** all
   six required programs. `Reinstall rootfs` refuses to run while an install is in progress,
   stops a running desktop session, resets `Desktop.Install`, deletes the desktop marker and
   then deletes the rootfs as before.

### Session (`DesktopService`, `Desktop.SESSION_SCRIPT`)

- `Desktop.prepareSessionFiles` writes `session.sh` and `phoc.ini` into
  `linux/rootfs/tmp/amity-desktop/`; `ArchRootfs.writeResolvConf()` is re-applied and the proot
  files are staged. The process is `Proot.argv(fs, prootBinary, "/root", Desktop.sessionCommand())`
  with `exec dbus-run-session -- /bin/bash /tmp/amity-desktop/session.sh`, stdin closed.
- **Environment (in the script):** `HOME=/root`, guest `PATH`, `XDG_RUNTIME_DIR=$RUN/runtime`,
  `XDG_SESSION_TYPE=wayland`, `XDG_CURRENT_DESKTOP=Phosh:GNOME`, `XDG_SESSION_DESKTOP=phosh`,
  `GSETTINGS_BACKEND=memory` (no dconf daemon), `GSK_RENDERER=cairo`, `GDK_BACKEND=wayland`,
  `DISPLAY=:1`, `WLR_BACKENDS=x11`, `WLR_X11_OUTPUTS=1`, `WLR_NO_HARDWARE_CURSORS=1`,
  `WLR_RENDERER=pixman`, `LIBGL_ALWAYS_SOFTWARE=1`.
- **`phoc.ini`:** `[output:X11-1]\nmode = 720x1560\nscale = 2\n` — a phone-shaped 720×1560
  output at scale 2 (360×780 logical pixels). `phoc -v -S -C "$RUN/phoc.ini"` runs in the
  background; the script waits for the Wayland socket `$XDG_RUNTIME_DIR/wayland-*` and exports
  `WAYLAND_DISPLAY` (its basename) for squeekboard and phosh.
- **Startup order and readiness checks:**
  1. `Xvfb :1 -screen 0 720x1560x24 -ac -nolisten tcp -noreset` — ready when
     `/tmp/.X11-unix/X1` is a socket (waits up to 10 s);
  2. `x11vnc -display :1 -rfbport 5950 -localhost -listen 127.0.0.1 -nopw -forever -shared
     -quiet -noxdamage -desktop "Amity Phosh"` — ready when a bash `/dev/tcp/127.0.0.1/5950`
     probe connects (waits up to 10 s);
  3. `phoc -v -S -C "$RUN/phoc.ini"` — ready when a Wayland socket appears (waits up to 15 s);
     then `sleep 1`;
  4. `squeekboard` — then `sleep 1`;
  5. `/usr/lib/phosh/phosh` — checked alive after 1 s.
  A process that exits during startup produces `ERROR: …` plus the last 12 lines of each
  child's log and a distinct exit code (20–32).
- **Steady state:** the script loops once per second while all four of Xvfb, x11vnc, phoc and
  phosh are alive. When one exits it dumps the log tails and exits 1. An EXIT/TERM/INT/HUP trap
  kills the children in reverse order. Because proot runs with `--kill-on-exit`, destroying
  proot takes the whole desktop down.
- **Wake lock:** a non-reference-counted `PARTIAL_WAKE_LOCK` (`Amity:Phosh`) is held for the
  whole session — software rendering makes no progress while the CPU sleeps — and released when
  the worker ends or the service is destroyed.
- **Stop / restart:** `ACTION_STOP` (notification action, viewer button, home card) sets
  `stopRequested`, destroys proot and waits up to 6 s before `destroyForcibly()`. A session the
  user stopped is recorded as exit code 0. If `ACTION_START` arrives while a previous session is
  still stopping (or while its worker has just ended), `restartRequested` makes
  `finishSession` launch the next session directly, so the desktop never flickers to "stopped"
  in between. If an exception occurs before launch (for example no rootfs is installed), the
  message is appended to the session log and the session is marked exited with `-1`.
- **Exit hints:** the log adds a hint for 137 (killed — low memory or background restriction),
  126/127 (proot could not run) and other signal exits.

### Viewer (`DesktopActivity`)

- Modes: `CONNECTING`, `RUNNING`, `STOPPING`, `ERROR`, `STOPPED`. `onStart` starts the
  service when connecting and reconnects when the activity returns while running; `onStop`
  cancels the socket and the RFB client but does not stop the session.
- `connectLoop` (thread `amity-vnc-connect`): waits up to 15 s (`SERVICE_START_TIMEOUT_MS`) for
  `Desktop.snapshot().running`, then tries `Socket("127.0.0.1", 5950)` every 400 ms until
  `CONNECT_TIMEOUT_MS` = 180 s. Progress is shown every 15 s. If the session stops first, the
  viewer says so; if it is still running but the socket never opens, it reports a connection
  error with the last exception text.
- The socket streams are wrapped in `DesktopActivity.LocalConn`; closing it unblocks the RFB
  reader. `RfbClient` performs the RFB 3.8 handshake (it asks for QEMU extended key events and
  falls back to ordinary KeyEvent when refused), receives Raw and CopyRect updates and requests
  DesktopSize pseudo-encoding. Frames go to `ui/VncView`; key, pointer, multi-touch and
  touchpad events go the other way. `vnc/Modifiers` tracks Ctrl/Alt/Shift/Super (tapping a
  modifier latches it for the next key; double-tap locks it).
- If the RFB connection drops, the viewer waits 0.9 s before deciding: a session that has
  stopped is shown as *stopped*; one still marked running produces a disconnect error with the
  cause.
- Panels show the last 1,800 characters of the session log and scroll to the bottom; errors use
  the same log. The **Keys** row holds Esc, Tab, Ctrl, Alt, Shift, Super (`Modifiers.WIN`), Del,
  Enter, arrows, Home, End, PgUp and PgDn. **Pad off/on** switches `VncView` between touch mode
  (tap = click, long-press = right click) and touchpad mode (drag = move pointer, tap = click,
  two-finger tap = right click).

## Manifest, services and Android versions

- Permissions: `INTERNET` (download, pacman), `FOREGROUND_SERVICE`,
  `FOREGROUND_SERVICE_DATA_SYNC` (setup and desktop-install services),
  `FOREGROUND_SERVICE_SPECIAL_USE` (desktop session service) and `POST_NOTIFICATIONS` (progress
  and the desktop session notification on Android 13+). Nothing else.
- `MainActivity` is the only exported component (launcher). `LinuxActivity` and
  `DesktopActivity` are not exported; `LinuxActivity` uses `adjustResize`, `DesktopActivity`
  uses `adjustResize`, `configChanges` for orientation/screen size/keyboard and
  `@style/Theme.Amity.Display`. `SetupService` and `DesktopInstallService` are not exported
  and are `foregroundServiceType="dataSync"`. `DesktopService` is not exported and is
  `foregroundServiceType="specialUse"` with the required
  `android.app.PROPERTY_SPECIAL_USE_FGS_SUBTYPE` property text.
  `usesCleartextTraffic="false"` — every URL is HTTPS, which is why only HTTPS mirrors are
  listed in `AmityConfig` (archlinuxarm.org's `os.` redirector leads to plain-HTTP mirrors).
- `SetupService` starts in the foreground immediately (`dataSync` on API 29+, plain on 28),
  updates its notification at most every 500 ms, and stops itself in `finally`
  (`stopForeground(STOP_FOREGROUND_REMOVE)`, `stopSelf()`). `POST_NOTIFICATIONS` is requested
  once on API 33+ when the user first starts setup or a desktop action; both still run if it is
  denied.
- `DesktopService` calls `startForeground` on every start request (including repeats while
  running) within the five-second window: `specialUse` on API 34+, plain below. Its notification
  has a **Stop** action and opens `DesktopActivity`. `DesktopInstallService` does the same as
  `dataSync` with a progress notification that returns to `MainActivity`.
- The release build targets SDK 36, compiles against `android-36.1`, and is debug-signed.

## Tests

`app/src/test/java` (JUnit 4, run on the host JVM, 73 tests):

- `ArchRootfsTest` (10) — layout under `files/linux`, required root files, root selection,
  working directories, staging proot files from a fake `nativeLibraryDir` (and the clear error
  when the build lacks them), replacing the systemd `resolv.conf` symlink with a plain file,
  marker round-trip and `isInstalled`, marker parsing, recursive delete that does not follow
  symlinks.
- `CommandRunnerTest` (8) — merged output and exit code, silent success, environment replaced
  exactly, missing executable → `NOT_STARTED`, tail cap and dropped-output notice, timeout kill,
  working directory. Uses `cmd /c` on Windows and `/bin/sh -c` elsewhere.
- `DesktopTest` (11) — install script (keyring init/populate, full upgrade with the kernel and
  firmware ignored, every package in one `pacman -S` line, cache clean, program checks, exit
  codes), `phoc.ini`, session script (software-rendering environment, Xvfb, localhost-only
  x11vnc on 5950, the `/dev/tcp` probe, phoc on the X11 backend, dynamic Wayland socket,
  squeekboard, phosh, liveness loop, traps), command strings, session state transitions and log
  tail cap, install state phases, marker text and round-trip, `isInstalled` needing the base
  rootfs + marker + all six programs, `requiredPresent` rejecting directories, generated file
  locations. These tests check the scripts as text; they do not execute them (the host is not
  Arch Linux ARM).
- `ModifiersTest` (4) — latch, lock on double tap, consumption by the next key, reset and
  listener notifications. `RfbClientTest` (4) — RFB 3.8 handshake and security negotiation,
  Raw and CopyRect framebuffer updates, DesktopSize resize, key and pointer event encoding,
  and the fallback when QEMU extended key events are refused, over an in-memory stream pair.
- `DownloaderTest` (12) — checksum parsing and exact-name preference, pinned constants,
  `probeSize` (Content-Range total, Content-Length fallback, "unknown" → `-1`), SHA-256 test
  vector, text fetch with redirects and HTTP errors, resume from a partial file, restart when
  the server ignores `Range`, retry/resume after a truncated response, recovery from HTTP 416.
  Uses a tiny nested `ServerSocket` HTTP server, no extra dependency.
- `ProotTest` (4) — argv order and every flag/bind, environment redirection of proot's
  compiled-in Termux paths, the 120 s / 900 s timeout rule, and that the packaged native library
  names match `Proot`'s constants.
- `ShellSessionTest` (7) — `cd` and `clear` recognition, `cd` argument extraction, path
  normalisation, `~` resolution, `cwdExists` with bound host directories, prompt formatting.
- `TarExtractorTest` (8) — extraction of the official top-level Arch layout, root inside a
  top-level directory, failure when no usable root exists, `..` rejection, escaping-symlink
  rejection, hard link to a missing file, leading-slash and `./` stripping, PAX/GNU long names.
- `TroubleshootingLogTest` (5) — sections, result formatting, header and section order,
  tolerance of blank sections.

Not covered by tests (needs a device): proot actually starting under Android's app sandbox,
Android extracting and labelling the four `lib*.so` files, the loader being found at
`PROOT_LOADER`, DNS through the written `resolv.conf`, `pacman` working, foreground-service
restrictions on OEM ROMs, soft-keyboard behaviour, the layout of the home and console screens,
and everything about the Phosh desktop beyond the text of its scripts: the `pacman-key` and
`pacman -Syu` run on the snapshot rootfs, the real closure size and install time, `phoc -v -S`
with `[output:X11-1]` at 720×1560 scale 2, the Wayland socket appearing under proot, squeekboard
and phosh starting as separate processes, the `/dev/tcp` probe, x11vnc's speed, the RFB frame
path at phone size and how Android's input methods behave with `VncView`.

## Known weak spots / next steps

- Real-device verification is the top priority; there is no substitute for logs from phones.
  This architecture is written before the first phone run of any Arch build, and the Phosh
  desktop has never been executed on an arm64 device at all.
- The Phosh desktop is a best-effort software route: pixman-rendered 720×1560 frames, raw RFB
  pixels, CPU decoding in a `View`, and a partial wakelock for the whole session. It will be
  slow and power-hungry even if every script step works on the phone.
- `gnome-shell-mobile` does not exist in Arch Linux ARM; Phosh is installed instead. If ALARM's
  repositories move past what the snapshot rootfs can upgrade to with `pacman -Syu`, the
  install fails at the upgrade step and the install log shows the pacman error.
- A desktop install that is killed mid-pacman can leave `/var/lib/pacman/db.lck` in the rootfs;
  pacman then refuses to run (in the console too) until the stale lock is removed from the
  console (`rm -f /var/lib/pacman/db.lck`) or the rootfs is reinstalled. Do not run `pacman` in
  the console while the desktop install or session is active.
- `dataSync` foreground services are time-limited on recent Android versions; a very slow
  download could in principle be cut off. The partial archive survives and the next attempt
  resumes.
- One command per session, stdin closed, no PTY: interactive programs do not work, and shell
  state other than `cd` does not survive. A persistent shell with a pseudo-terminal would be
  the next usability step.
- Timeouts are fixed (120 s, 900 s for lines containing `pacman`); long builds exceed them.
- DNS is hard-coded to 8.8.8.8 and 8.8.4.4; on networks that block them, name resolution fails.
- `Reinstall rootfs` deletes the rootfs, staging data and the partial archive, but not
  `files/linux/l2s` (the `--link2symlink` store) or `files/linux/tmp`; leftovers there are
  harmless but can accumulate over several reinstalls.
- `/proc` and `/sys` are Android's view, so tools that read kernel or device details show the
  phone's values, not a PC's.
- Arch Linux ARM binaries assume 4 KB pages; larger page-size devices are warned about but not
  supported.
- No package manager UI; packages are installed by typing `pacman` commands in the console.
