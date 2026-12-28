package com.amity.app.core;

/** Pinned upstream artifacts. Bump these together with QemuCommand when upstream changes. */
public final class AmityConfig {
    private AmityConfig() {}

    public static final String APP_VERSION = "0.2.0-alpha.6";

    // OpenHarmony QEMU image: https://github.com/harmony-contrib/ohos-qemu
    public static final String OHOS_REPO = "harmony-contrib/ohos-qemu";
    public static final String OHOS_RELEASE = "v20261213";
    public static final String OHOS_ASSET = "openharmony-qemu-arm64-arm64_virt-phone.tar.gz";
    public static final long OHOS_ASSET_SIZE = 1137629525L;
    public static final String OHOS_ASSET_SHA256 =
            "8845bc4b98548f85e9778890911c2295abdb3cec0ff3c51aa24d27038aeb87c6";
    public static final String OHOS_RELEASE_URL =
            "https://github.com/" + OHOS_REPO + "/releases/download/" + OHOS_RELEASE + "/";
    public static final String OHOS_ASSET_URL = OHOS_RELEASE_URL + OHOS_ASSET;
    public static final String OHOS_SUMS_URL = OHOS_RELEASE_URL + "SHA256SUMS";
    public static final String OHOS_RELEASE_PAGE =
            "https://github.com/" + OHOS_REPO + "/releases/tag/" + OHOS_RELEASE;

    // QEMU engine: https://github.com/OakHerculesTurkey/Qemu_Android (GPL-2.0)
    public static final String ENGINE_REPO = "OakHerculesTurkey/Qemu_Android";
    public static final String ENGINE_TAG = "v0.2.1";
    public static final String QEMU_VERSION = "11.1.3";
    public static final String ENGINE_ASSET = "qemu-11.1.3-android-arm64-v8a.tar.gz";
    public static final String ENGINE_URL = "https://github.com/" + ENGINE_REPO
            + "/releases/download/" + ENGINE_TAG + "/" + ENGINE_ASSET;
    public static final String ENGINE_SHA256 =
            "d0cb12a06a2481b674e229c7d12f32eb8d776fca5b79e3fc47ff2ce97c2d29cf";
    public static final String QEMU_BIN_NAME = "libqemu-system-aarch64.so";

    public static final String GITHUB_API_HEADERS_ACCEPT = "application/vnd.github+json";
    public static final long MIN_FREE_BYTES = 6L * 1024L * 1024L * 1024L; // download + extraction + data
}
