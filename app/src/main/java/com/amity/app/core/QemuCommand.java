package com.amity.app.core;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * Builds the QEMU command line for the pinned OpenHarmony arm64 phone image.
 *
 * <p>The arguments mirror the upstream launch/qemu_run.sh in
 * harmony-contrib/ohos-qemu v20261213 (virt machine, Cortex-A57, virtio devices,
 * direct kernel boot), with three Android-specific changes: VNC and QMP use Unix
 * sockets in the app's private run directory, serial output goes to a log file in
 * that directory, and the slirp host-forward for HDC is omitted because Amity does
 * not expose HDC. The guest network itself is still user-mode slirp.
 *
 * <p>Performance flags added for phones (none change what the guest sees):
 * <ul>
 *   <li>{@code -accel tcg,thread=multi,tb-size=512} — one host thread per vCPU and a 512 MiB
 *       translation-block cache instead of QEMU's 32 MiB default, so the code of a large
 *       system is translated once rather than repeatedly.</li>
 *   <li>{@code cache=unsafe} on the three writable disks — guest flushes are acknowledged
 *       instead of forcing a host fsync on every database commit. The data still passes
 *       through the host page cache; only an Android crash or power loss can lose the last
 *       writes, which is acceptable for a throw-away demo VM.</li>
 * </ul>
 * There is deliberately no GPU option here: this QEMU binary is built without OpenGL or
 * virglrenderer, so the phone's Adreno GPU cannot be handed to the guest.
 */
public final class QemuCommand {
    private QemuCommand() {}

    /** Files (relative to the image root) that must exist before QEMU can boot. */
    public static final String[] REQUIRED_IMAGE_FILES = {
            "images/Image",
            "images/ramdisk.img",
            "images/updater.img",
            "images/system.img",
            "images/vendor.img",
            "images/sys_prod.img",
            "images/chip_prod.img",
            "images/userdata.img",
    };

    public static final String CPU = "cortex-a57";
    public static final String MACHINE = "virt";
    /** TCG translation-block cache size in MiB (QEMU's default is 32). */
    public static final int TCG_TB_SIZE_MB = 512;
    /** The full {@code -accel} value: multi-threaded TCG plus the larger TB cache. */
    public static final String ACCEL = "tcg,thread=multi,tb-size=" + TCG_TB_SIZE_MB;
    public static final String NIC_MAC = "12:22:33:44:55:66";

    /**
     * Kernel command line from the upstream launcher. Keep the drive order in
     * {@link #build} in sync with the /dev/block/vdX names below.
     */
    public static final String KERNEL_APPEND =
            "oemmode=rd snd-ens1370.index=0 snd-aloop.index=1 snd-aloop.id=QemuCapture "
                    + "snd-aloop.pcm_substreams=1 buildvariant=eng developer_mode=1 "
                    + "default_boot_device=a003e00.virtio_mmio sn=0023456789 ip=dhcp loglevel=4 "
                    + "console=ttyAMA0,115200 init=/bin/init ohos.boot.hardware=virt "
                    + "root=/dev/ram0 rw "
                    + "ohos.required_mount.system=/dev/block/vde@/usr@ext4@ro,barrier=1@wait,required "
                    + "ohos.required_mount.vendor=/dev/block/vdd@/vendor@ext4@ro,barrier=1@wait,required "
                    + "ohos.required_mount.sys_prod=/dev/block/vdc@/sys_prod@ext4@rw,barrier=1@wait,required "
                    + "ohos.required_mount.chip_prod=/dev/block/vdb@/chip_prod@ext4@rw,barrier=1@wait,required "
                    + "ohos.required_mount.data=/dev/block/vda@/data@f2fs@nosuid,nodev,noatime,usrquota,"
                    + "grpquota,prjquota@wait,required,reservedsize=104857600 rw";

