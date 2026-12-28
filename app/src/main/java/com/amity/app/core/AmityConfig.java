package com.amity.app.core;

/** Pinned upstream artifacts. Bump these together with scripts/fetch-proot.sh when upstream changes. */
public final class AmityConfig {
    private AmityConfig() {}

    public static final String APP_VERSION = "0.4.0-alpha.1";

    // Arch Linux ARM aarch64 rootfs: https://archlinuxarm.org (official "latest" tarball, 5 Aug 2026).
    // Only HTTPS mirrors are listed: os.archlinuxarm.org redirects to plain-HTTP mirrors, which this
    // app (usesCleartextTraffic=false) does not follow.
    public static final String ROOTFS_ASSET = "ArchLinuxARM-aarch64-latest.tar.gz";
    public static final long ROOTFS_SIZE = 829367415L;
    public static final String ROOTFS_SHA256 =
            "42a4eeaa038994ffd31fa173256ef2f0ef511358eeb41b9ea1f8626391b9b319";
    public static final String[] ROOTFS_URLS = {
            "https://mi.us.mirror.archlinuxarm.org/os/" + ROOTFS_ASSET,
            "https://fl.us.mirror.archlinuxarm.org/os/" + ROOTFS_ASSET,
    };
    public static final String ROOTFS_PAGE = "https://archlinuxarm.org/platforms/armv8/generic";

    // Termux proot 5.1.107.106 and its two runtime libraries, packaged by scripts/fetch-proot.sh.
    public static final String TERMUX_POOL_URL = "https://packages-cf.termux.dev/apt/termux-main/pool/main/";
    public static final String PROOT_VERSION = "5.1.107.106";
    public static final String PROOT_DEB_PATH = "p/proot/proot_" + PROOT_VERSION + "_aarch64.deb";
    public static final String PROOT_DEB_SHA256 =
            "0ac16044ed235e085e9f18ad834ae96220ef46d60a81449b60a65aa18de7c5fa";
    public static final String TALLOC_VERSION = "2.6.0";
    public static final String TALLOC_DEB_PATH = "libt/libtalloc/libtalloc_" + TALLOC_VERSION + "_aarch64.deb";
    public static final String TALLOC_DEB_SHA256 =
            "9e1a28ccd53d96cf3f45ee51275f006f642cada4ee551dc38a1a96d4978d753d";
    public static final String SHMEM_VERSION = "0.7";
    public static final String SHMEM_DEB_PATH =
            "liba/libandroid-shmem/libandroid-shmem_" + SHMEM_VERSION + "_aarch64.deb";
    public static final String SHMEM_DEB_SHA256 =
            "0da3a24d558b93c92bcf8d611e0826a99ff96e396b148e6cdf33b47c47c57ff6";

    /** Download (about 0.8 GB) + unpacked files (about 2 GB) + room for packages. */
    public static final long MIN_FREE_BYTES = 6L * 1024L * 1024L * 1024L;
}
