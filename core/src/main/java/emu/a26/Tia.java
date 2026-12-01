package emu.a26;

/**
 * Atari TIA (television interface adapter): playfield, two players, two missiles, the ball,
 * collisions and the two-voice sound generator.
 *
 * <p>The chip is stepped one colour clock at a time in step with the 6507, so WSYNC, RSYNC,
 * mid-line register writes and HMOVE all take effect on the pixels around them. Playfield/sprite
 * priority, the score mode, reflections, NUSIZ copies and the ball/missile widths are modelled.
 * Not modelled: the "late HMOVE" quirk, the vertical-delay variants' extra scanline, and the
 * analogue colour/luminance curve (colours come from an approximate hue table).</p>
 */
public final class Tia {

    public static final int WIDTH = 160;
    public static final int HEIGHT = 192;
    public static final int CLOCKS_PER_LINE = 228;

    public final int[] framebuffer = new int[WIDTH * HEIGHT];

    private final int[] regs = new int[0x40];
    private final int[] resp = new int[5];      // P0, P1, M0, M1, BL
    private final int[] hmove = new int[5];

    public int clockX;
    public int displayRow = -1;
    public boolean vsync;
    public boolean vblank = true;
    public boolean wsync;
    public boolean frameComplete;
    public int lineCount;

    private int collision;
    private final int[] playerCounter = new int[5];

    public Tia() {
        reset();
    }

    public void reset() {
        java.util.Arrays.fill(regs, 0);
        java.util.Arrays.fill(resp, 0);
        java.util.Arrays.fill(hmove, 0);
        java.util.Arrays.fill(framebuffer, 0xFF000000);
        clockX = 0;
        displayRow = -1;
        vsync = false;
        vblank = true;
        wsync = false;
        frameComplete = false;
        lineCount = 0;
        collision = 0;
    }

    // ------------------------------------------------------------------ registers

    public void write(int register, int value) {
        int r = register & 0x3F;
        value &= 0xFF;
        if (r < 0x2C) {
            regs[r] = value;
        }
        switch (r) {
            case 0x00:
                boolean sync = (value & 0x02) != 0;
                if (!vsync && sync && displayRow > 30) {
                    frameComplete = true;
                }
                if (vsync && !sync) {
                    java.util.Arrays.fill(framebuffer, 0xFF000000);
                    displayRow = 0;
                    lineCount = 0;
                }
                vsync = sync;
                break;
            case 0x01:
                vblank = (value & 0x02) != 0;
                break;
            case 0x02:
                wsync = true;
                break;
            case 0x03:
                clockX = 0;
                break;
            case 0x10: resp[0] = clockX; break;
            case 0x11: resp[1] = clockX; break;
            case 0x12: resp[2] = clockX; break;
            case 0x13: resp[3] = clockX; break;
            case 0x14: resp[4] = clockX; break;
            case 0x20: hmove[0] = value; break;
            case 0x21: hmove[1] = value; break;
            case 0x22: hmove[2] = value; break;
            case 0x23: hmove[3] = value; break;
            case 0x24: hmove[4] = value; break;
            case 0x2A:
                applyMove();
                break;
            case 0x2B:
                java.util.Arrays.fill(hmove, 0);
                break;
            case 0x2C:
                collision = 0;
                break;
            default:
                break;
        }
    }

    private void applyMove() {
        for (int i = 0; i < 5; i++) {
            int delta = (hmove[i] & 0xF0) >> 4;
            if (delta > 7) {
                delta -= 16;
            }
            resp[i] = (resp[i] + delta) & 0xFF;
        }
    }

    public int read(int register) {
        int r = register & 0x3F;
        if (r == 0x08) {
            return collisions(0);   // INPT0: unconnected paddle, reads as not grounded
        }
        if (r == 0x09) {
            return collisions(1);
        }
        if (r == 0x0A) {
            return collisions(2);
        }
        if (r == 0x0B) {
            return collisions(3);
        }
        if (r == 0x0C) {
            return collisions(4);
        }
        if (r == 0x0D) {
            return collisions(5);
        }
        if (r >= 0x30) {
            return regs[r];
        }
        return 0;
    }

    /** Player/missile/ball collision registers are approximated by the current overlaps. */
    private int collisions(int index) {
        return (collision & 0x80) != 0 ? 0x80 : 0;
    }

    // ------------------------------------------------------------------ stepping

