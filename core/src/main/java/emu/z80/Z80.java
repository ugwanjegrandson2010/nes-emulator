package emu.z80;

/**
 * Zilog Z80 CPU interpreter: the base instruction set, CB, ED and DD/FD prefixes.
 *
 * <p>The undocumented DDCB/FDCB "res/set/bit on (IX+d) with register result" forms are decoded
 * as their documented (IX+d) counterparts, which is all Master System software relies on. The
 * undocumented X and Y flags are maintained where the published tables define them.</p>
 */
public final class Z80 {

    public interface Bus {
        int read(int address);

        void write(int address, int value);

        int ioRead(int port);

        void ioWrite(int port, int value);
    }

    public static final int S = 0x80;
    public static final int Z = 0x40;
    public static final int Y = 0x20;
    public static final int H = 0x10;
    public static final int X = 0x08;
    public static final int P = 0x04;
    public static final int N = 0x02;
    public static final int C = 0x01;

    private static final int[] PARITY = new int[256];

    static {
        for (int v = 0; v < 256; v++) {
            int bits = Integer.bitCount(v);
            PARITY[v] = (bits & 1) == 0 ? P : 0;
        }
    }

    public int a, b, c, d, e, h, l, f;
    public int a2, b2, c2, d2, e2, h2, l2, f2;
    public int ix, iy, sp, pc;
    public int i, r;
    public int iff1, iff2, im;
    public boolean halted;
    public long cycles;
    public boolean irqLine;
    /** Vector supplied by the device (0xFF means "use the data bus value", i.e. 0xFF). */
    public int irqVector = 0xFF;

    private Bus bus;
    private int prefix;
    private int disp;
    private int eiPending;
    private int cyclesThisStep;

    public Z80(Bus bus) {
        this.bus = bus;
        reset();
    }

    public void reset() {
        a = b = c = d = e = h = l = f = 0;
        a2 = b2 = c2 = d2 = e2 = h2 = l2 = f2 = 0;
        ix = iy = 0;
        sp = 0xDFF0;
        pc = 0;
        i = r = 0;
        iff1 = iff2 = 0;
        im = 1;
        halted = false;
        irqLine = false;
        cycles = 0;
        prefix = 0;
        disp = 0;
        eiPending = 0;
    }

    // ---------------------------------------------------------------- registers

    private int hl() {
        return prefix == 0xDD ? ix : prefix == 0xFD ? iy : ((h << 8) | l);
    }

    private void setHl(int value) {
        value &= 0xFFFF;
        if (prefix == 0xDD) {
            ix = value;
        } else if (prefix == 0xFD) {
            iy = value;
        } else {
            h = value >> 8;
            l = value & 0xFF;
        }
    }

    private int reg(int index) {
        switch (index) {
            case 0: return b;
            case 1: return c;
            case 2: return d;
            case 3: return e;
            case 4:
                if (prefix == 0xDD) return (ix >> 8) & 0xFF;
                if (prefix == 0xFD) return (iy >> 8) & 0xFF;
                return h;
            case 5:
                if (prefix == 0xDD) return ix & 0xFF;
                if (prefix == 0xFD) return iy & 0xFF;
                return l;
            case 6:
                return bus.read(hl() + disp & 0xFFFF);
            default:
                return a;
        }
    }

    private void setReg(int index, int value) {
        value &= 0xFF;
        switch (index) {
            case 0: b = value; break;
            case 1: c = value; break;
            case 2: d = value; break;
            case 3: e = value; break;
            case 4:
                if (prefix == 0xDD) ix = (ix & 0x00FF) | (value << 8);
                else if (prefix == 0xFD) iy = (iy & 0x00FF) | (value << 8);
                else h = value;
                break;
            case 5:
                if (prefix == 0xDD) ix = (ix & 0xFF00) | value;
                else if (prefix == 0xFD) iy = (iy & 0xFF00) | value;
                else l = value;
                break;
            case 6: bus.write(hl() + disp & 0xFFFF, value); break;
            default: a = value; break;
        }
    }

    private int rp(int index) {
        switch (index) {
            case 0: return (b << 8) | c;
            case 1: return (d << 8) | e;
            case 2: return hl();
            default: return sp;
        }
    }

    private void setRp(int index, int value) {
        value &= 0xFFFF;
        switch (index) {
            case 0: b = value >> 8; c = value & 0xFF; break;
            case 1: d = value >> 8; e = value & 0xFF; break;
            case 2: setHl(value); break;
            default: sp = value; break;
        }
    }

    private int fetch() {
        int value = bus.read(pc);
        pc = (pc + 1) & 0xFFFF;
        return value;
    }

    private int fetch16() {
        int lo = fetch();
        return lo | (fetch() << 8);
    }

    // ---------------------------------------------------------------- flags

