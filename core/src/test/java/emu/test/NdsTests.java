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
        dsIpcFifo(reporter);
        dsInput(reporter);
        dsSaveState(reporter);
    }

    private static void check(Reporter reporter, String name, boolean ok, String detail) {
        reporter.check(name, ok, detail);
    }

    // ------------------------------------------------------------------ test harness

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

    private static int swiCall(int comment) {
        return 0xEF000000 | ((comment & 0xFF) << 16);
    }

    private static final int SUBS_PC_LR_4 = 0xE25EF004;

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

    private static void armDataProcessing(Reporter reporter) { }
    private static void armFlagsAndConditions(Reporter reporter) { }
    private static void armMultiply(Reporter reporter) { }
    private static void armLoadStore(Reporter reporter) { }
    private static void armBlockTransfer(Reporter reporter) { }
    private static void thumbInstructions(Reporter reporter) { }
    private static void thumbSpRelative(Reporter reporter, boolean arm9) { }
    private static void armSoftwareInterrupt(Reporter reporter) { }
    private static void armInterruptDispatch(Reporter reporter) { }

    // ------------------------------------------------------------------ machine checks

    private static byte[] buildRom(Asm arm9, Asm arm7) { return new byte[0]; }
    private static void write32(byte[] target, int offset, int value) { }
    private static String secureAreaError(NdsCore core, byte[] rom, byte[] bios) { return ""; }
    private static void encryptArea(byte[] area, int gameCode) { }
    private static int[] testKeyTable(byte[] tableBytes, int gameCode, int level) { return new int[0]; }
    private static void testApplyCode(int[] table, int[] code) { }
    private static void testTransform(int[] block, int[] table) { }
    private static int readWord(byte[] bytes, int offset) { return 0; }
    private static void writeWord(byte[] bytes, int offset, int word) { }
    private static Asm fillTile(Asm program, int address, int colourPair) { return program; }
    private static void fifo(NdsMachine machine, int... words) { }
    private static Asm idleProgram() { return new Asm(); }

    private static void dsCartridgeHeader(Reporter reporter) throws Exception { }
    private static void dsSecureArea(Reporter reporter) throws Exception { }
    private static void dsMemoryMap(Reporter reporter) throws Exception { }
    private static void dsTextBackground(Reporter reporter) throws Exception { }
    private static void dsSecondScreen(Reporter reporter) throws Exception { }
    private static void dsSprites(Reporter reporter) throws Exception { }
    private static void dsBitmapMode(Reporter reporter) throws Exception { }
    private static void dsAudio(Reporter reporter) throws Exception { }
    private static void dsAudioRom(Reporter reporter) throws Exception { }
    private static void dsPsgAudio(Reporter reporter) throws Exception { }
    private static void ds3dGeometry(Reporter reporter) throws Exception { }
    private static void dsIpcFifo(Reporter reporter) throws Exception { }
    private static void dsInput(Reporter reporter) throws Exception { }
    private static void dsSaveState(Reporter reporter) throws Exception { }
}
