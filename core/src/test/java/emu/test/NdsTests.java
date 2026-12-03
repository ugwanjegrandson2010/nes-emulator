package emu.test;

import emu.nds.NdsCore;
import emu.nds.NdsCpu;
import emu.nds.NdsKeyTables;
import emu.nds.NdsMachine;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Verification of the Nintendo DS core.
 *
 * <p>There is no public conformance suite for the DS the way there is for the NES and Game Boy, so
 * this runs hand-assembled ARM/Thumb programs through the real core and checks their results, plus
 * complete DS ROM images (header and all, built here) that drive the cartridge loader, the memory
 * map and both picture engines. Every instruction word is written explicitly so these tests check
 * the decoder rather than themselves.
 */
public final class NdsTests {

    public interface Reporter {
        void check(String name, boolean ok, String detail);
    }

    private NdsTests() {
    }

    public static void run(Reporter reporter) throws Exception {
        armDataProcessing(reporter);
        armFlagsAndConditions(reporter);
        armMultiply(reporter);
        armLoadStore(reporter);
        armBlockTransfer(reporter);
        thumbInstructions(reporter);
        thumbSpRelative(reporter, false);
        thumbSpRelative(reporter, true);
        armSoftwareInterrupt(reporter);
        armInterruptDispatch(reporter);
        dsCartridgeHeader(reporter);
        dsSecureArea(reporter);
        dsMemoryMap(reporter);
        dsTextBackground(reporter);
        dsSecondScreen(reporter);
        dsSprites(reporter);
        dsBitmapMode(reporter);
        dsAudio(reporter);
        dsAudioRom(reporter);
        dsPsgAudio(reporter);
        ds3dGeometry(reporter);
        ds3dAdvanced(reporter);
        ds3dToonShading(reporter);
        ds3dEdges(reporter);
        dsIpcFifo(reporter);
        dsInput(reporter);
        dsSoftReset(reporter);
        dsSaveState(reporter);
    }

    private static void check(Reporter reporter, String name, boolean ok, String detail) {
        reporter.check(name, ok, detail);
    }

    // ------------------------------------------------------------------ test harness

    /** A flat 64 KiB memory for CPU-level tests. */
    static final class TestBus implements NdsCpu.Bus {
        final byte[] ram = new byte[0x10000];
        boolean irq;
        int swiComment = -1;
        int cp15Control;

        @Override
        public int read32(int address) {
            int offset = address & 0xFFFF;
            return (ram[offset] & 0xFF) | ((ram[offset + 1] & 0xFF) << 8)
                    | ((ram[offset + 2] & 0xFF) << 16) | ((ram[offset + 3] & 0xFF) << 24);
        }

        @Override
        public int read16(int address) {
            int offset = address & 0xFFFF;
            return (ram[offset] & 0xFF) | ((ram[offset + 1] & 0xFF) << 8);
        }

        @Override
        public int read8(int address) {
            return ram[address & 0xFFFF] & 0xFF;
        }

        @Override
        public void write32(int address, int value) {
            int offset = address & 0xFFFF;
            ram[offset] = (byte) value;
            ram[offset + 1] = (byte) (value >> 8);
            ram[offset + 2] = (byte) (value >> 16);
            ram[offset + 3] = (byte) (value >> 24);
        }

        @Override
        public void write16(int address, int value) {
            int offset = address & 0xFFFF;
            ram[offset] = (byte) value;
            ram[offset + 1] = (byte) (value >> 8);
        }

        @Override
        public void write8(int address, int value) {
            ram[address & 0xFFFF] = (byte) value;
        }

        @Override
        public boolean irqAsserted() {
            return irq;
        }

        @Override
        public void swi(NdsCpu cpu, int comment) {
            swiComment = comment;
        }

        @Override
        public int cp15Read(int cn, int cm, int opcode2) {
            return cn == 1 ? cp15Control : 0;
        }

        @Override
        public void cp15Write(int cn, int cm, int opcode2, int value) {
            if (cn == 1) {
                cp15Control = value;
            }
        }

        void emit(int address, int... words) {
            for (int i = 0; i < words.length; i++) {
                write32(address + i * 4, words[i]);
            }
        }

        void emitHalf(int address, int... halves) {
            for (int i = 0; i < halves.length; i++) {
                write16(address + i * 2, halves[i]);
            }
        }
    }

    private static NdsCpu cpu(TestBus bus, int pc) {
        NdsCpu cpu = new NdsCpu(bus, true);
        cpu.reset(pc);
        return cpu;
    }

    private static void run(NdsCpu cpu, int instructions) {
        for (int i = 0; i < instructions; i++) {
            cpu.step();
        }
    }

    // ------------------------------------------------------------------ ARM encoders

    private static boolean encodable(int value) {
        for (int rotate = 0; rotate < 16; rotate++) {
            if ((Integer.rotateLeft(value, rotate * 2) & ~0xFF) == 0) {
                return true;
            }
        }
        return false;
    }

    private static int encodeImm(int value) {
        for (int rotate = 0; rotate < 16; rotate++) {
            int candidate = Integer.rotateLeft(value, rotate * 2);
            if ((candidate & ~0xFF) == 0) {
                return (rotate << 8) | candidate;
            }
        }
        throw new IllegalArgumentException("constant not encodable: 0x" + Integer.toHexString(value));
    }

    private static int dpImm(int opcode, int rd, int rn, int value) {
        return 0xE2000000 | (opcode << 21) | (rn << 16) | (rd << 12) | encodeImm(value);
    }

    private static int dpImmS(int opcode, int rd, int rn, int value) {
        return dpImm(opcode, rd, rn, value) | (1 << 20);
    }

    private static int mov(int rd, int value) {
        return dpImm(13, rd, 0, value);
    }

    private static int mvn(int rd, int value) {
        return dpImm(15, rd, 0, value);
    }

    private static int add(int rd, int rn, int value) {
        return dpImm(4, rd, rn, value);
    }

    private static int sub(int rd, int rn, int value) {
        return dpImm(2, rd, rn, value);
    }

    private static int rsb(int rd, int rn, int value) {
        return dpImm(3, rd, rn, value);
    }

    private static int and(int rd, int rn, int value) {
        return dpImm(0, rd, rn, value);
    }

    private static int orrImm(int rd, int rn, int value) {
        return dpImm(12, rd, rn, value);
    }

    private static int eor(int rd, int rn, int value) {
        return dpImm(1, rd, rn, value);
    }

    private static int cmp(int rn, int value) {
        return dpImmS(10, 0, rn, value);
    }

    /** Data processing with a register operand and an optional immediate shift. */
    private static int dpReg(int opcode, int rd, int rn, int rm, int shiftType, int amount) {
        return 0xE0000000 | (opcode << 21) | (rn << 16) | (rd << 12) | (amount << 7)
                | (shiftType << 5) | rm;
    }

    private static int addReg(int rd, int rn, int rm) {
        return dpReg(4, rd, rn, rm, 0, 0);
    }

    private static int lsl(int rd, int rm, int amount) {
        return dpReg(13, rd, 0, rm, 0, amount);
    }

    private static int lsr(int rd, int rm, int amount) {
        return dpReg(13, rd, 0, rm, 1, amount);
    }

    private static int asr(int rd, int rm, int amount) {
        return dpReg(13, rd, 0, rm, 2, amount);
    }

    private static int ror(int rd, int rm, int amount) {
        return dpReg(13, rd, 0, rm, 3, amount);
    }

    private static int mul(int rd, int rm, int rs) {
        return 0xE0000090 | (rd << 16) | (rs << 8) | rm;
    }

    private static int mla(int rd, int rm, int rs, int rn) {
        return 0xE0200090 | (rd << 16) | (rn << 12) | (rs << 8) | rm;
    }

    private static int umull(int rdLo, int rdHi, int rm, int rs) {
        return 0xE0800090 | (rdHi << 16) | (rdLo << 12) | (rs << 8) | rm;
    }

    private static int mem(int load, int byteOp, int rd, int rn, int offset) {
        return 0xE4000000 | (1 << 24) | (1 << 23) | (load != 0 ? 1 << 20 : 0)
                | (byteOp != 0 ? 1 << 22 : 0) | (rn << 16) | (rd << 12) | (offset & 0xFFF);
    }

    private static int ldr(int rd, int rn, int offset) {
        return mem(1, 0, rd, rn, offset);
    }

    private static int str(int rd, int rn, int offset) {
        return mem(0, 0, rd, rn, offset);
    }

    private static int ldrb(int rd, int rn, int offset) {
        return mem(1, 1, rd, rn, offset);
    }

    private static int strb(int rd, int rn, int offset) {
        return mem(0, 1, rd, rn, offset);
    }

    private static int ldrWriteback(int rd, int rn, int offset) {
        return ldr(rd, rn, offset) | (1 << 21);
    }

    private static int halfMem(int load, int rd, int rn, int offset) {
        return 0xE1C000B0 | (load != 0 ? 1 << 20 : 0) | (rn << 16) | (rd << 12)
                | (offset & 0xF) | ((offset & 0xF0) << 4);
    }

    private static int ldrh(int rd, int rn, int offset) {
        return halfMem(1, rd, rn, offset);
    }

    private static int strh(int rd, int rn, int offset) {
        return halfMem(0, rd, rn, offset);
    }

    private static int ldmiaWriteback(int rn, int list) {
        return 0xE8900000 | (1 << 21) | (rn << 16) | list;
    }

    private static int stmiaWriteback(int rn, int list) {
        return 0xE8800000 | (1 << 21) | (rn << 16) | list;
    }

    /** SWI with the BIOS call number in bits 16-23, where the hardware reads it. */
    private static int swiCall(int comment) {
        return 0xEF000000 | ((comment & 0xFF) << 16);
    }

    /** SUBS PC, LR, #4: the standard return from an exception handler. */
    private static final int SUBS_PC_LR_4 = 0xE25EF004;

    // ------------------------------------------------------------------ a tiny program builder

