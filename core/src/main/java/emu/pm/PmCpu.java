package emu.pm;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;

/**
 * Interpreter for the Seiko Epson S1C88 ("Minx") core that powers the Pokemon Mini.
 *
 * <p>The S1C88 is a small 8-bit design with a 24-bit banked address space. This class implements
 * the register file, flags, the primary opcode map and both documented prefix pages
 * ({@code 0xCE} and {@code 0xCF}), plus the double-prefixed "SP" page that a handful of
 * undocumented encodings select. It follows the behaviour of the reference implementation used by
 * the PokeMini emulator (JustBurn's MinxCPU sources), including its odd corner cases such as the
 * {@code ADD SP,#nnnn} encoding and the one-byte-offset relative branches.
 *
 * <p>Registers, as documented for the S1C88:
 * <ul>
 *   <li>{@code A}, {@code B} - can be paired as {@code BA}.</li>
 *   <li>{@code L}, {@code H} - can be paired as {@code HL}.</li>
 *   <li>{@code X}, {@code Y}, {@code IZ}-style registers - 16-bit pointers, each with its own bank
 *       byte ({@code XI}, {@code YI}). This implementation keeps {@code HL} plus its bank
 *       ({@code I}), and 16-bit {@code X}/{@code Y} with banks {@code XI}/{@code YI}.</li>
 *   <li>{@code N} - base register for the {@code [N+#nn]} addressing mode, paired with the bank of
 *       {@code HL}.</li>
 *   <li>{@code SP}, {@code PC} (16-bit) plus the program bank register {@code V}.</li>
 *   <li>{@code F} - flags: Z(0x01) C(0x02) V(0x04) S(0x08) BCD(0x10) NIBBLE(0x20)
 *       INTFLG(0x40) INTOFF(0x80).</li>
 *   <li>{@code E} - the exception/condition register used by the {@code JNXn}/{@code JXn}
 *       branches.</li>
 * </ul>
 *
 * <p>Interrupts: the master enable is a software convention on this core. An interrupt is only
 * taken when {@code F} has both bit 6 and bit 7 set and no bank switch (the {@code U} register) is
 * in flight; the vector is a byte displacement read as a 16-bit little-endian word. The CPU asks
 * its {@link Bus} owner for the pending interrupt source through {@link #requestInterrupt(int)}.
 *
 * <p>Not implemented (deliberately): cycle-exact bus timing, the "unstable" S1C88 opcodes that the
 * reference emulator marks as unverified, and any floating point (the part has none).
 */
public final class PmCpu {

    /** Memory interface; addresses are the 24-bit addresses the CPU generates. */
    public interface Bus {
        int read(int address);

        void write(int address, int value);
    }

    public static final int FLAG_ZERO = 0x01;
    public static final int FLAG_CARRY = 0x02;
    public static final int FLAG_OVERFLOW = 0x04;
    public static final int FLAG_SIGN = 0x08;
    public static final int FLAG_BCD = 0x10;
    public static final int FLAG_NIBBLE = 0x20;
    public static final int FLAG_INTFLG = 0x40;
    public static final int FLAG_INTOFF = 0x80;

    /** Flags that survive an 8/16-bit arithmetic operation. */
    private static final int SAVE_NUL = 0xF0;
    /** Flags that survive SHL/SHR/ROL/ROR/RORC/ROLC. */
    private static final int SAVE_O = 0xF4;
    /** Flags that survive AND/OR/XOR/NOT. */
    private static final int SAVE_CO = 0xF6;
    /** Flags that survive INC/DEC. */
    private static final int SAVE_COS = 0xFE;

    public static final int STATUS_NORMAL = 0;
    public static final int STATUS_HALT = 1;
    public static final int STATUS_STOP = 2;
    public static final int STATUS_IRQ = 3;

    // ---- register file (public so the machine can snapshot it cheaply) ----
    public int a, b, l, h;
    public int xw, yw;
    public int xi, yi;
    public int n;
    public int i;          // bank of HL (also used for [N+#nn] and [#nnnn])
    public int sp;
    public int pc;
    public int v;          // program bank register (PC.B.I)
    public int f;
    public int e;
    public int ir;
    public int u1, u2, shiftU;
    public int status;
    public int irqVector;

    private final Bus bus;
    private boolean masterIrq = true;

    public PmCpu(Bus bus) {
        this.bus = bus;
    }

    // ------------------------------------------------------------------ reset / state

    /** Resets to the reset vector stored as a little-endian word at {@code vectorAddress}. */
    public void reset(int vectorAddress) {
        a = b = l = h = 0;
        xw = yw = 0;
        xi = yi = 0;
        n = 0;
        i = 0;
        sp = 0;
        pc = 0;
        v = 0;
        e = 0x1F;
        ir = 0;
        f = 0xC0;
        u1 = u2 = 0;
        shiftU = 0;
        status = STATUS_NORMAL;
        irqVector = 0;
        masterIrq = false;
        setU(0);
        masterIrq = false;
        pc = read16(vectorAddress);
    }

    /** Resets with an explicit entry point (used by tests that do not go through the BIOS). */
    public void resetAt(int entryPc, int entryBank) {
        reset(0);
        pc = entryPc & 0xFFFF;
        v = entryBank & 0xFF;
        u1 = u2 = v;
        shiftU = 0;
    }

    public void save(DataOutputStream out) throws IOException {
        out.writeInt(a);
        out.writeInt(b);
        out.writeInt(l);
        out.writeInt(h);
        out.writeInt(xw);
        out.writeInt(yw);
        out.writeInt(xi);
        out.writeInt(yi);
        out.writeInt(n);
        out.writeInt(i);
        out.writeInt(sp);
        out.writeInt(pc);
        out.writeInt(v);
        out.writeInt(f);
        out.writeInt(e);
        out.writeInt(ir);
        out.writeInt(u1);
        out.writeInt(u2);
        out.writeInt(shiftU);
        out.writeInt(status);
        out.writeInt(irqVector);
        out.writeBoolean(masterIrq);
    }

    public void load(DataInputStream in) throws IOException {
        a = in.readInt();
        b = in.readInt();
        l = in.readInt();
        h = in.readInt();
        xw = in.readInt();
        yw = in.readInt();
        xi = in.readInt();
        yi = in.readInt();
        n = in.readInt();
        i = in.readInt();
        sp = in.readInt();
        pc = in.readInt();
        v = in.readInt();
        f = in.readInt();
        e = in.readInt();
        ir = in.readInt();
        u1 = in.readInt();
        u2 = in.readInt();
        shiftU = in.readInt();
        status = in.readInt();
        irqVector = in.readInt();
        masterIrq = in.readBoolean();
    }

    public boolean isHalted() {
        return status == STATUS_HALT || status == STATUS_STOP;
    }

    // ------------------------------------------------------------------ register helpers

    public int getBA() {
        return (b << 8) | a;
    }

    public void setBA(int value) {
        a = value & 0xFF;
        b = (value >> 8) & 0xFF;
    }

    public int getHL() {
        return (h << 8) | l;
    }

    public void setHL(int value) {
        l = value & 0xFF;
        h = (value >> 8) & 0xFF;
    }

    public int getSP() {
        return sp;
    }

    public int getX() {
        return xw;
    }

    public int getY() {
        return yw;
    }

    public void setF(int value) {
        f = value & 0xFF;
        updateMasterIrq();
    }

    private int read(int address) {
        return bus.read(address) & 0xFF;
    }

    private void write(int address, int value) {
        bus.write(address, value & 0xFF);
    }

    private int read16(int address) {
        return read(address) | (read(address + 1) << 8);
    }

    private void write16(int address, int value) {
        write(address, value);
        write(address + 1, value >> 8);
    }

    private int hlAddress() {
        return (i << 16) | getHL();
    }

    private int xAddress() {
        return (xi << 16) | xw;
    }

    private int yAddress() {
        return (yi << 16) | yw;
    }

    private int nAddress(int offset) {
        return ((i << 16) | n) + offset;
    }

    // ------------------------------------------------------------------ fetch

    private int fetch8() throws IOException {
        int address;
        if ((pc & 0x8000) != 0) {
            address = (pc & 0x7FFF) | (v << 15);
        } else {
            address = pc;
        }
        ir = read(address);
        pc = (pc + 1) & 0xFFFF;
        return ir;
    }

    private int fetch16() throws IOException {
        int low = fetch8();
        return (fetch8() << 8) | low;
    }

    private void setU(int value) {
        value &= 0xFF;
        if (value != u2) {
            shiftU = 2;
        }
        u1 = value;
        u2 = value;
        updateMasterIrq();
    }

    /** Mirrors the hardware's master-interrupt latch handling. */
    private void updateMasterIrq() {
        if (shiftU != 0) {
            masterIrq = false;
        } else if ((f & 0xC0) == 0xC0) {
            masterIrq = false;
        } else {
            masterIrq = true;
        }
    }

