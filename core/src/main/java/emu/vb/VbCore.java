package emu.vb;

import emu.EmulatorCore;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;

/**
 * {@link EmulatorCore} implementation for the Nintendo Virtual Boy.
 *
 * <p><b>What is emulated:</b> the NEC V810 CPU's integer instruction set (arithmetic and logic,
 * flags, shifts, multiply/divide, loads/stores, branches, JR/JAL/returns, LDSR/STSR, EI/DI, RETI,
 * CAXI, HALT), the Virtual Boy memory map (64 KiB WRAM with mirrors, VIP VRAM, cartridge ROM with
 * mirrors, hardware-control registers), a tile/character background renderer and an object (sprite)
 * renderer driven by the world list, BG maps, GPLT/JPLT palettes and the SPT object pointers, the
 * keypad bytes, a simple 16-bit hardware counter, and the VIP frame-start interrupt request.
 * The picture is produced at the Virtual Boy's 384x224 resolution in four shades of red.
 *
 * <p><b>What is not emulated:</b> audio (the VSU sound CPU, wave memory and sweep/noise hardware
 * are absent - {@link #readAudio} always returns 0), affine/3D backgrounds (BGM type 2 draws
 * nothing), the right-eye parallax and brightness registers (both eyes render identically, mono),
 * the VIP's own pixel processor and its framebuffers, the hardware timer and keypad interrupts,
 * cartridge backup RAM, the V810 floating point unit, TRAP/exception dispatch, bit-string
 * instructions, and the IPL boot ROM (execution starts directly at the cartridge entry point
 * 0x07000000). There is no guarantee that commercial Virtual Boy software boots; the core exists
 * to play hand-written V810 programs and to render VRAM scenes faithfully.
 */
public final class VbCore implements EmulatorCore {

    /** Button bits shared by every core in this app (must match the overlay's layout). */
    public static final int BUTTON_A = 0x01;
    public static final int BUTTON_B = 0x02;
    public static final int BUTTON_SELECT = 0x04;
    public static final int BUTTON_START = 0x08;
    public static final int BUTTON_UP = 0x10;
    public static final int BUTTON_DOWN = 0x20;
    public static final int BUTTON_LEFT = 0x40;
    public static final int BUTTON_RIGHT = 0x80;

    private static final byte[] MAGIC = {'V', 'B', '1', '0'};

    private VbMachine machine = new VbMachine();

    @Override
    public String name() {
        return "Virtual Boy";
    }

    @Override
    public String[] extensions() {
        return new String[]{"vb", "vboy"};
    }

    @Override
    public void loadRom(byte[] rom) throws IOException {
        if (rom == null) {
            throw new IOException("not a Virtual Boy ROM: no data");
        }
        VbMachine loaded = new VbMachine();
        loaded.load(rom);
        machine = loaded;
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
        return VbPpu.WIDTH;
    }

    @Override
    public int height() {
        return VbPpu.HEIGHT;
    }

    @Override
    public float aspectRatio() {
        return VbPpu.WIDTH / (float) VbPpu.HEIGHT;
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
        return 0;   // the VSU sound CPU is not emulated: the core is silent
    }

    /**
     * Port 0 takes the shared host mask. SELECT drives the VB L trigger and START the R trigger;
     * the A/B buttons and the D-pad map one to one (see {@link VbMachine} for the KLB/KHB bits).
     */
    @Override
    public void setButtons(int port, int mask) {
        if (port == 0) {
            machine.setButtons(mask);
        }
    }

    @Override
    public byte[] saveState() {
        try {
            ByteArrayOutputStream buffer = new ByteArrayOutputStream(400 * 1024);
            DataOutputStream out = new DataOutputStream(buffer);
            out.write(MAGIC);
            machine.saveState(out);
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
        machine.loadState(in);
    }

    /** Exposed for the headless test/dump tools. */
    public VbMachine machine() {
        return machine;
    }
}
