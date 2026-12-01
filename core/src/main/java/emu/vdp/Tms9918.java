package emu.vdp;

/**
 * Texas Instruments TMS9918A video display processor: Graphics I, Graphics II, Multicolor and
 * Text modes, 32 sprites with the real 4-per-line limit, collision and fifth-sprite status bits.
 *
 * <p>Used by the SG-1000 and SC-3000. The 16-entry palette is the published TMS9918A table.</p>
 */
public final class Tms9918 {

    public static final int WIDTH = 256;
    public static final int HEIGHT = 192;

    private static final int[] PALETTE = {
            0xFF000000, 0xFF000000, 0xFF21C842, 0xFF5EDC78,
            0xFF5455ED, 0xFF7D76FC, 0xFFD4524D, 0xFF42EBF5,
            0xFFFC5554, 0xFFFF7978, 0xFFD4C154, 0xFFE6CE80,
            0xFF21B03B, 0xFFC95BBA, 0xFFCCCCCC, 0xFFFFFFFF
    };

    public final int[] vram = new int[0x4000];
    public final int[] regs = new int[8];
    public final int[] framebuffer = new int[WIDTH * HEIGHT];

    public int status;
    public boolean frameReady;

    private int address;
    private boolean latch;
    private int latchValue;
    private int readBuffer;

    public Tms9918() {
        reset();
    }

    public void reset() {
        java.util.Arrays.fill(vram, 0);
        java.util.Arrays.fill(regs, 0);
        java.util.Arrays.fill(framebuffer, 0xFF000000);
        status = 0;
        address = 0;
        latch = false;
        latchValue = 0;
        readBuffer = 0;
        frameReady = false;
    }

    // ------------------------------------------------------------------ ports

    public void writeControl(int value) {
        value &= 0xFF;
        if (!latch) {
            latchValue = value;
            latch = true;
            return;
        }
        latch = false;
        int code = (value >> 6) & 3;
        if (code == 2) {
            regs[value & 7] = latchValue;
            return;
        }
        address = ((value & 0x3F) << 8) | latchValue;
        address &= 0x3FFF;
        if (code == 0) {
            readBuffer = vram[address];
        }
    }

    public int readControl() {
        latch = false;
        int result = status;
        status &= ~0x80;
        return result;
    }

    public void writeData(int value) {
        vram[address] = value & 0xFF;
        address = (address + 1) & 0x3FFF;
        latch = false;
    }

    public int readData() {
        latch = false;
        int value = readBuffer;
        readBuffer = vram[address];
        address = (address + 1) & 0x3FFF;
        return value;
    }

    public boolean interruptPending() {
        return (status & 0x80) != 0;
    }

    public void beginFrame() {
        frameReady = false;
        status |= 0x80;
    }

    // ------------------------------------------------------------------ modes

    private boolean textMode() {
        return (regs[1] & 0x10) != 0;
    }

    private boolean graphics2() {
        return (regs[1] & 0x08) != 0;
    }

    private boolean multicolor() {
        return (regs[0] & 0x02) != 0;
    }

    private boolean displayOn() {
        return (regs[1] & 0x40) != 0;
    }

    private int nameBase() {
        return (regs[2] & 0x0F) << 10;
    }

    private int colourBase() {
        return (regs[3] & 0xFF) << 6;
    }

    private int patternBase() {
        return (regs[4] & 0x07) << 11;
    }

    public int backdrop() {
        return PALETTE[regs[7] & 0x0F];
    }

    // ------------------------------------------------------------------ rendering

    public void render() {
        if (!displayOn()) {
            java.util.Arrays.fill(framebuffer, PALETTE[regs[7] & 0x0F]);
            return;
        }
        if (textMode()) {
            renderText();
        } else if (graphics2()) {
            renderGraphics2();
        } else if (multicolor()) {
            renderMulticolor();
        } else {
            renderGraphics1();
        }
        if (!textMode()) {
            renderSprites();
        }
        frameReady = true;
    }

    private void renderText() {
        int base = nameBase();
        int pattern = patternBase();
        int backdrop = PALETTE[regs[7] & 0x0F];
        int foreground = PALETTE[regs[7] & 0x0F];
        for (int y = 0; y < HEIGHT; y++) {
            for (int x = 0; x < WIDTH; x++) {
                int column = x / 6;
                int row = y / 8;
                int colour = backdrop;
                if (column < 40 && row < 24) {
                    int name = vram[(base + row * 40 + column) & 0x3FFF];
                    int bits = vram[(pattern + name * 8 + (y & 7)) & 0x3FFF];
                    if (((bits >> (7 - (x % 6))) & 1) != 0) {
                        colour = foreground;
                    }
                }
                framebuffer[y * WIDTH + x] = colour;
            }
        }
    }

