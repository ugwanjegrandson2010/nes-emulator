package emu.vb;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;

/**
 * Interpreter for the NEC V810 (uPD70732), the 32-bit RISC CPU of the Virtual Boy.
 *
 * <p>The V810 is little-endian and has 32 general registers ({@code r0} reads as zero, {@code r31}
 * is the link register used by JAL). Instructions are 16 or 32 bits and live in the first halfword
 * as {@code opcode[15:10] reg2[9:5] reg1[4:0]}, which is the layout documented in the V810 manual
 * and used by the disassemblers of MAME and Mednafen:
 *
 * <ul>
 *   <li>Format I (two register operands, 16 bits): MOV, ADD, SUB, CMP, SHL, SHR, JMP, SAR, MUL,
 *       DIV, MULU, DIVU, OR, AND, XOR, NOT.</li>
 *   <li>Format II (register and 5-bit immediate, 16 bits): MOV, ADD, SETF, CMP, SHL, SHR, EI, SAR,
 *       TRAP, RETI, HALT, LDSR, STSR, DI, bit-string.</li>
 *   <li>Format III (9-bit conditional branch, 16 bits), Format IV (26-bit JR/JAL, 32 bits),
 *       Format V (16-bit immediate ALU ops, 32 bits) and Format VI (load/store with 16-bit
 *       displacement, 32 bits).</li>
 * </ul>
 *
 * <p>Emulated: every integer instruction above, including signed/unsigned multiply and divide,
 * CPS-style flags (Z, S, OV, CY), the load/store set (B/H/W), IN/OUT, CAXI, the system-register
 * instructions LDSR/STSR, EI/DI, RETI, interrupt entry and HALT. Cycle counts are approximate
 * (close to the manual's table, but cache/wait-state effects are ignored).
 *
 * <p>Not emulated: the floating-point unit (FPP panel: CVT.WS, ADDF.S, ...), the bit-string
 * search/transfer instructions (SCH0BSU, ORBSU, ...), TRAP exception dispatch and hardware
 * exceptions (address misalignment, invalid opcode exceptions - an unknown opcode raises a Java
 * {@link IOException} naming the opcode and PC instead). All of these throw a descriptive
 * {@link IOException}; nothing is silently skipped except undefined encodings that are unused.
 */
public final class V810Cpu {

    /** Bus the CPU fetches code and data from. Addresses are full 32-bit V810 addresses. */
    public interface Bus {
        int read8(int address);

        int read16(int address);

        int read32(int address);

        void write8(int address, int value);

        void write16(int address, int value);

        void write32(int address, int value);
    }

    // PSW flag bits (V810 manual; same values as Mednafen/MAME use).
    public static final int PSW_Z = 0x0001;
    public static final int PSW_S = 0x0002;
    public static final int PSW_OV = 0x0004;
    public static final int PSW_CY = 0x0008;
    public static final int PSW_FPR = 0x0010;
    public static final int PSW_ID = 0x1000;
    public static final int PSW_AE = 0x2000;
    public static final int PSW_EP = 0x4000;
    public static final int PSW_NP = 0x8000;
    public static final int PSW_IA = 0xF0000;

    /** System register numbers used by LDSR/STSR. */
    public static final int SR_EIPC = 0;
    public static final int SR_EIPSW = 1;
    public static final int SR_FEPC = 2;
    public static final int SR_FEPSW = 3;
    public static final int SR_ECR = 4;
    public static final int SR_PSW = 5;
    public static final int SR_PIR = 6;
    public static final int SR_TKCW = 7;

    private final Bus bus;
    private final int[] reg = new int[32];
    private int pc;
    private int psw;
    private long cycles;
    private boolean halted;

    private int eipc;
    private int eipsw;
    private int fepc;
    private int fepsw;
    private int ecr;
    private int pir = 0x00005400;
    private int tkcw = 0x000000E0;
    private int chcw;
    private int adtre;

    public V810Cpu(Bus bus) {
        if (bus == null) {
            throw new IllegalArgumentException("bus");
        }
        this.bus = bus;
        reset(0xFFFFFFF0);
    }