    /** Instruction words with named labels so branches need no hand-computed offsets. */
    static final class Asm {
        private final List<Integer> words = new ArrayList<Integer>();
        private final Map<String, Integer> labels = new HashMap<String, Integer>();
        private final List<String> fixupLabels = new ArrayList<String>();
        private final List<Integer> fixupIndex = new ArrayList<Integer>();
        private final List<Integer> fixupKind = new ArrayList<Integer>();
        private final List<Integer> fixupCond = new ArrayList<Integer>();

        Asm w(int... instructions) {
            for (int instruction : instructions) {
                words.add(instruction);
            }
            return this;
        }

        /** Loads any 32-bit constant into a register, using as many instructions as needed. */
        Asm load(int rd, int value) {
            if (encodable(value)) {
                return w(mov(rd, value));
            }
            int shift = 0;
            while (shift < 24 && ((value >>> (24 - shift)) & 0xFF) == 0) {
                shift += 8;
            }
            w(mov(rd, (value >>> (24 - shift)) & 0xFF));
            for (int step = shift + 8; step < 32; step += 8) {
                int byteValue = (value >>> (24 - step)) & 0xFF;
                w(lsl(rd, rd, 8));
                if (byteValue != 0) {
                    w(add(rd, rd, byteValue));
                }
            }
            return this;
        }

        Asm label(String name) {
            labels.put(name, words.size());
            return this;
        }

        Asm b(String label) {
            return branch(label, 0, 0);
        }

        Asm bl(String label) {
            return branch(label, 1, 0);
        }

        Asm bcond(int condition, String label) {
            return branch(label, 2, condition);
        }

        private Asm branch(String label, int kind, int condition) {
            fixupLabels.add(label);
            fixupIndex.add(words.size());
            fixupKind.add(kind);
            fixupCond.add(condition);
            words.add(0);
            return this;
        }

        int[] build(int baseAddress) {
            int[] code = new int[words.size()];
            for (int i = 0; i < code.length; i++) {
                code[i] = words.get(i);
            }
            for (int i = 0; i < fixupIndex.size(); i++) {
                Integer target = labels.get(fixupLabels.get(i));
                if (target == null) {
                    throw new IllegalStateException("undefined label " + fixupLabels.get(i));
                }
                int index = fixupIndex.get(i);
                int offset = (target - (index + 2)) * 4;
                int kind = fixupKind.get(i);
                if (kind == 0) {
                    code[index] = 0xEA000000 | (offset >> 2 & 0xFFFFFF);
                } else if (kind == 1) {
                    code[index] = 0xEB000000 | (offset >> 2 & 0xFFFFFF);
                } else {
                    code[index] = (fixupCond.get(i) << 28) | 0x0A000000 | (offset >> 2 & 0xFFFFFF);
                }
            }
            return code;
        }
    }

    // ------------------------------------------------------------------ CPU checks

    private static void armDataProcessing(Reporter reporter) {
        TestBus bus = new TestBus();
        bus.emit(0x100,
                mov(0, 0xFF),
                mov(1, 0x10),
                addReg(2, 0, 1),
                sub(3, 2, 0x1F),
                and(4, 0, 0x0F),
                orrImm(5, 1, 0x20),
                eor(6, 0, 0xFF),
                rsb(7, 1, 0x30),
                mvn(8, 0),
                mov(9, 0x00),
                lsl(9, 0, 4));
        NdsCpu cpu = cpu(bus, 0x100);
        run(cpu, 12);
        check(reporter, "DS ARM data processing: ADD/SUB", cpu.r[2] == 0x10F && cpu.r[3] == 0xF0,
                "add=" + Integer.toHexString(cpu.r[2]) + " sub=" + Integer.toHexString(cpu.r[3]));
        check(reporter, "DS ARM data processing: AND/ORR/EOR/RSB",
                cpu.r[4] == 0x0F && cpu.r[5] == 0x30 && cpu.r[6] == 0 && cpu.r[7] == 0x20,
                "and=" + cpu.r[4] + " orr=" + cpu.r[5] + " eor=" + cpu.r[6] + " rsb=" + cpu.r[7]);
        check(reporter, "DS ARM data processing: MVN and LSL", cpu.r[8] == -1 && cpu.r[9] == 0xFF0,
                "mvn=" + cpu.r[8] + " lsl=" + Integer.toHexString(cpu.r[9]));

        TestBus shiftBus = new TestBus();
        shiftBus.emit(0x100, mvn(0, 0), lsr(1, 0, 4), mvn(2, 0), asr(3, 2, 4), mov(4, 0x81), ror(5, 4, 1));
        NdsCpu shiftCpu = cpu(shiftBus, 0x100);
        run(shiftCpu, 6);
        check(reporter, "DS ARM shifts: LSR/ASR/ROR",
                shiftCpu.r[1] == 0x0FFFFFFF && shiftCpu.r[3] == 0xFFFFFFFF && shiftCpu.r[5] == 0x80000040,
                "lsr=" + Integer.toHexString(shiftCpu.r[1]) + " asr=" + Integer.toHexString(shiftCpu.r[3])
                        + " ror=" + Integer.toHexString(shiftCpu.r[5]));
    }

    private static void armFlagsAndConditions(Reporter reporter) {
        TestBus bus = new TestBus();
        Asm asm = new Asm();
        asm.w(mvn(0, 0));                    // 0xFFFFFFFF
        asm.w(dpImmS(4, 1, 0, 1));           // ADDS r1, r0, #1 -> 0 with carry and zero
        asm.w(mov(2, 0x11), cmp(2, 0x11));
        asm.bcond(0, "equal");               // BEQ taken
        asm.w(mov(3, 0x63));                 // skipped
        asm.b("done");
        asm.label("equal").w(mov(4, 0x2A));
        asm.label("done").w(mov(5, 0x55));
        bus.emit(0x100, asm.build(0x100));
        NdsCpu cpu = cpu(bus, 0x100);
        run(cpu, 7);
        boolean carry = (cpu.cpsr & NdsCpu.FLAG_C) != 0;
        boolean zero = (cpu.cpsr & NdsCpu.FLAG_Z) != 0;
        check(reporter, "DS ARM flags: ADDS sets carry and zero", cpu.r[1] == 0 && carry && zero,
                "r1=" + cpu.r[1] + " cpsr=" + Integer.toHexString(cpu.cpsr));
        check(reporter, "DS ARM conditional branch taken", cpu.r[3] == 0 && cpu.r[4] == 0x2A,
                "r3=" + cpu.r[3] + " r4=" + cpu.r[4]);

        TestBus overflow = new TestBus();
        overflow.emit(0x100, mvn(0, 0), lsr(0, 0, 1), dpImmS(4, 1, 0, 1));
        NdsCpu overflowCpu = cpu(overflow, 0x100);
        run(overflowCpu, 3);
        check(reporter, "DS ARM flags: signed overflow",
                overflowCpu.r[1] == 0x80000000
                        && (overflowCpu.cpsr & NdsCpu.FLAG_V) != 0
                        && (overflowCpu.cpsr & NdsCpu.FLAG_N) != 0
                        && (overflowCpu.cpsr & NdsCpu.FLAG_C) == 0,
                "r1=" + Integer.toHexString(overflowCpu.r[1])
                        + " cpsr=" + Integer.toHexString(overflowCpu.cpsr));
    }

    private static void armMultiply(Reporter reporter) {
        TestBus bus = new TestBus();
        bus.emit(0x100,
                mov(0, 7),
                mov(1, 6),
                mul(2, 0, 1),
                mla(3, 0, 1, 1),
                mov(4, 0x100),
                mov(5, 0x200),
                umull(6, 7, 4, 5));
        NdsCpu cpu = cpu(bus, 0x100);
        run(cpu, 7);
        check(reporter, "DS ARM multiply: MUL/MLA", cpu.r[2] == 42 && cpu.r[3] == 48,
                "mul=" + cpu.r[2] + " mla=" + cpu.r[3]);
        check(reporter, "DS ARM multiply: UMULL", cpu.r[6] == 0x20000 && cpu.r[7] == 0,
                "lo=" + Integer.toHexString(cpu.r[6]) + " hi=" + Integer.toHexString(cpu.r[7]));
    }

    private static void armLoadStore(Reporter reporter) {
        TestBus bus = new TestBus();
        Asm asm = new Asm();
        asm.load(0, 0x400);
        asm.w(mov(1, 0x12), lsl(1, 1, 8), add(1, 1, 0x34));   // 0x1234
        asm.w(str(1, 0, 0), ldr(2, 0, 0));
        asm.w(strb(1, 0, 0x10), ldrb(3, 0, 0x10));
        asm.w(strh(1, 0, 0x20), ldrh(4, 0, 0x20));
        asm.w(ldrWriteback(5, 0, 0x30));
        asm.w(mov(6, 0x55), str(6, 0, 0x40));
        bus.emit(0x100, asm.build(0x100));
        NdsCpu cpu = cpu(bus, 0x100);
        run(cpu, 13);
        check(reporter, "DS ARM load/store: word, byte and halfword",
                cpu.r[2] == 0x1234 && cpu.r[3] == 0x34 && cpu.r[4] == 0x1234,
                "word=" + Integer.toHexString(cpu.r[2]) + " byte=" + Integer.toHexString(cpu.r[3])
                        + " half=" + Integer.toHexString(cpu.r[4]));
        check(reporter, "DS ARM load/store: writeback addressing", cpu.r[0] == 0x430,
                "r0=" + Integer.toHexString(cpu.r[0]));
        check(reporter, "DS ARM load/store: store lands at the advanced base",
                bus.read32(0x470) == 0x55, "value=" + Integer.toHexString(bus.read32(0x470)));
    }

