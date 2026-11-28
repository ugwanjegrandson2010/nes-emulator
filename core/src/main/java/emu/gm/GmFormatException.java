package emu.gm;

/** Raised when a GameMaker data file is malformed or uses an unsupported feature. */
public final class GmFormatException extends Exception {

    private static final long serialVersionUID = 1L;

    public GmFormatException(String message) {
        super(message);
    }
}
