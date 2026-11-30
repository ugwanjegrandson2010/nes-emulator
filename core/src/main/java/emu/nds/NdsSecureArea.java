package emu.nds;

import java.io.IOException;
import java.util.Arrays;

/**
 * Nintendo DS cartridge KEY1: decodes the encrypted secure area retail cartridges start their ARM9
 * binary with.
 *
 * <p>The key table normally comes from a caller-supplied ARM7 BIOS dump, but the table is published
 * data, so {@link NdsKeyTables} carries an identical copy. That means a retail image opens with no
 * BIOS at all; a supplied BIOS is still preferred, and if it does not decode the area the built-in
 * table is tried before the image is rejected. A wrong BIOS can never cause garbage to boot.
 */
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
            int gameCode = readWord(rom, 0x0C);
            area = decryptWithBestTable(area, gameCode, bios);
        }
        writeWord(area, 0, BOOT_MARKER);
        writeWord(area, 4, BOOT_MARKER);
        return area;
    }

    /**
     * Tries the supplied BIOS first (when present), then the published table, and returns the first
     * decode that verifies. Throws rather than returning a half-decoded area.
     */
    private static byte[] decryptWithBestTable(byte[] area, int gameCode, byte[] bios)
            throws IOException {
        if (bios != null) {
            if (bios.length != NdsCore.ARM7_BIOS_SIZE) {
                throw new IOException("Nintendo DS ARM7 BIOS dump must be exactly 16 KiB");
            }
            byte[] attempt = area.clone();
            if (decrypt(attempt, gameCode, tableBytesFromBios(bios))) {
                return attempt;
            }
        }
        byte[] attempt = area.clone();
        if (decrypt(attempt, gameCode, NdsKeyTables.keyTableBytes())) {
            return attempt;
        }
        // A supplied BIOS that failed is worth calling out, since it is the likely cause.
        if (bios != null) {
            throw new IOException("Nintendo DS secure area verification failed: the ARM7 BIOS dump "
                    + "does not match this image (or the dump is corrupt)");
        }
        throw new IOException("Nintendo DS secure area verification failed: the image is corrupt "
                + "or not a retail cartridge dump");
    }

    /** Copies the 0x1048-byte key table a real ARM7 BIOS keeps at 0x0030. */
    private static byte[] tableBytesFromBios(byte[] bios) {
        return Arrays.copyOfRange(bios, 0x30, 0x30 + 0x1048);
    }

    /** Decrypts the whole area in place; returns false unless it decodes to "encryObj". */
    private static boolean decrypt(byte[] area, int gameCode, byte[] tableBytes) {
        int[] block = {readWord(area, 0), readWord(area, 4)};
        // GBATEK: the first block is decoded with the level-2 table, then with the level-3 one.
        transform(block, 0, keyTable(tableBytes, gameCode, 2), true);
        int[] table = keyTable(tableBytes, gameCode, 3);
        transform(block, 0, table, true);
        if (block[0] != ID_LOW || block[1] != ID_HIGH) {
            return false;
        }
        writeWord(area, 0, block[0]);
        writeWord(area, 4, block[1]);
        for (int i = 8; i < SIZE; i += 8) {
            block[0] = readWord(area, i);
            block[1] = readWord(area, i + 4);
            transform(block, 0, table, true);
            writeWord(area, i, block[0]);
            writeWord(area, i + 4, block[1]);
        }
        return true;
    }

    // https://problemkaputt.de/gbatek.htm#dsencryptionbygamecodeidcodekey1
    private static int[] keyTable(byte[] tableBytes, int gameCode, int level) {
        int[] table = new int[0x1048 / 4];
        for (int i = 0; i < table.length; i++) {
            table[i] = readWord(tableBytes, i * 4);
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
                | ((bytes[offset + 2] & 0xFF) << 16) | ((bytes[offset + 3] & 0xFF) << 24);
    }

    private static void writeWord(byte[] bytes, int offset, int word) {
        for (int i = 0; i < 4; i++) {
            bytes[offset + i] = (byte) (word >>> (i * 8));
        }
    }
}
