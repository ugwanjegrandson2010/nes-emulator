package emu.dc;

/**
 * The Dreamcast address map the bring-up core implements: 16 MiB of main RAM, a linear framebuffer
 * window in VRAM, and an empty BIOS region.
 *
 * <p>Physical addresses are the low 29 bits, so the SH-4's P1/P2/P3 mirrors (for example
 * {@code 0x8C010000} to RAM at {@code 0x0C010000}) resolve without extra mapping.</p>
 */
public final class DcBus {

    public static final int RAM_SIZE = 16 * 1024 * 1024;
    public static final int RAM_BASE = 0x0C000000;
    public static final int RAM_MASK = RAM_SIZE - 1;

    public static final int VRAM_BASE = 0x04000000;
    public static final int VRAM_SIZE = DcPpu.WIDTH * DcPpu.HEIGHT * 2;

    private final byte[] ram = new byte[RAM_SIZE];
    private final byte[] vram = new byte[VRAM_SIZE];

    /** Strips the SH-4 cache/segment bits, leaving a physical address. */
    public static int physical(int address) {
        return address & 0x1FFFFFFF;
    }

    public byte[] ram() {
        return ram;
    }

    public byte[] vram() {
        return vram;
    }

    public int read8(int address) {
        int a = physical(address);
        if (a >= RAM_BASE) {
            return ram[(a - RAM_BASE) & RAM_MASK] & 0xFF;
        }
        if (a >= VRAM_BASE && a < VRAM_BASE + VRAM_SIZE) {
            return vram[a - VRAM_BASE] & 0xFF;
        }
        return 0;   // BIOS and unimplemented devices read as zero
    }

    public int read16(int address) {
        return read8(address) | (read8(address + 1) << 8);
    }

    public int read32(int address) {
        return read8(address) | (read8(address + 1) << 8)
                | (read8(address + 2) << 16) | (read8(address + 3) << 24);
    }

    /** Reads a 16-bit word and sign-extends it, as SH-4 {@code mov.w} does. */
    public int readSigned16(int address) {
        return (short) read16(address);
    }

    public void write8(int address, int value) {
        int a = physical(address);
        if (a >= RAM_BASE) {
            ram[(a - RAM_BASE) & RAM_MASK] = (byte) value;
            return;
        }
        if (a >= VRAM_BASE && a < VRAM_BASE + VRAM_SIZE) {
            vram[a - VRAM_BASE] = (byte) value;
        }
    }

    public void write16(int address, int value) {
        write8(address, value & 0xFF);
        write8(address + 1, (value >>> 8) & 0xFF);
    }

    public void write32(int address, int value) {
        write8(address, value & 0xFF);
        write8(address + 1, (value >>> 8) & 0xFF);
        write8(address + 2, (value >>> 16) & 0xFF);
        write8(address + 3, (value >>> 24) & 0xFF);
    }

    /** Copies a loaded image into main RAM. Addresses are physical (no segment bits). */
    public void load(int address, byte[] data, int offset, int length) {
        int a = physical(address);
        if (a < RAM_BASE) {
            throw new IllegalArgumentException("image load address is not main RAM: 0x"
                    + Integer.toHexString(address));
        }
        int base = (a - RAM_BASE) & RAM_MASK;
        int count = Math.min(length, RAM_SIZE - base);
        System.arraycopy(data, offset, ram, base, count);
    }
}