    /**
     * Called by the machine when an interrupt source becomes active. The CPU latches the vector and
     * takes it at the next instruction boundary if the master latch is open.
     */
    public void requestInterrupt(int vectorByte) {
        if (status == STATUS_HALT || status == STATUS_STOP) {
            status = STATUS_NORMAL;
        }
        if (status == STATUS_IRQ) {
            return;
        }
        status = STATUS_IRQ;
        irqVector = vectorByte & 0xFF;
    }

    public boolean masterIrqEnabled() {
        return masterIrq;
    }

    // ------------------------------------------------------------------ stack / control flow

    private void push(int value) {
        sp = (sp - 1) & 0xFFFF;
        write(sp, value);
    }

    private int pop() {
        int value = read(sp);
        sp = (sp + 1) & 0xFFFF;
        return value;
    }

    private void pushPc() {
        push(v);
        push((pc >> 8) & 0xFF);
        push(pc & 0xFF);
    }

    private void jumpRelative(int offset) {
        v = u1;
        u2 = u1;
        pc = (pc + offset - 1) & 0xFFFF;
    }

    private void callRelative(int offset) {
        pushPc();
        v = u1;
        u2 = u1;
        pc = (pc + offset - 1) & 0xFFFF;
    }

    private void jumpAbsolute(int address) {
        v = u1;
        u2 = u1;
        pc = address & 0xFFFF;
    }

    private void callAbsolute(int address) {
        pushPc();
        v = u1;
        u2 = u1;
        pc = address & 0xFFFF;
    }

    private void ret() {
        int low = pop();
        int high = pop();
        int bank = pop();
        pc = (high << 8) | low;
        setU(bank);
    }

    private void reti() {
        f = pop();
        int low = pop();
        int high = pop();
        int bank = pop();
        pc = (high << 8) | low;
        setU(bank);
        updateMasterIrq();
    }

    private void callVector(int vectorAddress) {
        pushPc();
        push(f);
        f |= 0xC0;
        v = u1;
        u2 = u1;
        pc = read16(vectorAddress) & 0xFFFF;
        updateMasterIrq();
    }

    private void jumpVector(int vectorAddress) {
        push(f);
        f |= 0xC0;
        v = u1;
        u2 = u1;
        pc = read16(vectorAddress) & 0xFFFF;
        updateMasterIrq();
    }

    private void callIndirect(int address) {
        pushPc();
        v = u1;
        u2 = u1;
        pc = read16(address) & 0xFFFF;
    }

    // ------------------------------------------------------------------ flag helpers

    private static int u8(int value) {
        return value & 0xFF;
    }

    private static int s8(int value) {
        return (value & 0x80) != 0 ? (0xFF00 | value) : (value & 0xFF);
    }

    private int add8(int x, int y) {
        int res;
        f &= SAVE_NUL;
        switch (f & 0x30) {
            case 0x00:
                res = u8(x + y);
                if (res == 0) f |= FLAG_ZERO;
                if (res < x) f |= FLAG_CARRY;
                if (((x ^ res) & 0x80) != 0 && ((x ^ y) & 0x80) == 0) f |= FLAG_OVERFLOW;
                if ((res & 0x80) != 0) f |= FLAG_SIGN;
                return res;
            case 0x10:
                res = (x & 15) + (y & 15) >= 10 ? u8(x + y + 6) : u8(x + y);
                if (res >= 0xA0) res = u8(res + 0x60);
                if (res == 0) f |= FLAG_ZERO;
                if (res < x) f |= FLAG_CARRY;
                return res;
            case 0x20:
                res = ((x & 15) + (y & 15)) & 0xFF;
                if ((res & 15) == 0) f |= FLAG_ZERO;
                if (res >= 16) f |= FLAG_CARRY;
                if (((x ^ res) & 0x8) != 0 && ((x ^ y) & 0x8) == 0) f |= FLAG_OVERFLOW;
                if ((res & 8) != 0) f |= FLAG_SIGN;
                return res & 0x0F;
            default:
                res = ((x & 15) + (y & 15)) >= 10 ? ((x & 15) + (y & 15) + 6) : ((x & 15) + (y & 15));
                if ((res & 15) == 0) f |= FLAG_ZERO;
                if (res >= 16) f |= FLAG_CARRY;
                return res & 0x0F;
        }
    }

    private int adc8(int x, int y) {
        int carry = (f & FLAG_CARRY) != 0 ? 1 : 0;
        int res;
        f &= SAVE_NUL;
        switch (f & 0x30) {
            case 0x00:
                res = u8(x + y + carry);
                if (res == 0) f |= FLAG_ZERO;
                if (res < x) f |= FLAG_CARRY;
                if (((x ^ res) & 0x80) != 0 && ((x ^ y) & 0x80) == 0) f |= FLAG_OVERFLOW;
                if ((res & 0x80) != 0) f |= FLAG_SIGN;
                return res;
            case 0x10:
                res = (x & 15) + (y & 15) + carry >= 10 ? u8(x + y + carry + 6) : u8(x + y + carry);
                if (res >= 0xA0) res = u8(res + 0x60);
                if (res == 0) f |= FLAG_ZERO;
                if (res < x) f |= FLAG_CARRY;
                return res;
            case 0x20:
                res = ((x & 15) + (y & 15) + carry) & 0xFF;
                if ((res & 15) == 0) f |= FLAG_ZERO;
                if (res >= 16) f |= FLAG_CARRY;
                if (((x ^ res) & 0x8) != 0 && ((x ^ y) & 0x8) == 0) f |= FLAG_OVERFLOW;
                if ((res & 8) != 0) f |= FLAG_SIGN;
                return res & 0x0F;
            default:
                res = ((x & 15) + (y & 15) + carry) >= 10
                        ? ((x & 15) + (y & 15) + carry + 6) : ((x & 15) + (y & 15) + carry);
                if ((res & 15) == 0) f |= FLAG_ZERO;
                if (res >= 16) f |= FLAG_CARRY;
                return res & 0x0F;
        }
    }

    private int sub8(int x, int y) {
        int res;
        f &= SAVE_NUL;
        switch (f & 0x30) {
            case 0x00:
                res = u8(x - y);
                if (res == 0) f |= FLAG_ZERO;
                if (x < y) f |= FLAG_CARRY;
                if (((x ^ res) & 0x80) != 0 && ((x ^ y) & 0x80) != 0) f |= FLAG_OVERFLOW;
                if ((res & 0x80) != 0) f |= FLAG_SIGN;
                return res;
            case 0x10:
                res = (x & 15) - (y & 15) >= 10 ? u8(x - y - 6) : u8(x - y);
                if (res >= 0xA0) res = u8(res - 0x60);
                if (res == 0) f |= FLAG_ZERO;
                if (x < y) f |= FLAG_CARRY;
                return res;
            case 0x20:
                res = ((x & 15) - (y & 15)) & 0xFF;
                if ((res & 15) == 0) f |= FLAG_ZERO;
                if (res >= 16) f |= FLAG_CARRY;
                if (((x ^ res) & 0x8) != 0 && ((x ^ y) & 0x8) != 0) f |= FLAG_OVERFLOW;
                if ((res & 8) != 0) f |= FLAG_SIGN;
                return res & 0x0F;
            default:
                res = ((x & 15) - (y & 15)) >= 10
                        ? ((x & 15) - (y & 15) - 6) : ((x & 15) - (y & 15));
                if ((res & 15) == 0) f |= FLAG_ZERO;
                if (res >= 16) f |= FLAG_CARRY;
                return res & 0x0F;
        }
    }

    private int sbc8(int x, int y) {
        int carry = (f & FLAG_CARRY) != 0 ? 1 : 0;
        int res;
        f &= SAVE_NUL;
        switch (f & 0x30) {
            case 0x00:
                res = u8(x - y - carry);
                if (res == 0) f |= FLAG_ZERO;
                if (x < y) f |= FLAG_CARRY;
                if (((x ^ res) & 0x80) != 0 && ((x ^ y) & 0x80) != 0) f |= FLAG_OVERFLOW;
                if ((res & 0x80) != 0) f |= FLAG_SIGN;
                return res;
            case 0x10:
                res = (x & 15) - (y & 15) - carry >= 10
                        ? u8(x - y - carry - 6) : u8(x - y - carry);
                if (res >= 0xA0) res = u8(res - 0x60);
                if (res == 0) f |= FLAG_ZERO;
                if (x < y) f |= FLAG_CARRY;
                return res;
            case 0x20:
                res = ((x & 15) - (y & 15) - carry) & 0xFF;
                if ((res & 15) == 0) f |= FLAG_ZERO;
                if (res >= 16) f |= FLAG_CARRY;
                if (((x ^ res) & 0x8) != 0 && ((x ^ y) & 0x8) != 0) f |= FLAG_OVERFLOW;
                if ((res & 8) != 0) f |= FLAG_SIGN;
                return res & 0x0F;
            default:
                res = ((x & 15) - (y & 15) - carry) >= 10
                        ? ((x & 15) - (y & 15) - carry - 6) : ((x & 15) - (y & 15) - carry);
                if ((res & 15) == 0) f |= FLAG_ZERO;
                if (res >= 16) f |= FLAG_CARRY;
                return res & 0x0F;
        }
    }

