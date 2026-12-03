package emu.test;

import emu.pm.PmCore;
import emu.pm.PmCpu;
import emu.pm.PmMachine;
import emu.pm.PmPpu;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Verification of the Pokemon Mini (S1C88) core.
 *
 * <p>Every program below is hand-assembled with the small {@link Asm} helper so the tests check the
 * decoder rather than themselves: the helper only knows the encodings, the core decides what they
 * mean. Programs are loaded as headerless ROM images, which {@link PmCore#loadRom(byte[])} pads to
 * 0x2100 exactly like a {@code .min} dump, and the stub BIOS at 0x0100 enters them.
 *
 * <p>Coverage: 8-bit and 16-bit arithmetic and flags, logic, shifts/rotates, MUL/DIV, relative
 * branches, calls/returns, stack push/pop, direct and [N+#nn] memory access, LCD pixels built by a
 * program writing the LCD controller registers, the keypad mapping, the frame budget (an idle
 * {@code jmp $} loop must terminate), save-state round trips, and the IOException raised for
 * undefined opcodes.
 */
public final class PmTests {

    public interface Reporter {
        void check(String name, boolean ok, String detail);
    }

    private PmTests() {
    }

    public static void run(Reporter reporter) throws Exception {
        coreIdentity(reporter);
        arithmetic8(reporter);
        arithmeticSub(reporter);
        logic(reporter);
        arithmetic16(reporter);
        shiftsAndRotates(reporter);
        multiplyDivide(reporter);
        branchLoop(reporter);
        callAndReturn(reporter);
        stackRoundTrip(reporter);
        ramStoreLoad(reporter);
        indexedN(reporter);
        lcdPixels(reporter);
        lcdInvert(reporter);
        lcdDisplayOff(reporter);
        keypadMapping(reporter);
        keypadReadByProgram(reporter);
        saveStateRoundTrip(reporter);
        faultFreezesMachine(reporter);
        idleLoopTerminates(reporter);
        undefinedOpcodesThrow(reporter);
        minHeaderRom(reporter);
    }

    private static void check(Reporter reporter, String name, boolean ok, String detail) {
        reporter.check(name, ok, detail == null ? "" : detail);
    }

    public static void main(String[] args) throws Exception {
        final int[] passed = {0};
        final int[] failed = {0};
        Reporter reporter = new Reporter() {
            @Override
            public void check(String name, boolean ok, String detail) {
                System.out.println((ok ? "PASS  " : "FAIL  ") + name
                        + (detail == null || detail.isEmpty() ? "" : "   [" + detail + "]"));
                if (ok) {
                    passed[0]++;
                } else {
                    failed[0]++;
                }
            }
        };
        run(reporter);
        System.out.println();
        System.out.println(passed[0] + " passed, " + failed[0] + " failed");
        if (failed[0] != 0) {
            System.exit(1);
        }
    }

    // ------------------------------------------------------------------ harness

    /** Minimal S1C88 assembler: emits bytes at the cartridge code base 0x2100. */
    static final class Asm {
        static final int BASE = 0x2100;

        private final List<Integer> bytes = new ArrayList<>();
        private final Map<String, Integer> labels = new HashMap<>();
        private final List<int[]> fixups = new ArrayList<>();
        private final List<String> targets = new ArrayList<>();

        int here() {
            return BASE + bytes.size();
        }

        Asm label(String name) {
            labels.put(name, here());
            return this;
        }

        Asm b(int... values) {
            for (int v : values) {
                bytes.add(v & 0xFF);
            }
            return this;
        }

        Asm w(int value) {
            return b(value & 0xFF, (value >> 8) & 0xFF);
        }

        private Asm rel(String target, int size) {
            targets.add(target);
            fixups.add(new int[]{bytes.size(), size});
            if (size == 1) {
                b(0);
            } else {
                w(0);
            }
            return this;
        }

        Asm jnz(String target) { b(0xE7); return rel(target, 1); }
        Asm jz(String target) { b(0xE6); return rel(target, 1); }
        Asm jc(String target) { b(0xE4); return rel(target, 1); }
        Asm jnc(String target) { b(0xE5); return rel(target, 1); }
        Asm jmp(String target) { b(0xF1); return rel(target, 1); }
        Asm call(String target) { b(0xF0); return rel(target, 1); }

        Asm movA(int v) { return b(0xB0, v); }
        Asm movB(int v) { return b(0xB1, v); }
        Asm movL(int v) { return b(0xB2, v); }
        Asm movH(int v) { return b(0xB3, v); }
        Asm movN(int v) { return b(0xB4, v); }
        Asm movHL(int v) { b(0xC5); return w(v); }
        Asm movBA(int v) { b(0xC4); return w(v); }
        Asm movSP(int v) { b(0xCF, 0x6E); return w(v); }

        Asm addA(int v) { return b(0x02, v); }
        Asm subA(int v) { return b(0x12, v); }
        Asm andA(int v) { return b(0x22, v); }
        Asm orA(int v) { return b(0x2A, v); }
        Asm xorA(int v) { return b(0x3A, v); }
        Asm cmpA(int v) { return b(0x32, v); }
        Asm addBA(int v) { b(0xC0); return w(v); }

        Asm stHL(int v) { return b(0xB5, v); }
        Asm ldAHL() { return b(0x45); }
        Asm stMemN(int off, int v) { return b(0xDD, off, v); }
        Asm ldMemN(int off) { return b(0x44, off); }
        Asm stAAbs(int addr) { b(0xCE, 0xD4); return w(addr); }
        Asm ldAbs(int addr) { b(0xCE, 0xD0); return w(addr); }

        Asm incA() { return b(0x80); }
        Asm decB() { return b(0x89); }
        Asm decA() { return b(0x88); }
        Asm pushBA() { return b(0xA0); }
        Asm popBA() { return b(0xA8); }
        Asm pushHL() { return b(0xA1); }
        Asm popHL() { return b(0xA9); }
        Asm ret() { return b(0xF8); }
        Asm nop() { return b(0xFF); }
        Asm halt() { return b(0xCE, 0xAE); }
        Asm idle() { labelIfMissing(".idle"); return jmp(".idle"); }
        Asm rolcA() { return b(0xCE, 0x90); }
        Asm rolA() { return b(0xCE, 0x94); }
        Asm shrA() { return b(0xCE, 0x8C); }
        Asm mulLA() { return b(0xCE, 0xD8); }
        Asm divHLA() { return b(0xCE, 0xD9); }

        private void labelIfMissing(String name) {
            if (!labels.containsKey(name)) {
                label(name);
            }
        }

        byte[] build() {
            byte[] out = new byte[bytes.size()];
            for (int i = 0; i < out.length; i++) {
                out[i] = (byte) (int) bytes.get(i);
            }
            for (int i = 0; i < fixups.size(); i++) {
                int pos = fixups.get(i)[0];
                int size = fixups.get(i)[1];
                Integer target = labels.get(targets.get(i));
                if (target == null) {
                    throw new IllegalStateException("undefined label " + targets.get(i));
                }
                int displacement = target - (BASE + pos);
                if (size == 1) {
                    if (displacement < -128 || displacement > 127) {
                        throw new IllegalStateException("branch out of range: " + displacement);
                    }
                    out[pos] = (byte) displacement;
                } else {
                    out[pos] = (byte) displacement;
                    out[pos + 1] = (byte) (displacement >> 8);
                }
            }
            return out;
        }
    }

    private static PmCore runProgram(byte[] program) throws Exception {
        PmCore core = new PmCore();
        core.loadRom(program);
        core.stepFrame();
        return core;
    }

    private static PmCore runProgram(Asm program) throws Exception {
        return runProgram(program.build());
    }

    private static String hex(int value) {
        return "0x" + Integer.toHexString(value & 0xFF);
    }

    // ------------------------------------------------------------------ tests

    private static void coreIdentity(Reporter reporter) {
        PmCore core = new PmCore();
        check(reporter, "PM core: name is Pokemon Mini",
                "Pokémon Mini".equals(core.name()), core.name());
        check(reporter, "PM core: only the .min extension is advertised",
                core.extensions().length == 1 && "min".equals(core.extensions()[0]),
                java.util.Arrays.toString(core.extensions()));
        check(reporter, "PM core: 96x64 display and silent 44100 Hz audio",
                core.width() == 96 && core.height() == 64 && core.sampleRate() == 44100
                        && core.readAudio(new short[16], 0, 16) == 0,
                core.width() + "x" + core.height() + " @" + core.sampleRate());
    }

    private static void arithmetic8(Reporter reporter) throws Exception {
        Asm p = new Asm();
        p.movA(0x7F);
        p.addA(0x01);
        p.halt();
        PmCpu cpu = runProgram(p).machine().cpu;
        boolean ok = cpu.a == 0x80
                && (cpu.f & PmCpu.FLAG_OVERFLOW) != 0
                && (cpu.f & PmCpu.FLAG_SIGN) != 0
                && (cpu.f & PmCpu.FLAG_CARRY) == 0
                && (cpu.f & PmCpu.FLAG_ZERO) == 0;
        check(reporter, "S1C88: ADD A,#imm sets overflow and sign, not carry", ok,
                "A=" + hex(cpu.a) + " F=" + hex(cpu.f));

        Asm q = new Asm();
        q.movA(0xFF);
        q.addA(0x01);
        q.halt();
        cpu = runProgram(q).machine().cpu;
        ok = cpu.a == 0x00 && (cpu.f & PmCpu.FLAG_ZERO) != 0 && (cpu.f & PmCpu.FLAG_CARRY) != 0;
        check(reporter, "S1C88: ADD A,#imm wraps and sets zero and carry", ok,
                "A=" + hex(cpu.a) + " F=" + hex(cpu.f));

        Asm r = new Asm();
        r.movA(0x10);
        r.movB(0x22);
        r.b(0x01);            // ADD A,B
        r.halt();
        cpu = runProgram(r).machine().cpu;
        check(reporter, "S1C88: ADD A,B", cpu.a == 0x32, "A=" + hex(cpu.a));
    }

    private static void arithmeticSub(Reporter reporter) throws Exception {
        Asm p = new Asm();
        p.movA(0x00);
        p.subA(0x01);
        p.halt();
        PmCpu cpu = runProgram(p).machine().cpu;
        boolean ok = cpu.a == 0xFF
                && (cpu.f & PmCpu.FLAG_CARRY) != 0
                && (cpu.f & PmCpu.FLAG_SIGN) != 0
                && (cpu.f & PmCpu.FLAG_ZERO) == 0;
        check(reporter, "S1C88: SUB A,#imm borrows and sets sign", ok,
                "A=" + hex(cpu.a) + " F=" + hex(cpu.f));

        Asm q = new Asm();
        q.movA(0x40);
        q.cmpA(0x40);
        q.halt();
        cpu = runProgram(q).machine().cpu;
        ok = cpu.a == 0x40 && (cpu.f & PmCpu.FLAG_ZERO) != 0;
        check(reporter, "S1C88: CMP A,#imm compares without touching A", ok,
                "A=" + hex(cpu.a) + " F=" + hex(cpu.f));
    }

    private static void logic(Reporter reporter) throws Exception {
        Asm p = new Asm();
        p.movA(0xF0);
        p.andA(0x0F);
        p.halt();
        PmCpu cpu = runProgram(p).machine().cpu;
        boolean andOk = cpu.a == 0x00 && (cpu.f & PmCpu.FLAG_ZERO) != 0;

        Asm q = new Asm();
        q.movA(0x00);
        q.orA(0x81);
        q.halt();
        PmCpu cpu2 = runProgram(q).machine().cpu;
        boolean orOk = cpu2.a == 0x81 && (cpu2.f & PmCpu.FLAG_SIGN) != 0;

        Asm r = new Asm();
        r.movA(0xC0);
        r.xorA(0xC0);
        r.halt();
        PmCpu cpu3 = runProgram(r).machine().cpu;
        boolean xorOk = cpu3.a == 0x00 && (cpu3.f & PmCpu.FLAG_ZERO) != 0;

        check(reporter, "S1C88: AND/OR/XOR update zero and sign",
                andOk && orOk && xorOk,
                "AND=" + hex(cpu.a) + " OR=" + hex(cpu2.a) + " XOR=" + hex(cpu3.a));
    }

    private static void arithmetic16(Reporter reporter) throws Exception {
        Asm p = new Asm();
        p.movBA(0x1234);
        p.addBA(0x1111);
        p.halt();
        PmCpu cpu = runProgram(p).machine().cpu;
        check(reporter, "S1C88: 16-bit ADD BA,#nnnn", cpu.getBA() == 0x2345,
                "BA=0x" + Integer.toHexString(cpu.getBA()));

        Asm q = new Asm();
        q.movBA(0xFFFF);
        q.addBA(0x0001);
        q.halt();
        cpu = runProgram(q).machine().cpu;
        boolean ok = cpu.getBA() == 0x0000
                && (cpu.f & PmCpu.FLAG_ZERO) != 0
                && (cpu.f & PmCpu.FLAG_CARRY) != 0;
        check(reporter, "S1C88: 16-bit ADD wraps with zero and carry", ok,
                "BA=0x" + Integer.toHexString(cpu.getBA()) + " F=" + hex(cpu.f));

        Asm r = new Asm();
        r.movHL(0x4000);
        r.movBA(0x0100);
        r.b(0xCF, 0x20);      // ADD HL,BA
        r.halt();
        cpu = runProgram(r).machine().cpu;
        check(reporter, "S1C88: 16-bit ADD HL,BA", cpu.getHL() == 0x4100,
                "HL=0x" + Integer.toHexString(cpu.getHL()));
    }

    private static void shiftsAndRotates(Reporter reporter) throws Exception {
        Asm p = new Asm();
        p.movA(0x81);
        p.rolcA();
        p.halt();
        PmCpu cpu = runProgram(p).machine().cpu;
        boolean ok = cpu.a == 0x02 && (cpu.f & PmCpu.FLAG_CARRY) != 0;
        check(reporter, "S1C88: ROLC A rotates through carry", ok,
                "A=" + hex(cpu.a) + " F=" + hex(cpu.f));

        Asm q = new Asm();
        q.movA(0x81);
        q.rolA();
        q.halt();
        cpu = runProgram(q).machine().cpu;
        check(reporter, "S1C88: ROL A rotates without carry",
                cpu.a == 0x03 && (cpu.f & PmCpu.FLAG_CARRY) != 0,
                "A=" + hex(cpu.a));

        Asm r = new Asm();
        r.movA(0x04);
        r.shrA();
        r.halt();
        cpu = runProgram(r).machine().cpu;
        check(reporter, "S1C88: SHR A shifts right", cpu.a == 0x02,
                "A=" + hex(cpu.a));
    }

    private static void multiplyDivide(Reporter reporter) throws Exception {
        Asm p = new Asm();
        p.movA(0x10);
        p.movL(0x0F);
        p.mulLA();
        p.halt();
        PmCpu cpu = runProgram(p).machine().cpu;
        check(reporter, "S1C88: MUL L,A produces a 16-bit product in HL",
                cpu.getHL() == 0x00F0, "HL=0x" + Integer.toHexString(cpu.getHL()));

        Asm q = new Asm();
        q.movA(0x10);
        q.movL(0x00);
        q.movH(0x01);         // HL = 0x0100
        q.divHLA();
        q.halt();
        cpu = runProgram(q).machine().cpu;
        boolean ok = cpu.getHL() == 0x0010;
        check(reporter, "S1C88: DIV HL,A puts quotient in L and remainder in H", ok,
                "HL=0x" + Integer.toHexString(cpu.getHL()));
    }

    private static void branchLoop(Reporter reporter) throws Exception {
        Asm p = new Asm();
        p.movA(0x00);
        p.movB(0x05);
        p.label("loop");
        p.incA();
        p.decB();
        p.jnz("loop");
        p.halt();
        PmCpu cpu = runProgram(p).machine().cpu;
        boolean ok = cpu.a == 0x05 && cpu.b == 0x00 && (cpu.f & PmCpu.FLAG_ZERO) != 0;
        check(reporter, "S1C88: JNZ relative loop runs the expected number of times", ok,
                "A=" + hex(cpu.a) + " B=" + hex(cpu.b));
    }

    private static void callAndReturn(Reporter reporter) throws Exception {
        Asm p = new Asm();
        p.call("sub");
        p.movB(0x7E);
        p.halt();
        p.label("sub");
        p.movA(0x42);
        p.ret();
        PmCpu cpu = runProgram(p).machine().cpu;
        boolean ok = cpu.a == 0x42 && cpu.b == 0x7E;
        check(reporter, "S1C88: CALL #ss and RET return to the following instruction", ok,
                "A=" + hex(cpu.a) + " B=" + hex(cpu.b));
    }

    private static void stackRoundTrip(Reporter reporter) throws Exception {
        Asm p = new Asm();
        p.movSP(0x1800);
        p.movBA(0xBEEF);
        p.pushBA();
        p.movBA(0x0000);
        p.popBA();
        p.halt();
        PmMachine machine = runProgram(p).machine();
        PmCpu cpu = machine.cpu;
        boolean ok = cpu.getBA() == 0xBEEF && cpu.getSP() == 0x1800
                && machine.peekRam(0x07FE) == 0xEF && machine.peekRam(0x07FF) == 0xBE;
        check(reporter, "S1C88: PUSH BA/POP BA use the stack in the documented order", ok,
                "BA=0x" + Integer.toHexString(cpu.getBA())
                        + " SP=0x" + Integer.toHexString(cpu.getSP()));
    }

    private static void ramStoreLoad(Reporter reporter) throws Exception {
        Asm p = new Asm();
        p.movHL(0x1200);
        p.stHL(0x5A);
        p.ldAHL();
        p.halt();
        PmMachine machine = runProgram(p).machine();
        boolean ok = machine.cpu.a == 0x5A && machine.peekRam(0x0200) == 0x5A;
        check(reporter, "PM: program can store to and load from internal RAM", ok,
                "A=" + hex(machine.cpu.a) + " [0x1200]=" + hex(machine.peekRam(0x0200)));
    }

    private static void indexedN(Reporter reporter) throws Exception {
        Asm p = new Asm();
        p.movN(0x12);         // N base = 0x1200
        p.stMemN(0x36, 0x77); // MOV [N+#0x36],#0x77
        p.ldMemN(0x36);       // MOV A,[N+#0x36]
        p.halt();
        PmMachine machine = runProgram(p).machine();
        boolean ok = machine.cpu.a == 0x77 && machine.peekRam(0x0236) == 0x77;
        check(reporter, "S1C88: [N+#nn] addressing uses the N base register", ok,
                "A=" + hex(machine.cpu.a) + " [0x1236]=" + hex(machine.peekRam(0x0236)));
    }

    private static void lcdPixels(Reporter reporter) throws Exception {
        Asm p = new Asm();
        p.movHL(0x20FE);
        p.stHL(0xAF);         // display on
        p.stHL(0xB0);         // page 0
        p.stHL(0x00);         // column = 0
        p.stHL(0x10);         // column high nibble = 0
        p.stHL(0x00);
        p.movHL(0x20FF);
        p.stHL(0xFF);         // eight pixels at x=0..7, y=0..7
        p.halt();
        PmCore core = runProgram(p);
        int[] fb = core.framebuffer();
        // LCD RAM is column-major: one data byte is eight vertical pixels. 0xFF at column 0 lights
        // x=0 for y=0..7 and nothing else.
        boolean ok = fb[0] == PmPpu.ON_COLOR
                && fb[7 * PmPpu.WIDTH] == PmPpu.ON_COLOR
                && fb[8 * PmPpu.WIDTH] == PmPpu.OFF_COLOR
                && fb[1] == PmPpu.OFF_COLOR;
        check(reporter, "PM LCD: program writing LCD RAM lights the expected pixels", ok,
                "p(0,0)=" + Integer.toHexString(fb[0])
                        + " p(0,7)=" + Integer.toHexString(fb[7 * PmPpu.WIDTH])
                        + " p(0,8)=" + Integer.toHexString(fb[8 * PmPpu.WIDTH])
                        + " p(1,0)=" + Integer.toHexString(fb[1]));
    }

    private static void lcdInvert(Reporter reporter) throws Exception {
        Asm p = new Asm();
        p.movHL(0x20FE);
        p.stHL(0xAF);         // display on
        p.stHL(0xB0);         // page 0
        p.stHL(0xA7);         // invert all pixels
        p.movHL(0x20FF);
        p.stHL(0x0F);         // pixels x=0..3 lit, x=4..7 dark
        p.halt();
        PmCore core = runProgram(p);
        int[] fb = core.framebuffer();
        boolean ok = fb[0] == PmPpu.OFF_COLOR && fb[4] == PmPpu.ON_COLOR
                && fb[8] == PmPpu.ON_COLOR;
        check(reporter, "PM LCD: 'invert all pixels' control bit is applied at render time", ok,
                "p0=" + Integer.toHexString(fb[0]) + " p4=" + Integer.toHexString(fb[4]));
    }

    private static void lcdDisplayOff(Reporter reporter) throws Exception {
        Asm p = new Asm();
        p.movHL(0x20FE);
        p.stHL(0xAF);         // display on
        p.stHL(0xB0);
        p.movHL(0x20FF);
        p.stHL(0xFF);
        p.movHL(0x20FE);
        p.stHL(0xAE);         // display off
        p.halt();
        PmCore core = runProgram(p);
        int[] fb = core.framebuffer();
        boolean ok = fb[0] == PmPpu.OFF_COLOR && fb[7] == PmPpu.OFF_COLOR;
        check(reporter, "PM LCD: display-off blanks the framebuffer", ok,
                "p0=" + Integer.toHexString(fb[0]));
    }

    private static void keypadMapping(Reporter reporter) {
        PmCore core = new PmCore();
        try {
            core.loadRom(new Asm().halt().build());
        } catch (IOException e) {
            check(reporter, "PM input: keypad mapping", false, e.getMessage());
            return;
        }
        PmMachine m = core.machine();
        boolean ok = true;
        StringBuilder detail = new StringBuilder();
        int[] hostBits = {0x01, 0x02, 0x08, 0x04, 0x10, 0x20, 0x40, 0x80};
        int[] pmBits = {0x01, 0x02, 0x04, 0x80, 0x08, 0x10, 0x20, 0x40};
        for (int i = 0; i < hostBits.length; i++) {
            core.setButtons(0, hostBits[i]);
            int expected = (~pmBits[i]) & 0xFF;
            if (m.keypadRegister() != expected) {
                ok = false;
                detail.append("host 0x").append(Integer.toHexString(hostBits[i]))
                        .append(" -> 0x").append(Integer.toHexString(m.keypadRegister()))
                        .append(" (want 0x").append(Integer.toHexString(expected)).append(") ");
            }
        }
        core.setButtons(0, 0);
        if (m.keypadRegister() != 0xFF) {
            ok = false;
            detail.append("released=0x").append(Integer.toHexString(m.keypadRegister()));
        }
        check(reporter, "PM input: host bits map to A/B/C/Power/D-pad, active low", ok,
                ok ? "all eight bits mapped" : detail.toString());
    }

    private static void keypadReadByProgram(Reporter reporter) throws Exception {
        Asm p = new Asm();
        p.movHL(0x2052);
        p.ldAHL();            // A = keypad register
        p.stAAbs(0x1200);     // MOV [#0x1200],A
        p.halt();
        PmCore core = new PmCore();
        core.loadRom(p.build());
        core.setButtons(0, PmMachine.BUTTON_A | PmMachine.BUTTON_UP);
        core.stepFrame();
        int stored = core.machine().peekRam(0x0200);
        boolean ok = stored == 0xF6;
        check(reporter, "PM input: a program reading 0x2052 sees the pressed keys", ok,
                "stored=" + hex(stored) + " (want 0xf6)");
    }

    private static void saveStateRoundTrip(Reporter reporter) throws Exception {
        Asm p = new Asm();
        p.movHL(0x1234);
        p.stHL(0xA5);
        p.movHL(0x20FE);
        p.stHL(0xAF);
        p.stHL(0xB0);
        p.movHL(0x20FF);
        p.stHL(0xFF);
        p.idle();
        PmCore core = runProgram(p);
        byte[] saved = core.saveState();
        core.stepFrame();
        core.stepFrame();
        core.setButtons(0, PmMachine.BUTTON_A);
        core.loadState(saved);
        byte[] again = core.saveState();
        boolean stable = saved.length == again.length && java.util.Arrays.equals(saved, again);
        int[] fb = core.framebuffer();
        boolean lcd = fb[0] == PmPpu.ON_COLOR && fb[8] == PmPpu.OFF_COLOR;
        boolean ram = core.machine().peekRam(0x0234) == 0xA5;
        check(reporter, "PM save state: CPU/RAM/LCD round trip is byte-identical", stable,
                saved.length + " vs " + again.length + " bytes");
        check(reporter, "PM save state: RAM and LCD survive the reload", lcd && ram,
                "pixel0=" + Integer.toHexString(fb[0]) + " [0x1234]="
                        + hex(core.machine().peekRam(0x0234)));
    }

    private static void idleLoopTerminates(Reporter reporter) throws Exception {
        Asm p = new Asm();
        p.movA(0x11);
        p.label("spin");
        p.jmp("spin");
        PmCore core = new PmCore();
        core.loadRom(p.build());
        long start = System.currentTimeMillis();
        core.stepFrame();
        core.stepFrame();
        long elapsed = System.currentTimeMillis() - start;
        boolean ok = core.machine().frameCount() == 2
                && core.machine().cpu.a == 0x11
                && elapsed < 5000;
        check(reporter, "PM frame loop: a jmp $ idle loop terminates on the cycle budget", ok,
                "frames=" + core.machine().frameCount() + " in " + elapsed + " ms");
    }

    private static void faultFreezesMachine(Reporter reporter) throws Exception {
        // 0xFE is the S1C88 CRASH opcode. A cartridge that executes it must stop this core, not
        // throw out of stepFrame() and take the host's emulation thread down with it.
        byte[] program = new byte[0x100];
        program[0] = (byte) 0xFE;
        PmCore core = new PmCore();
        PmMachine machine = null;
        try {
            core.loadRom(program);
            machine = core.machine();
            core.stepFrame();
            core.stepFrame();
        } catch (RuntimeException e) {
            check(reporter, "PM fault: an unsupported opcode freezes the core instead of throwing",
                    false, String.valueOf(e));
            return;
        }
        String reason = machine.faultReason();
        check(reporter, "PM fault: the reason names the opcode and the frame",
                reason != null && reason.contains("0xfe") && reason.contains("frame 0")
                        && machine.frameCount() == 1,
                reason + " frames=" + machine.frameCount());
        core.stepFrame();
        check(reporter, "PM fault: a frozen machine keeps serving frames without advancing",
                machine.frameCount() == 1 && machine.faultReason() != null,
                "frames=" + machine.frameCount());
        core.reset();
        check(reporter, "PM fault: reset clears the fault and restarts the frame counter",
                machine.faultReason() == null && machine.frameCount() == 0,
                String.valueOf(machine.faultReason()));
    }

    private static void undefinedOpcodesThrow(Reporter reporter) {
        TestBus bus = new TestBus();
        bus.mem[0x2100] = (byte) 0xFE;
        PmCpu cpu = new PmCpu(bus);
        cpu.resetAt(0x2100, 0);
        String message = null;
        try {
            cpu.step();
        } catch (IOException e) {
            message = e.getMessage();
        }
        boolean ok = message != null && message.contains("0xfe") && message.contains("2100");
        check(reporter, "S1C88: CRASH opcode 0xFE throws with opcode and PC", ok,
                String.valueOf(message));

        TestBus bus2 = new TestBus();
        bus2.mem[0x2100] = (byte) 0xCE;
        bus2.mem[0x2101] = (byte) 0xAB;
        PmCpu cpu2 = new PmCpu(bus2);
        cpu2.resetAt(0x2100, 0);
        message = null;
        try {
            cpu2.step();
        } catch (IOException e) {
            message = e.getMessage();
        }
        ok = message != null && message.contains("0xab");
        check(reporter, "S1C88: undefined prefixed opcode throws instead of running on", ok,
                String.valueOf(message));
    }

    private static void minHeaderRom(Reporter reporter) throws Exception {
        Asm p = new Asm();
        p.movA(0x99);
        p.halt();
        byte[] code = p.build();
        byte[] image = new byte[0x2100 + code.length];
        java.util.Arrays.fill(image, (byte) 0xFF);
        image[0] = 'M';
        image[1] = 'N';
        image[2] = 0x01;
        System.arraycopy(code, 0, image, 0x2100, code.length);
        PmCore core = new PmCore();
        core.loadRom(image);
        core.stepFrame();
        boolean ok = core.machine().cpu.a == 0x99;
        check(reporter, "PM loader: a .min image with its 0x100 byte header boots the stub BIOS", ok,
                "A=" + hex(core.machine().cpu.a));
    }

    /** Flat 64 KiB memory used for CPU-only tests. */
    static final class TestBus implements PmCpu.Bus {
        final byte[] mem = new byte[0x10000];

        @Override
        public int read(int address) {
            return mem[address & 0xFFFF] & 0xFF;
        }

        @Override
        public void write(int address, int value) {
            mem[address & 0xFFFF] = (byte) value;
        }
    }
}
