package emu.gb;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;

/**
 * Game Boy picture unit: 160x144 output, background/window tilemap, 8x8 and 8x16 sprites with the
 * DMG or native CGB priority rules, LCD mode timing (456 dots per line, 154 lines) and STAT interrupts.
 */
public final class GbPpu {

    public static final int WIDTH = 160;
    public static final int HEIGHT = 144;
    public static final int DOTS_PER_LINE = 456;
    public static final int LINES = 154;

    /** DMG green palette, lightest first. */
    private static final int[] SHADES = {0xFF9BBC0F, 0xFF8BAC0F, 0xFF306230, 0xFF0F380F};

    public final int[] framebuffer = new int[WIDTH * HEIGHT];
    public final byte[] vram;
    int vramBank;
    private final byte[] bgPalette = new byte[64];
    private final byte[] objPalette = new byte[64];
    private int bgPaletteIndex;
    private int objPaletteIndex;
    public final byte[] oam = new byte[0xA0];

    public int lcdc = 0x91;
    public int stat = 0x85;
    public int scy, scx, ly, lyc, bgp = 0xFC, obp0 = 0xFF, obp1 = 0xFF, wy, wx;
    int lineDot;
    private int mode;
    private int windowLine;
    boolean frameReady;

    /** Set by the machine: raises the LCD STAT interrupt line. */
    private final GbMachine machine;

    private final int[] bgIndex = new int[WIDTH];
    private final boolean[] bgPriority = new boolean[WIDTH];
    private final int[] chosenSprites = new int[10];
    private final int[] spriteColor = new int[WIDTH];
    private final boolean[] spriteCovered = new boolean[WIDTH];

    public GbPpu(GbMachine machine) {
        this.machine = machine;
        this.vram = new byte[machine.colorMode ? 0x4000 : 0x2000];
    }

    public static int rgbFor(int shade) {
        return SHADES[shade & 3];
    }

    void reset() {
        lcdc = 0x91;
        stat = 0x85;
        scy = scx = ly = lyc = wy = wx = 0;
        bgp = 0xFC;
        obp0 = obp1 = 0xFF;
        lineDot = 0;
        mode = 2;
        windowLine = 0;
        frameReady = false;
        vramBank = 0;
        bgPaletteIndex = objPaletteIndex = 0;
        java.util.Arrays.fill(bgPalette, (byte) 0xFF);
        java.util.Arrays.fill(objPalette, (byte) 0);
        java.util.Arrays.fill(vram, (byte) 0);
        java.util.Arrays.fill(oam, (byte) 0);
        for (int i = 0; i < framebuffer.length; i++) {
            framebuffer[i] = machine.colorMode ? 0xFFFFFFFF : SHADES[0];
        }
    }

    int readVram(int offset) {
        return vram[vramBank * 0x2000 + offset] & 0xFF;
    }

    void writeVram(int offset, int value) {
        vram[vramBank * 0x2000 + offset] = (byte) value;
    }

    // https://gbdev.io/pandocs/Palettes.html#lcd-color-palettes-cgb-only
    int readPalette(int address) {
        switch (address) {
            case 0xFF68: return 0x40 | bgPaletteIndex;
            case 0xFF6A: return 0x40 | objPaletteIndex;
            case 0xFF69: return mode == 3 ? 0xFF : bgPalette[bgPaletteIndex & 63] & 0xFF;
            default: return mode == 3 ? 0xFF : objPalette[objPaletteIndex & 63] & 0xFF;
        }
    }

    void writePalette(int address, int value) {
        switch (address) {
            case 0xFF68: bgPaletteIndex = value & 0xBF; break;
            case 0xFF6A: objPaletteIndex = value & 0xBF; break;
            case 0xFF69: bgPaletteIndex = storePalette(bgPalette, bgPaletteIndex, value); break;
            case 0xFF6B: objPaletteIndex = storePalette(objPalette, objPaletteIndex, value); break;
            default: break;
        }
    }

    private int storePalette(byte[] palette, int index, int value) {
        if (mode != 3) palette[index & 63] = (byte) value;
        return (index & 0x80) == 0 ? index : 0x80 | ((index + 1) & 63);
    }

    private static int color(byte[] palette, int number, int index) {
        int offset = number * 8 + index * 2;
        int rgb555 = (palette[offset] & 0xFF) | (palette[offset + 1] << 8);
        int r = rgb555 & 31;
        int g = (rgb555 >>> 5) & 31;
        int b = (rgb555 >>> 10) & 31;
        return 0xFF000000 | (expandColor(r) << 16) | (expandColor(g) << 8) | expandColor(b);
    }

    private static int expandColor(int component) {
        return (component << 3) | (component >>> 2);
    }

    boolean isLcdOn() {
        return (lcdc & 0x80) != 0;
    }

    public int statRegister() {
        int value = stat & 0x78;
        value |= mode & 0x03;
        value |= (ly == lyc ? 0x04 : 0);
        return value | 0x80;
    }

    void writeStat(int value) {
        stat = (stat & 0x07) | (value & 0x78);
        checkCoincidence();
    }

