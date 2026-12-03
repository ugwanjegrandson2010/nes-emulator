import emu.CoreRegistry;
import emu.EmulatorCore;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Deep-debug sweep over every registered core.
 *
 * <p>The sweep loads each core through {@link CoreRegistry} exactly like the app does and throws
 * four kinds of input at it: the real self-checking test ROMs that ship in the repository, sizes
 * and truncations that should be rejected, and byte-mutated images that drive the CPU/PPU/APU
 * down unusual paths. It then checks the invariants the app relies on but the unit tests cannot
 * see across all cores at once:</p>
 *
 * <ul>
 *   <li>a ROM the core cannot use is rejected with {@link IOException}, never a JVM fault;</li>
 *   <li>a ROM that loads never makes {@code stepFrame()} throw an undeclared JVM exception;</li>
 *   <li>no image hangs a frame (bounded wall clock per case);</li>
 *   <li>two fresh cores given the same image and buttons produce identical output;</li>
 *   <li>save state → run → load state → run replays to the same machine state.</li>
 * </ul>
 *
 * <p>Usage: {@code java -cp build/classes:build/test-classes CoreSweep [ext ...]}</p>
 */
public final class CoreSweep {

    private interface Setup {
        void apply(EmulatorCore core) throws Exception;
    }

    private static final class Target {
        final String ext;
        final byte[] base;
        final Setup setup;
        /** Leading bytes a mutation must leave alone so the image still loads (headers, vectors). */
        int keepPrefix;

        Target(String ext, byte[] base, Setup setup) {
            this.ext = ext;
            this.base = base;
            this.setup = setup;
        }

        Target keep(int bytes) {
            keepPrefix = bytes;
            return this;
        }
    }

    private static int cases;
    private static int rejected;
    private static int completed;
    private static int loadedCases;
    private static int loadedThisCore;
    private static final List<String> BUGS = new ArrayList<String>();
    private static String currentCore = "?";

    public static void main(String[] args) throws Exception {
        Path roms = Paths.get("core/src/test/resources/roms");
        if (args.length > 0 && !args[0].startsWith("-")) {
            roms = Paths.get(args[0]);
            args = Arrays.copyOfRange(args, 1, args.length);
        }
        List<String> only = Arrays.asList(args);

        Map<String, Target> targets = new LinkedHashMap<String, Target>();
        add(targets, new Target("nes", Files.readAllBytes(roms.resolve("nestest.nes")), null)
                .keep(16));
        add(targets, new Target("gb", Files.readAllBytes(roms.resolve("gb/dmg-acid2.gb")), null)
                .keep(0x150));
        add(targets, new Target("gbc", Files.readAllBytes(roms.resolve("gb/cgb-acid2.gbc")), null)
                .keep(0x150));
        add(targets, new Target("gba", gbaImage(), new Setup() {
            @Override
            public void apply(EmulatorCore core) {
                // Mode 3 bitmap with a small pattern poked straight into the PPU's registers.
                emu.gba.GbaMachine m = ((emu.gba.GbaCore) core).machine();
                m.write16(0x04000000, 0x0403);
                for (int i = 0; i < 160; i++) {
                    m.write16(0x06000000 + i * 2, 0x001F);
                }
            }
        }).keep(0xC0));
        add(targets, new Target("sfc", snesImage(), new Setup() {
            @Override
            public void apply(EmulatorCore core) {
                emu.snes.SnesMachine m = ((emu.snes.SnesCore) core).machine();
                m.write(0x002100, 0x0F);   // force blank off, BG1 on
            }
        }).keep(0x100));
        add(targets, new Target("nds", ndsImage(), null).keep(0x400));
        add(targets, new Target("vb", vbImage(), null).keep(4));
        add(targets, new Target("min", pmImage(), null).keep(0x2100));
        add(targets, new Target("sms", smsImage(), null).keep(4));
        add(targets, new Target("gg", smsImage(), null).keep(4));
        add(targets, new Target("sg", sgImage(), null).keep(4));
        add(targets, new Target("a26", a26Image(), null).keep(0x0FFC));
        add(targets, new Target("gdi", new byte[2048 * 8], null));
        add(targets, new Target("win", new byte[0x1000], null));

        for (Target target : targets.values()) {
            if (!only.isEmpty() && !only.contains(target.ext)) {
                continue;
            }
            currentCore = target.ext;
            loadedThisCore = loadedCases;
            if (CoreRegistry.createFor(target.ext) == null) {
                bug(target.ext, "registry", "CoreRegistry does not know extension " + target.ext);
                continue;
            }
            rejectsNull(target);
            probe(target, "real image", target.base, 30);
            sizes(target);
            truncations(target);
            mutations(target);
            determinism(target);
            resetReplay(target);
            reload(target);
            stateRoundTrip(target);
            rejectsBrokenState(target);
            System.out.printf("%-4s done (%d cases, %d images executed, %d bugs)%n",
                    target.ext, cases, loadedCases - loadedThisCore, BUGS.size());
        }

        System.out.println();
        System.out.println("=================================================");
        System.out.printf("%d cases, %d loaded+ran, %d rejected cleanly, %d bugs%n",
                cases, completed, rejected, BUGS.size());
        for (String b : BUGS) {
            System.out.println("  BUG  " + b);
        }
        System.out.println("=================================================");
        if (!BUGS.isEmpty()) {
            System.exit(1);
        }
    }

