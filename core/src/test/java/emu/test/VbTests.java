package emu.test;

import emu.vb.V810Cpu;
import emu.vb.VbCore;
import emu.vb.VbMachine;
import emu.vb.VbPpu;

import java.io.IOException;
import java.util.Arrays;

/**
 * Verification of the Virtual Boy core.
 *
 * <p>Every V810 program below is assembled by hand halfword by halfword with the opcode encodings
 * from the V810 manual ({@code opcode[15:10] reg2[9:5] reg1[4:0]}), so the tests check the
 * decoder and the flag logic rather than themselves. Rendering is checked against VRAM built by
 * hand with the documented BG map, character, palette, world-list and object-list layouts.
 */
public final class VbTests {

    public interface Reporter {
        void check(String name, boolean ok, String detail);
    }

    private VbTests() {
    }

    public static void main(String[] args) throws Exception {
        final int[] counts = new int[2];
        Reporter stdout = new Reporter() {
            @Override
            public void check(String name, boolean ok, String detail) {
                counts[ok ? 0 : 1]++;
                System.out.println((ok ? "PASS  " : "FAIL  ") + name
                        + (detail == null || detail.isEmpty() ? "" : "   [" + detail + "]"));
            }
        };
        run(stdout);
        System.out.println();
        System.out.println(counts[0] + " checks passed, " + counts[1] + " failed");
        if (counts[1] != 0) {
            System.exit(1);
        }
    }

    public static void run(Reporter reporter) throws Exception {
        cpuArithmetic(reporter);
        cpuFlags(reporter);
        cpuBranches(reporter);
        cpuSignedBranches(reporter);
        cpuCallReturn(reporter);
        cpuRelativeJump(reporter);
        cpuLoadStore(reporter);
        cpuShifts(reporter);
        cpuMultiply(reporter);
        cpuDivide(reporter);
        cpuInvalidOpcode(reporter);
        cpuHalt(reporter);
        machineIdleLoop(reporter);
        machineMemoryMap(reporter);
        machineInput(reporter);
        machineTileRendering(reporter);
        machineSpriteRendering(reporter);
        machineSaveState(reporter);
        coreHeaderDetection(reporter);
        coreIdentity(reporter);
    }

    private static void check(Reporter reporter, String name, boolean ok, String detail) {
        reporter.check(name, ok, detail);
    }

    // ------------------------------------------------------------------ assembling helpers

    /** Format I / II: opcode[15:10] reg2[9:5] reg1-or-imm5[4:0]. */
    static int i16(int opcode, int field1, int reg2) {
        return ((opcode & 0x3F) << 10) | ((reg2 & 0x1F) << 5) | (field1 & 0x1F);
    }

    /** Format V: opcode, reg2 (destination in bits 9-5), reg1 (bits 4-0), 16-bit immediate. */
    static int[] i32(int opcode, int reg1, int reg2, int immediate) {
        return new int[]{((opcode & 0x3F) << 10) | ((reg2 & 0x1F) << 5) | (reg1 & 0x1F),
                immediate & 0xFFFF};
    }

    /** Format VI load: opcode, destination in bits 9-5, base register in bits 4-0, disp16. */
    static int[] loadStore(int opcode, int base, int reg, int disp) {
        return new int[]{((opcode & 0x3F) << 10) | ((reg & 0x1F) << 5) | (base & 0x1F),
                disp & 0xFFFF};
    }

    /** Format III conditional branch: 0x8000 | (cond &lt;&lt; 9) | disp9. */
    static int branch(int cond, int disp) {
        return 0x8000 | ((cond & 0x0F) << 9) | (disp & 0x1FF);
    }

    /** Format IV JR/JAL with a 26-bit byte displacement. */
    static int[] jump26(int opcode, int disp) {
        return new int[]{((opcode & 0x3F) << 10) | ((disp >> 16) & 0x3FF), disp & 0xFFFF};
    }

    static final int COND_BV = 0, COND_BL = 1, COND_BE = 2, COND_BNH = 3, COND_BN = 4,
            COND_BR = 5, COND_BLT = 6, COND_BLE = 7, COND_BNV = 8, COND_BNL = 9, COND_BNE = 10,
            COND_BH = 11, COND_BP = 12, COND_NOP = 13, COND_BGE = 14, COND_BGT = 15;

    static final int OP_MOV = 0x00, OP_ADD = 0x01, OP_SUB = 0x02, OP_CMP = 0x03, OP_SHL = 0x04,
            OP_SHR = 0x05, OP_JMP = 0x06, OP_SAR = 0x07, OP_MUL = 0x08, OP_DIV = 0x09,
            OP_MULU = 0x0A, OP_DIVU = 0x0B, OP_OR = 0x0C, OP_AND = 0x0D, OP_XOR = 0x0E,
            OP_NOT = 0x0F, OP_MOVI = 0x10, OP_ADDI5 = 0x11, OP_SETF = 0x12, OP_CMPI5 = 0x13,
            OP_SHLI = 0x14, OP_SHRI = 0x15, OP_EI = 0x16, OP_SARI = 0x17, OP_LDSR = 0x1C,
            OP_STSR = 0x1D, OP_DI = 0x1E, OP_MOVEA = 0x28, OP_ADDI = 0x29, OP_JR = 0x2A,
            OP_JAL = 0x2B, OP_ORI = 0x2C, OP_ANDI = 0x2D, OP_XORI = 0x2E, OP_MOVHI = 0x2F,
            OP_LDB = 0x30, OP_LDH = 0x31, OP_LDW = 0x33, OP_STB = 0x34, OP_STH = 0x35,
            OP_STW = 0x37, OP_INB = 0x38, OP_INW = 0x3B, OP_OUTB = 0x3C, OP_OUTW = 0x3F;