    /** Power-on reset: PSW = NP only, everything else zero. */
    public void reset(int startPc) {
        java.util.Arrays.fill(reg, 0);
        pc = startPc & 0xFFFFFFFE;
        psw = PSW_NP;
        cycles = 0;
        halted = false;
        eipc = eipsw = fepc = fepsw = ecr = chcw = adtre = 0;
    }

    // ------------------------------------------------------------------ state access (tests, save states)

    public int reg(int index) {
        return index == 0 ? 0 : reg[index & 31];
    }

    public void setReg(int index, int value) {
        if (index != 0) {
            reg[index & 31] = value;
        }
    }

    public int pc() {
        return pc;
    }

    public void setPc(int value) {
        pc = value & 0xFFFFFFFE;
    }

    public int psw() {
        return psw;
    }

    public void setPsw(int value) {
        psw = value;
    }

    public boolean halted() {
        return halted;
    }

    public void setHalted(boolean value) {
        halted = value;
    }

    public long cycles() {
        return cycles;
    }

    public int systemRegister(int number) {
        switch (number & 0x1F) {
            case SR_EIPC:
                return eipc;
            case SR_EIPSW:
                return eipsw;
            case SR_FEPC:
                return fepc;
            case SR_FEPSW:
                return fepsw;
            case SR_ECR:
                return ecr;
            case SR_PSW:
                return psw;
            case SR_PIR:
                return pir;
            case SR_TKCW:
                return tkcw;
            case 24:
                return chcw;
            case 25:
                return adtre;
            default:
                return 0;
        }
    }

    public void setSystemRegister(int number, int value) {
        switch (number & 0x1F) {
            case SR_EIPC:
                eipc = value & 0xFFFFFFFE;
                break;
            case SR_EIPSW:
                eipsw = value;
                break;
            case SR_FEPC:
                fepc = value & 0xFFFFFFFE;
                break;
            case SR_FEPSW:
                fepsw = value;
                break;
            case SR_ECR:
                ecr = value & 0x0000FFFF;
                break;
            case SR_PSW:
                psw = value & 0x000FFFFF;
                break;
            case SR_TKCW:
                tkcw = value;
                break;
            case 24:
                chcw = value;
                break;
            case 25:
                adtre = value;
                break;
            default:
                break;
        }
    }

    // ------------------------------------------------------------------ interrupts

    public boolean canInterrupt(int level) {
        if ((psw & (PSW_NP | PSW_EP)) != 0) {
            return false;
        }
        return (psw & PSW_ID) == 0 && level > ((psw & PSW_IA) >>> 16);
    }

    /** Enters an interrupt/trap handler: PC = 0xFFFFFE00 | (level &lt;&lt; 4), PSW saved to EIPSW. */
    public void interrupt(int level) {
        eipc = pc;
        eipsw = psw;
        ecr = 0xFE00 | ((level & 0xF) << 4);
        int ia = Math.min(level + 1, 15);
        psw = (psw & ~PSW_IA) | (ia << 16) | PSW_ID | PSW_EP;
        pc = 0xFFFFFE00 | ((level & 0xF) << 4);
        halted = false;
    }

    // ------------------------------------------------------------------ execution