    private int add16(int x, int y) {
        int res = (x + y) & 0xFFFF;
        f &= SAVE_NUL;
        if (res == 0) f |= FLAG_ZERO;
        if (res < x) f |= FLAG_CARRY;
        if (((x ^ res) & 0x8000) != 0 && ((x ^ y) & 0x8000) == 0) f |= FLAG_OVERFLOW;
        if ((res & 0x8000) != 0) f |= FLAG_SIGN;
        return res;
    }

    private int adc16(int x, int y) {
        int carry = (f & FLAG_CARRY) != 0 ? 1 : 0;
        int res = (x + y + carry) & 0xFFFF;
        f &= SAVE_NUL;
        if (res == 0) f |= FLAG_ZERO;
        if (res < x) f |= FLAG_CARRY;
        if (((x ^ res) & 0x8000) != 0 && ((x ^ y) & 0x8000) == 0) f |= FLAG_OVERFLOW;
        if ((res & 0x8000) != 0) f |= FLAG_SIGN;
        return res;
    }

    private int sub16(int x, int y) {
        int res = (x - y) & 0xFFFF;
        f &= SAVE_NUL;
        if (res == 0) f |= FLAG_ZERO;
        if (x < y) f |= FLAG_CARRY;
        if (((x ^ res) & 0x8000) != 0 && ((x ^ y) & 0x8000) != 0) f |= FLAG_OVERFLOW;
        if ((res & 0x8000) != 0) f |= FLAG_SIGN;
        return res;
    }

    private int sbc16(int x, int y) {
        int carry = (f & FLAG_CARRY) != 0 ? 1 : 0;
        int res = (x - y - carry) & 0xFFFF;
        f &= SAVE_NUL;
        if (res == 0) f |= FLAG_ZERO;
        if (x < y) f |= FLAG_CARRY;
        if (((x ^ res) & 0x8000) != 0 && ((x ^ y) & 0x8000) != 0) f |= FLAG_OVERFLOW;
        if ((res & 0x8000) != 0) f |= FLAG_SIGN;
        return res;
    }

    private int and8(int x, int y) {
        int res = (x & y) & 0xFF;
        f &= SAVE_CO;
        if (res == 0) f |= FLAG_ZERO;
        if ((res & 0x80) != 0) f |= FLAG_SIGN;
        return res;
    }

    private int or8(int x, int y) {
        int res = (x | y) & 0xFF;
        f &= SAVE_CO;
        if (res == 0) f |= FLAG_ZERO;
        if ((res & 0x80) != 0) f |= FLAG_SIGN;
        return res;
    }

    private int xor8(int x, int y) {
        int res = (x ^ y) & 0xFF;
        f &= SAVE_CO;
        if (res == 0) f |= FLAG_ZERO;
        if ((res & 0x80) != 0) f |= FLAG_SIGN;
        return res;
    }

    private int inc8(int x) {
        int res = (x + 1) & 0xFF;
        f &= SAVE_COS;
        if (res == 0) f |= FLAG_ZERO;
        return res;
    }

    private int inc16(int x) {
        int res = (x + 1) & 0xFFFF;
        f &= SAVE_COS;
        if (res == 0) f |= FLAG_ZERO;
        return res;
    }

    private int dec8(int x) {
        int res = (x - 1) & 0xFF;
        f &= SAVE_COS;
        if (res == 0) f |= FLAG_ZERO;
        return res;
    }

    private int dec16(int x) {
        int res = (x - 1) & 0xFFFF;
        f &= SAVE_COS;
        if (res == 0) f |= FLAG_ZERO;
        return res;
    }

    private int sal(int x) {
        f &= SAVE_NUL;
        if ((x & 0x80) != 0) f |= FLAG_CARRY;
        if (((x & 0x40) != 0) != ((x & 0x80) != 0)) f |= FLAG_OVERFLOW;
        x = (x << 1) & 0xFF;
        if (x == 0) f |= FLAG_ZERO;
        if ((x & 0x80) != 0) f |= FLAG_SIGN;
        return x;
    }

    private int shl(int x) {
        f &= SAVE_O;
        if ((x & 0x80) != 0) f |= FLAG_CARRY;
        x = (x << 1) & 0xFF;
        if (x == 0) f |= FLAG_ZERO;
        if ((x & 0x80) != 0) f |= FLAG_SIGN;
        return x;
    }

    private int sar(int x) {
        f &= SAVE_NUL;
        if ((x & 0x01) != 0) f |= FLAG_CARRY;
        x = ((x & 0x80) | (x >> 1)) & 0xFF;
        if (x == 0) f |= FLAG_ZERO;
        if ((x & 0x80) != 0) f |= FLAG_SIGN;
        return x;
    }

    private int shr(int x) {
        f &= SAVE_O;
        if ((x & 0x01) != 0) f |= FLAG_CARRY;
        x = (x >> 1) & 0xFF;
        if (x == 0) f |= FLAG_ZERO;
        if ((x & 0x80) != 0) f |= FLAG_SIGN;
        return x;
    }

    private int rolc(int x) {
        int carry = (f & FLAG_CARRY) != 0 ? 1 : 0;
        f &= SAVE_O;
        if ((x & 0x80) != 0) f |= FLAG_CARRY;
        x = ((x << 1) | carry) & 0xFF;
        if (x == 0) f |= FLAG_ZERO;
        if ((x & 0x80) != 0) f |= FLAG_SIGN;
        return x;
    }

    private int rol(int x) {
        f &= SAVE_O;
        if ((x & 0x80) != 0) f |= FLAG_CARRY;
        x = ((x << 1) | (x >> 7)) & 0xFF;
        if (x == 0) f |= FLAG_ZERO;
        if ((x & 0x80) != 0) f |= FLAG_SIGN;
        return x;
    }

    private int rorc(int x) {
        int carry = (f & FLAG_CARRY) != 0 ? 0x80 : 0x00;
        f &= SAVE_O;
        if ((x & 0x01) != 0) f |= FLAG_CARRY;
        x = ((x >> 1) | carry) & 0xFF;
        if (x == 0) f |= FLAG_ZERO;
        if ((x & 0x80) != 0) f |= FLAG_SIGN;
        return x;
    }

    private int ror(int x) {
        f &= SAVE_O;
        if ((x & 0x01) != 0) f |= FLAG_CARRY;
        x = ((x >> 1) | ((x << 7) & 0x80)) & 0xFF;
        if (x == 0) f |= FLAG_ZERO;
        if ((x & 0x80) != 0) f |= FLAG_SIGN;
        return x;
    }

    private int not8(int x) {
        int res = x ^ 0xFF;
        f &= SAVE_CO;
        if (res == 0) f |= FLAG_ZERO;
        if ((res & 0x80) != 0) f |= FLAG_SIGN;
        return res;
    }

    private int neg8(int x) {
        int res = (-x) & 0xFF;
        f &= SAVE_NUL;
        if (res == 0) {
            f |= FLAG_ZERO;
        } else {
            f |= FLAG_CARRY;
        }
        if (res == 0x80) f |= FLAG_OVERFLOW;
        if ((res & 0x80) != 0) f |= FLAG_SIGN;
        return res;
    }

    // ------------------------------------------------------------------ instruction step

