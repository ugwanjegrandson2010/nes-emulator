package emu.a26;

import emu.EmulatorCore;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;

/**
 * {@link EmulatorCore} implementation for the Atari 2600 (VCS).
 *
 * <p>Only plain 2 KiB and 4 KiB cartridges are mapped. Bank-switched images (8 KiB and larger,
 * "F8", "F6", "E0" and the rest) are rejected with a message rather than executed wrongly,
 * because their bank registers overlap the ROM window this core maps directly.</p>
 */
public final class A26Core implements EmulatorCore {

    public static final int UP = 0x01;
    public static final int DOWN = 0x02;
    public static final int LEFT = 0x04;
    public static final int RIGHT = 0x08;
    public static final int FIRE = 0x10;

    private static final int STATE_MAGIC = 0x41323631; // "A261"

    private A26Machine machine;

    @Override
    public String name() {
        return "Atari 2600";
    }

    @Override
    public String[] extensions() {
        return new String[]{"a26"};
    }

    @Override
    public void loadRom(byte[] rom) throws IOException {
        if (rom == null || rom.length < 2048) {
            throw new IOException("not an Atari 2600 ROM image");
        }
        if (rom.length > 4096) {
            throw new IOException("bank-switched Atari 2600 images (" + rom.length
                    + " bytes) are not supported; only 2 KiB and 4 KiB cartridges are");
        }
        machine = new A26Machine(rom);
    }

    public A26Machine machine() {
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
        return Tia.WIDTH;
    }

    @Override
    public int height() {
        return Tia.HEIGHT;
    }

    @Override
    public float aspectRatio() {
        return 4f / 3f;
    }

    @Override
    public int[] framebuffer() {
        return machine == null ? new int[0] : machine.tia.framebuffer;
    }

    @Override
    public int sampleRate() {
        return A26Machine.SAMPLE_RATE;
    }

    @Override
    public int readAudio(short[] out, int offset, int max) {
        return machine == null ? 0 : machine.readAudio(out, offset, max);
    }

    @Override
    public void setButtons(int port, int mask) {
        if (machine != null) {
            machine.setButtons(mask);
        }
    }

    @Override
    public byte[] saveState() {
        if (machine == null) {
            return new byte[0];
        }
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream(16 * 1024);
            DataOutputStream out = new DataOutputStream(bytes);
            out.writeInt(STATE_MAGIC);
            out.writeInt(1);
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
        if (in.readInt() != 1) {
            throw new IOException("unsupported save state version");
        }
        machine.loadState(in);
    }
}