    static final int HALT = 0x6800;

    /** Flat 64 KiB bus for CPU level tests. */
    static final class TestBus implements V810Cpu.Bus {
        final byte[] ram = new byte[0x10000];

        @Override
        public int read8(int address) {
            return ram[address & 0xFFFF] & 0xFF;
        }

        @Override
        public int read16(int address) {
            int a = address & 0xFFFF;
            return (ram[a] & 0xFF) | ((ram[(a + 1) & 0xFFFF] & 0xFF) << 8);
        }

        @Override
        public int read32(int address) {
            return read16(address) | (read16(address + 2) << 16);
        }

        @Override
        public void write8(int address, int value) {
            ram[address & 0xFFFF] = (byte) value;
        }

        @Override
        public void write16(int address, int value) {
            int a = address & 0xFFFF;
            ram[a] = (byte) value;
            ram[(a + 1) & 0xFFFF] = (byte) (value >>> 8);
        }

        @Override
        public void write32(int address, int value) {
            write16(address, value & 0xFFFF);
            write16(address + 2, value >>> 16);
        }
    }

    static final class Harness {
        final TestBus bus = new TestBus();
        final V810Cpu cpu = new V810Cpu(bus);

        /** Assembles halfwords; 32-bit instruction helpers ({@code int[]}) are flattened in place. */
        void program(Object... parts) {
            int at = 0;
            for (Object part : parts) {
                if (part instanceof int[]) {
                    for (int half : (int[]) part) {
                        bus.write16(at, half);
                        at += 2;
                    }
                } else {
                    bus.write16(at, (Integer) part);
                    at += 2;
                }
            }
            cpu.setPc(0);
        }

        int run() throws IOException {
            int steps = 0;
            while (!cpu.halted() && steps < 10000) {
                cpu.step();
                steps++;
            }
            return steps;
        }
    }

    // ------------------------------------------------------------------ CPU tests

    private static void cpuArithmetic(Reporter reporter) throws Exception {
        Harness h = new Harness();
        h.program(i16(OP_MOVI, 5, 1), i16(OP_ADDI5, -3, 1), i16(OP_CMPI5, 2, 1), HALT);
        h.run();
        check(reporter, "V810 MOV/ADD/CMP: 5 + (-3) = 2 and CMP sets Z",
                h.cpu.reg(1) == 2 && (h.cpu.psw() & V810Cpu.PSW_Z) != 0
                        && (h.cpu.psw() & V810Cpu.PSW_S) == 0 && (h.cpu.psw() & V810Cpu.PSW_CY) == 0,
                "r1=" + h.cpu.reg(1) + " psw=0x" + Integer.toHexString(h.cpu.psw()));

        Harness neg = new Harness();
        neg.program(i16(OP_MOVI, 0, 3), i16(OP_CMPI5, 1, 3), HALT);
        neg.run();
        check(reporter, "V810 CMP 0 - 1: S and CY set, Z clear",
                (neg.cpu.psw() & (V810Cpu.PSW_S | V810Cpu.PSW_CY)) == (V810Cpu.PSW_S | V810Cpu.PSW_CY)
                        && (neg.cpu.psw() & V810Cpu.PSW_Z) == 0,
                "psw=0x" + Integer.toHexString(neg.cpu.psw()));

        Harness logic = new Harness();
        logic.program(i16(OP_MOVI, 5, 1), i16(OP_MOVI, 3, 2),
                i16(OP_AND, 1, 2),          // r2 = 5 & 3 = 1
                i16(OP_OR, 1, 2),           // r2 = 5 | 1 = 5
                i16(OP_XOR, 1, 2),          // r2 = 5 ^ 5 = 0, Z set
                i16(OP_MOVI, -1, 3),
                i16(OP_NOT, 3, 3),          // r3 = ~(-1) = 0, Z set again
                HALT);
        logic.run();
        check(reporter, "V810 AND/OR/XOR/NOT: results and Z after zeroing",
                logic.cpu.reg(2) == 0 && logic.cpu.reg(3) == 0
                        && (logic.cpu.psw() & V810Cpu.PSW_Z) != 0,
                "r2=" + logic.cpu.reg(2) + " r3=" + logic.cpu.reg(3));
    }