    /**
     * Executes one instruction.
     *
     * @return elapsed CPU clocks (always at least 4, the shortest S1C88 instruction)
     * @throws IOException on an opcode this interpreter does not implement; the message carries the
     *                     opcode and the program counter so a ROM cannot silently run garbage
     */
    public int step() throws IOException {
        if (shiftU != 0) {
            u1 = u2;
            u2 = v;
            shiftU--;
            updateMasterIrq();
        }

        if (status != STATUS_NORMAL) {
            if (status == STATUS_IRQ) {
                status = STATUS_NORMAL;
                if (!masterIrq) {
                    return 20;
                }
                callVector(irqVector);
                return 20;
            }
            return 8;
        }

        int op = fetch8();
        int cycles;

        // ---------------------------------------------------------- ALU rows 0x00-0x3F
        if (op < 0x40) {
            int group = op >> 3;
            int src = op & 7;
            cycles = alu(group, src);
            return cycles;
        }

        // ---------------------------------------------------------- MOV block 0x40-0x7F
        if (op < 0x80) {
            if (op == 0x7C) {
                fetch8();
                return 64;
            }
            return mov(op - 0x40);
        }

        switch (op) {
            case 0x80: a = inc8(a); return 8;
            case 0x81: b = inc8(b); return 8;
            case 0x82: l = inc8(l); return 8;
            case 0x83: h = inc8(h); return 8;
            case 0x84: n = (inc8(n >> 8) << 8) | (n & 0xFF); return 8;
            case 0x85: {
                int off = fetch8();
                int addr = nAddress(off);
                write(addr, inc8(read(addr)));
                return 16;
            }
            case 0x86: {
                int addr = hlAddress();
                write(addr, inc8(read(addr)));
                return 12;
            }
            case 0x87: sp = inc16(sp); return 8;

            case 0x88: a = dec8(a); return 8;
            case 0x89: b = dec8(b); return 8;
            case 0x8A: l = dec8(l); return 8;
            case 0x8B: h = dec8(h); return 8;
            case 0x8C: n = (dec8(n >> 8) << 8) | (n & 0xFF); return 8;
            case 0x8D: {
                int off = fetch8();
                int addr = nAddress(off);
                write(addr, dec8(read(addr)));
                return 16;
            }
            case 0x8E: {
                int addr = hlAddress();
                write(addr, dec8(read(addr)));
                return 12;
            }
            case 0x8F: sp = dec16(sp); return 8;

            case 0x90: setBA(inc16(getBA())); return 8;
            case 0x91: setHL(inc16(getHL())); return 8;
            case 0x92: xw = inc16(xw); return 8;
            case 0x93: yw = inc16(yw); return 8;

            case 0x94: and8(a, b); return 8;
            case 0x95: {
                int off = fetch8();
                and8(read(hlAddress()), off);
                return 12;
            }
            case 0x96: and8(a, fetch8()); return 8;
            case 0x97: and8(b, fetch8()); return 8;

            case 0x98: setBA(dec16(getBA())); return 8;
            case 0x99: setHL(dec16(getHL())); return 8;
            case 0x9A: xw = dec16(xw); return 8;
            case 0x9B: yw = dec16(yw); return 8;

            case 0x9C: f &= fetch8(); updateMasterIrq(); return 12;
            case 0x9D: f |= fetch8(); updateMasterIrq(); return 12;
            case 0x9E: f ^= fetch8(); updateMasterIrq(); return 12;
            case 0x9F: f = fetch8(); updateMasterIrq(); return 12;

            case 0xA0: push(b); push(a); return 16;
            case 0xA1: push(h); push(l); return 16;
            case 0xA2: push((xw >> 8) & 0xFF); push(xw & 0xFF); return 16;
            case 0xA3: push((yw >> 8) & 0xFF); push(yw & 0xFF); return 16;
            case 0xA4: push(n >> 8); return 12;
            case 0xA5: push(i); return 12;
            case 0xA6: push(xi); push(yi); return 16;
            case 0xA7: push(f); return 12;

            case 0xA8: a = pop(); b = pop(); return 12;
            case 0xA9: l = pop(); h = pop(); return 12;
            case 0xAA: xw = pop(); xw |= pop() << 8; return 12;
            case 0xAB: yw = pop(); yw |= pop() << 8; return 12;
            case 0xAC: n = (pop() << 8) | (n & 0xFF); return 8;
            case 0xAD: i = pop(); return 8;
            case 0xAE: yi = pop(); xi = pop(); return 12;
            case 0xAF: f = pop(); updateMasterIrq(); return 8;

            case 0xB0: a = fetch8(); return 8;
            case 0xB1: b = fetch8(); return 8;
            case 0xB2: l = fetch8(); return 8;
            case 0xB3: h = fetch8(); return 8;
            case 0xB4: n = (fetch8() << 8) | (n & 0xFF); return 8;
            case 0xB5: {
                int value = fetch8();
                write(hlAddress(), value);
                return 12;
            }
            case 0xB6: {
                int value = fetch8();
                write(xAddress(), value);
                return 12;
            }
            case 0xB7: {
                int value = fetch8();
                write(yAddress(), value);
                return 12;
            }

            case 0xB8: {
                int addr = ((i << 16) | fetch16());
                a = read(addr);
                b = read(addr + 1);
                return 20;
            }
            case 0xB9: {
                int addr = ((i << 16) | fetch16());
                l = read(addr);
                h = read(addr + 1);
                return 20;
            }
            case 0xBA: {
                int addr = ((i << 16) | fetch16());
                xw = read(addr) | (read(addr + 1) << 8);
                return 20;
            }
            case 0xBB: {
                int addr = ((i << 16) | fetch16());
                yw = read(addr) | (read(addr + 1) << 8);
                return 20;
            }
            case 0xBC: {
                int addr = ((i << 16) | fetch16());
                write16(addr, getBA());
                return 20;
            }
            case 0xBD: {
                int addr = ((i << 16) | fetch16());
                write16(addr, getHL());
                return 20;
            }
            case 0xBE: {
                int addr = ((i << 16) | fetch16());
                write16(addr, xw);
                return 20;
            }
            case 0xBF: {
                int addr = ((i << 16) | fetch16());
                write16(addr, yw);
                return 20;
            }

            case 0xC0: setBA(add16(getBA(), fetch16())); return 12;
            case 0xC1: setHL(add16(getHL(), fetch16())); return 12;
            case 0xC2: xw = add16(xw, fetch16()); return 12;
            case 0xC3: yw = add16(yw, fetch16()); return 12;

            case 0xC4: setBA(fetch16()); return 12;
            case 0xC5: setHL(fetch16()); return 12;
            case 0xC6: xw = fetch16(); return 12;
            case 0xC7: yw = fetch16(); return 12;

            case 0xC8: {
                int tmp = getHL();
                setHL(getBA());
                setBA(tmp);
                return 12;
            }
            case 0xC9: {
                int tmp = xw;
                xw = getBA();
                setBA(tmp);
                return 12;
            }
            case 0xCA: {
                int tmp = yw;
                yw = getBA();
                setBA(tmp);
                return 12;
            }
            case 0xCB: {
                int tmp = sp;
                sp = getBA();
                setBA(tmp);
                return 12;
            }
            case 0xCC: {
                int tmp = b;
                b = a;
                a = tmp;
                return 8;
            }
            case 0xCD: {
                int addr = hlAddress();
                int tmp = read(addr);
                write(addr, a);
                a = tmp;
                return 12;
            }
            case 0xCE: return execCE();
            case 0xCF: return execCF();

            case 0xD0: setBA(sub16(getBA(), fetch16())); return 12;
            case 0xD1: setHL(sub16(getHL(), fetch16())); return 12;
            case 0xD2: xw = sub16(xw, fetch16()); return 12;
            case 0xD3: yw = sub16(yw, fetch16()); return 12;

            case 0xD4: sub16(getBA(), fetch16()); return 12;
            case 0xD5: sub16(getHL(), fetch16()); return 12;
            case 0xD6: sub16(xw, fetch16()); return 12;
            case 0xD7: sub16(yw, fetch16()); return 12;

            case 0xD8: {
                int off = fetch8();
                int value = fetch8();
                int addr = nAddress(off);
                write(addr, and8(read(addr), value));
                return 20;
            }
            case 0xD9: {
                int off = fetch8();
                int value = fetch8();
                int addr = nAddress(off);
                write(addr, or8(read(addr), value));
                return 20;
            }
            case 0xDA: {
                int off = fetch8();
                int value = fetch8();
                int addr = nAddress(off);
                write(addr, xor8(read(addr), value));
                return 20;
            }
            case 0xDB: {
                int off = fetch8();
                int value = fetch8();
                sub8(read(nAddress(off)), value);
                return 16;
            }
            case 0xDC: {
                int off = fetch8();
                int value = fetch8();
                and8(read(nAddress(off)), value);
                return 16;
            }
            case 0xDD: {
                int off = fetch8();
                int value = fetch8();
                write(nAddress(off), value);
                return 16;
            }
            case 0xDE: a = (a & 0x0F) | (b << 4); b = (b & 0xF0); return 8;
            case 0xDF: b = a >> 4; a = a & 0x0F; return 8;

            // The primary page uses carry/zero conditions (C, NC, Z, NZ), unlike the 0xCE page.
            case 0xE0: return primaryCall(0);
            case 0xE1: return primaryCall(1);
            case 0xE2: return primaryCall(2);
            case 0xE3: return primaryCall(3);
            case 0xE4: return primaryJump(0);
            case 0xE5: return primaryJump(1);
            case 0xE6: return primaryJump(2);
            case 0xE7: return primaryJump(3);
            case 0xE8: return primaryCallWide(0);
            case 0xE9: return primaryCallWide(1);
            case 0xEA: return primaryCallWide(2);
            case 0xEB: return primaryCallWide(3);
            case 0xEC: return primaryJumpWide(0);
            case 0xED: return primaryJumpWide(1);
            case 0xEE: return primaryJumpWide(2);
            case 0xEF: return primaryJumpWide(3);

            case 0xF0: {
                int off = fetch8();
                callRelative(s8(off));
                return 20;
            }
            case 0xF1: {
                int off = fetch8();
                jumpRelative(s8(off));
                return 8;
            }
            case 0xF2: {
                int target = fetch16();
                callRelative(target);
                return 24;
            }
            case 0xF3: {
                int target = fetch16();
                jumpRelative(target);
                return 12;
            }
            case 0xF4: jumpAbsolute(getHL()); return 8;
            case 0xF5: {
                int off = fetch8();
                b = dec8(b);
                if (b != 0) {
                    jumpRelative(s8(off));
                }
                return 16;
            }
            case 0xF6: a = ((a << 4) | (a >> 4)) & 0xFF; return 8;
            case 0xF7: {
                int addr = hlAddress();
                int value = read(addr);
                write(addr, ((value << 4) | (value >> 4)) & 0xFF);
                return 12;
            }
            case 0xF8: ret(); return 16;
            case 0xF9: reti(); return 16;
            case 0xFA:
                ret();
                pc = (pc + 2) & 0xFFFF;
                return 16;
            case 0xFB: {
                int addr = ((i << 16) | fetch16());
                callIndirect(addr);
                return 20;
            }
            case 0xFC: {
                int vector = fetch8();
                callVector(vector);
                return 20;
            }
            case 0xFD: {
                int vector = fetch8();
                jumpVector(vector);
                return 8;
            }
            case 0xFE:
                throw new IOException("S1C88 CRASH opcode 0xfe at PC 0x"
                        + Integer.toHexString((pc - 1) & 0xFFFF));
            case 0xFF:
                return 8;
            default:
                throw new IOException("unknown S1C88 opcode 0x" + Integer.toHexString(op)
                        + " at PC 0x" + Integer.toHexString((pc - 1) & 0xFFFF));
        }
    }

