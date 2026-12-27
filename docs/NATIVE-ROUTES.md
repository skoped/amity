# Native execution of OpenHarmony on Android: routes and research notes

*Research notes, 27 December 2026. Status: investigation only — nothing in this document is
implemented in Amity yet. The follow-up design (iDroid's layers mapped onto OpenHarmony, and
the first probe) is in [NATIVE-RUNTIME.md](NATIVE-RUNTIME.md).*

## Short answer

It is **not impossible**, and the workarounds are real but not a setting you flip. On
27 December 2026 a developer demonstrated **Droidmony**: an Android app that runs retail
**HarmonyOS 7.0** on an ordinary phone's Linux kernel, as a normal app, with **no VM and no
root**. In the author's words, "apart from a few system calls it is completely native", and
"conceptually the HarmonyOS version of iDroid".

That is the same idea as the December 2026 [tiann/iDroid](https://github.com/tiann/iDroid)
(iOS running natively in an Android app through a syscall shim called `ikernel`), applied to
HarmonyOS. Droidmony had **not been released when this was written** — the author said "probably
tomorrow" (28 December 2026) for open source. Its mechanism, license and limits therefore cannot
be inspected yet, and nothing here should be read as a promise that it works on every phone.

So the honest position for Amity:

- **Today:** the QEMU VM with TCG is still the only working engine in this repository.
- **The real native path** is a *user-space kernel shim* packaged in the APK (Section 4) — a
  project of the same class as iDroid, not an afternoon workaround.
- **A useful middle step** exists: hardware-virtualized VMs through Android's AVF on some
  devices (Section 5, route B) — still a VM, but without TCG's slowdown.

---

## 1. Droidmony: what was actually shown and said

Source: [post by なり (@OpenHarmony810), 27 Dec 2026 14:19 UTC](https://x.com/OpenHarmony810/status/2137191751932936487)
and the author's replies in the same thread. The author is Narito Yuki
([GitHub: NarYuki](https://github.com/NarYuki)), who also published
[PS4-EDK2](https://github.com/NarYuki/PS4-EDK2) and [Dextop](https://github.com/NarYuki/Dextop).

| Statement (translated) | Original |
| --- | --- |
| "Droidmony, which lets you run HarmonyOS 7.0 on Android (coming soon). No more using DevEco's crappy emulator." | Android上でHarmonyOS 7.0を動かせるDroidmony（近日公開予定） devecoのクソエミュレータ使わなくて済む |
| "Running HarmonyOS as an ordinary Android app, with no VM and no root. Apart from a few system calls it is completely native, so with optimization it could even aim to beat Huawei's real devices. Conceptually it's the HarmonyOS version of iDroid." | VMもrootもなしで、HarmonyOSを普通のAndroidアプリとして動かしてます 一部のシステムコール以外は完全ネイティブなので、最適化次第ではHuaweiの実機超えも狙えるはず 思想的にはHarmonyOS版iDroid |
| "HongMeng itself is largely Linux ABI compatible, so HarmonyOS binaries already speak Linux syscalls. That's why the same retail userland runs on Android's Linux kernel. No separate Linux version needed, just a thin runtime for the Harmony-specific parts and what Android blocks." | (English in the original) |
| Asked "Open source when its released?" — "Probably tomorrow." | Probably tomorrow |
| Asked "camera works?" — "yessss". | yessss |

What the author had published *before* the announcement:

- [NarYuki/harmonyos-dumo](https://github.com/NarYuki/harmonyos-dumo) (created 26 Dec 2026): a
  list of sources for **retail HarmonyOS 5.0 / 6.0 / 7.0 firmware and full-disk images**
  (mainly the hu60.net forum, login needed) and the Python unpackers for HarmonyOS 5+ `update.bin`
  packages. Its README notes that HarmonyOS 5 (NEXT) has dropped AOSP and moved to an
  OpenHarmony-based format.
- As of 27 Dec 2026 a GitHub repository search for "Droidmony" returns nothing and the
  NarYuki account has no such public repository yet.

**Takeaway:** Droidmony appears to run an *unmodified retail HarmonyOS userland* (obtained from
firmware dumps, not from a Huawei-sanctioned download) inside an Android app. It is not
OpenHarmony's open-source image, and "HarmonyOS 7.0" here is Huawei's proprietary build.

---

## 2. Why this can work at all: the guest already speaks Linux

Three facts make the approach plausible for HarmonyOS/OpenHarmony in a way it is not for, say,
a completely foreign kernel:

1. **HarmonyOS NEXT userland is musl-based and issues Linux syscalls.** Its libc is a musl fork
   with the usual Linux syscall wrappers, and `/proc` behaves like Linux
   ([Promon analysis of HarmonyOS NEXT](https://promon.io/security-news/harmonyos-next)).
2. **The HongMeng microkernel keeps Linux ABI compatibility on purpose.** The OSDI'24 paper by
   Chen et al., *"Microkernel Goes General: Performance and Compatibility in the HongMeng
   Production Microkernel"*, describes an "ABI-compliant shim" in the kernel that redirects
   Linux syscalls to the appropriate OS services, and says the system "can run complex
   frameworks like AOSP and OpenHarmony". The author's remark that "HongMeng is largely Linux
   ABI compatible" is consistent with that design.
3. **For ordinary apps, HarmonyOS and OpenHarmony of the same generation are ABI-compatible.**
   HongMeng's *native* syscalls (SVC with a non-zero immediate) exist but are undocumented and
   effectively reserved for system components and kernel modules (see the community analysis at
   [kunagisa.moe, 16 Dec 2026](https://kunagisa.moe/2026/12/16/about-hmk-design-and-abi/)).

So no CPU emulation is needed: the guest's binaries are AArch64 machine code that makes Linux
system calls. On an Android phone the kernel is already Linux. **The shim's job is only the
difference** — the Harmony-specific services and whatever Android's sandbox refuses to give an
app.

OpenHarmony's own standard system is the mirror image of this: it runs on a Linux kernel
(5.10 or 6.6, **not** vanilla mainline) with its own patches — binder IPC, ashmem, HDF
(its driver framework), access-token IDs and RTG scheduling (see the Oniro team's FOSDEM 2026
slides, *"Bringing OpenHarmony to Phones"*). A retail HarmonyOS build was compiled for the
HongMeng kernel, which is why its "kernel-specific" needs are mostly HongMeng services; an
OpenHarmony build expects those Linux-kernel patches instead.

---

## 3. The reference implementation: iDroid's `ikernel` (2026)

[tiann/iDroid](https://github.com/tiann/iDroid) (GPL-3.0) is the working open-source proof that
this class of runtime can be delivered from an ordinary app. It runs unmodified iOS firmware
userland on Android's arm64 kernel with no root. Its design documents (`docs/architecture.md`,
`docs/contracts/substrate.md`) are the best public blueprint for an OpenHarmony equivalent.

| Piece | How iDroid does it |
| --- | --- |
| Loader / shim | `ikernel`, a static C++20 arm64 binary, shipped in the APK as a native library under `lib/arm64/`. It maps the firmware's dyld shared cache and target executable, then enters guest code. |
| Syscall gate | A `seccomp` filter with `SECCOMP_RET_TRAP`, installed with `SECCOMP_FILTER_FLAG_TSYNC` after `PR_SET_NO_NEW_PRIVS`, keyed on the instruction address of guest `svc` instructions. Each trap becomes a `SIGSYS` with the full register state, which `ikernel` answers. |
| What it must emulate | Everything XNU provides that Linux does not: BSD syscalls, Mach traps, Mach IPC/MIG, `kqueue`/`kevent`, the pthread workqueue, IOKit. |
| Processes | Every guest process is a real Linux process created by `fork`; shared kernel state lives in one shared-memory arena. |
| "Hardware, described not emulated" | The IOKit registry is generated from the phone's own device tree; touch/buttons/sensors are HID event services; display draws into a framebuffer (software) or Metal runs on Vulkan (GPU path: `reims-vgpu` + `metal2vulkan`); audio goes through iDroid's own guest audio driver. |
| App's role | The Android app starts the guest, presents the screen, plays audio. Guest processes are children of the app process, inside its sandbox. |
| Constraints it lives with | Android app seccomp filter and SELinux still apply; **executables can only run from `lib/arm64/`** (W^X); no root, no capabilities, no `ptrace`; no device nodes — hardware reaches the guest over app-side links. |
| Requirements | arm64 with LSE atomics; Linux 5.13+ (5.10 GKI with PAC backport, 4.19 without PAuth); Android 11+; a supported GPU for the accelerated path; 6 GB RAM (8 recommended); ~50 GB storage for the iOS system. |

Scale and maturity: the repository was created on 9 December 2026, is at version 0.12.0
(22 December), and by 27 December had about 22,000 stars and 2,500 forks, with roughly 7.5 MB
of C++ source bytes. It is a large, fast-moving, dedicated project — not a weekend hack.

---

## 4. What an Amity-native runtime (Droidmony-style) would have to build

Assuming the goal is *OpenHarmony 7.0's own userland running directly on the phone's kernel
inside Amity*, not retail HarmonyOS. Think of it as writing the OpenHarmony-side equivalent of
`ikernel`: a program that plays the role of "the OpenHarmony kernel plus phone hardware" for
the guest.

### 4.1 Guest source

- **OpenHarmony 7.0 image** (the one Amity already downloads and verifies) is the clean option:
  open source, musl userland, already pinned. It targets a generic `virt` machine, so its
  hardware-facing parts are HDF/HDI drivers for virtio devices — those would be replaced by
  Android-API bridges (4.4).
- **Retail HarmonyOS firmware** (what Droidmony uses) is Huawei's proprietary software. It
  cannot be bundled or redistributed by an open-source repo, and sourcing it is legally murky.
  Amity should not depend on it.

### 4.2 The shim binary and the syscall gate

- A static arm64 loader/shim packaged in `lib/arm64-v8a/` (the only place an app may execute
  binaries from — Android's W^X; Amity already uses this for QEMU).
- Same core mechanism as iDroid: `seccomp` filter with `SECCOMP_RET_TRAP` for guest code
  ranges → `SIGSYS` → shim decides: pass through to Android's kernel, or emulate.
- Guest processes become children of Amity's process. Android's *phantom process killer*
  (Android 12+) will need the same "stop restricting child processes" developer setting the
  QEMU path already warns about.

### 4.3 The OpenHarmony kernel surface that Android does not provide

This is the real "annoying workarounds" list. Each item is something the guest expects from its
Linux kernel that an Android app cannot have as-is:

| Guest expects | Android reality | Shim approach |
| --- | --- | --- |
| **HDF** kernel drivers / device nodes (`/dev/hdf*`, device-manager) | No HDF kernel drivers exist on Android | Replace the HDI/HDD layer with shims that call Android APIs (4.4); this is the bulk of the work |
| **ashmem** and **binder** | Modern Android kernels dropped ashmem for memfd; `/dev/binder` exists and apps may open it, but OpenHarmony's binder driver has its own modifications (access tokens, scheduler policy) | Emulate ashmem with memfd/shared memory and intercept the ioctls; for binder, first test whether OH's `libipc` works against Android's binder driver, otherwise emulate the needed IPC in user space |
| **access-token IDs**, RTG scheduling, hilog/hievent | Not present / not privileged | Provide token values in user space; RTG is a performance feature and can be a no-op; hilog is user-space |
| **`/proc`, `/sys`, `/dev` entries** (e.g. `/dev/hilog`, `/dev/binder`, `/dev/ashmem`) | An app cannot create files at `/` | The shim redirects guest absolute paths into the app's private directory or to emulated devices (a proot-like path layer) |
| **mount, chroot, namespaces, setuid** | SELinux forbids all of these for `untrusted_app` | The same path-rewriting layer stands in for mounts/chroot; guest UIDs are virtualised in the shim |
| **`/dev/input/*`** (multimodal input reads evdev) | No access to input devices | Synthesise input events into the guest's input stack from Android `MotionEvent`/`KeyEvent` |
| **display/GPU**: RenderService → Vulkan/OpenGL ES through HDI | An app gets a `Surface` and bionic-linked `libEGL`/`libGLESv2`/`libvulkan.so` | First: software rendering into a framebuffer copied to the `Surface`. Later: a libhybris-style bridge so musl-built OpenHarmony graphics libraries can call Android's bionic-built GPU libraries (the musl↔bionic problem the Oniro/Volla port and HOA's `libb.so` already face) |
| **audio, camera, sensors, location, battery, network state** | Only through Android framework APIs / NDK | Android-to-HDI service bridges, the same idea as iDroid's HID/audio services; camera is the hardest of these |

Note what is *not* needed: no CPU emulation and no instruction translation. The guest's AArch64
code runs on the phone's cores.

### 4.4 Effort picture

- iDroid-class project. The long poles are the HDI/hardware bridges and GPU acceleration;
  a CPU-rendered "boots to the OpenHarmony launcher" demo would be the first milestone.
- Nothing here can be verified in this workspace: there is no arm64 Android device here, and
  Android's SELinux/seccomp/W^X behaviour only shows itself on a real phone.
- Everything depends on details that only a device test (or Droidmony's source) can settle:
  whether OH's binder calls are accepted by Android's binder driver, how much of HDF is
  user-space in the 7.0 image, which OpenHarmony services refuse to start without device nodes.

---

## 5. All the routes, compared

| Route | CPU runs natively? | Available from an APK? | Effort | Status / evidence |
| --- | --- | --- | --- | --- |
| **A. QEMU VM + TCG** (Amity today) | No — interpreted | Yes, any arm64 Android 9+ phone | Done | Working alpha in this repo; slow; on-device boot still unverified |
| **B. Hardware-virtualized VM via AVF** | Virtualized on the phone's CPU (pKVM / Gunyah / GenieZone) — no TCG | Yes **with an adb-granted permission** on AVF-capable devices | Medium | AOSP `android.system.virtualmachine` API (Android 14+), `@SystemApi`; `MANAGE_VIRTUAL_MACHINE` is restricted but can be granted with `adb shell pm grant` for development; custom VMs need `USE_CUSTOM_VIRTUAL_MACHINE`; AVF is mandatory on devices launching with Android 15+. Backends differ by SoC. Still a VM with a fixed virtual device set — GPU acceleration is the open question. |
| **C. Syscall-shim native runtime** (Droidmony / iDroid-style) | **Yes** | Yes (normal app, no root) | Large — iDroid-class | Droidmony demoed 27 Dec 2026 running retail HarmonyOS 7.0; source "probably tomorrow"; iDroid (iOS) open source since 9 Dec 2026. Not implemented in Amity. |
| **D. Flashed native port** | Yes | No — replaces Android, needs unlocked bootloader, per-device kernel/HAL | Large, per device | Oniro boots natively on Volla X23 / Plinius via Halium chain-load + libhybris (cellular works on Plinius); `hmos2sweet` ports HarmonyOS 5 to the Redmi Note 10 Pro; 2023 community ports of OpenHarmony 3.2 to Xiaomi Mi 6, OnePlus 6T, Poco F1. Not an app. |
| **E. HAP app runtime on Android** (HOA, Harmoid) | Yes, for HAP apps only | Yes | Large | [harmony-on-android/HOA](https://github.com/harmony-on-android/HOA): runs individual OpenHarmony HAP apps on Android through ArkUI-X + a musl ABI bridge. Not the OpenHarmony system/desktop. |
| **F. "Lightweight space" apps** (MMSpace) | Unknown — README calls the spaces "virtual machines"; ships a 526 MB APK with OpenHarmony 7.0 | Yes; needs "stop restricting child processes" on Android 12+ | — | Closed/undocumented mechanism, no license stated in its repo; not a foundation for an open-source build. |

---

## 6. Suggested plan for Amity

1. **Now — keep shipping the VM.** The QEMU/TCG alpha is the only thing that runs today.
   Real-device testing of the alpha is the top priority regardless of route.
2. **When Droidmony's source drops — audit it before building on it.** Check: license; whether
   it runs *retail HarmonyOS* images only or OpenHarmony too; exactly which "Harmony-specific
   parts and what Android blocks" its runtime implements; how it gets graphics and camera; which
   Android permissions/settings it needs; whether it is arm64-only.
3. **Then — a native-runtime spike in Amity** (route C; the design is in
   [NATIVE-RUNTIME.md](NATIVE-RUNTIME.md), and the first probe is `native/ohgate/`), in this order:
   - Package a tiny loader in `lib/arm64-v8a/` that runs a handful of OpenHarmony 7.0 musl
     binaries with a `SECCOMP_RET_TRAP` gate and nothing else (pass-through syscalls only).
     Proves the sandbox permits the iDroid mechanism on real phones.
   - Add the path-rewrite layer (guest root → app files dir) and get `samgr`/`init` style
     processes to start far enough to log.
   - Replace HDF/HDI one device at a time, starting with display (software framebuffer onto an
     Android `Surface`) and input.
   - GPU bridge last.
   Milestone names: "hello, musl binary" → "init runs" → "first frame on Surface" → "launcher
   visible, touch works".
4. **In parallel — evaluate route B (AVF)** as a faster *VM* on devices that support it: a
   custom VM running our existing OpenHarmony image under the phone's hypervisor, permission
   granted via adb. This is not native, and should still be labelled a VM, but it would remove
   TCG from the hot path on supported phones.
5. **Document, don't hype.** Until something boots on a physical phone, the app keeps saying
   "QEMU VM / TCG · NOT NATIVE".

## 7. Open questions checklist

- [ ] Droidmony source: license, independence from Huawei firmware, actual mechanism.
- [ ] Does Droidmony run OpenHarmony builds, or only retail HarmonyOS userland?
- [ ] Does it require adb-granted permissions or developer settings (child-process limit)?
- [ ] How does it draw: Surface + software, Surface + Vulkan bridge, or GPU translation?
- [ ] Does OpenHarmony's binder IPC work against Android's binder driver from an app?
- [ ] Which OpenHarmony 7.0 services are pure user space and which need kernel HDF?

## 8. Sources

- なり (@OpenHarmony810), X post and thread, 27 Dec 2026:
  <https://x.com/OpenHarmony810/status/2137191751932936487>
- NarYuki on GitHub: <https://github.com/NarYuki> — inventory of retail HarmonyOS 5/6/7
  firmware images and unpack tools: <https://github.com/NarYuki/harmonyos-dumo>
- tiann/iDroid (2026): <https://github.com/tiann/iDroid> — `docs/architecture.md`,
  `docs/contracts/substrate.md`
- Chen et al., "Microkernel Goes General: Performance and Compatibility in the HongMeng
  Production Microkernel", OSDI 2024: <https://www.usenix.org/conference/osdi24/presentation/chen-haibo>
- Promon, "A first look at app security on HarmonyOS NEXT" (musl libc, Linux syscall wrappers):
  <https://promon.io/security-news/harmonyos-next>
- "备查：鸿蒙内核及 ABI 资料", kunagisa.moe, 16 Dec 2026:
  <https://kunagisa.moe/2026/12/16/about-hmk-design-and-abi/>
- Francesco Pham (Oniro), "Bringing OpenHarmony to Phones — Lessons from the Oniro Porting
  Effort", FOSDEM 2026:
  <https://archive.fosdem.org/2026/events/attachments/SYBWKY-bringing_openharmony_to_phones_lessons_from_the_oniro_porting_effort/slides/266916/fosdem_20_qczu0e8.pdf>
- Oniro on Volla phones: <https://github.com/eclipse-oniro4openharmony/device_board_oniro>
- Android Virtualization Framework API (AOSP README):
  <https://android.googlesource.com/platform/packages/modules/Virtualization/+/refs/heads/main/libs/framework-virtualization/README.md>
- freundTech/android-avf-stubs (permission grant, custom VMs): <https://github.com/freundTech/android-avf-stubs>
- harmony-on-android/HOA: <https://github.com/harmony-on-android/HOA>
- corespaceteam/MMSpace: <https://github.com/corespaceteam/MMSpace>
- tsryzenstech/hmos2sweet (HarmonyOS 5 port to Redmi Note 10 Pro): <https://github.com/tsryzenstech/hmos2sweet>
