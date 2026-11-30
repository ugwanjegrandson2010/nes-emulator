package emu;

/**
 * The contract every emulation core in the app implements. A hub (the UI) only ever talks to
 * this interface, so adding another system means adding one implementation and registering it.
 */
public interface EmulatorCore {

    /** Human readable core name, e.g. "NES / Famicom". */
    String name();

    /** Lower-case file extensions this core can load, e.g. {"nes"}. */
    String[] extensions();

    /** Loads a ROM image. Implementations must return the core to a running state. */
    void loadRom(byte[] rom) throws java.io.IOException;

    /**
     * Loads a ROM from a file. Cores whose media is split across several files (a GDI disc and its
     * track files) override this so they can read the companions; everyone else gets the bytes.
     */
    default void loadRom(java.io.File file) throws java.io.IOException {
        loadRom(readFile(file));
    }

    /** Reads a whole file into memory. Uses streams so it stays usable on Android API 21. */
    static byte[] readFile(java.io.File file) throws java.io.IOException {
        if (file == null) {
            throw new java.io.IOException("no file");
        }
        java.io.FileInputStream in = new java.io.FileInputStream(file);
        try {
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream(
                    (int) Math.min(file.length(), 32L * 1024L * 1024L));
            byte[] buffer = new byte[64 * 1024];
            int read;
            while ((read = in.read(buffer)) > 0) {
                out.write(buffer, 0, read);
            }
            return out.toByteArray();
        } finally {
            in.close();
        }
    }

    void reset();

    /** Runs exactly one video frame. */
    void stepFrame();

    int width();

    int height();

    /** Display aspect ratio (width / height) the host should letterbox to. */
    default float aspectRatio() {
        return width() / (float) height();
    }

    /** ARGB pixels, width * height, refreshed by {@link #stepFrame()}. */
    int[] framebuffer();

    int sampleRate();

    /** Drains interleaved mono audio samples; returns the number of samples written. */
    int readAudio(short[] out, int offset, int max);

    /** Controller state, bitmask of the BUTTON_* constants of the concrete core. */
    void setButtons(int port, int mask);

    byte[] saveState();

    void loadState(byte[] state) throws java.io.IOException;
}
