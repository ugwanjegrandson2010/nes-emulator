package emu.nds;

import java.io.IOException;

/** An NDS cartridge header and its ARM9 and ARM7 boot images. */
public final class NdsCartridge {

    public static final int HEADER_SIZE = 0x200;

    public final byte[] rom;
    private final byte[] secureArea;
    public final String title;
    public final String gameCode;
    public final String makerCode;

    public final int arm9RomOffset;
    public final int arm9Entry;
    public final int arm9RamAddress;
    public final int arm9Size;
    public final int arm7RomOffset;
    public final int arm7Entry;
    public final int arm7RamAddress;
    public final int arm7Size;
    public final int bannerOffset;

    private NdsCartridge(byte[] rom, byte[] arm7Bios) throws IOException {
        this.rom = rom;
        this.title = ascii(rom, 0x00, 12).trim();
        this.gameCode = ascii(rom, 0x0C, 4);
        this.makerCode = ascii(rom, 0x10, 2);
        this.arm9RomOffset = read32(rom, 0x20);
        this.arm9Entry = read32(rom, 0x24);
        this.arm9RamAddress = read32(rom, 0x28);
        this.arm9Size = read32(rom, 0x2C);
        this.arm7RomOffset = read32(rom, 0x30);
        this.arm7Entry = read32(rom, 0x34);
        this.arm7RamAddress = read32(rom, 0x38);
        this.arm7Size = read32(rom, 0x3C);
        this.bannerOffset = read32(rom, 0x68);
        String error = validate();
        if (error != null) {
            throw new IOException(error);
        }
        this.secureArea = NdsSecureArea.prepare(rom, arm9RomOffset, arm7Bios);
    }

    public static NdsCartridge load(byte[] data) throws IOException {
        return load(data, null);
    }

    public static NdsCartridge load(byte[] data, byte[] arm7Bios) throws IOException {
        if (data == null || data.length < HEADER_SIZE) {
            throw new IOException("not a DS ROM: image is shorter than the 512 byte header");
        }
        return new NdsCartridge(data, arm7Bios);
    }

    private String validate() {
        if (arm9Size <= 0 || arm9RomOffset < HEADER_SIZE) {
            return "not a DS ROM: the ARM9 program image is missing from the header";
        }
        if ((long) arm9RomOffset + arm9Size > rom.length) {
            return "corrupt DS ROM: the ARM9 image runs past the end of the file";
        }
        if (arm7Size < 0 || (arm7Size > 0 && (arm7RomOffset < HEADER_SIZE
                || (long) arm7RomOffset + arm7Size > rom.length))) {
            return "corrupt DS ROM: invalid ARM7 image bounds";
        }
        return null;
    }

    public byte[] arm9Image() {
        byte[] image = slice(arm9RomOffset, arm9Size);
        if (secureArea != null) {
            System.arraycopy(secureArea, 0, image, 0, Math.min(image.length, secureArea.length));
        }
        return image;
    }

    public byte[] arm7Image() {
        return arm7Size <= 0 ? new byte[0] : slice(arm7RomOffset, arm7Size);
    }

    private byte[] slice(int offset, int size) {
        if (offset < 0 || offset >= rom.length) {
            return new byte[0];
        }
        int length = Math.min(size, rom.length - offset);
        byte[] out = new byte[length];
        System.arraycopy(rom, offset, out, 0, length);
        return out;
    }

    public int read8(int address) {
        int offset = address - 0x08000000;
        if (offset < 0 || offset >= rom.length) {
            // cartridge ROM mirrors every 32 MiB
            if (rom.length == 0) {
                return 0xFF;
            }
            offset %= rom.length;
        }
        return rom[offset] & 0xFF;
    }

    public String summary() {
        return title + " [" + gameCode + "] by " + makerCode + "  ·  ARM9 entry "
                + String.format("0x%08X", arm9Entry) + "  ·  " + (rom.length / 1024) + " KiB";
    }

    private static int read32(byte[] data, int offset) {
        return (data[offset] & 0xFF)
                | ((data[offset + 1] & 0xFF) << 8)
                | ((data[offset + 2] & 0xFF) << 16)
                | ((data[offset + 3] & 0xFF) << 24);
    }

    private static String ascii(byte[] data, int offset, int length) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < length; i++) {
            int value = data[offset + i] & 0xFF;
            if (value == 0) {
                continue;
            }
            sb.append(value >= 0x20 && value < 0x7F ? (char) value : '.');
        }
        return sb.toString();
    }
}