    private void logicFlags(int value) {
        f = (value & (S | X | Y)) | (value == 0 ? Z : 0) | PARITY[value & 0xFF];
    }

    private int incResult(int value) {
        int result = (value + 1) & 0xFF;
        f = (f & C) | (result & (S | X | Y)) | (result == 0 ? Z : 0)
                | ((result & 0x0F) == 0 ? H : 0) | (result == 0x80 ? P : 0);
        return result;
    }

    private int decResult(int value) {
        int result = (value - 1) & 0xFF;
        f = (f & C) | (result & (S | X | Y)) | (result == 0 ? Z : 0)
                | ((result & 0x0F) == 0x0F ? H : 0) | (result == 0x7F ? P : 0) | N;
        return result;
    }

    private void add8(int value) {
        int carry = f & C;
        int sum = a + value + carry;
        int result = sum & 0xFF;
        int overflow = ((~(a ^ value)) & (a ^ result) & 0x80) != 0 ? P : 0;
        int half = (((a & 0x0F) + (value & 0x0F) + carry) > 0x0F) ? H : 0;
        a = result;
        f = (result & (S | X | Y)) | (result == 0 ? Z : 0) | half | overflow
                | (sum > 0xFF ? C : 0);
    }

    private void adc8(int value) {
        add8(value);
    }

    private void sub8(int value) {
        int carry = f & C;
        int result = (a - value - carry) & 0xFF;
        int overflow = (((a ^ value) & (a ^ result) & 0x80) != 0) ? P : 0;
        int half = (((a & 0x0F) - (value & 0x0F) - carry) < 0) ? H : 0;
        int borrow = ((a - value - carry) < 0) ? C : 0;
        a = result;
        f = (result & (S | X | Y)) | (result == 0 ? Z : 0) | half | overflow | N | borrow;
    }

    private void cp8(int value) {
        int carry = f & C;
        int result = (a - value - carry) & 0xFF;
        int overflow = (((a ^ value) & (a ^ result) & 0x80) != 0) ? P : 0;
        int half = (((a & 0x0F) - (value & 0x0F) - carry) < 0) ? H : 0;
        int borrow = ((a - value - carry) < 0) ? C : 0;
        f = (result & S) | (result == 0 ? Z : 0) | (value & (X | Y)) | half | overflow | N | borrow;
    }

    private void and8(int value) {
        a &= value;
        f = (a & (S | X | Y)) | (a == 0 ? Z : 0) | H | PARITY[a];
    }

    private void xor8(int value) {
        a ^= value;
        f = (a & (S | X | Y)) | (a == 0 ? Z : 0) | PARITY[a];
    }

    private void or8(int value) {
        a |= value;
        f = (a & (S | X | Y)) | (a == 0 ? Z : 0) | PARITY[a];
    }

    private int alu(int operation, int value) {
        switch (operation) {
            case 0: add8(value); break;
            case 1: adc8(value); break;
            case 2: sub8(value); break;
            case 3: sub8(value); break;      // SBC: carry already folded into sub8
            case 4: and8(value); break;
            case 5: xor8(value); break;
            case 6: or8(value); break;
            default: cp8(value); break;
        }
        return value;
    }

    private void add16(int value) {
        int base = hl();
        int sum = base + value;
        int result = sum & 0xFFFF;
        int half = (((base & 0x0FFF) + (value & 0x0FFF)) > 0x0FFF) ? H : 0;
        setHl(result);
        f = (f & (S | Z | P)) | ((result >> 8) & (X | Y)) | half | (sum > 0xFFFF ? C : 0);
    }

    private void adc16(int value) {
        int base = hl();
        int carry = f & C;
        int sum = base + value + carry;
        int result = sum & 0xFFFF;
        int half = (((base & 0x0FFF) + (value & 0x0FFF) + carry) > 0x0FFF) ? H : 0;
        int overflow = ((~(base ^ value)) & (base ^ result) & 0x8000) != 0 ? P : 0;
        setHl(result);
        f = ((result >> 8) & (S | X | Y)) | (result == 0 ? Z : 0) | half | overflow
                | (sum > 0xFFFF ? C : 0);
    }

    private void sbc16(int value) {
        int base = hl();
        int carry = f & C;
        int diff = base - value - carry;
        int result = diff & 0xFFFF;
        int half = (((base & 0x0FFF) - (value & 0x0FFF) - carry) < 0) ? H : 0;
        int overflow = (((base ^ value) & (base ^ result) & 0x8000) != 0) ? P : 0;
        setHl(result);
        f = ((result >> 8) & (S | X | Y)) | (result == 0 ? Z : 0) | half | overflow | N
                | (diff < 0 ? C : 0);
    }

