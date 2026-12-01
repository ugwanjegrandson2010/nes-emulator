package emu.sms;

/**
 * Sega Master System VDP (mode 4). Renders one raster line at a time so mid-frame register
 * writes and line interrupts take effect on the lines that follow them.
 *
 * <p>Not modelled: legacy modes 0-3 (TMS9918), which only a handful of pre-1986 cartridges use,
 * the 224-line display variant, and Game Gear scroll locking.</p>
 */
public final class SmsVdp {

    public static final int WIDTH = 256;
    public static final int HEIGHT = 192;
    public static final int VRAM_SIZE = 0x4000;

    public final int[] vram = new int[VRAM_SIZE];
    public final int[] cram = new int[32];
    public final int[] regs = new int[16];
    /** 256x192 output; the Game Gear core crops the centre 160x144 of this image. */
    public final int[] screen = new int[WIDTH * HEIGHT];

    public int status;
    public int lineCounter;
    public boolean vblank;
    public boolean frameReady;
    public boolean gameGear;

    private int address;
    private int code;
    private boolean latch;
    private int readLatch;
    private int grab;
    private final int[] bgPriority = new int[WIDTH];
    private final int[] bgIndex = new int[WIDTH];
    private final int[] spriteIndex = new int[WIDTH];
    private final int[] spritePriority = new int[WIDTH];

    public SmsVdp(boolean gameGear) {
        this.gameGear = gameGear;
        reset();
    }

    public void reset() {
        java.util.Arrays.fill(vram, 0);
        java.util.Arrays.fill(cram, 0);
        java.util.Arrays.fill(regs, 0);
        java.util.Arrays.fill(screen, 0xFF000000);
        status = 0;
        lineCounter = 0;
        vblank = false;
        frameReady = false;
        address = 0;
        code = 0;
        latch = false;
        readLatch = 0;
    }

    // ------------------------------------------------------------------ ports

    public void writeControl(int value) {
        value &= 0xFF;
        if (!latch) {
            address = (address & 0xFF00) | value;
            latch = true;
            return;
        }
        latch = false;
        code = (value >> 6) & 3;
        address = (address & 0x00FF) | ((value & 0x3F) << 8);
        if (code == 2) {
            // Register write: the first byte holds the data, the low nibble selects the register.
            int register = value & 0x0F;
            regs[register] = address & 0xFF;
            address = 0;
            return;
        }
        if (code == 3) {
            address &= 0x1F;   // CRAM
        } else {
            address &= 0x3FFF;
        }
        if (code == 0) {
            grab = 0;
            readLatch = vram[address];
            address = (address + 1) & 0x3FFF;
        }
    }

    public int readControl() {
        latch = false;
        int result = status;
        status &= ~0x80;      // reading clears the frame interrupt flag
        return result;
    }

    public void writeData(int value) {
        value &= 0xFF;
        if (code == 3) {
            cram[address & 0x1F] = value;
            address = (address + 1) & 0x1F;
        } else {
            vram[address] = value;
            address = (address + 1) & 0x3FFF;
            readLatch = value;
        }
        latch = false;
    }

    public int readData() {
        latch = false;
        if (code == 3) {
            int value = readLatch;
            readLatch = cram[address & 0x1F];
            address = (address + 1) & 0x1F;
            return value;
        }
        int value = readLatch;
        readLatch = vram[address];
        address = (address + 1) & 0x3FFF;
        return value;
    }

    public int readVCounter() {
        return 0;
    }

    // ------------------------------------------------------------------ timing

    /** Advances to the next raster line, raising the line and frame interrupts. */
    public boolean nextLine() {
        if (vblank) {
            return false;
        }
        boolean irq = false;
        if (regs[0] != 0 || regs[1] != 0) {
            lineCounter--;
            if (lineCounter < 0) {
                lineCounter = regs[10];
                if (lineCounter == 0) {
                    lineCounter = 0;
                }
                status |= 0x40;
                if ((regs[0] & 0x10) != 0) {
                    irq = true;
                }
            }
        }
        return irq;
    }

    public void startFrame() {
        vblank = false;
        status &= ~0x80;
        lineCounter = regs[10];
        frameReady = false;
    }

    public void enterVblank() {
        vblank = true;
        status |= 0x80;
    }

    public boolean frameInterruptEnabled() {
        return (regs[1] & 0x20) != 0;
    }

    // ------------------------------------------------------------------ colours

    public int color(int entry) {
        int value = entry & 0xFF;
        if (gameGear) {
            int r = value & 0x0F;
            int g = (value >> 4) & 0x0F;
            int b = (value >> 8) & 0x0F;
            return 0xFF000000 | (r * 17) << 16 | (g * 17) << 8 | (b * 17);
        }
        int r = (value & 0x03) * 85;
        int g = ((value >> 2) & 0x03) * 85;
        int b = ((value >> 4) & 0x03) * 85;
        return 0xFF000000 | (r << 16) | (g << 8) | b;
    }