    /**
     * Executes one instruction and returns the approximate number of cycles it took.
     *
     * @throws IOException when the opcode at PC is not implemented; the message contains the
     *                     opcode word and the PC, and PC is left untouched
     */
    public int step() throws IOException {
        if (halted) {
            return 1;
        }
        int instrPc = pc;
        int op = fetch16();
        int opcode = op >>> 10;
        int r1 = op & 0x1F;
        int r2 = (op >>> 5) & 0x1F;
        int cost = 1;

        switch (opcode) {
            case 0x00: // MOV r1, r2
                reg[r2] = reg[r1];
                break;
            case 0x01: { // ADD r1, r2
                int a = reg[r2];
                int b = reg[r1];
                int t = a + b;
                setFlag(PSW_OV, ((a ^ ~b) & (a ^ t)) < 0);
                setFlag(PSW_CY, Integer.compareUnsigned(t, a) < 0);
                reg[r2] = t;
                setSZ(t);
                break;
            }
            case 0x02: { // SUB r1, r2
                int a = reg[r2];
                int b = reg[r1];
                int t = a - b;
                setFlag(PSW_OV, ((a ^ b) & (a ^ t)) < 0);
                setFlag(PSW_CY, Integer.compareUnsigned(t, a) > 0);
                reg[r2] = t;
                setSZ(t);
                break;
            }
            case 0x03: { // CMP r1, r2
                int a = reg[r2];
                int b = reg[r1];
                int t = a - b;
                setFlag(PSW_OV, ((a ^ b) & (a ^ t)) < 0);
                setFlag(PSW_CY, Integer.compareUnsigned(t, a) > 0);
                setSZ(t);
                break;
            }
            case 0x04: { // SHL r1, r2
                int shift = reg[r1] & 0x1F;
                int a = reg[r2];
                setFlag(PSW_CY, shift != 0 && ((a >>> (32 - shift)) & 1) != 0);
                setFlag(PSW_OV, false);
                reg[r2] = a << shift;
                setSZ(reg[r2]);
                break;
            }
            case 0x05: { // SHR r1, r2
                int shift = reg[r1] & 0x1F;
                int a = reg[r2];
                setFlag(PSW_CY, shift != 0 && ((a >>> (shift - 1)) & 1) != 0);
                setFlag(PSW_OV, false);
                reg[r2] = a >>> shift;
                setSZ(reg[r2]);
                break;
            }
            case 0x06: // JMP r1
                pc = reg[r1] & 0xFFFFFFFE;
                cost = 3;
                break;
            case 0x07: { // SAR r1, r2
                int shift = reg[r1] & 0x1F;
                int a = reg[r2];
                setFlag(PSW_CY, shift != 0 && ((a >>> (shift - 1)) & 1) != 0);
                setFlag(PSW_OV, false);
                reg[r2] = a >> shift;
                setSZ(reg[r2]);
                break;
            }
            case 0x08: { // MUL r1, r2 (signed)
                long t = (long) reg[r1] * (long) reg[r2];
                reg[30] = (int) (t >> 32);
                reg[r2] = (int) t;
                setFlag(PSW_OV, t != (long) (int) t);
                setSZ(reg[r2]);
                cost = 13;
                break;
            }
            case 0x09: { // DIV r1, r2 (signed)
                int divisor = reg[r1];
                if (divisor == 0) {
                    throw new IOException("V810 divide by zero at PC 0x" + hex(instrPc));
                }
                int dividend = reg[r2];
                int quotient;
                int remainder;
                if (dividend == 0x80000000 && divisor == -1) {
                    setFlag(PSW_OV, true);
                    quotient = 0x80000000;
                    remainder = 0;
                } else {
                    quotient = dividend / divisor;
                    remainder = dividend % divisor;
                    setFlag(PSW_OV, false);
                }
                reg[30] = remainder;
                reg[r2] = quotient;
                setSZ(quotient);
                cost = 38;
                break;
            }
            case 0x0A: { // MULU r1, r2 (unsigned)
                long t = (long) (reg[r1] & 0xFFFFFFFFL) * (long) (reg[r2] & 0xFFFFFFFFL);
                reg[30] = (int) (t >>> 32);
                reg[r2] = (int) t;
                setFlag(PSW_OV, (t >>> 32) != 0);
                setSZ(reg[r2]);
                cost = 13;
                break;
            }
            case 0x0B: { // DIVU r1, r2 (unsigned)
                int divisor = reg[r1];
                if (divisor == 0) {
                    throw new IOException("V810 divide by zero at PC 0x" + hex(instrPc));
                }
                int dividend = reg[r2];
                int quotient = Integer.divideUnsigned(dividend, divisor);
                int remainder = Integer.remainderUnsigned(dividend, divisor);
                reg[30] = remainder;
                reg[r2] = quotient;
                setFlag(PSW_OV, false);
                setSZ(quotient);
                cost = 36;
                break;
            }
            case 0x0C: // OR r1, r2
                reg[r2] = reg[r1] | reg[r2];
                setFlag(PSW_OV, false);
                setSZ(reg[r2]);
                break;
            case 0x0D: // AND r1, r2
                reg[r2] = reg[r1] & reg[r2];
                setFlag(PSW_OV, false);
                setSZ(reg[r2]);
                break;
            case 0x0E: // XOR r1, r2
                reg[r2] = reg[r1] ^ reg[r2];
                setFlag(PSW_OV, false);
                setSZ(reg[r2]);
                break;
            case 0x0F: // NOT r1, r2
                reg[r2] = ~reg[r1];
                setFlag(PSW_OV, false);
                setSZ(reg[r2]);
                break;
            case 0x10: // MOV imm5 (sign extended), r2
                reg[r2] = (r1 << 27) >> 27;
                break;
            case 0x11: { // ADD imm5, r2
                int b = (r1 << 27) >> 27;
                int a = reg[r2];
                int t = a + b;
                setFlag(PSW_OV, ((a ^ ~b) & (a ^ t)) < 0);
                setFlag(PSW_CY, Integer.compareUnsigned(t, a) < 0);
                reg[r2] = t;
                setSZ(t);
                break;
            }
            case 0x12: // SETF cond, r2
                reg[r2] = testCond(r1 & 0x0F) ? 1 : 0;
                break;
            case 0x13: { // CMP imm5, r2
                int b = (r1 << 27) >> 27;
                int a = reg[r2];
                int t = a - b;
                setFlag(PSW_OV, ((a ^ b) & (a ^ t)) < 0);
                setFlag(PSW_CY, Integer.compareUnsigned(t, a) > 0);
                setSZ(t);
                break;
            }
            case 0x14: { // SHL imm5, r2 (unsigned count)
                int shift = r1;
                int a = reg[r2];
                setFlag(PSW_CY, shift != 0 && ((a >>> (32 - shift)) & 1) != 0);
                setFlag(PSW_OV, false);
                reg[r2] = a << shift;
                setSZ(reg[r2]);
                break;
            }
            case 0x15: { // SHR imm5, r2
                int shift = r1;
                int a = reg[r2];
                setFlag(PSW_CY, shift != 0 && ((a >>> (shift - 1)) & 1) != 0);
                setFlag(PSW_OV, false);
                reg[r2] = a >>> shift;
                setSZ(reg[r2]);
                break;
            }
            case 0x16: // EI: clear the interrupt-disable flag
                psw &= ~PSW_ID;
                break;
            case 0x17: { // SAR imm5, r2
                int shift = r1;
                int a = reg[r2];
                setFlag(PSW_CY, shift != 0 && ((a >>> (shift - 1)) & 1) != 0);
                setFlag(PSW_OV, false);
                reg[r2] = a >> shift;
                setSZ(reg[r2]);
                break;
            }
            case 0x18:
                throw unsupported(instrPc, op, "TRAP (exception dispatch)");
            case 0x19: { // RETI
                if ((psw & PSW_NP) != 0) {
                    pc = fepc & 0xFFFFFFFE;
                    psw = fepsw;
                } else {
                    pc = eipc & 0xFFFFFFFE;
                    psw = eipsw;
                }
                cost = 10;
                break;
            }
            case 0x1A: // HALT
                halted = true;
                break;
            case 0x1B:
                throw unsupported(instrPc, op, "undefined opcode 0x1B");
            case 0x1C: // LDSR r2, SR#(r1)
                setSystemRegister(r1, reg[r2]);
                break;
            case 0x1D: // STSR SR#(r1), r2
                reg[r2] = systemRegister(r1);
                break;
            case 0x1E: // DI
                psw |= PSW_ID;
                break;
            case 0x1F:
                throw unsupported(instrPc, op, "bit-string instruction " + hex(op & 0x1F));
            case 0x20:
            case 0x21:
            case 0x22:
            case 0x23:
            case 0x24:
            case 0x25:
            case 0x26:
            case 0x27: {
                int cond = (op >>> 9) & 0x0F;
                int disp = (op & 0x1FF) << 23 >> 23; // sign-extended 9-bit displacement in bytes
                if (cond == 0x0D) {                  // NOP (no branch, no displacement)
                    break;
                }
                if (cond == 0x05 || testCond(cond)) { // BR or taken condition
                    pc = (instrPc + disp) & 0xFFFFFFFE;
                    cost = 3;
                }
                break;
            }
            case 0x28: { // MOVEA imm16, r1, r2 : r2 = r1 + sign16(imm)
                int imm = (short) fetch16();
                reg[r2] = reg[r1] + imm;
                cost = 1;
                break;
            }
            case 0x29: { // ADDI imm16, r1, r2
                int imm = (short) fetch16();
                int a = reg[r1];
                int t = a + imm;
                setFlag(PSW_OV, ((a ^ ~imm) & (a ^ t)) < 0);
                setFlag(PSW_CY, Integer.compareUnsigned(t, a) < 0);
                reg[r2] = t;
                setSZ(t);
                break;
            }
            case 0x2A: { // JR disp26
                int disp = readDisp26(op);
                pc = (instrPc + disp) & 0xFFFFFFFE;
                cost = 3;
                break;
            }
            case 0x2B: { // JAL disp26: r31 = return address
                int disp = readDisp26(op);
                reg[31] = instrPc + 4;
                pc = (instrPc + disp) & 0xFFFFFFFE;
                cost = 3;
                break;
            }
            case 0x2C: { // ORI imm16, r1, r2
                int imm = fetch16();
                reg[r2] = imm | reg[r1];
                setFlag(PSW_OV, false);
                setSZ(reg[r2]);
                break;
            }
            case 0x2D: { // ANDI imm16, r1, r2
                int imm = fetch16();
                reg[r2] = imm & reg[r1];
                setFlag(PSW_OV, false);
                setSZ(reg[r2]);
                break;
            }
            case 0x2E: { // XORI imm16, r1, r2
                int imm = fetch16();
                reg[r2] = imm ^ reg[r1];
                setFlag(PSW_OV, false);
                setSZ(reg[r2]);
                break;
            }
            case 0x2F: { // MOVHI imm16, r1, r2 : r2 = (imm << 16) + r1
                int imm = fetch16();
                reg[r2] = (imm << 16) + reg[r1];
                break;
            }
            case 0x30: // LD.B
            case 0x38: { // IN.B
                int addr = loadAddress(op);
                reg[r2] = (byte) bus.read8(addr);
                cost = 4;
                break;
            }
            case 0x31: // LD.H
            case 0x39: { // IN.H
                int addr = loadAddress(op);
                reg[r2] = (short) bus.read16(addr & ~1);
                cost = 4;
                break;
            }
            case 0x32:
                throw unsupported(instrPc, op, "undefined opcode 0x32");
            case 0x33: // LD.W
            case 0x3B: { // IN.W
                int addr = loadAddress(op);
                reg[r2] = bus.read32(addr & ~3);
                cost = 6;
                break;
            }
            case 0x34: { // ST.B
                int addr = storeAddress(op);
                bus.write8(addr, reg[r2] & 0xFF);
                cost = 4;
                break;
            }
            case 0x35: { // ST.H
                int addr = storeAddress(op);
                bus.write16(addr & ~1, reg[r2] & 0xFFFF);
                cost = 4;
                break;
            }
            case 0x36:
                throw unsupported(instrPc, op, "undefined opcode 0x36");
            case 0x37: { // ST.W
                int addr = storeAddress(op);
                bus.write32(addr & ~3, reg[r2]);
                cost = 4;
                break;
            }
            case 0x3A: { // CAXI: compare-and-swap r2 with memory, result in r2
                int addr = loadAddress(op) & ~3;
                int old = bus.read32(addr);
                int t = reg[r2] - old;
                setSZ(t);
                setFlag(PSW_OV, ((reg[r2] ^ old) & (reg[r2] ^ t)) < 0);
                setFlag(PSW_CY, Integer.compareUnsigned(t, reg[r2]) > 0);
                bus.write32(addr, t == 0 ? reg[30] : old);
                reg[r2] = old;
                cost = 26;
                break;
            }
            case 0x3C: { // OUT.B
                int addr = storeAddress(op);
                bus.write8(addr, reg[r2] & 0xFF);
                cost = 4;
                break;
            }
            case 0x3D: { // OUT.H
                int addr = storeAddress(op);
                bus.write16(addr & ~1, reg[r2] & 0xFFFF);
                cost = 4;
                break;
            }
            case 0x3E:
                throw unsupported(instrPc, op, "floating-point instruction 0x" + hex(op));
            case 0x3F: { // OUT.W
                int addr = storeAddress(op);
                bus.write32(addr & ~3, reg[r2]);
                cost = 4;
                break;
            }
            default:
                throw unsupported(instrPc, op, "unknown opcode 0x" + hex(opcode));
        }
        reg[0] = 0;
        cycles += cost;
        return cost;
    }

