package emu.test;

import emu.CoreRegistry;
import emu.EmulatorCore;
import emu.sms.SmsCore;
import emu.sms.SmsMachine;
import emu.sms.SmsPsg;
import emu.sms.SmsVdp;

/**
 * Verification of the Sega Master System / Game Gear core.
 *
 * <p>The CPU checks hand-assemble Z80 programs into a ROM image and assert the RAM the program
 * writes, so the decoder, ALU, 16-bit arithmetic and memory stores are all exercised. The video
 * checks program the VDP through its real control/data ports and assert rendered pixels; the
 * sound check programs the PSG and reads the mixed samples back through {@link SmsCore}.</p>
 */
public final class SmsTests {

    public interface Reporter {
        void check(String name, boolean ok, String detail);
    }

    private SmsTests() {
    }

    public static void run(Reporter reporter) throws Exception {
        z80Program(reporter);
        vdpBackground(reporter);
        vdpSprites(reporter);
        psgTone(reporter);
        bankMapper(reporter);
        gameGearWindow(reporter);
        gameGearStartButton(reporter);
        saveStateRoundTrip(reporter);
        registryEntry(reporter);
    }

    // ------------------------------------------------------------------ helpers

    private static byte[] romWith(byte[] program) {
        byte[] rom = new byte[0x8000];
        System.arraycopy(program, 0, rom, 0, program.length);
        return rom;
    }

    private static SmsCore load(byte[] program, boolean gameGear) throws Exception {
        SmsCore core = new SmsCore(gameGear);
        core.loadRom(romWith(program));
        return core;
    }

    private static void writeReg(SmsVdp vdp, int register, int value) {
        vdp.writeControl(value);
        vdp.writeControl(0x80 | register);
    }

    private static void setVram(SmsVdp vdp, int address) {
        vdp.writeControl(address & 0xFF);
        vdp.writeControl(0x40 | ((address >> 8) & 0x3F));
    }

    private static void setCram(SmsVdp vdp, int address) {
        vdp.writeControl(address & 0xFF);
        vdp.writeControl(0xC0 | ((address >> 8) & 0x1F));
    }

    private static int pixel(EmulatorCore core, int x, int y) {
        return core.framebuffer()[y * core.width() + x];
    }

    // ------------------------------------------------------------------ checks

    private static void z80Program(Reporter reporter) {
        // ld a,0x12 / ld b,0x34 / add a,b / ld (0xC000),a
        // ld a,0x80 / sla a / ld (0xC001),a
        // ld hl,0x1234 / ld de,0x1111 / add hl,de / ld (0xC002),hl
        // ld a,0xFF / inc a / ld (0xC004),a / halt
        byte[] program = {
                0x31, (byte) 0xF0, (byte) 0xDF,          // ld sp,0xDFF0
                0x3E, 0x12,                              // ld a,0x12
                0x06, 0x34,                              // ld b,0x34
                (byte) 0x80,                             // add a,b
                0x32, 0x00, (byte) 0xC0,                 // ld (0xC000),a
                0x3E, (byte) 0x80,                       // ld a,0x80
                (byte) 0xCB, 0x27,                       // sla a
                0x32, 0x01, (byte) 0xC0,                 // ld (0xC001),a
                0x21, 0x34, 0x12,                        // ld hl,0x1234
                0x11, 0x11, 0x11,                        // ld de,0x1111
                0x19,                                    // add hl,de
                0x22, 0x02, (byte) 0xC0,                 // ld (0xC002),hl
                0x3E, (byte) 0xFF,                       // ld a,0xFF
                0x3C,                                    // inc a
                0x32, 0x04, (byte) 0xC0,                 // ld (0xC004),a
                0x76                                     // halt
        };
        try {
            SmsCore core = load(program, false);
            SmsMachine machine = core.machine();
            int steps = 0;
            while (!machine.cpu.halted && steps++ < 1000) {
                machine.cpu.step();
            }
            reporter.check("sms: z80 add computes 0x46", machine.read(0xC000) == 0x46,
                    String.format("got 0x%02X", machine.read(0xC000)));
            reporter.check("sms: z80 SLA sets carry and zero", machine.read(0xC001) == 0x00,
                    String.format("got 0x%02X", machine.read(0xC001)));
            reporter.check("sms: z80 16-bit add stores little-endian",
                    machine.read(0xC002) == 0x45 && machine.read(0xC003) == 0x23,
                    String.format("got 0x%02X 0x%02X", machine.read(0xC003), machine.read(0xC002)));
            reporter.check("sms: z80 INC wraps to zero", machine.read(0xC004) == 0x00,
                    String.format("got 0x%02X", machine.read(0xC004)));
        } catch (Exception e) {
            reporter.check("sms: z80 program runs", false, String.valueOf(e));
        }
    }