    private int condition(int index) {
        switch (index) {
            case 0: return (f & Z) == 0 ? 1 : 0;
            case 1: return (f & Z) != 0 ? 1 : 0;
            case 2: return (f & C) == 0 ? 1 : 0;
            case 3: return (f & C) != 0 ? 1 : 0;
            case 4: return (f & P) == 0 ? 1 : 0;
            case 5: return (f & P) != 0 ? 1 : 0;
            case 6: return (f & S) == 0 ? 1 : 0;
            default: return (f & S) != 0 ? 1 : 0;
        }
    }

    private void push16(int value) {
        sp = (sp - 1) & 0xFFFF;
        bus.write(sp, (value >> 8) & 0xFF);
        sp = (sp - 1) & 0xFFFF;
        bus.write(sp, value & 0xFF);
    }

    private int pop16() {
        int lo = bus.read(sp);
        sp = (sp + 1) & 0xFFFF;
        int hi = bus.read(sp);
        sp = (sp + 1) & 0xFFFF;
        return lo | (hi << 8);
    }

    // ---------------------------------------------------------------- interrupts

    /** Accepts a maskable interrupt if one is pending and enabled. Returns true when serviced. */
    public boolean acceptInterrupt() {
        if (!irqLine || iff1 == 0) {
            return false;
        }
        if (eiPending > 0) {
            return false;
        }
        halted = false;
        iff1 = iff2 = 0;
        push16(pc);
        if (im == 2) {
            int vector = (i << 8) | (irqVector & 0xFF);
            int lo = bus.read(vector);
            int hi = bus.read((vector + 1) & 0xFFFF);
            pc = lo | (hi << 8);
            cycles += 19;
        } else if (im == 1) {
            pc = 0x0038;
            cycles += 13;
        } else {
            pc = irqVector & 0xFF;
            cycles += 13;
        }
        return true;
    }

    public void nmi() {
        halted = false;
        iff1 = 0;
        push16(pc);
        pc = 0x0066;
        cycles += 11;
    }

    // ---------------------------------------------------------------- execution

    /** Executes one instruction (or services one interrupt) and returns the cycles consumed. */
    public int step() {
        long before = cycles;
        if (eiPending > 0) {
            eiPending--;
        }
        if (halted) {
            r = (r & 0x80) | ((r + 1) & 0x7F);
            if (!acceptInterrupt()) {
                cycles += 4;
            }
            return (int) (cycles - before);
        }
        if (acceptInterrupt()) {
            r = (r & 0x80) | ((r + 1) & 0x7F);
            return (int) (cycles - before);
        }
        r = (r & 0x80) | ((r + 1) & 0x7F);
        prefix = 0;
        disp = 0;
        int opcode = fetch();
        if (opcode == 0xDD || opcode == 0xFD) {
            prefix = opcode;
            r = (r & 0x80) | ((r + 1) & 0x7F);
            opcode = fetch();
            if (opcode == 0xCB) {
                prefixedCb();
                return (int) (cycles - before);
            }
        }
        if (opcode == 0xCB) {
            r = (r & 0x80) | ((r + 1) & 0x7F);
            cb();
        } else if (opcode == 0xED) {
            r = (r & 0x80) | ((r + 1) & 0x7F);
            ed();
        } else {
            base(opcode);
        }
        return (int) (cycles - before);
    }

    private boolean usesDisplacement(int opcode) {
        if (opcode == 0x34 || opcode == 0x35 || opcode == 0x36) {
            return true;
        }
        if (opcode >= 0x40 && opcode <= 0xBF) {
            int dst = (opcode >> 3) & 7;
            int src = opcode & 7;
            return dst == 6 || src == 6;
        }
        return false;
    }

