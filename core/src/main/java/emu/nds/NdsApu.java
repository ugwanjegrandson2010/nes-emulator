package emu.nds;

/**
 * The DS sound hardware: sixteen channels, each one playing PCM8, PCM16, IMA-ADPCM or (channels
 * 8-15) a PSG rectangular wave or white noise, mixed to one 32.768 kHz stream.
 *
 * <p>The registers live at {@code 0x04000400..0x040005FF} and are writable by the ARM7 only, which
 * is why {@link NdsMachine} routes that window here. Mixing is a straight sum of the enabled
 * channels with their volume multipliers and dividers; the capture unit and the microphone are not
 * modelled.
 */
public final class NdsApu {

    /** Native output rate of the hardware, in Hz. */
    public static final int SAMPLE_RATE = 32768;

    /** The ARM7 timer clock the channel sample rates are derived from (33513982 / 2). */
    private static final double TIMER_CLOCK = 16756991.0;

    private static final int[] ADPCM_STEP = {
            7, 8, 9, 10, 11, 12, 13, 14, 16, 17, 19, 21, 23, 25, 28, 31, 34, 37, 41, 45,
            50, 55, 60, 66, 73, 80, 88, 97, 107, 118, 130, 143, 157, 173, 190, 209, 230, 253,
            279, 307, 337, 371, 408, 449, 494, 544, 598, 658, 724, 796, 876, 963, 1060, 1166,
            1282, 1411, 1552, 1707, 1878, 2066, 2272, 2499, 2749, 3024, 3327, 3660, 4026, 4428,
            4871, 5358, 5894, 6484, 7132, 7845, 8630, 9493, 10442, 11487, 12635, 13899, 15289,
            16818, 18500, 20350, 22385, 24623, 27086, 29794, 32767
    };

    private static final int[] ADPCM_INDEX = {
            -1, -1, -1, -1, 2, 4, 6, 8, -1, -1, -1, -1, 2, 4, 6, 8
    };

    private final NdsMachine machine;
    private final byte[] regs = new byte[0x200];
    private final Channel[] channels = new Channel[16];

    private final short[] ring = new short[32768];
    private int ringStart;
    private int ringCount;

    public NdsApu(NdsMachine machine) {
        this.machine = machine;
        for (int i = 0; i < channels.length; i++) {
            channels[i] = new Channel(i);
        }
    }

    public void reset() {
        java.util.Arrays.fill(regs, (byte) 0);
        for (Channel channel : channels) {
            channel.reset();
        }
        ringStart = 0;
        ringCount = 0;
    }

    // ------------------------------------------------------------------ registers

    /** Handles a write from the ARM7 to {@code 0x04000400..0x040005FF}. */
    public void write(int offset, int value, int size) {
        int base = offset - 0x400;
        for (int i = 0; i < size && base + i < regs.length; i++) {
            regs[base + i] = (byte) (value >> (8 * i));
        }
        if (base < 0x100) {
            updateChannel(base >> 4);
        }
    }

    public int read(int offset, int size) {
        int base = offset - 0x400;
        int result = 0;
        for (int i = 0; i < size && base + i < regs.length; i++) {
            result |= (regs[base + i] & 0xFF) << (8 * i);
        }
        return result;
    }

    private int word(int base) {
        return (regs[base] & 0xFF) | ((regs[base + 1] & 0xFF) << 8)
                | ((regs[base + 2] & 0xFF) << 16) | ((regs[base + 3] & 0xFF) << 24);
    }

    private int half(int base) {
        return (regs[base] & 0xFF) | ((regs[base + 1] & 0xFF) << 8);
    }

    private void updateChannel(int index) {
        Channel channel = channels[index];
        int base = index * 16;
        int cnt = word(base);
        channel.cnt = cnt;
        channel.sad = word(base + 4) & 0x03FFFFFF;
        channel.tmr = half(base + 8) & 0xFFFF;
        channel.loopStart = half(base + 0x0A) & 0xFFFF;
        channel.len = word(base + 0x0C) & 0x003FFFFF;
        boolean start = (cnt & 0x80000000) != 0;
        if (start && !channel.active) {
            channel.start();
        } else if (!start) {
            channel.active = false;
        }
    }

    // ------------------------------------------------------------------ mixing

    /** Advances the mixer by {@code samples} output samples. */
    public void run(int samples) {
        int master = half(0x100);
        boolean enabled = (master & 0x8000) != 0;
        int volume = master & 0x7F;
        for (int i = 0; i < samples; i++) {
            int mixed = 0;
            if (enabled) {
                for (Channel channel : channels) {
                    if (channel.active) {
                        mixed += channel.next();
                    }
                }
                mixed = (int) (mixed * (double) volume / 127.0);
                if (mixed > 32767) {
                    mixed = 32767;
                } else if (mixed < -32768) {
                    mixed = -32768;
                }
            }
            push((short) mixed);
        }
    }

    private void push(short sample) {
        if (ringCount == ring.length) {
            // the host is not draining: drop the oldest sample so timing never blocks emulation
            ringStart = (ringStart + 1) % ring.length;
            ringCount--;
        }
        ring[(ringStart + ringCount) % ring.length] = sample;
        ringCount++;
    }

    /** Copies pending samples into {@code out}; returns how many were written. */
    public int read(short[] out, int offset, int max) {
        int written = 0;
        while (written < max && ringCount > 0) {
            out[offset + written++] = ring[ringStart];
            ringStart = (ringStart + 1) % ring.length;
            ringCount--;
        }
        return written;
    }

