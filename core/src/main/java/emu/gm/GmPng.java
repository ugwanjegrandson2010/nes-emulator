package emu.gm;

import java.util.zip.DataFormatException;
import java.util.zip.Inflater;

/**
 * Minimal PNG decoder for GameMaker texture pages.
 *
 * <p>GameMaker: Studio 1.x stores each texture page as a PNG file inside the {@code TXTR} chunk.
 * The pages are non-interlaced, 8 bits per channel, colour type 6 (RGBA) or 2 (RGB). That is
 * everything this decoder supports; anything else is rejected with an {@link GmFormatException}.
 */
final class GmPng {

    /** Decoded RGBA pixels in row-major order, 0xAARRGGBB. */
    static final class Image {
        final int width;
        final int height;
        final int[] pixels;

        Image(int width, int height, int[] pixels) {
            this.width = width;
            this.height = height;
            this.pixels = pixels;
        }
    }

    private GmPng() {
    }

    static Image decode(byte[] data, int offset) throws GmFormatException {
        if (offset < 0 || offset + 8 > data.length
                || (data[offset] & 0xFF) != 0x89 || data[offset + 1] != 'P'
                || data[offset + 2] != 'N' || data[offset + 3] != 'G') {
            throw new GmFormatException("texture page is not a PNG image");
        }
        int pos = offset + 8;
        int width = 0;
        int height = 0;
        int colourType = -1;
        byte[] idat = new byte[0];
        while (pos + 8 <= data.length) {
            int length = readInt(data, pos);
            String type = new String(data, pos + 4, 4, java.nio.charset.StandardCharsets.US_ASCII);
            int body = pos + 8;
            if (length < 0 || body + length + 4 > data.length) {
                throw new GmFormatException("truncated PNG chunk " + type);
            }
            if ("IHDR".equals(type)) {
                width = readInt(data, body);
                height = readInt(data, body + 4);
                int bitDepth = data[body + 8] & 0xFF;
                colourType = data[body + 9] & 0xFF;
                int compression = data[body + 10] & 0xFF;
                int filter = data[body + 11] & 0xFF;
                int interlace = data[body + 12] & 0xFF;
                if (bitDepth != 8 || (colourType != 2 && colourType != 6)
                        || compression != 0 || filter != 0 || interlace != 0) {
                    throw new GmFormatException("unsupported PNG format (depth " + bitDepth
                            + ", colour type " + colourType + ", interlace " + interlace + ")");
                }
            } else if ("IDAT".equals(type)) {
                byte[] merged = new byte[idat.length + length];
                System.arraycopy(idat, 0, merged, 0, idat.length);
                System.arraycopy(data, body, merged, idat.length, length);
                idat = merged;
            } else if ("IEND".equals(type)) {
                break;
            }
            pos = body + length + 4;
        }
        if (width <= 0 || height <= 0 || colourType < 0) {
            throw new GmFormatException("PNG has no valid IHDR chunk");
        }
        int channels = colourType == 6 ? 4 : 3;
        int stride = width * channels;
        byte[] raw = inflate(idat, (stride + 1) * height);
        int[] pixels = new int[width * height];
        byte[] previous = new byte[stride];
        byte[] current = new byte[stride];
        int src = 0;
        for (int y = 0; y < height; y++) {
            int filter = raw[src++] & 0xFF;
            System.arraycopy(raw, src, current, 0, stride);
            src += stride;
            unfilter(filter, current, previous, channels);
            for (int x = 0; x < width; x++) {
                int p = x * channels;
                int r = current[p] & 0xFF;
                int g = current[p + 1] & 0xFF;
                int b = current[p + 2] & 0xFF;
                int a = channels == 4 ? (current[p + 3] & 0xFF) : 0xFF;
                pixels[y * width + x] = (a << 24) | (r << 16) | (g << 8) | b;
            }
            byte[] swap = previous;
            previous = current;
            current = swap;
        }
        return new Image(width, height, pixels);
    }

    private static void unfilter(int filter, byte[] line, byte[] previous, int channels)
            throws GmFormatException {
        switch (filter) {
            case 0:
                break;
            case 1:
                for (int i = channels; i < line.length; i++) {
                    line[i] = (byte) ((line[i] & 0xFF) + (line[i - channels] & 0xFF));
                }
                break;
            case 2:
                for (int i = 0; i < line.length; i++) {
                    line[i] = (byte) ((line[i] & 0xFF) + (previous[i] & 0xFF));
                }
                break;
            case 3:
                for (int i = 0; i < line.length; i++) {
                    int left = i >= channels ? line[i - channels] & 0xFF : 0;
                    line[i] = (byte) ((line[i] & 0xFF) + ((left + (previous[i] & 0xFF)) >>> 1));
                }
                break;
            case 4:
                for (int i = 0; i < line.length; i++) {
                    int left = i >= channels ? line[i - channels] & 0xFF : 0;
                    int up = previous[i] & 0xFF;
                    int upLeft = i >= channels ? previous[i - channels] & 0xFF : 0;
                    line[i] = (byte) ((line[i] & 0xFF) + paeth(left, up, upLeft));
                }
                break;
            default:
                throw new GmFormatException("unknown PNG filter " + filter);
        }
    }

    private static int paeth(int a, int b, int c) {
        int p = a + b - c;
        int pa = Math.abs(p - a);
        int pb = Math.abs(p - b);
        int pc = Math.abs(p - c);
        if (pa <= pb && pa <= pc) {
            return a;
        }
        return pb <= pc ? b : c;
    }

    private static byte[] inflate(byte[] compressed, int expected) throws GmFormatException {
        Inflater inflater = new Inflater();
        inflater.setInput(compressed);
        byte[] out = new byte[expected];
        try {
            int produced = 0;
            while (produced < expected) {
                int n = inflater.inflate(out, produced, expected - produced);
                if (n == 0) {
                    if (inflater.finished() || inflater.needsInput()) {
                        break;
                    }
                }
                produced += n;
            }
            if (produced != expected) {
                throw new GmFormatException("PNG image data is incomplete ("
                        + produced + " of " + expected + " bytes)");
            }
            return out;
        } catch (DataFormatException e) {
            throw new GmFormatException("PNG image data is corrupt: " + e.getMessage());
        } finally {
            inflater.end();
        }
    }

    private static int readInt(byte[] data, int pos) {
        return ((data[pos] & 0xFF) << 24) | ((data[pos + 1] & 0xFF) << 16)
                | ((data[pos + 2] & 0xFF) << 8) | (data[pos + 3] & 0xFF);
    }
}