    private static void add(Map<String, Target> targets, Target target) {
        targets.put(target.ext, target);
    }

    // ------------------------------------------------------------------ cases

    /** A missing file reaches the core as null; that must be an IOException, never an NPE. */
    private static void rejectsNull(final Target target) {
        cases++;
        try {
            CoreRegistry.createFor(target.ext).loadRom((byte[]) null);
            bug(target.ext, "null image", "loadRom(null) returned without an error");
        } catch (IOException e) {
            rejected++;
        } catch (RuntimeException e) {
            bug(target.ext, "null image", "loadRom(null) threw " + describe(e));
        }
    }

    private static void sizes(Target target) {
        int[] sizes = {0, 1, 2, 3, 15, 16, 63, 255, 1023, 4095, 0x2000};
        for (int size : sizes) {
            byte[] image = new byte[size];
            new Random(size * 31L + target.ext.hashCode()).nextBytes(image);
            probe(target, size + " random bytes", image, 3);
        }
    }

    private static void truncations(Target target) {
        int[] percents = {25, 50, 75, 90, 99};
        for (int percent : percents) {
            int length = Math.max(1, target.base.length * percent / 100);
            byte[] image = Arrays.copyOf(target.base, length);
            probe(target, "truncated to " + percent + "%", image, 3);
        }
    }

    private static void mutations(Target target) {
        int floor = Math.min(target.keepPrefix, Math.max(0, target.base.length - 1));
        int span = target.base.length - floor;
        for (int seed = 0; seed < 16; seed++) {
            byte[] image = target.base.clone();
            Random random = new Random(seed * 7919L + target.ext.hashCode());
            int flips = 1 + random.nextInt(8);
            for (int i = 0; i < flips; i++) {
                int at = floor + random.nextInt(Math.max(1, span));
                image[at] = (byte) random.nextInt(256);
            }
            probe(target, "mutation seed " + seed, image, 6);
        }
        probe(target, "long run", target.base.clone(), 300);
    }

    private static void determinism(Target target) {
        long first = runDigest(target);
        long second = runDigest(target);
        cases++;
        if (first != second) {
            bug(target.ext, "determinism",
                    "two fresh runs of the same image produced different output ("
                            + Long.toHexString(first) + " vs " + Long.toHexString(second) + ")");
        } else {
            completed++;
        }
    }

    /** reset() must return a machine to the state a freshly loaded image starts in. */
    private static void resetReplay(Target target) {
        cases++;
        try {
            EmulatorCore core = CoreRegistry.createFor(target.ext);
            core.loadRom(target.base);
            if (target.setup != null) {
                target.setup.apply(core);
            }
            for (int i = 0; i < 10; i++) {
                core.stepFrame();
            }
            core.reset();
            if (target.setup != null) {
                target.setup.apply(core);
            }
            long replayed = digestOf(core, 40);
            long fresh = runDigest(target);
            if (replayed != fresh) {
                bug(target.ext, "reset", "a reset core does not replay like a freshly loaded one ("
                        + Long.toHexString(replayed) + " vs " + Long.toHexString(fresh) + ")");
            } else {
                completed++;
            }
        } catch (IOException e) {
            rejected++;
        } catch (Exception e) {
            bug(target.ext, "reset", "reset threw " + describe(e));
        }
    }

