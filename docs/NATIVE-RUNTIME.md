# The iDroid playbook, applied to OpenHarmony

*Design note, 28 December 2026. Companion to [NATIVE-ROUTES.md](NATIVE-ROUTES.md). Status: design +
a first build-verified probe (`native/ohgate/`). No OpenHarmony userland has been run through the
shim yet — none of this has touched a phone.*

Two things people mean by "iDroid changed the kernel and translated Metal to Vulkan". Both
are real, and neither is what a phone kernel does. This note pins down what iDroid actually
does, layer by layer, and what the OpenHarmony equivalent would have to be.

## 0. What iDroid really does

- **"Changed the kernel"** — no. Android's kernel stays. iDroid starts `launchd`, the real
  iOS PID 1, as an ordinary Linux process inside the app. Every `svc #0x80` that iOS code
  executes is trapped by a `seccomp` filter and answered in user space by `ikernel`, a
  static C++20 arm64 binary. `ikernel` is a user-space re-implementation of XNU's
  *interface*: BSD system calls, Mach traps and IPC, kqueue, the pthread workqueue, IOKit.
  Matching XNU's *behaviour* is the work; no CPU emulation is involved.
- **"Translated Metal to Vulkan"** — yes, but not inside the guest. iOS's Metal driver is
  replaced by `reims-graphics.bundle` (the guest side of reims-vgpu). Its calls are
  forwarded by `ikernel` over a socket to a separate process, `gpu-host`, which runs
  `metal2vulkan` to turn Metal commands into Vulkan on the phone's real GPU and presents
  each frame straight into the app's layer as an `AHardwareBuffer`.

So iDroid is a **layered system**: a Linux substrate (L0), an OS-personality core (L1), a
device model (L2), host links (L3) and the Android app as the host backend (L4). The same
layering is what this note proposes for OpenHarmony.

## 1. iDroid's layers, as built