    /** ALU ops 0x00-0x3F: group selects the operation, low bits select the operand. */
    private int alu(int group, int src) throws IOException {
        int operand;
        int addr = -1;
        int cycles = 8;
        switch (src) {
            case 0: operand = a; break;
            case 1: operand = b; break;
            case 2: operand = fetch8(); break;
            case 3: addr = hlAddress(); operand = read(addr); break;
            case 4:
                addr = nAddress(fetch8());
                operand = read(addr);
                cycles = 12;
                break;
            case 5:
                addr = (i << 16) | fetch16();
                operand = read(addr);
                cycles = 16;
                break;
            case 6: addr = xAddress(); operand = read(addr); break;
            default: addr = yAddress(); operand = read(addr); break;
        }
        switch (group) {
            case 0: a = add8(a, operand); break;
            case 1: a = adc8(a, operand); break;
            case 2: a = sub8(a, operand); break;
            case 3: a = sbc8(a, operand); break;
            case 4: a = and8(a, operand); break;
            case 5: a = or8(a, operand); break;
            case 6: sub8(a, operand); break;
            default: a = xor8(a, operand); break;
        }
        return cycles;
    }

    /**
     * MOV block 0x40-0x7F. {@code index = opcode - 0x40}; bits 5-3 pick the destination and bits
     * 2-0 select one of A, B, L, H, [N+#nn], [HL], [X], [Y]. Destinations 4-7 are the memory
     * forms [X], [HL], [Y], [N+#nn].
     */
    private int mov(int index) throws IOException {
        int dst = index >> 3;
        int src = index & 7;
        int value;
        if (src < 4) {
            value = src == 0 ? a : src == 1 ? b : src == 2 ? l : h;
        } else if (src == 4) {
            value = read(nAddress(fetch8()));
        } else if (src == 5) {
            value = read(hlAddress());
        } else if (src == 6) {
            value = read(xAddress());
        } else {
            value = read(yAddress());
        }

        if (dst < 4) {
            switch (dst) {
                case 0: a = value; break;
                case 1: b = value; break;
                case 2: l = value; break;
                default: h = value; break;
            }
        } else {
            int addr;
            switch (dst) {
                case 4: addr = xAddress(); break;
                case 5: addr = hlAddress(); break;
                case 6: addr = yAddress(); break;
                default: addr = nAddress(fetch8()); break;
            }
            write(addr, value);
        }

        boolean dstMem = dst >= 4;
        boolean srcMem = src >= 4;
        if (!dstMem && !srcMem) return 4;
        if (!dstMem) return src == 4 ? 12 : 8;
        if (!srcMem) return 8;
        return (dst == 7 || src == 4) ? 16 : 12;
    }

    // ------------------------------------------------------------------ branches

    /** Primary-page condition: 0 = carry, 1 = no carry, 2 = zero, 3 = no zero. */
    private boolean primaryCondition(int code) {
        switch (code) {
            case 0: return (f & FLAG_CARRY) != 0;
            case 1: return (f & FLAG_CARRY) == 0;
            case 2: return (f & FLAG_ZERO) != 0;
            default: return (f & FLAG_ZERO) == 0;
        }
    }

    /** Relative jump from the primary map (8-bit signed operand, 8 cycles). */
    private int primaryJump(int code) throws IOException {
        int off = fetch8();
        if (primaryCondition(code)) {
            jumpRelative(s8(off));
        }
        return 8;
    }

    private int primaryJumpWide(int code) throws IOException {
        int target = fetch16();
        if (primaryCondition(code)) {
            jumpRelative(target);
        }
        return 12;
    }

    private int primaryCall(int code) throws IOException {
        int off = fetch8();
        if (primaryCondition(code)) {
            callRelative(s8(off));
            return 20;
        }
        return 8;
    }

    private int primaryCallWide(int code) throws IOException {
        int target = fetch16();
        if (primaryCondition(code)) {
            callRelative(target);
            return 24;
        }
        return 12;
    }

    private int conditionalJump(int code) throws IOException {
        int off = fetch8();
        if (condition(code & 0x0F)) {
            jumpRelative(s8(off));
        }
        return 12;
    }

    private int conditionalCall(int code) throws IOException {
        int off = fetch8();
        if (condition(code & 0x0F)) {
            callRelative(s8(off));
        }
        return 12;
    }

    /**
     * Condition table shared by the {@code Jcc}/{@code CALLcc} pages.
     * <p>0: less (V!=S), 1: less-or-equal, 2: greater, 3: greater-or-equal, 4: overflow,
     * 5: no overflow, 6: positive, 7: negative, 8-11: E bit clear, 12-15: E bit set.
     */
    private boolean condition(int code) {
        boolean sign = (f & FLAG_SIGN) != 0;
        boolean overflow = (f & FLAG_OVERFLOW) != 0;
        boolean zero = (f & FLAG_ZERO) != 0;
        switch (code) {
            case 0: return sign != overflow;
            case 1: return sign != overflow || zero;
            case 2: return sign == overflow && !zero;
            case 3: return sign == overflow;
            case 4: return overflow;
            case 5: return !overflow;
            case 6: return !sign;
            case 7: return sign;
            case 8: return (e & 0x01) == 0;
            case 9: return (e & 0x02) == 0;
            case 10: return (e & 0x04) == 0;
            case 11: return (e & 0x08) == 0;
            case 12: return (e & 0x01) != 0;
            case 13: return (e & 0x02) != 0;
            case 14: return (e & 0x04) != 0;
            default: return (e & 0x08) != 0;
        }
    }

    // ------------------------------------------------------------------ 0xCE page