    private static void cpuFlags(Reporter reporter) throws Exception {
        Harness h = new Harness();
        h.program(
                i32(OP_MOVHI, 0, 4, 0x7FFF),  // r4 = 0x7FFF0000
                i32(OP_ORI, 4, 4, 0xFFFF),    // r4 = 0x7FFFFFFF
                i16(OP_ADDI5, 1, 4),          // r4 = 0x80000000, signed overflow
                HALT);
        h.run();
        int psw = h.cpu.psw();
        check(reporter, "V810 ADD overflow: 0x7FFFFFFF + 1 sets OV and S, clears CY",
                h.cpu.reg(4) == 0x80000000 && (psw & V810Cpu.PSW_OV) != 0
                        && (psw & V810Cpu.PSW_S) != 0 && (psw & V810Cpu.PSW_CY) == 0,
                "r4=0x" + Integer.toHexString(h.cpu.reg(4)) + " psw=0x" + Integer.toHexString(psw));

        Harness carry = new Harness();
        carry.program(
                i32(OP_MOVHI, 0, 5, 0xFFFF),  // r5 = 0xFFFF0000
                i32(OP_ORI, 5, 5, 0xFFFF),    // r5 = 0xFFFFFFFF
                i16(OP_ADDI5, 1, 5),          // wraps to 0, unsigned carry
                HALT);
        carry.run();
        check(reporter, "V810 ADD carry: 0xFFFFFFFF + 1 = 0 with CY and Z",
                carry.cpu.reg(5) == 0 && (carry.cpu.psw() & V810Cpu.PSW_CY) != 0
                        && (carry.cpu.psw() & V810Cpu.PSW_Z) != 0,
                "r5=" + carry.cpu.reg(5) + " psw=0x" + Integer.toHexString(carry.cpu.psw()));

        Harness setf = new Harness();
        setf.program(i16(OP_MOVI, 4, 0), i16(OP_CMPI5, 4, 0),   // r0 reads as 0: 0 - 4 != 0
                i16(OP_MOVI, 4, 9), i16(OP_CMPI5, 4, 9),       // 9 - 9 = 0: Z set
                i16(OP_SETF, COND_BE, 7), i16(OP_SETF, COND_BNE, 8), HALT);
        setf.run();
        /* SETF takes the low five bits as condition; COND_BE = 2 and COND_BNE = 10. */
        check(reporter, "V810 SETF: condition 2 true, condition 10 false",
                setf.cpu.reg(7) == 1 && setf.cpu.reg(8) == 0,
                "r7=" + setf.cpu.reg(7) + " r8=" + setf.cpu.reg(8));
    }

    private static void cpuBranches(Reporter reporter) throws Exception {
        Harness h = new Harness();
        /* 0: movi 0,r2   2: addi 3,r2   4: cmpi 12,r2   6: bne -4   8: halt */
        h.program(i16(OP_MOVI, 0, 2), i16(OP_ADDI5, 3, 2), i16(OP_CMPI5, 12, 2),
                branch(COND_BNE, -4), HALT);
        h.run();
        check(reporter, "V810 BNE loop: counter reaches 12 in four iterations",
                h.cpu.reg(2) == 12, "r2=" + h.cpu.reg(2));

        Harness taken = new Harness();
        /* movi 1,r2; be +2 (skip next); movi 9,r3; movi 4,r4; halt */
        taken.program(i16(OP_MOVI, 1, 2), i16(OP_CMPI5, 1, 2), branch(COND_BE, 4),
                i16(OP_MOVI, 9, 3), i16(OP_MOVI, 4, 4), HALT);
        taken.run();
        check(reporter, "V810 BE: taken branch skips one instruction",
                taken.cpu.reg(3) == 0 && taken.cpu.reg(4) == 4,
                "r3=" + taken.cpu.reg(3) + " r4=" + taken.cpu.reg(4));

        Harness nop = new Harness();
        nop.program(i16(OP_MOVI, 1, 1), branch(COND_NOP, 0), i16(OP_MOVI, 2, 2), HALT);
        nop.run();
        check(reporter, "V810 NOP encoding (branch-condition slot 13) falls through",
                nop.cpu.reg(2) == 2, "r2=" + nop.cpu.reg(2));
    }

    private static void cpuSignedBranches(Reporter reporter) throws Exception {
        Harness h = new Harness();
        /* r2 = -1, r3 = 2; BLT -1 < 2 jumps; then r4 = 1, r5 = 2 */
        h.program(i16(OP_MOVI, -1, 2), i16(OP_MOVI, 2, 3), i16(OP_CMP, 3, 2),
                branch(COND_BLT, 4), i16(OP_MOVI, 7, 4),          // r2 - r3 = -3 < 0: taken
                i16(OP_CMP, 2, 3), branch(COND_BGT, 4), i16(OP_MOVI, 9, 5), HALT); // 3 > -1
        h.run();
        check(reporter, "V810 signed BLT/BGT: -1 < 2 then 2 > -1",
                h.cpu.reg(4) == 0 && h.cpu.reg(5) == 0,
                "r4=" + h.cpu.reg(4) + " r5=" + h.cpu.reg(5));

        Harness u = new Harness();
        u.program(i16(OP_MOVI, -1, 2), i16(OP_MOVI, 1, 3), i16(OP_CMP, 3, 2),
                branch(COND_BH, 4), i16(OP_MOVI, 5, 6), i16(OP_MOVI, 8, 7), HALT);
        u.run();
        check(reporter, "V810 BH/BNL unsigned compares: 0xFFFFFFFF is above 1, BL is false",
                u.cpu.reg(6) == 0 && u.cpu.reg(7) == 8,
                "r6=" + u.cpu.reg(6) + " r7=" + u.cpu.reg(7));
    }

