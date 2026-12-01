package emu.test;

import emu.CoreRegistry;
import emu.EmulatorCore;
import emu.sg.SgCore;
import emu.sg.Sg1000Machine;
import emu.vdp.Tms9918;

/**
 * Verification of the SG-1000 core and the TMS9918 VDP it uses.
 *
 * <p>The Z80 program below writes the VDP's real control and data ports to select Graphics I,
 * point the name/colour/pattern tables at the documented addresses, upload a solid tile and its
 * colour byte, and then idles. The checks assert the rendered pixels, the PSG output and a
 * save-state round trip.</p>
 */
public final class SgTests {

    public interface Reporter {
        void check(String name, boolean ok, String detail);
    }

    private SgTests() {
    }

    public static void run(Reporter reporter) throws Exception {
        graphicsOne(reporter);
        sound(reporter);
        saveStateRoundTrip(reporter);
        registryEntry(reporter);
    }

    private static byte[] romWith(byte[] program) {
        byte[] rom = new byte[0x8000];
        System.arraycopy(program, 0, rom, 0, program.length);
        return rom;
    }

    private static SgCore load(byte[] program) throws Exception {
        SgCore core = new SgCore();
        core.loadRom(romWith(program));
        return core;
    }

    private static void graphicsOne(Reporter reporter) {
        byte[] program = {
                0x31, (byte) 0xF0, (byte) 0xDF,          // ld sp,0xDFF0
                0x3E, 0x00, (byte) 0xD3, (byte) 0xBF,    // R0 = 0x00 (Graphics I)
                0x3E, (byte) 0x80, (byte) 0xD3, (byte) 0xBF,
                0x3E, 0x40, (byte) 0xD3, (byte) 0xBF,    // R1 = 0x40 (display on)
                0x3E, (byte) 0x81, (byte) 0xD3, (byte) 0xBF,
                0x3E, 0x06, (byte) 0xD3, (byte) 0xBF,    // R2 = 0x06 -> name table 0x1800
                0x3E, (byte) 0x82, (byte) 0xD3, (byte) 0xBF,
                0x3E, (byte) 0x80, (byte) 0xD3, (byte) 0xBF, // R3 = 0x80 -> colour table 0x2000
                0x3E, (byte) 0x83, (byte) 0xD3, (byte) 0xBF,
                0x3E, 0x00, (byte) 0xD3, (byte) 0xBF,    // R4 = 0x00 -> pattern table 0x0000
                0x3E, (byte) 0x84, (byte) 0xD3, (byte) 0xBF,
                0x3E, 0x76, (byte) 0xD3, (byte) 0xBF,    // R5 = 0x76 -> sprite table 0x3B00
                0x3E, (byte) 0x85, (byte) 0xD3, (byte) 0xBF,
                0x3E, 0x00, (byte) 0xD3, (byte) 0xBF,    // R6 = 0x00 -> sprite patterns 0x0000
                0x3E, (byte) 0x86, (byte) 0xD3, (byte) 0xBF,
                0x3E, 0x01, (byte) 0xD3, (byte) 0xBF,    // R7 = 0x01 -> black backdrop
                0x3E, (byte) 0x87, (byte) 0xD3, (byte) 0xBF,
                0x3E, 0x00, (byte) 0xD3, (byte) 0xBF,    // VRAM write address 0x0000
                0x3E, 0x40, (byte) 0xD3, (byte) 0xBF,
                // tile 0: eight rows of opaque pixels
                0x3E, (byte) 0xFF, (byte) 0xD3, (byte) 0xBE,
                0x3E, (byte) 0xFF, (byte) 0xD3, (byte) 0xBE,
                0x3E, (byte) 0xFF, (byte) 0xD3, (byte) 0xBE,
                0x3E, (byte) 0xFF, (byte) 0xD3, (byte) 0xBE,
                0x3E, (byte) 0xFF, (byte) 0xD3, (byte) 0xBE,
                0x3E, (byte) 0xFF, (byte) 0xD3, (byte) 0xBE,
                0x3E, (byte) 0xFF, (byte) 0xD3, (byte) 0xBE,
                0x3E, (byte) 0xFF, (byte) 0xD3, (byte) 0xBE,
                0x3E, 0x00, (byte) 0xD3, (byte) 0xBF,    // VRAM write address 0x2000
                0x3E, 0x60, (byte) 0xD3, (byte) 0xBF,
                0x3E, (byte) 0xF1, (byte) 0xD3, (byte) 0xBE,   // white on black
                0x3E, (byte) 0xF1, (byte) 0xD3, (byte) 0xBE,
                0x3E, (byte) 0xF1, (byte) 0xD3, (byte) 0xBE,
                0x3E, (byte) 0xF1, (byte) 0xD3, (byte) 0xBE,
                0x3E, (byte) 0xF1, (byte) 0xD3, (byte) 0xBE,
                0x3E, (byte) 0xF1, (byte) 0xD3, (byte) 0xBE,
                0x3E, (byte) 0xF1, (byte) 0xD3, (byte) 0xBE,
                0x3E, (byte) 0xF1, (byte) 0xD3, (byte) 0xBE,
                0x18, (byte) 0xFE                          // jr $
        };
        try {
            SgCore core = load(program);
            core.stepFrame();
            int pixel = core.framebuffer()[100 * 256 + 100];
            reporter.check("sg: Graphics I renders an uploaded tile", pixel == 0xFFFFFFFF,
                    String.format("0x%08X", pixel));
            Tms9918 vdp = core.machine().vdp;
            reporter.check("sg: VDP registers reached the chip",
                    (vdp.regs[1] & 0x40) != 0 && vdp.regs[2] == 0x06,
                    "R1=0x" + Integer.toHexString(vdp.regs[1]));
        } catch (Exception e) {
            reporter.check("sg: graphics", false, String.valueOf(e));
        }
    }