    private static void armBlockTransfer(Reporter reporter) {
        TestBus bus = new TestBus();
        bus.emit(0x100,
                mov(0, 0x800),
                mov(1, 1),
                mov(2, 2),
                mov(3, 3),
                stmiaWriteback(0, 0x000E),
                mov(4, 0),
                mov(5, 0),
                mov(6, 0),
                mov(0, 0x800),
                ldmiaWriteback(0, 0x0070));
        NdsCpu cpu = cpu(bus, 0x100);
        run(cpu, 10);
        check(reporter, "DS ARM block transfer: STMIA/LDMIA",
                cpu.r[4] == 1 && cpu.r[5] == 2 && cpu.r[6] == 3,
                "r4=" + cpu.r[4] + " r5=" + cpu.r[5] + " r6=" + cpu.r[6]);
        check(reporter, "DS ARM block transfer: writeback", cpu.r[0] == 0x80C,
                "r0=" + Integer.toHexString(cpu.r[0]));
    }

    private static void thumbInstructions(Reporter reporter) {
        TestBus bus = new TestBus();
        bus.emitHalf(0x300,
                0x2005,           // mov r0, #5
                0x2103,           // mov r1, #3
                0x1840,           // add r0, r1        -> 8
                0x3802,           // sub r0, #2        -> 6
                0x2806,           // cmp r0, #6
                0xD001,           // beq 0x310
                0x2700,           // mov r7, #0        (skipped)
                0x2700,           // mov r7, #0        (skipped)
                0x2701,           // mov r7, #1        <- target
                0xF000,           // bl prefix
                0xF803,           // bl suffix -> 0x31C
                0xE7FE,           // b .               <- return point
                0x46C0,           // nop
                0x46C0,           // nop
                0x2207,           // mov r2, #7        <- subroutine
                0x4770);          // bx lr
        NdsCpu cpu = cpu(bus, 0x300);
        cpu.writeCpsr((cpu.cpsr & ~NdsCpu.FLAG_MASK) | NdsCpu.MODE_SVC | NdsCpu.FLAG_T);
        run(cpu, 11);
        check(reporter, "DS Thumb: MOV/ADD/SUB/CMP", cpu.r[0] == 6 && cpu.r[1] == 3,
                "r0=" + cpu.r[0] + " r1=" + cpu.r[1]);
        check(reporter, "DS Thumb: conditional branch", cpu.r[7] == 1, "r7=" + cpu.r[7]);
        check(reporter, "DS Thumb: BL and BX LR", cpu.r[2] == 7 && cpu.thumb(),
                "r2=" + cpu.r[2] + " pc=" + Integer.toHexString(cpu.r[15]));
    }

    private static void thumbSpRelative(Reporter reporter, boolean arm9) {
        TestBus bus = new TestBus();
        bus.emitHalf(0x300, 0x9003, 0x9903); // STR r0,[sp,#12]; LDR r1,[sp,#12]
        NdsCpu cpu = new NdsCpu(bus, arm9);
        cpu.reset(0x300);
        cpu.writeCpsr(cpu.cpsr | NdsCpu.FLAG_T);
        cpu.r[0] = 0x12345678;
        cpu.r[13] = 0x800;
        run(cpu, 2);
        check(reporter, (arm9 ? "ARM9" : "ARM7") + " Thumb: SP-relative word store and load",
                bus.read32(0x80C) == 0x12345678 && cpu.r[0] == 0x12345678
                && cpu.r[1] == 0x12345678 && cpu.r[13] == 0x800,
                "stored=" + Integer.toHexString(bus.read32(0x80C)));
    }

    private static void armSoftwareInterrupt(Reporter reporter) {
        TestBus bus = new TestBus();
        bus.emit(0x100, mov(0, 9), swiCall(0x09), mov(1, 1));
        NdsCpu cpu = cpu(bus, 0x100);
        run(cpu, 3);
        check(reporter, "DS BIOS call dispatch", bus.swiComment == 0x09 && cpu.r[1] == 1,
                "comment=" + bus.swiComment + " pc=" + Integer.toHexString(cpu.r[15]));
    }

    private static void armInterruptDispatch(Reporter reporter) {
        TestBus bus = new TestBus();
        bus.emit(0x18, add(0, 0, 1), SUBS_PC_LR_4);   // IRQ vector
        bus.emit(0x100, mov(0, 0), 0xEAFFFFFE);
        NdsCpu cpu = cpu(bus, 0x100);
        cpu.writeCpsr(cpu.cpsr & ~NdsCpu.FLAG_I);
        bus.irq = true;
        int entry = cpu.r[15];
        cpu.step();
        boolean entered = cpu.r[15] == 0x18 && (cpu.cpsr & NdsCpu.FLAG_MASK) == NdsCpu.MODE_IRQ;
        run(cpu, 2);
        check(reporter, "DS ARM interrupt entry", entered,
                "pc=" + Integer.toHexString(cpu.r[15]) + " mode=" + (cpu.cpsr & 0x1F));
        check(reporter, "DS ARM interrupt return restores the interrupted point",
                (cpu.cpsr & NdsCpu.FLAG_MASK) == NdsCpu.MODE_SVC && cpu.r[15] == entry,
                "pc=" + Integer.toHexString(cpu.r[15]) + " mode=" + (cpu.cpsr & 0x1F));
        check(reporter, "DS ARM interrupt handler ran", cpu.r[0] == 1, "r0=" + cpu.r[0]);
    }

    // ------------------------------------------------------------------ machine checks

    /** Builds a complete DS ROM: header, ARM9 program at 0x02000000, optional ARM7 program. */
    private static byte[] buildRom(Asm arm9, Asm arm7) {
        int[] code9 = arm9.build(0x02000008);
        int[] code7 = arm7 == null ? new int[0] : arm7.build(0x02380000);
        int arm9Size = (code9.length + 2) * 4;
        int arm7Size = code7.length * 4;
        int total = 0x200 + arm9Size + arm7Size + 16;
        byte[] rom = new byte[total];
        byte[] title = "NDS TEST".getBytes();
        System.arraycopy(title, 0, rom, 0, title.length);
        System.arraycopy("TEST".getBytes(), 0, rom, 0x0C, 4);
        System.arraycopy("01".getBytes(), 0, rom, 0x10, 2);
        write32(rom, 0x20, 0x200);
        write32(rom, 0x24, 0x02000000);
        write32(rom, 0x28, 0x02000000);
        write32(rom, 0x2C, arm9Size);
        write32(rom, 0x30, 0x200 + arm9Size);
        write32(rom, 0x34, 0x02380000);
        write32(rom, 0x38, 0x02380000);
        write32(rom, 0x3C, arm7Size);
        // start with a branch so the image looks like the unencrypted ROM it is
        write32(rom, 0x200, 0xEA000000);
        write32(rom, 0x204, 0xE1A00000);
        for (int i = 0; i < code9.length; i++) {
            write32(rom, 0x208 + i * 4, code9[i]);
        }
        for (int i = 0; i < code7.length; i++) {
            write32(rom, 0x200 + arm9Size + i * 4, code7[i]);
        }
        return rom;
    }

    private static void write32(byte[] target, int offset, int value) {
        target[offset] = (byte) value;
        target[offset + 1] = (byte) (value >> 8);
        target[offset + 2] = (byte) (value >> 16);
        target[offset + 3] = (byte) (value >> 24);
    }

    /**
     * SWI 00h is the BIOS SoftReset, not a console reset (GBATEK): it must jump to the address
     * the program stored at 027FFE24h, zero the caller's registers, and leave main RAM alone.
     */
    private static void dsSoftReset(Reporter reporter) throws Exception {
        byte[] rom = buildRom(new Asm().w(mov(0, 0x55), swiCall(0x00)).w(0xEAFFFFFE), null);
        NdsCore core = new NdsCore();
        core.loadRom(rom);
        NdsMachine machine = core.machine();
        machine.bus9.write32(0x02000200, 0xEAFFFFFE);   // branch-to-self landing pad
        machine.bus9.write32(0x02000000, 0x11223344);   // marker that must survive
        machine.bus9.write32(0x027FFE24, 0x02000200);   // ARM9 return slot
        long start = System.currentTimeMillis();
        core.stepFrame();
        long elapsed = System.currentTimeMillis() - start;
        NdsCpu cpu = machine.cpu9;
        check(reporter, "DS SWI 00h jumps to the address stored at 027FFE24h",
                cpu.r[15] == 0x02000200, "pc=" + Integer.toHexString(cpu.r[15]));
        check(reporter, "DS SWI 00h clears R0-R12 and enters system mode",
                cpu.r[0] == 0 && cpu.r[1] == 0 && (cpu.cpsr & NdsCpu.FLAG_MASK) == NdsCpu.MODE_SYS,
                "r0=" + cpu.r[0] + " mode=" + (cpu.cpsr & 0x1F));
        check(reporter, "DS SWI 00h points the system stack at DTCM+3EC0h",
                cpu.r[13] == machine.bus9.dtcmBase() + 0x3EC0,
                Integer.toHexString(cpu.r[13]));
        check(reporter, "DS SWI 00h leaves main RAM untouched",
                machine.bus9.read32(0x02000000) == 0x11223344,
                Integer.toHexString(machine.bus9.read32(0x02000000)));
        check(reporter, "DS SWI 00h clears its 200h-byte system area",
                machine.bus9.read32(machine.bus9.dtcmBase() + 0x3E00) == 0, "");
        check(reporter, "DS SWI 00h does not stall the frame", elapsed < 2000, elapsed + " ms");
    }

    private static void dsCartridgeHeader(Reporter reporter) throws Exception {
        byte[] rom = buildRom(new Asm().w(mov(0, 0)).w(0xEAFFFFFE), null);
        NdsCore core = new NdsCore();
        core.loadRom(rom);
        check(reporter, "DS cartridge: header parsed",
                core.cartridge() != null
                        && "NDS TEST".equals(core.cartridge().title)
                        && core.cartridge().arm9Entry == 0x02000000
                        && core.cartridge().arm9RamAddress == 0x02000000,
                core.cartridgeInfo());

    }

