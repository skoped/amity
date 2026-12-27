package com.amity.app.core;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class DownloaderTest {
    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private TestServer server;

    @org.junit.After
    public void stopServer() throws IOException {
        if (server != null) server.close();
    }

    // ---- Minimal HTTP/1.1 test server (no extra dependencies) -------------------

    private interface Handler {
        void handle(Request req, Response resp) throws IOException;
    }

    private static final class Request {
        String path;
        final Map<String, String> headers = new HashMap<>();

        String header(String name) {
            return headers.get(name.toLowerCase(Locale.ROOT));
        }
    }

    private static final class Response {
        private final OutputStream out;
        private final Map<String, String> headers = new HashMap<>();

        Response(OutputStream out) {
            this.out = out;
        }

        Response header(String name, String value) {
            headers.put(name, value);
            return this;
        }

        void send(int code, byte[] body) throws IOException {
            StringBuilder sb = new StringBuilder("HTTP/1.1 ").append(code).append(" X\r\n");
            sb.append("Content-Length: ").append(body == null ? 0 : body.length).append("\r\n");
            for (Map.Entry<String, String> e : headers.entrySet()) {
                sb.append(e.getKey()).append(": ").append(e.getValue()).append("\r\n");
            }
            sb.append("Connection: close\r\n\r\n");
            out.write(sb.toString().getBytes(StandardCharsets.ISO_8859_1));
            if (body != null) out.write(body);
            out.flush();
        }

        /** Advertises {@code advertised} bytes but sends only {@code sendBytes}, then closes. */
        void sendTruncated(int code, byte[] body, int advertised, int sendBytes) throws IOException {
            String head = "HTTP/1.1 " + code + " X\r\nContent-Length: " + advertised
                    + "\r\nConnection: close\r\n\r\n";
            out.write(head.getBytes(StandardCharsets.ISO_8859_1));
            out.write(body, 0, sendBytes);
            out.flush();
        }
    }

    private static final class TestServer implements Closeable {
        private final ServerSocket socket;
        private final Handler handler;
        private volatile boolean closed;

        TestServer(Handler handler) throws IOException {
            this.handler = handler;
            this.socket = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
            Thread t = new Thread(this::acceptLoop, "test-http-accept");
            t.setDaemon(true);
            t.start();
        }

        String base() {
            return "http://127.0.0.1:" + socket.getLocalPort();
        }

        private void acceptLoop() {
            while (!closed) {
                try {
                    Socket s = socket.accept();
                    Thread t = new Thread(() -> serve(s), "test-http-conn");
                    t.setDaemon(true);
                    t.start();
                } catch (IOException e) {
                    if (!closed) {
                        // Socket was closed or a transient accept failure; stop cleanly.
                        return;
                    }
                }
            }
        }

        private void serve(Socket s) {
            try (Socket sock = s) {
                InputStream in = sock.getInputStream();
                ByteArrayOutputStream head = new ByteArrayOutputStream();
                int b;
                while ((b = in.read()) != -1) {
                    head.write(b);
                    int n = head.size();
                    if (n >= 4) {
                        byte[] a = head.toByteArray();
                        if (a[n - 4] == '\r' && a[n - 3] == '\n' && a[n - 2] == '\r' && a[n - 1] == '\n') break;
                    }
                }
                String[] lines = head.toString("ISO-8859-1").split("\r\n");
                if (lines.length == 0 || lines[0].isEmpty()) return;
                Request req = new Request();
                String[] first = lines[0].split(" ");
                req.path = first.length > 1 ? first[1] : "/";
                for (int i = 1; i < lines.length; i++) {
                    int colon = lines[i].indexOf(':');
                    if (colon > 0) {
                        req.headers.put(lines[i].substring(0, colon).trim().toLowerCase(Locale.ROOT),
                                lines[i].substring(colon + 1).trim());
                    }
                }
                Response resp = new Response(sock.getOutputStream());
                handler.handle(req, resp);
            } catch (IOException ignored) {
                // A client that dropped the connection early is expected in retry tests.
            }
        }

        @Override
        public void close() throws IOException {
            closed = true;
            socket.close();
        }
    }

    private String serve(Handler handler) throws IOException {
        server = new TestServer(handler);
        return server.base();
    }

    private static byte[] payload(int n) {
        byte[] b = new byte[n];
        for (int i = 0; i < n; i++) b[i] = (byte) (i * 31 + 7);
        return b;
    }

    // ---- Tests -----------------------------------------------------------------

    @Test
    public void checksumForParsesStandardAndPrefixedLines() {
        String sums = "# generated\n"
                + "aaaa  openharmony-qemu-arm64-arm64_virt-phone.tar.gz\r\n"
                + "BBBB *openharmony-qemu-x86_64.tar.gz\n"
                + "cccc  ./dist/openharmony-qemu-arm64-arm64_virt-phone.tar.gz\n"
                + "dddd  other.tar.gz\n";
        assertEquals("aaaa", Downloader.checksumFor(sums, "openharmony-qemu-arm64-arm64_virt-phone.tar.gz"));
        assertEquals("bbbb", Downloader.checksumFor(sums, "openharmony-qemu-x86_64.tar.gz"));
        assertEquals("dddd", Downloader.checksumFor(sums, "other.tar.gz"));
        assertNull(Downloader.checksumFor(sums, "missing.tar.gz"));
        assertNull(Downloader.checksumFor("", "anything"));
        assertNull(Downloader.checksumFor("malformed-line-without-hash-or-name", "anything"));
    }

    @Test
    public void checksumForPrefersAnExactAssetNameOverAPathSuffix() {
        String sums = "1111  dist/openharmony.tar.gz\n"
                + "2222  openharmony.tar.gz\n";
        assertEquals("2222", Downloader.checksumFor(sums, "openharmony.tar.gz"));
    }

    @Test
    public void pinnedConstantsMatchTheReleaseChecksumFormat() {
        assertEquals("8845bc4b98548f85e9778890911c2295abdb3cec0ff3c51aa24d27038aeb87c6",
                Downloader.checksumFor("8845bc4b98548f85e9778890911c2295abdb3cec0ff3c51aa24d27038aeb87c6  "
                        + "openharmony-qemu-arm64-arm64_virt-phone.tar.gz\n", AmityConfig.OHOS_ASSET));
        assertTrue(AmityConfig.OHOS_ASSET_URL.startsWith("https://github.com/harmony-contrib/ohos-qemu/releases/download/"));
        assertTrue(AmityConfig.OHOS_ASSET_URL.endsWith("/" + AmityConfig.OHOS_ASSET));
        assertTrue(AmityConfig.ENGINE_URL.startsWith("https://github.com/OakHerculesTurkey/Qemu_Android/releases/download/"));
        assertTrue(AmityConfig.MIN_FREE_BYTES >= 6L * 1024 * 1024 * 1024);
    }

    @Test
    public void sha256MatchesKnownVector() throws Exception {
        File f = tmp.newFile("abc.bin");
        Files.write(f.toPath(), "abc".getBytes(StandardCharsets.US_ASCII));
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
                Downloader.sha256(f));
    }

    @Test
    public void fetchTextFollowsRedirectsAndReportsHttpErrors() throws Exception {
        String base = serve((req, resp) -> {
            if (req.path.equals("/redirect")) {
                resp.header("Location", "/text").send(302, null);
            } else if (req.path.equals("/text")) {
                resp.send(200, "hello sums\n".getBytes(StandardCharsets.UTF_8));
            } else {
                resp.send(404, "not found".getBytes(StandardCharsets.UTF_8));
            }
        });
        assertEquals("hello sums\n", Downloader.fetchText(base + "/redirect", 1024));
        try {
            Downloader.fetchText(base + "/missing", 1024);
            fail("expected HTTP 404");
        } catch (IOException e) {
            assertTrue(e.getMessage(), e.getMessage().startsWith("HTTP 404"));
            assertTrue(e.getMessage(), e.getMessage().contains("not found"));
        }
    }

    @Test
    public void resumesFromAnExistingPartialFile() throws Exception {
        final byte[] data = payload(300_000);
        final AtomicInteger rangeRequests = new AtomicInteger();
        final String[] rangeSeen = new String[1];
        String base = serve((req, resp) -> {
            String range = req.header("Range");
            if (range != null) {
                rangeRequests.incrementAndGet();
                rangeSeen[0] = range;
                int start = Integer.parseInt(range.substring("bytes=".length(), range.indexOf('-')));
                byte[] rest = java.util.Arrays.copyOfRange(data, start, data.length);
                resp.header("Content-Range", "bytes " + start + "-" + (data.length - 1) + "/" + data.length);
                resp.send(206, rest);
            } else {
                resp.send(200, data);
            }
        });
        File part = new File(tmp.getRoot(), "image.part");
        byte[] head = java.util.Arrays.copyOfRange(data, 0, 120_000);
        Files.write(part.toPath(), head);

        Downloader.downloadResumable(base + "/file", part, data.length, (done, total, note) -> { });

        assertArrayEquals(data, Files.readAllBytes(part.toPath()));
        assertEquals(1, rangeRequests.get());
        assertEquals("bytes=120000-", rangeSeen[0]);
    }

    @Test
    public void restartsCleanlyWhenServerIgnoresRange() throws Exception {
        final byte[] data = payload(90_000);
        final AtomicInteger fullRequests = new AtomicInteger();
        String base = serve((req, resp) -> {
            fullRequests.incrementAndGet();
            resp.send(200, data);
        });
        File part = new File(tmp.getRoot(), "ignored.part");
        Files.write(part.toPath(), "not the right bytes".getBytes(StandardCharsets.US_ASCII));

        Downloader.downloadResumable(base + "/file", part, data.length, (done, total, note) -> { });

        assertArrayEquals(data, Files.readAllBytes(part.toPath()));
        assertEquals(1, fullRequests.get());
    }

    @Test
    public void retriesAndResumesAfterAShortResponse() throws Exception {
        final byte[] data = payload(180_000);
        final AtomicInteger requests = new AtomicInteger();
        String base = serve((req, resp) -> {
            int n = requests.incrementAndGet();
            String range = req.header("Range");
            if (n == 1) {
                // Advertise the full length, send only part, then close the socket.
                resp.sendTruncated(200, data, data.length, 70_000);
                return;
            }
            int start = range == null ? 0 : Integer.parseInt(range.substring("bytes=".length(), range.indexOf('-')));
            byte[] rest = java.util.Arrays.copyOfRange(data, start, data.length);
            if (start > 0) {
                resp.header("Content-Range", "bytes " + start + "-" + (data.length - 1) + "/" + data.length);
                resp.send(206, rest);
            } else {
                resp.send(200, rest);
            }
        });
        File part = new File(tmp.getRoot(), "short.part");

        Downloader.downloadResumable(base + "/file", part, data.length, (done, total, note) -> { });

        assertArrayEquals(data, Files.readAllBytes(part.toPath()));
        assertEquals(2, requests.get());
    }

    @Test
    public void dropsAStalePartialFileAfterHttp416() throws Exception {
        final byte[] data = payload(40_000);
        final AtomicInteger requests = new AtomicInteger();
        String base = serve((req, resp) -> {
            requests.incrementAndGet();
            if (req.header("Range") != null) {
                resp.send(416, "range not satisfiable".getBytes(StandardCharsets.UTF_8));
            } else {
                resp.send(200, data);
            }
        });
        File part = new File(tmp.getRoot(), "stale.part");
        try (FileOutputStream out = new FileOutputStream(part)) {
            out.write("stale".getBytes(StandardCharsets.US_ASCII));
        }

        Downloader.downloadResumable(base + "/file", part, data.length, (done, total, note) -> { });

        assertArrayEquals(data, Files.readAllBytes(part.toPath()));
        assertEquals(2, requests.get());
    }
}
