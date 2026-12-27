/*
 * Amity - OpenHarmony on Android (QEMU/TCG developer preview)
 * Adapted from Qemu_Android (https://github.com/OakHerculesTurkey/Qemu_Android),
 * android-app/.../LocalConn.java, Copyright (c) the Qemu_Android contributors.
 * Licensed under the GNU General Public License v2.0 or later; see LICENSE.
 * Modified for Amity (package, app integration, bug fixes and extra input hooks).
 */

package com.amity.app;

import android.net.LocalSocket;
import android.net.LocalSocketAddress;

import java.io.Closeable;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/** Connection to one of QEMU's unix sockets inside the app's private dir. */
final class LocalConn implements Closeable {
    public final LocalSocket socket;
    public final InputStream in;
    public final OutputStream out;

    private LocalConn(LocalSocket s) throws IOException {
        socket = s;
        in = s.getInputStream();
        out = s.getOutputStream();
    }

    /** Connects, retrying while QEMU is still starting up. */
    public static LocalConn connect(File path, long timeoutMs) throws IOException {
        long end = System.currentTimeMillis() + timeoutMs;
        IOException last = null;
        while (true) {
            LocalSocket s = new LocalSocket();
            try {
                s.connect(new LocalSocketAddress(path.getAbsolutePath(),
                        LocalSocketAddress.Namespace.FILESYSTEM));
                return new LocalConn(s);
            } catch (IOException e) {
                last = e;
                try {
                    s.close();
                } catch (IOException ignored) {
                }
            }
            if (System.currentTimeMillis() > end) throw last;
            try {
                Thread.sleep(150);
            } catch (InterruptedException ie) {
                throw new IOException("interrupted");
            }
        }
    }

    @Override
    public void close() throws IOException {
        try {
            socket.shutdownInput();
        } catch (IOException ignored) {
        }
        socket.close();
    }
}