    void writeLyc(int value) {
        lyc = value & 0xFF;
        checkCoincidence();
    }

    private void checkCoincidence() {
        boolean equal = ly == lyc;
        boolean wasSet = (stat & 0x04) != 0;
        if (equal) {
            stat |= 0x04;
            if (!wasSet && (stat & 0x40) != 0) {
                machine.requestInterrupt(GbMachine.INT_STAT);
            }
        } else {
            stat &= ~0x04;
        }
    }

    /** Advances one dot (one clock of the 4.19 MHz dot clock). */
    void step() {
        if (!isLcdOn()) {
            ly = 0;
            lineDot = 0;
            mode = 0;
            windowLine = 0;
            return;
        }
        lineDot++;
        if (lineDot >= DOTS_PER_LINE) {
            lineDot = 0;
            ly++;
            if (ly == HEIGHT) {
                frameReady = true;
                machine.requestInterrupt(GbMachine.INT_VBLANK);
            } else if (ly >= LINES) {
                ly = 0;
                windowLine = 0;
            }
            checkCoincidence();
        }

        int newMode;
        if (ly < HEIGHT) {
            newMode = lineDot < 80 ? 2 : lineDot < 252 ? 3 : 0;
        } else {
            newMode = 1;
        }
        boolean startsHblank = lineDot == 252 && ly < HEIGHT;
        if (startsHblank) {
            renderLine(ly);
        }
        setMode(newMode);
        if (startsHblank && machine.colorMode) {
            machine.onHblank();
        }
    }

    private void setMode(int next) {
        if (next == mode) {
            return;
        }
        mode = next;
        int mask = next == 0 ? 0x08 : next == 1 ? 0x10 : 0x20;
        if ((stat & mask) != 0) {
            machine.requestInterrupt(GbMachine.INT_STAT);
        }
    }

    // ------------------------------------------------------------------ rendering

    private void renderLine(int y) {
        int rowBase = y * WIDTH;
        if (!machine.colorMode && (lcdc & 0x01) == 0) {
            // background disabled: colour 0 from BGP, but objects still show over it
            java.util.Arrays.fill(bgIndex, 0);
            int blank = rgbFor(bgp & 3);
            for (int x = 0; x < WIDTH; x++) {
                framebuffer[rowBase + x] = blank;
            }
            if ((lcdc & 0x02) != 0) {
                drawSprites(y, rowBase);
            }
            return;
        }

        int mapBase = (lcdc & 0x08) != 0 ? 0x1C00 : 0x1800;
        int dataBase = (lcdc & 0x10) != 0 ? 0x0000 : 0x1000;
        int windowMapBase = (lcdc & 0x40) != 0 ? 0x1C00 : 0x1800;
        boolean windowEnabled = (lcdc & 0x20) != 0;
        int windowX = wx - 7;
        boolean windowVisible = windowEnabled && y >= wy && windowX < WIDTH;
        int windowPixels = 0;

        for (int x = 0; x < WIDTH; x++) {
            int mapAddress;
            int pixelX;
            int pixelY;
            if (windowVisible && x >= windowX) {
                int wxPixel = x - windowX;
                int wyPixel = windowLine;
                mapAddress = windowMapBase + ((wyPixel >> 3) << 5) + (wxPixel >> 3);
                pixelX = wxPixel & 7;
                pixelY = wyPixel & 7;
                windowPixels++;
            } else {
                int sx = (scx + x) & 0xFF;
                int sy = (scy + y) & 0xFF;
                mapAddress = mapBase + ((sy >> 3) << 5) + (sx >> 3);
                pixelX = sx & 7;
                pixelY = sy & 7;
            }

            int tile = vram[mapAddress] & 0xFF;
            int attr = machine.colorMode ? vram[0x2000 + mapAddress] & 0xFF : 0;
            if ((attr & 0x20) != 0) pixelX = 7 - pixelX;
            if ((attr & 0x40) != 0) pixelY = 7 - pixelY;
            // $8000 mode uses unsigned tile numbers; $8800 mode treats them as signed bytes
            int tileAddress = (dataBase == 0x1000
                    ? (0x1000 + ((byte) tile) * 16)
                    : tile * 16) & 0x1FFF;
            if ((attr & 8) != 0) tileAddress += 0x2000;
            int lo = vram[tileAddress + pixelY * 2] & 0xFF;
            int hi = vram[tileAddress + pixelY * 2 + 1] & 0xFF;
            int bit = 7 - pixelX;
            int color = ((lo >> bit) & 1) | (((hi >> bit) & 1) << 1);

            bgIndex[x] = color;
            bgPriority[x] = (attr & 0x80) != 0;
            framebuffer[rowBase + x] = machine.colorMode ? color(bgPalette, attr & 7, color)
                    : rgbFor((bgp >> (color * 2)) & 3);
        }

        if (windowVisible && windowPixels > 0) {
            windowLine++;
        }

        if ((lcdc & 0x02) != 0) {
            drawSprites(y, rowBase);
        }
    }

