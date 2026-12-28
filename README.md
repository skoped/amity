# Amity

**Arch Linux ARM on Android, natively — through proot.** A developer preview that downloads the
official Arch Linux ARM root filesystem from an Arch Linux ARM mirror, verifies its SHA-256 on
the device, unpacks it into app-private storage, and opens a terminal that runs commands inside
it: bash, pacman and anything in the Arch Linux ARM repositories.

> [!IMPORTANT]
> **This is not a booted Linux operating system.** Android's kernel stays in charge. Amity runs
> the Arch Linux ARM *userland* as ordinary arm64 programs on the phone's CPU, with proot faking
> root and redirecting file paths. There is no systemd, no boot, no drivers, no display server,
> no desktop, and no QEMU or CPU emulation. No root, no flashing, no changes to Android.

**Status:** `0.3.0-alpha.1` — early developer preview and the first release of the Arch route.
**It has not been run on a phone yet.** The OpenHarmony route of alpha.7–alpha.9 has been
removed completely: the QEMU virtual machine, the `ohgate` probe, the `ohshim` syscall shim,
the OpenHarmony image download and the VNC client are gone. What is left is one job: an Arch
Linux ARM console on the phone's CPU, with the limits stated plainly below.

What `0.3.0-alpha.1` does:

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
- **Material 3 Expressive UI** rebuilt from platform views (no AndroidX): dynamic wallpaper
  colours on Android 12+, tonal surfaces, large rounded shapes, pill buttons, emphasised type
  and spring motion. See [docs/EXPRESSIVE-UI.md](docs/EXPRESSIVE-UI.md).
- **Troubleshooting log:** **Save log file…** collects the app version, device details, the
  state of the rootfs and proot files, the install status and the last console command with its
  output into one text file you choose where to save.

**History.** Amity started as an OpenHarmony project: a QEMU/TCG virtual machine (alpha.1–alpha.6)
and then a native syscall-shim route (alpha.7–alpha.9, `ohgate`/`ohshim`). After
`v0.2.0-alpha.9` the user asked to ditch HarmonyOS entirely for a working Linux distribution,
preferably Arch, terminal-first, running natively on the device. The OpenHarmony engine and the
shim were removed and replaced by proot + an Arch Linux ARM rootfs. `v0.2.0-alpha.9` stays on
the Releases page as the last OpenHarmony build; the feasibility research from that time
(iDroid-style shims, AVF virtual machines) is kept for context in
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
- **Material 3 Expressive UI:** dynamic colour from the wallpaper, tonal surfaces, large rounded
  shapes, pill buttons, emphasised type and spring motion, built from platform views only. See
  [docs/EXPRESSIVE-UI.md](docs/EXPRESSIVE-UI.md).
- **Saves a troubleshooting log:** **Save log file…** on the home screen.
- **Tells the truth:** the home screen has a *What this is — and isn't* card; the console banner
  says "no VM, no root, no systemd"; the README says the same.

### What actually runs where