    private void base(int opcode) {
        if (prefix != 0 && usesDisplacement(opcode)) {
            disp = (byte) fetch();
        }
        // LD r,r' / HALT and the ALU block share a regular layout.
        if (opcode >= 0x40 && opcode <= 0x7F) {
            int dst = (opcode >> 3) & 7;
            int src = opcode & 7;
            if (dst == 6 && src == 6) {
                halted = true;
                cycles += 4;
                return;
            }
            setReg(dst, reg(src));
            cycles += (dst == 6 || src == 6) ? 7 : 4;
            return;
        }
        if (opcode >= 0x80 && opcode <= 0xBF) {
            alu((opcode >> 3) & 7, reg(opcode & 7));
            cycles += (opcode & 7) == 6 ? 7 : 4;
            return;
        }
        switch (opcode) {
            case 0x00: cycles += 4; break;
            case 0x01: setRp(0, fetch16()); cycles += 10; break;
            case 0x02: bus.write((b << 8) | c, a); cycles += 7; break;
            case 0x03: setRp(0, rp(0) + 1); cycles += 6; break;
            case 0x04: b = incResult(b); cycles += 4; break;
            case 0x05: b = decResult(b); cycles += 4; break;
            case 0x06: b = fetch(); cycles += 7; break;
            case 0x07: { int bit = (a >> 7) & 1; a = ((a << 1) | bit) & 0xFF;
                f = (f & (S | Z | P)) | (a & (X | Y)) | bit; cycles += 4; break; }
            case 0x08: { int t = a; a = a2; a2 = t; t = f; f = f2; f2 = t; cycles += 4; break; }
            case 0x09: add16(rp(0)); cycles += 11; break;
            case 0x0A: a = bus.read((b << 8) | c); cycles += 7; break;
            case 0x0B: setRp(0, rp(0) - 1); cycles += 6; break;
            case 0x0C: c = incResult(c); cycles += 4; break;
            case 0x0D: c = decResult(c); cycles += 4; break;
            case 0x0E: c = fetch(); cycles += 7; break;
            case 0x0F: { int bit = a & 1; a = (a >> 1) | (bit << 7);
                f = (f & (S | Z | P)) | (a & (X | Y)) | bit; cycles += 4; break; }
            case 0x10: { int offset = (byte) fetch(); b = (b - 1) & 0xFF;
                if (b != 0) { pc = (pc + offset) & 0xFFFF; cycles += 13; }
                else { cycles += 8; }
                f = (f & ~(S | Z | X | Y | H | N)) | (b & (S | X | Y)) | (b == 0 ? Z : 0) | (f & C);
                break; }
            case 0x11: setRp(1, fetch16()); cycles += 10; break;
            case 0x12: bus.write((d << 8) | e, a); cycles += 7; break;
            case 0x13: setRp(1, rp(1) + 1); cycles += 6; break;
            case 0x14: d = incResult(d); cycles += 4; break;
            case 0x15: d = decResult(d); cycles += 4; break;
            case 0x16: d = fetch(); cycles += 7; break;
            case 0x17: { int old = f & C; int bit = (a >> 7) & 1; a = ((a << 1) | old) & 0xFF;
                f = (f & (S | Z | P)) | (a & (X | Y)) | bit; cycles += 4; break; }
            case 0x18: { int offset = (byte) fetch(); pc = (pc + offset) & 0xFFFF; cycles += 12; break; }
            case 0x19: add16(rp(1)); cycles += 11; break;
            case 0x1A: a = bus.read((d << 8) | e); cycles += 7; break;
            case 0x1B: setRp(1, rp(1) - 1); cycles += 6; break;
            case 0x1C: e = incResult(e); cycles += 4; break;
            case 0x1D: e = decResult(e); cycles += 4; break;
            case 0x1E: e = fetch(); cycles += 7; break;
            case 0x1F: { int old = f & C; int bit = a & 1; a = (a >> 1) | (old << 7);
                f = (f & (S | Z | P)) | (a & (X | Y)) | bit; cycles += 4; break; }
            case 0x20: case 0x28: case 0x30: case 0x38: {
                int offset = (byte) fetch();
                if (condition((opcode >> 3) & 3) != 0) {
                    pc = (pc + offset) & 0xFFFF;
                    cycles += 12;
                } else {
                    cycles += 7;
                }
                break; }
            case 0x21: setRp(2, fetch16()); cycles += 10; break;
            case 0x22: { int address = fetch16(); bus.write(address, hl() & 0xFF);
                bus.write((address + 1) & 0xFFFF, (hl() >> 8) & 0xFF); cycles += 16; break; }
            case 0x23: setRp(2, rp(2) + 1); cycles += 6; break;
            case 0x24: setReg(4, incResult(reg(4))); cycles += prefix != 0 ? 8 : 4; break;
            case 0x25: setReg(4, decResult(reg(4))); cycles += prefix != 0 ? 8 : 4; break;
            case 0x26: setReg(4, fetch()); cycles += prefix != 0 ? 11 : 7; break;
            case 0x27: daa(); cycles += 4; break;
            case 0x29: add16(rp(2)); cycles += 11; break;
            case 0x2A: { int address = fetch16();
                int lo = bus.read(address);
                int hi = bus.read((address + 1) & 0xFFFF);
                setRp(2, lo | (hi << 8)); cycles += 16; break; }
            case 0x2B: setRp(2, rp(2) - 1); cycles += 6; break;
            case 0x2C: setReg(5, incResult(reg(5))); cycles += prefix != 0 ? 8 : 4; break;
            case 0x2D: setReg(5, decResult(reg(5))); cycles += prefix != 0 ? 8 : 4; break;
            case 0x2E: setReg(5, fetch()); cycles += prefix != 0 ? 11 : 7; break;
            case 0x2F: a = (~a) & 0xFF; f |= H | N; f = (f & ~(X | Y)) | (a & (X | Y)); cycles += 4; break;
            case 0x31: sp = fetch16(); cycles += 10; break;
            case 0x32: { int address = fetch16(); bus.write(address, a); cycles += 13; break; }
            case 0x33: sp = (sp + 1) & 0xFFFF; cycles += 6; break;
            case 0x34: { int address = hl() + disp & 0xFFFF;
                bus.write(address, incResult(bus.read(address))); cycles += 11; break; }
            case 0x35: { int address = hl() + disp & 0xFFFF;
                bus.write(address, decResult(bus.read(address))); cycles += 11; break; }
            case 0x36: { int value = fetch(); bus.write(hl() + disp & 0xFFFF, value); cycles += 10; break; }
            case 0x37: f = (f & (S | Z | P)) | (f & (X | Y)) | C; cycles += 4; break;
            case 0x39: add16(sp); cycles += 11; break;
            case 0x3A: { int address = fetch16(); a = bus.read(address); cycles += 13; break; }
            case 0x3B: sp = (sp - 1) & 0xFFFF; cycles += 6; break;
            case 0x3C: a = incResult(a); cycles += 4; break;
            case 0x3D: a = decResult(a); cycles += 4; break;
            case 0x3E: a = fetch(); cycles += 7; break;
            case 0x3F: { int old = f & C;
                f = (f & (S | Z | P | X | Y)) | (old != 0 ? H : C); cycles += 4; break; }
            case 0xC0: case 0xC8: case 0xD0: case 0xD8:
                if (condition((opcode >> 3) & 7) != 0) { pc = pop16(); cycles += 11; }
                else { cycles += 5; }
                break;
            case 0xC1: setRp(0, pop16()); cycles += 10; break;
            case 0xD1: setRp(1, pop16()); cycles += 10; break;
            case 0xE1: setRp(2, pop16()); cycles += 10; break;
            case 0xF1: { int value = pop16(); a = value >> 8; f = value & 0xFF; cycles += 10; break; }
            case 0xC2: case 0xCA: case 0xD2: case 0xDA: case 0xE2: case 0xEA: case 0xF2: case 0xFA: {
                int address = fetch16();
                if (condition((opcode >> 3) & 7) != 0) { pc = address; cycles += 10; }
                else { cycles += 10; }
                break; }
            case 0xC3: pc = fetch16(); cycles += 10; break;
            case 0xC4: case 0xCC: case 0xD4: case 0xDC: case 0xE4: case 0xEC: case 0xF4: case 0xFC: {
                int address = fetch16();
                if (condition((opcode >> 3) & 7) != 0) { push16(pc); pc = address; cycles += 17; }
                else { cycles += 10; }
                break; }
            case 0xC5: push16(rp(0)); cycles += 11; break;
            case 0xD5: push16(rp(1)); cycles += 11; break;
            case 0xE5: push16(rp(2)); cycles += 11; break;
            case 0xF5: push16((a << 8) | f); cycles += 11; break;
            case 0xC6: add8(fetch()); cycles += 7; break;
            case 0xCE: adc8(fetch()); cycles += 7; break;
            case 0xD6: sub8(fetch()); cycles += 7; break;
            case 0xDE: sub8(fetch()); cycles += 7; break;
            case 0xE6: and8(fetch()); cycles += 7; break;
            case 0xEE: xor8(fetch()); cycles += 7; break;
            case 0xF6: or8(fetch()); cycles += 7; break;
            case 0xFE: cp8(fetch()); cycles += 7; break;
            case 0xC7: case 0xCF: case 0xD7: case 0xDF:
            case 0xE7: case 0xEF: case 0xF7: case 0xFF:
                push16(pc); pc = opcode & 0x38; cycles += 11; break;
            case 0xC9: pc = pop16(); cycles += 10; break;
            case 0xD3: { int port = fetch(); bus.ioWrite((a << 8) | port, a); cycles += 11; break; }
            case 0xDB: { int port = fetch(); a = bus.ioRead((a << 8) | port); cycles += 11; break; }
            case 0xD9: {
                int t;
                t = b; b = b2; b2 = t; t = c; c = c2; c2 = t;
                t = d; d = d2; d2 = t; t = e; e = e2; e2 = t;
                t = h; h = h2; h2 = t; t = l; l = l2; l2 = t;
                cycles += 4; break; }
            case 0xE3: { int value = pop16(); push16(hl()); setHl(value); cycles += 19; break; }
            case 0xE9: pc = hl(); cycles += 4; break;
            case 0xEB: { int t = (d << 8) | e; setRp(1, hl()); setHl(t); cycles += 4; break; }
            case 0xF3: iff1 = iff2 = 0; cycles += 4; break;
            case 0xF9: sp = hl(); cycles += 6; break;
            case 0xFB: iff1 = iff2 = 1; eiPending = 1; cycles += 4; break;
            default:
                // Remaining base opcodes are RST vectors, already covered; unknown = NOP.
                cycles += 4;
                break;
        }
    }