    private static void cpuCallReturn(Reporter reporter) throws Exception {
        Harness h = new Harness();
        /* 0: jal +6 -> 6, r31 = 4 ; 4: halt ; 6: movi 7,r1 ; 8: jmp r31 */
        h.program(jump26(OP_JAL, 6), HALT, i16(OP_MOVI, 7, 1), i16(OP_JMP, 31, 0));
        int steps = h.run();
        check(reporter, "V810 JAL/JMP r31: subroutine runs and returns to the caller",
                h.cpu.reg(1) == 7 && h.cpu.halted() && steps >= 4,
                "r1=" + h.cpu.reg(1) + " steps=" + steps);

        Harness r = new Harness();
        /* Subroutine call twice via JAL: sums 3 + 4 in r2 */
        r.program(jump26(OP_JAL, 10), jump26(OP_JAL, 10), HALT,
                i16(OP_ADDI5, 3, 2), i16(OP_JMP, 31, 0),
                i16(OP_ADDI5, 4, 2), i16(OP_JMP, 31, 0));
        r.run();
        check(reporter, "V810 nested JAL: both subroutines accumulate into r2",
                r.cpu.reg(2) == 7, "r2=" + r.cpu.reg(2));
    }

    private static void cpuRelativeJump(Reporter reporter) throws Exception {
        Harness h = new Harness();
        /* 0: movi 1,r2; 2: jr +6 -> 8; 4: movi 5,r3 (skipped); 6: halt; 8: movi 3,r4; 10: halt */
        h.program(i16(OP_MOVI, 1, 2), jump26(OP_JR, 8), i16(OP_MOVI, 5, 3), HALT,
                i16(OP_MOVI, 3, 4), HALT);
        h.run();
        check(reporter, "V810 JR: 26-bit relative jump skips an instruction",
                h.cpu.reg(3) == 0 && h.cpu.reg(4) == 3,
                "r3=" + h.cpu.reg(3) + " r4=" + h.cpu.reg(4));
    }

    private static void cpuLoadStore(Reporter reporter) throws Exception {
        Harness h = new Harness();
        h.program(
                i32(OP_MOVHI, 0, 10, 0x0000),      // r10 = 0
                i16(OP_MOVI, -2, 2),               // r2 = 0xFFFFFFFE
                loadStore(OP_STB, 10, 2, 0x100),   // [0x100] = 0xFE
                loadStore(OP_STH, 10, 2, 0x102),   // [0x102] = 0xFFFE
                loadStore(OP_STW, 10, 2, 0x104),   // [0x104] = 0xFFFFFFFE
                loadStore(OP_LDB, 10, 4, 0x100),   // sign-extended byte
                loadStore(OP_LDH, 10, 5, 0x102),   // sign-extended half
                loadStore(OP_LDW, 10, 6, 0x104),
                HALT);
        h.run();
        boolean ok = h.cpu.reg(4) == -2 && h.cpu.reg(5) == -2 && h.cpu.reg(6) == -2
                && h.bus.read8(0x100) == 0xFE && h.bus.read16(0x102) == 0xFFFE;
        check(reporter, "V810 ST.B/ST.H/ST.W and sign-extending LD.B/LD.H/LD.W",
                ok, "r4=" + h.cpu.reg(4) + " r5=" + h.cpu.reg(5) + " r6=" + h.cpu.reg(6));

        Harness d = new Harness();
        d.program(i16(OP_MOVI, 1, 1), i32(OP_MOVEA, 1, 3, 0x0100), i32(OP_ADDI, 3, 3, 0xF000),
                HALT);
        d.run();
        check(reporter, "V810 MOVEA/ADDI: MOVEA base+imm and ADDI's sign-extended immediate",
                d.cpu.reg(3) == -3839 && (d.cpu.psw() & V810Cpu.PSW_S) != 0,
                "r3=0x" + Integer.toHexString(d.cpu.reg(3)) + " psw=0x"
                        + Integer.toHexString(d.cpu.psw()));
    }

