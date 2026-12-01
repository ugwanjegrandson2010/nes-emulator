package emu.sms;

import emu.z80.Z80;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;

/**
 * Master System / Game Gear machine: Z80, mode-4 VDP, PSG, 8 KiB work RAM and the Sega bank
 * mapper. Runs 262 lines of 228 CPU cycles per frame.
 */
public final class SmsMachine implements Z80.Bus {

    public static final int CYCLES_PER_LINE = 228;
    public static final int LINES_PER_FRAME = 262;
    public static final int SAMPLES_PER_FRAME = 735;

    public final boolean gameGear;
    public final SmsVdp vdp;
    public final SmsPsg psg;
    public final Z80 cpu;

    private final int[] rom;
    private final int[] ram = new int[0x2000];
    private final int[] cartRam = new int[0x8000];
    private final int[] banks = {0, 1, 2, 0};
    private boolean cartRamEnabled;
    private int buttons;

    public SmsMachine(byte[] image, boolean gameGear) {
        this.gameGear = gameGear;
        rom = new int[image.length];
        for (int i = 0; i < image.length; i++) {
            rom[i] = image[i] & 0xFF;
        }
        vdp = new SmsVdp(gameGear);
        psg = new SmsPsg();
        cpu = new Z80(this);
        reset();
    }

    public void reset() {
        java.util.Arrays.fill(ram, 0);
        java.util.Arrays.fill(cartRam, 0);
        banks[0] = 0;
        banks[1] = 1;
        banks[2] = 2;
        banks[3] = 0;
        cartRamEnabled = false;
        buttons = 0;
        vdp.reset();
        psg.reset();
        cpu.reset();
        cpu.irqLine = false;
        if (rom.length <= 0xC000) {
            banks[0] = 0;
            banks[1] = 1;
            banks[2] = 2;
        }
    }

    public void setButtons(int mask) {
        buttons = mask;
    }

    public int romSize() {
        return rom.length;
    }

    public boolean hasHeader() {
        if (rom.length < 0x8000) {
            return false;
        }
        return rom[0x7FF0] == 'T' && rom[0x7FF1] == 'M' && rom[0x7FF2] == 'R';
    }

    // ------------------------------------------------------------------ bus

    @Override
    public int read(int address) {
        address &= 0xFFFF;
        if (address < 0xC000) {
            int slot = address >> 14;
            int bank = banks[slot];
            int offset = (bank << 14) | (address & 0x3FFF);
            if (offset >= 0 && offset < rom.length) {
                return rom[offset];
            }
            return 0xFF;
        }
        if (address < 0xE000 && cartRamEnabled) {
            int offset = ((banks[3] & 0x01) << 13) | (address & 0x1FFF);
            return cartRam[offset & 0x7FFF];
        }
        return ram[address & 0x1FFF];
    }

    @Override
    public void write(int address, int value) {
        address &= 0xFFFF;
        value &= 0xFF;
        if (address >= 0xFFFC) {
            int index = address & 3;
            int mask = (rom.length / 0x4000) - 1;
            if (mask <= 0) {
                mask = 0;
            }
            banks[index] = value & mask;
            if (index == 3) {
                cartRamEnabled = (value & 0x08) != 0;
            }
            return;
        }
        if (address < 0xC000) {
            return;
        }
        if (address < 0xE000 && cartRamEnabled) {
            int offset = ((banks[3] & 0x01) << 13) | (address & 0x1FFF);
            cartRam[offset & 0x7FFF] = value;
            return;
        }
        ram[address & 0x1FFF] = value;
    }

    @Override
    public int ioRead(int port) {
        int low = port & 0xFF;
        if (low == 0xBE) {
            return vdp.readData();
        }
        if (low == 0xBF) {
            return vdp.readControl();
        }
        if (low == 0x7E) {
            return vdp.readVCounter();
        }
        if (low == 0x7F || low == 0x06) {
            return 0xFF;
        }
        if (low == 0xDC || low == 0xDD || low == 0xC0 || low == 0xC1) {
            return controller();
        }
        if (gameGear && low == 0x00) {
            return (buttons & SmsCore.START) != 0 ? 0x7F : 0xFF;
        }
        return 0xFF;
    }

    @Override
    public void ioWrite(int port, int value) {
        int low = port & 0xFF;
        if (low == 0xBE) {
            vdp.writeData(value);
        } else if (low == 0xBF) {
            vdp.writeControl(value);
        } else if (low == 0x7F || low == 0x06) {
            psg.write(value);
        }
    }

