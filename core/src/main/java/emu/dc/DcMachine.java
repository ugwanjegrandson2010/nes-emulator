package emu.dc;

import java.io.IOException;

/**
 * A Dreamcast brought up far enough to run the boot binary of a self-booting disc.
 *
 * <p>Booting follows what the console's own loader does for a MIL-CD style self-boot: the disc is
 * read as ISO9660, {@code 1ST_READ.BIN} is copied to {@code 0x8C010000}, and execution starts there
 * with the stack just below it. There is no BIOS, no GD-ROM command protocol, no AICA, no PowerVR2
 * command processor and no interrupt controller, so this runs small SH-4 programs and disc
 * inspection workloads rather than commercial games.</p>
 */
public final class DcMachine {

    /** Where a Dreamcast self-boot binary is loaded, in the SH-4's cached P2 region. */
    public static final int LOAD_ADDRESS = 0x8C010000;
    /** Initial stack pointer, inside main RAM below the load address. */
    public static final int STACK_TOP = 0x8C00F000;

    /** Instructions executed per video frame before the picture is presented. */
    public static final int DEFAULT_BUDGET = 400_000;

    private final DcBus bus = new DcBus();
    private DcCpu cpu = new DcCpu(bus);
    private final DcPpu ppu = new DcPpu();

    private int budget = DEFAULT_BUDGET;
    private boolean running;
    private String discName = "";
    private int entryPoint = LOAD_ADDRESS;

    public DcBus bus() {
        return bus;
    }

    public DcCpu cpu() {
        return cpu;
    }

    /** Installs a CPU restored from a save state onto this machine's bus. */
    public void adoptCpu(DcCpu restored) {
        this.cpu = restored;
    }

    public DcPpu ppu() {
        return ppu;
    }

    public boolean isRunning() {
        return running;
    }

    public String discName() {
        return discName;
    }

    public int entryPoint() {
        return entryPoint;
    }

    public void setBudget(int budget) {
        this.budget = Math.max(1, budget);
    }

    public void reset() {
        cpu.reset();
        ppu.clear();
        running = false;
    }

    /** Loads the disc's boot binary and points the CPU at it. */
    public void boot(DcDisc disc) throws IOException {
        if (disc == null) {
            throw new IOException("no disc image was loaded");
        }
        DcIso9660 iso = new DcIso9660(disc);
        if (!iso.isValid()) {
            throw new IOException("this disc is not an ISO9660 data track, so it is not a "
                    + "self-booting Dreamcast disc");
        }
        byte[] binary = iso.readFile("1ST_READ.BIN");
        if (binary == null || binary.length == 0) {
            throw new IOException("this disc has no 1ST_READ.BIN, so there is nothing to boot");
        }
        reset();
        for (int i = 0; i < binary.length; i += 4) {
            int word = (binary[i] & 0xFF)
                    | ((i + 1 < binary.length ? binary[i + 1] & 0xFF : 0) << 8)
                    | ((i + 2 < binary.length ? binary[i + 2] & 0xFF : 0) << 16)
                    | ((i + 3 < binary.length ? binary[i + 3] & 0xFF : 0) << 24);
            bus.write32(LOAD_ADDRESS + i, word);
        }
        cpu.setPc(LOAD_ADDRESS);
        cpu.pr = LOAD_ADDRESS;
        cpu.r[15] = STACK_TOP;
        entryPoint = LOAD_ADDRESS;
        discName = disc.name();
        running = true;
    }

    public void stepFrame() {
        if (!running) {
            return;
        }
        for (int i = 0; i < budget; i++) {
            cpu.step();
        }
        ppu.render(bus.vram());
    }

    public int[] framebuffer() {
        return ppu.framebuffer();
    }

    /** Runs a fixed number of instructions without presenting a frame (used by tests/tools). */
    public void stepInstructions(int count) {
        for (int i = 0; i < count && running; i++) {
            cpu.step();
        }
    }
}