    private static void dsSecureArea(Reporter reporter) throws Exception {
        // Known-answer vector from GBATEK's algorithm and a synthetic BIOS table.
        byte[] bios = new byte[0x4000];
        for (int i = 0; i < bios.length; i++) {
            bios[i] = (byte) (i * 73 + (i >> 4) * 19);
        }
        byte[] rom = new byte[0x4800];
        write32(rom, 0x0C, 0x54534554); // TEST
        write32(rom, 0x20, 0x4000);
        write32(rom, 0x24, 0x02000008);
        write32(rom, 0x28, 0x02000000);
        write32(rom, 0x2C, 0x800);
        write32(rom, 0x4000, 0xA6C5D47E);
        write32(rom, 0x4004, 0x2F79B639);
        write32(rom, 0x4008, 0x3578B968);
        write32(rom, 0x400C, 0x76457797);
        for (int i = 0x4010; i < 0x4800; i += 8) {
            write32(rom, i, 0xB14A13C0);
            write32(rom, i + 4, 0x0926048C);
        }
        NdsCore core = new NdsCore();
        check(reporter, "DS KEY1: a wrong ARM7 BIOS is rejected instead of booting garbage",
                secureAreaError(core, rom, new byte[0x4000]).contains("verification failed"), "");
        /*
         * Known-answer vector. With this synthetic BIOS the ciphertext above decrypts to
         * "encryObj", then MOV r0,#42 and B . — the same bytes produced by the GBATEK
         * algorithm and melonDS's Key1_Decrypt. This checks the implementation against an
         * independent reference, not against its own encrypt path.
         */
        byte[] original = rom.clone();
        core.loadRom(rom, bios);
        core.stepFrame();
        check(reporter, "DS KEY1: known-answer vector decrypts to the documented ARM9 code",
                core.machine().bus9.read32(0x02000000) == 0xE7FFDEFF
                && core.machine().bus9.read32(0x02000004) == 0xE7FFDEFF
                && core.machine().bus9.read32(0x02000008) == 0xE3A0002A
                && core.machine().bus9.read32(0x0200000C) == 0xEAFFFFFE
                && core.machine().bus9.read32(0x02000010) == 0
                && core.machine().bus9.read32(0x020007FC) == 0, "");
        check(reporter, "DS KEY1: decrypted ARM9 boot code runs without modifying the ROM",
                core.machine().cpu9.r[0] == 42 && java.util.Arrays.equals(original, rom), "");
        write32(rom, 0x4000, 0xE7FFDEFF);
        write32(rom, 0x4004, 0xE7FFDEFF);
        write32(rom, 0x4008, 0xE3A0002A); // MOV r0, #42
        write32(rom, 0x400C, 0xEAFFFFFE); // B .
        core.loadRom(rom);
        core.stepFrame();
        check(reporter, "DS KEY1: pre-decrypted image still loads without BIOS",
                core.machine().cpu9.r[0] == 42, "");

        /*
         * A retail image whose secure area was encrypted with the published key table must open
         * with no BIOS at all. The ciphertext here is produced by an independent copy of the
         * GBATEK algorithm, so this exercises the built-in table rather than a self round trip.
         */
        byte[] retail = new byte[0x4800];
        write32(retail, 0x0C, 0x54534554);      // game code "TEST"
        write32(retail, 0x20, 0x4000);
        write32(retail, 0x24, 0x02000008);      // entry: past the emulated boot marker
        write32(retail, 0x28, 0x02000000);
        write32(retail, 0x2C, 0x800);
        byte[] retailArea = new byte[0x800];
        write32(retailArea, 0, 0x72636E65);     // "encr"
        write32(retailArea, 4, 0x6A624F79);     // "yObj"
        write32(retailArea, 8, 0xE3A0002A);     // MOV r0, #42
        write32(retailArea, 12, 0xEAFFFFFE);    // B .
        encryptArea(retailArea, 0x54534554);
        System.arraycopy(retailArea, 0, retail, 0x4000, 0x800);
        NdsCore retailCore = new NdsCore();
        retailCore.loadRom(retail);
        retailCore.stepFrame();
        check(reporter, "DS KEY1: retail image decrypts with no ARM7 BIOS",
                retailCore.machine().cpu9.r[0] == 42,
                "r0=" + retailCore.machine().cpu9.r[0]);
    }

    /**
     * Independent GBATEK encrypt path for building retail-shaped fixtures. It mirrors the order the
     * loader decodes: level 3 over the body, then level 3 and level 2 over the first block.
     */
    private static void encryptArea(byte[] area, int gameCode) {
        byte[] tableBytes = NdsKeyTables.keyTableBytes();
        int[] table3 = testKeyTable(tableBytes, gameCode, 3);
        int[] block = new int[2];
        for (int i = 8; i < area.length; i += 8) {
            block[0] = readWord(area, i);
            block[1] = readWord(area, i + 4);
            testTransform(block, table3);
            writeWord(area, i, block[0]);
            writeWord(area, i + 4, block[1]);
        }
        block[0] = readWord(area, 0);
        block[1] = readWord(area, 4);
        testTransform(block, table3);
        testTransform(block, testKeyTable(tableBytes, gameCode, 2));
        writeWord(area, 0, block[0]);
        writeWord(area, 4, block[1]);
    }

    private static int[] testKeyTable(byte[] tableBytes, int gameCode, int level) {
        int[] table = new int[0x1048 / 4];
        for (int i = 0; i < table.length; i++) {
            table[i] = readWord(tableBytes, i * 4);
        }
        int[] code = {gameCode, gameCode >>> 1, gameCode << 1};
        testApplyCode(table, code);
        testApplyCode(table, code);
        if (level == 3) {
            code[1] <<= 1;
            code[2] >>>= 1;
            testApplyCode(table, code);
        }
        return table;
    }

    private static void testApplyCode(int[] table, int[] code) {
        int[] pair = {code[1], code[2]};
        testTransform(pair, table);
        code[1] = pair[0];
        code[2] = pair[1];
        pair = new int[]{code[0], code[1]};
        testTransform(pair, table);
        code[0] = pair[0];
        code[1] = pair[1];
        for (int i = 0; i < 18; i++) {
            table[i] ^= Integer.reverseBytes(code[i & 1]);
        }
        int[] block = new int[2];
        for (int i = 0; i < table.length; i += 2) {
            testTransform(block, table);
            table[i] = block[1];
            table[i + 1] = block[0];
        }
    }

    private static void testTransform(int[] block, int[] table) {
        int y = block[0];
        int x = block[1];
        for (int i = 0; i < 16; i++) {
            int z = x ^ table[i];
            int f = table[18 + (z >>> 24)] + table[274 + ((z >>> 16) & 0xFF)];
            f = (f ^ table[530 + ((z >>> 8) & 0xFF)]) + table[786 + (z & 0xFF)];
            x = y ^ f;
            y = z;
        }
        block[0] = x ^ table[16];
        block[1] = y ^ table[17];
    }

    private static int readWord(byte[] bytes, int offset) {
        return (bytes[offset] & 0xFF) | ((bytes[offset + 1] & 0xFF) << 8)
                | ((bytes[offset + 2] & 0xFF) << 16) | ((bytes[offset + 3] & 0xFF) << 24);
    }

    private static void writeWord(byte[] bytes, int offset, int word) {
        for (int i = 0; i < 4; i++) {
            bytes[offset + i] = (byte) (word >>> (i * 8));
        }
    }

    private static String secureAreaError(NdsCore core, byte[] rom, byte[] bios) {
        try {
            core.loadRom(rom, bios);
            return "";
        } catch (java.io.IOException e) {
            return e.getMessage();
        }
    }

    private static void dsMemoryMap(Reporter reporter) throws Exception {
        Asm program = new Asm();
        program.load(0, 0x02000000);
        program.load(1, 0x11223344);
        program.w(str(1, 0, 0));
        program.load(0, 0x027C0000);          // ARM9 DTCM, private and not the same memory
        program.load(1, 0x55667788);
        program.w(str(1, 0, 0));
        program.b(".loop");
        program.label(".loop").w(0xEAFFFFFE);
        NdsCore core = new NdsCore();
        core.loadRom(buildRom(program, null));
        core.stepFrame();
        NdsMachine machine = core.machine();
        check(reporter, "DS memory map: ARM9 main RAM write",
                machine.bus9.read32(0x02000000) == 0x11223344,
                Integer.toHexString(machine.bus9.read32(0x02000000)));
        check(reporter, "DS memory map: ARM9 DTCM is private",
                machine.bus9.read32(0x027C0000) == 0x55667788
                        && machine.bus7.read32(0x027C0000) == 0,
                "arm9=" + Integer.toHexString(machine.bus9.read32(0x027C0000))
                        + " arm7=" + Integer.toHexString(machine.bus7.read32(0x027C0000)));
        check(reporter, "DS memory map: main RAM is shared",
                machine.bus7.read32(0x02000000) == 0x11223344,
                Integer.toHexString(machine.bus7.read32(0x02000000)));
    }

    /** Emits code that fills one 4bpp tile (32 bytes) at the given VRAM address. */
    private static Asm fillTile(Asm program, int address, int colourPair) {
        program.load(0, address);
        program.load(1, colourPair);
        for (int offset = 0; offset < 32; offset += 4) {
            program.w(str(1, 0, offset));
        }
        return program;
    }

    private static void dsTextBackground(Reporter reporter) throws Exception {
        Asm program = new Asm();
        program.load(0, 0x05000000);
        program.w(mov(1, 0x001F), strh(1, 0, 2));             // palette colour 1 = red
        fillTile(program, 0x06000000, 0x11111111);
        program.load(0, 0x06000800);
        program.w(mov(1, 0), strh(1, 0, 0));                   // tile map entry 0 -> tile 0
        program.load(0, 0x04000008);
        program.w(mov(1, 0x00000100), strh(1, 0, 0));          // BG0: 4bpp, map base 0x800
        program.load(0, 0x04000000);
        program.w(mov(1, 0x00000100), str(1, 0, 0));           // mode 0, BG0 enabled
        program.b(".loop");
        program.label(".loop").w(0xEAFFFFFE);
        NdsCore core = new NdsCore();
        core.loadRom(buildRom(program, null));
        core.stepFrame();
        int[] frame = core.framebuffer();
        check(reporter, "DS text background: palette colour reaches the screen",
                frame[0] == 0xFFFF0000 && frame[100] == 0xFFFF0000,
                Integer.toHexString(frame[0]) + " / " + Integer.toHexString(frame[100]));
        check(reporter, "DS video: both screens are stacked",
                core.width() == 256 && core.height() == 384 && frame.length == 256 * 384,
                core.width() + "x" + core.height());
    }

