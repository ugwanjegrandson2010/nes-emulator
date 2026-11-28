package emu.vb;

import java.util.Arrays;

/**
 * Virtual Boy picture engine (VIP) renderer.
 *
 * <p>What is drawn, using the documented data layouts shared by MAME's {@code vboy.cpp} and
 * Mednafen's {@code vip_draw.inc}:
 *
 * <ul>
 *   <li><b>World list</b> at DRAM offset 0x1D800: 32 entries of 16 halfwords. The bits used are
 *       15 LON, 14 RON, 13-12 BGM type (0 normal, 1 H-bias, 2 affine, 3 OBJ), 11-10 SCX page
 *       count, 9-8 SCY page count, 7 OVR, 6 END, 3-0 BGMAP base; followed by GX, GP, GY, MX, MP,
 *       MY, W, H, PARAM_BASE and OVR_CHAR. Worlds are processed from index 31 downwards until the
 *       END bit is seen, so the lowest numbered world ends up in front (MAME's approximation of
 *       the column-ordered hardware draw order).</li>
 *   <li><b>Character maps</b> in DRAM at PARAM_BASE_BGMAP*0x1000 words: each word holds the
 *       2-bit palette select in bits 15-14 and the character code in bits 13-0. Each map page is
 *       64x64 tiles; tiles larger than one page step through neighbouring pages as on hardware.</li>
 *   <li><b>Characters</b> in VIP character RAM (0x00006000-0x00007FFF and SAR mirrors): each
 *       8x8 tile is 8 halfwords, two bits per pixel, pixel 0 leftmost in the low bits.</li>
 *   <li><b>Palettes</b>: GPLT0-3 for backgrounds, JPLT0-3 for objects; each palette word holds
 *       four 2-bit colour indices selected by the 2-bit pixel value (pixel 0 = transparent).</li>
 *   <li><b>Objects</b> at DRAM offset 0x1E000 (1024 entries of four halfwords: JX, JON/JP, JY,
 *       JPLT/CHAR), selected by the SPT0-3 pointers from the current world.</li>
 * </ul>
 *
 * <p>The four 2-bit colour indices become four shades of red ({@link #shade(int)}); brightness
 * registers BRTA/BRTB/BRTC/REST, the OVR overdraw character, H-bias column effects and the
 * right-eye parallax are not modelled, so both eyes are rendered identically (mono). Only the LON
 * bit is honoured. <b>Affine mode (BGM type 2) is not emulated</b> - affine worlds draw nothing.
 *
 * <p>The VIP's own display framebuffers (written by the real pixel processor) are not emulated;
 * this renderer samples VRAM and the world list directly for every frame, which is what matters
 * for output, but guest code that reads back the framebuffer sees only what it wrote itself.
 */
public final class VbPpu {

    public static final int WIDTH = 384;
    public static final int HEIGHT = 224;

    /** The four shades of red a Virtual Boy LED can produce, brightest last. */
    private static final int[] SHADES = {
            0xFF000000, 0xFF5A0000, 0xFFAA0000, 0xFFFF2020
    };

    private final int[] framebuffer = new int[WIDTH * HEIGHT];

    public VbPpu() {
        Arrays.fill(framebuffer, SHADES[0]);
    }

    /** ARGB colour of one of the four LED shades, 0 = off, 3 = brightest. */
    public static int shade(int index) {
        return SHADES[index & 3];
    }

    public int[] framebuffer() {
        return framebuffer;
    }

    /** Draws one frame from the machine's WRAM-independent VRAM state. */
    public void render(VbMachine machine) {
        int background = SHADES[machine.vipRegister(VbMachine.VIP_BKCOL) & 3];
        Arrays.fill(framebuffer, background);
        if (!machine.displayEnabled()) {
            return;    // DPCTRL display enable (bit 1) is clear: the LED stays dark
        }
        int objectList = 3;
        for (int world = 31; world >= 0; world--) {
            int base = VbMachine.WORLD_LIST + world * 0x20;
            int def = machine.dram16(base);
            if ((def & 0x0040) != 0) {
                break;                        // END marker: no further worlds
            }
            if ((def & 0x8000) == 0) {
                continue;                     // LON clear: world is not shown on this eye
            }
            int mode = (def >>> 12) & 3;
            if (mode == 3) {
                drawObjects(machine, objectList);
                objectList--;
            } else if (mode == 2) {
                // Affine/3D world: documented as not emulated.
            } else {
                drawBackground(machine, def, base, mode == 1);
            }
        }
    }

