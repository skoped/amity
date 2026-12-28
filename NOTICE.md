# Notices and third-party software

Amity is free software: you can redistribute it and/or modify it under the terms of the
GNU General Public License as published by the Free Software Foundation, either version 2
of the License, or (at your option) any later version. See [LICENSE](LICENSE).

Amity is an independent project. It is not affiliated with, sponsored or endorsed by the
Arch Linux project, Arch Linux ARM, the Termux project, the proot developers, STMicroelectronics,
the Samba team, the GNOME Foundation or GNOME project, the Phosh, Phoc or Squeekboard
developers, or Google/Android.

## Bundled inside the Amity APK

### proot 5.1.107.106 and its runtime libraries (from the Termux repository)

Amity executes and links against four prebuilt arm64 binaries taken unmodified from three
packages in the Termux main repository:

| File in the APK | Upstream package | Member extracted | Size | License |
| --- | --- | --- | --- | --- |
| `lib/arm64-v8a/libproot.so` | `proot_5.1.107.106_aarch64.deb` | `bin/proot` | 315,792 B | GPL-2.0-or-later |
| `lib/arm64-v8a/libproot-loader.so` | same package | `libexec/proot/loader` | 18,160 B | GPL-2.0-or-later |
| `lib/arm64-v8a/libtalloc.so` | `libtalloc_2.6.0_aarch64.deb` | `lib/libtalloc.so.2.6.0` | 34,096 B | LGPL-3.0-or-later |
| `lib/arm64-v8a/libandroid-shmem.so` | `libandroid-shmem_0.7_aarch64.deb` | `lib/libandroid-shmem.so` | 14,432 B | 3-clause BSD-style |

- **Where they come from:** `https://packages-cf.termux.dev/apt/termux-main/pool/main/` —
  `p/proot/proot_5.1.107.106_aarch64.deb` (SHA-256
  `0ac16044ed235e085e9f18ad834ae96220ef46d60a81449b60a65aa18de7c5fa`),
  `libt/libtalloc/libtalloc_2.6.0_aarch64.deb` (SHA-256
  `9e1a28ccd53d96cf3f45ee51275f006f642cada4ee551dc38a1a96d4978d753d`) and
  `liba/libandroid-shmem/libandroid-shmem_0.7_aarch64.deb` (SHA-256
  `0da3a24d558b93c92bcf8d611e0826a99ff96e396b148e6cdf33b47c47c57ff6`).
- **How they get there:** [`scripts/fetch-proot.sh`](scripts/fetch-proot.sh) downloads the three
  packages at build time, verifies those SHA-256 values, extracts only the members listed above
  and installs them under `lib*.so` names, because Android only extracts files named `lib*.so`
  from an APK into the app's `nativeLibraryDir` (the one place an app may execute files from).
  The binaries are **not** committed to this repository. The same hashes are pinned in
  `AmityConfig.java`.