From iDroid's `docs/layers.md`, `docs/contracts/substrate.md`, `docs/architecture.md` and
`gpu/README.md` (all read from the [tiann/iDroid](https://github.com/tiann/iDroid) repository,
GPL-3.0, at v0.12.0, 22 Dec 2026).

| Layer | iDroid's implementation | Mechanism worth copying |
| --- | --- | --- |
| **L0 Substrate** | Android kernel, app process | `PR_SET_NO_NEW_PRIVS`; `seccomp` filter with `SECCOMP_RET_TRAP`, installed with `SECCOMP_FILTER_FLAG_TSYNC`, trapping **only** syscalls whose instruction pointer lies in the guest range (`seccomp_data.instruction_pointer`); other syscalls (the shim's own) pass through normally |
| | | `SIGSYS` handler gets the full `ucontext` on the calling thread — general registers, `pc`, `sp`, FP/SIMD — reads the syscall and writes the result back by editing that context |
| | | Guest mapped at fixed addresses (4 GiB–96 GiB; shared cache at `0x180000000`, commpages below `0x1000000000`); 16 KiB guest pages on a 4 KiB host; `MAP_FIXED`, `mremap`, `mprotect` all needed |
| | | Each guest process is a real Linux `fork` child of the app; `vfork`-style (`CLONE_VM \| CLONE_VFORK`) for spawns |
| | | Kernel state shared between guest processes (ports, messages, process table, surfaces) lives in one `memfd`-backed shared arena; futexes on shared mappings |
| | | Unix sockets with `SCM_RIGHTS` and `SO_PEERCRED`; `pidfd_open`/`pidfd_getfd` where available (older kernels fall back to a Unix-socket relay) |
| | | Constraints accepted: no root, no capabilities, no `ptrace` of other users, **no device nodes**; executables only from `lib/arm64/` (W^X); Android's app seccomp filter and SELinux still apply; the phantom-process-killer setting on Android 12+ |
| **L1 ikernel core** | `kernel/` (~7.5 MB of C++, C++20) | Maps the firmware's dyld shared cache and target Mach-O, builds the initial stack, enters guest code; then answers everything XNU provides: BSD syscalls, `sysctl`, Mach traps, ports/rights/messages/MIG, `kqueue`/`kevent`, pthread workqueue, IOKit |
| **L2 Device model** | `tools/fwprep` (Go) + registry in `kernel/iokit.cpp` | "Hardware is described, not emulated": the IOKit registry is compiled from the phone's own device tree into `registry.bin`; services for framebuffer, HID (touch, buttons, sensors), battery, audio |
| **L3 Host links** | `kernel/hostlink.h` and friends | Versioned wire protocols over replaceable transports (Unix socket in the app dir, TCP loopback for dev, vsock in a VM). Panel link: frames out, touches in, `SO_PEERCRED` checked. Audio link: the guest's own audio driver writes PCM to a synthetic `/dev/idroid-audio` that `ikernel` streams to the socket |
| **L4 Host backend** | `app/` (plain Java + JNI) | Holds the SurfaceView, plays `AudioTrack`, listens to Android sensors, starts `gpu-host`, and is "the phone" for the guest |
| **GPU pipeline** | reims-vgpu + metal2vulkan + `gpu/host` | Guest Metal driver (`reims-graphics.bundle`) → IOKit calls carried by `ikernel` (`gpu.cpp`) → socket → `gpu-host` → Vulkan on the device's real driver → `AHardwareBuffer` presented to the app's layer with no copy |
| **Firmware prep** | `tools/fwprep` | Single source of truth for everything done to the firmware before boot: download, AEA/APFS extraction, dyld-cache rebasing and ISA rewrites (`-ldar`, `-nopauth`, `-nolse2`), registry build, Data volume, launchd job registration |

The size of the thing: iDroid's repository was created on 9 December 2026 and was at v0.12.0 on
22 December, with roughly 22,000 stars and 2,500 forks by 27 December. It is a fast-moving,
multi-contributor project, not a one-file shim.

## 2. What OpenHarmony needs instead — the mapping

The good news, repeated from [NATIVE-ROUTES.md](NATIVE-ROUTES.md): OpenHarmony's userland is
musl-based and **already speaks Linux system calls**; the HongMeng microkernel keeps Linux ABI
compatibility in the kernel on purpose. So the L1 "personality" is far smaller than XNU's — no
Mach IPC, no kqueue, no IOKit equivalent to re-implement. What remains is the part Android's
sandbox refuses and the part OpenHarmony's own kernel patches provide. Working name for
Amity's shim: **`ohshim`**.

| iDroid piece | OpenHarmony 7.0 equivalent | Size / risk |
| --- | --- | --- |
| `ikernel` loader: dyld cache + Mach-O | ELF loading is already the guest's own musl dynamic linker (`ld-musl-aarch64.so.1`); `ohshim` unpacks the image into app storage, sets up the virtual root and execs guest processes | Small |
| seccomp `RET_TRAP` gate keyed on guest instruction pointer | **Identical mechanism.** Same `SECCOMP_RET_TRAP` + `SECCOMP_FILTER_FLAG_TSYNC`, same `SIGSYS`/`ucontext` handler, same pass-through rule: syscalls issued from the shim's own code (outside the guest range) fall through to the kernel | Small — this is the probe in `native/ohgate/` |
| Guest processes = Linux `fork` children of the app | Same. Guest PID 1 could be OpenHarmony's real `init` (which also runs the service manager and the parameter service) or, for the first milestones, `ohshim` starting a handful of services directly in dependency order | Medium — decision needed (Section 4) |
| Shared kernel-state arena (`memfd`) | Same: one `memfd` arena for the virtual process table, virtual files/devices, binder stand-ins if needed | Small–medium |
| BSD syscalls, Mach traps, Mach IPC, kqueue, IOKit | **Nothing to re-implement**: the guest's Linux syscalls are the kernel's own, passed through. Only intercepted calls diverge (table below) | The saving grace vs iDroid |
| IOKit registry from the device tree (L2) | HDF device description in the image (`/vendor/etc/hdfconfig`, init `.cfg` files) — `ohshim` presents Android-backed devices in their place. First step of any spike: **inventory** which HDF drivers and init services the pinned image actually starts | Unknown until inventoried |
| Panel link (frames out, input in) | Display HDI's HWC/composer is replaced by a link that posts the composed buffer to the app's Surface; touch/keys come in from the app and are fed to the guest through a synthetic input device (an evdev-shaped socket or a `/dev/input/event*` stand-in) | Medium |
| Audio link (guest audio driver → socket) | Replace the audio HDI adapter (`drivers/peripheral/audio` user-space HDI) with one that streams PCM over a link to an Android `AudioTrack`, iDroid-style | Medium |
| GPU link (reims-vgpu → gpu-host) | See Section 3: **a Vulkan ICD for OpenHarmony's own loader that forwards to a bionic `vk-host` process** — no Metal-style API translation needed, because both sides speak Vulkan | Large, but smaller than iDroid's |
| `fwprep` (download, extract, rebase, registry, data volume) | `ohprep`: the image is a plain `tar.gz`/ext4, so extraction is trivial; what is needed is manifest rewriting (ICD json, HDF config, init cfg), disabling services whose hardware does not exist, and creating a fresh `/data` | Small–medium |

### 2.1 The intercepted system calls

Everything here is a candidate for interception; the list is to be confirmed against the
pinned image, not assumed.

| Guest expects | Android app reality | `ohshim` approach |
| --- | --- | --- |
| `mount`, `umount2`, `pivot_root`, `chroot` (OpenHarmony `init` mounts `/proc`, `/sys`, `/dev`, `/vendor`, `/data`) | SELinux forbids for `untrusted_app` | Virtualise: path-rewrite the guest's absolute paths into `files/oh/root` and `files/oh/data`; report success to the guest |
| `/dev/ashmem` (if the image's libc still opens it) | Recent Android kernels use `memfd` | Synthetic device implementing the ashmem ioctls over `memfd_create` + `mmap` |
| `/dev/binder` (OpenHarmony's binder driver is a modified fork) | `/dev/binder` exists and an app may open it, but not necessarily with OpenHarmony's extra commands | **Open question.** First try Android's real binder driver; if the ioctls do not match, emulate the needed IPC in the shared arena (iDroid-style Mach IPC in user space) |
| `/dev/access_token_id` (access-token IDs), RTG scheduling (`sched_setattr` with `SCHED_RTG`) | Not present / not privileged | Return a fixed synthetic token ID per guest process; RTG becomes `SCHED_OTHER` (a performance feature; harmless to drop) |
| `/dev/hilog` (logging) | No such node | Synthetic device: lines go to the app's log / a guest log file |
| `/dev/hdf*`, HDF device-manager | No HDF kernel drivers on Android | Synthetic devices backed by the Android-side bridges (Section 2.2) |
| `/dev/input/*` (multimodal input reads evdev) | App gets `MotionEvent`/`KeyEvent` from its own window | Synthetic evdev device fed from the app's events |
| `/dev/dri/*`, `/dev/fb*`, `/dev/video*`, `/dev/snd/*` | Not accessible | Synthetic devices backed by links (display, camera, audio) |
| `setuid`/`setgid`/`setresuid`, `capset` (init drops privileges for services) | An app cannot change UID | Virtualise: guest UID table in the shim; real Linux UID stays the app's |
| `mknod`, `mknodat` | Forbidden | Virtualise; `/dev` is a shim-populated directory |
| `reboot` | Forbidden | Turn into "guest asked to power off/restart" to the app |
| `uname` | Fine | Pass through (the guest is on a Linux kernel either way) |
| `ptrace`, `process_vm_readv` between guest processes | Allowed between same-UID processes | Pass through |
| `memfd_create`, `futex`, `epoll`, `eventfd`, SCM_RIGHTS Unix sockets | Present on Android 9+ kernels | Pass through |

### 2.2 Devices: HDF/HDI → Android APIs

OpenHarmony's standard system is built around HDF and the HDI interfaces on top of it.
The devices `ohshim` has to provide, in increasing order of difficulty:

1. **Display** — a display HDI (display device + gralloc equivalent) whose frames are
   composed by `render_service` and presented to the app's Surface; first a software copy,
   then the GPU path of Section 3.
2. **Input** — synthetic evdev fed by Android touch/key events.
3. **Audio** — audio HDI adapter streaming PCM over a link to `AudioTrack`.
4. **Sensors, battery, location** — small synthetic devices (accelerometer/gyro via Android's
   `SensorManager`, battery via `BatteryManager`), following iDroid's HID-services pattern.
5. **Camera** — the hardest, as in iDroid: needs a camera HDI provider translating to
   `Camera2`/`CameraX`; likely the last bridge.

A detail worth flagging: OpenHarmony's user-space HDF drivers are ordinary shared libraries that
`hdf_devhost` loads. Replacing an HDI implementation is therefore a matter of providing a
replacement library and pointing the device config at it — the same shape as iDroid's
"described, not emulated", but with shared libraries instead of an IOKit registry. Whether the
pinned QEMU image uses user-space HDF drivers for its `virt` devices or plain Linux drivers
plus OH services is exactly what the inventory in Section 4 has to answer.

## 3. The GPU: why OpenHarmony is easier than iOS here

iDroid needs `metal2vulkan` because iOS speaks Metal and Android does not. OpenHarmony
speaks **Vulkan already**:

- `render_service` (Rosen) composes the screen with Skia, which has OpenGL ES, **Vulkan**
  and Raster backends (`RS_ENABLE_VK`, Skia's Vulkan backend).
- OpenHarmony ships its own **Vulkan loader** in `/system/lib[64]/libvulkan.so`
  (`third_party/vulkan-loader`). It loads GPU drivers from json manifests scanning
  `/vendor/etc/vulkan/icd.d/`, `/system/etc/vulkan/icd.d/` and `/data/vulkan/icd.d/`,
  and has its own driver contract: the standard Khronos loader interface plus the
  `VK_OHOS_native_buffer` and `VK_OHOS_external_memory` extensions.
- Window-system integration is an implicit Vulkan layer, `libvulkan_swapchain.so`
  (`VK_OHOS_surface` over `OHNativeWindow`), and buffer allocation goes through the
  display HDI's gralloc (`drivers/peripheral/display`, DRM/GBM-based in the reference
  implementation).

So there is **no Metal-to-Vulkan-style API translation to write**. The translation boundary
is one level lower: OpenHarmony libraries are built against musl, Android's GPU driver and
`libvulkan.so` are built against bionic, and the app's Surface belongs to the Android app.
The iDroid-shaped answer is to reuse its proven pattern — a **separate bionic process owns
the GPU**:

```
OpenHarmony guest (musl)                 ohshim                  vk-host (bionic, Android process)
  render_service -> Skia -> Vulkan       seccomp gate            the real Android Vulkan driver
  libvulkan.so (OH loader)  --ICD-->  libvk_amity.so  --sock-->  VkDevice/VkQueue on the phone's GPU
  (ICD manifest -> libvk_amity.so)      forwards calls          renders into AHardwareBuffer,
                                                                  presented to the app's Surface
```

- **`libvk_amity.so`** (musl, executable code only, no Android APIs) is a Vulkan ICD that
  implements the OpenHarmony driver contract. Instead of driving hardware it serialises
  commands and shared memory handles over a Unix socket.
- **`vk-host`** (bionic, packaged as a native library) does what iDroid's `gpu-host` does:
  loads Android's own Vulkan driver (or a bundled Mesa Turnip / PanVK through libadrenotools,
  as iDroid does for Adreno 6xx/7xx and Mali), creates the device, executes the work, and
  hands frames to the app.
- **Shaders are already SPIR-V** — nothing to translate, only to validate against the
  driver's capabilities. If a device's driver is below what OpenHarmony's Skia emits, the
  same "adapter" idea as iDroid's Vulkan 1.1/1.2 adapter applies: implement the newer
  operations with older ones, or bundle a driver.
- **Buffers**: the gralloc HDI is replaced by one that allocates `AHardwareBuffer` (or
  dma-buf heaps) that both the guest and `vk-host` can import via `VK_OHOS_native_buffer` on
  the guest side and `AHardwareBuffer` on the Android side. The composed frame goes to the
  Surface with no copy, as iDroid's display link does with `AHardwareBuffer`.
- **CPU-only fallback first**: Skia's Raster backend composing into a gralloc buffer that the
  display HDI shim copies to the Surface. That is the "first frame on Surface" milestone and
  serves every phone, GPU-supported or not — exactly how iDroid's CPU rendering came first.

What still has to be true for the GPU bridge to work: the guest's musl `libvulkan.so` and
`render_service` must load and run under `ohshim` at all (M0–M3 below), and the phone's
Vulkan driver must accept the SPIR-V Skia emits. Neither can be tested in this workspace.

## 4. Design decisions the prototype has to settle

1. **Guest PID 1: real OpenHarmony `init`, or `ohshim` as supervisor?** `init` is the
   service manager and parameter service, so the long-term answer is to run the real one and
   virtualise the privileged calls it makes (`mount`, `setuid`, `mknod`). For the first
   milestones it is simpler to start `samgr` → `foundation` → `render_service` directly
   and add `init` once something draws.
2. **Binder: Android's driver or user-space emulation?** Cheapest first test: let the guest
   open Android's `/dev/binder` and see whether OpenHarmony's `libipc` ioctls are accepted.
   If not, the shim's shared arena grows a binder implementation — a big addition, and the
   main reason the effort estimate is "iDroid-class".
3. **One shim for all guest processes, or a supervisor per process?** iDroid puts the trap
   handler in each guest process (the `seccomp` filter is installed on the process that runs
   guest code, `TSYNC` across its threads; `fork` inherits it). The same applies here: the
   filter is inherited by guest children, and each process' `SIGSYS` handler runs in-process
   with shared state in the arena.
4. **HDF in the image**: user-space drivers or kernel drivers for the `virt` board — the
   inventory step decides how much of the device model is "replace a library" and how much is
   "re-invent a kernel driver".

## 5. Milestones

Each milestone is useful without the next, and each is testable on a phone.

| # | Milestone | What it proves |
| --- | --- | --- |
| **M0** | `ohgate` probe: guest code executes `svc` from its own range, the seccomp filter traps it, the `SIGSYS` handler re-issues the call outside the filter and returns the result; a non-trapped syscall still passes straight through | Android's sandbox permits the iDroid mechanism on the phone (it is iDroid's `spikes/p0probe.c` step) — **confirmed on a physical arm64 phone with 0.2.0-alpha.3 (user report, 28 Dec 2026): gate installed, 4 traps forwarded, `ohgate: ALL OK`, exit code 0** |
| **M1** | Guest root materialised in app storage; one unmodified musl binary from the image runs ("hello, musl binary") | The ELF loader, path rewrite and `fork`/`exec` model work — **`ohshim` written and cross-compiled; since 0.2.0-alpha.4 the home screen's "Run native test" runs `/system/bin/sh -c "echo hello from OpenHarmony musl"` through it. First phone run (alpha.4, user's arm64 phone): guest root materialised, then `ohshim` died with SIGSEGV (exit 139, no output) because `load_elf` copied segments into already-protected mappings and stdout was fully buffered. Alpha.5 maps the image RW, copies, then `mprotect`s per segment, and unbuffers stdout. Second phone run (alpha.7, OnePlus CPH2747, Android 17, 28 Dec 2026): the shell and musl loader loaded and the shim printed `seccomp gate installed; entering guest`, then died with exit 159 (SIGSYS). Cause: on arm64 the kernel returns from a signal handler through the vDSO trampoline (`__kernel_rt_sigreturn`), and the gate trapped that `rt_sigreturn` like a guest syscall while SIGSYS was still blocked for the handler, so seccomp killed the process. Alpha.8 lets the vDSO range through the gate and traces the first 250 trapped syscalls when `OHSHIM_VERBOSE=1`. Third phone run (alpha.8, same phone, 28 Dec 2026): the SIGSYS kill was gone, but the process died with exit 139 (SIGSEGV) and no trap line was logged. Cause: the OpenHarmony musl loader writes its own thread pointer (`TPIDR_EL0`) in `__dls2b` (`__init_tp`) before its first syscall, and the handler's `vlog` called bionic's `vsnprintf`/`syscall`, which read the thread pointer from `TPIDR_EL0` and so dereferenced musl's TLS as if it were bionic's. Alpha.9 swaps in the shim's own TLS for the duration of the handler and restores the guest's value before returning. **Fix built and shipped in 0.2.0-alpha.9; awaiting its phone result** |
| **M2** | `init` runs far enough to log; parameter service answers | The virtualisation of `mount`/`mknod`/`setuid` is good enough for the real PID 1. **Not reached.** Alpha.7 lays the groundwork only: a native console runs other image binaries (iptables, resize2fs) by extracting their complete DT_NEEDED chain, and the `NativeBackend` facade replaces the single hard-coded sh test. `init` itself has not been attempted |
| **M3** | `samgr`, `foundation`, `render_service` start; the first frame reaches the app's Surface (CPU copy); touch arrives through the synthetic input device | The OH system services tolerate the shim; display and input links exist |
| **M4** | Launcher visible, touch works, an ArkUI app starts through `appspawn` | The system is usable at software-rendering speed |
| **M5** | `libvk_amity.so` ICD + `vk-host`: `render_service` composes on the phone's GPU | The "Metal → Vulkan" equivalent is done, with Vulkan on both sides |
| **M6** | Audio, sensors, battery, camera | Device bridges done |

## 6. What is in Amity so far

- `docs/NATIVE-RUNTIME.md` — this document.
- `native/ohgate/ohgate.c` — the M0 probe: a small static arm64 program that installs a
  `SECCOMP_RET_TRAP` filter over a dedicated guest code section, answers `SIGSYS` by
  re-issuing the system call from the shim's own (untrapped) code and writing the result back
  through `ucontext`, and checks that a guest `getpid` equals the host `getpid` while a
  non-guest syscall is not trapped.
- `native/build-ohgate.sh` — builds it with the NDK (`aarch64-linux-android`, static,
  linked with `-z max-page-size=16384` so it is loadable on 16 KB-page devices).
- Since **0.2.0-alpha.1** the probe is packaged in the APK as
  `lib/arm64-v8a/libohgate.so` (the same nativeLibraryDir trick as the QEMU engine) and
  the home screen's *Syscall gate check* card runs it as a direct child of the Amity app
  process (`GateCheck.java`). Because the child inherits the app's seccomp filter and
  SELinux domain, the result says whether the Android app sandbox permits the gate — not
  merely whether the kernel does. Verdicts: *Gate works inside Amity's sandbox* (exit 0 and
  `ohgate: ALL OK`), *The sandbox refused the gate* (exit 2, or killed by `SIGSYS` =
  exit 159), *Gate check failed*, *Probe is not in this build*, *Probe timed out* (20 s).
  CI builds the probe and checks that the release APK carries it.