    private void daa() {
        int correction = 0;
        boolean carry = (f & C) != 0;
        if ((f & H) != 0 || (a & 0x0F) > 9) {
            correction |= 0x06;
        }
        if (carry || a > 0x99) {
            correction |= 0x60;
            carry = true;
        }
        int result = (f & N) != 0 ? a - correction : a + correction;
        boolean half = ((f & N) != 0) ? ((f & H) != 0 && (a & 0x0F) < 0x06) : ((a & 0x0F) > 9);
        a = result & 0xFF;
        f = (a & (S | X | Y)) | (a == 0 ? Z : 0) | (half ? H : 0) | (f & N)
                | PARITY[a] | (carry ? C : 0);
    }

    private void cb() {
        int opcode = fetch();
        int index = opcode & 7;
        int value = reg(index);
        int group = opcode >> 6;
        int bit = (opcode >> 3) & 7;
        if (group == 0) {
            int result;
            switch (bit) {
                case 0: result = (value << 1) | (value >> 7); f = (result & (S | X | Y))
                        | (result == 0 ? Z : 0) | PARITY[result] | (value >> 7); break;
                case 1: result = (value >> 1) | ((value & 1) << 7); f = (result & (S | X | Y))
                        | (result == 0 ? Z : 0) | PARITY[result] | (value & 1); break;
                case 2: { int old = f & C; result = (value << 1) | old; f = (result & (S | X | Y))
                        | (result == 0 ? Z : 0) | PARITY[result] | (value >> 7); break; }
                case 3: { int old = f & C; result = (value >> 1) | (old << 7); f = (result & (S | X | Y))
                        | (result == 0 ? Z : 0) | PARITY[result] | (value & 1); break; }
                case 4: result = (value << 1) & 0xFF; f = (result & (S | X | Y))
                        | (result == 0 ? Z : 0) | PARITY[result] | (value >> 7); break;
                case 5: result = (value >> 1) | (value & 0x80); f = (result & (S | X | Y))
                        | (result == 0 ? Z : 0) | PARITY[result] | (value & 1); break;
                case 6: result = ((value << 1) | 1) & 0xFF; f = (result & (S | X | Y))
                        | (result == 0 ? Z : 0) | PARITY[result] | (value >> 7); break;
                default: result = value >> 1; f = (result & (S | X | Y))
                        | (result == 0 ? Z : 0) | PARITY[result] | (value & 1); break;
            }
            setReg(index, result);
            cycles += index == 6 ? 15 : 8;
        } else if (group == 1) {
            int mask = 1 << bit;
            f = (f & C) | H | ((value & mask) != 0 ? 0 : Z) | (value & (X | Y))
                    | (bit == 7 && (value & 0x80) != 0 ? S : 0);
            if (index == 6) {
                f = (f & ~(X | Y)) | ((hl() + disp) >> 8 & (X | Y));
            }
            cycles += index == 6 ? 12 : 8;
        } else if (group == 2) {
            setReg(index, value & ~(1 << bit));
            cycles += index == 6 ? 15 : 8;
        } else {
            setReg(index, value | (1 << bit));
            cycles += index == 6 ? 15 : 8;
        }
    }