- **proot:** a user-space implementation of `chroot`/`mount --bind` based on `ptrace`, originally
  by STMicroelectronics (Cédric Vincent and contributors); the Termux fork is maintained at
  <https://github.com/termux/proot>. Licence: GPL-2.0-or-later. Amity runs `libproot.so` as a
  separate process, not linked into the app. **Corresponding source:** the Termux proot
  repository (<https://github.com/termux/proot>) and its build recipe in the Termux packages
  repository (<https://github.com/termux/termux-packages>).
- **libtalloc 2.6.0:** the Samba talloc memory allocator, <https://talloc.samba.org>. Licence:
  LGPL-3.0-or-later. It is used unmodified as a separate shared library that proot loads at
  run time. Source: the Samba project releases at <https://www.samba.org/> and the Termux
  package build.
- **libandroid-shmem 0.7:** System V shared-memory emulation on Android (for `shmget`, `shmat`,
  `shmdt`, `shmctl`), <https://github.com/termux/libandroid-shmem>, based on earlier work at
  <https://github.com/pelya/android-shmem>. Copyright (c) 2013, Sergii Pylypenko; Copyright
  (c) 2017, Fredrik Fornwall; all rights reserved. It is distributed under a 3-clause BSD-style
  licence: redistribution of source and binary forms is permitted provided the copyright notice,
  the conditions and the disclaimer are retained, and the names of the organisation or its
  contributors are not used to endorse derived products without prior written permission. The
  full text is in the upstream `LICENSE` file.
- The packages' Debian control metadata carries no licence field; the licences above are those
  stated by the upstream projects.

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

### VNC/RFB client source (part of Amity, GPL-2.0-or-later)

The in-app display client in `app/src/main/java/com/amity/app/vnc/` (`RfbClient.java`,
`Modifiers.java`, `Keysyms.java`) and `app/src/main/java/com/amity/app/ui/VncView.java` is
adapted from Qemu_Android (<https://github.com/OakHerculesTurkey/Qemu_Android>), Copyright (c)
the Qemu_Android contributors, licensed under GPL-2.0-or-later. It was modified for Amity
(package names, app integration, bug fixes and extra input hooks). Like the rest of Amity it is
free software under GPL-2.0-or-later; the corresponding source is this repository.

Test-only dependency (not in the APK): JUnit 4.13.2, Eclipse Public License 1.0.

Build tooling (Android Gradle Plugin 9.5.3, Gradle 9.6.0) is fetched by Gradle and is not
redistributed in the APK.

## Downloaded on the device at runtime (not part of the APK)

### Arch Linux ARM aarch64 rootfs

- **Upstream:** the official Arch Linux ARM generic armv8 (aarch64) root filesystem tarball
  `ArchLinuxARM-aarch64-latest.tar.gz` from <https://archlinuxarm.org/platforms/armv8/generic>.
  This build pins the "latest" file of 5 August 2026: **829,367,415 bytes**, SHA-256
  `42a4eeaa038994ffd31fa173256ef2f0ef511358eeb41b9ea1f8626391b9b319`.
- **Mirrors used:** `https://mi.us.mirror.archlinuxarm.org/os/ArchLinuxARM-aarch64-latest.tar.gz`
  and `https://fl.us.mirror.archlinuxarm.org/os/ArchLinuxARM-aarch64-latest.tar.gz` (HTTPS only;
  archlinuxarm.org's `os.` redirector leads to plain-HTTP mirrors, which Amity does not use).
- **What Amity does with it:** on request it asks a mirror for the file size, refuses to
  download if the file no longer has the pinned size, downloads it into app-private storage,
  checks the pinned SHA-256, unpacks it (about 2 GB) unmodified, replaces `etc/resolv.conf` with
  a plain file containing the public resolvers 8.8.8.8 and 8.8.4.4, and writes an
  `.amity-rootfs` marker. Packages installed later with `pacman` come from the repositories
  configured in the rootfs's own `etc/pacman.conf` (Arch Linux ARM's official mirrors).
- **Licences:** the rootfs is a collection of free-software packages, each under its own licence
  (for example bash GPL-3.0-or-later, pacman GPL-2.0-or-later, glibc LGPL-2.1-or-later, coreutils
  GPL-3.0-or-later). Arch Linux ARM also distributes a GPL-2.0 tarball of source packages at
  its mirrors; package licences are recorded in `/usr/share/licenses` and in pacman's package
  metadata inside the rootfs. See <https://archlinuxarm.org> for details.
- Amity does not redistribute this rootfs. The URL, size and hash are pinned in
  [`AmityConfig.java`](app/src/main/java/com/amity/app/core/AmityConfig.java).

### Phosh desktop packages (installed with pacman)

- **Upstream:** the Arch Linux ARM repositories configured in the rootfs's own
  `etc/pacman.conf`. Amity's optional desktop installs `phosh`, `phoc`, `squeekboard`,
  `phosh-mobile-settings`, `gnome-console`, `xdg-desktop-portal-phosh`, `xorg-server-xvfb`,
  `x11vnc`, `xkeyboard-config`, `dbus` and `mesa` (about 525 packages with dependencies,
  including GTK, wlroots, Wayland and PipeWire libraries).
- **What Amity does with them:** on the user's request `pacman` downloads them on the device
  into the app-private rootfs and they are executed there. They are **not** bundled in the APK
  and are not redistributed by Amity.
- **Licences:** each package carries its own free-software licence (for example Phosh, Phoc and
  Squeekboard: GPL-3.0-or-later; GTK and many GNOME libraries: LGPL-2.1-or-later; wlroots:
  MIT; xorg-server: MIT/X11-style; x11vnc: GPL-2.0-or-later; dbus: AFL-2.1/GPL-2.0-or-later;
  Mesa: MIT and others). The exact licences are recorded in each package's metadata and in
  `/usr/share/licenses` inside the rootfs.
- **Phosh** is the GNOME-based phone shell for mobile Linux (<https://phosh.mobi>,
  <https://gitlab.gnome.org/World/Phosh/phosh>). **GNOME Shell's own mobile mode** is not
  packaged for Arch Linux ARM and is not installed by Amity.

## Trademarks

Arch Linux, Arch Linux ARM, Termux, GNOME, Phosh, Android, Linux and all other names are the
property of their respective owners. Amity is not affiliated with or endorsed by any of them.
