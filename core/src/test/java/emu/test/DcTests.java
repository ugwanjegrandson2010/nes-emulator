package emu.test;

import emu.CoreRegistry;
import emu.dc.DcBus;
import emu.dc.DcCore;
import emu.dc.DcCpu;
import emu.dc.DcDisc;
import emu.dc.DcIso9660;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/** Verifies the Dreamcast bring-up core: SH-4 execution, disc reading, boot and video output. */
public final class DcTests {

    public interface Reporter {
        void check(String name, boolean ok, String detail);
    }

    private static final int LOAD = 0x8C010000;

    private DcTests() {
    }

    public static void run(Reporter reporter) throws Exception {
        sh4Arithmetic(reporter);
        sh4ShiftsAndExtend(reporter);
        sh4Multiply(reporter);
        sh4DelaySlot(reporter);
        sh4Calls(reporter);
        sh4Memory(reporter);
        sh4Branches(reporter);
        sh4Countdown(reporter);
        isoReading(reporter);
        gdiReading(reporter);
        bootFromDisc(reporter);
        framebufferOutput(reporter);
        saveState(reporter);
        registry(reporter);
    }

    // ---- SH-4 ---------------------------------------------------------------

    /** Places a program at the boot address and returns a CPU ready to run it. */
    private static DcCpu program(int... words) {
        DcBus bus = new DcBus();
        for (int i = 0; i < words.length; i++) {
            bus.write16(LOAD + i * 2, words[i]);
        }
        DcCpu cpu = new DcCpu(bus);
        cpu.setPc(LOAD);
        return cpu;
    }

    private static void run(DcCpu cpu, int instructions) {
        for (int i = 0; i < instructions; i++) {
            cpu.step();
        }
    }

    private static void sh4Arithmetic(Reporter reporter) {
        DcCpu cpu = program(
                0xE105,   // mov #5,r1
                0xE203,   // mov #3,r2
                0x312C,   // add r2,r1        r1 = 8
                0xE30F,   // mov #15,r3
                0x3138,   // sub r3,r1        r1 = -7
                0xE4FF);  // mov #-1,r4
        run(cpu, 6);
        reporter.check("Dreamcast SH-4: mov/add/sub",
                cpu.r[1] == -7 && cpu.r[2] == 3 && cpu.r[4] == -1,
                "r1=" + cpu.r[1] + " r2=" + cpu.r[2] + " r4=" + cpu.r[4]);
    }

    private static void sh4ShiftsAndExtend(Reporter reporter) {
        DcCpu shifts = program(
                0xE101,   // mov #1,r1
                0x4128,   // shll16 r1
                0x4129,   // shlr16 r1
                0x4108);  // shll2 r1
        run(shifts, 4);
        reporter.check("Dreamcast SH-4: shll16/shlr16/shll2",
                shifts.r[1] == 4, "r1=" + shifts.r[1]);

        DcCpu extend = program(
                0xE1AB,   // mov #-85,r1
                0x611E,   // exts.b r1,r1
                0xE30F,   // mov #15,r3
                0x633C);  // extu.b r3,r3
        run(extend, 4);
        reporter.check("Dreamcast SH-4: exts.b sign-extends and extu.b masks",
                extend.r[1] == -85 && extend.r[3] == 15,
                "r1=" + extend.r[1] + " r3=" + extend.r[3]);
    }

    private static void sh4Multiply(Reporter reporter) {
        DcCpu cpu = program(
                0xE107,   // mov #7,r1
                0xE205,   // mov #5,r2
                0x0127);  // mul.l r2,r1
        run(cpu, 3);
        reporter.check("Dreamcast SH-4: mul.l writes MACL", cpu.macl == 35,
                "macl=" + cpu.macl);
    }

    private static void sh4DelaySlot(Reporter reporter) {
        DcCpu cpu = program(
                0xE101,   // 0x00 mov #1,r1
                0xA002,   // 0x02 bra 0x0A
                0xE102,   // 0x04 mov #2,r1   <- delay slot executes
                0xE163,   // 0x06 mov #99,r1  <- skipped
                0xE164,   // 0x08 mov #100,r1 <- skipped
                0xE105);  // 0x0A mov #5,r1
        run(cpu, 4);
        reporter.check("Dreamcast SH-4: the branch delay slot runs before the jump",
                cpu.r[1] == 5 && cpu.pc == LOAD + 0x0C,
                "r1=" + cpu.r[1] + " pc=0x" + Integer.toHexString(cpu.pc));
    }