    private int controller() {
        // Active low: bit 0 up, 1 down, 2 left, 3 right, 4 button 1, 5 button 2.
        int pressed = 0;
        if ((buttons & SmsCore.UP) != 0) pressed |= 0x01;
        if ((buttons & SmsCore.DOWN) != 0) pressed |= 0x02;
        if ((buttons & SmsCore.LEFT) != 0) pressed |= 0x04;
        if ((buttons & SmsCore.RIGHT) != 0) pressed |= 0x08;
        if ((buttons & (SmsCore.A | SmsCore.START)) != 0) pressed |= 0x10;
        if ((buttons & SmsCore.B) != 0) pressed |= 0x20;
        return (~pressed) & 0xFF;
    }

    // ------------------------------------------------------------------ frame

    public void stepFrame() {
        vdp.startFrame();
        for (int line = 0; line < LINES_PER_FRAME; line++) {
            if (line < SmsVdp.HEIGHT) {
                vdp.renderLine(line);
            }
            if (line == SmsVdp.HEIGHT) {
                vdp.enterVblank();
            }
            long target = cpu.cycles + CYCLES_PER_LINE;
            while (cpu.cycles < target) {
                cpu.irqLine = (vdp.status & 0xC0) != 0;
                cpu.step();
            }
            if (line < SmsVdp.HEIGHT) {
                if (vdp.nextLine()) {
                    cpu.irqLine = true;
                }
            }
        }
        psg.runFrame(SAMPLES_PER_FRAME);
    }

    // ------------------------------------------------------------------ states

    public void saveState(DataOutputStream out) throws IOException {
        out.writeBoolean(gameGear);
        out.writeInt(cpu.a); out.writeInt(cpu.f);
        out.writeInt(cpu.b); out.writeInt(cpu.c);
        out.writeInt(cpu.d); out.writeInt(cpu.e);
        out.writeInt(cpu.h); out.writeInt(cpu.l);
        out.writeInt(cpu.a2); out.writeInt(cpu.f2);
        out.writeInt(cpu.b2); out.writeInt(cpu.c2);
        out.writeInt(cpu.d2); out.writeInt(cpu.e2);
        out.writeInt(cpu.h2); out.writeInt(cpu.l2);
        out.writeInt(cpu.ix); out.writeInt(cpu.iy);
        out.writeInt(cpu.sp); out.writeInt(cpu.pc);
        out.writeInt(cpu.i); out.writeInt(cpu.r);
        out.writeInt(cpu.iff1); out.writeInt(cpu.iff2); out.writeInt(cpu.im);
        out.writeBoolean(cpu.halted);
        out.writeLong(cpu.cycles);
        for (int value : ram) out.writeInt(value);
        for (int value : cartRam) out.writeInt(value);
        for (int value : banks) out.writeInt(value);
        out.writeBoolean(cartRamEnabled);
        out.writeInt(buttons);
        for (int value : vdp.vram) out.writeInt(value);
        for (int value : vdp.cram) out.writeInt(value);
        for (int value : vdp.regs) out.writeInt(value);
        out.writeInt(vdp.status);
        out.writeInt(vdp.lineCounter);
        out.writeBoolean(vdp.vblank);
    }

    public void loadState(DataInputStream in) throws IOException {
        if (in.readBoolean() != gameGear) {
            throw new IOException("save state was made for a different Sega 8-bit machine");
        }
        cpu.a = in.readInt(); cpu.f = in.readInt();
        cpu.b = in.readInt(); cpu.c = in.readInt();
        cpu.d = in.readInt(); cpu.e = in.readInt();
        cpu.h = in.readInt(); cpu.l = in.readInt();
        cpu.a2 = in.readInt(); cpu.f2 = in.readInt();
        cpu.b2 = in.readInt(); cpu.c2 = in.readInt();
        cpu.d2 = in.readInt(); cpu.e2 = in.readInt();
        cpu.h2 = in.readInt(); cpu.l2 = in.readInt();
        cpu.ix = in.readInt(); cpu.iy = in.readInt();
        cpu.sp = in.readInt(); cpu.pc = in.readInt();
        cpu.i = in.readInt(); cpu.r = in.readInt();
        cpu.iff1 = in.readInt(); cpu.iff2 = in.readInt(); cpu.im = in.readInt();
        cpu.halted = in.readBoolean();
        cpu.cycles = in.readLong();
        for (int i = 0; i < ram.length; i++) ram[i] = in.readInt();
        for (int i = 0; i < cartRam.length; i++) cartRam[i] = in.readInt();
        for (int i = 0; i < banks.length; i++) banks[i] = in.readInt();
        cartRamEnabled = in.readBoolean();
        buttons = in.readInt();
        for (int i = 0; i < vdp.vram.length; i++) vdp.vram[i] = in.readInt();
        for (int i = 0; i < vdp.cram.length; i++) vdp.cram[i] = in.readInt();
        for (int i = 0; i < vdp.regs.length; i++) vdp.regs[i] = in.readInt();
        vdp.status = in.readInt();
        vdp.lineCounter = in.readInt();
        vdp.vblank = in.readBoolean();
    }
}