    private void drawBackground(VbMachine machine, int def, int base, boolean hbias) {
        int gx = machine.dram16s(base + 2);
        int gy = machine.dram16s(base + 6);
        int mx = machine.dram16s(base + 8);
        int my = machine.dram16s(base + 12);
        int wEnd = machine.dram16(base + 14) & 0xFFFF;
        int hEnd = machine.dram16(base + 16) & 0xFFFF;
        int paramBase = machine.dram16(base + 18) & 0xFFF0;
        int scxPages = (def >>> 10) & 3;
        int scyPages = (def >>> 8) & 3;
        int mapNumber = def & 0x0F;
        int xMask = (64 << scxPages) * 8 - 1;
        int yMask = (64 << scyPages) * 8 - 1;
        int stepyScale = scxPages + 1;

        for (int y = 0; y <= hEnd; y++) {
            int dy = y + gy;
            if (dy < 0 || dy >= HEIGHT) {
                continue;
            }
            int sy = y + my;
            int rowShift = 0;
            if (hbias) {
                // Per-row horizontal offset from the parameter table (left eye entry).
                rowShift = machine.dram16s((paramBase + y * 2) * 2);
            }
            for (int x = 0; x <= wEnd; x++) {
                int dx = x + gx;
                if (dx < 0 || dx >= WIDTH) {
                    continue;
                }
                int sx = x + mx + rowShift;
                int px = sx & xMask;
                int py = sy & yMask;
                int tileX = px >>> 3;
                int tileY = py >>> 3;
                int stepx = (tileX >>> 6) & 7;
                int stepy = ((tileY >>> 6) & 7) * stepyScale;
                int mapWord = (tileX & 0x3F) + 64 * (tileY & 0x3F)
                        + (mapNumber + stepx + stepy) * 0x1000;
                int entry = machine.dram16((mapWord * 2) & VbMachine.DRAM_MASK);
                int palette = machine.vipRegister(VbMachine.VIP_GPLT + ((entry >>> 14) & 3));
                int pixel = characterPixel(machine, entry & 0x3FFF, px, py);
                if (pixel != 0) {
                    framebuffer[dy * WIDTH + dx] = SHADES[(palette >>> (pixel * 2)) & 3];
                }
            }
        }
    }

    private void drawObjects(VbMachine machine, int list) {
        if (list < 0 || list > 3) {
            return;
        }
        int start = machine.vipRegister(VbMachine.VIP_SPT + list) & 0x3FF;
        int end = list == 0 ? 0x3FF : machine.vipRegister(VbMachine.VIP_SPT + list - 1) & 0x3FF;
        int index = start;
        for (int guard = 0; guard < 1024; guard++) {
            int entry = VbMachine.OBJECT_LIST + index * 8;
            int jx = machine.dram16s(entry);
            int jpWord = machine.dram16(entry + 2);
            int jp = jpWord & 0x3FFF;
            boolean lon = (jpWord & 0x8000) != 0;
            int jy = machine.dram16(entry + 4) & 0x01FF;
            int attributes = machine.dram16(entry + 6);
            if (lon) {
                int palette = machine.vipRegister(VbMachine.VIP_JPLT + ((attributes >>> 14) & 3));
                putObject(machine, (jx - jp) & 0x01FF, jy, attributes & 0x3FFF, palette);
            }
            if (index == end) {
                break;
            }
            index = (index - 1) & 0x3FF;
        }
    }

    private void putObject(VbMachine machine, int x0, int y0, int code, int palette) {
        for (int yi = 0; yi < 8; yi++) {
            int dy = y0 + yi;
            if (dy < 0 || dy >= HEIGHT) {
                continue;
            }
            int row = machine.chr16((code * 8 + yi) * 2);
            for (int xi = 0; xi < 8; xi++) {
                int dx = x0 + xi;
                if (dx < 0 || dx >= WIDTH) {
                    continue;
                }
                int pixel = (row >>> (xi * 2)) & 3;
                if (pixel != 0) {
                    framebuffer[dy * WIDTH + dx] = SHADES[(palette >>> (pixel * 2)) & 3];
                }
            }
        }
    }

    private int characterPixel(VbMachine machine, int code, int x, int y) {
        int row = machine.chr16((code * 8 + (y & 7)) * 2);
        return (row >>> ((x & 7) * 2)) & 3;
    }
}
