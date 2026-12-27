# Can OpenHarmony run natively on Android? Feasibility notes

*Last updated 27 December 2026, after the Droidmony demonstration.*

Short answer: **native execution from an ordinary Android app is not ruled out, but it is a
syscall-shim runtime project of the same class as iDroid — not a toggle.** Amity's working
deliverable today is a QEMU virtual machine with TCG software emulation. This document explains
what would be needed for the native route and keeps the project's claims honest.

For the full investigation (Droidmony, iDroid's design, every route and a staged plan), see
[docs/NATIVE-ROUTES.md](NATIVE-ROUTES.md).
How iDroid's layers map onto OpenHarmony, and the first probe (`native/ohgate/`), are in
[docs/NATIVE-RUNTIME.md](NATIVE-RUNTIME.md).

## What "native" would mean

An installable app that runs OpenHarmony's own AArch64 binaries directly on the phone's CPU,
on top of Android's Linux kernel, without a virtual machine or CPU emulation — no root, no
flashing, no changes to Android. QEMU/TCG is emulation; this would not be.

## Two different projects called iDroid

Both come up whenever this question is asked, and they are not the same thing:

- **iDroid (2010–2012)** booted Android on early iPhones using a bootloader exploit and a
  ported Linux kernel. A per-device kernel and bootloader project; irrelevant here.
- **iDroid (2026)**, [tiann/iDroid](https://github.com/tiann/iDroid), runs unmodified iOS
  firmware userland **inside an ordinary Android app**, natively, with no root. Its shim,
  `ikernel`, traps every guest system call with a `seccomp` filter, answers the ones Linux
  does not provide (BSD syscalls, Mach IPC, IOKit, …), and lets the rest fall through to
  Android's kernel.

The 2026 iDroid is the relevant blueprint: it is the same idea the [Droidmony](#what-changed-in-december-2026)
author described as "the HarmonyOS version of iDroid".

## Why HarmonyOS / OpenHarmony can be approached this way

- HarmonyOS NEXT userland is musl-based and issues **Linux syscalls**; its libc is a musl fork.
- The HongMeng microkernel keeps **Linux ABI compatibility** through an ABI shim in the kernel
  (Chen et al., OSDI 2024), which is why, as the Droidmony author put it, "the same retail
  userland runs on Android's Linux kernel".
- For ordinary apps, HarmonyOS and same-generation OpenHarmony are ABI-compatible; HongMeng's
  native (non-Linux) syscalls are undocumented and reserved for system components.

So the guest's code is AArch64 machine code making Linux system calls, and the phone's kernel
is already Linux. **The shim only has to supply the difference.** That difference is not small:

| Guest expects | Android app reality |
| --- | --- |
| HDF (OpenHarmony's driver framework) kernel devices | No HDF on Android — HDI layers must be re-implemented over Android APIs |
| ashmem, OpenHarmony's flavour of binder | Android dropped ashmem for memfd; binder exists but OH's driver is modified |
| access-token IDs, RTG scheduling, hilog devices | Not present; must be emulated or ignored in user space |
| `/dev/*` nodes, `/proc`, `/sys` entries it creates | An app cannot write to `/`; paths must be rewritten into app storage |
| `mount`, `chroot`, namespaces, setuid | SELinux forbids these for `untrusted_app` |
| evdev input, DRM/GPU devices, ALSA | Hardware only through Android framework APIs or NDK |
| RenderService on Vulkan/GLES (musl-linked) | `Surface` + bionic-linked `libEGL`/`libGLESv2`/`libvulkan.so`; needs a libhybris-style bridge for GPU |

None of that requires root — iDroid shows the sandbox tolerates the `seccomp`-trap mechanism
and runs every guest process as a child of the app. But it does require a large pile of
emulation code, binaries shipped in `lib/arm64/` (Android's W^X only allows execution from
there), and the "stop restricting child processes" setting on Android 12+ for the guest's many
processes.

## What changed in December 2026

- **9 Dec 2026:** tiann/iDroid (GPL-3.0) appears; iOS boots to its Home Screen in an Android
  app. By 27 Dec it has ~22,000 stars and is at v0.12.0.
- **26 Dec 2026:** NarYuki publishes `harmonyos-dumo`, a catalogue of retail HarmonyOS
  5/6/7 firmware images and unpack tools.
- **27 Dec 2026:** NarYuki demonstrates **Droidmony** — "HarmonyOS 7.0 on Android as an ordinary
  app, no VM, no root… apart from a few system calls completely native… conceptually the
  HarmonyOS version of iDroid" — and says open source is "probably tomorrow" (28 Dec). It uses
  *retail HarmonyOS* userland, not OpenHarmony's open image, and its source was not public when
  this was written.

Amity has **not** implemented any of this. The research and a staged plan are in
[docs/NATIVE-ROUTES.md](NATIVE-ROUTES.md).

## What about hardware virtualization on newer phones?

Android's Virtualization Framework (AVF) exposes `android.system.virtualmachine` (API 34+,
`@SystemApi`) on devices with pKVM, Gunyah or GenieZone. A custom VM can run a guest OS with
hardware-virtualized CPUs — no TCG slowdown. Limits for Amity:

- the API is a system API; third-party apps need `MANAGE_VIRTUAL_MACHINE` and
  `USE_CUSTOM_VIRTUAL_MACHINE`, which can be granted for development with `adb shell pm grant`;
- it exists only on AVF-capable devices (mandatory for phones launching with Android 15+), and
  backends differ by SoC;
- it is still a virtual machine with a fixed virtual device set — not the phone's own GPU,
  modem or camera, and not "native".

It is a worthwhile **faster-VM** route (route B in NATIVE-ROUTES.md), not a native one.

## What a real native path would require

1. **Syscall-shim runtime in the app** (Droidmony/iDroid-style, route C) — the subject of
   NATIVE-ROUTES.md. Large, iDroid-class effort; needs a physical arm64 phone to develop and
   test; depends on bridging HDF/HDI hardware to Android APIs and on GPU bridging.
2. **Full device port flashed to the phone** (route D) — OpenHarmony kernel + HDF drivers + HALs
   for one specific phone, replacing Android. This is how OpenHarmony reaches new hardware
   (e.g. Oniro on Volla X23/Plinius via Halium + libhybris). Not an app; needs an unlocked
   bootloader; one device at a time.
3. **OEM / hypervisor integration** — a vendor shipping OpenHarmony as a guest with display,
   input and audio passthrough. Requires vendor cooperation.

## What Amity does instead

- **Today:** a QEMU VM using TCG. The app downloads the real, pinned OpenHarmony image from
  GitHub, verifies it on the device, and boots it with a bundled QEMU 11.1.3 arm64 engine.
  Installable, no root or flashing, and honest about being emulation.
- **Performance reality:** TCG is slow. Upstream's own ohos-qemu README asks for KVM and says
  TCG is too slow for a reliable standard-system boot. Android apps cannot use KVM, so Amity is
  TCG-only on every device today.
- **Next:** real-device verification of the alpha; then watch for Droidmony's source and audit
  it; then a native-runtime spike (loader + seccomp gate on a real phone) as described in
  NATIVE-ROUTES.md; AVF as a faster-VM experiment in parallel.

## Bottom line

| Approach | Native speed | Works from an APK today | Status |
| --- | --- | --- | --- |
| QEMU + TCG in-app (Amity) | No (emulated) | **Yes**, any arm64 Android 9+ | Implemented, developer preview, not yet device-verified |
| Hardware-virtualized VM (AVF) | Virtualized CPU — no TCG | Only with an adb-granted permission on AVF-capable devices | Research |
| Syscall-shim runtime (Droidmony / iDroid-style) | **Yes** | Demonstrated for retail HarmonyOS 7.0; source not yet public | Research; Amity has not built it |
| Full OpenHarmony device port (flashed) | Yes | No — replaces Android, per-device | Out of scope for an app |
| HAP app runtime (HOA-style) | Yes, HAP apps only | Yes | Not the OpenHarmony system |

Amity labels what it ships accurately: **QEMU VM / TCG · NOT NATIVE**.