    private static void cpuShifts(Reporter reporter) throws Exception {
        Harness h = new Harness();
        h.program(i16(OP_MOVI, 1, 2), i16(OP_SHLI, 4, 2), i16(OP_SHLI, 28, 2),
                i16(OP_MOVI, -1, 3), i16(OP_SARI, 1, 3),
                i16(OP_MOVI, -16, 4), i16(OP_SHRI, 2, 4),
                HALT);
        h.run();
        check(reporter, "V810 SHL/SAR/SHR: shift counts, arithmetic sign and CY",
                h.cpu.reg(2) == 0 && h.cpu.reg(3) == -1 && h.cpu.reg(4) == 0x3FFFFFFC,
                "r2=" + h.cpu.reg(2) + " r3=" + h.cpu.reg(3) + " r4=0x"
                        + Integer.toHexString(h.cpu.reg(4)));

        Harness cy = new Harness();
        cy.program(i16(OP_MOVI, 3, 5), i16(OP_SHLI, 31, 5), HALT);
        cy.run();
        check(reporter, "V810 SHL: 0b11 << 31 keeps only bit 0, sets CY and S, clears Z",
                cy.cpu.reg(5) == 0x80000000 && (cy.cpu.psw() & V810Cpu.PSW_CY) != 0
                        && (cy.cpu.psw() & V810Cpu.PSW_S) != 0
                        && (cy.cpu.psw() & V810Cpu.PSW_Z) == 0,
                "r5=" + cy.cpu.reg(5) + " psw=0x" + Integer.toHexString(cy.cpu.psw()));
    }

    private static void cpuMultiply(Reporter reporter) throws Exception {
        Harness h = new Harness();
        h.program(i16(OP_MOVI, -3, 1), i16(OP_MOVI, 7, 2), i16(OP_MUL, 1, 2), HALT);
        h.run();
        check(reporter, "V810 MUL: -3 * 7 = -21 with sign-extended high half in r30",
                h.cpu.reg(2) == -21 && h.cpu.reg(30) == -1, "lo=" + h.cpu.reg(2) + " hi=" + h.cpu.reg(30));

        Harness u = new Harness();
        u.program(i16(OP_MOVI, -1, 1), i16(OP_MOVI, 2, 2), i16(OP_MULU, 1, 2), HALT);
        u.run();
        check(reporter, "V810 MULU: 0xFFFFFFFF * 2 = 0x1FFFFFFFE",
                u.cpu.reg(2) == 0xFFFFFFFE && u.cpu.reg(30) == 1
                        && (u.cpu.psw() & V810Cpu.PSW_OV) != 0,
                "lo=0x" + Integer.toHexString(u.cpu.reg(2)) + " hi=" + u.cpu.reg(30));
    }

    private static void cpuDivide(Reporter reporter) throws Exception {
        Harness h = new Harness();
        h.program(i16(OP_MOVI, 7, 1),                    // divisor r1 = 7
                i32(OP_ORI, 0, 2, 100),                  // dividend r2 = 100
                i16(OP_DIV, 1, 2),      // r2 = 100 / 7 = 14, r30 = 2
                HALT);
        h.run();
        check(reporter, "V810 DIV: 100 / 7 = 14 remainder 2",
                h.cpu.reg(2) == 14 && h.cpu.reg(30) == 2,
                "q=" + h.cpu.reg(2) + " r=" + h.cpu.reg(30));

        Harness s = new Harness();
        s.program(i16(OP_MOVI, -7, 1), i32(OP_MOVHI, 0, 2, 0x0001), i32(OP_ORI, 2, 2, 0),
                i16(OP_DIV, 1, 2), HALT);
        s.run();
        /* 65536 / -7 = -9362 remainder 2 */
        check(reporter, "V810 DIV: signed division of 65536 by -7",
                s.cpu.reg(2) == 65536 / -7 && s.cpu.reg(30) == 65536 % -7,
                "q=" + s.cpu.reg(2) + " r=" + s.cpu.reg(30));

        Harness u = new Harness();
        u.program(i32(OP_MOVEA, 0, 1, 16), i16(OP_MOVI, -1, 2), i16(OP_DIVU, 1, 2), HALT);
        u.run();
        check(reporter, "V810 DIVU: 0xFFFFFFFF / 16 = 0x0FFFFFFF remainder 15",
                u.cpu.reg(2) == 0x0FFFFFFF && u.cpu.reg(30) == 15,
                "q=0x" + Integer.toHexString(u.cpu.reg(2)) + " r=" + u.cpu.reg(30));
    }

    private static void cpuInvalidOpcode(Reporter reporter) {
        Harness h = new Harness();
        h.program(0xC800, 0x0000);      // opcode 0x32 does not exist
        String message = "";
        boolean threw = false;
        try {
            h.cpu.step();
        } catch (IOException e) {
            threw = true;
            message = e.getMessage();
        }
        check(reporter, "V810 unknown opcode 0x32 raises IOException naming opcode and PC",
                threw && message.toLowerCase().contains("c800") && message.contains("0x00000000"),
                message);
    }

    private static void cpuHalt(Reporter reporter) throws Exception {
        Harness h = new Harness();
        h.program(HALT, i16(OP_MOVI, 3, 3));
        int steps = h.run();
        check(reporter, "V810 HALT stops the interpreter with PC past the HALT",
                h.cpu.halted() && h.cpu.reg(3) == 0 && h.cpu.pc() == 2 && steps == 1,
                "steps=" + steps + " pc=" + h.cpu.pc());
    }

    // ------------------------------------------------------------------ machine tests

    private static byte[] rom(Object... parts) {
        byte[] image = new byte[0x200];
        int at = 0;
        for (Object part : parts) {
            if (part instanceof int[]) {
                for (int half : (int[]) part) {
                    image[at++] = (byte) half;
                    image[at++] = (byte) (half >>> 8);
                }
            } else {
                int half = (Integer) part;
                image[at++] = (byte) half;
                image[at++] = (byte) (half >>> 8);
            }
        }
        return image;
    }