- `native/ohshim/ohshim.c` — the **M1** syscall shim (about 640 lines, static arm64, built by
  `native/build-ohshim.sh` with the same flags as the probe and packaged as
  `lib/arm64-v8a/libohshim.so`). Usage: `ohshim <guest-root> <guest-program> [args...]`.
  It maps the guest ELF (ET_DYN), and its `PT_INTERP` interpreter (`/lib/ld-musl-aarch64.so.1`)
  when there is one, at fresh `mmap` addresses; builds the initial guest stack (argc/argv/envp,
  `AT_PHDR`/`AT_ENTRY`/`AT_BASE`/`AT_RANDOM`, no `AT_SYSINFO_EHDR`); installs a
  `SECCOMP_RET_TRAP` filter that traps every syscall issued outside its own `PT_LOAD` range
  (found from `AT_PHDR`) **and outside the kernel vDSO** (found from `AT_SYSINFO_EHDR`; the
  vDSO holds the arm64 signal-return trampoline `__kernel_rt_sigreturn`, whose `rt_sigreturn`
  must be allowed or the first handler return kills the process with SIGSYS); and answers each
  trap in the `SIGSYS` handler with a raw `svc #0`
  issued from the shim's own code. The handler runs with the shim's own thread pointer: it
  swaps `TPIDR_EL0` back to bionic's TLS on entry (the base is read before entering the
  guest) and writes the guest's value back before returning, because OpenHarmony's musl
  loader takes `TPIDR_EL0` over in `__dls2b` and bionic's `vsnprintf`/`syscall` cannot run
  on musl's TLS. Absolute guest paths are rewritten into the guest root
  (lexically, with `..` clamped at the root); `/proc/`, `/sys/` and the basic `/dev` nodes pass
  through; `/proc/self/exe` is answered as the guest program so the musl loader and mksh see
  themselves. Exit codes: 2 usage, 3 load error, 4 gate/setup refused; `OHSHIM_VERBOSE=1` logs
  every rewritten path to stderr, and the first 250 trapped syscalls with their arguments and
  return values (`trap N syscall M(x0=…) -> ret`, marked `host: no such syscall` for ENOSYS).
