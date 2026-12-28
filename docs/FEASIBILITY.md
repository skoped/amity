# Can Linux (Arch) run on Android? Feasibility notes

*Last updated 28 December 2026, for Amity 0.4.0-alpha.1.*

Short answer: **the Arch Linux ARM userland runs today inside an ordinary unrooted Android app,
natively, with no emulation — through proot.** That is what Amity 0.3.0 ships, and 0.4.0 adds an
experimental **Phosh phone desktop** on top: Phosh, Phoc, Squeekboard and a few GNOME apps are
ordinary Arch packages, so they run inside the same proot userland; because the app has no GPU
or display device, they are rendered in software on a virtual X display (Xvfb), exported on
loopback by x11vnc and drawn by an in-app VNC viewer. A *booted* Linux distribution — its own
kernel, systemd, drivers, a real desktop session — does not run as an ordinary app; that needs
a flashed device port, a hardware-virtualised virtual machine, or (for userlands that do not
speak the Linux ABI) a large syscall-shim runtime. This document explains where the line is and
keeps the project's claims honest.

## What "native" means here

Arch Linux ARM is built for arm64 Linux. Android's kernel is Linux. An app on an arm64 phone
can therefore execute Arch's binaries directly on the phone's CPU: bash, coreutils, pacman,
gcc, python, git are ordinary arm64 machine code making Linux system calls. No instruction is
translated and no CPU is emulated.

What an unprivileged app cannot do is `chroot` into a directory and become root. **proot**
solves exactly that: it traces the guest's file-related system calls with `ptrace`, rewrites
paths so `/` means the rootfs directory in app storage, and reports a fake uid/gid 0
(`--root-id`). That is the same tool and recipe Termux's proot-distro uses, and it is the reason
Amity needs no root, no flashing and no virtual machine.

| Piece | Reality on Android |
| --- | --- |
| Guest CPU instructions | Executed natively by the phone's CPU (no TCG, no QEMU) |
| System calls | Android's Linux kernel, with file paths rewritten by proot |
| Root | Faked inside the guest by `--root-id`; the real process stays an unprivileged Android app |
| Kernel and drivers | Android's, not Linux's — the guest has no kernel of its own |
| `/proc`, `/dev`, `/sys` | Android's view, bound into the guest (read-only for practical purposes) |
| Boot, init | None. No PID 1, no systemd, no service manager |
| Filesystem | Arch rootfs in app-private storage, plus whatever the user installs in it |

## What does not work under proot on Android