    private void drawSprites(int y, int rowBase) {
        int height = (lcdc & 0x04) != 0 ? 16 : 8;
        int[] chosen = chosenSprites;
        int count = 0;
        for (int i = 0; i < 40 && count < 10; i++) {
            int spriteY = (oam[i * 4] & 0xFF) - 16;
            if (y >= spriteY && y < spriteY + height) {
                chosen[count++] = i;
            }
        }

        // DMG resolves ties by X, then OAM index; CGB keeps the original OAM order.
        if (!machine.colorMode) {
            for (int i = 1; i < count; i++) {
                int sprite = chosen[i];
                int x = oam[sprite * 4 + 1] & 0xFF;
                int j = i - 1;
                while (j >= 0 && (oam[chosen[j] * 4 + 1] & 0xFF) > x) {
                    chosen[j + 1] = chosen[j];
                    j--;
                }
                chosen[j + 1] = sprite;
            }
        }

        java.util.Arrays.fill(spriteColor, 0);
        java.util.Arrays.fill(spriteCovered, false);
        for (int k = 0; k < count; k++) {
            int sprite = chosen[k];
            int base = sprite * 4;
            int spriteX = (oam[base + 1] & 0xFF) - 8;
            int spriteY = (oam[base] & 0xFF) - 16;
            int tile = oam[base + 2] & 0xFF;
            int attributes = oam[base + 3] & 0xFF;
            boolean flipY = (attributes & 0x40) != 0;
            boolean flipX = (attributes & 0x20) != 0;
            int row = y - spriteY;
            if (flipY) {
                row = height - 1 - row;
            }
            if (height == 16) {
                tile &= 0xFE;
                if (row >= 8) {
                    tile++;
                    row -= 8;
                }
            }
            int tileAddress = tile * 16 + row * 2;
            if (machine.colorMode && (attributes & 8) != 0) tileAddress += 0x2000;
            int lo = vram[tileAddress] & 0xFF;
            int hi = vram[tileAddress + 1] & 0xFF;
            for (int px = 0; px < 8; px++) {
                int screenX = spriteX + px;
                if (screenX < 0 || screenX >= WIDTH) {
                    continue;
                }
                if (spriteCovered[screenX]) {
                    continue;  // a higher priority sprite already covers this pixel
                }
                int bit = flipX ? px : 7 - px;
                int color = ((lo >> bit) & 1) | (((hi >> bit) & 1) << 1);
                if (color == 0) {
                    continue;
                }
                spriteCovered[screenX] = true;
                boolean behind = (attributes & 0x80) != 0;
                boolean bgWins = machine.colorMode ? (lcdc & 1) != 0 && (behind || bgPriority[screenX]) : behind;
                if (bgWins && bgIndex[screenX] != 0) {
                    continue;  // the background wins this pixel
                }
                int palette = (attributes & 0x10) != 0 ? obp1 : obp0;
                spriteColor[screenX] = machine.colorMode ? color(objPalette, attributes & 7, color)
                        : rgbFor((palette >> (color * 2)) & 3);
            }
        }

        for (int x = 0; x < WIDTH; x++) {
            if (spriteColor[x] != 0) {  // 0 = transparent; every real shade has alpha 0xFF
                framebuffer[rowBase + x] = spriteColor[x];
            }
        }
    }

    // ------------------------------------------------------------------ state

    void saveState(DataOutputStream out) throws IOException {
        out.write(lcdc);
        out.write(stat);
        out.write(scy);
        out.write(scx);
        out.write(ly);
        out.write(lyc);
        out.write(bgp);
        out.write(obp0);
        out.write(obp1);
        out.write(wy);
        out.write(wx);
        out.writeInt(lineDot);
        out.writeInt(mode);
        out.writeInt(windowLine);
        out.write(vram);
        out.write(oam);
        if (machine.colorMode) {
            out.writeByte(vramBank);
            out.writeByte(bgPaletteIndex);
            out.writeByte(objPaletteIndex);
            out.write(bgPalette);
            out.write(objPalette);
        }
    }

    void loadState(DataInputStream in) throws IOException {
        lcdc = in.readUnsignedByte();
        stat = in.readUnsignedByte();
        scy = in.readUnsignedByte();
        scx = in.readUnsignedByte();
        ly = in.readUnsignedByte();
        lyc = in.readUnsignedByte();
        bgp = in.readUnsignedByte();
        obp0 = in.readUnsignedByte();
        obp1 = in.readUnsignedByte();
        wy = in.readUnsignedByte();
        wx = in.readUnsignedByte();
        lineDot = in.readInt();
        mode = in.readInt();
        windowLine = in.readInt();
        in.readFully(vram);
        in.readFully(oam);
        if (machine.colorMode) {
            vramBank = in.readUnsignedByte() & 1;
            bgPaletteIndex = in.readUnsignedByte() & 0xBF;
            objPaletteIndex = in.readUnsignedByte() & 0xBF;
            in.readFully(bgPalette);
            in.readFully(objPalette);
        }
    }
}