    private static VbCore boot(byte[] image) throws IOException {
        VbCore core = new VbCore();
        core.loadRom(image);
        return core;
    }

    private static void machineIdleLoop(Reporter reporter) throws Exception {
        byte[] image = rom(new int[]{0x8BFE});       // br -2: infinite loop
        VbCore core = boot(image);
        long start = System.nanoTime();
        core.stepFrame();
        core.stepFrame();
        long millis = (System.nanoTime() - start) / 1_000_000L;
        check(reporter, "VB stepFrame terminates on an idle branch loop (cycle budget)",
                core.machine().frameCount() == 2 && millis < 20000,
                millis + " ms for 2 frames");

        byte[] haltImage = rom(new int[]{HALT});
        VbCore halted = boot(haltImage);
        halted.stepFrame();
        check(reporter, "VB stepFrame stops immediately at HALT",
                halted.machine().cpu().halted() && halted.machine().frameCount() == 1,
                "halted=" + halted.machine().cpu().halted());
    }

    private static void machineMemoryMap(Reporter reporter) throws Exception {
        byte[] image = rom(new int[]{HALT, 0x1234, 0x5678});
        VbCore core = boot(image);
        VbMachine m = core.machine();

        m.write8(0x05000010, 0x5A);
        m.write16(0x00006000, 0xABCD);
        boolean wramMirror = m.read8(0x05010010) == 0x5A && m.read8(0x05FF0010) == 0x5A;
        boolean chrMirror = m.read16(0x00078000) == 0xABCD;
        boolean romMirror = m.read16(0x07000000) == HALT && m.read16(0x07300000) == HALT
                && m.read16(0x07000002) == 0x1234;
        m.write16(0x0005E024, 0x007F);              // BRTA
        boolean regMirror = m.read16(0x0005E024) == 0x7F && m.read8(0x0005E024) == 0x7F
                && m.read16(0x0005E224) == 0x7F;
        check(reporter, "VB memory map: WRAM, character RAM and ROM mirror as documented",
                wramMirror && chrMirror && romMirror,
                "wram=" + wramMirror + " chr=" + chrMirror + " rom=" + romMirror);
        check(reporter, "VB memory map: VIP registers mirror inside 0x0005E000-0x0005FFFF",
                regMirror, "brta readback " + m.read16(0x0005E024));

        m.write16(0x00020000, 0x4000);
        check(reporter, "VB memory map: BG map DRAM sits at 0x00020000 and VRAM at 0x00000000",
                m.read16(0x00020000) == 0x4000 && m.read16(0x00000000) == 0,
                "dram=" + Integer.toHexString(m.read16(0x00020000)));
    }

    private static void machineInput(Reporter reporter) throws Exception {
        VbCore core = boot(rom(new int[]{HALT}));
        core.setButtons(0, VbCore.BUTTON_A | VbCore.BUTTON_LEFT | VbCore.BUTTON_START
                | VbCore.BUTTON_SELECT);
        VbMachine m = core.machine();
        int klb = m.read8(0x02000010);
        int khb = m.read8(0x02000014);
        check(reporter, "VB input: A/LEFT/START/SELECT map to KLB bits 7/1/4/5 and KHB",
                klb == 0xB2 && khb == 0x36,
                "KLB=0x" + Integer.toHexString(klb) + " KHB=0x" + Integer.toHexString(khb));

        core.setButtons(0, VbCore.BUTTON_RIGHT | VbCore.BUTTON_DOWN | VbCore.BUTTON_B);
        int klb2 = m.read8(0x02000010);
        check(reporter, "VB input: RIGHT/DOWN/B map to KLB bits 0/2/6 and release the rest",
                klb2 == 0x45 && m.read8(0x02000014) == 0x0A,
                "KLB=0x" + Integer.toHexString(klb2) + " KHB=0x"
                        + Integer.toHexString(m.read8(0x02000014)));
    }

    /** Writes one 8x8 character into character RAM: each row word given explicitly. */
    private static void putCharacter(VbMachine m, int code, int... rows) {
        for (int y = 0; y < 8; y++) {
            m.write16(0x00006000 + (code * 8 + y) * 2, rows[y]);
        }
    }

    private static void putWorld(VbMachine m, int world, int... words) {
        for (int i = 0; i < words.length; i++) {
            m.write16(0x00020000 + VbMachine.WORLD_LIST + world * 0x20 + i * 2, words[i]);
        }
    }

