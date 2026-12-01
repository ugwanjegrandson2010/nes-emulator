package emu.test;

import emu.CoreRegistry;
import emu.EmulatorCore;
import emu.a26.A26Core;
import emu.a26.A26Machine;
import emu.a26.Tia;

/**
 * Verification of the Atari 2600 core.
 *
 * <p>The ROMs below are hand-assembled 6502 programs laid out exactly as a cartridge would be.
 * They exercise the 6507 through its real bus, the TIA register map, playfield rendering,
 * VSYNC/VBLANK timing, the two-voice sound generator and the RIOT joystick port.</p>
 */
public final class A26Tests {

    public interface Reporter {
        void check(String name, boolean ok, String detail);
    }

    private A26Tests() {
    }

    public static void run(Reporter reporter) throws Exception {
        cpuAndRam(reporter);
        playfield(reporter);
        vblankBlanksPicture(reporter);
        sound(reporter);
        joystick(reporter);
        saveStateRoundTrip(reporter);
        rejectsLargeCartridges(reporter);
        registryEntry(reporter);
    }

    private static byte[] rom(byte[] program) {
        byte[] rom = new byte[4096];
        System.arraycopy(program, 0, rom, 0, program.length);
        rom[0x0FFC] = 0x00;   // reset vector -> 0x1000, where the cartridge is mapped
        rom[0x0FFD] = 0x10;
        rom[0x0FFE] = 0x00;   // IRQ/BRK vector -> 0x1000 (the tests do not take interrupts)
        rom[0x0FFF] = 0x10;
        return rom;
    }

    private static A26Core load(byte[] program) throws Exception {
        A26Core core = new A26Core();
        core.loadRom(rom(program));
        return core;
    }

    private static void cpuAndRam(Reporter reporter) {
        // lda #$12 / adc #$34 / sta $80 / inc $80 / sta $81 / jmp $000F
        byte[] program = {
                (byte) 0xA9, 0x12,
                0x69, 0x34,
                (byte) 0x85, (byte) 0x80,
                (byte) 0xE6, (byte) 0x80,
                (byte) 0x85, (byte) 0x81,
                0x4C, 0x0B, 0x10
        };
        try {
            A26Core core = load(program);
            A26Machine machine = core.machine();
            for (int i = 0; i < 8; i++) {
                machine.cpu.step();
            }
            reporter.check("a26: 6507 ADC and zero-page stores",
                    machine.read(0x80) == 0x47 && machine.read(0x81) == 0x46,
                    String.format("0x%02X 0x%02X", machine.read(0x80), machine.read(0x81)));
            reporter.check("a26: reset vector leaves the PC in the cartridge",
                    machine.cpu.pc >= 0x1000, String.format("pc=0x%04X", machine.cpu.pc));
        } catch (Exception e) {
            reporter.check("a26: cpu", false, String.valueOf(e));
        }
    }

    private static void playfield(Reporter reporter) {
        // VSYNC on, three WSYNCs, VSYNC off, VBLANK off, solid playfield, then a WSYNC loop.
        byte[] program = {
                (byte) 0xA9, 0x02, (byte) 0x85, 0x00,
                (byte) 0x85, 0x02, (byte) 0x85, 0x02, (byte) 0x85, 0x02,
                (byte) 0xA9, 0x00, (byte) 0x85, 0x00, (byte) 0x85, 0x01,
                (byte) 0xA9, 0x46, (byte) 0x85, 0x08,
                (byte) 0xA9, 0x00, (byte) 0x85, 0x09,
                (byte) 0xA9, (byte) 0xFF, (byte) 0x85, 0x0D, (byte) 0x85, 0x0E, (byte) 0x85, 0x0F,
                (byte) 0x85, 0x02,
                0x4C, 0x20, 0x10
        };
        try {
            A26Core core = load(program);
            core.stepFrame();
            int expected = Tia.color(0x46);
            int pixel = core.framebuffer()[50 * 160 + 80];
            reporter.check("a26: solid playfield covers the screen", pixel == expected,
                    String.format("0x%08X expected 0x%08X", pixel, expected));
            reporter.check("a26: VBLANK released so lines are displayed",
                    core.machine().tia.displayRow > 100,
                    "displayRow=" + core.machine().tia.displayRow);
        } catch (Exception e) {
            reporter.check("a26: playfield", false, String.valueOf(e));
        }
    }