    private static void sh4Calls(Reporter reporter) {
        DcCpu cpu = program(
                0xE109,   // 0x00 mov #9,r1
                0xB002,   // 0x02 bsr 0x0A
                0x0009,   // 0x04 nop (delay slot)
                0xE163,   // 0x06 mov #99,r1   <- return lands here
                0x0009,   // 0x08 nop
                0xE10B,   // 0x0A mov #11,r1   <- callee
                0x000B,   // 0x0C rts
                0x0009);  // 0x0E nop (delay slot)
        run(cpu, 7);
        reporter.check("Dreamcast SH-4: bsr/rts return to the caller",
                cpu.r[1] == 99 && cpu.pc == LOAD + 0x08,
                "r1=" + cpu.r[1] + " pc=0x" + Integer.toHexString(cpu.pc));
    }

    private static void sh4Memory(Reporter reporter) {
        DcBus bus = new DcBus();
        bus.write16(LOAD, 0xD003);        // mov.l @(0x0C,PC),r0 -> literal at LOAD+0x10
        bus.write16(LOAD + 2, 0xE1AF);    // mov #-81,r1
        bus.write16(LOAD + 4, 0x2012);    // mov.l r1,@r0
        bus.write16(LOAD + 6, 0x6002);    // mov.l @r0,r0
        bus.write32(LOAD + 0x10, 0x0C010000);
        DcCpu cpu = new DcCpu(bus);
        cpu.setPc(LOAD);
        run(cpu, 4);
        reporter.check("Dreamcast SH-4: PC-relative literal, store and load",
                bus.read32(0x0C010000) == -81 && cpu.r[0] == -81,
                "mem=" + bus.read32(0x0C010000) + " r0=" + cpu.r[0]);
    }

    private static void sh4Branches(Reporter reporter) {
        DcCpu unequal = program(
                0xE000,   // 0x00 mov #0,r0
                0xE107,   // 0x02 mov #7,r1
                0x8807,   // 0x04 cmp/eq #7,r0
                0x8902,   // 0x06 bt 0x0C  (not taken)
                0xE163,   // 0x08 mov #99,r1
                0x0009,   // 0x0A nop
                0xE105);  // 0x0C mov #5,r1
        run(unequal, 6);
        reporter.check("Dreamcast SH-4: bt is not taken when T is clear",
                unequal.r[1] == 99 && unequal.r[0] == 0,
                "r1=" + unequal.r[1]);

        DcCpu taken = program(
                0xE107,   // mov #7,r1
                0xE207,   // mov #7,r2
                0x3120);  // cmp/eq r2,r1
        run(taken, 3);
        reporter.check("Dreamcast SH-4: cmp/eq sets T for equal registers", taken.t,
                "t=" + taken.t);

        DcCpu notTaken = program(
                0xE107,   // mov #7,r1
                0xE207,   // mov #7,r2
                0x3120);  // cmp/eq r2,r1
        run(notTaken, 2);
        reporter.check("Dreamcast SH-4: T stays clear before the compare runs",
                !notTaken.t, "t=" + notTaken.t);
    }

    private static void sh4Countdown(Reporter reporter) {
        DcCpu cpu = program(
                0xE103,   // 0x00 mov #3,r1
                0x4110,   // 0x02 dt r1
                0x8BFD);  // 0x04 bf 0x02
        run(cpu, 12);
        reporter.check("Dreamcast SH-4: dt/bf countdown loop ends on zero",
                cpu.r[1] == 0 && cpu.t, "r1=" + cpu.r[1] + " t=" + cpu.t);
    }

    // ---- disc ---------------------------------------------------------------

    /** Builds a minimal ISO9660 image with one file at the root. */
    static byte[] buildIso(String name, byte[] payload) {
        int fileSectors = Math.max(1, (payload.length + 2047) / 2048);
        int total = 18 + fileSectors;
        byte[] iso = new byte[total * 2048];

        byte[] pvd = new byte[2048];
        pvd[0] = 1;
        pvd[1] = 'C';
        pvd[2] = 'D';
        pvd[3] = '0';
        pvd[4] = '0';
        pvd[5] = '1';
        pvd[6] = 1;   // volume descriptor version
        writeBoth(pvd, 80, total);
        writeRecord(pvd, 156, 17, 2048, 2, new byte[0], (byte) 0);
        System.arraycopy(pvd, 0, iso, 16 * 2048, 2048);

        byte[] dir = new byte[2048];
        int offset = 0;
        offset += writeRecord(dir, offset, 17, 2048, 2, new byte[]{0}, (byte) 0);
        offset += writeRecord(dir, offset, 17, 2048, 2, new byte[]{1}, (byte) 0);
        writeRecord(dir, offset, 18, payload.length, 0,
                (name + ";1").getBytes(StandardCharsets.US_ASCII), (byte) 0);
        System.arraycopy(dir, 0, iso, 17 * 2048, 2048);
        System.arraycopy(payload, 0, iso, 18 * 2048, payload.length);
        return iso;
    }