    // ------------------------------------------------------------------ helpers

    private int fetch16() {
        int value = bus.read16(pc);
        pc = (pc + 2) & 0xFFFFFFFE;
        return value & 0xFFFF;
    }

    private int readDisp26(int op) {
        int low = fetch16();
        int disp = ((op & 0x3FF) << 16) | low;
        return (disp << 6) >> 6; // sign-extend from 26 bits
    }

    private int loadAddress(int op) {
        int disp = (short) fetch16();
        return reg[op & 0x1F] + disp;
    }

    private int storeAddress(int op) {
        int disp = (short) fetch16();
        return reg[op & 0x1F] + disp;
    }

    private void setFlag(int mask, boolean on) {
        if (on) {
            psw |= mask;
        } else {
            psw &= ~mask;
        }
    }

    private void setSZ(int value) {
        setFlag(PSW_Z, value == 0);
        setFlag(PSW_S, value < 0);
    }

    private boolean testCond(int cond) {
        boolean z = (psw & PSW_Z) != 0;
        boolean s = (psw & PSW_S) != 0;
        boolean ov = (psw & PSW_OV) != 0;
        boolean cy = (psw & PSW_CY) != 0;
        switch (cond & 0x0F) {
            case 0x0: return ov;                       // BV / BC
            case 0x1: return cy;                       // BL / BLT-U
            case 0x2: return z;                        // BE / BZ
            case 0x3: return z || cy;                  // BNH
            case 0x4: return s;                        // BN / BNEG
            case 0x5: return true;                     // BR
            case 0x6: return s != ov;                  // BLT
            case 0x7: return (s != ov) || z;           // BLE
            case 0x8: return !ov;                      // BNV / BNC
            case 0x9: return !cy;                      // BNL / BGE-U
            case 0xA: return !z;                       // BNE / BNZ
            case 0xB: return !(z || cy);               // BH / BGT-U
            case 0xC: return !s;                       // BP / BGE0
            case 0xD: return true;                     // NOP slot
            case 0xE: return s == ov;                  // BGE
            default: return !((s != ov) || z);         // BGT
        }
    }