    private static void vblankBlanksPicture(Reporter reporter) {
        // The same program but VBLANK is never released: the picture must stay black.
        byte[] program = {
                (byte) 0xA9, 0x02, (byte) 0x85, 0x00,
                (byte) 0x85, 0x02, (byte) 0x85, 0x02, (byte) 0x85, 0x02,
                (byte) 0xA9, 0x00, (byte) 0x85, 0x00,
                (byte) 0xA9, (byte) 0xFF, (byte) 0x85, 0x0D, (byte) 0x85, 0x0E, (byte) 0x85, 0x0F,
                (byte) 0xA9, 0x46, (byte) 0x85, 0x08,
                (byte) 0x85, 0x02,
                0x4C, 0x19, 0x10
        };
        try {
            A26Core core = load(program);
            core.stepFrame();
            int pixel = core.framebuffer()[50 * 160 + 80];
            reporter.check("a26: VBLANK keeps the raster black", pixel == 0xFF000000,
                    String.format("0x%08X", pixel));
        } catch (Exception e) {
            reporter.check("a26: vblank", false, String.valueOf(e));
        }
    }

    private static void sound(Reporter reporter) {
        byte[] program = {
                (byte) 0xA9, 0x0F, (byte) 0x85, 0x15, (byte) 0x85, 0x16,
                (byte) 0xA9, 0x1F, (byte) 0x85, 0x17, (byte) 0x85, 0x18,
                (byte) 0xA9, 0x0F, (byte) 0x85, 0x19, (byte) 0x85, 0x1A,
                (byte) 0x85, 0x02,
                0x4C, 0x12, 0x10
        };
        try {
            A26Core core = load(program);
            core.stepFrame();
            short[] samples = new short[8192];
            int count = core.readAudio(samples, 0, samples.length);
            boolean nonSilent = false;
            boolean polarity = false;
            int sign = 0;
            for (int i = 0; i < count; i++) {
                if (samples[i] != 0) {
                    nonSilent = true;
                }
                int s = Integer.signum(samples[i]);
                if (s != 0) {
                    if (sign != 0 && s != sign) {
                        polarity = true;
                    }
                    sign = s;
                }
            }
            reporter.check("a26: TIA audio produces samples", count > 0, "samples=" + count);
            reporter.check("a26: TIA audio is audible", nonSilent, "all zero");
            reporter.check("a26: TIA audio alternates polarity", polarity, "no waveform");
        } catch (Exception e) {
            reporter.check("a26: sound", false, String.valueOf(e));
        }
    }

    private static void joystick(Reporter reporter) {
        try {
            A26Core core = load(new byte[]{(byte) 0x4C, 0x00, 0x00});
            core.setButtons(0, A26Core.UP | A26Core.FIRE);
            int switchA = core.machine().read(0x280);
            int switchB = core.machine().read(0x282);
            reporter.check("a26: joystick up pulls SWCHA bit 4 low", (switchA & 0x10) == 0,
                    String.format("SWCHA=0x%02X", switchA));
            reporter.check("a26: fire pulls SWCHB bit 3 low", (switchB & 0x08) == 0,
                    String.format("SWCHB=0x%02X", switchB));
            int inpt = core.machine().read(0x0C);
            reporter.check("a26: fire is visible on INPT4", inpt == 0x00,
                    String.format("INPT4=0x%02X", inpt));
        } catch (Exception e) {
            reporter.check("a26: joystick", false, String.valueOf(e));
        }
    }

    private static void saveStateRoundTrip(Reporter reporter) {
        try {
            A26Core core = load(new byte[]{(byte) 0x4C, 0x00, 0x00});
            A26Machine machine = core.machine();
            machine.write(0x80, 0xAB);
            machine.cpu.a = 0x5A;
            byte[] state = core.saveState();
            machine.write(0x80, 0x00);
            machine.cpu.a = 0x00;
            core.loadState(state);
            reporter.check("a26: save state restores RAM and registers",
                    machine.read(0x80) == 0xAB && machine.cpu.a == 0x5A,
                    String.format("ram=0x%02X a=0x%02X", machine.read(0x80), machine.cpu.a));
        } catch (Exception e) {
            reporter.check("a26: save state", false, String.valueOf(e));
        }
    }

    private static void rejectsLargeCartridges(Reporter reporter) {
        try {
            A26Core core = new A26Core();
            core.loadRom(new byte[8192]);
            reporter.check("a26: bank-switched images are rejected", false, "8 KiB image loaded");
        } catch (java.io.IOException e) {
            reporter.check("a26: bank-switched images are rejected",
                    e.getMessage().contains("bank-switched"), e.getMessage());
        }
    }

    private static void registryEntry(Reporter reporter) {
        EmulatorCore core = CoreRegistry.createFor("a26");
        reporter.check("a26: registry resolves .a26",
                core != null && "Atari 2600".equals(core.name()) && core.width() == 160,
                core == null ? "null" : core.name());
    }
}
