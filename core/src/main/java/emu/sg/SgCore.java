package emu.sg;

import emu.EmulatorCore;
import emu.sms.SmsPsg;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;

/** {@link EmulatorCore} implementation for the Sega SG-1000 / SC-3000. */
public final class SgCore implements EmulatorCore {

    public static final int UP = 0x01;
    public static final int DOWN = 0x02;
    public static final int LEFT = 0x04;
    public static final int RIGHT = 0x08;
    public static final int A = 0x10;
    public static final int B = 0x20;

    private static final int STATE_MAGIC = 0x53473031; // "SG01"

    private Sg1000Machine machine;

    @Override
    public String name() {
        return "Sega SG-1000";
    }

    @Override
    public String[] extensions() {
        return new String[]{"sg"};
    }

    @Override
    public void loadRom(byte[] rom) throws IOException {
        if (rom == null || rom.length < 0x400) {
            throw new IOException("not an SG-1000 ROM image");
        }
        machine = new Sg1000Machine(rom);
    }

    public Sg1000Machine machine() {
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
        return 256;
    }

    @Override
    public int height() {
        return 192;
    }

    @Override
    public float aspectRatio() {
        return 4f / 3f;
    }

    @Override
    public int[] framebuffer() {
        return machine == null ? new int[0] : machine.vdp.framebuffer;
    }

    @Override
    public int sampleRate() {
        return SmsPsg.SAMPLE_RATE;
    }

    @Override
    public int readAudio(short[] out, int offset, int max) {
        return machine == null ? 0 : machine.psg.read(out, offset, max);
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
            ByteArrayOutputStream bytes = new ByteArrayOutputStream(128 * 1024);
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
