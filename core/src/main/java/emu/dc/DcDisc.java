package emu.dc;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * A Dreamcast disc: the data track of a GD-ROM.
 *
 * <p>Two containers are understood. A raw ISO/ISO9660 data track (one 2048-byte-sector file) is used
 * as-is. A GDI manifest lists the tracks of a dump, so the data track (type 4) is opened from the
 * manifest's own directory and its sectors are unwrapped; 2352-byte sectors are reduced to their
 * 2048-byte payload, using the sector header to pick the Mode 1 (offset 16) or Mode 2 Form 1
 * (offset 24) layout. Audio tracks are ignored because this core has no AICA sound hardware.</p>
 */
public final class DcDisc {

    public static final int SECTOR = 2048;

    private final byte[] track;
    private final int sectorSize;
    private final String name;

    private DcDisc(byte[] track, int sectorSize, String name) {
        this.track = track;
        this.sectorSize = sectorSize;
        this.name = name;
    }

    /** Wraps a raw data track that already uses 2048-byte sectors. */
    public static DcDisc fromIso(byte[] data) {
        return new DcDisc(data, SECTOR, "data track");
    }

    public static DcDisc fromGdi(File gdi) throws IOException {
        if (gdi == null || !gdi.isFile()) {
            throw new IOException("the GDI manifest could not be opened");
        }
        String manifest = new String(readAll(gdi), "ISO-8859-1");
        List<GdiTrack> tracks = parseGdi(manifest, gdi.getParentFile());
        if (tracks.isEmpty()) {
            throw new IOException("this GDI manifest lists no readable tracks");
        }
        // The data track is the one that carries the ISO9660 filesystem.
        GdiTrack data = null;
        for (GdiTrack track : tracks) {
            if (track.type == 4) {
                data = track;   // the last data track is the game partition
            }
        }
        if (data == null) {
            throw new IOException("this GDI has no data track (only audio tracks)");
        }
        return new DcDisc(readAll(data.file), data.sectorSize, data.file.getName());
    }

    public String name() {
        return name;
    }

    public int sectorCount() {
        return track.length / sectorSize;
    }

    /** Returns the 2048-byte payload of one sector, or null when it is outside the track. */
    public byte[] readSector(int lba) {
        if (lba < 0 || lba >= sectorCount()) {
            return null;
        }
        byte[] out = new byte[SECTOR];
        int base = lba * sectorSize;
        if (sectorSize == SECTOR) {
            System.arraycopy(track, base, out, 0, SECTOR);
            return out;
        }
        // 2352-byte raw sector: 12-byte sync, 3-byte address, mode byte, then the payload.
        int mode = track[base + 15] & 0xFF;
        int payload = mode == 2 ? 24 : 16;
        System.arraycopy(track, base + payload, out, 0, SECTOR);
        return out;
    }

    /** The last LBA the disc reports, or 0 when the track is empty. */
    public int lastLba() {
        return Math.max(0, sectorCount() - 1);
    }

    private static final class GdiTrack {
        int type;
        int sectorSize;
        File file;
    }

    private static List<GdiTrack> parseGdi(String manifest, File dir) {
        List<GdiTrack> tracks = new ArrayList<GdiTrack>();
        String[] lines = manifest.split("\r?\n");
        for (int i = 1; i < lines.length; i++) {   // line 0 is the track count
            String line = lines[i].trim();
            if (line.length() == 0) {
                continue;
            }
            String[] fields = line.split("\\s+");
            if (fields.length < 6) {
                continue;
            }
            GdiTrack track = new GdiTrack();
            try {
                track.type = Integer.parseInt(fields[2]);
                track.sectorSize = Integer.parseInt(fields[3]);
            } catch (NumberFormatException e) {
                continue;
            }
            if (track.sectorSize != SECTOR && track.sectorSize != 2352) {
                continue;
            }
            File file = new File(dir, fields[4]);
            if (!file.isFile()) {
                continue;
            }
            track.file = file;
            tracks.add(track);
        }
        return tracks;
    }

    private static byte[] readAll(File file) throws IOException {
        long length = file.length();
        if (length > 1024L * 1024L * 1024L) {
            throw new IOException("disc track is larger than 1 GiB: " + file.getName());
        }
        byte[] out = new byte[(int) length];
        FileInputStream in = new FileInputStream(file);
        try {
            int offset = 0;
            while (offset < out.length) {
                int read = in.read(out, offset, out.length - offset);
                if (read < 0) {
                    throw new IOException("short read from " + file.getName().toLowerCase(Locale.US));
                }
                offset += read;
            }
        } finally {
            in.close();
        }
        return out;
    }
}
