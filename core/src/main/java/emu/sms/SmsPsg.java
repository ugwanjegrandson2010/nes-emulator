package emu.sms;

/**
 * SN76489 programmable sound generator (the Master System and Game Gear use it as their only
 * sound chip). Three square-wave tone channels and one noise channel, 16 volume steps.
 *
 * <p>Master clock 3579545 Hz; the PSG divides it by 16 and each channel by twice its period,
 * giving a frequency of 3579545 / (32 * period) for the tone channels.</p>
 */
public final class SmsPsg {

    public static final int SAMPLE_RATE = 44100;
    private static final double CLOCK = 3579545.0;
    private static final double CYCLES_PER_SAMPLE = CLOCK / SAMPLE_RATE;

    private final int[] tone = new int[4];
    private final int[] volume = new int[4];
    private final int[] counter = new int[4];
    private final boolean[] state = new boolean[4];
    private int latch;
    private int noiseLfsr = 0x8000;
    private double clockDebt;

    private final short[] buffer = new short[SAMPLE_RATE / 30 + 1024];
    private int writePos;
    private int readPos;

    public SmsPsg() {
        reset();
    }

    public void reset() {
        java.util.Arrays.fill(tone, 0);
        java.util.Arrays.fill(volume, 0);
        java.util.Arrays.fill(counter, 0);
        java.util.Arrays.fill(state, false);
        latch = 0;
        noiseLfsr = 0x8000;
        clockDebt = 0;
        writePos = readPos = 0;
    }

    public void write(int value) {
        value &= 0xFF;
        if ((value & 0x80) != 0) {
            latch = (value >> 4) & 7;
            int channel = latch >> 1;
            if ((latch & 1) != 0) {
                volume[channel] = 15 - (value & 0x0F);
            } else {
                tone[channel] = (tone[channel] & 0x3F0) | (value & 0x0F);
            }
            return;
        }
        if ((latch & 1) != 0) {
            volume[latch >> 1] = 15 - (value & 0x0F);
        } else {
            int channel = latch >> 1;
            tone[channel] = (tone[channel] & 0x00F) | ((value & 0x3F) << 4);
        }
    }

    /** Advances the generator by one video frame's worth of samples. */
    public void runFrame(int samples) {
        for (int i = 0; i < samples; i++) {
            sample();
        }
    }

    private void sample() {
        clockDebt += CYCLES_PER_SAMPLE;
        int advance = (int) clockDebt;
        clockDebt -= advance;
        for (int channel = 0; channel < 3; channel++) {
            int period = tone[channel] == 0 ? 1 : tone[channel];
            int half = period * 16;
            counter[channel] += advance;
            while (counter[channel] >= half) {
                counter[channel] -= half;
                state[channel] = !state[channel];
            }
        }
        int noisePeriod;
        switch (tone[3] & 3) {
            case 0: noisePeriod = 16; break;
            case 1: noisePeriod = 32; break;
            case 2: noisePeriod = 64; break;
            default: noisePeriod = tone[2] == 0 ? 1 : tone[2]; break;
        }
        int noiseHalf = noisePeriod * 16;
        counter[3] += advance;
        while (counter[3] >= noiseHalf) {
            counter[3] -= noiseHalf;
            int feedback = (noiseLfsr ^ (noiseLfsr >> 1)) & 1;
            noiseLfsr = (noiseLfsr >> 1) | (feedback << 15);
            state[3] = (noiseLfsr & 1) != 0;
        }

        int mixed = 0;
        int active = 0;
        for (int channel = 0; channel < 4; channel++) {
            if (volume[channel] == 0) {
                continue;
            }
            active++;
            mixed += (state[channel] ? 1 : -1) * volume[channel];
        }
        if (active == 0) {
            mixed = 0;
        } else {
            mixed = mixed * 2200 / (active * 15);
        }
        if (writePos - readPos >= buffer.length) {
            readPos = writePos - buffer.length + 1;
        }
        buffer[writePos % buffer.length] = (short) Math.max(-32768, Math.min(32767, mixed));
        writePos++;
    }

    public int read(short[] out, int offset, int max) {
        int count = Math.min(max, writePos - readPos);
        for (int i = 0; i < count; i++) {
            out[offset + i] = buffer[(readPos + i) % buffer.length];
        }
        readPos += count;
        if (readPos == writePos) {
            readPos = writePos = 0;
        }
        return count;
    }

    public int available() {
        return writePos - readPos;
    }
}
