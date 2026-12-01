package emu.sms;

import emu.EmulatorCore;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;

/**
 * {@link EmulatorCore} implementation for the Sega Master System and the Sega Game Gear.
 * Both machines share the same Z80, VDP and PSG; the Game Gear only differs in its 160x144
 * window on the VDP output, its 12-bit palette and its Start button.
 */
public final class SmsCore implements EmulatorCore {

    public static final int UP = 0x01;
    public static final int DOWN = 0x02;
    public static final int LEFT = 0x04;
    public static final int RIGHT = 0x08;
    public static final int A = 0x10;
    public static final int B = 0x20;
    public static final int START = 0x40;

    private static final int STATE_MAGIC = 0x534D5331; // "SMS1"

    private final boolean gameGear;
    private SmsMachine machine;
    private byte[] image;

    private int[] cropped;
    private int sampleRate = SmsPsg.SAMPLE_RATE;

    public SmsCore() {
        this(false);
    }

    public SmsCore(boolean gameGear) {
        this.gameGear = gameGear;
    }

    @Override
    public String name() {
        return gameGear ? "Sega Game Gear" : "Sega Master System";
    }

    @Override
    public String[] extensions() {
        return gameGear ? new String[]{"gg"} : new String[]{"sms"};
    }

    @Override
    public void loadRom(byte[] rom) throws IOException {
        if (rom == null || rom.length < 0x400) {
            throw new IOException("not a Sega 8-bit ROM image");
        }
        image = rom;
        machine = new SmsMachine(rom, gameGear);
    }

    public SmsMachine machine() {
        return machine;
    }

    public String cartridgeInfo() {
        if (machine == null) {
            return "no cartridge";
        }
        return (gameGear ? "Game Gear" : "Master System") + " ROM, " + machine.romSize() / 1024
                + " KiB" + (machine.hasHeader() ? ", TMR SEGA header" : ", no header");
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
        return gameGear ? 160 : SmsVdp.WIDTH;
    }

    @Override
    public int height() {
        return gameGear ? 144 : SmsVdp.HEIGHT;
    }

    @Override
    public float aspectRatio() {
        return 4f / 3f;
    }

    @Override
    public int[] framebuffer() {
        if (machine == null) {
            return new int[0];
        }
        if (!gameGear) {
            return machine.vdp.screen;
        }
        if (cropped == null) {
            cropped = new int[160 * 144];
        }
        int screenX = (SmsVdp.WIDTH - 160) / 2;
        int screenY = (SmsVdp.HEIGHT - 144) / 2;
        for (int y = 0; y < 144; y++) {
            System.arraycopy(machine.vdp.screen, (screenY + y) * SmsVdp.WIDTH + screenX,
                    cropped, y * 160, 160);
        }
        return cropped;
    }

    @Override
    public int sampleRate() {
        return sampleRate;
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