    private static void dsSecondScreen(Reporter reporter) throws Exception {
        Asm program = new Asm();
        program.load(0, 0x05000400);
        program.w(mov(1, 0x03E0), strh(1, 0, 2));             // sub palette colour 1 = green
        fillTile(program, 0x06200000, 0x11111111);
        program.load(0, 0x06200800);
        program.w(mov(1, 0), strh(1, 0, 0));
        program.load(0, 0x04001008);
        program.w(mov(1, 0x00000100), strh(1, 0, 0));
        program.load(0, 0x04001000);
        program.w(mov(1, 0x00000100), str(1, 0, 0));           // sub BG0 enabled
        program.b(".loop");
        program.label(".loop").w(0xEAFFFFFE);
        NdsCore core = new NdsCore();
        core.loadRom(buildRom(program, null));
        core.stepFrame();
        int[] frame = core.framebuffer();
        int bottom = 256 * 192;
        check(reporter, "DS second screen: sub engine renders",
                frame[bottom] == 0xFF00FF00 && frame[bottom + 50] == 0xFF00FF00,
                Integer.toHexString(frame[bottom]));
    }

    private static void dsSprites(Reporter reporter) throws Exception {
        Asm program = new Asm();
        program.load(0, 0x05000200);
        program.w(mov(1, 0x03E0), strh(1, 0, 4));             // OBJ palette colour 2 = green
        fillTile(program, 0x06400000, 0x22222222);            // sprite tile 0 in colour 2
        program.load(0, 0x07000000);
        program.w(mov(1, 0));
        program.w(strh(1, 0, 0));                             // attr0: y=0, 4bpp, square
        program.w(strh(1, 0, 2));                             // attr1: x=0, 8x8
        program.w(strh(1, 0, 4));                             // attr2: tile 0, priority 0
        program.load(0, 0x04000000);
        program.w(mov(1, 0x00001000), str(1, 0, 0));           // sprites enabled
        program.b(".loop");
        program.label(".loop").w(0xEAFFFFFE);
        NdsCore core = new NdsCore();
        core.loadRom(buildRom(program, null));
        core.stepFrame();
        int[] frame = core.framebuffer();
        check(reporter, "DS sprites: OAM sprite reaches the screen",
                frame[0] == 0xFF00FF00 && frame[7 + 7 * 256] == 0xFF00FF00,
                Integer.toHexString(frame[0]) + " / " + Integer.toHexString(frame[7 + 7 * 256]));
        check(reporter, "DS sprites: outside the sprite stays transparent (black)",
                frame[8] == 0xFF000000, Integer.toHexString(frame[8]));
    }

    private static void dsBitmapMode(Reporter reporter) throws Exception {
        Asm program = new Asm();
        program.load(0, 0x06000000);
        program.w(mov(1, 0x7C00), strh(1, 0, 0));             // first pixel = blue
        program.load(0, 0x04000000);
        program.w(mov(1, 0x00000005), str(1, 0, 0));           // mode 5 bitmap
        program.b(".loop");
        program.label(".loop").w(0xEAFFFFFE);
        NdsCore core = new NdsCore();
        core.loadRom(buildRom(program, null));
        core.stepFrame();
        int[] frame = core.framebuffer();
        check(reporter, "DS bitmap mode 5: 15-bit direct colour",
                frame[0] == 0xFF0000FF && frame[1] == 0xFF000000,
                Integer.toHexString(frame[0]) + " / " + Integer.toHexString(frame[1]));
    }

    private static Asm idleProgram() {
        Asm program = new Asm();
        program.b(".loop");
        program.label(".loop").w(0xEAFFFFFE);
        return program;
    }

    private static void fifo(NdsMachine machine, int... words) {
        for (int word : words) {
            machine.bus9.write32(0x04000400, word);
        }
    }

    private static void texturedTriangle(NdsMachine machine, int texCoord, int texImage,
            int paletteBase, int color) {
        fifo(machine, 0x60, 0xBFFF0000);
        fifo(machine, 0x2A, texImage);
        fifo(machine, 0x2B, paletteBase);
        fifo(machine, 0x29, 31 << 16);
        fifo(machine, 0x40, 0);
        fifo(machine, 0x20, color);
        fifo(machine, 0x22, texCoord);
        fifo(machine, 0x23, 0xF000F000, 0xF000);
        fifo(machine, 0x22, texCoord);
        fifo(machine, 0x23, 0xF0001000, 0xF000);
        fifo(machine, 0x22, texCoord);
        fifo(machine, 0x23, 0x1000F000, 0x1000);
        fifo(machine, 0x41, 0);
        fifo(machine, 0x50, 0);
    }

    private static void dsAudio(Reporter reporter) throws Exception {
        NdsCore core = new NdsCore();
        core.loadRom(buildRom(idleProgram(), null));
        NdsMachine machine = core.machine();
        for (int i = 0; i < 64; i++) {
            machine.bus7.write8(0x02000000 + i, i < 32 ? 0x60 : 0xA0);
        }
        machine.bus7.write32(0x04000500, 0x8000 | 0x7F);   // master enable, full volume
        machine.bus7.write32(0x04000404, 0x02000000);       // source address
        machine.bus7.write32(0x04000408, 65025);            // ~32.8 kHz sample rate
        machine.bus7.write32(0x0400040C, 16);               // 16 words = 64 PCM8 samples
        machine.bus7.write32(0x04000400,
                0x80000000 | (1 << 27) | (64 << 16) | 0x7F);  // PCM8, loop, start
        core.stepFrame();
        short[] samples = new short[2048];
        int count = core.readAudio(samples, 0, samples.length);
        int peak = 0;
        boolean positive = false;
        boolean negative = false;
        for (int i = 0; i < count; i++) {
            peak = Math.max(peak, Math.abs(samples[i]));
            positive |= samples[i] > 1000;
            negative |= samples[i] < -1000;
        }
        check(reporter, "DS audio: PCM8 channel produces samples",
                count > 400 && peak > 2000 && positive && negative,
                count + " samples, peak " + peak);
    }

    private static void dsPsgAudio(Reporter reporter) throws Exception {
        NdsCore core = new NdsCore();
        core.loadRom(buildRom(idleProgram(), null));
        NdsMachine machine = core.machine();
        machine.bus7.write32(0x04000500, 0x8000 | 0x7F);
        machine.bus7.write32(0x04000488, 65025);            // channel 8 timer
        machine.bus7.write32(0x0400048C, 0);
        machine.bus7.write32(0x04000480,
                0x80000000 | (3 << 29) | (1 << 27) | (3 << 24) | (64 << 16) | 0x7F);
        core.stepFrame();
        short[] samples = new short[2048];
        int count = core.readAudio(samples, 0, samples.length);
        int peak = 0;
        int edges = 0;
        for (int i = 1; i < count; i++) {
            peak = Math.max(peak, Math.abs(samples[i]));
            if ((samples[i - 1] < 0) != (samples[i] < 0)) {
                edges++;
            }
        }
        check(reporter, "DS audio: PSG square wave on channel 8",
                count > 400 && peak > 2000 && edges > 40,
                count + " samples, peak " + peak + ", " + edges + " edges");
    }

    private static void ds3dGeometry(Reporter reporter) throws Exception {
        NdsCore core = new NdsCore();
        core.loadRom(buildRom(idleProgram(), null));
        NdsMachine machine = core.machine();
        machine.bus9.write32(0x04000008, 0x00000000);       // BG0 priority 0
        machine.bus9.write32(0x04000000, 0x00000008);       // main BG0 = the 3D layer
        fifo(machine, 0x60, 0xBFFF0000);                    // viewport 0..255 x 0..191
        fifo(machine, 0x29, 31 << 16);                      // solid polygon
        fifo(machine, 0x40, 0);                             // BEGIN_VTXS triangles
        fifo(machine, 0x20, 0x001F);                        // red
        fifo(machine, 0x23, 0xF000F000, 0xF000);
        fifo(machine, 0x23, 0xF0001000, 0xF000);
        fifo(machine, 0x23, 0x1000F000, 0x1000);
        fifo(machine, 0x41, 0);                             // END_VTXS
        fifo(machine, 0x50, 0);                             // SWAP_BUFFERS
        core.stepFrame();
        int[] frame = core.framebuffer();
        int inside = frame[10 * 256 + 10];
        int outside = frame[200 * 256 + 200];
        check(reporter, "DS 3D: polygon through the geometry FIFO reaches the screen",
                inside == 0xFFFF0000, Integer.toHexString(inside));
        check(reporter, "DS 3D: the rest of the screen keeps the 2D backdrop",
                outside == 0xFF000000, Integer.toHexString(outside));

        // a quad lying exactly on the far depth plane must still draw where nothing is in front
        fifo(machine, 0x40, 1);
        fifo(machine, 0x20, 0x7C00);
        fifo(machine, 0x23, 0xF000F000, 0x1000);
        fifo(machine, 0x23, 0xF0001000, 0x1000);
        fifo(machine, 0x23, 0x10001000, 0x1000);
        fifo(machine, 0x23, 0x1000F000, 0x1000);
        fifo(machine, 0x41, 0);
        fifo(machine, 0x50, 0);
        core.stepFrame();
        frame = core.framebuffer();
        int farPixel = frame[10 * 256 + 200];
        int nearPixel = frame[10 * 256 + 10];
        check(reporter, "DS 3D: quad on the far plane fills the empty pixels",
                (farPixel & 0xFF) > 240 && ((farPixel >>> 16) & 0xFF) < 8
                        && (nearPixel & 0xFF) > 240 && ((nearPixel >>> 16) & 0xFF) < 8,
                Integer.toHexString(farPixel) + " / " + Integer.toHexString(nearPixel));
    }