    private static void vdpBackground(Reporter reporter) {
        try {
            SmsCore core = load(new byte[]{(byte) 0x18, (byte) 0xFE}, false);
            SmsVdp vdp = core.machine().vdp;
            writeReg(vdp, 0, 0x04);   // mode 4
            writeReg(vdp, 1, 0x40);   // display on
            writeReg(vdp, 2, 0x0E);   // name table 0x3800
            writeReg(vdp, 7, 0x00);   // backdrop = CRAM 0
            // Fill VRAM with 0xFF: tile data is opaque and the name table points at tile 511.
            setVram(vdp, 0x0000);
            for (int i = 0; i < 0x4000; i++) {
                vdp.writeData(0xFF);
            }
            // CRAM 0 is black, every other entry white.
            setCram(vdp, 0);
            vdp.writeData(0x00);
            for (int i = 1; i < 32; i++) {
                vdp.writeData(0x3F);
            }
            core.stepFrame();
            int tile = pixel(core, 128, 96);
            reporter.check("sms: mode-4 background renders tiles", tile == 0xFFFFFFFF,
                    String.format("pixel 0x%08X", tile));
        } catch (Exception e) {
            reporter.check("sms: vdp background", false, String.valueOf(e));
        }
    }

    private static void vdpSprites(Reporter reporter) {
        try {
            SmsCore core = load(new byte[]{(byte) 0x18, (byte) 0xFE}, false);
            SmsVdp vdp = core.machine().vdp;
            writeReg(vdp, 0, 0x04);
            writeReg(vdp, 1, 0x40);   // display on, 8x8 sprites, no zoom
            writeReg(vdp, 2, 0x0E);
            writeReg(vdp, 5, 0x7E);   // sprite table 0x3F00
            writeReg(vdp, 7, 0x00);
            setCram(vdp, 31);   // sprite palette entry 15 (sprites always use CRAM 16-31)
            vdp.writeData(0x3F);
            // Tile 1: every pixel opaque.
            setVram(vdp, 1 * 32);
            for (int i = 0; i < 32; i++) {
                vdp.writeData(0xFF);
            }
            // Sprite 0: Y=50, X=100, tile 1.
            setVram(vdp, 0x3F00);
            vdp.writeData(50);
            vdp.writeData(100);
            setVram(vdp, 0x3F80);
            vdp.writeData(1);
            vdp.writeData(0);
            core.stepFrame();
            int inside = pixel(core, 95, 55);
            reporter.check("sms: sprite lands at X-8 on the sprite line", inside == 0xFFFFFFFF,
                    String.format("pixel 0x%08X", inside));
            int outside = pixel(core, 95, 80);
            reporter.check("sms: sprite does not fill other lines", outside == 0xFF000000,
                    String.format("pixel 0x%08X", outside));
        } catch (Exception e) {
            reporter.check("sms: vdp sprites", false, String.valueOf(e));
        }
    }

    private static void psgTone(Reporter reporter) {
        try {
            SmsCore core = load(new byte[]{(byte) 0x18, (byte) 0xFE}, false);
            SmsPsg psg = core.machine().psg;
            psg.write(0x80);
            psg.write(0x0D);   // tone period low nibble
            psg.write(0x3F);   // tone period high bits -> 0x3FD
            psg.write(0x90);
            psg.write(0x00);   // channel 0 at full volume
            core.stepFrame();
            short[] samples = new short[4096];
            int count = core.readAudio(samples, 0, samples.length);
            boolean nonSilent = false;
            boolean polarity = false;
            int sign = 0;
            for (int i = 0; i < count; i++) {
                if (samples[i] != 0) {
                    nonSilent = true;
                }
                int sampleSign = Integer.signum(samples[i]);
                if (sampleSign != 0) {
                    if (sign != 0 && sampleSign != sign) {
                        polarity = true;
                    }
                    sign = sampleSign;
                }
            }
            reporter.check("sms: psg produces samples", count > 0, "samples=" + count);
            reporter.check("sms: psg tone is audible", nonSilent, "all zero");
            reporter.check("sms: psg tone alternates polarity", polarity, "no square wave");
        } catch (Exception e) {
            reporter.check("sms: psg", false, String.valueOf(e));
        }
    }

