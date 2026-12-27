package com.amity.app.core;

import android.content.Context;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Properties;

/** App-private locations for the downloaded OpenHarmony image and bundled QEMU data. */
public final class ImageStore {
    private ImageStore() {}

    public static File downloadsDir(Context c) {
        return new File(c.getFilesDir(), "downloads");
    }

    /** Resumable download target. Renamed only after the checksum matches. */
    public static File archivePart(Context c) {
        return new File(downloadsDir(c), AmityConfig.OHOS_ASSET + ".part");
    }

    public static File imageDir(Context c) {
        return new File(c.getFilesDir(), "ohos-image");
    }

    public static File stagingDir(Context c) {
        return new File(c.getFilesDir(), "ohos-staging");
    }

    public static File markerFile(Context c) {
        return new File(imageDir(c), ".amity-ready");
    }

    public static File shareDir(Context c) {
        return new File(c.getFilesDir(), "qemu-share");
    }

    public static File runDir(Context c) {
        return new File(c.getFilesDir(), "run");
    }

    public static File vncSocket(Context c) {
        return new File(runDir(c), "vnc.sock");
    }

    public static File qmpSocket(Context c) {
        return new File(runDir(c), "qmp.sock");
    }

    public static File tmpDir(Context c) {
        return new File(c.getCacheDir(), "qemu-tmp");
    }

    public static File qemuBin(Context c) {
        return new File(c.getApplicationInfo().nativeLibraryDir, AmityConfig.QEMU_BIN_NAME);
    }

    public static Map<String, String> readMarker(Context c) {
        Map<String, String> out = new LinkedHashMap<>();
        File f = markerFile(c);
        if (!f.isFile()) return out;
        Properties p = new Properties();
        try (FileInputStream in = new FileInputStream(f)) {
            p.load(in);
        } catch (IOException ignored) {
            return out;
        }
        for (String k : p.stringPropertyNames()) out.put(k, p.getProperty(k));
        return out;
    }

    public static File rootDir(Context c) {
        String root = readMarker(c).get("root");
        if (root == null || root.isEmpty() || root.contains("/") || root.contains("\\") || root.equals("..")) {
            return null;
        }
        return new File(imageDir(c), root);
    }

    public static boolean isInstalled(Context c) {
        Map<String, String> m = readMarker(c);
        if (!AmityConfig.OHOS_RELEASE.equals(m.get("release"))
                || !AmityConfig.OHOS_ASSET_SHA256.equals(m.get("sha256"))) {
            return false;
        }
        File root = rootDir(c);
        if (root == null || !root.isDirectory()) return false;
        for (String rel : QemuCommand.REQUIRED_IMAGE_FILES) {
            if (!new File(root, rel).isFile()) return false;
        }
        return true;
    }

    public static void writeMarker(Context c, File root, long files, long bytes) throws IOException {
        if (!imageDir(c).isDirectory() && !imageDir(c).mkdirs()) {
            throw new IOException("Cannot create " + imageDir(c));
        }
        Map<String, String> m = new LinkedHashMap<>();
        m.put("release", AmityConfig.OHOS_RELEASE);
        m.put("asset", AmityConfig.OHOS_ASSET);
        m.put("sha256", AmityConfig.OHOS_ASSET_SHA256);
        m.put("root", root.getName());
        m.put("files", Long.toString(files));
        m.put("uncompressedBytes", Long.toString(bytes));
        m.put("installedAt", Long.toString(System.currentTimeMillis() / 1000L));
        StringBuilder sb = new StringBuilder("# Amity image marker\n");
        for (Map.Entry<String, String> e : m.entrySet()) {
            sb.append(e.getKey()).append('=').append(e.getValue()).append('\n');
        }
        try (FileOutputStream out = new FileOutputStream(markerFile(c))) {
            out.write(sb.toString().getBytes(StandardCharsets.UTF_8));
        }
    }

    public static void deleteRecursively(File f) {
        if (f == null || !f.exists()) return;
        File[] kids = f.listFiles();
        if (kids != null) {
            for (File k : kids) deleteRecursively(k);
        }
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }
}