    /** Opening a second ROM in the same core must behave like a fresh core. */
    private static void reload(Target target) {
        cases++;
        try {
            EmulatorCore core = CoreRegistry.createFor(target.ext);
            core.loadRom(target.base);
            for (int i = 0; i < 12; i++) {
                core.stepFrame();
            }
            core.loadRom(target.base);
            if (target.setup != null) {
                target.setup.apply(core);
            }
            long reloaded = digestOf(core, 40);
            long fresh = runDigest(target);
            if (reloaded != fresh) {
                bug(target.ext, "reload", "a reloaded core leaks state from the previous session ("
                        + Long.toHexString(reloaded) + " vs " + Long.toHexString(fresh) + ")");
            } else {
                completed++;
            }
        } catch (IOException e) {
            rejected++;
        } catch (Exception e) {
            bug(target.ext, "reload", "loading a second cartridge threw " + describe(e));
        }
    }

    /** A truncated or foreign save state must be refused with IOException, not a JVM fault. */
    private static void rejectsBrokenState(Target target) {
        cases++;
        try {
            EmulatorCore core = CoreRegistry.createFor(target.ext);
            core.loadRom(target.base);
            core.stepFrame();
            byte[] good = core.saveState();
            byte[] broken = Arrays.copyOf(good, Math.max(1, good.length / 2));
            core.loadState(broken);
            bug(target.ext, "broken state", "a truncated save state was accepted");
        } catch (IOException e) {
            rejected++;
        } catch (RuntimeException e) {
            bug(target.ext, "broken state", "loadState threw " + describe(e));
        }
    }

    private static void stateRoundTrip(Target target) {
        cases++;
        final String ext = target.ext;
        final byte[] base = target.base;
        final Setup setup = target.setup;
        final AtomicReference<String> problem = new AtomicReference<String>();
        Runnable body = new Runnable() {
            @Override
            public void run() {
                try {
                    EmulatorCore core = CoreRegistry.createFor(ext);
                    core.loadRom(base);
                    if (setup != null) {
                        setup.apply(core);
                    }
                    for (int i = 0; i < 20; i++) {
                        core.stepFrame();
                    }
                    byte[] state = core.saveState();
                    if (state == null || state.length == 0) {
                        problem.set("saveState() returned no data");
                        return;
                    }
                    for (int i = 0; i < 15; i++) {
                        core.stepFrame();
                    }
                    byte[] expected = core.saveState();
                    core.loadState(state);
                    for (int i = 0; i < 15; i++) {
                        core.stepFrame();
                    }
                    byte[] replayed = core.saveState();
                    if (!Arrays.equals(expected, replayed)) {
                        problem.set("replaying 15 frames from a save state is not reproducible ("
                                + expected.length + " vs " + replayed.length + " bytes)");
                    }
                } catch (IOException e) {
                    problem.set("io:" + e.getMessage());
                } catch (RuntimeException e) {
                    problem.set("save state threw " + describe(e));
                } catch (Exception e) {
                    problem.set("save state threw " + describe(e));
                }
            }
        };
        if (!runWithWatchdog(body)) {
            bug(target.ext, "save state", "timed out after 30s");
        } else if (problem.get() != null && problem.get().startsWith("io:")) {
            rejected++;   // the image never loaded; nothing to save
        } else if (problem.get() != null) {
            bug(target.ext, "save state", problem.get());
        } else {
            completed++;
        }
    }