    private void prefixedCb() {
        disp = (byte) fetch();
        int opcode = fetch();
        int index = opcode & 7;
        int bit = (opcode >> 3) & 7;
        int group = opcode >> 6;
        int address = (hl() + disp) & 0xFFFF;
        int value = bus.read(address);
        if (group == 0) {
            int result;
            switch (bit) {
                case 0: result = (value << 1) | (value >> 7); f = (result & (S | X | Y))
                        | (result == 0 ? Z : 0) | PARITY[result] | (value >> 7); break;
                case 1: result = (value >> 1) | ((value & 1) << 7); f = (result & (S | X | Y))
                        | (result == 0 ? Z : 0) | PARITY[result] | (value & 1); break;
                case 2: { int old = f & C; result = (value << 1) | old; f = (result & (S | X | Y))
                        | (result == 0 ? Z : 0) | PARITY[result] | (value >> 7); break; }
                case 3: { int old = f & C; result = (value >> 1) | (old << 7); f = (result & (S | X | Y))
                        | (result == 0 ? Z : 0) | PARITY[result] | (value & 1); break; }
                case 4: result = (value << 1) & 0xFF; f = (result & (S | X | Y))
                        | (result == 0 ? Z : 0) | PARITY[result] | (value >> 7); break;
                case 5: result = (value >> 1) | (value & 0x80); f = (result & (S | X | Y))
                        | (result == 0 ? Z : 0) | PARITY[result] | (value & 1); break;
                case 6: result = ((value << 1) | 1) & 0xFF; f = (result & (S | X | Y))
                        | (result == 0 ? Z : 0) | PARITY[result] | (value >> 7); break;
                default: result = value >> 1; f = (result & (S | X | Y))
                        | (result == 0 ? Z : 0) | PARITY[result] | (value & 1); break;
            }
            bus.write(address, result);
            setReg(index, result);
        } else if (group == 1) {
            f = (f & C) | H | ((value & (1 << bit)) != 0 ? 0 : Z)
                    | (value & (X | Y)) | (bit == 7 && (value & 0x80) != 0 ? S : 0);
        } else if (group == 2) {
            int result = value & ~(1 << bit);
            bus.write(address, result);
            setReg(index, result);
        } else {
            int result = value | (1 << bit);
            bus.write(address, result);
            setReg(index, result);
        }
        cycles += 23;
    }