    private static int writeRecord(byte[] out, int offset, int lba, int length, int flags,
            byte[] name, byte id) {
        int recordLength = 33 + name.length;
        if ((recordLength & 1) != 0) {
            recordLength++;
        }
        out[offset] = (byte) recordLength;
        out[offset + 1] = 0;
        writeBoth(out, offset + 2, lba);
        writeBoth(out, offset + 10, length);
        out[offset + 18] = 126;   // 2026
        out[offset + 19] = 11;
        out[offset + 20] = 30;
        out[offset + 25] = (byte) flags;
        out[offset + 28] = 1;
        out[offset + 32] = (byte) name.length;
        System.arraycopy(name, 0, out, offset + 33, name.length);
        return recordLength;
    }

    private static void writeBoth(byte[] out, int offset, int value) {
        out[offset] = (byte) value;
        out[offset + 1] = (byte) (value >>> 8);
        out[offset + 2] = (byte) (value >>> 16);
        out[offset + 3] = (byte) (value >>> 24);
        out[offset + 4] = (byte) (value >>> 24);
        out[offset + 5] = (byte) (value >>> 16);
        out[offset + 6] = (byte) (value >>> 8);
        out[offset + 7] = (byte) value;
    }

    private static void isoReading(Reporter reporter) {
        byte[] payload = new byte[3000];
        for (int i = 0; i < payload.length; i++) {
            payload[i] = (byte) (i * 7 + 3);
        }
        byte[] iso = buildIso("1ST_READ.BIN", payload);
        DcIso9660 fs = new DcIso9660(DcDisc.fromIso(iso));
        byte[] read = fs.readFile("1st_read.bin");
        boolean same = read != null && read.length == payload.length;
        if (same) {
            for (int i = 0; i < payload.length; i++) {
                if (read[i] != payload[i]) {
                    same = false;
                    break;
                }
            }
        }
        reporter.check("Dreamcast ISO9660: finds and reads 1ST_READ.BIN", same,
                read == null ? "file not found" : read.length + " bytes");
        reporter.check("Dreamcast ISO9660: a missing file is reported as absent",
                fs.readFile("NOT_THERE.BIN") == null, "unexpected hit");
    }

    private static void gdiReading(Reporter reporter) throws Exception {
        Path dir = Files.createTempDirectory("dc-gdi");
        byte[] payload = {1, 2, 3, 4};
        byte[] iso = buildIso("1ST_READ.BIN", payload);
        int sectors = iso.length / 2048;
        byte[] raw = new byte[sectors * 2352];
        for (int s = 0; s < sectors; s++) {
            int base = s * 2352;
            raw[base] = 0x00;
            raw[base + 11] = (byte) 0xFF;   // sync tail
            raw[base + 15] = 1;             // Mode 1: payload at offset 16
            System.arraycopy(iso, s * 2048, raw, base + 16, 2048);
        }
        write(new File(dir.toFile(), "track03.iso"), raw);
        File gdi = new File(dir.toFile(), "game.gdi");
        write(gdi, ("3\n"
                + "1 0 0 2352 track01.bin 0\n"
                + "2 1 0 2352 track02.raw 0\n"
                + "3 45000 4 2352 track03.iso 0\n").getBytes(StandardCharsets.ISO_8859_1));

        byte[] read = new DcIso9660(DcDisc.fromGdi(gdi)).readFile("1ST_READ.BIN");
        reporter.check("Dreamcast GDI: payload is unwrapped from 2352-byte sectors",
                read != null && read.length == payload.length && read[3] == 4,
                read == null ? "no file" : read.length + " bytes");

        DcCore core = new DcCore();
        core.loadRom(gdi);
        reporter.check("Dreamcast core: opens a .gdi from disk", core.machine().isRunning(),
                "not running");
    }

