# Amity

**OpenHarmony programs on Android, natively or in a QEMU virtual machine.** A developer preview
that pulls a pinned OpenHarmony release from GitHub, verifies it on the device, runs individual
programs through a native engine, and boots the full desktop with a bundled QEMU engine.

> [!IMPORTANT]
> **This is a QEMU VM running with TCG software emulation. It is NOT native execution.**
> OpenHarmony does not run on your phone's kernel or hardware directly — QEMU emulates a
> generic `virt` ARM64 machine and OpenHarmony boots inside it. No root, no flashing, no
> changes to Android.

**Status:** `0.2.0-alpha.9` — early developer preview. **Two engines.** The **native engine**
runs individual OpenHarmony programs (the shell, iptables, resize2fs) directly on the phone's
CPU, with no QEMU. The **virtual machine** is still the only engine that boots the OpenHarmony
desktop, and it is QEMU/TCG — not native. Native OpenHarmony boot has not been achieved.

`0.2.0-alpha.9` fixes the crash that alpha.8 still had on a real phone (OnePlus CPH2747,
Android 17). Alpha.8 got rid of the SIGSYS (159) kill, but the process then died with
**exit 139 (SIGSEGV)** before printing a single trap line. Cause: the OpenHarmony musl loader
takes over the thread pointer (`TPIDR_EL0`) in its second stage, *before its first syscall*.
The shim's SIGSYS handler used bionic's `vsnprintf` and `syscall` to trace the trap, and
those read bionic's thread pointer from `TPIDR_EL0` — now musl's TLS — and segfaulted on the
very first line of the handler. The handler now switches `TPIDR_EL0` back to the shim's own
TLS while it runs and hands the guest's value back unchanged before returning. **Awaiting the
phone result** for alpha.9.

`0.2.0-alpha.8` fixed the earlier SIGSYS (159) kill: the arm64 kernel returns from a signal
handler through the **vDSO** trampoline (`__kernel_rt_sigreturn`), and the shim's seccomp gate
had trapped that `rt_sigreturn` like a guest syscall. The gate now lets the kernel vDSO range
through as well, prints it at startup, and with `OHSHIM_VERBOSE=1` logs each of the first 250
trapped syscalls and its result.

`0.2.0-alpha.7` was the **native backend + Material 3 Expressive UI** release:

- **Native backend (M2 groundwork):** a new `NativeBackend` drives the native engine. It reads
  each program's ELF `DT_NEEDED` chain out of `system.img`, copies the program and every
  shared library it needs into the private guest root, then runs it through `ohshim`.
- **Native console:** a new screen (`NativeActivity`) runs the shell (its builtins),
  `iptables --version` and `resize2fs -V`, or a typed `/system/bin` program, one guest
  program per run, with output shown in the app. **This is not OpenHarmony booting**: init,
  system services, graphics and apps still need the VM; a guest program cannot yet start a
  second guest program (`execve` emulation is future M2 work). `toybox` is not offered
  because this image lacks the crypto/SELinux libraries it needs.
- **Material 3 Expressive redesign (no AndroidX):** the custom UI toolkit now uses dynamic
  wallpaper colour on Android 12+, tonal surfaces, a shape scale (36 dp heroes, 28 dp cards,
  pill buttons), emphasised display/headline type, springy press and staggered entrance motion.
  See [docs/EXPRESSIVE-UI.md](docs/EXPRESSIVE-UI.md).
- **Research notes:** what iDroid and newer native-userland projects (yndronix, Husk,
  tryparch, burrow) do, and what Amity's next M2 step is, are recorded in
  [docs/NATIVE-RUNTIME.md](docs/NATIVE-RUNTIME.md) §6.1.

`0.2.0-alpha.6` was a **VM speed** release. On a physical arm64 phone the VM runs but is very
laggy (user report, 28 December 2026), and the phone's GPU cannot change that: the bundled QEMU
11.1.3 engine is built **without OpenGL or virglrenderer** (it links only `libc`, `libm`, `libdl`,
and answers `OpenGL support was not enabled in this build of QEMU`), so there is no GPU option
to switch on — using the Adreno GPU would need a different QEMU build with a host GL/EGL
backend, a separate project. What alpha.6 does instead is turn on the speed levers that exist
inside TCG and make them adjustable on the home screen:

- **Multi-threaded TCG with a 512 MB translation cache:** `-accel tcg,thread=multi,tb-size=512`
  (QEMU's default cache is 32 MB). Previously the `-accel` value was plain `tcg`.
- **Write-back disk caching:** the three writable disks (`sys_prod`, `chip_prod`, `userdata`)
  use `cache=unsafe`, so guest flushes no longer force a host fsync on every database commit.
  Data still goes through the host page cache; only an Android crash or power loss can lose
  the last writes.
- **CPU cores setting:** vCPUs can now be chosen (Auto, 2, 4, 6 or 8; Auto is the previous rule,
  min(4, cores)). More vCPUs give OpenHarmony's many services more TCG threads.
- **Lighter display option:** `540 x 960` added to the display choices — the guest renders in
  software inside the emulated CPU, so fewer pixels is a direct speed-up.
- The *Virtual machine* card now states plainly that GPU acceleration is not available in this
  engine, and its log line records the TCG mode, cache size, display, memory and vCPU count.

`0.2.0-alpha.4` added the first step of the native route (M1 prototype) and the troubleshooting
log export. Its first hardware run (user's arm64 phone, 28 December 2026) materialised the guest
root and the save-log button produced a full log, but the native test itself reported
**Native test failed, exit code 139 (SIGSEGV), no output**. The cause was in `ohshim`: it copied
each ELF segment into memory *after* giving it its final read-only/executable protections, so
the first copy into the code segment faulted, and its stdout was fully buffered (a pipe) so the
crash swallowed every line it had printed. `0.2.0-alpha.5` fixes both: the shim now maps the
whole image read-write, copies the segments, and only then applies the segment protections; and
its output is unbuffered, so any future failure leaves its `ohshim:` trace in the saved log.

- **Run native test (milestone M1 of the native route, prototype):** reads one unmodified
  OpenHarmony musl program out of the installed `system.img` — the system shell,
  `/system/bin/sh -c "echo hello from OpenHarmony musl"` — and runs it directly as a child of
  Amity, with no QEMU and no CPU emulation. The bundled `ohshim` (`native/ohshim/ohshim.c`,
  `libohshim.so`) maps the guest ELF and its musl interpreter into its own memory, traps every
  guest syscall with a `SECCOMP_RET_TRAP` filter and re-issues it through the `SIGSYS` handler,
  rewriting absolute guest paths into a private guest root built from `system.img` by a pure-Java
  ext4 reader. It runs **that one guest binary only**; OpenHarmony's init, services, graphics and
  apps do not run this way yet. **Not confirmed on a phone yet** — the alpha.4 run crashed, and
  the alpha.5 fix is awaiting its first hardware result.
- **Save log file (troubleshooting):** one text file with the app version, device details, the
  last gate check and native test (verdict, exit code, full output) and the QEMU log tail, saved
  where you choose through Android's file picker (plus a copy in
  `Android/data/com.amity.app/files/logs/amity-log.txt`). Nothing is uploaded. Confirmed on the
  user's phone with `0.2.0-alpha.4` (its log is how the exit-139 bug above was found).
- Still in: the **syscall gate check** (M0), which on a physical arm64 phone with
  `0.2.0-alpha.3` reports **Gate works inside Amity's sandbox** (exit code 0, `ohgate: ALL OK`,
  user report, 28 December 2026), and the bundled QEMU VM, which boots as far as the
  OpenHarmony splash screen on that phone. Reaching the guest desktop has not been confirmed.
  The maintainers have not run the app, the probes or the VM on arm64 hardware themselves; the
  upstream image does not claim to be boot-tested either (details below).

---

## What it is

- A small, dependency-light Android app (plain Java, minSdk 28, arm64-v8a only) with no AndroidX.
- **Fetches from GitHub:** at runtime it checks the release's `SHA256SUMS`, downloads the
  pinned OpenHarmony image (about 1.06 GB) with resume support, verifies its SHA-256 on the
  device, and unpacks it safely (about 4.84 GB, 2,398 files).
- **Runs it:** a foreground service starts a bundled QEMU 11.1.3 (`qemu-system-aarch64`,
  arm64-v8a) with the same machine and devices as the upstream launcher, then the app connects
  to QEMU's local VNC socket and shows the framebuffer with touch and keyboard input.