    private void ed() {
        int opcode = fetch();
        switch (opcode) {
            case 0x40: b = inPort(c); cycles += 12; break;
            case 0x48: c = inPort(c); cycles += 12; break;
            case 0x50: d = inPort(c); cycles += 12; break;
            case 0x58: e = inPort(c); cycles += 12; break;
            case 0x60: h = inPort(c); cycles += 12; break;
            case 0x68: l = inPort(c); cycles += 12; break;
            case 0x70: inPort(c); cycles += 12; break;
            case 0x78: a = inPort(c); cycles += 12; break;
            case 0x41: bus.ioWrite((b << 8) | c, b); cycles += 12; break;
            case 0x49: bus.ioWrite((b << 8) | c, c); cycles += 12; break;
            case 0x51: bus.ioWrite((b << 8) | c, d); cycles += 12; break;
            case 0x59: bus.ioWrite((b << 8) | c, e); cycles += 12; break;
            case 0x61: bus.ioWrite((b << 8) | c, h); cycles += 12; break;
            case 0x69: bus.ioWrite((b << 8) | c, l); cycles += 12; break;
            case 0x71: bus.ioWrite((b << 8) | c, 0); cycles += 12; break;
            case 0x79: bus.ioWrite((b << 8) | c, a); cycles += 12; break;
            case 0x42: sbc16(rp(0)); cycles += 15; break;
            case 0x4A: adc16(rp(0)); cycles += 15; break;
            case 0x52: sbc16(rp(1)); cycles += 15; break;
            case 0x5A: adc16(rp(1)); cycles += 15; break;
            case 0x62: sbc16(rp(2)); cycles += 15; break;
            case 0x6A: adc16(rp(2)); cycles += 15; break;
            case 0x72: sbc16(sp); cycles += 15; break;
            case 0x7A: adc16(sp); cycles += 15; break;
            case 0x43: { int address = fetch16(); bus.write(address, b); bus.write((address + 1) & 0xFFFF, c); cycles += 20; break; }
            case 0x4B: { int address = fetch16(); b = bus.read(address); c = bus.read((address + 1) & 0xFFFF); cycles += 20; break; }
            case 0x53: { int address = fetch16(); bus.write(address, d); bus.write((address + 1) & 0xFFFF, e); cycles += 20; break; }
            case 0x5B: { int address = fetch16(); d = bus.read(address); e = bus.read((address + 1) & 0xFFFF); cycles += 20; break; }
            case 0x63: { int address = fetch16(); bus.write(address, hl() & 0xFF); bus.write((address + 1) & 0xFFFF, hl() >> 8); cycles += 20; break; }
            case 0x6B: { int address = fetch16(); int lo = bus.read(address); int hi = bus.read((address + 1) & 0xFFFF); setHl(lo | (hi << 8)); cycles += 20; break; }
            case 0x73: { int address = fetch16(); bus.write(address, sp & 0xFF); bus.write((address + 1) & 0xFFFF, sp >> 8); cycles += 20; break; }
            case 0x7B: { int address = fetch16(); int lo = bus.read(address); int hi = bus.read((address + 1) & 0xFFFF); sp = lo | (hi << 8); cycles += 20; break; }
            case 0x44: { int value = a; a = 0; sub8(value); cycles += 8; break; }
            case 0x4C: case 0x54: case 0x5C: case 0x64: case 0x6C: case 0x74: case 0x7C:
                { int value = a; a = 0; sub8(value); cycles += 8; break; }
            case 0x45: pc = pop16(); iff1 = iff2; cycles += 14; break;
            case 0x4D: pc = pop16(); iff1 = iff2; cycles += 14; break;
            case 0x46: case 0x4E: case 0x66: case 0x6E: im = 0; cycles += 8; break;
            case 0x56: case 0x76: im = 1; cycles += 8; break;
            case 0x5E: case 0x7E: im = 2; cycles += 8; break;
            case 0x47: i = a; cycles += 9; break;
            case 0x4F: r = a; cycles += 9; break;
            case 0x57: a = i; f = (f & C) | (a & (S | X | Y)) | (a == 0 ? Z : 0) | (iff2 != 0 ? P : 0); cycles += 9; break;
            case 0x5F: a = r; f = (f & C) | (a & (S | X | Y)) | (a == 0 ? Z : 0) | (iff2 != 0 ? P : 0); cycles += 9; break;
            case 0x67: { int temp = bus.read(hl());
                bus.write(hl(), (a << 4) | (temp >> 4));
                a = (a & 0xF0) | (temp & 0x0F);
                f = (f & C) | (a & (S | X | Y)) | (a == 0 ? Z : 0) | PARITY[a]; cycles += 18; break; }
            case 0x6F: { int temp = bus.read(hl());
                bus.write(hl(), (temp << 4) | (a & 0x0F));
                a = (a & 0xF0) | (temp >> 4);
                f = (f & C) | (a & (S | X | Y)) | (a == 0 ? Z : 0) | PARITY[a]; cycles += 18; break; }
            case 0xA0: blockTransfer(1, false); cycles += 16; break;
            case 0xA8: blockTransfer(-1, false); cycles += 16; break;
            case 0xB0: blockTransfer(1, true); cycles += 21; break;
            case 0xB8: blockTransfer(-1, true); cycles += 21; break;
            case 0xA1: blockCompare(1, false); cycles += 16; break;
            case 0xA9: blockCompare(-1, false); cycles += 16; break;
            case 0xB1: blockCompare(1, true); cycles += 21; break;
            case 0xB9: blockCompare(-1, true); cycles += 21; break;
            case 0xA2: blockIn(1, false); cycles += 16; break;
            case 0xAA: blockIn(-1, false); cycles += 16; break;
            case 0xB2: blockIn(1, true); cycles += 21; break;
            case 0xBA: blockIn(-1, true); cycles += 21; break;
            case 0xA3: blockOut(1, false); cycles += 16; break;
            case 0xAB: blockOut(-1, false); cycles += 16; break;
            case 0xB3: blockOut(1, true); cycles += 21; break;
            case 0xBB: blockOut(-1, true); cycles += 21; break;
            default: cycles += 8; break;
        }
    }