    private static void bootFromDisc(Reporter reporter) throws Exception {
        byte[] boot = {
                (byte) 0x2A, (byte) 0xE0,   // mov #42,r0
                (byte) 0xFE, (byte) 0xAF,   // bra self
                (byte) 0x09, (byte) 0x00,   // nop (delay slot)
        };
        Path dir = Files.createTempDirectory("dc-boot");
        File gdi = new File(dir.toFile(), "boot.gdi");
        write(new File(dir.toFile(), "track03.iso"), buildIso("1ST_READ.BIN", boot));
        write(gdi, "1\n1 45000 4 2048 track03.iso 0\n".getBytes(StandardCharsets.ISO_8859_1));

        DcCore core = new DcCore();
        core.loadRom(gdi);
        core.machine().stepInstructions(2000);
        reporter.check("Dreamcast boot: 1ST_READ.BIN runs from 0x8C010000",
                core.machine().cpu().r[0] == 42 && core.machine().entryPoint() == LOAD,
                "r0=" + core.machine().cpu().r[0]);

        boolean rejected = false;
        try {
            core.loadRom(buildIso("OTHER.BIN", new byte[]{1, 2, 3, 4}));
        } catch (IOException e) {
            rejected = e.getMessage().contains("1ST_READ.BIN");
        }
        reporter.check("Dreamcast boot: a disc without 1ST_READ.BIN is refused", rejected,
                "no exception");
    }

    private static void framebufferOutput(Reporter reporter) throws Exception {
        byte[] program = {
                (byte) 0x03, (byte) 0xD0,   // 0x00 mov.l @(0x0C,PC),r0  (literal 0x10)
                (byte) 0x07, (byte) 0x91,   // 0x02 mov.w @(0x0E,PC),r1  (literal 0x14)
                (byte) 0x11, (byte) 0x20,   // 0x04 mov.w r1,@r0
                (byte) 0xFE, (byte) 0xAF,   // 0x06 bra 0x06
                (byte) 0x09, (byte) 0x00,   // 0x08 nop (delay slot)
                (byte) 0x09, (byte) 0x00,   // 0x0A nop
                (byte) 0x09, (byte) 0x00,   // 0x0C nop
                (byte) 0x09, (byte) 0x00,   // 0x0E nop
                (byte) 0x00, (byte) 0x00, (byte) 0x00, (byte) 0x04,   // 0x10 = 0x04000000
                (byte) 0x00, (byte) 0xF8,   // 0x14 = 0xF800 (RGB565 red)
        };
        Path dir = Files.createTempDirectory("dc-video");
        File gdi = new File(dir.toFile(), "video.gdi");
        write(new File(dir.toFile(), "track03.iso"), buildIso("1ST_READ.BIN", program));
        write(gdi, "1\n1 45000 4 2048 track03.iso 0\n".getBytes(StandardCharsets.ISO_8859_1));

        DcCore core = new DcCore();
        core.loadRom(gdi);
        core.machine().stepInstructions(400);
        core.stepFrame();
        int pixel = core.framebuffer()[0];
        int red = (pixel >>> 16) & 0xFF;
        int green = (pixel >>> 8) & 0xFF;
        reporter.check("Dreamcast video: a VRAM pixel reaches the framebuffer",
                red > 240 && green < 16, "pixel=0x" + Integer.toHexString(pixel));
        reporter.check("Dreamcast video: output is 640x480 at 4:3",
                core.width() == 640 && core.height() == 480
                        && Math.abs(core.aspectRatio() - 4f / 3f) < 0.001f,
                core.width() + "x" + core.height());
    }

    private static void saveState(Reporter reporter) throws Exception {
        DcCore core = new DcCore();
        core.loadRom(buildIso("1ST_READ.BIN", new byte[]{
                (byte) 0x2A, (byte) 0xE0, (byte) 0xFE, (byte) 0xAF, (byte) 0x09, (byte) 0x00}));
        core.machine().stepInstructions(100);
        byte[] state = core.saveState();
        core.machine().cpu().r[0] = 0;
        core.loadState(state);
        reporter.check("Dreamcast save state: registers survive the reload",
                core.machine().cpu().r[0] == 42, "r0=" + core.machine().cpu().r[0]);
    }

    private static void registry(Reporter reporter) {
        reporter.check("Dreamcast is registered as a built-in core",
                CoreRegistry.isSupported("game.gdi")
                        && "Dreamcast".equals(CoreRegistry.coreNameFor("gdi"))
                        && CoreRegistry.createFor("gdi") instanceof DcCore,
                "not registered");
    }

    private static void write(File file, byte[] data) throws IOException {
        FileOutputStream out = new FileOutputStream(file);
        try {
            out.write(data);
        } finally {
            out.close();
        }
    }
}