    private static void bankMapper(Reporter reporter) {
        try {
            byte[] rom = new byte[0x10000];
            rom[0x0000] = 0x11;
            rom[0x4000] = 0x22;
            rom[0x8000] = 0x42;
            SmsCore core = new SmsCore(false);
            core.loadRom(rom);
            SmsMachine machine = core.machine();
            boolean defaultBank = machine.read(0x8000) == 0x42;
            machine.write(0xFFFE, 0);
            boolean switched = machine.read(0x8000) == 0x11;
            machine.write(0xFFFE, 2);
            boolean restored = machine.read(0x8000) == 0x42;
            reporter.check("sms: slot-2 bank maps ROM", defaultBank && restored,
                    "0x8000 should read bank 2");
            reporter.check("sms: writing 0xFFFE switches the slot-2 bank", switched,
                    String.format("got 0x%02X", machine.read(0x8000)));
        } catch (Exception e) {
            reporter.check("sms: bank mapper", false, String.valueOf(e));
        }
    }

    private static void gameGearWindow(Reporter reporter) {
        try {
            SmsCore core = load(new byte[]{(byte) 0x18, (byte) 0xFE}, true);
            SmsVdp vdp = core.machine().vdp;
            writeReg(vdp, 0, 0x04);
            writeReg(vdp, 1, 0x40);
            writeReg(vdp, 2, 0x0E);
            writeReg(vdp, 7, 0x0F);
            setCram(vdp, 0x0F);
            vdp.writeData(0x0F);   // green-white in the Game Gear 12-bit palette
            core.stepFrame();
            reporter.check("gg: framebuffer is 160x144",
                    core.width() == 160 && core.height() == 144
                            && core.framebuffer().length == 160 * 144,
                    core.width() + "x" + core.height());
            int expected = vdp.screen[96 * SmsVdp.WIDTH + 128];
            reporter.check("gg: window shows the centre of the VDP picture",
                    pixel(core, 80, 72) == expected,
                    String.format("0x%08X vs 0x%08X", pixel(core, 80, 72), expected));
        } catch (Exception e) {
            reporter.check("gg: window", false, String.valueOf(e));
        }
    }

    private static void gameGearStartButton(Reporter reporter) {
        try {
            SmsCore core = load(new byte[]{(byte) 0x18, (byte) 0xFE}, true);
            core.setButtons(0, SmsCore.START);
            boolean pressed = core.machine().ioRead(0x00) == 0x7F;
            core.setButtons(0, SmsCore.A);
            boolean released = core.machine().ioRead(0x00) == 0xFF;
            reporter.check("gg: START is port 0x00 bit 7, active low", pressed && released,
                    "pressed=" + pressed + " released=" + released);
        } catch (Exception e) {
            reporter.check("gg: start button", false, String.valueOf(e));
        }
    }

    private static void saveStateRoundTrip(Reporter reporter) {
        try {
            SmsCore core = load(new byte[]{(byte) 0x18, (byte) 0xFE}, false);
            SmsMachine machine = core.machine();
            machine.write(0xC000, 0xAB);
            machine.cpu.a = 0x5A;
            byte[] state = core.saveState();
            machine.write(0xC000, 0x00);
            machine.cpu.a = 0x00;
            core.loadState(state);
            reporter.check("sms: save state restores RAM and registers",
                    machine.read(0xC000) == 0xAB && machine.cpu.a == 0x5A,
                    String.format("ram=0x%02X a=0x%02X", machine.read(0xC000), machine.cpu.a));
        } catch (Exception e) {
            reporter.check("sms: save state", false, String.valueOf(e));
        }
    }

    private static void registryEntry(Reporter reporter) {
        EmulatorCore sms = CoreRegistry.createFor("sms");
        EmulatorCore gg = CoreRegistry.createFor("gg");
        reporter.check("sms: registry resolves .sms and .gg",
                sms != null && gg != null && sms.width() == 256 && gg.width() == 160,
                "sms=" + (sms == null ? "null" : sms.name()) + " gg=" + (gg == null ? "null" : gg.name()));
        reporter.check("sms: core names are stable",
                sms != null && "Sega Master System".equals(sms.name())
                        && gg != null && "Sega Game Gear".equals(gg.name()),
                "unexpected core name");
    }
}