- **Probes the native route (M0):** **Run gate check** starts `libohgate.so`, a tiny arm64 probe,
  as Amity's own child process so it inherits the app's seccomp filter and SELinux domain. The
  probe traps syscalls made from its guest code section with `SECCOMP_RET_TRAP`, re-issues them
  from the `SIGSYS` handler and compares a guest `getpid` with the host's. This tests the
  mechanism only; it does not run OpenHarmony natively.
- **Runs OpenHarmony programs without the VM (native engine, M1 test + M2 groundwork):**
  **Open native console** runs one guest program at a time through `libohshim.so`: the shell
  (`/system/bin/sh -c "echo hello from OpenHarmony musl"`), its builtins, `iptables --version`,
  `resize2fs -V`, or a typed `/system/bin` program. The backend extracts the program's
  `DT_NEEDED` library chain from `system.img` first. **Run the M1 acceptance test** is the
  original one-line hello check. One guest program per run — no OpenHarmony services, no
  desktop; the VM is still how OpenHarmony boots.
- **Material 3 Expressive UI:** dynamic colour from the wallpaper on Android 12+, tonal
  surfaces, large rounded shapes, pill buttons, emphasised type and spring motion — built from
  platform views only, no AndroidX or Compose. See [docs/EXPRESSIVE-UI.md](docs/EXPRESSIVE-UI.md).
- **Saves a troubleshooting log:** **Save log file…** collects app version, device details, the
  last gate/native results and the QEMU log tail into a text file you choose where to save.
- **Tells the truth:** the UI labels the VM as `QEMU VM / TCG · NOT NATIVE` and explains what
  is and is not emulated.

### What actually runs where

