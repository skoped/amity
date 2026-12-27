# Can OpenHarmony run natively on Android? Feasibility notes

Short answer: **not from an ordinary Android app.** Amity's working deliverable is a QEMU virtual
machine (TCG software emulation). This document records why, so the project's claims stay honest
and so anyone who wants to push toward native execution knows where the real work is.

## What "native" would mean

The original idea was iDroid-style: an installable app that boots OpenHarmony directly on the
phone's own processor and hardware, at full speed, alongside or instead of Android — no
emulation layer.

## What iDroid actually was

iDroid (2012–2013) booted Apple's XNU-based iOS on a few specific Android phones. It was not a
plain app that "ran another OS" from the sandbox. In short, it combined:

- a **custom Android kernel and ramdisk** for those exact devices,
- a **boot shim** that could hand the hardware over to a second kernel at runtime, and
- a **compatibility layer implementing the XNU syscall surface** that iOS expected, plus
  device-specific drivers, on top of hardware that had been reverse-engineered one device at a
  time (bootloader, power management, display, storage).

So iDroid is not a template for "launching Linux from an APK": it was a per-device kernel and
bootloader research project. And its hardest part — the syscall translation layer — does not
even apply to OpenHarmony.

## Why OpenHarmony makes the problem different

OpenHarmony already runs on a Linux kernel, so it does not need XNU syscalls translated. What it
does need is a **device port**:

- a Linux kernel built for the exact SoC with OpenHarmony's kernel patches and the board's
  device tree;
- **HDF drivers** (OpenHarmony's driver framework) and HALs for display/GPU, touch, storage,
  power, audio, modem, sensors, Wi-Fi/Bluetooth, camera;
- vendor firmware and proprietary blobs for that SoC, and integration with OpenHarmony's init,
  system services and ArkUI stack.

None of that exists in a generic form that an app could supply at runtime.

## Why an Android APK cannot do it

An ordinary third-party app runs inside Android's application sandbox:

| Restriction | Consequence |
| --- | --- |
| Unique unprivileged UID, SELinux domain `untrusted_app`, seccomp | No access to block devices, memory, I²C/SPI, GPIO, the GPU kernel driver, modem or other raw hardware |
| No kernel module loading, no mounting, no `kexec`, no `/dev/kvm` | The app cannot boot another kernel, install drivers, or obtain hardware virtualization |
| Hardware is reachable only through Android framework services and HALs | An app can use the camera or display as Android exposes them — not as a second OS's drivers require |
| Verified boot, dm-verity, system-as-root | System partitions and boot images cannot be replaced by an app |
| Android's own kernel ≠ OpenHarmony's kernel | Even with hardware access, OpenHarmony expects its own kernel/HDF/HAL stack, not Android's vendor stack |

Root, Magisk modules or a custom ROM can work around parts of this, but then the result is no
longer "an app that runs OpenHarmony"; it is a modified device image.

## What about hardware virtualization on newer phones?

Recent Arm phones ship with protected KVM (pKVM) and Android exposes a virtualization framework
(AVF) on some models. That is genuinely interesting: a guest OS can in principle run with hardware
virtualization rather than TCG. But for this project it is a research avenue, not a drop-in path:

- it is available only on supported devices/ROMs, not as a general Android capability;
- guests get a constrained virtual machine (a fixed set of virtual devices), not the phone's own
  GPU, modem, camera or audio hardware, and protected VMs are built for isolated workloads rather
  than a phone user interface;
- building the guest kernel/device configuration and a VMM integration for OpenHarmony would be a
  substantial project of its own.

## What a real native path would require

1. **Full device port** — port OpenHarmony (kernel, HDF drivers, HALs) to one specific phone and
   replace Android on it (bootloader unlock + flashing). This is the standard way OpenHarmony
   reaches new hardware. It is not an app and does not coexist with Android on locked phones.
2. **iDroid-style dual boot** — a custom Android kernel/ramdisk with a boot shim (e.g. kexec)
   plus the full OpenHarmony device port for the same SoC. Multi-person kernel work, one device
   at a time, high brick risk, and every OS update breaks it. Not deliverable as an APK.
3. **OEM / hypervisor integration** — a phone vendor integrating OpenHarmony as a virtual machine
   or secondary OS with display, input and audio passthrough. Requires vendor cooperation and
   system-level privileges an app cannot obtain.

None of these is something this repository can honestly ship today.

## What Amity does instead

- **Today (this repository):** a QEMU VM using TCG. The app downloads the real, pinned
  OpenHarmony image from GitHub, verifies it on the device, and boots it with a bundled
  QEMU 11.1.3 arm64 engine. It is installable, requires no root or flashing, and is honest about
  being emulation.
- **Performance reality:** TCG is slow. Upstream's own ohos-qemu README asks for KVM on x86_64
  Linux and says TCG is too slow for a reliable standard-system boot. Android apps cannot use
  KVM, so Amity is TCG-only on every device. Expect long boots, a laggy desktop, and real
  limits imposed by phone RAM and Android's background-process management.
- **Near-term work:** real-device verification, better diagnostics and logs, tuning VM memory and
  resolution for phones, smaller or lighter OpenHarmony targets if upstream publishes them, and
  tracking upstream image releases.
- **Longer-term research:** whether AVF/pKVM on supported phones can host an OpenHarmony guest
  with hardware virtualization and a usable display/input path; whether an OpenHarmony device
  port plus dual-boot shim is feasible on one specific, well-supported phone outside this app.

## Bottom line

| Approach | Native speed | Works from an APK today | Status |
| --- | --- | --- | --- |
| QEMU + TCG in-app (Amity) | No (emulated) | **Yes** | Implemented, developer preview, not yet device-verified |
| Hardware-virtualized VM (AVF/pKVM) | Close to native for CPU | Only via system/AVF support on some devices, constrained devices | Research |
| Full OpenHarmony device port | Yes | No — replaces Android | Out of scope for an app |
| iDroid-style dual boot | Yes | No — custom kernel/ramdisk per device | Out of scope for an app |

Amity chooses the honest row of that table and labels it clearly: **QEMU VM / TCG · NOT NATIVE**.
