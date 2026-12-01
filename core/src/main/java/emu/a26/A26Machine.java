package emu.a26;

import emu.nes.Cpu6502;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;

/**
 * Atari 2600 (VCS) machine: a 6507 (a 6502 with a 13-bit address bus), the TIA, 128 bytes of RAM,
 * the RIOT timer and a 2 KiB or 4 KiB cartridge.
 *
 * <p>The TIA runs three colour clocks per CPU cycle, so every instruction is followed by the
 * pixels it covers. A frame ends when software releases VSYNC; a core that never does is given
 * one frame's worth of cycles (262 lines) before the frame is returned.</p>
 */
public final class A26Machine implements Cpu6502.Bus {

    public static final int CPU_CLOCK = 1193182;
    public static final int SAMPLE_RATE = 31440;
    private static final int CYCLES_PER_FRAME = 19912;
    private static final int COLOR_CLOCKS_PER_SAMPLE = 114;   // 3.579545 MHz / 31440 Hz

    public final Tia tia;
    public final Cpu6502 cpu;

    private final int[] rom;
    private final int[] ram = new int[128];
    private int timerValue;
    private int timerReload = 1;
    private boolean timerUnderflow;
    private int buttons;
    private int audioPhase;
    private int audioTick;

    private final short[] audio = new short[8192];
    private int audioRead;
    private int audioWrite;

    public A26Machine(byte[] image) {
        if (image.length < 2048) {
            throw new IllegalArgumentException("not an Atari 2600 ROM image");
        }
        rom = new int[image.length];
        for (int i = 0; i < image.length; i++) {
            rom[i] = image[i] & 0xFF;
        }
        tia = new Tia();
        cpu = new Cpu6502();
        cpu.setBus(this);
        reset();
    }

    public void reset() {
        java.util.Arrays.fill(ram, 0);
        timerValue = 0;
        timerReload = 1;
        timerUnderflow = false;
        buttons = 0;
        audioPhase = 0;
        audioTick = 0;
        audioRead = audioWrite = 0;
        tia.reset();
        cpu.reset();
    }

    public void setButtons(int mask) {
        buttons = mask;
    }

    // ------------------------------------------------------------------ bus

    @Override
    public int read(int address) {
        int a = address & 0x1FFF;
        if (a < 0x80) {
            return tia.read(a & 0x3F);
        }
        if (a < 0x100) {
            return ram[a & 0x7F];
        }
        if (a >= 0x280 && a < 0x2A0) {
            int reg = a & 0x1F;
            if (reg == 0x00) {
                return switchA();
            }
            if (reg == 0x02) {
                return switchB();
            }
            if (reg == 0x04) {
                return timerValue & 0xFF;
            }
            if (reg == 0x05) {
                return timerUnderflow ? 0xC0 : 0x00;
            }
            return 0;
        }
        if (a >= 0x1000) {
            int offset = rom.length == 2048 ? (a & 0x07FF) : (a & 0x0FFF);
            return rom[offset % rom.length];
        }
        return 0xFF;
    }

    @Override
    public void write(int address, int value) {
        int a = address & 0x1FFF;
        value &= 0xFF;
        if (a < 0x80) {
            tia.write(a & 0x3F, value);
            return;
        }
        if (a < 0x100) {
            ram[a & 0x7F] = value;
            return;
        }
        if (a >= 0x280 && a < 0x2A0) {
            int reg = a & 0x1F;
            if (reg == 0x00) {
                updateSwitchA(value);
            } else if (reg == 0x04) {
                timerValue = value == 0 ? 1 : value;
                timerReload = timerValue;
                timerUnderflow = false;
            }
        }
    }