    private int execCE() throws IOException {
        int op = fetch8();

        // ALU against the indexed addressing forms.
        if (op < 0x40) {
            int group = op >> 3;
            int variant = op & 7;
            if (variant < 4) {
                int operand = read(indexedAddress(variant));
                switch (group) {
                    case 0: a = add8(a, operand); break;
                    case 1: a = adc8(a, operand); break;
                    case 2: a = sub8(a, operand); break;
                    case 3: a = sbc8(a, operand); break;
                    case 4: a = and8(a, operand); break;
                    case 5: a = or8(a, operand); break;
                    case 6: sub8(a, operand); break;
                    default: a = xor8(a, operand); break;
                }
                return 16;
            }
            int addr = hlAddress();
            int seconds;
            switch (variant) {
                case 4:
                    seconds = a;
                    write(addr, aluStore(group, read(addr), seconds));
                    return 16;
                case 5:
                    seconds = fetch8();
                    write(addr, aluStore(group, read(addr), seconds));
                    return 20;
                case 6:
                    seconds = read(xAddress());
                    write(addr, aluStore(group, read(addr), seconds));
                    return 20;
                default:
                    seconds = read(yAddress());
                    write(addr, aluStore(group, read(addr), seconds));
                    return 20;
            }
        }

        // MOV with indexed addressing.
        if (op >= 0x40 && op < 0x60) {
            int index = op - 0x40;
            int dst = index >> 3;
            int variant = index & 3;
            if ((dst & 1) == 0) {
                int value = read(indexedAddress(variant));
                switch (dst) {
                    case 0: a = value; break;
                    case 2: b = value; break;
                    case 4: l = value; break;
                    default: h = value; break;
                }
            } else {
                int value;
                switch (dst) {
                    case 1: value = a; break;
                    case 3: value = b; break;
                    case 5: value = l; break;
                    default: value = h; break;
                }
                write(indexedAddress(variant), value);
            }
            return 16;
        }

        switch (op) {
            case 0x60: {
                int value = read(indexedAddress(0));
                write(hlAddress(), value);
                return 20;
            }
            case 0x61: {
                int value = read(indexedAddress(1));
                write(hlAddress(), value);
                return 20;
            }
            case 0x62: {
                int value = read(indexedAddress(2));
                write(hlAddress(), value);
                return 20;
            }
            case 0x63: {
                int value = read(indexedAddress(3));
                write(hlAddress(), value);
                return 20;
            }
            case 0x64: setBA(adc16(getBA(), fetch16())); return 16;
            case 0x65: setHL(adc16(getHL(), fetch16())); return 16;
            case 0x66: setBA(adc16(getBA(), (fetch8() << 8) | l)); return 24;
            case 0x67: setHL(adc16(getHL(), (fetch8() << 8) | l)); return 24;

            case 0x68: {
                int value = read(indexedAddress(0));
                write(xAddress(), value);
                return 20;
            }
            case 0x69: {
                int value = read(indexedAddress(1));
                write(xAddress(), value);
                return 20;
            }
            case 0x6A: {
                int value = read(indexedAddress(2));
                write(xAddress(), value);
                return 20;
            }
            case 0x6B: {
                int value = read(indexedAddress(3));
                write(xAddress(), value);
                return 20;
            }
            case 0x6C: sp = add16(sp, fetch16()); return 16;
            case 0x6D: {
                // Reverse-engineered "multiply offset by 3" helper. Kept for compatibility.
                int value = fetch8();
                setHL(add16(xw, (value << 4) * 3 + ((value & 0x08) >> 3)));
                f &= ~FLAG_CARRY;
                return 40;
            }
            case 0x6E: sp = add16(sp, (fetch8() << 8) | l); return 16;
            case 0x6F: {
                setHL(add16(xw, (l << 4) * 3 + ((l & 0x08) >> 3)));
                f &= ~FLAG_CARRY;
                return 40;
            }

            case 0x70:
            case 0x71:
                fetch8();
                return 64;
            case 0x72:
            case 0x73:
                return 64;
            case 0x74: {
                int value = read(indexedAddress(0));
                a = value;
                return 64;
            }
            case 0x75: {
                int value = read(indexedAddress(1));
                l = value;
                return 64;
            }
            case 0x76: {
                int value = read(indexedAddress(2));
                a = value;
                return 64;
            }
            case 0x77: {
                int value = read(indexedAddress(3));
                l = value;
                return 64;
            }
            case 0x78: {
                int value = read(indexedAddress(0));
                write(yAddress(), value);
                return 20;
            }
            case 0x79: {
                int value = read(indexedAddress(1));
                write(yAddress(), value);
                return 20;
            }
            case 0x7A: {
                int value = read(indexedAddress(2));
                write(yAddress(), value);
                return 20;
            }
            case 0x7B: {
                int value = read(indexedAddress(3));
                write(yAddress(), value);
                return 20;
            }
            case 0x7C:
            case 0x7D:
                fetch8();
                return 16;
            case 0x7E:
            case 0x7F:
                return 16;
            default:
                break;
        }

        // Shifts and rotates 0x80-0x9F, unary 0xA0-0xA7.
        if (op >= 0x80 && op < 0xA8) {
            int group = (op - 0x80) >> 2;
            int variant = op & 3;
            if (variant < 2) {
                int value = variant == 0 ? a : b;
                value = shiftValue(group, value);
                if (variant == 0) a = value; else b = value;
                return 12;
            }
            int addr = variant == 2 ? nAddress(fetch8()) : hlAddress();
            int value = shiftValue(group, read(addr));
            write(addr, value);
            return variant == 2 ? 20 : 16;
        }

        switch (op) {
            case 0xA8: setBA(s8(a)); return 12;
            case 0xA9: return 8;
            case 0xAA: return 12;
            case 0xAB:
            case 0xAC:
            case 0xAD:
                throw new IOException("undefined S1C88 opcode 0xce 0x" + Integer.toHexString(op)
                        + " at PC 0x" + Integer.toHexString((pc - 1) & 0xFFFF));
            case 0xAE: status = STATUS_HALT; return 8;
            case 0xAF: status = STATUS_STOP; return 8;

            case 0xB0: b = and8(b, fetch8()); return 12;
            case 0xB1: l = and8(l, fetch8()); return 12;
            case 0xB2: h = and8(h, fetch8()); return 12;
            case 0xB3: h = v; return 12;
            case 0xB4: b = or8(b, fetch8()); return 12;
            case 0xB5: l = or8(l, fetch8()); return 12;
            case 0xB6: h = or8(h, fetch8()); return 12;
            case 0xB7: xi = v; return 12;
            case 0xB8: b = xor8(b, fetch8()); return 12;
            case 0xB9: l = xor8(l, fetch8()); return 12;
            case 0xBA: h = xor8(h, fetch8()); return 12;
            case 0xBB: yi = v; return 12;
            case 0xBC: sub8(b, fetch8()); return 12;
            case 0xBD: sub8(l, fetch8()); return 12;
            case 0xBE: sub8(h, fetch8()); return 12;
            case 0xBF: sub8(n >> 8, fetch8()); return 12;

            case 0xC0: a = n >> 8; return 8;
            case 0xC1: a = f; return 8;
            case 0xC2: n = (a << 8) | (n & 0xFF); return 8;
            case 0xC3: f = a; updateMasterIrq(); return 8;
            case 0xC4: setU(fetch8()); return 16;
            case 0xC5: i = fetch8(); return 12;
            case 0xC6: xi = fetch8(); return 12;
            case 0xC7: yi = fetch8(); return 12;
            case 0xC8: a = v; return 8;
            case 0xC9: a = i; return 8;
            case 0xCA: a = xi; return 8;
            case 0xCB: a = yi; return 8;
            case 0xCC: setU(a); return 8;
            case 0xCD: i = a; return 8;
            case 0xCE: xi = a; return 8;
            case 0xCF: yi = a; return 8;

            case 0xD0: a = read(fetch16()); return 20;
            case 0xD1: b = read(fetch16()); return 20;
            case 0xD2: l = read(fetch16()); return 20;
            case 0xD3: h = read(fetch16()); return 20;
            case 0xD4: write(fetch16(), a); return 20;
            case 0xD5: write(fetch16(), b); return 20;
            case 0xD6: write(fetch16(), l); return 20;
            case 0xD7: write(fetch16(), h); return 20;
            case 0xD8: {
                int res = (l * a) & 0xFFFF;
                f &= SAVE_NUL;
                if (res == 0) f |= FLAG_ZERO;
                if ((res & 0x8000) != 0) f |= FLAG_SIGN;
                setHL(res);
                return 48;
            }
            case 0xD9:
                divHlA();
                return 52;
            case 0xDA:
            case 0xDB:
            case 0xDE:
            case 0xDF:
                // Documented as "unimplemented" by the reference emulator: consume the immediate.
                return execSPCE();
            case 0xDC:
                throw new IOException("undefined S1C88 opcode 0xce 0xdc at PC 0x"
                        + Integer.toHexString((pc - 1) & 0xFFFF));
            case 0xDD:
                return 16;
            default:
                break;
        }

        // Conditional jumps 0xE0-0xEF and calls 0xF0-0xFF.
        if (op >= 0xE0) {
            int code = op & 0x0F;
            if (op < 0xF0) {
                return conditionalJump(code);
            }
            return conditionalCall(code);
        }

        throw new IOException("unknown S1C88 opcode 0xce 0x" + Integer.toHexString(op)
                + " at PC 0x" + Integer.toHexString((pc - 1) & 0xFFFF));
    }

    /** Computes the address for the four CE indexed modes: [X+ss], [Y+ss], [X+L], [Y+L]. */
    private int indexedAddress(int variant) throws IOException {
        switch (variant) {
            case 0: return (xi << 16) | ((xw + s8(fetch8())) & 0xFFFF);
            case 1: return (yi << 16) | ((yw + s8(fetch8())) & 0xFFFF);
            case 2: return (xi << 16) | ((xw + s8(l)) & 0xFFFF);
            default: return (yi << 16) | ((yw + s8(l)) & 0xFFFF);
        }
    }