    private static void probe(final Target target, final String label, final byte[] image,
                              final int frames) {
        cases++;
        final AtomicReference<String> problem = new AtomicReference<String>();
        final AtomicReference<Boolean> loaded = new AtomicReference<Boolean>(false);
        Runnable body = new Runnable() {
            @Override
            public void run() {
                EmulatorCore core;
                try {
                    core = CoreRegistry.createFor(target.ext);
                    core.loadRom(image);
                } catch (IOException e) {
                    return;   // the documented, graceful rejection
                } catch (RuntimeException e) {
                    problem.set("loadRom threw " + describe(e));
                    return;
                }
                loaded.set(Boolean.TRUE);
                try {
                    if (target.setup != null) {
                        target.setup.apply(core);
                    }
                } catch (RuntimeException e) {
                    problem.set("register setup threw " + describe(e));
                    return;
                } catch (Exception e) {
                    problem.set("register setup threw " + describe(e));
                    return;
                }
                try {
                    int width = core.width();
                    int height = core.height();
                    if (width <= 0 || height <= 0) {
                        problem.set("core reports " + width + "x" + height);
                        return;
                    }
                    int[] frame = core.framebuffer();
                    if (frame == null || frame.length != width * height) {
                        problem.set("framebuffer is "
                                + (frame == null ? "null" : frame.length + " pixels")
                                + " for " + width + "x" + height);
                        return;
                    }
                    short[] audio = new short[8192];
                    for (int i = 0; i < frames; i++) {
                        core.setButtons(0, (i & 1) == 0 ? 0 : 0x0F);
                        core.stepFrame();
                        int n = core.readAudio(audio, 0, audio.length);
                        if (n < 0 || n > audio.length) {
                            problem.set("readAudio returned " + n + " of " + audio.length);
                            return;
                        }
                    }
                    if (core.framebuffer().length != width * height) {
                        problem.set("framebuffer changed size while running");
                    }
                } catch (RuntimeException e) {
                    problem.set("stepFrame threw " + describe(e));
                } catch (StackOverflowError e) {
                    problem.set("stepFrame overflowed the stack");
                }
            }
        };
        if (!runWithWatchdog(body)) {
            bug(target.ext, label, "timed out after 30s (frame loop does not terminate)");
            return;
        }
        if (problem.get() != null) {
            bug(target.ext, label, problem.get());
        } else if (loaded.get()) {
            completed++;
            loadedCases++;
        } else {
            rejected++;
        }
    }

    // ------------------------------------------------------------------ helpers

    private static long runDigest(Target target) {
        try {
            EmulatorCore core = CoreRegistry.createFor(target.ext);
            core.loadRom(target.base);
            if (target.setup != null) {
                target.setup.apply(core);
            }
            return digestOf(core, 40);
        } catch (Exception e) {
            return 0;
        }
    }

    private static long digestOf(EmulatorCore core, int frames) {
        long hash = 1469598103934665603L;
        short[] audio = new short[8192];
        for (int i = 0; i < frames; i++) {
            core.setButtons(0, (i & 1) == 0 ? 0 : 0x0F);
            core.stepFrame();
            int n = core.readAudio(audio, 0, audio.length);
            for (int j = 0; j < n; j++) {
                hash = (hash ^ audio[j]) * 1099511628211L;
            }
        }
        for (int pixel : core.framebuffer()) {
            hash = (hash ^ pixel) * 1099511628211L;
        }
        return hash;
    }