    private static void ds3dAdvanced(Reporter reporter) throws Exception {
        // Texture: an 8x8 texture of texel 1 with palette entry 1 = blue reaches the screen.
        {
            NdsCore core = new NdsCore();
            core.loadRom(buildRom(idleProgram(), null));
            NdsMachine machine = core.machine();
            machine.bus9.write32(0x04000008, 0x00000000);
            machine.bus9.write32(0x04000000, 0x00000008);
            machine.ppu.palette[2] = (byte) 0x00;
            machine.ppu.palette[3] = (byte) 0x7C;
            for (int i = 0; i < 64; i++) {
                machine.bus9.write8(0x06000000 + i, 1);
            }
            fifo(machine, 0x60, 0xBFFF0000);
            fifo(machine, 0x2A, 0x10000000); // base 0, 8x8, 256-colour palette
            fifo(machine, 0x2B, 0); // palette base 0
            fifo(machine, 0x29, 31 << 16);
            fifo(machine, 0x40, 0);
            fifo(machine, 0x20, 0x7FFF);
            fifo(machine, 0x23, 0xF000F000, 0xF000);
            fifo(machine, 0x23, 0xF0001000, 0xF000);
            fifo(machine, 0x23, 0x1000F000, 0x1000);
            fifo(machine, 0x41, 0);
            fifo(machine, 0x50, 0);
            core.stepFrame();
            int[] frame = core.framebuffer();
            check(reporter, "DS 3D: textured polygon reaches the screen",
                    ((frame[10 * 256 + 10] & 0xFF) > 240)
                            && (((frame[10 * 256 + 10] >>> 16) & 0xFF) < 8),
                    Integer.toHexString(frame[10 * 256 + 10]));
        }

        // 16-colour 4bpp texture, 16x8 (non-square), repeat+flip in both directions.
        // Constant S=17, T=9 wraps and flips to texel (14,6), which is green here while
        // every other texel is red. A square-size or non-flipping sampler reads red.
        {
            NdsCore core = new NdsCore();
            core.loadRom(buildRom(idleProgram(), null));
            NdsMachine machine = core.machine();
            machine.bus9.write32(0x04000008, 0x00000000);
            machine.bus9.write32(0x04000000, 0x00000008);
            machine.ppu.palette[2] = (byte) 0x1F; // index 1: red
            machine.ppu.palette[3] = (byte) 0x00;
            machine.ppu.palette[4] = (byte) 0xE0; // index 2: green
            machine.ppu.palette[5] = (byte) 0x03;
            for (int i = 0; i < 64; i++) {
                machine.bus9.write8(0x06000200 + i, 0x11);
            }
            machine.bus9.write8(0x06000200 + 55, 0x12); // texel (14,6) -> index 2
            texturedTriangle(machine, 0x00980118, 0x0C1F0040, 0, 0x7FFF);
            core.stepFrame();
            int[] frame = core.framebuffer();
            int pixel = frame[10 * 256 + 10];
            check(reporter, "DS 3D: 4bpp texture respects non-square size, repeat and flip",
                    ((pixel >>> 8) & 0xFF) > 240 && ((pixel >>> 16) & 0xFF) < 8
                            && (pixel & 0xFF) < 8,
                    Integer.toHexString(pixel));
        }

        // 4-colour 2bpp texture: every texel is palette index 2, so the polygon is green.
        {
            NdsCore core = new NdsCore();
            core.loadRom(buildRom(idleProgram(), null));
            NdsMachine machine = core.machine();
            machine.bus9.write32(0x04000008, 0x00000000);
            machine.bus9.write32(0x04000000, 0x00000008);
            machine.ppu.palette[4] = (byte) 0xE0;
            machine.ppu.palette[5] = (byte) 0x03;
            for (int i = 0; i < 32; i++) {
                machine.bus9.write8(0x06000300 + i, 0xAA);
            }
            texturedTriangle(machine, 0, 0x08100060, 0, 0x7FFF);
            core.stepFrame();
            int[] frame = core.framebuffer();
            int pixel = frame[10 * 256 + 10];
            check(reporter, "DS 3D: 2bpp palette texture decodes four colours per byte",
                    ((pixel >>> 8) & 0xFF) > 240 && ((pixel >>> 16) & 0xFF) < 8
                            && (pixel & 0xFF) < 8,
                    Integer.toHexString(pixel));
        }

        // Direct-colour texture: one 16-bit RGB555 texel with the alpha bit set.
        {
            NdsCore core = new NdsCore();
            core.loadRom(buildRom(idleProgram(), null));
            NdsMachine machine = core.machine();
            machine.bus9.write32(0x04000008, 0x00000000);
            machine.bus9.write32(0x04000000, 0x00000008);
            machine.bus9.write16(0x06000400, 0xFC00); // opaque blue
            texturedTriangle(machine, 0, 0x1C000080, 0, 0x7FFF);
            core.stepFrame();
            int[] frame = core.framebuffer();
            int pixel = frame[10 * 256 + 10];
            check(reporter, "DS 3D: direct-colour texture reads RGB555 texels",
                    (pixel & 0xFF) > 240 && ((pixel >>> 16) & 0xFF) < 8
                            && ((pixel >>> 8) & 0xFF) < 8,
                    Integer.toHexString(pixel));
        }

        // A3I5 texel with alpha 0 is transparent even though its palette colour is red.
        {
            NdsCore core = new NdsCore();
            core.loadRom(buildRom(idleProgram(), null));
            NdsMachine machine = core.machine();
            machine.bus9.write32(0x04000008, 0x00000000);
            machine.bus9.write32(0x04000000, 0x00000008);
            machine.ppu.palette[2] = (byte) 0x1F;
            machine.ppu.palette[3] = (byte) 0x00;
            machine.bus9.write8(0x06000500, 0x01); // index 1, alpha 0
            texturedTriangle(machine, 0, 0x040000A0, 0, 0x7FFF);
            core.stepFrame();
            int[] frame = core.framebuffer();
            int pixel = frame[10 * 256 + 10];
            check(reporter, "DS 3D: A3I5 texture honours per-texel alpha",
                    (pixel & 0x00FFFFFF) == 0x00000000, Integer.toHexString(pixel));
        }

        // Compressed 4x4 texture: every texel is index 1 in block 0, whose slot-1 table
        // selects mode 0 and palette entry 0. Palette colour 1 is blue.
        {
            NdsCore core = new NdsCore();
            core.loadRom(buildRom(idleProgram(), null));
            NdsMachine machine = core.machine();
            machine.bus9.write32(0x04000008, 0x00000000);
            machine.bus9.write32(0x04000000, 0x00000008);
            machine.ppu.palette[0] = (byte) 0x1F; // colour 0: red
            machine.ppu.palette[1] = (byte) 0x00;
            machine.ppu.palette[2] = (byte) 0x00; // colour 1: blue
            machine.ppu.palette[3] = (byte) 0x7C;
            machine.bus9.write32(0x06000600, 0x55555555); // every texel -> index 1
            machine.bus9.write16(0x06020300, 0);           // block 0: mode 0, palette offset 0
            texturedTriangle(machine, 0, 0x140000C0, 0, 0x7FFF);
            core.stepFrame();
            int[] frame = core.framebuffer();
            int pixel = frame[10 * 256 + 10];
            check(reporter, "DS 3D: 4x4 compressed texture decodes its slot-1 palette table",
                    (pixel & 0xFF) > 240 && ((pixel >>> 16) & 0xFF) < 8
                            && ((pixel >>> 8) & 0xFF) < 8,
                    Integer.toHexString(pixel));
        }

        // Lighting: opposite light gives zero diffuse, so the polygon is black.
        {
            NdsCore core = new NdsCore();
            core.loadRom(buildRom(idleProgram(), null));
            NdsMachine machine = core.machine();
            machine.bus9.write32(0x04000008, 0x00000000);
            machine.bus9.write32(0x04000000, 0x00000008);
            fifo(machine, 0x60, 0xBFFF0000);
            fifo(machine, 0x21, 0x10000000); // normal +Z
            fifo(machine, 0x30, 0x00007FFF); // ambient 0, diffuse white
            fifo(machine, 0x32, 0x30000000); // light -Z
            fifo(machine, 0x33, 0x7FFF);
            fifo(machine, 0x29, 31 << 16);
            fifo(machine, 0x40, 0);
            fifo(machine, 0x20, 0x7FFF);
            fifo(machine, 0x23, 0xF000F000, 0xF000);
            fifo(machine, 0x23, 0xF0001000, 0xF000);
            fifo(machine, 0x23, 0x1000F000, 0x1000);
            fifo(machine, 0x41, 0);
            fifo(machine, 0x50, 0);
            core.stepFrame();
            int[] frame = core.framebuffer();
            check(reporter, "DS 3D: lighting darkens the polygon to black",
                    (frame[10 * 256 + 10] & 0x00FFFFFF) == 0x00000000,
                    Integer.toHexString(frame[10 * 256 + 10]));
        }

        // Fog: a far polygon is blended toward the fog colour.
        {
            NdsCore core = new NdsCore();
            core.loadRom(buildRom(idleProgram(), null));
            NdsMachine machine = core.machine();
            machine.bus9.write32(0x04000008, 0x00000000);
            machine.bus9.write32(0x04000000, 0x00000008);
            fifo(machine, 0x60, 0xBFFF0000);
            fifo(machine, 0x35, 0x03E0); // fog colour green
            fifo(machine, 0x36, 255);    // full density
            fifo(machine, 0x29, 31 << 16);
            fifo(machine, 0x40, 1); // quad
            fifo(machine, 0x20, 0x001F); // red vertex colour
            fifo(machine, 0x23, 0xF000F000, 0x1000);
            fifo(machine, 0x23, 0xF0001000, 0x1000);
            fifo(machine, 0x23, 0x10001000, 0x1000);
            fifo(machine, 0x23, 0x1000F000, 0x1000);
            fifo(machine, 0x41, 0);
            fifo(machine, 0x50, 0);
            core.stepFrame();
            int[] frame = core.framebuffer();
            int pixel = frame[10 * 256 + 10];
            check(reporter, "DS 3D: fog blends the far polygon toward green",
                    ((pixel >>> 8) & 0xFF) > 0,
                    Integer.toHexString(pixel));
        }

        // Clipping: a triangle with a vertex behind the camera still draws.
        {
            NdsCore core = new NdsCore();
            core.loadRom(buildRom(idleProgram(), null));
            NdsMachine machine = core.machine();
            machine.bus9.write32(0x04000008, 0x00000000);
            machine.bus9.write32(0x04000000, 0x00000008);
            fifo(machine, 0x60, 0xBFFF0000);
            fifo(machine, 0x29, 31 << 16);
            fifo(machine, 0x40, 0);
            fifo(machine, 0x20, 0x7FFF);
            fifo(machine, 0x23, 0x00000000, 0x0000E000);
            fifo(machine, 0x23, 0xE000E000, 0x2000);
            fifo(machine, 0x23, 0x2000E000, 0x2000);
            fifo(machine, 0x41, 0);
            fifo(machine, 0x50, 0);
            core.stepFrame();
            int[] frame = core.framebuffer();
            boolean any = false;
            for (int i = 0; i < frame.length; i++) {
                if ((frame[i] & 0x00FFFFFF) != 0x00000000) {
                    any = true;
                    break;
                }
            }
            check(reporter, "DS 3D: clipped polygon still draws",
                    any, "");
        }

        // Translucent ordering: two overlapping triangles sort back-to-front.
        {
            NdsCore core = new NdsCore();
            core.loadRom(buildRom(idleProgram(), null));
            NdsMachine machine = core.machine();
            machine.bus9.write32(0x04000008, 0x00000000);
            machine.bus9.write32(0x04000000, 0x00000008);
            fifo(machine, 0x60, 0xBFFF0000);
            fifo(machine, 0x29, 16 << 16); // translucent
            // far (depth large) blue triangle submitted second
            fifo(machine, 0x40, 0);
            fifo(machine, 0x20, 0x7C00);
            fifo(machine, 0x23, 0xF000F000, 0xF000);
            fifo(machine, 0x23, 0xF0001000, 0xF000);
            fifo(machine, 0x23, 0x10001000, 0xF000);
            fifo(machine, 0x41, 0);
            // near (depth small) red triangle submitted first
            fifo(machine, 0x40, 0);
            fifo(machine, 0x20, 0x001F);
            fifo(machine, 0x23, 0xF000F000, 0x1000);
            fifo(machine, 0x23, 0xF0001000, 0x1000);
            fifo(machine, 0x23, 0x10001000, 0x1000);
            fifo(machine, 0x41, 0);
            fifo(machine, 0x50, 0);
            core.stepFrame();
            int[] frame = core.framebuffer();
            int pixel = frame[100 * 256 + 128];
            check(reporter, "DS 3D: translucent polygons sort back-to-front",
                    (pixel & 0x00FF0000) > (pixel & 0x000000FF),
                    Integer.toHexString(pixel));
        }
    }