    private static void sound(Reporter reporter) {
        byte[] program = {
                0x3E, (byte) 0x80, (byte) 0xD3, 0x7F,
                0x3E, 0x0D, (byte) 0xD3, 0x7F,
                0x3E, 0x3F, (byte) 0xD3, 0x7F,
                0x3E, (byte) 0x90, (byte) 0xD3, 0x7F,
                0x3E, 0x00, (byte) 0xD3, 0x7F,
                0x18, (byte) 0xFE
        };
        try {
            SgCore core = load(program);
            core.stepFrame();
            short[] samples = new short[4096];
            int count = core.readAudio(samples, 0, samples.length);
            boolean nonSilent = false;
            for (int i = 0; i < count; i++) {
                if (samples[i] != 0) {
                    nonSilent = true;
                }
            }
            reporter.check("sg: PSG produces sound", count > 0 && nonSilent,
                    "samples=" + count + " silent=" + !nonSilent);
        } catch (Exception e) {
            reporter.check("sg: sound", false, String.valueOf(e));
        }
    }

    private static void saveStateRoundTrip(Reporter reporter) {
        try {
            SgCore core = load(new byte[]{0x18, (byte) 0xFE});
            Sg1000Machine machine = core.machine();
            machine.write(0xC000, 0xAB);
            machine.cpu.a = 0x5A;
            byte[] state = core.saveState();
            machine.write(0xC000, 0x00);
            machine.cpu.a = 0x00;
            core.loadState(state);
            reporter.check("sg: save state restores RAM and registers",
                    machine.read(0xC000) == 0xAB && machine.cpu.a == 0x5A,
                    String.format("ram=0x%02X a=0x%02X", machine.read(0xC000), machine.cpu.a));
        } catch (Exception e) {
            reporter.check("sg: save state", false, String.valueOf(e));
        }
    }

    private static void registryEntry(Reporter reporter) {
        EmulatorCore core = CoreRegistry.createFor("sg");
        reporter.check("sg: registry resolves .sg",
                core != null && "Sega SG-1000".equals(core.name()) && core.width() == 256,
                core == null ? "null" : core.name());
    }
}