    private void renderGraphics1() {
        int base = nameBase();
        int colours = colourBase();
        int patterns = patternBase();
        int backdrop = PALETTE[regs[7] & 0x0F];
        for (int y = 0; y < HEIGHT; y++) {
            int row = y & 7;
            for (int x = 0; x < WIDTH; x++) {
                int nameIndex = base + (y >> 3) * 32 + (x >> 3);
                int tile = vram[nameIndex & 0x3FFF];
                int bits = vram[(patterns + tile * 8 + row) & 0x3FFF];
                int colourByte = vram[(colours + (tile >> 3) * 8 + row) & 0x3FFF];
                int colourIndex = ((bits >> (7 - (x & 7))) & 1) != 0
                        ? (colourByte >> 4) : (colourByte & 0x0F);
                if (colourIndex == 0) {
                    framebuffer[y * WIDTH + x] = backdrop;
                } else {
                    framebuffer[y * WIDTH + x] = PALETTE[colourIndex & 0x0F];
                }
            }
        }
    }

    private void renderGraphics2() {
        int base = nameBase();
        int colours = colourBase();
        int patterns = patternBase();
        int backdrop = PALETTE[regs[7] & 0x0F];
        for (int y = 0; y < HEIGHT; y++) {
            int row = y & 7;
            int bank = (y >> 3) / 8;
            for (int x = 0; x < WIDTH; x++) {
                int nameIndex = base + (y >> 3) * 32 + (x >> 3);
                int tile = vram[nameIndex & 0x3FFF];
                int offset = bank * 0x800 + tile * 8 + row;
                int bits = vram[(patterns + offset) & 0x3FFF];
                int colourByte = vram[(colours + offset) & 0x3FFF];
                int colourIndex = ((bits >> (7 - (x & 7))) & 1) != 0
                        ? (colourByte >> 4) : (colourByte & 0x0F);
                if (colourIndex == 0) {
                    framebuffer[y * WIDTH + x] = backdrop;
                } else {
                    framebuffer[y * WIDTH + x] = PALETTE[colourIndex & 0x0F];
                }
            }
        }
    }

    private void renderMulticolor() {
        int base = nameBase();
        int colours = colourBase();
        int patterns = patternBase();
        int backdrop = PALETTE[regs[7] & 0x0F];
        for (int y = 0; y < HEIGHT; y++) {
            int blockRow = (y & 7) / 4;
            for (int x = 0; x < WIDTH; x++) {
                int tile = vram[(base + (y >> 3) * 32 + (x >> 3)) & 0x3FFF];
                int bits = vram[(patterns + tile * 8 + blockRow) & 0x3FFF];
                int colourByte = vram[(colours + (tile >> 3) * 8 + blockRow) & 0x3FFF];
                int nibble = (x & 7) < 4 ? (bits >> 4) : (bits & 0x0F);
                int colourIndex = nibble == 0 ? (colourByte & 0x0F)
                        : ((colourByte >> 4) & 0x0F);
                framebuffer[y * WIDTH + x] = colourIndex == 0
                        ? backdrop : PALETTE[colourIndex & 0x0F];
            }
        }
    }

    private void renderSprites() {
        int table = (regs[5] & 0x7F) << 7;
        int patterns = (regs[6] & 0x07) << 11;
        boolean tall = (regs[1] & 0x02) != 0;
        boolean magnified = (regs[1] & 0x01) != 0;
        int height = tall ? 16 : 8;
        int drawnHeight = height * (magnified ? 2 : 1);
        int[] lineCount = new int[HEIGHT];
        boolean[] spritePixels = new boolean[WIDTH * HEIGHT];
        boolean fifth = false;
        int fifthIndex = 0;
        for (int i = 0; i < 32; i++) {
            int y = vram[(table + i * 4) & 0x3FFF];
            if (y == 0xD0) {
                break;
            }
            int top = y + 1;
            int x = vram[(table + i * 4 + 1) & 0x3FFF];
            int pattern = vram[(table + i * 4 + 2) & 0x3FFF];
            int attributes = vram[(table + i * 4 + 3) & 0x3FFF];
            int colourIndex = attributes & 0x0F;
            if (colourIndex == 0) {
                continue;
            }
            int left = x - (((attributes & 0x80) != 0) ? 32 : 0);
            for (int py = 0; py < drawnHeight; py++) {
                int screenY = top + py;
                if (screenY < 0 || screenY >= HEIGHT) {
                    continue;
                }
                if (lineCount[screenY] >= 4) {
                    if (!fifth) {
                        fifth = true;
                        fifthIndex = i;
                    }
                    break;
                }
                lineCount[screenY]++;
                int patternRow = magnified ? py / 2 : py;
                for (int px = 0; px < drawnHeight; px++) {
                    int screenX = left + px;
                    if (screenX < 0 || screenX >= WIDTH) {
                        continue;
                    }
                    int patternColumn = magnified ? px / 2 : px;
                    int address = pattern;
                    if (tall) {
                        address += (patternRow / 8) * 2 + (patternColumn / 8);
                    }
                    int bits = vram[(patterns + address * 8 + (patternRow & 7)) & 0x3FFF];
                    if (((bits >> (7 - (patternColumn & 7))) & 1) != 0) {
                        int offset = screenY * WIDTH + screenX;
                        if (spritePixels[offset]) {
                            status |= 0x20;   // two sprites overlap
                        }
                        spritePixels[offset] = true;
                        framebuffer[offset] = PALETTE[colourIndex & 0x0F];
                    }
                }
            }
        }
        if (fifth) {
            status = (status & 0xE0) | 0x40 | (fifthIndex & 0x1F);
        }
    }
}