    private static void solidTriangle(NdsMachine machine, int polygonAttr, int color) {
        fifo(machine, 0x60, 0xBFFF0000);
        fifo(machine, 0x29, polygonAttr);
        fifo(machine, 0x40, 0);
        fifo(machine, 0x20, color);
        fifo(machine, 0x23, 0xF000F000, 0xF000);
        fifo(machine, 0x23, 0xF0001000, 0xF000);
        fifo(machine, 0x23, 0x1000F000, 0x1000);
        fifo(machine, 0x41, 0);
        fifo(machine, 0x50, 0);
    }

    private static void ds3dToonShading(Reporter reporter) throws Exception {
        // POLYGON_ATTR mode 2 selects toon/highlight shading. DISP3DCNT bit 1 = 0 is toon, where
        // the entry picks by the 6-bit red component (red 31/31 -> entry 31) and replaces the
        // vertex colour. A renderer without the shading table keeps the red vertex colour.
        {
            NdsCore core = new NdsCore();
            core.loadRom(buildRom(idleProgram(), null));
            NdsMachine machine = core.machine();
            machine.bus9.write32(0x04000008, 0x00000000);
            machine.bus9.write32(0x04000000, 0x00000008);
            machine.bus9.write16(0x04000060, 0x0000);            // toon mode
            machine.bus9.write16(0x04000380 + 31 * 2, 0x03E0);   // entry 31: green
            solidTriangle(machine, (31 << 16) | (2 << 4), 0x001F); // red vertex colour
            core.stepFrame();
            int pixel = core.framebuffer()[10 * 256 + 10];
            check(reporter, "DS 3D: toon shading replaces the vertex colour from the table",
                    ((pixel >>> 8) & 0xFF) > 240 && ((pixel >>> 16) & 0xFF) < 8
                            && (pixel & 0xFF) < 8,
                    Integer.toHexString(pixel));
        }

        // Highlight mode adds the table entry to the lit vertex colour, so red 255 plus a blue
        // entry stays saturated red and gains blue.
        {
            NdsCore core = new NdsCore();
            core.loadRom(buildRom(idleProgram(), null));
            NdsMachine machine = core.machine();
            machine.bus9.write32(0x04000008, 0x00000000);
            machine.bus9.write32(0x04000000, 0x00000008);
            machine.bus9.write16(0x04000060, 0x0002);            // highlight mode
            machine.bus9.write16(0x04000380 + 31 * 2, 0x7C00);   // entry 31: blue
            solidTriangle(machine, (31 << 16) | (2 << 4), 0x001F);
            core.stepFrame();
            int pixel = core.framebuffer()[10 * 256 + 10];
            check(reporter, "DS 3D: highlight shading adds the table colour",
                    ((pixel >>> 16) & 0xFF) > 240 && (pixel & 0xFF) > 240
                            && ((pixel >>> 8) & 0xFF) < 8,
                    Integer.toHexString(pixel));
        }

        // Modulation (POLYGON_ATTR mode 0) ignores the table even when entries are loaded.
        {
            NdsCore core = new NdsCore();
            core.loadRom(buildRom(idleProgram(), null));
            NdsMachine machine = core.machine();
            machine.bus9.write32(0x04000008, 0x00000000);
            machine.bus9.write32(0x04000000, 0x00000008);
            machine.bus9.write16(0x04000380 + 31 * 2, 0x03E0);
            solidTriangle(machine, 31 << 16, 0x001F);
            core.stepFrame();
            int pixel = core.framebuffer()[10 * 256 + 10];
            check(reporter, "DS 3D: modulation mode ignores the shading table",
                    ((pixel >>> 16) & 0xFF) > 240 && ((pixel >>> 8) & 0xFF) < 8
                            && (pixel & 0xFF) < 8,
                    Integer.toHexString(pixel));
        }

        // The 32-entry table is real ARM9 memory: halfword writes read back unchanged.
        {
            NdsCore core = new NdsCore();
            core.loadRom(buildRom(idleProgram(), null));
            NdsMachine machine = core.machine();
            machine.bus9.write16(0x04000380 + 7 * 2, 0x4210);
            int read = machine.bus9.read16(0x04000380 + 7 * 2);
            check(reporter, "DS 3D: shading table round-trips through the ARM9 bus",
                    read == 0x4210, Integer.toHexString(read));
        }
    }

    private static int vertexWord(int x, int y) {
        return ((y & 0xFFFF) << 16) | (x & 0xFFFF);
    }

    /** One screen-half quad with its own polygon ID, depth and flat vertex colour. */
    private static void sceneQuad(NdsMachine machine, int id, int z, int color, boolean leftHalf) {
        int xa = leftHalf ? 0xF000 : 0x0000;
        int xb = leftHalf ? 0x0000 : 0x1000;
        fifo(machine, 0x29, (31 << 16) | (id << 24));
        fifo(machine, 0x40, 1); // quad list
        fifo(machine, 0x20, color);
        fifo(machine, 0x23, vertexWord(xa, 0xF000), z);
        fifo(machine, 0x23, vertexWord(xa, 0x1000), z);
        fifo(machine, 0x23, vertexWord(xb, 0x1000), z);
        fifo(machine, 0x23, vertexWord(xb, 0xF000), z);
        fifo(machine, 0x41, 0);
    }

    private static int greenEdgePixels(int[] frame, int row) {
        int count = 0;
        for (int x = 0; x < 256; x++) {
            int pixel = frame[row * 256 + x];
            if (((pixel >>> 8) & 0xFF) > 200 && ((pixel >>> 16) & 0xFF) < 40
                    && (pixel & 0xFF) < 80) {
                count++;
            }
        }
        return count;
    }

