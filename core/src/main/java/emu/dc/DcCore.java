package emu.dc;

import emu.EmulatorCore;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.IOException;
import java.util.Locale;

/**
 * {@link EmulatorCore} implementation for the Sega Dreamcast.
 *
 * <p><b>What is emulated:</b> the SH-4 integer instruction set (including branch delay slots and
 * register-banked moves), 16 MiB of main RAM with the SH-4 segment mirrors, a linear RGB565
 * framebuffer in VRAM, GD-ROM data-track reading for GDI dumps and raw ISO images, an ISO9660
 * reader, and the self-boot path that loads {@code 1ST_READ.BIN} at {@code 0x8C010000}.</p>
 *
 * <p><b>What is not emulated:</b> the PowerVR2 (no display lists, tile acceleration or polygon
 * rasteriser), AICA sound, the GD-ROM command interface and BIOS, the MMU, exception dispatch and
 * the SCIF/timer hardware, and floating point. Save states carry the CPU registers and the picture,
 * not main RAM. Commercial GD-ROM games need the separate Flycast handoff; this core exists to run
 * real SH-4 code and to read real disc images in-process.</p>
 */
public final class DcCore implements EmulatorCore {

    /** Button bits shared by every core in this app (must match the overlay's layout). */
    public static final int BUTTON_A = 0x01;
    public static final int BUTTON_B = 0x02;
    public static final int BUTTON_SELECT = 0x04;
    public static final int BUTTON_START = 0x08;
    public static final int BUTTON_UP = 0x10;
    public static final int BUTTON_DOWN = 0x20;
    public static final int BUTTON_LEFT = 0x40;
    public static final int BUTTON_RIGHT = 0x80;

    private static final byte[] MAGIC = {'D', 'C', '0', '1'};

    private DcMachine machine = new DcMachine();
    private int buttons;

    @Override
    public String name() {
        return "Dreamcast";
    }

    @Override
    public String[] extensions() {
        return new String[]{"gdi"};
    }

    @Override
    public void loadRom(byte[] rom) throws IOException {
        if (rom == null || rom.length == 0) {
            throw new IOException("not a Dreamcast disc: no data");
        }
        if (looksLikeGdiManifest(rom)) {
            throw new IOException("a .gdi is a manifest: open the file itself so its track files "
                    + "can be read next to it");
        }
        if (rom.length % DcDisc.SECTOR != 0) {
            throw new IOException("not a Dreamcast disc image: an ISO data track must be a whole "
                    + "number of 2048-byte sectors");
        }
        boot(DcDisc.fromIso(rom));
    }

    /** A GDI needs its sibling track files, so the file path is used when one is available. */
    @Override
    public void loadRom(File file) throws IOException {
        if (file == null) {
            throw new IOException("not a Dreamcast disc: no file");
        }
        String name = file.getName().toLowerCase(Locale.US);
        if (name.endsWith(".gdi")) {
            boot(DcDisc.fromGdi(file));
            return;
        }
        loadRom(EmulatorCore.readFile(file));
    }

    private void boot(DcDisc disc) throws IOException {
        DcMachine loaded = new DcMachine();
        loaded.boot(disc);
        machine = loaded;
    }

    private static boolean looksLikeGdiManifest(byte[] data) {
        int i = 0;
        while (i < data.length && i < 64 && data[i] >= '0' && data[i] <= '9') {
            i++;
        }
        return i > 0 && i < data.length && (data[i] == '\n' || data[i] == '\r');
    }

    @Override
    public void reset() {
        machine.reset();
    }

    @Override
    public void stepFrame() {
        machine.stepFrame();
    }

    @Override
    public int width() {
        return DcPpu.WIDTH;
    }

    @Override
    public int height() {
        return DcPpu.HEIGHT;
    }

    @Override
    public float aspectRatio() {
        return 4f / 3f;   // the console outputs 640x480 into a 4:3 picture
    }

    @Override
    public int[] framebuffer() {
        return machine.framebuffer();
    }

    @Override
    public int sampleRate() {
        return 44100;
    }

    @Override
    public int readAudio(short[] out, int offset, int max) {
        return 0;   // AICA is not emulated: the core is silent
    }

    @Override
    public void setButtons(int port, int mask) {
        if (port == 0) {
            buttons = mask;
        }
    }

    /** The last controller mask the host reported (the pad hardware is not emulated yet). */
    public int buttons() {
        return buttons;
    }

    @Override
    public byte[] saveState() {
        try {
            ByteArrayOutputStream buffer = new ByteArrayOutputStream(700 * 1024);
            DataOutputStream out = new DataOutputStream(buffer);
            out.write(MAGIC);
            DcCpu cpu = machine.cpu();
            for (int i = 0; i < 16; i++) {
                out.writeInt(cpu.r[i]);
            }
            out.writeInt(cpu.pc);
            out.writeInt(cpu.pr);
            out.writeInt(cpu.sr);
            out.writeInt(cpu.gbr);
            out.writeInt(cpu.vbr);
            out.writeInt(cpu.mach);
            out.writeInt(cpu.macl);
            out.writeBoolean(cpu.t);
            out.write(machine.bus().vram());
            out.flush();
            return buffer.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException("save state failed", e);
        }
    }

    @Override
    public void loadState(byte[] state) throws IOException {
        if (state == null || state.length < MAGIC.length + 4) {
            throw new IOException("empty save state");
        }
        for (int i = 0; i < MAGIC.length; i++) {
            if (state[i] != MAGIC[i]) {
                throw new IOException("this save state belongs to another core");
            }
        }
        DataInputStream in = new DataInputStream(new ByteArrayInputStream(state, MAGIC.length,
                state.length - MAGIC.length));
        DcCpu cpu = new DcCpu(machine.bus());
        for (int i = 0; i < 16; i++) {
            cpu.r[i] = in.readInt();
        }
        cpu.pc = in.readInt();
        cpu.pr = in.readInt();
        cpu.sr = in.readInt();
        cpu.gbr = in.readInt();
        cpu.vbr = in.readInt();
        cpu.mach = in.readInt();
        cpu.macl = in.readInt();
        cpu.t = in.readBoolean();
        byte[] vram = new byte[DcBus.VRAM_SIZE];
        in.readFully(vram);
        System.arraycopy(vram, 0, machine.bus().vram(), 0, vram.length);
        machine.ppu().render(machine.bus().vram());
        machine.adoptCpu(cpu);
    }

    /** Exposed for the headless test/dump tools. */
    public DcMachine machine() {
        return machine;
    }
}
