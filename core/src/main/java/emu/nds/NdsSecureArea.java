package emu.nds;

import java.io.IOException;
import java.util.Arrays;

/** Nintendo DS cartridge KEY1, using the table from a caller-supplied ARM7 BIOS dump. */
final class NdsSecureArea {
    static final int SIZE = 0x800;
    private static final int BOOT_MARKER = 0xE7FFDEFF;
    private static final int ID_LOW = 0x72636E65;   // "encr" as a little-endian word
    private static final int ID_HIGH = 0x6A624F79;  // "yObj"

    private NdsSecureArea() { }

    static byte[] prepare(byte[] rom, int offset, byte[] bios) throws IOException {
        if (offset < 0x4000 || offset >= 0x8000) {
            return null; // No secure area: direct-boot homebrew or a cartridge without one.
        }
        if (offset + SIZE > rom.length) {
            throw new IOException("truncated Nintendo DS secure area");
        }
        int first = readWord(rom, offset);
        int second = readWord(rom, offset + 4);
        if (first == BOOT_MARKER && second == BOOT_MARKER) {
            return null; // Already decrypted by the dumping tool.
        }
        boolean empty = true;
        for (int i = offset; i < offset + SIZE && empty; i++) {
            empty = rom[i] == 0;
        }
        if (empty) {
            return null; // devkit homebrew can reserve this area without using KEY1.
        }
        byte[] area = Arrays.copyOfRange(rom, offset, offset + SIZE);
        if (first != ID_LOW || second != ID_HIGH) {
            if (bios == null) {
                throw new IOException("encrypted Nintendo DS secure area: supply a 16 KiB ARM7 BIOS dump (bios7.bin)");
            }
            if (bios.length != NdsCore.ARM7_BIOS_SIZE) {
                throw new IOException("Nintendo DS ARM7 BIOS dump must be exactly 16 KiB");
            }
            int gameCode = readWord(rom, 0x0C);
            int[] block = {first, second};
            // GBATEK: level 2 covers the first block, then level 3 covers the whole 2 KiB.
            int[] table = keyTable(bios, gameCode, 2);
            transform(block, 0, table, true);
            table = keyTable(bios, gameCode, 3);
            for (int i = 0; i < SIZE; i += 8) {
                if (i != 0) {
                    block[0] = readWord(area, i);
                    block[1] = readWord(area, i + 4);
                }
                transform(block, 0, table, true);
                if (i == 0 && (block[0] != ID_LOW || block[1] != ID_HIGH)) {
                    throw new IOException("Nintendo DS secure area verification failed: wrong ARM7 BIOS or invalid ROM dump");
                }
                writeWord(area, i, block[0]);
                writeWord(area, i + 4, block[1]);
            }
        }
        writeWord(area, 0, BOOT_MARKER);
        writeWord(area, 4, BOOT_MARKER);
        return area;
    }

    // https://problemkaputt.de/gbatek.htm#dsencryptionbygamecodeidcodekey1
    private static int[] keyTable(byte[] bios, int gameCode, int level) {
        int[] table = new int[0x1048 / 4];
        for (int i = 0; i < table.length; i++) {
            table[i] = readWord(bios, 0x30 + i * 4);
        }
        int[] code = {gameCode, gameCode >>> 1, gameCode << 1};
        applyCode(table, code);
        applyCode(table, code);
        if (level == 3) {
            code[1] <<= 1;
            code[2] >>>= 1;
            applyCode(table, code);
        }
        return table;
    }

    private static void applyCode(int[] table, int[] code) {
        transform(code, 1, table, false);
        transform(code, 0, table, false);
        for (int i = 0; i < 18; i++) {
            table[i] ^= Integer.reverseBytes(code[i & 1]);
        }
        int[] block = new int[2];
        for (int i = 0; i < table.length; i += 2) {
            transform(block, 0, table, false);
            table[i] = block[1];
            table[i + 1] = block[0];
        }
    }

    private static void transform(int[] block, int offset, int[] table, boolean decrypt) {
        int y = block[offset];
        int x = block[offset + 1];
        for (int i = 0; i < 16; i++) {
            int z = x ^ table[decrypt ? 17 - i : i];
            int f = table[18 + (z >>> 24)] + table[274 + ((z >>> 16) & 0xFF)];
            f = (f ^ table[530 + ((z >>> 8) & 0xFF)]) + table[786 + (z & 0xFF)];
            x = y ^ f;
            y = z;
        }
        block[offset] = x ^ table[decrypt ? 1 : 16];
        block[offset + 1] = y ^ table[decrypt ? 0 : 17];
    }

    private static int readWord(byte[] bytes, int offset) {
        return (bytes[offset] & 0xFF) | ((bytes[offset + 1] & 0xFF) << 8)
                | ((bytes[offset + 2] & 0xFF) << 16) | (bytes[offset + 3] << 24);
    }

    private static void writeWord(byte[] bytes, int offset, int word) {
        for (int i = 0; i < 4; i++) {
            bytes[offset + i] = (byte) (word >>> (i * 8));
        }
    }
}