    private int inPort(int low) {
        int value = bus.ioRead((b << 8) | low) & 0xFF;
        f = (f & C) | (value & (S | X | Y)) | (value == 0 ? Z : 0) | PARITY[value];
        return value;
    }

    private void blockTransfer(int direction, boolean repeat) {
        do {
            int value = bus.read(hl());
            bus.write((d << 8) | e, value);
            setHl(hl() + direction);
            setRp(1, rp(1) + direction);
            setRp(0, rp(0) - 1);
            int sum = value + a;
            f = (f & (S | Z | C)) | (bcSum(sum)) | N;
            if (repeat && rp(0) != 0) {
                pc = (pc - 2) & 0xFFFF;
                cycles += 21;
            }
        } while (repeat && rp(0) != 0);
    }

    private int bcSum(int sum) {
        int result = sum & 0xFF;
        int half = (sum & 0x0F) != 0 ? H : 0;
        int carry = (sum & 0x100) != 0 ? C : 0;
        return (result == 0 ? Z : 0) | half | (PARITY[(result ^ (result >> 4)) & 0x0F] & P) | carry;
    }

    private void blockCompare(int direction, boolean repeat) {
        do {
            int value = bus.read(hl());
            int result = (a - value) & 0xFF;
            int half = (((a & 0x0F) - (value & 0x0F)) < 0) ? H : 0;
            setHl(hl() + direction);
            setRp(0, rp(0) - 1);
            f = (f & C) | (result & S) | (result == 0 ? Z : 0) | half | N
                    | ((rp(0) != 0) ? P : 0);
            if (repeat && rp(0) != 0 && result != 0) {
                pc = (pc - 2) & 0xFFFF;
                cycles += 21;
            }
        } while (repeat && rp(0) != 0 && (f & Z) == 0);
    }

    private void blockIn(int direction, boolean repeat) {
        do {
            int value = bus.ioRead((b << 8) | c);
            bus.write(hl(), value);
            setHl(hl() + direction);
            b = (b - 1) & 0xFF;
            f = (b == 0 ? Z : 0) | (b & S);
            if (repeat && b != 0) {
                pc = (pc - 2) & 0xFFFF;
                cycles += 21;
            }
        } while (repeat && b != 0);
    }

    private void blockOut(int direction, boolean repeat) {
        do {
            int value = bus.read(hl());
            b = (b - 1) & 0xFF;
            bus.ioWrite((b << 8) | c, value);
            setHl(hl() + direction);
            f = (b == 0 ? Z : 0) | (b & S);
            if (repeat && b != 0) {
                pc = (pc - 2) & 0xFFFF;
                cycles += 21;
            }
        } while (repeat && b != 0);
    }
}
