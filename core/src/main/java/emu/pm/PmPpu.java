package emu.pm;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;

/**
 * Pokemon Mini LCD: a 96x64 monochrome matrix driven by a two-register "LCD interface" at
 * {@code 0x20FE} (control) and {@code 0x20FF} (data), the same arrangement as the S1C88's on-chip
 * LCD controller.
 *
 * <p>The controller RAM is organised as 9 pages of 256 byte columns (the panel only uses the first
 * 96 columns of each page, and 8 of the 9 pages). Writing the data register stores one byte at the
 * current column/page and auto-increments the column, or with the segment direction command
 * reversed, stores it at {@code 131 - column}. This is what real games rely on, so it is modelled
 * here rather than exposing a linear bitmap.
 *
 * <p>Control commands implemented (documented S1C88 LCD commands the games actually use):
 * column low/high nibble, start line, contrast latch (accepted and ignored), segment direction,
 * "set all pixels", "invert all pixels", display on/off, page select, row order, read-modify-write
 * begin/end, reset, no-operation. Commands that only affect analog voltages or which the reference
 * emulator marks as capable of damaging real hardware are ignored.
 *
 * <p>Pixel output is 1-bit: the LCD RAM bit drives the dark ("on") colour, everything else the
 * light ("off") colour. There is no grey-scale/decay simulation.
 */
public final class PmPpu {

    public static final int WIDTH = 96;
    public static final int HEIGHT = 64;

    /** ARGB colours used for an unlit and a lit LCD segment. */
    public static final int OFF_COLOR = 0xFF9BBC0F;
    public static final int ON_COLOR = 0xFF0F380F;

    /** Controller RAM: 9 pages of 256 columns. */
    public final byte[] lcdData = new byte[256 * 9];
    public final int[] framebuffer = new int[WIDTH * HEIGHT];

    public int column;
    public int page;
    public int startLine;
    public boolean segmentDir;
    public boolean rowOrder;
    public boolean setAllPix;
    public boolean invAllPix;
    public boolean displayOn;
    public boolean readModifyMode;
    public int rmwColumn;
    public boolean requireDummyRead;
    public boolean setContrast;
    public int contrast = 0x20;

    public PmPpu() {
        reset();
    }

    public void reset() {
        java.util.Arrays.fill(lcdData, (byte) 0);
        column = 0;
        page = 0;
        startLine = 0;
        segmentDir = false;
        rowOrder = false;
        setAllPix = false;
        invAllPix = false;
        displayOn = false;
        readModifyMode = false;
        rmwColumn = 0;
        requireDummyRead = true;
        setContrast = false;
        contrast = 0x20;
        java.util.Arrays.fill(framebuffer, OFF_COLOR);
    }

    public void save(DataOutputStream out) throws IOException {
        out.write(lcdData);
        out.writeInt(column);
        out.writeInt(page);
        out.writeInt(startLine);
        out.writeBoolean(segmentDir);
        out.writeBoolean(rowOrder);
        out.writeBoolean(setAllPix);
        out.writeBoolean(invAllPix);
        out.writeBoolean(displayOn);
        out.writeBoolean(readModifyMode);
        out.writeInt(rmwColumn);
        out.writeBoolean(requireDummyRead);
        out.writeBoolean(setContrast);
        out.writeInt(contrast);
    }

    public void load(DataInputStream in) throws IOException {
        in.readFully(lcdData);
        column = in.readInt();
        page = in.readInt();
        startLine = in.readInt();
        segmentDir = in.readBoolean();
        rowOrder = in.readBoolean();
        setAllPix = in.readBoolean();
        invAllPix = in.readBoolean();
        displayOn = in.readBoolean();
        readModifyMode = in.readBoolean();
        rmwColumn = in.readInt();
        requireDummyRead = in.readBoolean();
        setContrast = in.readBoolean();
        contrast = in.readInt();
    }

    // ------------------------------------------------------------------ register interface

