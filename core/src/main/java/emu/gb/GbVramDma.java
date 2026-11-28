package emu.gb;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;

/** General-purpose and per-HBlank VRAM transfers on Game Boy Color. */
final class GbVramDma {
    private static final int BLOCK_SIZE = 16;
    private static final int DOTS_PER_BLOCK = 32;

    private int source;
    private int destination;
    private int remaining;
    private int stallDots;
    private boolean hblankActive;

    void reset() {
        source = destination = remaining = stallDots = 0;
        hblankActive = false;
    }

    int status() {
        return remaining == 0 ? 0xFF : (remaining - 1) | (hblankActive ? 0 : 0x80);
    }

    // https://gbdev.io/pandocs/VDMA.html
    void write(GbMachine machine, int address, int value) {
        switch (address) {
            case 0xFF51: source = (value << 8) | (source & 0xF0); break;
            case 0xFF52: source = (source & 0xFF00) | (value & 0xF0); break;
            case 0xFF53: destination = ((value & 0x1F) << 8) | (destination & 0xF0); break;
            case 0xFF54: destination = (destination & 0x1F00) | (value & 0xF0); break;
            case 0xFF55:
                if (hblankActive) {
                    if ((value & 0x80) == 0) hblankActive = false;
                    return;
                }
                remaining = (value & 0x7F) + 1;
                hblankActive = (value & 0x80) != 0 && machine.ppu.isLcdOn();
                if (!hblankActive) {
                    while (remaining > 0) copyBlock(machine);
                }
                break;
            default: break;
        }
    }

    void onHblank(GbMachine machine) {
        if (hblankActive && !machine.cpu.halted) copyBlock(machine);
    }

    int takeStallDots() {
        int dots = stallDots;
        stallDots = 0;
        return dots;
    }

    private void copyBlock(GbMachine machine) {
        for (int i = 0; i < BLOCK_SIZE; i++) {
            int address = source + i;
            int value = address < 0x8000 || (address >= 0xA000 && address < 0xE000)
                    ? machine.read(address) : 0xFF;
            machine.ppu.writeVram(destination + i, value);
        }
        stallDots += DOTS_PER_BLOCK;
        source = (source + BLOCK_SIZE) & 0xFFFF;
        destination += BLOCK_SIZE;
        if (--remaining == 0 || destination == 0x2000) {
            destination &= 0x1FFF;
            remaining = 0;
            hblankActive = false;
        }
    }

    void saveState(DataOutputStream out) throws IOException {
        out.writeShort(source);
        out.writeShort(destination);
        out.writeByte(remaining);
        out.writeInt(stallDots);
        out.writeBoolean(hblankActive);
    }

    void loadState(DataInputStream in) throws IOException {
        source = in.readUnsignedShort() & 0xFFF0;
        destination = in.readUnsignedShort() & 0x1FF0;
        remaining = in.readUnsignedByte();
        stallDots = in.readInt();
        hblankActive = in.readBoolean();
        if (remaining > 128 || stallDots < 0 || stallDots > 128 * DOTS_PER_BLOCK
                || (hblankActive && remaining == 0)) {
            throw new IOException("invalid Game Boy Color DMA state");
        }
    }
}