| A "real" Linux would want | What happens in Amity |
| --- | --- |
| systemd as PID 1, `systemctl`, boot targets | Not present and not startable as a guest init; commands run in one bash session each |
| Kernel modules, drivers, `modprobe`, `dmesg` | Android's kernel is in charge; modules cannot be loaded |
| Background daemons that outlive a command | Not supported — every command is a fresh proot session, and stdin is closed after it starts |
| `mount`, namespaces, `chroot`, real `setuid` root | SELinux forbids them for an unprivileged app; proot only emulates the view |
| GUI, GPU via DRM, hardware-accelerated Wayland/X11 | There is no DRM device, no GPU access and no system compositor for the app. A GUI can still run as an ordinary userland program on a *virtual* display in software: 0.4.0-alpha.1 does this for the experimental Phosh desktop (Xvfb → x11vnc → phoc with wlroots' X11 backend and pixman renderer → squeekboard → phosh). It is slow, has no GPU acceleration and is not verified on a phone yet |
| Audio (ALSA/PulseAudio) | No audio output is wired up — including for the Phosh desktop |
| Input devices, USB, Bluetooth, camera, modem | Not exposed; the app only gets what Android's framework and NDK allow |
| `/proc` and `/sys` details | Show the phone's real values (Android kernel, phone hardware), so tools like `free` or `ip` may report the host |
| 16 KB-page kernels | Arch Linux ARM binaries assume 4 KB pages; the home screen warns on larger page sizes and they are not supported |
| Speed | proot intercepts every file-related system call, so package installs and builds are slower than on a PC — but far faster than emulation, because the CPU is native |

None of this is a bug in the wording above: it is what the architecture is. The app says so on
the home screen (*What this is — and isn't*) and in the console banner.

## What a *booted* Linux on the phone would take

These are the routes that would give a real boot (own kernel, systemd, services, possibly a
desktop). None of them is implemented in Amity.

1. **A device port flashed to the phone** — postmarketOS, Droidian, Ubuntu Touch/Halium and
   similar projects bring a mainline or Halium Linux kernel with the phone's drivers and a full
   userland, replacing Android. That is a per-device system image, needs an unlocked bootloader
   and a port for the exact phone model; it is not an app, and it is out of scope for Amity.
2. **A hardware-virtualised virtual machine through Android's Virtualization Framework (AVF)** —
   `android.system.virtualmachine` (API 34+) exists on devices with pKVM, Gunyah or GenieZone
   and can run a real arm64 Linux kernel with virtualized CPUs (no TCG slowdown) and virtio
   devices. Limits: it is a system API that third-party apps need adb-granted permissions for
   (`MANAGE_VIRTUAL_MACHINE`, `USE_CUSTOM_VIRTUAL_MACHINE`), availability and backends differ
   by device, and it is still a virtual machine — no phone GPU, modem or camera passthrough, and
   display, input and audio would have to be bridged to the app. The most realistic "full Linux
   boot inside an app" route, but a separate project.
3. **A root-based container** — with a rooted phone, tools like Linux Deploy-style chroots can
   mount a rootfs and run systemd for real. Amity's premise is no root, no changes to Android,
   so this is not its model.
4. **A syscall-shim runtime (iDroid-style)** — what is needed when the guest userland does *not*
   speak the host kernel's ABI: the 2026 [iDroid](https://github.com/tiann/iDroid) project runs
   iOS userland in an Android app by trapping every guest system call with `seccomp` and
   answering in userspace; in December 2026 a developer demonstrated the same idea for retail
   HarmonyOS 7 ("Droidmony"). Amity's OpenHarmony-era work (alpha.7–alpha.9: `ohgate`,
   `ohshim`) was an early step of that kind. For Arch none of it is needed: Arch already makes
   Linux system calls, which is exactly what Android's kernel provides.

### A note on the OpenHarmony route (history)

Amity alpha.1–alpha.9 tried to bring OpenHarmony to Android: first as a QEMU/TCG virtual
machine (slow, no GPU acceleration, desktop never reached on a phone), then as a native
syscall-shim prototype (individual OpenHarmony programs with `ohshim`, two crashes found and
fixed on the way, desktop still far off). On 28 December 2026 the project owner decided to drop
HarmonyOS entirely in favour of a working Linux distribution, preferably Arch, terminal-first.
Alpha.9 (`v0.2.0-alpha.9`) is the last build of that route; 0.3.0-alpha.1 removes the QEMU VM,
`ohgate`, `ohshim`, the OpenHarmony image download and the VNC client.

## What Amity does instead

- **Today (0.4.0-alpha.1):** downloads the official pinned Arch Linux ARM aarch64 rootfs from
  Arch Linux ARM mirrors, verifies it on the device, unpacks it into app-private storage and
  runs commands in it through a bundled Termux proot. Installable, no root, no flashing, no
  emulation — and honest about not being a booted system. On request it also installs Phosh and
  its dependencies with `pacman` and starts the software-rendered phone desktop in one proot
  session, viewable and controllable inside the app.
- **What works today inside the console:** bash command lines with pipes, redirection and
  variables; coreutils; `pacman` package management; installing and using userland tools such
  as git, python, compilers and network clients; non-interactive scripts written as one line.
- **What is still missing:** a persistent terminal session (each command is a fresh proot run;
  Amity only remembers `cd`); interactive full-screen programs in the console (stdin is closed);
  background jobs for console commands; long-running commands beyond the 120 s timeout (900 s
  for lines containing `pacman`); audio; a package-browsing UI. The Phosh desktop has no GPU
  acceleration, no audio and no systemd/logind, and has not been run on an arm64 device yet.
- **Next steps that fit this route:** verify the Phosh desktop on real phones and fix what the
  logs show (startup order, flags, performance); a persistent pseudo-terminal session;
  configurable or lifted timeouts with a stop button; audio bridging; and 16 KB page-size
  support if Arch Linux ARM adopts it.

## Bottom line

| Approach | Native CPU | Boots systemd / own kernel | Works from an APK today | Status in Amity |
| --- | --- | --- | --- | --- |
| proot userland (Amity, Termux, proot-distro) | **Yes** (no emulation) | No — Android's kernel, no systemd | **Yes**, any arm64 Android 9+ | **Implemented** in 0.3.0-alpha.1, plus the software-rendered Phosh desktop in 0.4.0-alpha.1; phone run pending |
| Root-based chroot (Linux Deploy-style) | Yes | No own kernel; systemd possible as real root | Only on rooted phones | Not Amity's model |
| Hardware-virtualised VM (AVF) | Virtualized CPUs | Yes, a real Linux guest kernel (virtual devices only) | Only with adb-granted permission on AVF-capable devices | Research; separate project |
| Flashed device port (postmarketOS, Droidian, Ubuntu Touch) | Yes | Yes | No — replaces Android; needs an unlocked bootloader and a port for the phone | Out of scope for an app |
| Syscall-shim runtime (iDroid-style) | Yes | Partial, re-implemented in userspace | Demonstrated for iOS and HarmonyOS userlands | Not needed for Arch |

Amity labels what it ships accurately: **Arch Linux ARM userland, native CPU, proot, no VM,
no root, no systemd** — plus an optional, experimental Phosh shell drawn in software inside that
userland, not a booted desktop and not GNOME Shell's mobile mode (which Arch Linux ARM does not
package).