    /** Store forms of the CE ALU ops; CMP (group 6) does not write back. */
    private int aluStore(int group, int current, int operand) {
        switch (group) {
            case 0: return add8(current, operand);
            case 1: return adc8(current, operand);
            case 2: return sub8(current, operand);
            case 3: return sbc8(current, operand);
            case 4: return and8(current, operand);
            case 5: return or8(current, operand);
            case 6:
                sub8(current, operand);
                return current;
            default: return xor8(current, operand);
        }
    }

    private int shiftValue(int group, int value) {
        switch (group) {
            case 0: return sal(value);
            case 1: return shl(value);
            case 2: return sar(value);
            case 3: return shr(value);
            case 4: return rolc(value);
            case 5: return rol(value);
            case 6: return rorc(value);
            default: return ror(value);
        }
    }

    /** HL / A, quotient in L, remainder in H. */
    private void divHlA() {
        f &= SAVE_NUL;
        if (a == 0) {
            return;
        }
        int dividend = getHL();
        int quotient = dividend / a;
        if (quotient < 256) {
            h = dividend % a;
            l = quotient & 0xFF;
            if (l == 0) f |= FLAG_ZERO;
            if ((l & 0x80) != 0) f |= FLAG_SIGN;
        } else {
            f |= FLAG_OVERFLOW | FLAG_SIGN;
        }
    }

    // ------------------------------------------------------------------ 0xCF page

    private int execCF() throws IOException {
        int op = fetch8();

        // 16-bit ALU on the register pairs. 0x10-0x17, 0x3C-0x3F and the 0x30-0x37 block are
        // duplicate ("star") encodings that the reference emulator maps onto the same operations.
        if (op < 0x40) {
            int block = op >> 4;
            int low = op & 0x0F;
            int operand = (low & 3) == 0 ? getBA() : (low & 3) == 1 ? getHL()
                    : (low & 3) == 2 ? xw : yw;
            if (block == 0 || block == 1) {
                if (low == 0x08 || low == 0x09 || low == 0x0A || low == 0x0B) {
                    sub16(getBA(), operand);
                } else if ((low & 0x0C) == 0x0C) {
                    setBA(sbc16(getBA(), operand));
                } else if ((low & 0x04) != 0) {
                    setBA(adc16(getBA(), operand));
                } else {
                    setBA(add16(getBA(), operand));
                }
                return 8;
            }
            if (block == 2 || block == 3) {
                if (low == 0x08 || low == 0x09 || low == 0x0A || low == 0x0B) {
                    sub16(getHL(), operand);
                } else if ((low & 0x0C) == 0x0C) {
                    setHL(sbc16(getHL(), operand));
                } else if ((low & 0x04) != 0) {
                    setHL(adc16(getHL(), operand));
                } else {
                    setHL(add16(getHL(), operand));
                }
                return 8;
            }
        }

        switch (op) {
            case 0x40: xw = add16(xw, getBA()); return 8;
            case 0x41: xw = add16(xw, getHL()); return 8;
            case 0x42: yw = add16(yw, getBA()); return 8;
            case 0x43: yw = add16(yw, getHL()); return 8;
            case 0x44: sp = add16(sp, getBA()); return 8;
            case 0x45: sp = add16(sp, getHL()); return 8;
            case 0x46:
            case 0x47:
                throw undefinedCf(op);
            case 0x48: xw = sub16(xw, getBA()); return 8;
            case 0x49: xw = sub16(xw, getHL()); return 8;
            case 0x4A: yw = sub16(yw, getBA()); return 8;
            case 0x4B: yw = sub16(yw, getHL()); return 8;
            case 0x4C: sp = sub16(sp, getBA()); return 8;
            case 0x4D: sp = sub16(sp, getHL()); return 8;
            case 0x4E:
            case 0x4F:
                throw undefinedCf(op);
            case 0x50: xw = add16(xw, getBA()); return 8;
            case 0x51: xw = add16(xw, getHL()); return 8;
            case 0x52: yw = add16(yw, getBA()); return 8;
            case 0x53: yw = add16(yw, getHL()); return 8;
            case 0x54: sp = add16(sp, getBA()); return 8;
            case 0x55: sp = add16(sp, getHL()); return 8;
            case 0x56:
            case 0x57:
                throw undefinedCf(op);
            case 0x58: xw = sub16(xw, getBA()); return 8;
            case 0x59: xw = sub16(xw, getHL()); return 8;
            case 0x5A: yw = sub16(yw, getBA()); return 8;
            case 0x5B: yw = sub16(yw, getHL()); return 8;
            case 0x5C: sub16(sp, getBA()); return 8;
            case 0x5D: sub16(sp, getHL()); return 8;
            case 0x5E:
            case 0x5F:
                throw undefinedCf(op);

            case 0x60: setBA(adc16(getBA(), fetch16())); return 12;
            case 0x61: setHL(adc16(getHL(), fetch16())); return 12;
            case 0x62: setBA(sbc16(getBA(), fetch16())); return 12;
            case 0x63: setHL(sbc16(getHL(), fetch16())); return 12;

            case 0x64:
            case 0x65:
            case 0x66:
            case 0x67:
            case 0x69:
            case 0x6B:
            case 0x6D:
            case 0x6F:
                throw undefinedCf(op);
            case 0x68: sp = add16(sp, fetch16()); return 12;
            case 0x6A: sp = sub16(sp, fetch16()); return 12;
            case 0x6C: sub16(sp, fetch16()); return 12;
            case 0x6E: sp = fetch16(); return 12;

            case 0x70: {
                int addr = (sp + s8(fetch8())) & 0xFFFF;
                a = read(addr);
                b = read(addr + 1);
                return 24;
            }
            case 0x71: {
                int addr = (sp + s8(fetch8())) & 0xFFFF;
                l = read(addr);
                h = read(addr + 1);
                return 24;
            }
            case 0x72: {
                int addr = (sp + s8(fetch8())) & 0xFFFF;
                xw = read(addr) | (read(addr + 1) << 8);
                return 24;
            }
            case 0x73: {
                int addr = (sp + s8(fetch8())) & 0xFFFF;
                yw = read(addr) | (read(addr + 1) << 8);
                return 24;
            }
            case 0x74: {
                int addr = (sp + s8(fetch8())) & 0xFFFF;
                write16(addr, getBA());
                return 24;
            }
            case 0x75: {
                int addr = (sp + s8(fetch8())) & 0xFFFF;
                write16(addr, getHL());
                return 24;
            }
            case 0x76: {
                int addr = (sp + s8(fetch8())) & 0xFFFF;
                write16(addr, xw);
                return 24;
            }
            case 0x77: {
                int addr = (sp + s8(fetch8())) & 0xFFFF;
                write16(addr, yw);
                return 24;
            }
            case 0x78: {
                int addr = (i << 16) | fetch16();
                sp = read(addr) | (read(addr + 1) << 8);
                return 24;
            }
            case 0x79:
            case 0x7A:
            case 0x7B:
                return execSPCF();
            case 0x7C: {
                int addr = (i << 16) | fetch16();
                write16(addr, sp);
                return 24;
            }
            case 0x7D:
            case 0x7E:
            case 0x7F:
            case 0x80: case 0x81: case 0x82: case 0x83:
            case 0x84: case 0x85: case 0x86: case 0x87:
            case 0x88: case 0x89: case 0x8A: case 0x8B:
            case 0x8C: case 0x8D: case 0x8E: case 0x8F:
            case 0x90: case 0x91: case 0x92: case 0x93:
            case 0x94: case 0x95: case 0x96: case 0x97:
            case 0x98: case 0x99: case 0x9A: case 0x9B:
            case 0x9C: case 0x9D: case 0x9E: case 0x9F:
            case 0xA0: case 0xA1: case 0xA2: case 0xA3:
            case 0xA4: case 0xA5: case 0xA6: case 0xA7:
            case 0xA8: case 0xA9: case 0xAA: case 0xAB:
            case 0xAC: case 0xAD: case 0xAE: case 0xAF:
                return execSPCF();

            case 0xB0: push(a); return 12;
            case 0xB1: push(b); return 12;
            case 0xB2: push(l); return 12;
            case 0xB3: push(h); return 12;
            case 0xB4: a = pop(); return 12;
            case 0xB5: b = pop(); return 12;
            case 0xB6: l = pop(); return 12;
            case 0xB7: h = pop(); return 12;
            case 0xB8: {
                push(b);
                push(a);
                push(h);
                push(l);
                push((xw >> 8) & 0xFF);
                push(xw & 0xFF);
                push((yw >> 8) & 0xFF);
                push(yw & 0xFF);
                push(n >> 8);
                return 48;
            }
            case 0xB9: {
                push(b);
                push(a);
                push(h);
                push(l);
                push((xw >> 8) & 0xFF);
                push(xw & 0xFF);
                push((yw >> 8) & 0xFF);
                push(yw & 0xFF);
                push(n >> 8);
                push(i);
                push(xi);
                push(yi);
                return 60;
            }
            case 0xBA:
            case 0xBB:
                return execSPCF();
            case 0xBC: {
                n = (pop() << 8) | (n & 0xFF);
                yw = pop();
                yw |= pop() << 8;
                xw = pop();
                xw |= pop() << 8;
                l = pop();
                h = pop();
                a = pop();
                b = pop();
                return 44;
            }
            case 0xBD: {
                yi = pop();
                xi = pop();
                i = pop();
                n = (pop() << 8) | (n & 0xFF);
                yw = pop();
                yw |= pop() << 8;
                xw = pop();
                xw |= pop() << 8;
                l = pop();
                h = pop();
                a = pop();
                b = pop();
                return 56;
            }
            case 0xBE:
            case 0xBF:
                return execSPCF();

            case 0xC0: {
                int addr = hlAddress();
                a = read(addr);
                b = read(addr + 1);
                return 20;
            }
            case 0xC1: {
                int addr = hlAddress();
                l = read(addr);
                h = read(addr + 1);
                return 20;
            }
            case 0xC2: xw = read(hlAddress()) | (read(hlAddress() + 1) << 8); return 20;
            case 0xC3: yw = read(hlAddress()) | (read(hlAddress() + 1) << 8); return 20;
            case 0xC4: write16(hlAddress(), getBA()); return 20;
            case 0xC5: write16(hlAddress(), getHL()); return 20;
            case 0xC6: write16(hlAddress(), xw); return 20;
            case 0xC7: write16(hlAddress(), yw); return 20;
            case 0xC8:
            case 0xC9:
            case 0xCA:
            case 0xCB:
            case 0xCC:
            case 0xCD:
            case 0xCE:
            case 0xCF:
                b = v;
                return 12;

            case 0xD0: {
                int addr = xAddress();
                a = read(addr);
                b = read(addr + 1);
                return 20;
            }
            case 0xD1: {
                int addr = xAddress();
                l = read(addr);
                h = read(addr + 1);
                return 20;
            }
            case 0xD2: xw = read(xAddress()) | (read(xAddress() + 1) << 8); return 20;
            case 0xD3: yw = read(xAddress()) | (read(xAddress() + 1) << 8); return 20;
            case 0xD4: write16(xAddress(), getBA()); return 20;
            case 0xD5: write16(xAddress(), getHL()); return 20;
            case 0xD6: write16(xAddress(), xw); return 20;
            case 0xD7: write16(xAddress(), yw); return 20;
            case 0xD8: {
                int addr = yAddress();
                a = read(addr);
                b = read(addr + 1);
                return 20;
            }
            case 0xD9: {
                int addr = yAddress();
                l = read(addr);
                h = read(addr + 1);
                return 20;
            }
            case 0xDA: xw = read(yAddress()) | (read(yAddress() + 1) << 8); return 20;
            case 0xDB: yw = read(yAddress()) | (read(yAddress() + 1) << 8); return 20;
            case 0xDC: write16(yAddress(), getBA()); return 20;
            case 0xDD: write16(yAddress(), getHL()); return 20;
            case 0xDE: write16(yAddress(), xw); return 20;
            case 0xDF: write16(yAddress(), yw); return 20;

            case 0xE0: return 8;
            case 0xE1: setBA(getHL()); return 8;
            case 0xE2: setBA(xw); return 8;
            case 0xE3: setBA(yw); return 8;
            case 0xE4: setHL(getBA()); return 8;
            case 0xE5: return 8;
            case 0xE6: setHL(xw); return 8;
            case 0xE7: setHL(yw); return 8;
            case 0xE8: xw = getBA(); return 8;
            case 0xE9: xw = getHL(); return 8;
            case 0xEA: return 8;
            case 0xEB: xw = yw; return 8;
            case 0xEC: yw = getBA(); return 8;
            case 0xED: yw = getHL(); return 8;
            case 0xEE: yw = xw; return 8;
            case 0xEF: return 8;
            case 0xF0: sp = getBA(); return 8;
            case 0xF1: sp = getHL(); return 8;
            case 0xF2: sp = xw; return 8;
            case 0xF3: sp = yw; return 8;
            case 0xF4: setHL(sp); return 8;
            case 0xF5: setHL(pc); return 8;
            case 0xF6: xi = v; return 12;
            case 0xF7: yi = v; return 12;
            case 0xF8: setBA(sp); return 8;
            case 0xF9: setBA(pc); return 8;
            case 0xFA: xw = sp; return 8;
            case 0xFB:
            case 0xFC:
                return 12;
            case 0xFD: a = e; return 12;
            case 0xFE: yw = sp; return 8;
            case 0xFF: return 64;
            default:
                throw new IOException("unknown S1C88 opcode 0xcf 0x" + Integer.toHexString(op)
                        + " at PC 0x" + Integer.toHexString((pc - 1) & 0xFFFF));
        }
    }