    /** Write to {@code 0x20FE}: a control command. */
    public void writeControl(int value) {
        value &= 0xFF;
        if (setContrast) {
            setContrast = false;
            contrast = value & 0x3F;
            return;
        }
        if (value <= 0x0F) {
            if (!readModifyMode) {
                column = (column & 0xF0) | value;
                requireDummyRead = true;
            }
            return;
        }
        if (value <= 0x1F) {
            if (!readModifyMode) {
                column = (column & 0x0F) | ((value & 0x0F) << 4);
                requireDummyRead = true;
            }
            return;
        }
        if (value >= 0x40 && value <= 0x7F) {
            startLine = value - 0x40;
            return;
        }
        switch (value) {
            case 0x81:
                setContrast = true;
                return;
            case 0xA0:
                segmentDir = false;
                return;
            case 0xA1:
                segmentDir = true;
                return;
            case 0xA4:
                setAllPix = false;
                return;
            case 0xA5:
                setAllPix = true;
                return;
            case 0xA6:
                invAllPix = false;
                return;
            case 0xA7:
                invAllPix = true;
                return;
            case 0xAE:
                displayOn = false;
                return;
            case 0xAF:
                displayOn = true;
                return;
            case 0xB0: case 0xB1: case 0xB2: case 0xB3:
            case 0xB4: case 0xB5: case 0xB6: case 0xB7:
            case 0xB8:
                page = value & 0x0F;
                return;
            case 0xC0: case 0xC1: case 0xC2: case 0xC3:
            case 0xC4: case 0xC5: case 0xC6: case 0xC7:
                rowOrder = false;
                return;
            case 0xC8: case 0xC9: case 0xCA: case 0xCB:
            case 0xCC: case 0xCD: case 0xCE: case 0xCF:
                rowOrder = true;
                return;
            case 0xE0:
                readModifyMode = true;
                rmwColumn = column;
                return;
            case 0xE2:
                column = 0;
                startLine = 0;
                segmentDir = false;
                setAllPix = false;
                invAllPix = false;
                displayOn = false;
                page = 0;
                rowOrder = false;
                readModifyMode = false;
                rmwColumn = 0;
                requireDummyRead = true;
                contrast = 0x20;
                return;
            case 0xE3:
                return;
            case 0xEE:
                readModifyMode = false;
                column = rmwColumn;
                return;
            default:
                // Voltage/contrast commands and "damaging" commands: accepted and ignored.
                return;
        }
    }

    /** Write to {@code 0x20FF}: pixel data, or the new contrast if one was latched. */
    public void writeData(int value) {
        value &= 0xFF;
        if (setContrast) {
            setContrast = false;
            contrast = value & 0x3F;
            return;
        }
        int address = (segmentDir ? 131 - column : column) + (page << 8);
        if (address >= 0 && address < lcdData.length) {
            lcdData[address] = (byte) value;
        }
        column++;
        if (column > 131) {
            column = 131;
        }
        requireDummyRead = true;
    }

    /** Read {@code 0x20FE}: status byte, bit 0x40 always set, 0x20 when the display is on. */
    public int readControl() {
        if (setContrast) {
            setContrast = false;
            contrast = 0x3F;
            return 0;
        }
        return 0x40 | (displayOn ? 0x20 : 0x00);
    }

    /** Read {@code 0x20FF}: the byte at the cursor. The first read after a write returns stale data. */
    public int readData() {
        if (setContrast) {
            setContrast = false;
            contrast = 0x3F;
            return 0;
        }
        if (requireDummyRead) {
            requireDummyRead = false;
            return 0x40;
        }
        int address = (segmentDir ? 131 - column : column) + (page << 8);
        int value = address >= 0 && address < lcdData.length ? lcdData[address] & 0xFF : 0xFF;
        if (page >= 8) {
            value &= 0x01;
        }
        if (!readModifyMode) {
            column++;
            if (column > 131) {
                column = 131;
            }
        }
        return value;
    }

    // ------------------------------------------------------------------ rendering

    /** Converts the controller RAM into the ARGB framebuffer. */
    public void render() {
        for (int y = 0; y < HEIGHT; y++) {
            int sourceY = (y + startLine) & 63;
            if (rowOrder) {
                sourceY = 63 - sourceY;
            }
            int rowBase = (sourceY >> 3) * 256;
            int bit = 1 << (sourceY & 7);
            int out = y * WIDTH;
            for (int x = 0; x < WIDTH; x++) {
                int lit = ((lcdData[rowBase + x] & 0xFF) & bit) != 0 ? 1 : 0;
                if (invAllPix) {
                    lit ^= 1;
                }
                if (setAllPix) {
                    lit = 1;
                }
                if (!displayOn) {
                    lit = 0;
                }
                framebuffer[out + x] = lit != 0 ? ON_COLOR : OFF_COLOR;
            }
        }
    }
}