    /** One of the sixteen hardware channels. */
    private final class Channel {
        final int index;
        int cnt;
        int sad;
        int tmr;
        int loopStart;
        int len;

        boolean active;
        int lastSample;
        double phase;          // fractional position inside this source sample
        double step;           // source samples per output sample

        // PCM / ADPCM position
        int sampleIndex;       // PCM: sample number; ADPCM: decoded samples so far
        int blockStart;        // ADPCM: byte offset of the current block from SAD
        int nibbleIndex;       // ADPCM: 0..63 inside the current block
        int adpcmSample;
        int adpcmIndex;

        // PSG
        int psgPhase;
        int noise;

        Channel(int index) {
            this.index = index;
        }

        void reset() {
            cnt = 0;
            sad = 0;
            tmr = 0;
            loopStart = 0;
            len = 0;
            active = false;
            lastSample = 0;
            phase = 0;
            step = 0;
        }

        void start() {
            active = true;
            lastSample = 0;
            phase = 0;
            sampleIndex = 0;
            blockStart = 0;
            nibbleIndex = 0;
            psgPhase = 0;
            noise = 0x7FFF;
            double rate = TIMER_CLOCK / (65536 - tmr);
            step = rate / SAMPLE_RATE;
            if (format() == 2) {
                loadAdpcmBlock();
            }
        }

        int format() {
            return (cnt >>> 29) & 3;
        }

        int repeat() {
            return (cnt >>> 27) & 3;
        }

        boolean isPsg() {
            return format() == 3;
        }

        /** Produces one output sample for this channel. */
        int next() {
            if (step > 0) {
                phase += step;
                while (phase >= 1.0) {
                    phase -= 1.0;
                    advance();
                    if (!active) {
                        return 0;
                    }
                }
            }
            int volume = (cnt & 0x7F);
            int divider = (cnt >>> 8) & 3;
            double gain = (volume / 127.0) / (1 << divider) * 0.55;
            return (int) (lastSample * gain);
        }

        private void advance() {
            int format = format();
            if (format == 3) {
                if (index >= 14) {
                    advanceNoise();
                } else {
                    advanceSquare();
                }
                return;
            }
            if (format == 2) {
                advanceAdpcm();
                return;
            }
            advancePcm();
        }

        private void advanceSquare() {
            int duty = (cnt >>> 24) & 7;
            psgPhase = (psgPhase + 1) & 7;
            lastSample = psgPhase <= duty ? 26000 : -26000;
        }

        private void advanceNoise() {
            int x = noise;
            if ((x & 1) != 0) {
                x = (x >> 1) ^ 0x6000;
                lastSample = -26000;
            } else {
                x >>= 1;
                lastSample = 26000;
            }
            noise = x & 0x7FFF;
        }

        private void advancePcm() {
            int total = totalSamples();
            if (total > 0 && sampleIndex >= total) {
                if (repeat() == 1) {
                    sampleIndex = loopSample();
                } else {
                    active = false;
                    return;
                }
            }
            if (format() == 0) {
                lastSample = (byte) machine.bus7.read8(sad + sampleIndex) * 256;
            } else {
                lastSample = (short) machine.bus7.read16(sad + sampleIndex * 2);
            }
            sampleIndex++;
        }

        private void advanceAdpcm() {
            int lengthBytes = len * 4;
            if (nibbleIndex >= 64) {
                blockStart += 36;
                nibbleIndex = 0;
                if (lengthBytes > 0 && blockStart + 36 > lengthBytes) {
                    if (repeat() == 1) {
                        blockStart = snappedLoopStart();
                        loadAdpcmBlock();
                    } else {
                        active = false;
                        return;
                    }
                } else {
                    loadAdpcmBlock();
                }
            }
            int data = machine.bus7.read8(sad + blockStart + 4 + (nibbleIndex >> 1));
            int nibble = (nibbleIndex & 1) == 0 ? data & 0xF : (data >> 4) & 0xF;
            nibbleIndex++;

            int stepValue = ADPCM_STEP[adpcmIndex];
            int diff = stepValue >> 3;
            if ((nibble & 1) != 0) {
                diff += stepValue >> 2;
            }
            if ((nibble & 2) != 0) {
                diff += stepValue >> 1;
            }
            if ((nibble & 4) != 0) {
                diff += stepValue;
            }
            adpcmSample += (nibble & 8) != 0 ? -diff : diff;
            if (adpcmSample > 32767) {
                adpcmSample = 32767;
            } else if (adpcmSample < -32768) {
                adpcmSample = -32768;
            }
            adpcmIndex += ADPCM_INDEX[nibble];
            if (adpcmIndex < 0) {
                adpcmIndex = 0;
            } else if (adpcmIndex > 88) {
                adpcmIndex = 88;
            }
            lastSample = adpcmSample;
        }

        private void loadAdpcmBlock() {
            int header = machine.bus7.read32(sad + blockStart);
            adpcmSample = (short) (header & 0xFFFF);
            adpcmIndex = (header >>> 16) & 0x7F;
            if (adpcmIndex > 88) {
                adpcmIndex = 88;
            }
        }

        private int totalSamples() {
            if (len == 0) {
                return 0;
            }
            return format() == 0 ? len * 4 : len * 2;
        }

        private int loopSample() {
            return loopStart * 4;
        }

        private int snappedLoopStart() {
            int bytes = loopStart * 4;
            return bytes - (bytes % 36);
        }
    }
}