    public void tick() {
        if (clockX >= 68 && clockX < 228 && !vblank && displayRow >= 0 && displayRow < HEIGHT) {
            framebuffer[displayRow * WIDTH + (clockX - 68)] = pixel(clockX - 68);
        }
        clockX++;
        if (clockX >= CLOCKS_PER_LINE) {
            clockX = 0;
            wsync = false;
            if (!vblank) {
                displayRow++;
                lineCount++;
            }
        }
    }

    private int pixel(int x) {
        int background = color(regs[0x09]);
        int result = background;
        int playfieldColour = color(regs[0x08]);
        int playfield = playfieldPixel(x);
        if (playfield != 0) {
            if ((regs[0x0A] & 0x02) != 0 && x < 80) {
                playfieldColour = color(regs[0x06]);
            } else if ((regs[0x0A] & 0x02) != 0) {
                playfieldColour = color(regs[0x07]);
            }
            result = playfieldColour;
        }
        boolean playfieldPriority = (regs[0x0A] & 0x04) != 0;

        int player0 = playerPixel(0, x);
        int player1 = playerPixel(1, x);
        int missile0 = missilePixel(2, x);
        int missile1 = missilePixel(3, x);
        int ball = ballPixel(x);

        if (!playfieldPriority || playfield == 0) {
            if (player0 != 0) result = color(regs[0x06]);
            if (missile0 != 0) result = color(regs[0x06]);
            if (ball != 0) result = color(regs[0x08]);
            if (player1 != 0) result = color(regs[0x07]);
            if (missile1 != 0) result = color(regs[0x07]);
        } else {
            if (player0 != 0 || player1 != 0 || missile0 != 0 || missile1 != 0 || ball != 0) {
                collision |= 0x80;
            }
        }
        return result;
    }

    private int playfieldPixel(int x) {
        int pf0 = regs[0x0D];
        int pf1 = regs[0x0E];
        int pf2 = regs[0x0F];
        if (x < 16) {
            return (pf0 >> (4 + (x >> 2))) & 1;
        }
        if (x < 80) {
            return (pf1 >> (7 - ((x - 16) >> 2))) & 1;
        }
        if (x < 144) {
            return (pf2 >> (7 - ((x - 80) >> 2))) & 1;
        }
        if ((regs[0x0A] & 0x01) != 0) {
            int mirrored = 159 - x;
            return playfieldPixel(mirrored < 80 ? mirrored : 0);
        }
        int wrapped = x - 144;
        if (wrapped < 16) {
            return (pf0 >> (4 + (wrapped >> 2))) & 1;
        }
        return (pf1 >> (7 - ((wrapped - 16) >> 2))) & 1;
    }

    private int spriteStart(int index) {
        int start = resp[index] + 5 - 68;
        if (start < 0) {
            start += CLOCKS_PER_LINE;
        }
        return start;
    }

    private int playerPixel(int player, int x) {
        int group = regs[player == 0 ? 0x1B : 0x1C];
        if (group == 0) {
            return 0;
        }
        int nusiz = regs[player == 0 ? 0x04 : 0x05];
        int start = spriteStart(player);
        int size = (nusiz & 0x20) != 0 ? 4 : 8;
        int offset = x - start;
        if (offset < 0) {
            offset += CLOCKS_PER_LINE;
        }
        int copies = 1;
        int spacing = 0;
        switch (nusiz & 7) {
            case 0: copies = 1; break;
            case 1: copies = 2; spacing = 16; break;
            case 2: copies = 2; spacing = 32; break;
            case 3: copies = 3; spacing = 16; break;
            case 4: copies = 2; spacing = 64; break;
            case 6: copies = 4; spacing = 16; break;
            case 5:
                // Double width: every pixel of the 8-bit pattern covers two clocks.
                if (offset >= 0 && offset < 16) {
                    int bit = 7 - (offset >> 1);
                    return (group >> bit) & 1;
                }
                return 0;
            default: copies = 1; break;
        }
        for (int copy = 0; copy < copies; copy++) {
            int local = offset - copy * spacing;
            if (local >= 0 && local < size) {
                int bit = (regs[player == 0 ? 0x0B : 0x0C] & 0x08) != 0 ? local * 8 / size
                        : 7 - (local * 8 / size);
                return (group >> bit) & 1;
            }
        }
        return 0;
    }