| Piece | Where it comes from | When | What it is |
| --- | --- | --- | --- |
| Amity app | This repository (GPL-2.0) | Built from source / Releases APK | Android UI, downloader, extractor, VNC client |
| QEMU engine | [Qemu_Android](https://github.com/OakHerculesTurkey/Qemu_Android) `v0.2.1` | Fetched at **build** time by `scripts/fetch-engine.sh`, bundled in the APK | `qemu-system-aarch64` 11.1.3 for Android arm64, shipped as `lib/arm64-v8a/libqemu-system-aarch64.so` |
| QEMU keymaps | Same release | Bundled in the APK | 34 keymap tables, extracted to app storage on first run |
| ohgate probe | This repository (`native/ohgate/ohgate.c`, GPL-2.0) | Built at **build** time by `native/build-ohgate.sh`, packaged in the APK | Static arm64 test program for the M0 gate check, shipped as `lib/arm64-v8a/libohgate.so` and run only when you tap **Run gate check** (not OpenHarmony) |
| ohshim | This repository (`native/ohshim/ohshim.c`, GPL-2.0) | Built at **build** time by `native/build-ohshim.sh`, packaged in the APK | Static arm64 native engine, shipped as `lib/arm64-v8a/libohshim.so`. Run by the **native console** and **Run the M1 acceptance test**: it maps one guest program and its musl loader from the installed `system.img` and forwards its syscalls (not OpenHarmony's services) |
| OpenHarmony image | [harmony-contrib/ohos-qemu](https://github.com/harmony-contrib/ohos-qemu) `v20261213`, `openharmony-qemu-arm64-arm64_virt-phone.tar.gz` | Downloaded on the **device** from GitHub when you tap setup | OpenHarmony 7.0 (Release baseline) arm64 phone image: kernel, ramdisk, updater, system, vendor, sys_prod, chip_prod, userdata |

QEMU is a real, executed Linux binary; the guest CPU is emulated by QEMU's TCG interpreter.

## Verified so far — and what is not

| Check | Result |
| --- | --- |
| JVM unit tests (`./gradlew testDebugUnitTest`) | **54 / 54 pass** — ELF64 dependency parsing, native-console command parsing, native backend presets; downloader resume, retry, HTTP 416 recovery, checksum parsing; tar extraction safety (traversal, escaping symlinks, long names, hard links); QEMU argv, drive order, kernel cmdline; RFB 3.3/3.8 client sessions; modifier-key state; gate-check verdicts (ALL OK line, refused, killed by SIGSYS, missing probe, output cap); native-test verdicts (hello line, refused, SIGSYS, missing shim/guest root); troubleshooting-log layout |
| Debug and release APK build | **Pass**; release APK is signed with the Android debug key (see below) |
| Native library extraction (alpha.7) | Verified on the desktop JVM against the real pinned `system.img`: `resize2fs` materialised with `libext2fs.z.so`, `libext2_com_err.z.so`, `libext2_e2p.z.so` and `libc.so`; `iptables` with `libc.so`; a scan found 20 runnable `/system/bin` binaries. Execution of the new console presets still has to be confirmed on the phone. Phone reports (OnePlus CPH2747, Android 17): alpha.7 — gate check `WORKS`, M1 shim entered the guest then died with SIGSYS (159); root cause found (vDSO signal-return trampoline trapped by the gate) and fixed in alpha.8. Alpha.8 — entered the guest, then died with SIGSEGV (139) before any trap line; root cause found (handler used bionic TLS after OpenHarmony musl had overwritten `TPIDR_EL0`) and fixed in alpha.9; alpha.9 still needs its phone run |
| APK content | Verified: probe (`lib/arm64-v8a/libohgate.so`), shim (`lib/arm64-v8a/libohshim.so`) and engine binary present, 34 keymaps, `extractNativeLibs=true`, arm64-v8a only, expected permissions and foreground-service types |
| App launch and home screen | **Pass** — on an Android 15 (API 35) x86_64 emulator with ARM translation (that run is how the startup crash in `0.1.0-alpha.1` / `0.2.0-alpha.1` was found and confirmed fixed), and on a physical arm64 phone running `0.2.0-alpha.2` (user report, 28 Dec 2026) |
| Gate check result | **Pass on a physical arm64 phone** (user report, 28 Dec 2026): with `0.2.0-alpha.3` the probe installed its `SECCOMP_RET_TRAP` gate inside Amity's app sandbox without root, trapped and forwarded guest write/getpid/getuid/unused, guest getpid equalled host getpid, host getpid was untrapped, the unknown syscall returned `-ENOSYS`, and the card reported *Gate works inside Amity's sandbox* (exit code 0, `ohgate: ALL OK`, 4 traps). `0.2.0-alpha.2` had shown the same passing checks but misreported them as failed because its total expected 5 traps. On the x86_64 emulator the arm64 probe is executed through ARM translation and dies inside the translator (exit 139, no output), which says nothing about a real phone |
| Running on a physical arm64 phone | **Partially verified** (user report, 28 Dec 2026): `0.2.0-alpha.2` installs, opens, runs the gate check, and the bundled QEMU VM starts and shows the OpenHarmony splash screen. Reaching the guest desktop has not been confirmed |
| Native test (M1, `ohshim`) | **Not confirmed on a phone yet.** First hardware run (user's arm64 phone, `0.2.0-alpha.4`): the guest root was materialised from `system.img` on the device, but `ohshim` died with SIGSEGV (exit code 139) and printed nothing — it copied ELF segments into mappings that were already read-only/executable, with fully buffered stdout. `0.2.0-alpha.5` maps the image read-write, copies, then applies protections, and unbuffers stdout; that fix is cross-compiled and reviewed here but cannot be executed on the build machine or the x86_64 emulator (arm64 binaries die in ARM translation), so the next result must come from an arm64 phone. The ext4 reader's output was checked byte-for-byte against the real pinned image on a desktop JVM (hashes of `/system/bin/sh`, `/lib/ld-musl-aarch64.so.1` and the loader config files matched) |
| Troubleshooting log | **Confirmed on the user's phone with `0.2.0-alpha.4`**: the exported log carried device details, image marker, guest-root listing, gate and native results (verdict, exit code, output) and the QEMU log tail |
| OpenHarmony reaching the desktop / touch / keyboard input in the guest | **Not verified** |
| Upstream image "boot tested" | **No.** The image's own manifest sets `new_package_boot_tested`, `runtime_behavior_tested` and `first_artifact_behavior_gate_passed` to `false`, and the ohos-qemu README says runtime validation for the migrated source graph is deferred |
| Speed | **Expect it to be slow.** Upstream's README states that on Linux x86_64 "TCG is too slow for a reliable standard-system boot" and asks for KVM. Android apps cannot use KVM, so Amity is TCG-only. A first boot may take many minutes or fail |

If you have an arm64 phone, trying it and reporting what happens (with the log from the VM
screen) is the most useful contribution right now. See [Feedback](#feedback).

## Requirements

- An **arm64-v8a** Android phone on **Android 9 (API 28) or newer**. Other ABIs are refused.
- **6 GB RAM or more** recommended. The VM gets 1.5–4 GB depending on device RAM (see *VM settings*).
- **About 6 GB of free storage during setup** (1.06 GB archive + 4.84 GB unpacked image, counted
  together with any partial download). After setup the archive is deleted, leaving about 4.9 GB.
- A stable connection to GitHub for the download. No root, no unlocked bootloader, no ADB.

## Install and first run

1. Download the latest `amity-0.2.0-alpha.9.apk` from the [Releases](../../releases) page and install it
   (you will need to allow installing unknown apps for your browser/file manager).
2. Open Amity. The home screen shows what your device can do and any warnings. Optional: tap
   **Run gate check** in the *Syscall gate check* card. It takes a moment and reports either
   *Gate works inside Amity's sandbox* (the card also shows the probe's own lines), *The sandbox
   refused the gate*, or why the check failed. No root or extra setting is needed for this check.
3. Tap **Download & set up OpenHarmony**. Keep the app running in the background; a notification
   shows progress. Amity fetches `SHA256SUMS` from the release, confirms it still names the hash
   pinned in this build, downloads, verifies SHA-256, and unpacks. A failed download can be
   resumed; a failed checksum deletes the archive and starts clean.
4. Tap **Start OpenHarmony**. A foreground notification appears and the VM screen opens.
   The display connects when QEMU opens its VNC socket; OpenHarmony itself may take a long time
   to reach its first screen under TCG.
5. If something goes wrong, the VM screen shows the QEMU log tail and offers **Retry** / **Start**
   / **Stop**.
6. Optional, native engine: once the image is installed, tap **Open native console** in the
   *Native engine* card. Try **Shell hello**, **iptables: version** or **resize2fs: version**,
   or type a `/system/bin` program. Each run starts one guest program without QEMU and shows
   its output; it does not boot OpenHarmony. **Run the M1 acceptance test** in the same card is
   the original hello-line check.
7. If you want to report a problem, tap **Save log file…** in the *Troubleshooting* card and
   attach the saved text file to an issue. It contains the app version, device details, the last
   gate check and native test, and the QEMU log tail.

### Controls on the VM screen

- **Touch mode** (default): the finger is the mouse — tap to click, drag to drag, long-press
  for right-click.
- **Pad mode** (`Pad off` / `Pad on`): relative pointer — drag to move, tap to click,
  two-finger tap for right-click.
- **Pinch** zooms the display; two-finger drag scrolls (or pans when zoomed in).
- **Keys** opens the Android keyboard and an extra-keys row: Esc, Tab, Ctrl, Alt, Shift, Del,
  Enter, arrows, Home, End, PgUp, PgDn. Ctrl/Alt/Shift can be tapped once (one-shot) or tapped
  twice (locked).
- **Hide** collapses the controls; the small **Controls** handle brings them back.
- **Stop** shuts QEMU down. Leaving the VM screen does **not** stop the VM; use the notification.

### VM settings

On the home screen you can choose:

- **Memory:** Auto, or 1536–4096 MB. If Android kills QEMU on a low-memory phone, pick a
  smaller size.
- **Display:** 720×1280 (default), 800×1280, 800×500, 1280×720, or 540×960 (fewest pixels —
  lightest for the guest's software renderer).
- **CPU cores:** Auto (up to 4, the earlier fixed rule), 2, 4, 6 or 8 vCPUs.

All boots use multi-threaded TCG (`thread=multi`), a 512 MB translation-block cache and
write-back caching on the writable disks (see `QemuCommand.java`); there is no switch for those
because they are always on. Some ROMs enable a "phantom process killer" that stops child
processes; the device card warns you and names the Developer options setting to turn off.

### Why the VM is slow, and why there is no GPU switch

- **TCG is a software CPU.** QEMU translates guest instructions block by block on the phone's
  CPU; the app sandbox has no KVM, so a guest is inherently many times slower than native.
- **No GPU acceleration is possible with the bundled engine.** In 0.2.0-alpha.6 the QEMU binary
  (`Qemu_Android` v0.2.1, QEMU 11.1.3) was inspected: its only shared-library dependencies are
  `libc`, `libm` and `libdl`, it contains no virglrenderer or EGL code, and it reports
  `OpenGL support was not enabled in this build of QEMU`. Its `virtio-gpu-gl` device is
  therefore unusable, and the VM cannot touch the phone's Adreno GPU. (The OpenHarmony image
  itself does ship Mesa/EGL/GLES libraries and a `virtio_gpu_dri` driver, so the guest side
  exists; the missing piece is a QEMU built with virglrenderer and an Android EGL host
  backend — and even then QEMU's VNC output path would need a readback step.)
- **What actually helps:** more vCPUs (up to the phone's cores), the larger translation cache,
  skipped host fsyncs, more RAM, and a smaller display. The home screen's *Virtual machine* card
  has these settings; the *Troubleshooting* log records which ones were used.

## Build from source

Prerequisites: JDK 17 or newer (JDK 21 tested), Android SDK with **platform `android-36.1`**
and **build-tools 36.1.0**, Git, and Bash + `curl`, `tar`, `sha256sum` (Git Bash works on Windows).
The build uses Android Gradle Plugin 9.5.3 and Gradle 9.6.0 (via the wrapper).

```bash
git clone https://github.com/skoped/amity.git
cd amity

# 1. Fetch the pinned QEMU engine and keymaps (verified by SHA-256; not stored in git).
#    On Windows use Git Bash: "C:/Program Files/Git/bin/bash.exe" scripts/fetch-engine.sh
scripts/fetch-engine.sh

# 2. Build the gate-check probe and the M1 shim, and package them as libohgate.so / libohshim.so
#    (needs an Android NDK, r26+; found via ANDROID_NDK_HOME or under <sdk>/ndk/). Without this
#    the APK still builds and the checks report "not in this build". On Windows use Git Bash.
native/build-ohgate.sh
native/build-ohshim.sh
mkdir -p app/src/main/jniLibs/arm64-v8a
cp native/ohgate/build/ohgate app/src/main/jniLibs/arm64-v8a/libohgate.so
cp native/ohshim/build/ohshim app/src/main/jniLibs/arm64-v8a/libohshim.so

# 3. Point Gradle at your Android SDK (or export ANDROID_HOME).
echo "sdk.dir=/path/to/Android/Sdk" > local.properties

# 4. Test and build.
./gradlew testDebugUnitTest assembleDebug
```

- Debug APK: `app/build/outputs/apk/debug/app-debug.apk`
- Release APK: `./gradlew assembleRelease` → `app/build/outputs/apk/release/app-release.apk`
- `scripts/fetch-engine.sh --force` re-downloads the engine. Set `AMITY_ENGINE_CACHE` to reuse a
  verified download.
- CI ([.github/workflows/android.yml](.github/workflows/android.yml)) runs the same steps:
  fetch engine, build the probe and shim into `libohgate.so` / `libohshim.so`, unit tests,
  `assembleRelease`, check that the APK carries all three native files, upload the APK
  artifact. A second job builds the probe and shim on their own.

**Signing:** the alpha release is **debug-signed**. Anyone can rebuild it from this repository.
Replace the signing configuration with a real keystore before distributing it more widely.

## How it works

```
MainActivity ──► SetupService (foreground, dataSync)
                  │ 1. fetch SHA256SUMS, compare with pinned hash
                  │ 2. resumable download  → files/downloads/<asset>.part
                  │ 3. SHA-256 verify, secure tar.gz extraction → files/ohos-staging
                  │ 4. move image root → files/ohos-image, write .amity-ready marker
                  │ 5. delete archive + staging
                  ▼
                VmService (foreground, specialUse) ──► QEMU process (nativeLibraryDir/libqemu-system-aarch64.so)
                  │  argv: QemuCommand.build()        ├─ -vnc unix:files/run/vnc.sock
                  │  keymaps → files/qemu-share       ├─ -qmp unix:files/run/qmp.sock
                  │                                    └─ serial → files/run/serial.log
                  ▼
                VmActivity ──► LocalSocket (vnc.sock) ──► RfbClient ──► VncView (framebuffer, touch, keyboard)
```

More detail: [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md).

### Why not native?

Not because it is impossible. In December 2026 a developer demonstrated **Droidmony**, an
Android app that runs HarmonyOS 7.0 as an ordinary app directly on the phone's Linux kernel —
no VM, no root — using the same idea as the 2026 [iDroid](https://github.com/tiann/iDroid): a
user-space *syscall shim* that stands in for the parts of the guest kernel Android does not
provide. That is a large runtime project in its own right (Droidmony's source was not public
when this alpha shipped). Amity has started it: the gate check (M0) and the one-binary native
test (M1 prototype) are the first milestones, and the remaining milestones — `init`, system
services, display, launcher — are still future work. The QEMU VM is the working-today engine;
the research, the routes (syscall-shim runtime, hardware-virtualized AVF VMs, flashed device
ports) and a staged plan are in [docs/NATIVE-ROUTES.md](docs/NATIVE-ROUTES.md) and
[docs/FEASIBILITY.md](docs/FEASIBILITY.md).

## Known limitations (alpha)

- **Slow:** TCG software emulation only. No KVM/HVF, no GPU acceleration (the bundled QEMU is
  built without OpenGL/virglrenderer; see *Why the VM is slow* above).
- **No audio output:** the guest sees an ES1370 sound card, but QEMU is told to use no audio backend.
- **No camera, sensors, Bluetooth, telephony or Wi-Fi bridging.** Guest networking is QEMU user-mode
  (slirp) over the phone's connection, with the phone's DNS servers written to a resolv.conf.
- **No HDC / ADB port forwarding** to the guest (deliberately omitted).
- **No snapshots or suspend.** Stopping ends the VM; the image is reset by *Reinstall image*.
- **Display behaviour unverified on real hardware:** the controls/extra-keys row, soft keyboard
  overlay and immersive insets were written for phones but only compile-tested here.
- **16 KB page-size devices** may or may not run the prebuilt engine; the home screen warns if it
  detects one.
- **Image is large and pinned:** if upstream replaces the release files, setup stops safely and
  asks for a newer Amity build. A new image requires a code change in `AmityConfig`.

## Project layout

```
app/src/main/java/com/amity/app/
  MainActivity.java        Home screen: setup status, device report, VM settings, explanation
  SetupService.java        Foreground service: checksum gate, download, verify, extract, install
  VmService.java           Foreground service: starts QEMU, pumps logs, stops it
  VmActivity.java          VM screen: VNC display, top bar, extra keys, panels, reconnect
  LocalConn.java           Unix-socket connection to QEMU (adapted from Qemu_Android)
  core/                    AmityConfig, Downloader, TarExtractor, QemuCommand, ImageStore,
                           EngineAssets, DeviceReport, GateCheck, NativeGuest, Ext4Reader,
                           TroubleshootingLog, Setup, Vm, VmSettings
  ui/                      Ui helpers, VncView (framebuffer + touch/keyboard)
  vnc/                     RfbClient, Keysyms, Modifiers (adapted from Qemu_Android)
app/src/test/java/         JVM unit tests (downloader, tar extractor, QEMU argv, RFB, modifiers)
scripts/fetch-engine.sh    Pinned QEMU engine fetch/copy used by local builds and CI
docs/                      ARCHITECTURE.md, FEASIBILITY.md, NATIVE-ROUTES.md, NATIVE-RUNTIME.md
native/                    ohgate/ohgate.c: M0 probe; ohshim/ohshim.c: M1 syscall shim (static arm64, built with the NDK)
```

## Feedback

Open an issue on this repository. The quickest way to give useful details: reproduce the
problem, then tap **Save log file…** in the *Troubleshooting* card on the home screen and attach
the saved text file. It already contains the phone model, Android version, RAM, whether setup
completed, the last gate check and native test (verdict, exit code and output), and the QEMU log
tail. For the native test, the raw `ohshim:` lines in that log are what is needed most. Please
do not paste personal data from inside OpenHarmony.

## License

Amity is free software under **GPL-2.0-or-later** — see [LICENSE](LICENSE). The bundled QEMU
engine is GPL-2.0-or-later software from Qemu_Android; several VNC/input source files are adapted
from Qemu_Android; the OpenHarmony image is downloaded from ohos-qemu and is not redistributed by
this project. Full attributions: [NOTICE.md](NOTICE.md).
