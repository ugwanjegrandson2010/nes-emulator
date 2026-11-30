package emu.dc;

/**
 * A minimal Dreamcast video output: the picture is the linear RGB565 framebuffer the SH-4 writes
 * into VRAM, converted to the host's ARGB rows.
 *
 * <p>This is <em>not</em> the PowerVR2. There is no tile accelerator, no display list, no polygon
 * rasteriser and no CLX/SPG timing; a program only gets a picture if it writes pixels here itself.
 * That is documented output for a bring-up core, not a claim of game compatibility.</p>
 */
public final class DcPpu {

    public static final int WIDTH = 640;
    public static final int HEIGHT = 480;

    private final int[] framebuffer = new int[WIDTH * HEIGHT];

    public DcPpu() {
        clear();
    }

    public int[] framebuffer() {
        return framebuffer;
    }

    public void clear() {
        for (int i = 0; i < framebuffer.length; i++) {
            framebuffer[i] = 0xFF000000;
        }
    }

    /** Converts the RGB565 VRAM window into ARGB pixels. */
    public void render(byte[] vram) {
        for (int i = 0, p = 0; i < framebuffer.length; i++, p += 2) {
            int lo = vram[p] & 0xFF;
            int hi = vram[p + 1] & 0xFF;
            int rgb = lo | (hi << 8);
            int r = (rgb >>> 11) & 0x1F;
            int g = (rgb >>> 5) & 0x3F;
            int b = rgb & 0x1F;
            framebuffer[i] = 0xFF000000
                    | ((r << 3 | r >>> 2) << 16)
                    | ((g << 2 | g >>> 4) << 8)
                    | (b << 3 | b >>> 2);
        }
    }
}
