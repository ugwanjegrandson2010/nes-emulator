package emu.gb;

import emu.EmulatorCore;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;

/** {@link EmulatorCore} implementation for monochrome Game Boy and native Game Boy Color cartridges. */
public final class GbCore implements EmulatorCore {

    private static final int STATE_MAGIC = 0x47423031;  // "GB01"

    private final boolean forceDmg;
    private GbMachine machine;
    private GbCartridge cartridge;
    private int sampleRate = 44100;

    public GbCore() {
        this(false);
    }

    /** Use DMG mode to open older monochrome save states from dual-mode titles. */
    public GbCore(boolean forceDmg) {
        this.forceDmg = forceDmg;
    }

    @Override
    public String name() {
        return machine != null && machine.colorMode ? "Game Boy Color" : "Game Boy";
    }

    @Override
    public String[] extensions() {
        return new String[]{"gb", "gbc"};
    }

    @Override
    public void loadRom(byte[] rom) throws IOException {
        GbCartridge parsed = GbCartridge.load(rom);
        if (forceDmg && parsed.colorOnly) {
            throw new IOException("This Game Boy Color cartridge cannot run in DMG mode");
        }
        machine = new GbMachine(parsed, !forceDmg && (parsed.colorCompatible || parsed.colorOnly));
        machine.apu.setSampleRate(sampleRate);
        cartridge = parsed;
    }

    public String cartridgeInfo() {
        return cartridge == null ? "no cartridge" : cartridge.summary();
    }

    public GbCartridge cartridge() {
        return cartridge;
    }

    public GbMachine machine() {
        return machine;
    }

    @Override
    public void reset() {
        if (machine != null) {
            machine.reset();
        }
    }

    @Override
    public void stepFrame() {
        if (machine != null) {
            machine.stepFrame();
        }
    }

    @Override
    public int width() {
        return GbPpu.WIDTH;
    }

    @Override
    public int height() {
        return GbPpu.HEIGHT;
    }

    @Override
    public int[] framebuffer() {
        return machine == null ? new int[0] : machine.ppu.framebuffer;
    }

    @Override
    public int sampleRate() {
        return sampleRate;
    }

    public void setSampleRate(int rate) {
        sampleRate = rate;
        if (machine != null) {
            machine.apu.setSampleRate(rate);
        }
    }

    @Override
    public int readAudio(short[] out, int offset, int max) {
        return machine == null ? 0 : machine.apu.readAudio(out, offset, max);
    }

    @Override
    public void setButtons(int port, int mask) {
        if (machine != null) {
            machine.setButtons(port, mask);
        }
    }

    @Override
    public byte[] saveState() {
        if (machine == null) {
            return new byte[0];
        }
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream(96 * 1024);
            DataOutputStream out = new DataOutputStream(bytes);
            out.writeInt(STATE_MAGIC);
            out.writeInt(machine.colorMode ? 2 : 1);
            machine.saveState(out);
            out.flush();
            return bytes.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException("failed to write save state", e);
        }
    }

    @Override
    public void loadState(byte[] state) throws IOException {
        if (machine == null) {
            throw new IOException("no game loaded");
        }
        DataInputStream in = new DataInputStream(new ByteArrayInputStream(state));
        if (in.readInt() != STATE_MAGIC) {
            throw new IOException("not a save state for this core");
        }
        int version = in.readInt();
        if (version != 1 && version != 2) {
            throw new IOException("unsupported save state version " + version);
        }
        boolean colorState = version == 2;
        if (colorState && (forceDmg || !(cartridge.colorCompatible || cartridge.colorOnly))) {
            throw new IOException("This save requires Game Boy Color mode");
        }
        if (!colorState && cartridge.colorOnly) {
            throw new IOException("This cartridge cannot load a monochrome Game Boy save");
        }
        // Dual-mode games can resume older DMG saves without interpreting them as CGB state.
        GbCartridge restoredCart = GbCartridge.load(cartridge.rom);
        GbMachine restored = new GbMachine(restoredCart, colorState);
        restored.apu.setSampleRate(sampleRate);
        restored.loadState(in);
        cartridge = restoredCart;
        machine = restored;
    }
}
