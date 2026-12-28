# Amity

**Arch Linux ARM on Android, natively — through proot.** A developer preview that downloads the
official Arch Linux ARM root filesystem from an Arch Linux ARM mirror, verifies its SHA-256 on
the device, unpacks it into app-private storage, and opens a terminal that runs commands inside
it: bash, pacman and anything in the Arch Linux ARM repositories. On top of that it can install
an optional, experimental **Phosh phone desktop** — the GNOME-based shell for mobile Linux — and
show it inside the app.

> [!IMPORTANT]
> **This is not a booted Linux operating system.** Android's kernel stays in charge. Amity runs
> the Arch Linux ARM *userland* as ordinary arm64 programs on the phone's CPU, with proot faking
> root and redirecting file paths. There is no systemd, no boot, no drivers, no QEMU or CPU
> emulation, and no root or flashing. The optional Phosh desktop is not a booted desktop either:
> it is a software-rendered shell drawn on a virtual X display and streamed into the app.

**Status:** `0.4.0-alpha.1` — early developer preview. **No build has been run on a phone yet.**
`0.4.0-alpha.1` adds the optional Phosh desktop on top of the Arch console of
`0.3.0-alpha.1`. The OpenHarmony route of alpha.7–alpha.9 has been removed completely: the
QEMU virtual machine, the `ohgate` probe, the `ohshim` syscall shim and the OpenHarmony image
download are gone. The in-app VNC viewer is back, rebuilt as the display for the Phosh desktop.

What `0.4.0-alpha.1` does:

- **Pins the official Arch Linux ARM aarch64 tarball:** `ArchLinuxARM-aarch64-latest.tar.gz`,
  829,367,415 bytes, SHA-256 `42a4eeaa038994ffd31fa173256ef2f0ef511358eeb41b9ea1f8626391b9b319`,
  fetched over HTTPS from `mi.us.mirror.archlinuxarm.org` or `fl.us.mirror.archlinuxarm.org`.
- **Checks the mirror before downloading.** Upstream's file is called "latest" and is replaced
  over time, so setup first asks the mirror for the file size with a one-byte ranged request. A
  mirror that reports the pinned size is used; if every mirror reports a different size, nothing
  is downloaded and setup asks for a newer Amity build. That avoids spending 800 MB only to fail
  the checksum.
- **Downloads on the device with resume**, verifies SHA-256, and unpacks the archive safely into
  app-private storage (about 2 GB, 49,000+ entries). Path traversal (`..`), symlinks and hard
  links that would leave the staging directory are rejected; the execute bit is preserved so
  the phone's kernel lets proot run the guest programs.
- **Makes the rootfs usable without systemd:** the rootfs ships `etc/resolv.conf` as a symlink
  into systemd's runtime directory, which never exists here, so setup replaces it with a plain
  file containing `nameserver 8.8.8.8` and `nameserver 8.8.4.4`.
- **Runs commands through proot 5.1.107.106** (the Termux build), bundled in the APK as
  `libproot.so` together with its loader, `libtalloc.so` and `libandroid-shmem.so`. proot gives
  the guest a faked root identity (`--root-id`) and a rootfs directory as `/` by tracing
  file-related system calls; the CPU itself is not emulated.
- **Terminal screen ("Arch terminal"):** one command at a time from `/bin/bash -lc`, output
  with exit code and duration, preset chips (`cat /etc/os-release`, `uname -a`, `ls -la /`,
  `pacman -Sy`, `pacman -Syu`, `pacman -S fastfetch`), and `cd` bookkeeping across commands.
- **Phosh phone desktop (optional, experimental):** installs Phosh 0.59, Phoc, Squeekboard,
  Phosh Mobile Settings, GNOME Console and their dependencies (~525 packages, ~520 MB download,
  ~2.7 GB on disk) with pacman, then runs them in one proot session: Xvfb → x11vnc → phoc
  (wlroots Wayland compositor on the X11 backend, pixman software renderer) → squeekboard →
  phosh. The app shows the 720×1560 display in a full-screen in-app viewer and sends touch, mouse
  and keyboard input to it. No GPU, no audio, no systemd; expect it to be slow.
- **Material 3 Expressive UI** rebuilt from platform views (no AndroidX): dynamic wallpaper
  colours on Android 12+, tonal surfaces, large rounded shapes, pill buttons, emphasised type
  and spring motion. See [docs/EXPRESSIVE-UI.md](docs/EXPRESSIVE-UI.md).
- **Troubleshooting log:** **Save log file…** collects the app version, device details, the
  state of the rootfs and proot files, the install status, the Phosh desktop state and its last
  install and session logs, and the last console command with its output into one text file you
  choose where to save.