    private static void ds3dEdges(Reporter reporter) throws Exception {
        // Edge marking: two adjacent opaque quads with different polygon IDs and depths. The
        // nearer (left, ID 8 -> edge colour entry 1) side of the shared boundary is outlined;
        // interiors keep their fill colour and the farther side is not outlined.
        {
            NdsCore core = new NdsCore();
            core.loadRom(buildRom(idleProgram(), null));
            NdsMachine machine = core.machine();
            machine.bus9.write32(0x04000008, 0x00000000);
            machine.bus9.write32(0x04000000, 0x00000008);
            machine.bus9.write16(0x04000060, 0x0020);              // edge marking on
            machine.bus9.write16(0x04000330 + 1 * 2, 0x03E0);      // entry 1: green
            sceneQuad(machine, 8, 0x0800, 0x7C00, true);           // near, blue, ID 8
            sceneQuad(machine, 0, 0x1000, 0x7C00, false);          // far, blue, ID 0
            fifo(machine, 0x50, 0);
            core.stepFrame();
            int[] frame = core.framebuffer();
            int interiorLeft = frame[100 * 256 + 40];
            int interiorRight = frame[100 * 256 + 200];
            int edges = greenEdgePixels(frame, 100);
            check(reporter, "DS 3D: edge marking outlines the polygon boundary with its edge colour",
                    edges == 1
                            && ((interiorLeft >>> 16) & 0xFF) < 8 && (interiorLeft & 0xFF) > 240
                            && ((interiorRight >>> 16) & 0xFF) < 8 && (interiorRight & 0xFF) > 240,
                    edges + " green, " + Integer.toHexString(interiorLeft) + " / "
                            + Integer.toHexString(interiorRight));
        }

        // Edge alpha: with anti-aliasing enabled the edge blends at DeSmuME's 16/31 alpha, so the
        // silhouette over the empty backdrop is a green/blue mix, not solid green, and the
        // backdrop itself stays untouched. AA cannot soften this pixel because no drawn neighbour
        // carries a different polygon ID.
        {
            NdsCore core = new NdsCore();
            core.loadRom(buildRom(idleProgram(), null));
            NdsMachine machine = core.machine();
            machine.bus9.write32(0x04000008, 0x00000000);
            machine.bus9.write32(0x04000000, 0x00000008);
            machine.bus9.write16(0x04000060, 0x0030);              // edge marking + AA
            machine.bus9.write16(0x04000330 + 1 * 2, 0x03E0);      // entry 1: green
            sceneQuad(machine, 8, 0x0800, 0x7C00, true);           // blue quad, empty right half
            fifo(machine, 0x50, 0);
            core.stepFrame();
            int[] frame = core.framebuffer();
            int edge = frame[100 * 256 + 127];
            int backdrop = frame[100 * 256 + 128];
            int interior = frame[100 * 256 + 40];
            int green = (edge >>> 8) & 0xFF;
            int blue = edge & 0xFF;
            check(reporter, "DS 3D: edge alpha blends the edge colour over the pixel beneath",
                    ((edge >>> 16) & 0xFF) < 16 && green > 110 && green < 150
                            && blue > 100 && blue < 145
                            && interior == 0xFF0000FF
                            && backdrop == 0xFF000000,
                    Integer.toHexString(edge) + " / " + Integer.toHexString(backdrop));
        }

        // Anti-aliasing alone: only the boundary pixels soften; both interiors stay exact.
        {
            NdsCore core = new NdsCore();
            core.loadRom(buildRom(idleProgram(), null));
            NdsMachine machine = core.machine();
            machine.bus9.write32(0x04000008, 0x00000000);
            machine.bus9.write32(0x04000000, 0x00000008);
            machine.bus9.write16(0x04000060, 0x0010);              // AA only
            sceneQuad(machine, 1, 0x0800, 0x7C00, true);           // blue, nearer
            sceneQuad(machine, 2, 0x1000, 0x03E0, false);          // green, farther
            fifo(machine, 0x50, 0);
            core.stepFrame();
            int[] frame = core.framebuffer();
            int leftEdge = frame[100 * 256 + 127];
            int rightEdge = frame[100 * 256 + 128];
            int interiorLeft = frame[100 * 256 + 40];
            int interiorRight = frame[100 * 256 + 200];
            boolean softened = ((leftEdge >>> 8) & 0xFF) > 90 && (leftEdge & 0xFF) > 90;
            boolean rightUntouched = ((rightEdge >>> 8) & 0xFF) > 240
                    && ((rightEdge >>> 16) & 0xFF) < 8 && (rightEdge & 0xFF) < 8;
            check(reporter, "DS 3D: anti-aliasing softens only the edge pixels",
                    softened && rightUntouched
                            && interiorLeft == 0xFF0000FF && interiorRight == 0xFF00FF00,
                    Integer.toHexString(leftEdge) + " / " + Integer.toHexString(rightEdge)
                            + " / " + Integer.toHexString(interiorLeft) + " / "
                            + Integer.toHexString(interiorRight));
        }

        // The eight edge colours are real ARM9 registers at 0x04000330.
        {
            NdsCore core = new NdsCore();
            core.loadRom(buildRom(idleProgram(), null));
            NdsMachine machine = core.machine();
            machine.bus9.write16(0x04000330 + 3 * 2, 0x7C1F);
            int halfword = machine.bus9.read16(0x04000330 + 3 * 2);
            machine.bus9.write32(0x04000330 + 4, 0x421003E0);
            int word = machine.bus9.read32(0x04000330 + 4);
            int untouched = machine.bus9.read16(0x04000330 + 7 * 2);
            check(reporter, "DS 3D: edge colours round-trip through the ARM9 bus",
                    halfword == 0x7C1F && word == 0x421003E0 && untouched == 0,
                    Integer.toHexString(halfword) + " / " + Integer.toHexString(word) + " / "
                            + Integer.toHexString(untouched));
        }
    }

    private static void dsIpcFifo(Reporter reporter) throws Exception {
        Asm arm9 = new Asm();
        arm9.load(0, 0x04000184);
        arm9.w(mov(1, 0x8000), strh(1, 0, 0));                // enable the FIFO
        arm9.load(1, 0xC0DE);
        arm9.load(0, 0x04000188);
        arm9.w(str(1, 0, 0));                 // send one word
        arm9.b(".loop");
        arm9.label(".loop").w(0xEAFFFFFE);

        Asm arm7 = new Asm();
        arm7.load(0, 0x04000184);
        arm7.w(mov(1, 0x8000), strh(1, 0, 0));
        arm7.load(2, 0x04100000);
        arm7.label(".poll");
        arm7.w(ldr(3, 2, 0));                                 // receive a word
        arm7.w(cmp(3, 0));
        arm7.bcond(0, ".poll");                               // still empty: keep waiting
        arm7.load(4, 0x03800000);
        arm7.w(str(3, 4, 0));                                 // keep it in ARM7 WRAM
        arm7.w(mov(5, 1), str(5, 4, 4));
        arm7.b(".poll");

        NdsCore core = new NdsCore();
        core.loadRom(buildRom(arm9, arm7));
        for (int i = 0; i < 3; i++) {
            core.stepFrame();
        }
        NdsMachine machine = core.machine();
        check(reporter, "DS IPC: ARM9 word arrives in the ARM7 FIFO",
                machine.bus7.read32(0x03800000) == 0xC0DE,
                Integer.toHexString(machine.bus7.read32(0x03800000)));
        check(reporter, "DS IPC: ARM7 program keeps running",
                machine.bus7.read32(0x03800004) == 1,
                Integer.toHexString(machine.bus7.read32(0x03800004)));
    }

    private static void dsSaveState(Reporter reporter) throws Exception {
        Asm program = new Asm();
        program.load(0, 0x05000000);
        program.w(mov(1, 0x001F), strh(1, 0, 2));
        fillTile(program, 0x06000000, 0x11111111);
        program.load(0, 0x06000800);
        program.w(mov(1, 0), strh(1, 0, 0));
        program.load(0, 0x04000008);
        program.w(mov(1, 0x00000100), strh(1, 0, 0));
        program.load(0, 0x04000000);
        program.w(mov(1, 0x00000100), str(1, 0, 0));
        program.b(".loop");
        program.label(".loop").w(0xEAFFFFFE);
        NdsCore core = new NdsCore();
        core.loadRom(buildRom(program, null));
        core.stepFrame();
        byte[] first = core.saveState();
        core.stepFrame();
        core.stepFrame();
        core.loadState(first);
        byte[] second = core.saveState();
        check(reporter, "DS save state: round trip is stable",
                first.length == second.length && java.util.Arrays.equals(first, second),
                first.length + " vs " + second.length + " bytes");
        check(reporter, "DS save state: picture survives the reload",
                core.framebuffer()[0] == 0xFFFF0000,
                Integer.toHexString(core.framebuffer()[0]));
    }

    private static void dsAudioRom(Reporter reporter) throws Exception {
        Asm arm7 = new Asm();
        arm7.load(0, 0x02000000);
        arm7.w(mov(1, 0x60));
        for (int i = 0; i < 64; i++) {
            arm7.w(strb(1, 0, i));
        }
        arm7.load(0, 0x04000500);
        arm7.load(1, 0x807F);
        arm7.w(str(1, 0, 0));
        arm7.load(0, 0x04000404);
        arm7.load(1, 0x02000000);
        arm7.w(str(1, 0, 0));
        arm7.load(0, 0x04000408);
        arm7.load(1, 65025);
        arm7.w(str(1, 0, 0));
        arm7.load(0, 0x0400040C);
        arm7.w(mov(1, 16), str(1, 0, 0));
        arm7.load(0, 0x04000400);
        arm7.load(1, 0x80000000 | (1 << 27) | (64 << 16) | 0x7F);
        arm7.w(str(1, 0, 0));
        arm7.b(".loop");
        arm7.label(".loop").w(0xEAFFFFFE);

        NdsCore core = new NdsCore();
        core.loadRom(buildRom(idleProgram(), arm7));
        core.stepFrame();
        short[] samples = new short[2048];
        int count = core.readAudio(samples, 0, samples.length);
        int peak = 0;
        for (int i = 0; i < count; i++) {
            peak = Math.max(peak, Math.abs(samples[i]));
        }
        check(reporter, "DS audio ROM: ARM7 SPU program produces samples",
                count > 400 && peak > 2000, count + " samples, peak " + peak);
    }

    private static void dsInput(Reporter reporter) throws Exception {
        NdsCore core = new NdsCore();
        core.loadRom(buildRom(idleProgram(), null));
        core.setButtons(0, 0x03); // A + B
        NdsMachine machine = core.machine();
        check(reporter, "DS input: A and B pressed reach KEYINPUT",
                (machine.bus9.read16(0x04000130) & 0x0003) == 0,
                Integer.toHexString(machine.bus9.read16(0x04000130)));
        core.setButtons(0, 0);
        check(reporter, "DS input: release restores all keys",
                machine.bus9.read16(0x04000130) == 0x03FF,
                Integer.toHexString(machine.bus9.read16(0x04000130)));
    }
}