    private IOException undefinedCf(int op) {
        return new IOException("undefined S1C88 opcode 0xcf 0x" + Integer.toHexString(op)
                + " at PC 0x" + Integer.toHexString((pc - 1) & 0xFFFF));
    }

    /**
     * Double-prefixed "SP" page. Several encodings are documented by the reference emulator as
     * crash/unstable; those throw so a buggy ROM cannot run on silently. The rest are aliases of
     * 16-bit increment/decrement and constant-load helpers.
     */
    private int execSPCE() throws IOException {
        fetch8();
        return 64;
    }

    private int execSPCF() throws IOException {
        int op = fetch8();
        if (op < 0x20) {
            int step = (op & 0x08) != 0 ? 1 : -1;
            boolean conditional = (op & 0x04) != 0;
            boolean noStore = (op & 0x18) == 0x18;
            if (!conditional || (f & FLAG_CARRY) == 0) {
                if (noStore) {
                    inc16(getBA());
                } else {
                    setBA(step > 0 ? inc16(getBA()) : dec16(getBA()));
                }
            }
            return 16;
        }
        if (op < 0x40) {
            int step = (op & 0x08) != 0 ? 1 : -1;
            boolean conditional = (op & 0x04) != 0;
            boolean noStore = (op & 0x18) == 0x18;
            if (!conditional || (f & FLAG_CARRY) == 0) {
                if (noStore) {
                    inc16(getHL());
                } else {
                    setHL(step > 0 ? inc16(getHL()) : dec16(getHL()));
                }
            }
            return 16;
        }
        switch (op) {
            case 0x40:
            case 0x50: xw = dec16(xw); return 16;
            case 0x41:
            case 0x51: xw = dec16(xw); return 16;
            case 0x42:
            case 0x52: xw = dec16(xw); return 16;
            case 0x43:
            case 0x53: xw = dec16(xw); return 16;
            case 0x44:
            case 0x54: sp = dec16(sp); return 16;
            case 0x45:
            case 0x55: sp = dec16(sp); return 16;
            case 0x48:
            case 0x58: xw = inc16(xw); return 16;
            case 0x49:
            case 0x59: xw = inc16(xw); return 16;
            case 0x4A:
            case 0x5A: xw = inc16(xw); return 16;
            case 0x4B:
            case 0x5B: xw = inc16(xw); return 16;
            case 0x4C:
            case 0x5C: sp = inc16(sp); return 16;
            case 0x4D:
            case 0x5D: sp = inc16(sp); return 16;
            case 0x70: setBA(0x4D00 | v); return 24;
            case 0x71: setHL(0x4D00 | v); return 24;
            case 0x72: xw = 0x4D00 | v; return 24;
            case 0x73: yw = 0x4D00 | v; return 24;
            case 0x74:
            case 0x75:
            case 0x76:
            case 0x77: return 24;
            case 0xB0:
            case 0xB1:
            case 0xB2:
            case 0xB3: return 12;
            case 0xC0: setBA(0x2000 | v); return 20;
            case 0xC1: setHL(0x2000 | v); return 20;
            case 0xC2: xw = 0x2000 | v; return 20;
            case 0xC3: yw = 0x2000 | v; return 20;
            case 0xD0: setBA(0x2000 | v); return 20;
            case 0xD1: setHL(0x2000 | v); return 20;
            case 0xD2: xw = 0x2000 | v; return 20;
            case 0xD3: yw = v; return 20;
            default:
                throw new IOException("undefined S1C88 SP opcode 0x" + Integer.toHexString(op)
                        + " at PC 0x" + Integer.toHexString((pc - 1) & 0xFFFF));
        }
    }
}