    private int switchA() {
        int result = 0xFF;
        if ((buttons & A26Core.UP) != 0) result &= ~0x10;
        if ((buttons & A26Core.DOWN) != 0) result &= ~0x20;
        if ((buttons & A26Core.LEFT) != 0) result &= ~0x40;
        if ((buttons & A26Core.RIGHT) != 0) result &= ~0x80;
        if ((buttons & A26Core.UP) != 0) result &= ~0x01;
        if ((buttons & A26Core.DOWN) != 0) result &= ~0x02;
        if ((buttons & A26Core.LEFT) != 0) result &= ~0x04;
        if ((buttons & A26Core.RIGHT) != 0) result &= ~0x08;
        return result;
    }

    private void updateSwitchA(int value) {
        // The RIOT port A write drives the joystick direction lines; the core keeps input
        // read-only, so the write is accepted and ignored.
    }

    private int switchB() {
        int result = 0xFF;
        if ((buttons & A26Core.FIRE) != 0) result &= ~0x08;
        return result;
    }

    // ------------------------------------------------------------------ frame

    public void stepFrame() {
        tia.frameComplete = false;
        int cycles = 0;
        while (!tia.frameComplete && cycles < CYCLES_PER_FRAME) {
            if (tia.wsync) {
                runTia(Tia.CLOCKS_PER_LINE - tia.clockX);
                cycles += (Tia.CLOCKS_PER_LINE - tia.clockX) / 3 + 1;
                continue;
            }
            int elapsed = cpu.step();
            cycles += elapsed;
            runTia(elapsed * 3);
        }
    }

    private void runTia(int clocks) {
        for (int i = 0; i < clocks; i++) {
            tia.tick();
            if ((i % 3) == 0) {
                tickTimer();
                audioPhase++;
                if (audioPhase >= COLOR_CLOCKS_PER_SAMPLE) {
                    audioPhase -= COLOR_CLOCKS_PER_SAMPLE;
                    sampleAudio();
                }
            }
        }
    }

    private void tickTimer() {
        timerValue--;
        if (timerValue < 0) {
            timerValue = timerReload;
            timerUnderflow = true;
        }
    }

    private void sampleAudio() {
        audioTick++;
        int left = tia.audioSample(0, audioTick);
        int right = tia.audioSample(1, audioTick);
        int mixed = Math.max(-32768, Math.min(32767, (left + right)));
        if (audioWrite - audioRead >= audio.length) {
            audioRead = audioWrite - audio.length + 1;
        }
        audio[audioWrite % audio.length] = (short) mixed;
        audioWrite++;
    }

    public int readAudio(short[] out, int offset, int max) {
        int count = Math.min(max, audioWrite - audioRead);
        for (int i = 0; i < count; i++) {
            out[offset + i] = audio[(audioRead + i) % audio.length];
        }
        audioRead += count;
        if (audioRead == audioWrite) {
            audioRead = audioWrite = 0;
        }
        return count;
    }

    // ------------------------------------------------------------------ states

    public void saveState(DataOutputStream out) throws IOException {
        out.writeInt(cpu.a); out.writeInt(cpu.x); out.writeInt(cpu.y);
        out.writeInt(cpu.sp); out.writeInt(cpu.pc); out.writeInt(cpu.p);
        out.writeLong(cpu.cycles);
        for (int value : ram) out.writeInt(value);
        out.writeInt(timerValue);
        out.writeInt(timerReload);
        out.writeBoolean(timerUnderflow);
        out.writeInt(buttons);
        tia.saveState(out);
    }

    public void loadState(DataInputStream in) throws IOException {
        cpu.a = in.readInt(); cpu.x = in.readInt(); cpu.y = in.readInt();
        cpu.sp = in.readInt(); cpu.pc = in.readInt(); cpu.p = in.readInt();
        cpu.cycles = in.readLong();
        for (int i = 0; i < ram.length; i++) ram[i] = in.readInt();
        timerValue = in.readInt();
        timerReload = in.readInt();
        timerUnderflow = in.readBoolean();
        buttons = in.readInt();
        tia.loadState(in);
    }
}