    // ------------------------------------------------------------------ rendering

    public void renderLine(int y) {
        int backdrop = color(cram[regs[7] & 0x0F]);
        for (int x = 0; x < WIDTH; x++) {
            bgIndex[x] = -1;
            bgPriority[x] = 0;
            spriteIndex[x] = -1;
            spritePriority[x] = 0;
        }
        boolean mode4 = (regs[0] & 0x04) != 0 && (regs[1] & 0x40) != 0;
        if (mode4) {
            renderBackground(y);
            renderSprites(y);
        }
        int offset = y * WIDTH;
        for (int x = 0; x < WIDTH; x++) {
            int colour = backdrop;
            int bg = bgIndex[x];
            int sprite = spriteIndex[x];
            boolean bgWins = bg >= 0 && bgPriority[x] != 0;
            if (bgWins) {
                colour = color(cram[bg]);
            } else if (sprite >= 0) {
                colour = color(cram[16 + sprite]);
            } else if (bg >= 0) {
                colour = color(cram[bg]);
            }
            screen[offset + x] = colour;
        }
        if (y == HEIGHT - 1) {
            frameReady = true;
        }
    }

    private void renderBackground(int y) {
        int nameBase = (regs[2] & 0x0E) << 10;
        int hscroll = regs[8];
        int vscroll = regs[9];
        int fineY = (y + vscroll) & 0xFF;
        int paletteShift = (regs[3] & 0x80);
        int columnScrollLock = 0;
        if ((regs[0] & 0x20) != 0) {
            columnScrollLock = 8;
        }
        for (int x = 0; x < WIDTH; x++) {
            int scrolledX = (x + hscroll) & 0xFF;
            if (x < columnScrollLock) {
                scrolledX = x;
            }
            int col = scrolledX >> 3;
            int row = (fineY >> 3) & 0x1F;
            int entryAddress = nameBase + (row * 64) + (col * 2);
            int entry = vram[entryAddress & 0x3FFF] | (vram[(entryAddress + 1) & 0x3FFF] << 8);
            int tile = entry & 0x1FF;
            int fineX = scrolledX & 7;
            if ((entry & 0x0200) != 0) {
                fineX = 7 - fineX;
            }
            int tileY = fineY & 7;
            if ((entry & 0x0400) != 0) {
                tileY = 7 - tileY;
            }
            int tileAddress = (tile << 5) + (tileY << 2);
            int index = 0;
            for (int plane = 0; plane < 4; plane++) {
                int bits = vram[(tileAddress + plane) & 0x3FFF];
                index |= ((bits >> (7 - fineX)) & 1) << plane;
            }
            if (index != 0) {
                int palette = ((entry & 0x0800) != 0 ? 16 : 0) | paletteShift;
                bgIndex[x] = (palette + index) & 0x1F;
                bgPriority[x] = (entry & 0x1000) != 0 ? 1 : 0;
            }
        }
    }

    private void renderSprites(int y) {
        int tableBase = (regs[5] & 0x7E) << 7;
        int height = (regs[1] & 0x02) != 0 ? 16 : 8;
        boolean zoom = (regs[1] & 0x01) != 0;
        int drawHeight = height * (zoom ? 2 : 1);
        int drawn = 0;
        int overflow = 0;
        for (int i = 0; i < 64; i++) {
            int sy = vram[(tableBase + i * 2) & 0x3FFF] + 1;
            if (sy == 0xD0 || sy == 0xD1) {
                break;
            }
            int spriteY = sy & 0xFF;
            if (y < spriteY || y >= spriteY + drawHeight) {
                continue;
            }
            if (drawn >= 8) {
                overflow = 1;
                break;
            }
            int sx = vram[(tableBase + i * 2 + 1) & 0x3FFF] - 8;
            int lineInSprite = y - spriteY;
            if (zoom) {
                lineInSprite >>= 1;
            }
            int tile = vram[(tableBase + 0x80 + i * 2) & 0x3FFF];
            int row = lineInSprite;
            if (height == 16) {
                tile &= 0xFE;
                if (row >= 8) {
                    tile |= 1;
                    row -= 8;
                }
            }
            tile &= 0xFF;
            int tileAddress = (tile << 5) + ((row & 7) << 2);
            drawn++;
            for (int px = 0; px < height * (zoom ? 2 : 1); px++) {
                int screenX = sx + px;
                if (screenX < 0 || screenX >= WIDTH) {
                    continue;
                }
                int fineX = zoom ? px >> 1 : px;
                int index = 0;
                for (int plane = 0; plane < 4; plane++) {
                    int bits = vram[(tileAddress + plane) & 0x3FFF];
                    index |= ((bits >> (7 - fineX)) & 1) << plane;
                }
                if (index == 0) {
                    continue;
                }
                if (spriteIndex[screenX] != -1) {
                    status |= 0x20;      // sprite collision
                }
                spriteIndex[screenX] = index;
            }
        }
        if (overflow != 0) {
            status |= 0x40;
        }
    }
}
