package emu.dc;

import java.util.Locale;

/**
 * A small ISO9660 reader: enough to find and read a named file from a Dreamcast data track.
 *
 * <p>It reads the primary volume descriptor at LBA 16, then walks the directory tree comparing names
 * case-insensitively and ignoring the {@code ;1} version suffix that ISO9660 appends. Rock Ridge and
 * Joliet names are not needed for {@code 1ST_READ.BIN}, which is always plain ISO9660.</p>
 */
public final class DcIso9660 {

    private static final int PVD_LBA = 16;
    private static final int MAX_DEPTH = 8;

    private final DcDisc disc;

    public DcIso9660(DcDisc disc) {
        this.disc = disc;
    }

    /** True when the disc carries an ISO9660 primary volume descriptor. */
    public boolean isValid() {
        byte[] pvd = disc.readSector(PVD_LBA);
        return pvd != null && pvd[0] == 1 && pvd[1] == 'C' && pvd[2] == 'D'
                && pvd[3] == '0' && pvd[4] == '0' && pvd[5] == '1';
    }

    /** Finds a file anywhere in the tree, or returns null when it is not on the disc. */
    public byte[] readFile(String name) {
        byte[] pvd = disc.readSector(PVD_LBA);
        if (pvd == null || !isValid()) {
            return null;
        }
        int rootLba = readLe32(pvd, 156 + 2);
        int rootLength = readLe32(pvd, 156 + 10);
        String wanted = normalise(name);
        DirectoryRecord found = find(rootLba, rootLength, wanted, 0);
        if (found == null) {
            return null;
        }
        byte[] out = new byte[found.length];
        int sector = found.lba;
        int offset = 0;
        while (offset < out.length) {
            byte[] data = disc.readSector(sector++);
            if (data == null) {
                break;
            }
            int count = Math.min(DcDisc.SECTOR, out.length - offset);
            System.arraycopy(data, 0, out, offset, count);
            offset += count;
        }
        return out;
    }

    private DirectoryRecord find(int dirLba, int dirLength, String wanted, int depth) {
        if (depth > MAX_DEPTH) {
            return null;
        }
        int sectors = (dirLength + DcDisc.SECTOR - 1) / DcDisc.SECTOR;
        for (int s = 0; s < sectors; s++) {
            byte[] data = disc.readSector(dirLba + s);
            if (data == null) {
                return null;
            }
            int offset = 0;
            while (offset + 33 < DcDisc.SECTOR) {
                int length = data[offset] & 0xFF;
                if (length == 0) {
                    break;   // records never span a sector
                }
                int nameLength = data[offset + 32] & 0xFF;
                if (offset + 33 + nameLength > DcDisc.SECTOR) {
                    break;
                }
                String entry = new String(data, offset + 33, nameLength).toUpperCase(Locale.US);
                int entryLba = readLe32(data, offset + 2);
                int entryLength = readLe32(data, offset + 10);
                boolean isDirectory = (data[offset + 25] & 0x02) != 0;
                String clean = normalise(entry);
                if (wanted.equals(clean) && !isDirectory) {
                    DirectoryRecord record = new DirectoryRecord();
                    record.lba = entryLba;
                    record.length = entryLength;
                    return record;
                }
                if (isDirectory && !".".equals(clean) && !"..".equals(clean)) {
                    DirectoryRecord nested = find(entryLba, entryLength, wanted, depth + 1);
                    if (nested != null) {
                        return nested;
                    }
                }
                offset += length;
            }
        }
        return null;
    }

    private static String normalise(String name) {
        String upper = name.toUpperCase(Locale.US);
        int semicolon = upper.indexOf(';');
        if (semicolon >= 0) {
            upper = upper.substring(0, semicolon);
        }
        return upper.trim();
    }

    private static int readLe32(byte[] data, int offset) {
        return (data[offset] & 0xFF) | ((data[offset + 1] & 0xFF) << 8)
                | ((data[offset + 2] & 0xFF) << 16) | ((data[offset + 3] & 0xFF) << 24);
    }

    private static final class DirectoryRecord {
        int lba;
        int length;
    }
}