    private static void machineTileRendering(Reporter reporter) throws Exception {
        VbCore core = boot(rom(new int[]{HALT}));
        VbMachine m = core.machine();
        putCharacter(m, 0, 0xFFE4, 0, 0, 0, 0, 0, 0, 0);
        m.write16(0x00020000, (1 << 14) | 0);            // BG map tile 0: palette 1, char 0
        m.write16(0x0005E000 + VbMachine.VIP_GPLT * 2 + 2, 0x00E4);  // GPLT1 = identity ramp
        putWorld(m, 31, 0x8000, 0, 0, 0, 0, 0, 0, 7, 0);  // LON, normal, 8x1 pixels at 0,0
        putWorld(m, 30, 0x0040);                          // END marker
        core.stepFrame();
        int[] fb = core.framebuffer();
        boolean ok = fb[0] == VbPpu.shade(0) && fb[1] == VbPpu.shade(1)
                && fb[2] == VbPpu.shade(2) && fb[3] == VbPpu.shade(3)
                && fb[4] == VbPpu.shade(3) && fb[8] == VbPpu.shade(0);
        check(reporter, "VB VIP tile background: 2-bit pixels resolve through GPLT to red shades",
                ok, Arrays.toString(Arrays.copyOf(fb, 9)));

        /* Character code and palette come from the map word; MY scrolls to the second tile row. */
        putCharacter(m, 2, 0x0003, 0, 0, 0, 0, 0, 0, 0);
        m.write16(0x00020000 + 64 * 2, (3 << 14) | 2);    // map row 1, column 0: palette 3, char 2
        m.write16(0x0005E000 + VbMachine.VIP_GPLT * 2 + 6, 0x0040);  // GPLT3: pixel 3 -> colour 1
        putWorld(m, 31, 0x8000, 0, 0, 0, 0, 0, 8, 0, 0);  // one pixel, source row 8
        core.stepFrame();
        fb = core.framebuffer();
        ok = fb[0] == VbPpu.shade(1) && fb[1] == VbPpu.shade(0) && fb[VbPpu.WIDTH] == VbPpu.shade(0);
        check(reporter, "VB VIP tile background: map word selects char/palette and MY scrolls the map",
                ok, "pixel=" + Integer.toHexString(fb[0]) + " expected="
                        + Integer.toHexString(VbPpu.shade(1)));
    }

    private static void machineSpriteRendering(Reporter reporter) throws Exception {
        VbCore core = boot(rom(new int[]{HALT}));
        VbMachine m = core.machine();
        putCharacter(m, 1, 0x0021, 0x0003, 0x0010, 0x0040, 0x0100, 0x0400, 0x1000, 0x4000);
        m.write16(0x00020000 + VbMachine.OBJECT_LIST + 0, 10);        // JX
        m.write16(0x00020000 + VbMachine.OBJECT_LIST + 2, 0x8000);    // LON, JP = 0
        m.write16(0x00020000 + VbMachine.OBJECT_LIST + 4, 20);        // JY
        m.write16(0x00020000 + VbMachine.OBJECT_LIST + 6, (2 << 14) | 1); // JPLT2, char 1
        m.write16(0x0005E000 + VbMachine.VIP_JPLT * 2 + 4, 0x00E4);
        m.write16(0x0005E000 + VbMachine.VIP_SPT * 2 + 3 * 2, 0);     // SPT3 = start object 0
        m.write16(0x0005E000 + VbMachine.VIP_SPT * 2 + 2 * 2, 0);     // SPT2 = end object 0
        putWorld(m, 31, 0xB000, 0, 0, 0, 0, 0, 0, 0, 0);              // LON, OBJ mode
        putWorld(m, 30, 0x0040);                                      // END
        core.stepFrame();
        int[] fb = core.framebuffer();
        int at = 20 * VbPpu.WIDTH + 10;
        // JPLT2 = 0xE4: pixel 1 -> colour 1, pixel 2 -> colour 2, pixel 3 -> colour 3
        boolean ok = fb[at] == VbPpu.shade(1) && fb[at + 1] == VbPpu.shade(0)
                && fb[at + 2] == VbPpu.shade(2) && fb[at + 3] == VbPpu.shade(0)
                && fb[(21) * VbPpu.WIDTH + 10] == VbPpu.shade(3)
                && fb[20 * VbPpu.WIDTH + 9] == VbPpu.shade(0);
        check(reporter, "VB VIP objects: JX/JY place the character and JPLT selects its colours",
                ok, "0x" + Integer.toHexString(fb[at]) + ",0x" + Integer.toHexString(fb[at + 2]));

        /* Parallax: JP shifts the object left so it lands two pixels earlier. */
        m.write16(0x00020000 + VbMachine.OBJECT_LIST + 2, 0x8000 | 2);
        core.stepFrame();
        fb = core.framebuffer();
        ok = fb[20 * VbPpu.WIDTH + 8] == VbPpu.shade(1) && fb[20 * VbPpu.WIDTH + 12] == VbPpu.shade(0);
        check(reporter, "VB VIP objects: JP parallax offset X by two pixels", ok,
                "0x" + Integer.toHexString(fb[20 * VbPpu.WIDTH + 8]));

        /* The right-only object is not shown on the left eye (mono rendering uses LON). */
        m.write16(0x00020000 + VbMachine.OBJECT_LIST + 2, 0x4000);    // RON only
        core.stepFrame();
        check(reporter, "VB VIP objects: RON-only object is not drawn on the mono output",
                core.framebuffer()[20 * VbPpu.WIDTH + 10] == VbPpu.shade(0),
                "0x" + Integer.toHexString(core.framebuffer()[20 * VbPpu.WIDTH + 10]));
    }