    private IOException unsupported(int instrPc, int op, String what) {
        return new IOException("V810 " + what + " (opcode word 0x" + hex(op) + ") at PC 0x"
                + hex(instrPc) + " is not emulated");
    }

    private static String hex(int value) {
        String digits = Integer.toHexString(value);
        StringBuilder out = new StringBuilder();
        for (int i = digits.length(); i < 8; i++) {
            out.append('0');
        }
        return out.append(digits).toString();
    }

    // ------------------------------------------------------------------ save state

    public void saveState(DataOutputStream out) throws IOException {
        for (int i = 0; i < 32; i++) {
            out.writeInt(reg[i]);
        }
        out.writeInt(pc);
        out.writeInt(psw);
        out.writeLong(cycles);
        out.writeByte(halted ? 1 : 0);
        out.writeInt(eipc);
        out.writeInt(eipsw);
        out.writeInt(fepc);
        out.writeInt(fepsw);
        out.writeInt(ecr);
        out.writeInt(chcw);
        out.writeInt(adtre);
    }

    public void loadState(DataInputStream in) throws IOException {
        for (int i = 0; i < 32; i++) {
            reg[i] = in.readInt();
        }
        reg[0] = 0;
        pc = in.readInt();
        psw = in.readInt();
        cycles = in.readLong();
        halted = in.readByte() != 0;
        eipc = in.readInt();
        eipsw = in.readInt();
        fepc = in.readInt();
        fepsw = in.readInt();
        ecr = in.readInt();
        chcw = in.readInt();
        adtre = in.readInt();
    }
}
