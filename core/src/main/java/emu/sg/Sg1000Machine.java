package emu.sg;

import emu.sms.SmsPsg;
import emu.vdp.Tms9918;
import emu.z80.Z80;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;

/**
 * SG-1000 / SC-3000 machine: Z80 at 3.58 MHz, TMS9918A VDP, SN76489 PSG, 8 KiB of RAM at
 * 0xC000-0xFFFF and a cartridge mapped from 0x0000.
 *
 * <p>No BIOS is needed: the cartridge is entered at address 0, exactly like the console.</p>
 */
public final class Sg1000Machine implements Z80.Bus {

    public static final int CYCLES_PER_LINE = 228;
    public static final int LINES_PER_FRAME = 262;
    public static final int SAMPLES_PER_FRAME = 735;

    public final Tms9918 vdp;
    public final SmsPsg psg;
    public final Z80 cpu;

    private final int[] rom;
    private final int[] ram = new int[0x2000];
    private int buttons;

    public Sg1000Machine(byte[] image) {
        rom = new int[image.length];
        for (int i = 0; i < image.length; i++) {
            rom[i] = image[i] & 0xFF;
        }
        vdp = new Tms9918();
        psg = new SmsPsg();
        cpu = new Z80(this);
        reset();
    }

    public void reset() {
        java.util.Arrays.fill(ram, 0);
        buttons = 0;
        vdp.reset();
        psg.reset();
        cpu.reset();
        cpu.irqLine = false;
    }

    public void setButtons(int mask) {
        buttons = mask;
    }

    public int romSize() {
        return rom.length;
    }

    @Override
    public int read(int address) {
        int a = address & 0xFFFF;
        if (a < 0xC000) {
            return rom[a % rom.length];
        }
        return ram[a & 0x1FFF];
    }

    @Override
    public void write(int address, int value) {
        int a = address & 0xFFFF;
        if (a >= 0xC000) {
            ram[a & 0x1FFF] = value & 0xFF;
        }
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
        if (low == 0xDC || low == 0xDD || low == 0xC0 || low == 0xC1) {
            int pressed = 0;
            if ((buttons & SgCore.UP) != 0) pressed |= 0x01;
            if ((buttons & SgCore.DOWN) != 0) pressed |= 0x02;
            if ((buttons & SgCore.LEFT) != 0) pressed |= 0x04;
            if ((buttons & SgCore.RIGHT) != 0) pressed |= 0x08;
            if ((buttons & SgCore.A) != 0) pressed |= 0x10;
            if ((buttons & SgCore.B) != 0) pressed |= 0x20;
            return (~pressed) & 0xFF;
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

    public void stepFrame() {
        vdp.status &= ~0x80;
        for (int line = 0; line < LINES_PER_FRAME; line++) {
            if (line == 192) {
                vdp.beginFrame();
            }
            long target = cpu.cycles + CYCLES_PER_LINE;
            while (cpu.cycles < target) {
                cpu.irqLine = vdp.interruptPending();
                cpu.step();
            }
        }
        vdp.render();
        psg.runFrame(SAMPLES_PER_FRAME);
    }

    // ------------------------------------------------------------------ states

    public void saveState(DataOutputStream out) throws IOException {
        out.writeInt(cpu.a); out.writeInt(cpu.f);
        out.writeInt(cpu.b); out.writeInt(cpu.c);
        out.writeInt(cpu.d); out.writeInt(cpu.e);
        out.writeInt(cpu.h); out.writeInt(cpu.l);
        out.writeInt(cpu.ix); out.writeInt(cpu.iy);
        out.writeInt(cpu.sp); out.writeInt(cpu.pc);
        out.writeInt(cpu.i); out.writeInt(cpu.r);
        out.writeInt(cpu.iff1); out.writeInt(cpu.iff2); out.writeInt(cpu.im);
        out.writeBoolean(cpu.halted);
        out.writeLong(cpu.cycles);
        for (int value : ram) out.writeInt(value);
        out.writeInt(buttons);
        for (int value : vdp.vram) out.writeInt(value);
        for (int value : vdp.regs) out.writeInt(value);
        out.writeInt(vdp.status);
    }

    public void loadState(DataInputStream in) throws IOException {
        cpu.a = in.readInt(); cpu.f = in.readInt();
        cpu.b = in.readInt(); cpu.c = in.readInt();
        cpu.d = in.readInt(); cpu.e = in.readInt();
        cpu.h = in.readInt(); cpu.l = in.readInt();
        cpu.ix = in.readInt(); cpu.iy = in.readInt();
        cpu.sp = in.readInt(); cpu.pc = in.readInt();
        cpu.i = in.readInt(); cpu.r = in.readInt();
        cpu.iff1 = in.readInt(); cpu.iff2 = in.readInt(); cpu.im = in.readInt();
        cpu.halted = in.readBoolean();
        cpu.cycles = in.readLong();
        for (int i = 0; i < ram.length; i++) ram[i] = in.readInt();
        buttons = in.readInt();
        for (int i = 0; i < vdp.vram.length; i++) vdp.vram[i] = in.readInt();
        for (int i = 0; i < vdp.regs.length; i++) vdp.regs[i] = in.readInt();
        vdp.status = in.readInt();
    }
}
