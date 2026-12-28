package com.amity.app.vnc;

import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class RfbClientTest {

    private static final class RecordingListener implements RfbClient.Listener {
        final List<String> events = new ArrayList<>();
        final List<int[]> frames = new ArrayList<>();
        final List<Integer> strides = new ArrayList<>();
        final RfbClient[] ref = new RfbClient[1];
        Exception disconnectCause;
        int connectedW = -1, connectedH = -1;
        String name;
        int bell;
        int frameCount;

        @Override
        public void onConnected(String desktopName, int width, int height) {
            name = desktopName;
            connectedW = width;
            connectedH = height;
            events.add("connected");
        }

        @Override
        public void onResize(int width, int height) {
            events.add("resize:" + width + "x" + height);
        }

        @Override
        public void onUpdate(int[] fb, int fbWidth, int x, int y, int w, int h) {
            frames.add(fb.clone());
            strides.add(fbWidth);
        }

        @Override
        public void onFrameComplete() {
            frameCount++;
            if (frameCount == 1) {
                assertTrue(ref[0].hasExtendedKeys());
                ref[0].sendScancode(0x61, 0x1e, true);
            }
        }

        @Override
        public void onBell() {
            bell++;
        }

        @Override
        public void onDisconnected(Exception cause) {
            disconnectCause = cause;
            events.add("disconnected");
        }
    }

    private static void rect(DataOutputStream s, int x, int y, int w, int h, int enc) throws IOException {
        s.writeShort(x);
        s.writeShort(y);
        s.writeShort(w);
        s.writeShort(h);
        s.writeInt(enc);
    }

    /** Writes a Raw rect; pixel ints are 0x00RRGGBB and go on the wire little-endian (B, G, R, 0). */
    private static void raw(DataOutputStream s, int x, int y, int w, int h, int... rgb) throws IOException {
        rect(s, x, y, w, h, 0);
        for (int v : rgb) {
            s.write(v & 0xFF);
            s.write((v >> 8) & 0xFF);
            s.write((v >> 16) & 0xFF);
            s.write((v >> 24) & 0xFF);
        }
    }

    @Test
    public void fullRfb38SessionHandlesRawCopyRectDesktopSizeExtKeysAndCutText() throws Exception {
        ByteArrayOutputStream serverBytes = new ByteArrayOutputStream();
        DataOutputStream s = new DataOutputStream(serverBytes);
        s.write("RFB 003.008\n".getBytes(StandardCharsets.US_ASCII));
        s.writeByte(1);       // one security type
        s.writeByte(1);       // None
        s.writeInt(0);        // security OK
        s.writeShort(4);
        s.writeShort(2);
        s.write(new byte[16]); // server pixel format, overridden by client
        s.writeInt(1);
        s.writeByte('Q');

        // Frame 1: QEMU extended-key ack, Raw, CopyRect, and a second Raw outside the first row.
        s.writeByte(0);
        s.writeByte(0);
        s.writeShort(4);
        rect(s, 0, 0, 0, 0, -258);
        // Raw at (1,0) 2x1. Little-endian 0x00RRGGBB on the wire -> B,G,R,0.
        rect(s, 1, 0, 2, 1, 0);
        s.write(new byte[]{0x33, 0x22, 0x11, 0x00, (byte) 0xCC, (byte) 0xBB, (byte) 0xAA, 0x00});
        // CopyRect (1,0) 2x1 -> (0,0).
        rect(s, 0, 0, 2, 1, 1);
        s.writeShort(1);
        s.writeShort(0);
        raw(s, 3, 1, 1, 1, 0x00445566);

        // Frame 2: desktop resize to 2x1 followed by a raw update in the new size.
        s.writeByte(0);
        s.writeByte(0);
        s.writeShort(2);
        rect(s, 0, 0, 2, 1, -223);
        rect(s, 0, 0, 2, 1, 0);
        s.write(new byte[]{0x03, 0x02, 0x01, 0x00, 0x06, 0x05, 0x04, 0x00});

        // Bell and a ServerCutText of exactly 3 bytes (must not loop on skipBytes).
        s.writeByte(2);
        s.writeByte(3);
        s.write(new byte[3]);
        s.writeInt(3);
        s.write("abc".getBytes(StandardCharsets.US_ASCII));
        s.flush();

        ByteArrayOutputStream clientBytes = new ByteArrayOutputStream();
        RecordingListener l = new RecordingListener();
        RfbClient client = new RfbClient(new ByteArrayInputStream(serverBytes.toByteArray()),
                clientBytes, () -> { }, l);
        l.ref[0] = client;
        client.run();

        // Callback results.
        assertEquals("Q", l.name);
        assertEquals(4, l.connectedW);
        assertEquals(2, l.connectedH);
        // onResize fires first to allocate the framebuffer, then onConnected reports the desktop.
        assertEquals(Arrays.asList("resize:4x2", "connected", "resize:2x1", "disconnected"), l.events);
        assertEquals(2, l.frameCount);
        assertEquals(1, l.bell);
        assertTrue(client.hasExtendedKeys());
        assertTrue(client.isClosed());
        assertNotNull(l.disconnectCause);
        assertTrue(l.disconnectCause instanceof EOFException);

        // Frame 1 final pixels: CopyRect moved (1,0)-(2,0) to (0,0)-(1,0).
        // Frame 1 produced three onUpdate calls (raw, copyrect, raw); index 2 is its final state.
        int[] f1 = l.frames.get(2);
        assertEquals(4, l.strides.get(2).intValue());
        assertEquals(0xFF112233, f1[0]);
        assertEquals(0xFFAABBCC, f1[1]);
        assertEquals(0xFFAABBCC, f1[2]);
        assertEquals(0xFF000000, f1[3]);
        assertEquals(0xFF445566, f1[7]);

        // Frame 2 was reallocated to 2x1 black before the raw update (fourth update overall).
        int[] f2 = l.frames.get(3);
        assertEquals(2, l.strides.get(3).intValue());
        assertArrayEquals(new int[]{0xFF010203, 0xFF040506}, Arrays.copyOf(f2, 2));

        // Client -> server bytes.
        DataInputStream c = new DataInputStream(new ByteArrayInputStream(clientBytes.toByteArray()));
        byte[] ver = new byte[12];
        c.readFully(ver);
        assertEquals("RFB 003.008\n", new String(ver, StandardCharsets.US_ASCII));
        assertEquals("None security selected", 1, c.readUnsignedByte());
        assertEquals("shared session", 1, c.readUnsignedByte());

        assertEquals(0, c.readUnsignedByte()); // SetPixelFormat
        c.skipBytes(3);
        assertEquals(32, c.readUnsignedByte());
        assertEquals(24, c.readUnsignedByte());
        assertEquals(0, c.readUnsignedByte());
        assertEquals(1, c.readUnsignedByte());
        assertEquals(255, c.readUnsignedShort());
        assertEquals(255, c.readUnsignedShort());
        assertEquals(255, c.readUnsignedShort());
        assertEquals(16, c.readUnsignedByte());
        assertEquals(8, c.readUnsignedByte());
        assertEquals(0, c.readUnsignedByte());
        c.skipBytes(3);

        assertEquals(2, c.readUnsignedByte()); // SetEncodings
        c.skipBytes(1);
        assertEquals(4, c.readUnsignedShort());
        assertEquals(1, c.readInt());     // CopyRect
        assertEquals(0, c.readInt());     // Raw
        assertEquals(-223, c.readInt());  // DesktopSize
        assertEquals(-258, c.readInt());  // QEMU extended key

        // Initial (non-incremental) full request for the original 4x2 size.
        assertEquals(3, c.readUnsignedByte());
        assertEquals(0, c.readUnsignedByte());
        assertEquals(0, c.readUnsignedShort());
        assertEquals(0, c.readUnsignedShort());
        assertEquals(4, c.readUnsignedShort());
        assertEquals(2, c.readUnsignedShort());

        // Extended key event sent from onFrameComplete of frame 1: Shift is down (scancode 0x1e).
        assertEquals(255, c.readUnsignedByte());
        assertEquals(0, c.readUnsignedByte());
        assertEquals(1, c.readUnsignedShort());
        assertEquals(0x61, c.readInt());
        assertEquals(0x1e, c.readInt());

        // Incremental request after frame 1: still the original 4x2 framebuffer.
        assertEquals(3, c.readUnsignedByte());
        assertEquals(1, c.readUnsignedByte());
        assertEquals(0, c.readUnsignedShort());
        assertEquals(0, c.readUnsignedShort());
        assertEquals(4, c.readUnsignedShort());
        assertEquals(2, c.readUnsignedShort());

        // Incremental request after frame 2: the resized 2x1 framebuffer.
        assertEquals(3, c.readUnsignedByte());
        assertEquals(1, c.readUnsignedByte());
        assertEquals(0, c.readUnsignedShort());
        assertEquals(0, c.readUnsignedShort());
        assertEquals(2, c.readUnsignedShort());
        assertEquals(1, c.readUnsignedShort());
        assertEquals("no trailing client messages", -1, c.read());
    }

    @Test
    public void rfb33HandshakeNegotiatesAndRequestsFrame() throws Exception {
        ByteArrayOutputStream serverBytes = new ByteArrayOutputStream();
        DataOutputStream s = new DataOutputStream(serverBytes);
        s.write("RFB 003.003\n".getBytes(StandardCharsets.US_ASCII));
        s.writeInt(1); // security type None as a 32-bit word in RFB 3.3
        s.writeShort(2);
        s.writeShort(2);
        s.write(new byte[16]);
        s.writeInt(0); // empty desktop name
        s.flush();

        ByteArrayOutputStream clientBytes = new ByteArrayOutputStream();
        RecordingListener l = new RecordingListener();
        RfbClient client = new RfbClient(new ByteArrayInputStream(serverBytes.toByteArray()),
                clientBytes, () -> { }, l);
        l.ref[0] = client;
        client.run();

        assertFalse(client.hasExtendedKeys());
        assertEquals(2, l.connectedW);
        assertEquals(2, l.connectedH);
        assertTrue(l.disconnectCause instanceof EOFException);

        DataInputStream c = new DataInputStream(new ByteArrayInputStream(clientBytes.toByteArray()));
        byte[] ver = new byte[12];
        c.readFully(ver);
        assertEquals("RFB 003.003\n", new String(ver, StandardCharsets.US_ASCII));
        assertEquals(1, c.readUnsignedByte()); // shared flag (no security selection byte in 3.3)
        assertEquals(0, c.readUnsignedByte()); // SetPixelFormat follows
    }

    @Test
    public void rejectsServerThatRequiresAuthentication() throws Exception {
        ByteArrayOutputStream serverBytes = new ByteArrayOutputStream();
        DataOutputStream s = new DataOutputStream(serverBytes);
        s.write("RFB 003.008\n".getBytes(StandardCharsets.US_ASCII));
        s.writeByte(1);
        s.writeByte(2); // VNC auth only
        s.flush();

        RecordingListener l = new RecordingListener();
        RfbClient client = new RfbClient(new ByteArrayInputStream(serverBytes.toByteArray()),
                new ByteArrayOutputStream(), () -> { }, l);
        l.ref[0] = client;
        client.run();

        assertNotNull(l.disconnectCause);
        assertTrue(l.disconnectCause.getMessage(), l.disconnectCause.getMessage().contains("authentication"));
        assertTrue(client.isClosed());
    }

    @Test
    public void closeIsIdempotentAndMarksTransportClosed() throws Exception {
        final boolean[] transportClosed = new boolean[1];
        Closeable transport = () -> transportClosed[0] = true;
        RecordingListener l = new RecordingListener();
        RfbClient client = new RfbClient(new ByteArrayInputStream(new byte[0]), new ByteArrayOutputStream(),
                transport, l);
        // run() fails during handshake (empty stream) and closes the transport itself.
        client.run();
        assertTrue(transportClosed[0]);
        assertTrue(client.isClosed());
        client.close();
        assertTrue(transportClosed[0]);
        assertNull(l.name);
    }
}
