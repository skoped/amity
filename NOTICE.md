# Notices and third-party software

Amity is free software: you can redistribute it and/or modify it under the terms of the
GNU General Public License as published by the Free Software Foundation, either version 2
of the License, or (at your option) any later version. See [LICENSE](LICENSE).

Amity is an independent project. It is not affiliated with, sponsored or endorsed by the
OpenHarmony project, the QEMU project, or the authors of Qemu_Android or ohos-qemu.

## Bundled inside the Amity APK

### QEMU 11.1.3 for Android arm64 (the "engine")

- **Upstream:** [Qemu_Android](https://github.com/OakHerculesTurkey/Qemu_Android) release
  `v0.2.1`, asset `qemu-11.1.3-android-arm64-v8a.tar.gz`.
- **Files bundled, unmodified:**
  - `lib/arm64-v8a/libqemu-system-aarch64.so` — QEMU's `qemu-system-aarch64` built for Android
    arm64-v8a. It is named `.so` only so that Android extracts it from the APK into the app's
    `nativeLibraryDir`, where it can be executed; it is an executable, not a library loaded
    into the app process.
  - `assets/qemu/keymaps/*` — 34 QEMU keymap tables (`en-us` and the full upstream set).
- **How it gets there:** [`scripts/fetch-engine.sh`](scripts/fetch-engine.sh) downloads the
  release at build time and checks its SHA-256
  (`d0cb12a06a2481b674e229c7d12f32eb8d776fca5b79e3fc47ff2ce97c2d29cf`). The binary is **not**
  committed to this repository; every build fetches it from the upstream release.
- **License:** GPL-2.0-or-later. QEMU itself is GPL-2.0. The engine statically links other
  free-software libraries (among them GLib, pixman, libslirp, EDK2 and SeaBIOS) under their
  own licenses; the Qemu_Android repository contains the build script, patches and notes that
  describe the build.
- **Corresponding source:** the Qemu_Android repository at tag `v0.2.1` (its `build.sh`,
  `scripts/`, `patches/` and `cross/`), together with the QEMU and dependency sources they
  fetch. QEMU source releases are at <https://www.qemu.org/>.
- **Trademark:** "QEMU" is a trademark of Fabrice Bellard. Neither Qemu_Android nor Amity is
  an official part of the QEMU project.

### Java sources adapted from Qemu_Android

The following Amity source files are adapted from the Android app in Qemu_Android
(`android-app/app/src/main/java/com/oakherculesturkey/qemu/`). They are modified for Amity:
renamed packages, different embedding (no AndroidX), bug fixes (VNC connection teardown and
cut-text handling, download recovery) and extra input hooks (extra-keys row, touchpad toggle).

| Amity file | Adapted from (Qemu_Android v0.2.1) | License |
| --- | --- | --- |
| `app/src/main/java/com/amity/app/vnc/RfbClient.java` | `core/RfbClient.java` | GPL-2.0-or-later |
| `app/src/main/java/com/amity/app/vnc/Keysyms.java` | `core/Keysyms.java` | GPL-2.0-or-later |
| `app/src/main/java/com/amity/app/vnc/Modifiers.java` | `core/Modifiers.java` | GPL-2.0-or-later |
| `app/src/main/java/com/amity/app/ui/VncView.java` | `VncView.java` | GPL-2.0-or-later |
| `app/src/main/java/com/amity/app/LocalConn.java` | `LocalConn.java` | GPL-2.0-or-later |

The adapted files remain under GPL-2.0-or-later and carry a header saying so. Everything else
in this repository (Amity's own code) is GPL-2.0-or-later as well.

### Java libraries packaged in the APK

All are Apache-2.0. Copyright their respective authors (the Apache Software Foundation; JetBrains s.r.o.).

| Library | Version | Used for |
| --- | --- | --- |
| Apache Commons Compress | 1.27.1 | gzip + tar extraction in `TarExtractor` |
| Apache Commons IO | 2.17.0 | pulled in by Commons Compress |
| Apache Commons Codec | 1.17.1 | pulled in by Commons Compress |
| Apache Commons Lang | 3.16.0 | pulled in by Commons Compress |
| Kotlin standard library | 2.2.10 | placed on the runtime classpath by the Android Gradle plugin |
| JetBrains annotations | 13.0 | pulled in by the Kotlin standard library |

Test-only dependency (not in the APK): JUnit 4.13.2, Eclipse Public License 1.0.

Build tooling (Android Gradle Plugin 9.5.3, Gradle 9.6.0) is fetched by Gradle and is not
redistributed in the APK.

## Downloaded on the device at runtime (not part of the APK)

### OpenHarmony QEMU image

- **Upstream:** [harmony-contrib/ohos-qemu](https://github.com/harmony-contrib/ohos-qemu) release
  `v20261213`, asset `openharmony-qemu-arm64-arm64_virt-phone.tar.gz`
  (1,137,629,525 bytes, SHA-256
  `8845bc4b98548f85e9778890911c2295abdb3cec0ff3c51aa24d27038aeb87c6`).
- **What Amity does with it:** downloads it on request from the upstream GitHub release, checks
  the release's `SHA256SUMS` and the pinned hash above, unpacks it into the app's private
  storage, and does not modify it.
- **License:** the image is a build of OpenHarmony (Apache-2.0) and other components; each
  component keeps its own license. The ohos-qemu packaging repository is MIT-licensed. See
  upstream for details.
- Amity does not redistribute this image. The URL, size and hash are pinned in
  [`AmityConfig.java`](app/src/main/java/com/amity/app/core/AmityConfig.java).

## Trademarks

OpenHarmony, Android, QEMU and all other names are the property of their respective owners.