- `Ext4Reader.java` — a small read-only ext4 reader (pure Java) used to pull the guest files
  out of `files/ohos-image/<root>/images/system.img` on the device: no mount, no root.
- `NativeGuest.java` — materialises the M1 guest root in `files/oh-native/root`
  (`system/bin/sh`, `system/lib/ld-musl-aarch64.so.1`, `system/lib64/libc.so`, `lib/…`,
  `lib64/libc.so`, and the loader's `etc/ld-musl-aarch64.path` and
  `etc/ld-musl-namespace-aarch64.ini` from the image), then runs
  `ohshim <root> /system/bin/sh -c "echo hello from OpenHarmony musl"` with a 40 s timeout.
  Verdicts: *OpenHarmony sh ran without the VM* (exit 0 **and** the guest printed the hello
  line), *The sandbox refused the shim* (exit 4 or killed by `SIGSYS` = 159), *Guest files are
  not available*, *Shim is not in this build*, *Native test timed out*, *Native test failed*.
  A run counts only if the guest's own output appears: exit 0 from the shim alone is not enough.
- Since **0.2.0-alpha.4** the home screen has a *Native route · M1 prototype* card
  (**Run native test**) and a *Troubleshooting* card (**Save log file…**) that exports the last
  gate and native results, device details and QEMU log tail to a user-chosen file.