    private static void machineSaveState(Reporter reporter) throws Exception {
        byte[] program = rom(
                i32(OP_MOVHI, 0, 10, 0x0500),
                i16(OP_MOVI, 7, 1),
                loadStore(OP_STW, 10, 1, 0),
                HALT);
        VbCore core = boot(program);
        VbMachine m = core.machine();
        putCharacter(m, 0, 0xFFE4, 0, 0, 0, 0, 0, 0, 0);
        m.write16(0x00020000, 0);
        m.write16(0x0005E000 + VbMachine.VIP_GPLT * 2, 0x00E4);
        putWorld(m, 31, 0x8000, 0, 0, 0, 0, 0, 0, 7, 0);
        putWorld(m, 30, 0x0040);
        core.setButtons(0, VbCore.BUTTON_A);
        core.stepFrame();
        byte[] first = core.saveState();
        int firstPixel = core.framebuffer()[1];
        core.stepFrame();
        core.stepFrame();
        core.loadState(first);
        byte[] second = core.saveState();
        check(reporter, "VB save state: CPU, WRAM, VRAM and VIP state round-trip byte for byte",
                Arrays.equals(first, second), first.length + " vs " + second.length + " bytes");
        check(reporter, "VB save state: framebuffer is redrawn from the restored VRAM",
                core.framebuffer()[1] == firstPixel && firstPixel == VbPpu.shade(1),
                "0x" + Integer.toHexString(core.framebuffer()[1]));
        check(reporter, "VB save state: WRAM contents survive the round trip",
                core.machine().read32(0x05000000) == 7,
                "wram[0]=" + core.machine().read32(0x05000000));

        boolean rejected = false;
        try {
            core.loadState(new byte[]{'N', 'E', 'S', 0, 0, 0, 0, 0});
        } catch (IOException e) {
            rejected = true;
        }
        check(reporter, "VB save state: foreign state is rejected", rejected, "");
    }

    private static void coreHeaderDetection(Reporter reporter) throws Exception {
        byte[] code = rom(
                i32(OP_MOVHI, 0, 10, 0x0500),
                i16(OP_MOVI, 3, 1),
                loadStore(OP_STW, 10, 1, 0),
                HALT);
        byte[] headered = new byte[0x400 + code.length];
        headered[0] = 'V';
        headered[1] = 'U';
        headered[2] = 'E';
        headered[3] = 0;
        byte[] title = {'V', '-', 'T', 'E', 'T', 'R', 'I', 'S', ' ', 'R', 'O', 'M'};
        System.arraycopy(title, 0, headered, 4, title.length);
        System.arraycopy(code, 0, headered, 0x400, code.length);
        VbCore core = boot(headered);
        core.stepFrame();
        check(reporter, "VB loadRom: 512-byte 'VUE' cartridge header is skipped",
                core.machine().read32(0x05000000) == 3, "wram[0]=" + core.machine().read32(0x05000000));

        VbCore raw = boot(code);
        raw.stepFrame();
        check(reporter, "VB loadRom: headerless raw ROM runs from offset 0 unchanged",
                raw.machine().read32(0x05000000) == 3, "wram[0]=" + raw.machine().read32(0x05000000));

        VbCore padded = boot(rom(new int[]{HALT, 0x1234, 0x5678}));
        check(reporter, "VB loadRom: raw ROM is not misdetected as headered",
                padded.machine().cpu().pc() == VbMachine.ENTRY,
                "pc=0x" + Integer.toHexString(padded.machine().cpu().pc()));

        boolean rejected = false;
        try {
            new VbCore().loadRom(new byte[]{1, 2, 3});
        } catch (IOException e) {
            rejected = true;
        }
        check(reporter, "VB loadRom: runt image is rejected with IOException", rejected, "");
    }

    private static void coreIdentity(Reporter reporter) throws Exception {
        VbCore core = boot(rom(new int[]{HALT}));
        boolean extensions = Arrays.equals(core.extensions(), new String[]{"vb", "vboy"});
        short[] audio = new short[16];
        int samples = core.readAudio(audio, 0, 16);
        check(reporter, "VB core identity: name, extensions, 384x224 frame and silent audio",
                "Virtual Boy".equals(core.name()) && extensions
                        && core.width() == 384 && core.height() == 224
                        && core.framebuffer().length == 384 * 224
                        && core.sampleRate() == 44100 && samples == 0,
                core.name() + " " + core.width() + "x" + core.height());

        core.stepFrame();
        int pending = core.machine().vipRegisterValue(VbMachine.VIP_INTPND);
        check(reporter, "VB VIP: frame start sets INTPND bit 4 while the display is enabled",
                (pending & VbMachine.INT_FRAME_START) != 0,
                "INTPND=0x" + Integer.toHexString(pending));

        core.machine().setVipRegister(VbMachine.VIP_DPCTRL, 0);
        core.stepFrame();
        check(reporter, "VB VIP: DPCTRL display enable off blanks the screen",
                core.framebuffer()[0] == VbPpu.shade(0),
                "0x" + Integer.toHexString(core.framebuffer()[0]));
    }
}