**History.** Amity started as an OpenHarmony project: a QEMU/TCG virtual machine (alpha.1–alpha.6)
and then a native syscall-shim route (alpha.7–alpha.9, `ohgate`/`ohshim`). After
`v0.2.0-alpha.9` the user asked to ditch HarmonyOS entirely for a working Linux distribution,
preferably Arch, terminal-first, running natively on the device. The OpenHarmony engine and the
shim were removed and replaced by proot + an Arch Linux ARM rootfs (`0.3.0-alpha.1`), and
`0.4.0-alpha.1` adds a graphical phone shell on top: Phosh, started from the app. `v0.2.0-alpha.9`
stays on the Releases page as the last OpenHarmony build; the feasibility research from that
time (iDroid-style shims, AVF virtual machines) is kept for context in
[docs/FEASIBILITY.md](docs/FEASIBILITY.md).

---

## What it is

- A small Android app (plain Java, minSdk 28, arm64-v8a only) with no AndroidX.
- **Fetches from Arch Linux ARM mirrors at setup:** a resumable download of the pinned rootfs
  (829 MB), mirror size check first, SHA-256 verification on the device, safe extraction, a
  written `/etc/resolv.conf`, and a completion marker. Nothing from OpenHarmony is downloaded.
- **Runs Arch Linux ARM commands with proot:** every command from the console starts proot on
  the bundled binary with `--root-id`, the installed rootfs, the current working directory and
  `/dev`, `/proc`, `/sys` bound in from Android, then runs `/usr/bin/env -i … /bin/bash -lc
  "<command>"`. The command's stdout, stderr, exit code and duration are shown.
- **Remembers only what it can:** each command is a fresh session; Amity itself remembers the
  directory you `cd` into (with `~` and `~/…` meaning `/root`) and `clear` clears the screen.
- **Optional Phosh desktop:** a second card on the home screen installs the Phosh packages into
  the rootfs and opens a full-screen viewer with extra keys (Esc, Tab, Ctrl, Alt, Shift, Super,
  Del, Enter, arrows, Home, End, PgUp, PgDn), a touchpad mode and a Stop button. Pressing Back
  leaves the desktop running; the notification and the home card can stop it.
- **Material 3 Expressive UI:** dynamic colour from the wallpaper, tonal surfaces, large rounded
  shapes, pill buttons, emphasised type and spring motion, built from platform views only. See
  [docs/EXPRESSIVE-UI.md](docs/EXPRESSIVE-UI.md).
- **Saves a troubleshooting log:** **Save log file…** on the home screen.
- **Tells the truth:** the home screen has a *What this is — and isn't* card; the console banner
  says "no VM, no root, no systemd"; the README says the same.

### What actually runs where

