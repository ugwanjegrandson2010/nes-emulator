package emu.pm;

import emu.EmulatorCore;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;

/**
 * {@link EmulatorCore} implementation for the Nintendo Pokemon Mini.
 *
 * <p>The cartridge format is the standard {@code .min} image: a 0x100 byte header (starting with
 * the ASCII bytes "MN"), 0x2000 bytes of padding, then the code area which the CPU addresses from
 * 0x2100 onwards. {@link #loadRom(byte[])} also accepts a headerless dump: anything that does not
 * start with "MN" is treated as a raw code image and padded into place, so hand-built test ROMs can
 * be passed straight in.
 *
 * <p>Audio is not implemented: {@link #readAudio} always returns 0. That is deliberate rather than
 * a stub that pretends to work; the Pokemon Mini's piezo speaker and its sample playback are
 * untouched. See {@link PmMachine} for the full, honest list of unimplemented hardware.
 */
public final class PmCore implements EmulatorCore {

    private static final int STATE_MAGIC = 0x504D3031;  // "PM01"
    private static final int STATE_VERSION = 1;
    private static final int HEADER_AND_PAD = 0x2100;
    private static final int MAX_ROM = 0x200000;        // 2 MiB, the S1C88's 8-bit bank limit

    private PmMachine machine;
    private byte[] romImage;
    private int sampleRate = 44100;

    @Override
    public String name() {
        return "Pokémon Mini";
    }

    @Override
    public String[] extensions() {
        return new String[]{"min"};
    }

    @Override
    public void loadRom(byte[] rom) throws IOException {
        if (rom == null || rom.length == 0) {
            throw new IOException("empty Pokemon Mini ROM");
        }
        byte[] image;
        boolean hasHeader = rom.length >= 0x100
                && rom[0] == (byte) 'M' && rom[1] == (byte) 'N';
        if (hasHeader) {
            if (rom.length < HEADER_AND_PAD) {
                throw new IOException("truncated .min image: " + rom.length
                        + " bytes, need at least " + HEADER_AND_PAD);
            }
            image = rom.clone();
        } else {
            image = new byte[HEADER_AND_PAD + rom.length];
            java.util.Arrays.fill(image, (byte) 0xFF);
            System.arraycopy(rom, 0, image, HEADER_AND_PAD, rom.length);
        }
        if (image.length > MAX_ROM) {
            throw new IOException("ROM too large for a Pokemon Mini cartridge: " + image.length);
        }
        romImage = image;
        machine = new PmMachine(image);
    }

    public PmMachine machine() {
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
        return PmPpu.WIDTH;
    }

    @Override
    public int height() {
        return PmPpu.HEIGHT;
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
        this.sampleRate = rate;
    }

    @Override
    public int readAudio(short[] out, int offset, int max) {
        return 0;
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
            out.writeInt(STATE_VERSION);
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
        if (state.length < 8 || in.readInt() != STATE_MAGIC) {
            throw new IOException("not a Pokemon Mini save state");
        }
        int version = in.readInt();
        if (version != STATE_VERSION) {
            throw new IOException("unsupported Pokemon Mini save state version " + version);
        }
        // Rebuild from the cartridge image so a load never depends on the live machine's state.
        PmMachine restored = new PmMachine(romImage);
        restored.loadState(in);
        machine = restored;
    }
}