- Since **0.2.0-alpha.7** the native route has an engine facade and a console:
  - `ElfNeeded.java` — pure-Java ELF64 parser for `PT_INTERP`, `DT_NEEDED` and `DT_SONAME`.
  - `NativeGuest.materialise(image, root, stamp, programs…)` now resolves symlinks inside the
    image, copies each requested `/system/bin` program and walks its `DT_NEEDED` chain
    recursively, copying every missing library out of `system/lib64` or `system/lib`. The
    stamp file (`v2:<image>`) records which programs are ready, so the root grows incrementally.
    `NativeGuest.exec(...)` runs any primary program with arguments and a timeout.
  - `NativeBackend.java` — the backend API used by the UI: presets, `parse` for typed commands
    (`CommandLine.java` handles quotes), `execute`/`run` and an `Outcome` with exit status,
    timeout and an honest note. Only programs under `/system/bin/` are accepted.
  - `NativeActivity.java` — the **native console**: shell hello, shell builtins,
    `iptables --version` and `resize2fs -V` presets plus a custom command box. Each run starts
    one guest program in the app sandbox (no QEMU) and shows its output.
  - Checked against the real pinned `system.img` on a desktop JVM (28 Dec 2026):
    `resize2fs` materialised in ~50 ms with `libext2fs.z.so`, `libext2_com_err.z.so`,
    `libext2_e2p.z.so` and `libc.so` extracted; `iptables` (only `libc.so`) materialised in
    ~8 ms. A scan of `/system/bin` found 20 PIE binaries whose dependencies are all present
    in `system.img` (including `sh`, `iptables`, `resize2fs`, `checkpolicy`, `secilc`,
    `fsck.ntfs`, `mount.ntfs`, `cupsd`). `toybox` is **not** one of them in this image: it
    needs `libcrypto_openssl.z.so` and `libselinux.z.so`, which are not in `system.img`
    (nor in `vendor.img`'s `lib64`), so it is deliberately not offered in the console.
  - Limits that remain: one program per shim invocation. A guest `execve` of another guest
    program still fails (the host kernel cannot execute the guest ELF); a guest that calls
    `clone`/`vfork` to fork has no re-entry into the guest; threads are forwarded naively.
    That is the M2 fork/exec work and it is not done.

What is **not** verified: M0 is confirmed on hardware (see above). **M1 has been run once on a
phone and did not pass yet.** On 0.2.0-alpha.4 (user's arm64 phone, 28 December 2026) the
troubleshooting log showed the guest root and all extracted files present, and the native test
reported *Native test failed*, exit code 139 (SIGSEGV), output "(no output)". Two defects in
`ohshim` explain that exactly: `load_elf` mapped each segment with its final protections and
then `memcpy`'d the file bytes into the read-only/executable code segment (a write fault,
SIGSEGV), and stdout was fully buffered (it is a pipe), so nothing printed before the crash
reached the log. Both are fixed in `ohshim.c` for 0.2.0-alpha.5: the whole image span is mapped
`PROT_READ|PROT_WRITE`, every segment's file bytes are copied while it is writable, and only then
is each segment's page range restricted with `mprotect`; `setvbuf(stdout, NULL, _IONBF, 0)` at
the start of `main` makes every `ohshim:` line reach the log even if a later step faults.
This workspace has no arm64 Android runtime (the x86_64 emulator's ARM translation kills static
arm64 binaries, exit 139), so the fixed shim is cross-compiled and reviewed here but the result
must come from a phone; `Ext4Reader` was verified against the real pinned `system.img` on a
desktop JVM (extracted files hashed identically to an independent Python reader).

**Second phone run — 0.2.0-alpha.7, OnePlus CPH2747 (Android 17, API 37), 28 December 2026
(user log):** gate check `WORKS` (`ohgate: ALL OK`). Native test verdict REFUSED, exit code 159,
output ending `ohshim: seccomp gate installed; entering guest`. Everything before the gate was
right: guest root present, `/system/bin/sh` (301736 bytes) and `/lib/ld-musl-aarch64.so.1`
(1479896 bytes) mapped at fresh addresses, guest stack built, gate installed, guest entered —
and no path had been rewritten yet, so the program died on one of its very first syscalls.
The cause is the arm64 signal-return path: the kernel sets the handler's return address (x30)
to `__kernel_rt_sigreturn` in the **vDSO**, which executes `mov x8, #__NR_rt_sigreturn; svc #0`.
The alpha.5–alpha.7 gate allowed only the shim's own text, so that `svc` from the vDSO page was
trapped as if it were guest code. SIGSYS is blocked while its own handler runs, so seccomp's
rule "a blocked SIGSYS trap kills the process with SIGSYS" applied: the very first trapped
guest syscall was forwarded successfully, the handler returned, and the restorer's syscall
killed the process with exit 159. (`ohgate` never showed this because its filter traps a
narrow range and allows everything else, the vDSO included.) Alpha.8 adds the vDSO range
(`AT_SYSINFO_EHDR` plus its PT_LOADs) to the filter's allowed set, prints it on startup, and
traces the first 250 trapped syscalls under `OHSHIM_VERBOSE=1`.

**Third phone run — 0.2.0-alpha.8, same phone, 28 December 2026 (user log):** gate check
`WORKS`. The shim printed the shim range, `kernel vdso [0x717bfb9000, 0x717bfb9d88) allowed
for signal return` and `seccomp gate installed; entering guest`, then the native test ended
with **FAILED, exit 139 (SIGSEGV)** and **no `trap N syscall` line at all** — the SIGSYS kill
(159) was gone, so the vDSO fix worked, but the handler never finished its first trace line.
Cause, found by disassembling the pinned `ld-musl-aarch64.so.1` and the shim: the dynamic
linker runs `_dlstart` → `__dls2` → `__dls2b`, and `__dls2b` calls `__init_tp`, which
executes `msr tpidr_el0, …` with musl's own TLS block (inside the ld-musl mapping) — all
before the loader's first syscall. So the very first trapped syscall entered `on_sigsys`
with `TPIDR_EL0` pointing at musl's TLS. `vlog` calls bionic's `vsnprintf`, whose first
instructions are `mrs x19, TPIDR_EL0; ldr x10, [x19, #0x28]` and then dereference that as
bionic's locale pointer: an instant SIGSEGV, which is why nothing was logged. Alpha.7 had
survived its first trap only because that handler path made no bionic call that needed TLS,
and then died on the vDSO restorer. Alpha.9 keeps the shim's thread pointer (read at startup
in `main`) and the SIGSYS handler swaps it into `TPIDR_EL0` for the duration of the handler,
handing musl's value back before returning; no other logic changed.