| Piece | Where it comes from | When | What it is |
| --- | --- | --- | --- |
| Amity app | This repository (GPL-2.0-or-later) | Built from source / Releases APK | Android UI, downloader, extractor, console, Phosh desktop installer and viewer |
| proot | [Termux proot](https://github.com/termux/proot) package `proot_5.1.107.106_aarch64.deb` from the Termux repository | Fetched at **build** time by `scripts/fetch-proot.sh`, bundled in the APK | `lib/arm64-v8a/libproot.so` — proot 5.1.107.106 for Android arm64. Runs a guest command inside the rootfs, fakes root, rewrites paths. Its guest loader is bundled as `lib/arm64-v8a/libproot-loader.so` and staged to `files/linux/proot/loader` |
| libtalloc | `libtalloc_2.6.0_aarch64.deb` from the same repository | Fetched at build time, bundled | `lib/arm64-v8a/libtalloc.so` — a runtime library proot links against; staged as `files/linux/lib/libtalloc.so.2` |
| libandroid-shmem | `libandroid-shmem_0.7_aarch64.deb` from the same repository | Fetched at build time, bundled | `lib/arm64-v8a/libandroid-shmem.so` — System V shared-memory emulation on Android for proot; staged as `files/linux/lib/libandroid-shmem.so` |
| Arch Linux ARM rootfs | [archlinuxarm.org](https://archlinuxarm.org/platforms/armv8/generic) generic armv8 (aarch64) "latest" tarball | Downloaded on the **device** from an Arch Linux ARM mirror when you tap setup | The official Arch Linux ARM userland: bash, pacman, glibc, coreutils, base packages |
| Phosh desktop packages | Arch Linux ARM repositories (`core` and `extra`) | Installed on the **device** with `pacman` when you tap **Install Phosh desktop** | Phosh 0.59, phoc, squeekboard, phosh-mobile-settings, gnome-console, xdg-desktop-portal-phosh, xorg-server-xvfb, x11vnc, dbus, xkeyboard-config, mesa and their dependencies — about 525 packages |

proot and the guest programs are ordinary arm64 binaries executed directly by the phone's CPU.
proot does not translate or emulate instructions: with `ptrace` it intercepts file-related
system calls, rewrites guest paths into the rootfs directory, and fakes uid/gid 0
(`--root-id`). That is what "native" means here — and also why it is not a virtual machine.

## Verified so far — and what is not

| Check | Result |
| --- | --- |
| JVM unit tests (`./gradlew testDebugUnitTest`) | **73 / 73 pass** — `ArchRootfsTest` (10): layout, required files, staged proot files, `resolv.conf` replacement, marker, safe delete; `CommandRunnerTest` (8): merged output, clean environment, tail cap, timeout, working directory; `DesktopTest` (11): install script steps and packages, phoc config, session script flags and process chain, session and install state, log tail cap, marker rules, desktop detection; `DownloaderTest` (12): checksum parsing, pinned constants, mirror size probe, redirects, HTTP errors, resume, restart when Range is ignored, retry after a short response, HTTP 416 recovery; `ModifiersTest` (4) and `RfbClientTest` (4): modifier state and the RFB client (handshake, raw/copyrect encodings, key and pointer events); `ProotTest` (4): argv order, environment, timeouts, packaged names; `ShellSessionTest` (7): `cd`/`clear` recognition, path normalisation, prompt; `TarExtractorTest` (8): Arch layout at the top level, root selection, traversal and escaping-symlink rejection, hard links, long names; `TroubleshootingLogTest` (5): log layout |
| Debug and release APK build | **Pass.** Release APK: 4,749,112 bytes, SHA-256 `fce923783cc00980de3788bdf83ce48a6c7a7e4fefec1151917f8010a2143fcc`, versionCode 12, versionName `0.4.0-alpha.1`, debug-signed (certificate SHA-256 `de3fa446…414e1`), arm64-v8a only |
| APK content | **Verified:** `lib/arm64-v8a/` carries `libproot.so` (315,792 B), `libproot-loader.so` (18,160 B), `libtalloc.so` (34,096 B) and `libandroid-shmem.so` (14,432 B) with the pinned SHA-256 values; the dex carries `Desktop`, `DesktopInstallService`, `DesktopService`, `DesktopActivity`, `ui.VncView` and `vnc.{RfbClient,Modifiers,Keysyms}`, and no `ohgate` or `ohshim` classes remain; `extractNativeLibs=true`, only the launcher activity is exported, permissions are exactly INTERNET, FOREGROUND_SERVICE, FOREGROUND_SERVICE_DATA_SYNC, FOREGROUND_SERVICE_SPECIAL_USE and POST_NOTIFICATIONS |
| Phosh package closure | **Analysed on this machine, not on a phone:** resolving the `extra` and `core` databases of Arch Linux ARM for `phosh`, `phoc`, `squeekboard`, `phosh-mobile-settings`, `gnome-console`, `xdg-desktop-portal-phosh`, `xorg-server-xvfb`, `x11vnc`, `dbus`, `xkeyboard-config` and `mesa` gives 526 packages, about 523 MB of downloads and about 2.65 GB installed. `gnome-shell-mobile` / "GNOME Mobile" as a GNOME Shell mode is **not packaged** for Arch Linux ARM; Phosh is the GNOME-based phone shell that is |
| proot fetch script | `scripts/fetch-proot.sh` ran end-to-end on this machine (Git Bash on Windows, which has no `ar`, so its python fallback unpacked the `.deb` files): downloads the three packages, checks their SHA-256, installs the four files. The `ar` branch used on Linux/CI extracts the same named members |
| Upstream rootfs tarball | Inspected on this machine: 829,367,415 bytes and SHA-256 match the pins; 49,104 entries, no top-level folder (`usr/`, `etc/` at the root), 10,994 symlinks, 1,833 hard links — none pointing at a symlink and none with an absolute target |
| App launch and Arch home/console screens | **Not yet seen on a phone or emulator.** The screens compile into the release APK and were reviewed statically only. (An earlier OpenHarmony-era build did launch on an Android 15 x86_64 emulator and on a physical arm64 phone; that says nothing about the rewritten Arch screens.) |
| Running on a physical arm64 phone | **Not yet for `0.4.0-alpha.1`.** The first phone run has to confirm that proot starts inside the app sandbox, finds its loader, binds `/dev`, `/proc` and `/sys`, can resolve DNS and run `pacman` |
| Phosh desktop install and session on a phone | **Not yet run anywhere; nothing in the desktop stack has been executed on an arm64 device.** The scripts, flags and config are checked only by unit tests and against the ALARM packages' own config files. Unconfirmed until a phone log says otherwise: `pacman-key --init` / `--populate` and the full `pacman -Syu` on the existing rootfs, the actual download size and install time, `phoc -v -S -C` with a custom `[output:X11-1]` section, the Wayland socket appearing under proot, `squeekboard` and `/usr/lib/phosh/phosh` starting as separate processes, `/dev/tcp` probing under proot, and x11vnc's speed at 720×1560 |

If you have an arm64 phone, trying it and reporting what happens (with the log from the home
screen) is the most useful contribution right now. See [Feedback](#feedback).

## Requirements

- An **arm64-v8a** Android phone on **Android 9 (API 28) or newer**. Other ABIs are refused.
- **About 6 GB of free storage during setup** (the 0.83 GB archive plus about 2 GB unpacked,
  counted together with any partial download). After setup the archive is deleted, leaving the
  rootfs (about 2 GB) plus whatever packages you install.
- **For the Phosh desktop: at least 5 GB free** on top of the installed rootfs. The install
  upgrades Arch Linux ARM first (the rootfs is a snapshot, so the upgrade itself is large), then
  downloads about 520 MB of packages and adds about 2.7 GB to the rootfs. The package cache is
  cleaned afterwards.
- A stable HTTPS connection to an Arch Linux ARM mirror for the download, and any working
  connection for `pacman`.
- No root, no unlocked bootloader, no ADB.
- A **4 KB page-size** kernel, like nearly all current arm64 phones. Arch Linux ARM binaries are
  built for 4 KB pages; on a larger page size the home screen warns that programs may fail.

## Install and first run

1. Download `amity-0.4.0-alpha.1.apk` from the [Releases](../../releases) page and install it
   (you will need to allow installing unknown apps for your browser or file manager).
2. Open Amity. The home screen shows the *Arch Linux ARM* setup card, the *Arch terminal* card,
   the *Phosh phone desktop* card, the device report and a *What this is — and isn't* card. If
   the device card shows a blocker (not arm64, too little free storage), fix that first.
3. Tap **Set up Arch Linux ARM**. Keep the app running in the background; a notification shows
   progress. Amity asks a mirror for the tarball size, downloads (resuming if you lost the
   connection), verifies SHA-256, unpacks, writes `/etc/resolv.conf` and the completion marker,
   then deletes the archive and staging files. A failed checksum deletes the archive and starts
   clean next time.
4. When the card reads **Arch Linux ARM is installed**, tap **Open Arch console** (in the setup
   card or the *Arch terminal* card).
5. In the console, tap a preset chip or type a command. Good first checks:
   `cat /etc/os-release`, `uname -a`, `ls -la /`, then `pacman -Syu` to bring the rootfs
   snapshot up to date (or `pacman -Sy` just to test the network).
6. **Optional — Phosh desktop:** with Arch installed, tap **Install Phosh desktop** on the
   *Phosh phone desktop* card. Keep the app in the background; the notification and the card show
   the current pacman line. This is a long install (an Arch upgrade plus ~525 packages) and
   needs 5 GB free. Do not run `pacman` in the console at the same time. When the card reads
   **Phosh desktop is installed**, tap **Open Phosh desktop**.
7. **Using the desktop:** the viewer shows the 720×1560 Phosh display full screen. The top bar
   has **← Back**, a status label, **Keys** (extra keys: Esc, Tab, Ctrl, Alt, Shift, Super, Del,
   Enter, arrows, Home, End, PgUp, PgDn), **Pad off/on** (touchpad mode), **Hide** (hide the
   controls; tap the handle to bring them back) and **Stop**. Typing on the Android keyboard is
   sent to the virtual display and should reach the focused Phosh window; Squeekboard is also
   started inside the desktop as Phosh's own on-screen keyboard. **Back** leaves the desktop
   running in the background; stop it from
   the viewer, the notification or the home card when you are done.
8. If something goes wrong, go back, run the failing command once more (the log keeps only the
   **last** command), then tap **Save log file…** in the *Troubleshooting* card and attach the
   saved text file to an issue. It contains the app version, device details, the state of the
   rootfs and proot files, the install status, the Phosh install and session logs, and the last
   console command with its exit code, duration and output. Nothing is uploaded.
9. **Reinstall rootfs** (shown once installed) deletes the installed rootfs, the Phosh desktop,
   any staging data and any partial download, stops a running desktop session, then runs setup
   again after a confirmation dialog. Packages you installed inside Arch are lost; Android apps
   and files are untouched.

## The console

- Prompt `root@amity:~# ` (the home directory is `/root`; inside `/root` it shows `~`).
- Every command is a **fresh proot session**: `proot --kill-on-exit --link2symlink --root-id
  --rootfs=… --cwd=<current directory> --bind=/dev --bind=/dev/urandom:/dev/random --bind=/proc
  --bind=/proc/self/fd:/dev/fd --bind=/proc/self/fd/0:/dev/stdin --bind=/proc/self/fd/1:/dev/stdout
  --bind=/proc/self/fd/2:/dev/stderr --bind=/sys /usr/bin/env -i HOME=/root LANG=C.UTF-8
  PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin TERM=xterm-256color
  TMPDIR=/tmp /bin/bash -lc "<command>"`. This is the same binding and clean-environment recipe
  proot-distro uses.
- **Shell syntax within one line works** — pipes, `&&`, redirection and variables are all
  handled by that one bash: for example `ls /etc | head` or `echo $((6*7))`.
- **`cd` and `clear` are handled by Amity** (Java), because no shell state survives between
  commands: `cd`, `cd /etc`, `cd ..`, `cd ~/x` and quoted paths change the directory the next
  command starts in; `clear` empties the transcript. Nothing else persists — no exported
  variables, no aliases, no background jobs.
- **stdin is closed.** Interactive programs that wait for typing (`vim`, `nano`, `top`, `less`,
  `passwd` prompts) do not work properly. Non-interactive use is the target: `pacman -S`,
  `git clone`, `python script.py`, `gcc hello.c && ./a.out`, `fastfetch`.
- **Timeouts:** a command is stopped after **120 s**, or **900 s** when the typed line contains
  `pacman` (downloads and hooks take a while). On timeout proot is killed; `--kill-on-exit` and
  proot's tracing take the guest command down with it. The console shows
  `[stopped after N s: the command was taking too long]`.
- **Results:** stdout and stderr are merged; the console keeps the last **48 K characters** of a
  command's output (older text is replaced by `[... earlier output dropped ...]`), and the
  transcript keeps the last 120,000 characters. Each result ends with `[exit code N · X s]`, or
  `(no output)` for a silent success. The Run button and presets are disabled while a command
  runs, and the screen stays on.
- **Preset chips:** `cat /etc/os-release`, `uname -a`, `ls -la /`, `pacman -Sy`, `pacman -Syu`,
  `pacman -S fastfetch`.
- **Pacman advice:** Arch is a rolling release. `pacman -Sy` only refreshes the package
  databases; installing packages on a stale system without a full upgrade is unsupported and
  can break it. Prefer `pacman -Syu` first (the rootfs is a snapshot, so the first update is
  large), then `pacman -S <package>`.
- **Network:** name resolution uses the public resolvers `8.8.8.8` and `8.8.4.4`, written to the
  guest's `/etc/resolv.conf` at setup. There is no other network configuration.
- The **last command** (command line, exit code, timeout flag, duration, up to 8,000 characters
  of output) is remembered for the troubleshooting log.

## The Phosh desktop (experimental)

What "GNOME Mobile" means here: Phosh is the GNOME-based phone shell (developed for GNOME
Mobile / Librem 5 and used by several mobile Linux distributions). GNOME Shell's own mobile
mode is not packaged for Arch Linux ARM, so Phosh is what Amity installs. Phosh itself, Phoc
and Squeekboard are built on GTK, wlroots and Wayland; GNOME Console, Phosh Mobile Settings and
the phosh portal are GNOME components.

**How it is put together (one proot process, all inside the rootfs):**

1. `DesktopInstallService` (foreground, `dataSync`, no timeout) writes `/tmp/amity-desktop/install.sh`
   and runs it: `pacman-key --init`, `pacman-key --populate archlinuxarm archlinux`, a full
   `pacman -Syu --noconfirm` with `linux-aarch64` and `linux-firmware` ignored (the rootfs is
   older than the repositories, and pacman refuses partial upgrades), `pacman -S --noconfirm
   --needed phosh phoc squeekboard phosh-mobile-settings gnome-console xorg-server-xvfb x11vnc
   xkeyboard-config dbus mesa xdg-desktop-portal-phosh`, then `pacman -Scc --noconfirm`. The
   script checks that `/usr/bin/phoc`, `/usr/lib/phosh/phosh`, `/usr/bin/squeekboard`,
   `/usr/bin/Xvfb`, `/usr/bin/x11vnc` and `/usr/bin/dbus-run-session` exist before the install
   counts as done. A marker (`files/linux/desktop-marker`) records version, target, packages
   and time; tapping **Reinstall rootfs** deletes it.
2. `DesktopService` (foreground, `specialUse`, partial wakelock for the whole session) writes
   `/tmp/amity-desktop/session.sh` and `phoc.ini` and runs `exec dbus-run-session -- /bin/bash
   /tmp/amity-desktop/session.sh` under the same proot recipe the console uses. The script starts
   `Xvfb :1 -screen 0 720x1560x24`, then `x11vnc -display :1 -rfbport 5950 -localhost -listen
   127.0.0.1 -nopw` (reachable only from the app on the phone), then `phoc -v -S -C phoc.ini`
   with `WLR_BACKENDS=x11`, `WLR_X11_OUTPUTS=1`, `WLR_RENDERER=pixman` (software rendering),
   then `squeekboard`, then `/usr/lib/phosh/phosh` on the Wayland socket phoc created.
   `phoc.ini` requests a 720×1560 output at scale 2 (a logical 360×780 phone screen). If any of
   the four processes exits, the script logs the last lines of each child's log and stops the
   rest; `--kill-on-exit` takes everything down with proot.
3. `DesktopActivity` is the viewer: the in-app RFB (VNC) client connects to `127.0.0.1:5950`
   and shows the framebuffer in `ui/VncView`, while touch, mouse, keyboard (including Super,
   Ctrl, Alt, Shift and the extra keys) and an optional touchpad mode are sent back to x11vnc.
   The activity shows the desktop log while connecting, on errors, and after the session stops.

**Why software rendering through X11:** an unrooted Android app has no DRM device and no
Wayland compositor, and proot cannot give phoc a DRM backend. wlroots' X11 backend on Xvfb with
the pixman renderer needs only plain CPU work and the sockets proot can provide. It is slow:
every frame is rendered on the CPU, compressed as raw RFB pixels by x11vnc, read by the app and
drawn in a platform `View`. Expect seconds per screen update, not smooth scrolling, and expect
the phone to get warm and use battery quickly.

**What the desktop cannot do:** no GPU acceleration, no audio, no camera, no systemd/logind
(so no suspend, no real reboot or shutdown), no hardware-accelerated video, no phone modem and
no Android app integration. It is a phone shell running as a program inside an Android app, not
a phone OS.

**If the install or session fails:** the card shows the current phase and error; **Save log
file…** includes the install log and the session log (the last 12,000 characters of each in the
saved file; the in-app panels show shorter tails). Retrying the install resumes from packages
already in pacman's cache.

## What this is — and isn't

- **Runs:** the Arch Linux ARM userland — bash, pacman, glibc and the packages you install — as
  ordinary arm64 programs on the phone's CPU. proot only redirects file paths and fakes root;
  no CPU is emulated and nothing is virtualised except the filesystem view. On top of that the
  optional Phosh desktop runs as a software-rendered phone shell inside that userland.
- **Does not run:** a booted Linux operating system. Android's kernel stays in charge; there is
  no systemd, no kernel modules, no drivers and no boot. `uname -a` reports the phone's Android
  kernel (Amity passes no fake `--kernel-release`), and `/proc`, `/dev` and `/sys` are
  Android's view bound into the guest. `systemctl` and other systemd tools do not work. The
  Phosh desktop is a shell drawn in software on a virtual display, not a login session on a
  booted system, and it has no GPU acceleration and no audio.
- **Not root:** proot reports uid/gid 0 inside the guest, but the app still runs inside
  Android's unprivileged app sandbox. Nothing is rooted or flashed, and the rootfs lives in
  Amity's private app storage, removed when you uninstall the app or tap **Reinstall rootfs**.
- **Not fast like a PC:** proot traces every file-related system call of the guest, so package
  installs and builds are noticeably slower than on a desktop. There is no emulation overhead on
  top of that, but the Phosh desktop adds CPU rendering and VNC compression on every frame, so
  it is slow even by proot standards.
- **Not the whole distribution:** the rootfs is a pinned snapshot of Arch Linux ARM's generic
  aarch64 rootfs. If upstream replaces its "latest" tarball, setup stops before downloading and
  asks for a newer Amity build, because a new snapshot needs new pins in `AmityConfig`.

## Build from source

Prerequisites: JDK 17 or newer (JDK 21 tested), Android SDK with **platform `android-36.1`**
and **build-tools 36.1.0**, Git, and Bash with `curl`, `tar`, `xz-utils` and `sha256sum`. No NDK is
needed. On Windows use Git Bash (`"C:/Program Files/Git/bin/bash.exe"`): the script uses `ar` when
it exists and otherwise falls back to `python3`/`python` to unpack the Termux `.deb` packages.
The build uses Android Gradle Plugin 9.5.3 and Gradle 9.6.0 (via the wrapper).

```bash
git clone https://github.com/skoped/amity.git
cd amity

# 1. Fetch the pinned proot 5.1.107.106 and its two runtime libraries from the Termux
#    repository (SHA-256 checked, not stored in git) and package them as lib*.so files in
#    app/src/main/jniLibs/arm64-v8a/.
scripts/fetch-proot.sh

# 2. Point Gradle at your Android SDK (or export ANDROID_HOME).
echo "sdk.dir=/path/to/Android/Sdk" > local.properties

# 3. Test and build.
./gradlew testDebugUnitTest assembleRelease
```

- Debug APK: `./gradlew assembleDebug` → `app/build/outputs/apk/debug/app-debug.apk`
- Release APK: `./gradlew assembleRelease` → `app/build/outputs/apk/release/app-release.apk`
- `scripts/fetch-proot.sh` re-checks the cached downloads every run and reuses them; the cache
  lives in `${TMPDIR:-/tmp}/amity-proot-5.1.107.106`.
- CI ([.github/workflows/android.yml](.github/workflows/android.yml)) runs the same steps on
  every push: fetch proot, unit tests, `assembleDebug`, `assembleRelease`, a check that the
  release APK carries all four `lib/arm64-v8a/` files, then uploads the test report and APKs.

**Signing:** the alpha release is **debug-signed**. Anyone can rebuild it from this repository.
Replace the signing configuration with a real keystore before distributing it more widely.

## How it works

```
MainActivity ──► SetupService (foreground, dataSync)
                  │ 0. copy loader, libtalloc.so.2, libandroid-shmem.so out of nativeLibraryDir
                  │    into files/linux/{proot,lib}   (fails before any download if the APK lacks them)
                  │ 1. probe mirror tarball size (Range bytes=0-0) == pinned 829,367,415 bytes
                  │ 2. resumable download  → files/linux/ArchLinuxARM-aarch64-latest.tar.gz.part
                  │ 3. SHA-256 verify on the device
                  │ 4. safe tar.gz extraction → files/linux/staging
                  │ 5. move the unpacked root → files/linux/rootfs,
                  │    write etc/resolv.conf (8.8.8.8, 8.8.4.4) and the .amity-rootfs marker
                  │ 6. delete archive + staging
                  ▼
                LinuxActivity (console) ──► per command: nativeLibraryDir/libproot.so
                  │   --kill-on-exit --link2symlink --root-id --rootfs=… --cwd=<cwd>
                  │   --bind=/dev --bind=/dev/urandom:/dev/random --bind=/proc … --bind=/sys
                  │   /usr/bin/env -i HOME=/root LANG=C.UTF-8 PATH=… TERM=xterm-256color TMPDIR=/tmp
                  │   /bin/bash -lc "<command>"
                  │   env: LD_LIBRARY_PATH=files/linux/lib, PROOT_LOADER=files/linux/proot/loader,
                  │        PROOT_TMP_DIR=files/linux/tmp, PROOT_L2S_DIR=files/linux/l2s
                  ▼
                merged stdout+stderr (tail cap 48 K chars, stdin closed, timeout 120 s / 900 s pacman)
                → transcript + [exit code · duration]; last command saved for the troubleshooting log

MainActivity ──► DesktopInstallService (foreground, dataSync, no timeout)
                  │ proot … /bin/bash -lc "exec /bin/bash /tmp/amity-desktop/install.sh"
                  │   pacman-key --init && pacman-key --populate archlinuxarm archlinux
                  │   pacman -Syu --noconfirm --ignore linux-aarch64,linux-firmware
                  │   pacman -S --noconfirm --needed phosh phoc squeekboard gnome-console …
                  │   pacman -Scc --noconfirm; check 6 required programs → files/linux/desktop-marker
                  ▼
DesktopActivity ◄──RFB 127.0.0.1:5950──► DesktopService (foreground, specialUse, partial wakelock)
                  │ proot … /bin/bash -lc "exec dbus-run-session -- /bin/bash /tmp/amity-desktop/session.sh"
                  │   Xvfb :1 (720x1560x24) → x11vnc (:1, localhost:5950) → phoc (WLR_BACKENDS=x11,
                  │   pixman) → squeekboard → /usr/lib/phosh/phosh; logs in /tmp/amity-desktop/*.log
                  │ Back in the viewer leaves the session running; Stop / notification stops proot
```

More detail: [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md).

### Why Arch and proot?

Because it works inside an unrooted Android app sandbox today. Android's kernel is Linux, Arch
Linux ARM is built for arm64 Linux, and proot (the same tool Termux's proot-distro uses) makes
the rootfs appear as `/` without `chroot`, root or a virtual machine. What it cannot give you is
a booted system: no systemd, no kernel of its own, no hardware beyond what the app sandbox
allows. A graphical shell can still be run inside the userland, which is what the experimental
Phosh desktop does — slowly, in software. For a real boot you would need a device port flashed
to the phone or, for a faster virtual machine, hardware virtualisation through Android's
Virtualization Framework — background and options are in [docs/FEASIBILITY.md](docs/FEASIBILITY.md).

## Known limitations (alpha)

- **Not yet run on a phone** (`0.4.0-alpha.1`). The first run has to confirm proot starts under
  the app sandbox and that `pacman` can reach the network.
- **One command per session:** no persistent shell, no exported variables, no aliases, no
  background jobs; only `cd` is remembered. **stdin is closed**, so interactive and full-screen
  programs do not work in the console.
- **Timeouts:** 120 s for an ordinary command, 900 s if the line contains `pacman`. Long builds
  that exceed this are stopped.
- **Output limit:** only the last 48 K characters of a command's output are shown.
- **Phosh desktop is experimental and unverified on a phone:** the package install is large
  (about 520 MB download, 2.7 GB on disk, 5 GB free needed, and an Arch upgrade first) and slow
  through proot; it has no GPU acceleration, no audio and no systemd, and it is a software
  shell in a virtual display, not a booted desktop. GNOME Shell's own mobile mode is not
  packaged for Arch Linux ARM; Phosh is installed instead. Do not run `pacman` in the console
  while the desktop install or session is running.
- **Desktop session keeps the CPU awake:** the Phosh session holds a partial wakelock and runs
  until you stop it (or Android ends the app), so stop it when you are done.
- **No systemd, no services, no audio:** the console is for non-interactive commands, and the
  desktop runs without service management or sound.
- **Public DNS:** `8.8.8.8` and `8.8.4.4` regardless of the network; on a network that blocks
  them (some captive portals), name resolution fails.
- **proot overhead:** file-heavy work is slower than on a PC; `--link2symlink` is enabled so
  hard-link-heavy package installs work, which has its own small cost.
- **Rolling-release snapshot:** the tarball is a snapshot; run `pacman -Syu` inside to update.
  Packages you install live only in the app's private rootfs and disappear on reinstall or
  uninstall.
- **Rootfs is large and pinned:** if upstream replaces the "latest" tarball, setup refuses to
  start and asks for a newer Amity build. A new snapshot requires new constants in
  `AmityConfig`.
- **4 KB pages:** Arch Linux ARM binaries assume 4 KB pages; on devices with a larger page size
  the home screen warns and programs may fail to start.
- **Setup service time limit:** setup runs in a `dataSync` foreground service, which recent
  Android versions time-limit. If it is cut off on a very slow connection, tap **Retry setup**;
  the partial download resumes.
- **UI not seen on a device yet:** layout, colours, the desktop viewer's controls and the
  keyboard behaviour still need a visual check on a real phone.

## Project layout

```
app/src/main/java/com/amity/app/
  MainActivity.java            Home screen: setup card, console link, Phosh desktop card, device report, reality card, log, links
  LinuxActivity.java           Arch console: transcript, preset chips, command input, proot per command
  DesktopActivity.java         Phosh desktop viewer: full-screen VNC display, extra keys, touchpad mode, Stop
  SetupService.java            Foreground dataSync service: mirror probe, download, verify, extract, install
  DesktopInstallService.java   Foreground dataSync service: pacman keyring, upgrade, desktop package install
  DesktopService.java          Foreground specialUse service: Xvfb → x11vnc → phoc → squeekboard → phosh session
  core/                        AmityConfig, ArchRootfs, CommandRunner, Desktop, DeviceReport, Downloader, Proot,
                               Setup, ShellSession, TarExtractor, TroubleshootingLog
  ui/Ui.java                   Material 3 Expressive helpers built from platform views
  ui/VncView.java              Framebuffer view with touch, mouse, keys and touchpad input
  vnc/                         RfbClient (RFB 3.8 client), Modifiers, Keysyms
app/src/test/java/             JVM unit tests (desktop scripts and state, VNC client, downloader, tar extractor,
                               proot argv/env, shell cd rules, rootfs layout, command runner, troubleshooting log)
scripts/fetch-proot.sh         Fetches the pinned Termux proot packages and installs the four lib*.so files
docs/                          ARCHITECTURE.md, EXPRESSIVE-UI.md, FEASIBILITY.md
.github/workflows/android.yml   CI: fetch proot, tests, APK builds, APK content check
```

## Feedback

Open an issue on this repository. The quickest way to give useful details: reproduce the problem
in the console (or the Phosh desktop), then go back, tap **Save log file…** in the
*Troubleshooting* card on the home screen and attach the saved text file. It already contains the
phone model, Android version, RAM, page size, the state of the rootfs and proot files, the
install status, the Phosh install and session logs, and the last console command with its exit
code and output. If a console command fails, run it again right before saving so it is the "last
console command". Please do not paste personal data from inside Arch.

## License

Amity is free software under **GPL-2.0-or-later** — see [LICENSE](LICENSE). The bundled proot
(5.1.107.106, the Termux fork of proot) is GPL-2.0-or-later, libtalloc is LGPL-3.0-or-later and
libandroid-shmem is under a 3-clause BSD licence; all three are fetched from the Termux
repository as prebuilt aarch64 packages by `scripts/fetch-proot.sh`. The Arch Linux ARM rootfs
is downloaded from Arch Linux ARM mirrors and is not redistributed by this project. The Phosh
desktop packages are downloaded from Arch Linux ARM mirrors by pacman on the device and are not
redistributed by this project. The VNC client in `vnc/` and `ui/VncView.java` is adapted from
Qemu_Android (GPL-2.0-or-later). Full attributions and source links: [NOTICE.md](NOTICE.md).