| Piece | Where it comes from | When | What it is |
| --- | --- | --- | --- |
| Amity app | This repository (GPL-2.0-or-later) | Built from source / Releases APK | Android UI, downloader, extractor, console |
| proot | [Termux proot](https://github.com/termux/proot) package `proot_5.1.107.106_aarch64.deb` from the Termux repository | Fetched at **build** time by `scripts/fetch-proot.sh`, bundled in the APK | `lib/arm64-v8a/libproot.so` — proot 5.1.107.106 for Android arm64. Runs a guest command inside the rootfs, fakes root, rewrites paths. Its guest loader is bundled as `lib/arm64-v8a/libproot-loader.so` and staged to `files/linux/proot/loader` |
| libtalloc | `libtalloc_2.6.0_aarch64.deb` from the same repository | Fetched at build time, bundled | `lib/arm64-v8a/libtalloc.so` — a runtime library proot links against; staged as `files/linux/lib/libtalloc.so.2` |
| libandroid-shmem | `libandroid-shmem_0.7_aarch64.deb` from the same repository | Fetched at build time, bundled | `lib/arm64-v8a/libandroid-shmem.so` — System V shared-memory emulation on Android for proot; staged as `files/linux/lib/libandroid-shmem.so` |
| Arch Linux ARM rootfs | [archlinuxarm.org](https://archlinuxarm.org/platforms/armv8/generic) generic armv8 (aarch64) "latest" tarball | Downloaded on the **device** from an Arch Linux ARM mirror when you tap setup | The official Arch Linux ARM userland: bash, pacman, glibc, coreutils, base packages |

proot and the guest programs are ordinary arm64 binaries executed directly by the phone's CPU.
proot does not translate or emulate instructions: with `ptrace` it intercepts file-related
system calls, rewrites guest paths into the rootfs directory, and fakes uid/gid 0
(`--root-id`). That is what "native" means here — and also why it is not a virtual machine.

## Verified so far — and what is not

| Check | Result |
| --- | --- |
| JVM unit tests (`./gradlew testDebugUnitTest`) | **54 / 54 pass** — `ArchRootfsTest` (10): layout, required files, staged proot files, `resolv.conf` replacement, marker, safe delete; `CommandRunnerTest` (8): merged output, clean environment, tail cap, timeout, working directory; `DownloaderTest` (12): checksum parsing, pinned constants, mirror size probe, redirects, HTTP errors, resume, restart when Range is ignored, retry after a short response, HTTP 416 recovery; `ProotTest` (4): argv order, environment, timeouts, packaged names; `ShellSessionTest` (7): `cd`/`clear` recognition, path normalisation, prompt; `TarExtractorTest` (8): Arch layout at the top level, root selection, traversal and escaping-symlink rejection, hard links, long names; `TroubleshootingLogTest` (5): log layout |
| Debug and release APK build | **Pass.** Release APK: 4,672,528 bytes, SHA-256 `0026bd06413df52e383449a24da878b898c33c4d4bad26a4c2e650e90fd5c11e`, versionCode 11, versionName `0.3.0-alpha.1`, debug-signed (certificate SHA-256 `de3fa446…414e1`), arm64-v8a only |
| APK content | **Verified:** `lib/arm64-v8a/` carries `libproot.so` (315,792 B), `libproot-loader.so` (18,160 B), `libtalloc.so` (34,096 B) and `libandroid-shmem.so` (14,432 B) with the pinned SHA-256 values; no QEMU, VNC, `ohgate` or `ohshim` classes remain in the dex; `extractNativeLibs=true`, only the launcher activity is exported, permissions are exactly INTERNET, FOREGROUND_SERVICE, FOREGROUND_SERVICE_DATA_SYNC and POST_NOTIFICATIONS |
| proot fetch script | `scripts/fetch-proot.sh` ran end-to-end on this machine (Git Bash on Windows, which has no `ar`, so its python fallback unpacked the `.deb` files): downloads the three packages, checks their SHA-256, installs the four files. The `ar` branch used on Linux/CI extracts the same named members |
| Upstream rootfs tarball | Inspected on this machine: 829,367,415 bytes and SHA-256 match the pins; 49,104 entries, no top-level folder (`usr/`, `etc/` at the root), 10,994 symlinks, 1,833 hard links — none pointing at a symlink and none with an absolute target |
| App launch and Arch home/console screens | **Not yet seen on a phone or emulator.** The new screens compile into the release APK and were reviewed statically only. (An earlier OpenHarmony-era build did launch on an Android 15 x86_64 emulator and on a physical arm64 phone; that says nothing about the rewritten Arch screens.) |
| Running on a physical arm64 phone | **Not yet for `0.3.0-alpha.1`.** The first phone run has to confirm that proot starts inside the app sandbox, finds its loader, binds `/dev`, `/proc` and `/sys`, can resolve DNS and run `pacman` |
| Setup download, extraction and console commands on a device | **Not yet run on a device.** Download, checksum and extraction are covered by unit tests and host checks; the real phone run is the next step |

If you have an arm64 phone, trying it and reporting what happens (with the log from the home
screen) is the most useful contribution right now. See [Feedback](#feedback).

## Requirements

- An **arm64-v8a** Android phone on **Android 9 (API 28) or newer**. Other ABIs are refused.
- **About 6 GB of free storage during setup** (the 0.83 GB archive plus about 2 GB unpacked,
  counted together with any partial download). After setup the archive is deleted, leaving the
  rootfs (about 2 GB) plus whatever packages you install.
- A stable HTTPS connection to an Arch Linux ARM mirror for the download, and any working
  connection for `pacman`.
- No root, no unlocked bootloader, no ADB.
- A **4 KB page-size** kernel, like nearly all current arm64 phones. Arch Linux ARM binaries are
  built for 4 KB pages; on a larger page size the home screen warns that programs may fail.

## Install and first run

1. Download `amity-0.3.0-alpha.1.apk` from the [Releases](../../releases) page and install it
   (you will need to allow installing unknown apps for your browser or file manager).
2. Open Amity. The home screen shows the *Arch Linux ARM* setup card, the *Arch terminal* card,
   the device report and a *What this is — and isn't* card. If the device card shows a blocker
   (not arm64, too little free storage), fix that first.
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
6. If something goes wrong, go back, run the failing command once more (the log keeps only the
   **last** command), then tap **Save log file…** in the *Troubleshooting* card and attach the
   saved text file to an issue. It contains the app version, device details, the state of the
   rootfs and proot files, the install status, and the last console command with its exit code,
   duration and output. Nothing is uploaded.
7. **Reinstall rootfs** (shown once installed) deletes the installed rootfs, any staging data
   and any partial download, then runs setup again after a confirmation dialog. Packages you
   installed inside Arch are lost; Android apps and files are untouched.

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

## What this is — and isn't

- **Runs:** the Arch Linux ARM userland — bash, pacman, glibc and the packages you install — as
  ordinary arm64 programs on the phone's CPU. proot only redirects file paths and fakes root;
  no CPU is emulated and nothing is virtualised except the filesystem view.
- **Does not run:** a booted Linux operating system. Android's kernel stays in charge; there is
  no systemd, no kernel modules, no drivers, no display server and no desktop. `uname -a` reports
  the phone's Android kernel (Amity passes no fake `--kernel-release`), and `/proc`, `/dev` and
  `/sys` are Android's view bound into the guest. `systemctl` and other systemd tools do not
  work; daemons cannot stay running after a command finishes.
- **Not root:** proot reports uid/gid 0 inside the guest, but the app still runs inside
  Android's unprivileged app sandbox. Nothing is rooted or flashed, and the rootfs lives in
  Amity's private app storage, removed when you uninstall the app or tap **Reinstall rootfs**.
- **Not fast like a PC:** proot traces every file-related system call of the guest, so package
  installs and builds are noticeably slower than on a desktop. There is no emulation overhead on
  top of that.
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
```

More detail: [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md).

### Why Arch and proot?

Because it works inside an unrooted Android app sandbox today. Android's kernel is Linux, Arch
Linux ARM is built for arm64 Linux, and proot (the same tool Termux's proot-distro uses) makes
the rootfs appear as `/` without `chroot`, root or a virtual machine. What it cannot give you is
a booted system: no systemd, no kernel of its own, no hardware beyond what the app sandbox
allows. For that you would need a device port flashed to the phone or, for a faster virtual
machine, hardware virtualisation through Android's Virtualization Framework — background and
options are in [docs/FEASIBILITY.md](docs/FEASIBILITY.md).

## Known limitations (alpha)

- **Not yet run on a phone** (`0.3.0-alpha.1`). The first run has to confirm proot starts under
  the app sandbox and that `pacman` can reach the network.
- **One command per session:** no persistent shell, no exported variables, no aliases, no
  background jobs; only `cd` is remembered. **stdin is closed**, so interactive and full-screen
  programs do not work.
- **Timeouts:** 120 s for an ordinary command, 900 s if the line contains `pacman`. Long builds
  that exceed this are stopped.
- **Output limit:** only the last 48 K characters of a command's output are shown.
- **No systemd, no desktop, no services, no audio:** a terminal for non-interactive commands
  only.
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
- **UI not seen on a device yet:** layout, colours and the keyboard behaviour of the console
  still need a visual check on a real phone.

## Project layout

```
app/src/main/java/com/amity/app/
  MainActivity.java        Home screen: setup card, console link, device report, reality card, log, links
  LinuxActivity.java       Arch console: transcript, preset chips, command input, proot per command
  SetupService.java        Foreground dataSync service: mirror probe, download, verify, extract, install
  core/                    AmityConfig, ArchRootfs, CommandRunner, DeviceReport, Downloader, Proot,
                           Setup, ShellSession, TarExtractor, TroubleshootingLog
  ui/Ui.java               Material 3 Expressive helpers built from platform views
app/src/test/java/         JVM unit tests (downloader, tar extractor, proot argv/env, shell cd rules,
                           rootfs layout, command runner, troubleshooting log)
scripts/fetch-proot.sh     Fetches the pinned Termux proot packages and installs the four lib*.so files
docs/                      ARCHITECTURE.md, EXPRESSIVE-UI.md, FEASIBILITY.md
.github/workflows/android.yml   CI: fetch proot, tests, APK builds, APK content check
```

## Feedback

Open an issue on this repository. The quickest way to give useful details: reproduce the problem
in the console, then go back, tap **Save log file…** in the *Troubleshooting* card on the home
screen and attach the saved text file. It already contains the phone model, Android version,
RAM, page size, the state of the rootfs and proot files, the install status, and the last
console command with its exit code and output. If a command fails, run it again right before
saving so it is the "last console command". Please do not paste personal data from inside Arch.

## License

Amity is free software under **GPL-2.0-or-later** — see [LICENSE](LICENSE). The bundled proot
(5.1.107.106, the Termux fork of proot) is GPL-2.0-or-later, libtalloc is LGPL-3.0-or-later and
libandroid-shmem is under a 3-clause BSD licence; all three are fetched from the Termux
repository as prebuilt aarch64 packages by `scripts/fetch-proot.sh`. The Arch Linux ARM rootfs
is downloaded from Arch Linux ARM mirrors and is not redistributed by this project. Full
attributions and source links: [NOTICE.md](NOTICE.md).