The known gaps to expect in the next hardware run: the OHOS musl loader's namespace logic (it
may decide permissions from `/proc/self/cmdline` or `/proc/self/maps`, which still show the
host side), guest threads (`clone` is forwarded naively and would not return into the guest),
`fork`/`execve` of a second guest program, and syscalls the app sandbox itself refuses (they
return EPERM to the guest; the verbose trap log will show which).
M2–M6 (init, system services, display, launcher) are future work. None of the alpha.7–9 native
console commands has been executed on an arm64 phone in this workspace; the extraction step is
verified on the JVM, the execution step still needs the phone.

### 6.1 Further research (28 December 2026): how other projects run Linux userlands natively

iDroid is the most complete example, but several 2026 projects solve the same problem —
ordinary Linux binaries under Android's app sandbox — with less machinery. They matter because
OpenHarmony's userland is Linux-like, while iDroid's XNU/Mach emulation is not needed.

- **iDroid (`ikernel`, GPL-3.0)** — the reference design. Every guest syscall is trapped by a
  seccomp filter keyed on the instruction pointer and handled in user space; each guest process
  is a real host child created with `fork`; shared kernel state (ports, messages, IOSurfaces)
  lives in one `memfd` arena; `PR_SET_NO_NEW_PRIVS` and `TSYNC` are set; the host's own
  seccomp/SELinux rules and phantom-process killer still apply. Hardware is *described, not
  emulated*: the IOKit registry is generated from the device tree. Its diagnostics are worth
  copying: a rejected host syscall is logged as `the host's seccomp filter rejects system call
  <nr>` and exits 126, and `--log trap,missing,load,vm,path` selects log categories.
  iDroid's GPU path is not a GPU driver inside the guest: the guest Metal driver is replaced
  by a Vulkan-backed shim (`reims-vgpu` / `metal2vulkan` → `gpu-host` → Android
  `AHardwareBuffer`), which is the model for Amity's planned `libvk_amity` ICD (M5).