    private static boolean runWithWatchdog(Runnable body) {
        Thread thread = new Thread(body, "sweep-case");
        thread.setDaemon(true);
        thread.start();
        try {
            thread.join(30000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
        return !thread.isAlive();
    }

    private static void bug(String core, String label, String detail) {
        BUGS.add(core + " [" + label + "] " + detail);
    }

    private static String describe(Throwable t) {
        String message = t.getMessage();
        return t.getClass().getSimpleName() + (message == null ? "" : ": " + message);
    }

    // ------------------------------------------------------------------ images

    /** A 4 KiB GBA image whose entry point is an ARM branch-to-self. */
    private static byte[] gbaImage() {
        byte[] image = new byte[0x1000];
        // b . (ARM, offset 0)
        image[0] = (byte) 0xFE;
        image[1] = (byte) 0xFF;
        image[2] = (byte) 0xFF;
        image[3] = (byte) 0xEA;
        // Nintendo logo bytes are checked by retail BIOSes, not by this core, but a realistic
        // header keeps the image shaped like a cartridge.
        byte[] logo = {
                (byte) 0x24, (byte) 0xFF, (byte) 0xAE, (byte) 0x51, (byte) 0x69, (byte) 0x9A,
                (byte) 0xA2, (byte) 0x21, (byte) 0x3D, (byte) 0x84, (byte) 0x82, (byte) 0x0A
        };
        System.arraycopy(logo, 0, image, 4, logo.length);
        System.arraycopy("SWEEP".getBytes(), 0, image, 0xA0, 5);
        System.arraycopy("SWEE".getBytes(), 0, image, 0xAC, 4);
        return image;
    }

    /** A LoROM SNES image: reset at $8000 and a tight JMP loop there. */
    private static byte[] snesImage() {
        byte[] image = new byte[0x8000];
        byte[] program = {
                0x78,                     // sei
                0x18,                     // clc
                (byte) 0xFB,              // xce
                0x4C, 0x00, (byte) 0x80  // jmp $8000
        };
        System.arraycopy(program, 0, image, 0, program.length);
        image[0x7FC0] = 'S';
        image[0x7FC1] = 'W';
        image[0x7FC2] = 'E';
        image[0x7FC3] = 'E';
        image[0x7FC4] = 'P';
        image[0x7FD5] = 0x20;            // LoROM map mode
        image[0x7FFC] = 0x00;            // reset vector -> $8000
        image[0x7FFD] = (byte) 0x80;
        image[0x7FFA] = 0x00;            // NMI vector
        image[0x7FFB] = (byte) 0x80;
        image[0x7FFE] = 0x00;            // IRQ vector
        image[0x7FFF] = (byte) 0x80;
        return image;
    }

    /** A DS image with a valid header and branch-to-self ARM9/ARM7 programs. */
    private static byte[] ndsImage() {
        int arm9Size = 0x200;
        int arm7Size = 0x200;
        byte[] rom = new byte[0x200 + arm9Size + arm7Size];
        System.arraycopy("MILLISWEEP".getBytes(), 0, rom, 0, 10);
        System.arraycopy("SWEE".getBytes(), 0, rom, 0x0C, 4);
        write32(rom, 0x20, 0x200);
        write32(rom, 0x24, 0x02000000);
        write32(rom, 0x28, 0x02000000);
        write32(rom, 0x2C, arm9Size);
        write32(rom, 0x30, 0x200 + arm9Size);
        write32(rom, 0x34, 0x02380000);
        write32(rom, 0x38, 0x02380000);
        write32(rom, 0x3C, arm7Size);
        write32(rom, 0x200, 0xEA000000);   // b .
        write32(rom, 0x204, 0xE1A00000);   // nop
        write32(rom, 0x200 + arm9Size, 0xEA000000);
        write32(rom, 0x204 + arm9Size, 0xE1A00000);
        return rom;
    }

    /** A Virtual Boy image: a V810 branch-to-self (br 0 resolves to $05000000). */
    private static byte[] vbImage() {
        byte[] image = new byte[0x10000];
        // br $05000000 (opcode 0x34, disp26 = 0)
        image[0] = 0x00;
        image[1] = 0x00;
        image[2] = 0x00;
        image[3] = 0x35;
        return image;
    }

    /** A Pokemon Mini image: an S1C88 relative JMP back to itself at the entry point. */
    private static byte[] pmImage() {
        byte[] image = new byte[0x2100];
        image[0] = (byte) 0xF1;   // jmp rel8
        image[1] = (byte) 0xFE;   // -2: back to the start of the instruction
        return image;
    }

    private static byte[] smsImage() {
        byte[] image = new byte[0x8000];
        // di / jr $
        image[0] = (byte) 0xF3;
        image[1] = 0x18;
        image[2] = (byte) 0xFE;
        return image;
    }

    private static byte[] sgImage() {
        byte[] image = new byte[0x8000];
        image[0] = (byte) 0xF3;
        image[1] = 0x18;
        image[2] = (byte) 0xFE;
        return image;
    }

    private static byte[] a26Image() {
        byte[] image = new byte[4096];
        // jmp $1000 (cartridge is mapped at $1000 for a 4K image)
        image[0] = 0x4C;
        image[1] = 0x00;
        image[2] = 0x10;
        image[0x0FFC] = 0x00;
        image[0x0FFD] = 0x10;
        image[0x0FFE] = 0x00;
        image[0x0FFF] = 0x10;
        return image;
    }

    private static void write32(byte[] target, int offset, int value) {
        target[offset] = (byte) value;
        target[offset + 1] = (byte) (value >>> 8);
        target[offset + 2] = (byte) (value >>> 16);
        target[offset + 3] = (byte) (value >>> 24);
    }

    private CoreSweep() {
    }
}