    /**
     * Returns the full argv, starting with the QEMU binary path.
     *
     * @param qemuBin  executable QEMU binary (app nativeLibraryDir/libqemu-system-aarch64.so)
     * @param root     root directory of the unpacked OpenHarmony image (contains images/)
     * @param shareDir QEMU data directory (-L), containing keymaps/ etc.
     * @param runDir   app-private directory for VNC/QMP/serial files
     */
    public static List<String> build(File qemuBin, File root, File shareDir, File runDir,
                                     int width, int height, int memoryMb, int cpus) {
        if (width < 320 || height < 320) throw new IllegalArgumentException("resolution too small");
        if (memoryMb < 512) throw new IllegalArgumentException("memory too small");
        if (cpus < 1) throw new IllegalArgumentException("cpus must be >= 1");
        File images = new File(root, "images");
        File vnc = new File(runDir, "vnc.sock");
        File qmp = new File(runDir, "qmp.sock");
        File serial = new File(runDir, "serial.log");

        List<String> a = new ArrayList<>();
        a.add(qemuBin.getAbsolutePath());
        a.add("-L"); a.add(shareDir.getAbsolutePath());
        a.add("-name"); a.add("Amity OpenHarmony");
        a.add("-machine"); a.add(MACHINE);
        a.add("-cpu"); a.add(CPU);
        a.add("-smp"); a.add(Integer.toString(cpus));
        a.add("-m"); a.add(memoryMb + "M");
        // No KVM/HVF in the app sandbox, so TCG it is; one thread per vCPU and a bigger
        // translation cache (see the class comment) are the two safe speed levers QEMU has.
        a.add("-accel"); a.add(ACCEL);

        a.add("-kernel"); a.add(new File(images, "Image").getAbsolutePath());
        a.add("-initrd"); a.add(new File(images, "ramdisk.img").getAbsolutePath());

        // No host audio sink in this alpha: the guest still sees the ES1370 sound card.
        a.add("-audiodev"); a.add("none,id=ohos_audio");
        a.add("-device"); a.add("es1370,audiodev=ohos_audio");

        // Display + input. VNC listens on a filesystem Unix socket, not a TCP port.
        a.add("-device"); a.add("virtio-gpu-pci,xres=" + width + ",yres=" + height);
        a.add("-vnc"); a.add("unix:" + vnc.getAbsolutePath());
        a.add("-qmp"); a.add("unix:" + qmp.getAbsolutePath() + ",server=on,wait=off");
        a.add("-monitor"); a.add("none");
        a.add("-chardev"); a.add("file,id=ser0,path=" + serial.getAbsolutePath());
        a.add("-serial"); a.add("chardev:ser0");
        a.add("-device"); a.add("virtio-tablet-pci");
        a.add("-device"); a.add("virtio-keyboard-pci");
        a.add("-k"); a.add("en-us");
        a.add("-rtc"); a.add("base=utc,clock=host");

        // User-mode networking (slirp). No hostfwd: Amity does not currently bridge HDC.
        a.add("-netdev"); a.add("user,id=net0");
        a.add("-device"); a.add("virtio-net-device,netdev=net0,mac=" + NIC_MAC);
        a.add("-device"); a.add("virtio-rng-pci,id=rng0");

        // Order matters: QEMU's virt machine assigns the most recently created
        // virtio-mmio device the lowest address. Upstream expects data=vda,
        // chip_prod=vdb, sys_prod=vdc, vendor=vdd, system=vde, updater=vdf.
        addDisk(a, images, "updater", true);
        addDisk(a, images, "system", true);
        addDisk(a, images, "vendor", true);
        addDisk(a, images, "sys_prod", false);
        addDisk(a, images, "chip_prod", false);
        addDisk(a, images, "userdata", false);

        a.add("-append"); a.add(KERNEL_APPEND);
        return a;
    }

    private static void addDisk(List<String> a, File images, String id, boolean lockOff) {
        // Writable disks (sys_prod, chip_prod, userdata) skip host fsyncs; see the class comment.
        String drive = "if=none,file=" + new File(images, id + ".img").getAbsolutePath()
                + ",format=raw,id=" + id + (lockOff ? ",file.locking=off" : ",cache=unsafe");
        a.add("-drive"); a.add(drive);
        a.add("-device"); a.add("virtio-blk-device,drive=" + id + ",serial=" + id);
    }
}