- **yndronix (zokrezyl/yndronix)** — a musl/nixpkgs userland with no tracer. Its loader lives in
  `nativeLibraryDir` and `mmap`s binaries from app storage, because Android 10+ forbids
  `execve` of files in app data directories; it interposes libc functions with an
  `LD_PRELOAD` shim (`ynss` / `sigsyscatch`) instead of a seccomp SIGSYS handler. Lesson
  for Amity: packaging `ohshim` in `lib/arm64-v8a` is the right call, and patching at the
  libc boundary is an alternative to trapping every syscall.
- **Husk (xishanp/husk)** — glibc loader in the app's native library directory; rewrites GOT
  entries at load time to redirect paths (a "path shim"), handles nested `execve` inside the
  loader, and reports GPU support via Turnip/PanVK tested on Adreno 825. Lesson: per-library
  loaders avoid trapping every syscall, but need GOT/relocation rewriting and are glibc-specific.
- **tryparch** — keeps a supervisor using `SECCOMP_RET_USER_NOTIF` to remap paths, rewrites
  `PT_INTERP`/shebangs and wraps `execve` with an `LD_PRELOAD` helper. Lesson:
  `SECCOMP_RET_USER_NOTIF` (a user-space broker instead of a signal handler) is an option if
  the SIGSYS handler becomes a bottleneck, but it caps throughput more than in-process handling.