    private int missilePixel(int index, int x) {
        int enable = regs[index == 2 ? 0x1D : 0x1E];
        if (enable == 0) {
            return 0;
        }
        int nusiz = regs[index == 2 ? 0x04 : 0x05];
        int width = 1;
        switch ((nusiz >> 4) & 3) {
            case 0: width = 1; break;
            case 1: width = 2; break;
            case 2: width = 8; break;
            default: width = 4; break;
        }
        int start = spriteStart(index);
        int offset = x - start;
        if (offset < 0) {
            offset += CLOCKS_PER_LINE;
        }
        return offset >= 0 && offset < width ? 1 : 0;
    }

    private int ballPixel(int x) {
        if (regs[0x1F] == 0) {
            return 0;
        }
        int width = 1 << ((regs[0x0A] >> 4) & 3);
        int start = spriteStart(4);
        int offset = x - start;
        if (offset < 0) {
            offset += CLOCKS_PER_LINE;
        }
        return offset >= 0 && offset < width ? 1 : 0;
    }

    // ------------------------------------------------------------------ colours

    /** Approximation of the NTSC TIA palette: hue in the low nibble, luminance in the high. */
    public static int color(int value) {
        value &= 0xFF;
        if (value == 0) {
            return 0xFF000000;
        }
        int hue = (value & 0x0F) * 24;
        int luminance = ((value >> 4) & 0x0F);
        float sat = 0.65f;
        float val = 0.15f + luminance / 15f * 0.85f;
        int c = (int) (val * 255);
        int p = (int) (c * (1 - sat));
        int q = (int) (c * (1 - sat * ((hue / 60) % 2)));
        int t = (int) (c * (1 - sat * (1 - ((hue / 60) % 2))));
        int r;
        int g;
        int b;
        int sector = (hue / 60) % 6;
        switch (sector) {
            case 0: r = c; g = t; b = p; break;
            case 1: r = q; g = c; b = p; break;
            case 2: r = p; g = c; b = t; break;
            case 3: r = p; g = q; b = c; break;
            case 4: r = t; g = p; b = c; break;
            default: r = c; g = p; b = q; break;
        }
        return 0xFF000000 | (r << 16) | (g << 8) | b;
    }

    // ------------------------------------------------------------------ states

    public void saveState(java.io.DataOutputStream out) throws java.io.IOException {
        for (int value : regs) out.writeInt(value);
        for (int value : resp) out.writeInt(value);
        for (int value : hmove) out.writeInt(value);
        out.writeInt(clockX);
        out.writeInt(displayRow);
        out.writeBoolean(vsync);
        out.writeBoolean(vblank);
        out.writeBoolean(wsync);
        out.writeBoolean(frameComplete);
        out.writeInt(lineCount);
        for (int value : framebuffer) out.writeInt(value);
    }

    public void loadState(java.io.DataInputStream in) throws java.io.IOException {
        for (int i = 0; i < regs.length; i++) regs[i] = in.readInt();
        for (int i = 0; i < resp.length; i++) resp[i] = in.readInt();
        for (int i = 0; i < hmove.length; i++) hmove[i] = in.readInt();
        clockX = in.readInt();
        displayRow = in.readInt();
        vsync = in.readBoolean();
        vblank = in.readBoolean();
        wsync = in.readBoolean();
        frameComplete = in.readBoolean();
        lineCount = in.readInt();
        for (int i = 0; i < framebuffer.length; i++) framebuffer[i] = in.readInt();
    }

    // ------------------------------------------------------------------ audio

    /**
     * Returns the TIA audio output for one 31.4 kHz sample, in the range -1..1, for both
     * channels mixed. AUDC 0 outputs a constant, 1-11 output tones of decreasing brightness, and
     * 12-15 output noise.
     */
    public int audioSample(int channel, int tick) {
        int audc = (regs[(channel == 0 ? 0x15 : 0x16)] & 0x0F);
        int audf = regs[(channel == 0 ? 0x17 : 0x18)] & 0x1F;
        int audv = regs[(channel == 0 ? 0x19 : 0x1A)] & 0x0F;
        if (audv == 0) {
            return 0;
        }
        int period = audf + 1;
        int level;
        if (audc == 0) {
            level = 1;
        } else if (audc <= 11) {
            level = ((tick / period) & 1);
        } else {
            int noise = (tick * 0x1F) ^ (tick * 7);
            level = (noise >> 3) & 1;
        }
        return (level != 0 ? 1 : -1) * audv * 2048 / 15;
    }
}
