package com.amity.app.core;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class QemuCommandTest {
    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private List<String> build() throws Exception {
        File root = tmp.newFolder("image-root");
        File share = tmp.newFolder("share");
        File run = tmp.newFolder("run");
        return QemuCommand.build(new File("/native/libqemu-system-aarch64.so"), root, share, run,
                720, 1280, 3072, 4);
    }

    private static String valueAfter(List<String> argv, String flag) {
        int i = argv.indexOf(flag);
        assertTrue("missing flag " + flag, i >= 0 && i + 1 < argv.size());
        return argv.get(i + 1);
    }

    private static int indexOfPrefix(List<String> argv, String prefix) {
        for (int i = 0; i < argv.size(); i++) {
            if (argv.get(i).startsWith(prefix)) return i;
        }
        return -1;
    }

    @Test
    public void mirrorsUpstreamMachineAndUsesTcgOnly() throws Exception {
        List<String> a = build();
        // On a device this is /native/libqemu-system-aarch64.so; File normalises the path on the test host.
        assertEquals(new File("/native/libqemu-system-aarch64.so").getAbsolutePath(), a.get(0));
        assertEquals("virt", valueAfter(a, "-machine"));
        assertEquals("cortex-a57", valueAfter(a, "-cpu"));
        // Multi-threaded TCG and a 512 MiB translation cache; still no KVM/HVF anywhere.
        assertEquals("tcg,thread=multi,tb-size=512", valueAfter(a, "-accel"));
        assertEquals(QemuCommand.ACCEL, valueAfter(a, "-accel"));
        assertEquals("4", valueAfter(a, "-smp"));
        assertEquals("3072M", valueAfter(a, "-m"));
        assertEquals("en-us", valueAfter(a, "-k"));
        assertEquals("none,id=ohos_audio", valueAfter(a, "-audiodev"));
        assertEquals("Amity OpenHarmony", valueAfter(a, "-name"));
        assertFalse("KVM must never be requested", a.contains("kvm"));
        assertFalse("HVF must never be requested", a.contains("hvf"));
    }

    @Test
    public void driveOrderMapsTheBlockDevicesUpstreamExpects() throws Exception {
        List<String> a = build();
        List<String> order = new ArrayList<>();
        for (int i = 0; i < a.size() - 1; i++) {
            if ("-drive".equals(a.get(i))) {
                String spec = a.get(i + 1);
                int idAt = spec.indexOf(",id=");
                assertTrue(spec, idAt > 0);
                String id = spec.substring(idAt + 4);
                int comma = id.indexOf(',');
                if (comma >= 0) id = id.substring(0, comma);
                order.add(id);
            }
        }
        assertEquals(java.util.Arrays.asList(
                "updater", "system", "vendor", "sys_prod", "chip_prod", "userdata"), order);

        // The six virtio-blk devices must be created in the same order as the drives.
        List<String> devices = new ArrayList<>();
        for (int i = 0; i < a.size() - 1; i++) {
            if ("-device".equals(a.get(i)) && a.get(i + 1).startsWith("virtio-blk-device")) {
                devices.add(a.get(i + 1));
            }
        }
        assertEquals(6, devices.size());
        for (int i = 0; i < order.size(); i++) {
            assertTrue(devices.get(i), devices.get(i).contains("drive=" + order.get(i)));
            assertTrue(devices.get(i), devices.get(i).contains("serial=" + order.get(i)));
        }
        // Only read-only images disable host file locking upstream.
        int updater = indexOfPrefix(a, "if=none,file=") - 1;
        assertTrue(a.get(updater + 1).contains("id=updater,file.locking=off"));
        int userdataDrive = -1;
        for (int i = 0; i < a.size(); i++) {
            if (a.get(i).startsWith("if=none,file=") && a.get(i).contains("id=userdata")) userdataDrive = i;
        }
        assertTrue(userdataDrive > 0);
        assertFalse(a.get(userdataDrive).contains("file.locking=off"));
        // Writable disks (sys_prod, chip_prod, userdata) skip host fsyncs; read-only ones keep default caching.
        for (int i = 0; i < a.size(); i++) {
            String s = a.get(i);
            if (!s.startsWith("if=none,file=")) continue;
            boolean writable = s.contains("id=sys_prod") || s.contains("id=chip_prod") || s.contains("id=userdata");
            if (writable) {
                assertTrue(s, s.contains(",cache=unsafe"));
            } else {
                assertFalse(s, s.contains("cache=unsafe"));
            }
        }
    }

    @Test
    public void kernelCommandLineKeepsUpstreamMountMapping() throws Exception {
        List<String> a = build();
        String append = valueAfter(a, "-append");
        assertEquals(QemuCommand.KERNEL_APPEND, append);
        assertTrue(append.contains("root=/dev/ram0 rw"));
        assertTrue(append.contains("ohos.required_mount.system=/dev/block/vde@/usr@ext4@ro,barrier=1@wait,required"));
        assertTrue(append.contains("ohos.required_mount.vendor=/dev/block/vdd@/vendor@ext4@ro,barrier=1@wait,required"));
        assertTrue(append.contains("ohos.required_mount.sys_prod=/dev/block/vdc@/sys_prod@ext4@rw,barrier=1@wait,required"));
        assertTrue(append.contains("ohos.required_mount.chip_prod=/dev/block/vdb@/chip_prod@ext4@rw,barrier=1@wait,required"));
        assertTrue(append.contains("ohos.required_mount.data=/dev/block/vda@/data@f2fs@nosuid,nodev,noatime,usrquota,grpquota,prjquota@wait,required,reservedsize=104857600 rw"));
        assertTrue(append.contains("default_boot_device=a003e00.virtio_mmio"));
        assertTrue(append.contains("console=ttyAMA0,115200"));
        assertTrue(append.contains("snd-ens1370.index=0"));
    }

    @Test
    public void displayNetworkAndSocketsAreLocalAndUnforwarded() throws Exception {
        List<String> a = build();
        int gpu = indexOfPrefix(a, "virtio-gpu-pci,");
        assertTrue(gpu > 0);
        assertEquals("virtio-gpu-pci,xres=720,yres=1280", a.get(gpu));
        String vnc = valueAfter(a, "-vnc");
        assertTrue(vnc, vnc.startsWith("unix:"));
        assertTrue(vnc, vnc.endsWith("vnc.sock"));
        String qmp = valueAfter(a, "-qmp");
        assertTrue(qmp, qmp.startsWith("unix:"));
        assertTrue(qmp, qmp.endsWith("qmp.sock,server=on,wait=off"));
        assertEquals("user,id=net0", valueAfter(a, "-netdev"));
        assertFalse("no host forwarding is exposed in this alpha", valueAfter(a, "-netdev").contains("hostfwd"));
        assertTrue(valueAfter(a, "-append").contains("ip=dhcp"));
        assertTrue(valueAfter(a, "-kernel").endsWith("images" + File.separator + "Image"));
        assertTrue(valueAfter(a, "-initrd").endsWith("images" + File.separator + "ramdisk.img"));
        // The serial chardev writes to the run directory rather than the console.
        int chardev = indexOfPrefix(a, "file,id=ser0,path=");
        assertTrue(chardev > 0);
        assertTrue(a.get(chardev), a.get(chardev).endsWith("serial.log"));
        // Every required image file is referenced by the drive arguments.
        for (String rel : QemuCommand.REQUIRED_IMAGE_FILES) {
            String suffix = rel.replace('/', File.separatorChar);
            boolean found = false;
            for (String s : a) if (s.contains(suffix)) found = true;
            assertTrue("argv does not reference " + rel, found);
        }
    }

    @Test
    public void rejectsInvalidResources() throws Exception {
        File root = tmp.newFolder("root2");
        File share = tmp.newFolder("share2");
        File run = tmp.newFolder("run2");
        File bin = new File("qemu");
        try {
            QemuCommand.build(bin, root, share, run, 100, 1280, 2048, 2);
            fail("expected small resolution to be rejected");
        } catch (IllegalArgumentException expected) {
            // ok
        }
        try {
            QemuCommand.build(bin, root, share, run, 720, 1280, 256, 2);
            fail("expected small memory to be rejected");
        } catch (IllegalArgumentException expected) {
            // ok
        }
        try {
            QemuCommand.build(bin, root, share, run, 720, 1280, 2048, 0);
            fail("expected zero cpus to be rejected");
        } catch (IllegalArgumentException expected) {
            // ok
        }
    }
}