- **burrow** — SIGSYS/seccomp trap plus a rootfs-emulation handler, "proot without ptrace":
  closest in spirit to `ohshim`.
- **Droidmony (NarYuki / @OpenHarmony810, announced 28 Dec 2026)** — an Android app that
  runs the HarmonyOS 7.0 userland natively (no VM, no root, no kernel port; "native except
  some syscalls"), which the author describes as reusing Android's Linux kernel ABI for the
  HongMeng userland and filling in the HarmonyOS-specific parts. That is the same model as
  Amity's native engine, so there is no different mechanism to copy. As of 28 Dec 2026
  **no source or APK is public** (GitHub search for Droidmony: 0 repositories; the author's
  NarYuki account has only `harmonyos-dumo`, a firmware/dump link list, and
  `OpenHarmony810` is not a GitHub user); the author said open-sourcing would come "probably
  tomorrow". Re-check before M2; if the source appears, compare its syscall interception and
  fork/exec handling with `ohshim`.

What changes for Amity's plan:

1. **No need to copy iDroid's Mach layer.** OpenHarmony already uses Linux syscalls and musl;
   the native work is path/identity virtualization, fork/exec, `/proc` synthesis and device
   bridges, not a new kernel ABI.
2. **The gap between M1 and M2 is process creation, not loading.** `ohshim` can already load
   the shell and (with alpha.7) real image binaries with their library chain. The next real
   milestone is making guest `fork`/`execve` start a new `ohshim` instance and making the
   child return through the guest entry rather than the host kernel's ELF loader. yndronix/Husk
   and iDroid all show the same requirement; none of them gets a full desktop from merely
   loading binaries.
3. **Diagnostics should name the rejected syscall.** iDroid logs host rejections explicitly;
   Amity's `ohshim` currently returns the errno silently unless verbose path logging is on.
   Adding a "host rejected syscall N" line to `OHSHIM_VERBOSE` output is a cheap next step.
4. **GPU comes last and is a userspace Vulkan bridge** (M5), consistent with both iDroid and
   Husk; it is not part of the QEMU backend.

## 7. Sources

- iDroid: [tiann/iDroid](https://github.com/tiann/iDroid) — `docs/architecture.md`,
  `docs/layers.md`, `docs/contracts/substrate.md`, `gpu/README.md` (read 27–28 Dec 2026).
- reims-vgpu: <https://github.com/steelbrain/reims-vgpu> · metal2vulkan:
  <https://github.com/steelbrain/metal2vulkan> (both GPL-2.0-or-later / LGPL-3.0-or-later at
  the user's choice, per iDroid's `gpu/README.md`).
- OpenHarmony Vulkan loader: <https://gitee.com/openharmony/third_party_vulkan-loader>
  (`README_OpenHarmony.md`: `libvulkan.so`, ICD manifest scan paths, `VK_OHOS_native_buffer`,
  `VK_OHOS_external_memory`, `libvulkan_swapchain.so`, `VK_OHOS_surface`).
- OpenHarmony graphics: <https://github.com/openharmony/graphic_graphic_2d> (Rosen client /
  base / server layers, Skia with OpenGL/Vulkan/Raster backends, HDI display/gralloc).
- OpenHarmony display HDI: <https://gitee.com/openharmony/drivers_peripheral> (`display`).
- HongMeng kernel Linux-ABI shim: Chen et al., OSDI 2024
  <https://www.usenix.org/conference/osdi24/presentation/chen-haibo>.
- Oniro's OpenHarmony port (HDI/HAL adaptation for phones):
  <https://github.com/eclipse-oniro4openharmony/device_board_oniro>.
- Droidmony (announced, source not yet public): sumahodigest.com article "AndroidでHarmonyOS
  7.0を動かすアプリ「Droidmony」が開発中" (28 Dec 2026), <https://sumahodigest.com/?p=79570>.
- Native Linux-userland-on-Android projects read 28 Dec 2026:
  [zokrezyl/yndronix](https://github.com/zokrezyl/yndronix),
  [xishanp/husk](https://github.com/xishanp/husk), and the project READMEs of tryparch and
  burrow (seccomp `USER_NOTIF` / SIGSYS rootfs shims).