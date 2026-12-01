package emu.gm;

import emu.EmulatorCore;

import java.io.IOException;

/**
 * MilliEmu core for 2D PC games built with GameMaker: Studio 1.x (Undertale, Deltarune's
 * predecessors, and most indie GameMaker titles of that era).
 *
 * <p>A single {@code data.win} file is self-contained: it carries the GML bytecode, rooms,
 * objects, sprites and texture pages. Point the app at a copy of the game data you own.
 *
 * <p>The runtime is intentionally honest about scope: it executes the GML VM and renders sprites,
 * backgrounds and tiles, but does not yet implement surfaces, shaders, audio, fonts or the Data
 * Structure functions. A game that needs them stops with {@link #error()} set to a message naming
 * the missing opcode or function.
 */
public final class GmCore implements EmulatorCore {

    public static final int BUTTON_A = 0x01;
    public static final int BUTTON_B = 0x02;
    public static final int BUTTON_SELECT = 0x04;
    public static final int BUTTON_START = 0x08;
    public static final int BUTTON_UP = 0x10;
    public static final int BUTTON_DOWN = 0x20;
    public static final int BUTTON_LEFT = 0x40;
    public static final int BUTTON_RIGHT = 0x80;
    public static final int BUTTON_L = 0x100;
    public static final int BUTTON_R = 0x200;

    private static final byte[] MAGIC = {'G', 'M', 'D', 'W'};
    private static final int STATE_VERSION = 1;

    private GmMachine machine;
    private GmData data;

    @Override
    public String name() {
        return "GameMaker 1.x";
    }

    @Override
    public String[] extensions() {
        return new String[]{"win"};
    }

    @Override
    public void loadRom(byte[] rom) throws IOException {
        if (rom == null || rom.length < 16) {
            throw new IOException("not a GameMaker data file: the file is too small");
        }
        try {
            data = GmData.read(rom);
        } catch (GmFormatException e) {
            throw new IOException(e.getMessage(), e);
        }
        try {
            machine = new GmMachine(data);
        } catch (GmMachine.GmRuntimeException e) {
            throw new IOException(e.getMessage(), e);
        }
    }

    @Override
    public void reset() {
        if (machine != null) {
            machine.restart();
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
        return machine == null ? 320 : machine.width();
    }

    @Override
    public int height() {
        return machine == null ? 240 : machine.height();
    }

    @Override
    public int[] framebuffer() {
        return machine == null ? new int[0] : machine.framebuffer();
    }

    @Override
    public int sampleRate() {
        return 44100;
    }

    @Override
    public int readAudio(short[] out, int offset, int max) {
        return 0; // no mixer yet
    }

    @Override
    public void setButtons(int port, int mask) {
        if (port == 0 && machine != null) {
            machine.setKeys(mask);
        }
    }

    @Override
    public byte[] saveState() {
        if (machine == null) {
            return new byte[0];
        }
        byte[] state = machine.saveState();
        byte[] result = new byte[state.length + MAGIC.length + 4];
        System.arraycopy(MAGIC, 0, result, 0, MAGIC.length);
        result[4] = (byte) (STATE_VERSION >>> 24);
        result[5] = (byte) (STATE_VERSION >>> 16);
        result[6] = (byte) (STATE_VERSION >>> 8);
        result[7] = (byte) STATE_VERSION;
        System.arraycopy(state, 0, result, 8, state.length);
        return result;
    }

    @Override
    public void loadState(byte[] state) throws IOException {
        if (state == null || state.length < 8) {
            throw new IOException("not a GameMaker save state");
        }
        for (int i = 0; i < MAGIC.length; i++) {
            if (state[i] != MAGIC[i]) {
                throw new IOException("not a GameMaker save state");
            }
        }
        if (machine == null) {
            throw new IOException("no game loaded");
        }
        byte[] payload = new byte[state.length - 8];
        System.arraycopy(state, 8, payload, 0, payload.length);
        try {
            machine.loadState(payload);
        } catch (RuntimeException e) {
            throw new IOException("could not restore GameMaker state: " + e.getMessage(), e);
        }
    }

    /** The parsed data file, for diagnostics and tests. */
    public GmData data() {
        return data;
    }

    /** The live VM, for tests. */
    public GmMachine machine() {
        return machine;
    }

    /** Non-null when the game stopped because it needed something this core does not implement. */
    public String error() {
        return machine == null ? null : machine.lastError();
    }
}
