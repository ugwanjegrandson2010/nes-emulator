package emu.vb;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.Arrays;

/**
 * Virtual Boy hardware: V810 bus, 64 KiB WRAM, VIP (VRAM, BG maps, registers), cartridge ROM and
 * the pad.
 *
 * <p>V810 address map (after masking the address with 0x07FFFFFF, the way the real chip decodes):
 *
 * <pre>
 *  0x00000000-0x0005FFFF  VIP: 64 KiB left/right framebuffers, 32 KiB character RAM,
 *                               128 KiB DRAM (BG maps, world list, object list),
 *                               registers at 0x0005E000-0x0005FFFF (every 0x200 mirrored)
 *  0x01000000-0x01FFFFFF  VSU (sound CPU registers) - reads 0, writes ignored
 *  0x02000000-0x02FFFFFF  hardware control: keypad and timer (mirrored every 0x100 bytes)
 *  0x05000000-0x05FFFFFF  WRAM, 64 KiB mirrored (address &amp; 0xFFFF)
 *  0x06000000-0x06FFFFFF  cartridge RAM - not emulated, reads 0
 *  0x07000000-0x07FFFFFF  cartridge ROM, mirrored over its power-of-two size
 * </pre>
 *
 * <p>Keypad, as the VIP/CPU sees it (active-high = pressed):
 * <ul>
 *   <li>KLB, 0x02000010: bit0 RIGHT, bit1 LEFT, bit2 DOWN, bit3 UP, bit4 START, bit5 SELECT,
 *       bit6 B, bit7 A.</li>
 *   <li>KHB, 0x02000014: bit0 battery-low (always 0), bit1 always 1, bit2 A, bit3 B,
 *       bit4 R trigger (= host START), bit5 L trigger (= host SELECT).</li>
 * </ul>
 * The real pad is read serially with KCR (0x02000028); this core exposes the latched bytes
 * directly, which is a documented simplification.
 *
 * <p>Not emulated: the IPL/boot ROM (the cartridge is entered directly at 0x07000000), the VSU
 * sound CPU and wave memory, the hardware timer interrupt and keypad interrupt (the timer itself
 * is a simple 16-bit counter), cartridge backup RAM, and the VIP's own pixel processor.
 */
public final class VbMachine implements V810Cpu.Bus {

    public static final int ENTRY = 0x07000000;
    public static final int DRAM_MASK = 0x1FFFF;
    public static final int WORLD_LIST = 0x1D800;
    public static final int OBJECT_LIST = 0x1E000;
    public static final int COLUMN_TABLE_LEFT = 0x1DC00;

    public static final int VRAM_SIZE = 0x20000;
    public static final int CHR_SIZE = 0x8000;
    public static final int WRAM_SIZE = 0x10000;

    /** ~20 MHz V810 over a 50 Hz frame: the instruction budget of one stepFrame(). */
    public static final int CYCLES_PER_FRAME = 400_000;

    // VIP register indices, (address & 0x7E) >> 1 relative to 0x0005E000.
    public static final int VIP_INTPND = 0x00;
    public static final int VIP_INTENB = 0x01;
    public static final int VIP_INTCLR = 0x02;
    public static final int VIP_DPSTTS = 0x10;
    public static final int VIP_DPCTRL = 0x11;
    public static final int VIP_BRTA = 0x12;
    public static final int VIP_BRTB = 0x13;
    public static final int VIP_BRTC = 0x14;
    public static final int VIP_REST = 0x15;
    public static final int VIP_FRMCYC = 0x17;
    public static final int VIP_CTA = 0x18;
    public static final int VIP_XPSTTS = 0x20;
    public static final int VIP_XPCTRL = 0x21;
    public static final int VIP_VER = 0x22;
    public static final int VIP_SPT = 0x24;
    public static final int VIP_GPLT = 0x30;
    public static final int VIP_JPLT = 0x34;
    public static final int VIP_BKCOL = 0x38;

    public static final int INT_SCAN_ERR = 0x0001;
    public static final int INT_LFB_END = 0x0002;
    public static final int INT_RFB_END = 0x0004;
    public static final int INT_GAME_START = 0x0008;
    public static final int INT_FRAME_START = 0x0010;
    public static final int INT_SB_HIT = 0x2000;
    public static final int INT_XP_END = 0x4000;
    public static final int INT_TIME_ERR = 0x8000;

    private final byte[] wram = new byte[WRAM_SIZE];
    private final byte[] dram = new byte[VRAM_SIZE];
    private final byte[] chr = new byte[CHR_SIZE];
    private final byte[] fb = new byte[4 * 0x6000];
    private final int[] vip = new int[0x40];

    private final VbPpu ppu = new VbPpu();
    private final V810Cpu cpu = new V810Cpu(this);

    private byte[] rom = new byte[0x10000];
    private int romMask = 0xFFFF;
    private int buttons;
    private int timerCount;
    private int timerLatch;
    private int timerSubCycle;
    private int kcr;
    private long frameCount;
    private String stuckReason;

    public VbMachine() {
        reset();
    }

    public V810Cpu cpu() {
        return cpu;
    }

    public VbPpu ppu() {
        return ppu;
    }

    public int[] framebuffer() {
        return ppu.framebuffer();
    }

    /**
     * Loads a cartridge image, stripping a 512-byte Virtual Boy cartridge header when one is
     * detected. ROM mirrors over a power-of-two mask of at least 64 KiB, like the real cartridge
     * bus does.
     */
    public void load(byte[] image) throws IOException {
        if (image == null) {
            throw new IOException("no Virtual Boy ROM data");
        }
        int offset = headerOffset(image);
        int length = image.length - offset;
        if (length < 16) {
            throw new IOException("not a Virtual Boy ROM: only " + length + " bytes of code");
        }
        int size = 0x10000;
        while (size < length) {
            size <<= 1;
        }
        rom = new byte[size];
        romMask = size - 1;
        cartridge = true;
        System.arraycopy(image, offset, rom, 0, length);
        reset();
    }

    private boolean cartridge;

    /** True when a cartridge image has been loaded. */
    public boolean hasCartridge() {
        return cartridge;
    }

    /**
     * Safe header detection. A 512-byte block is treated as a cartridge header only when it either
     * starts with the ASCII tag "VUE" or looks like a padded ASCII title followed by the zeroed
     * reserved field at 0x14-0x1B. Raw ROMs start with V810 code, which never satisfies both.
     */
    static int headerOffset(byte[] image) {
        if (image.length < 0x400 + 0x100) {
            return 0;
        }
        int c0 = image[0] & 0xFF;
        int c1 = image[1] & 0xFF;
        int c2 = image[2] & 0xFF;
        if ((c0 == 'V' || c0 == 'v') && (c1 == 'U' || c1 == 'u') && (c2 == 'E' || c2 == 'e')) {
            return 0x400;
        }
        boolean title = true;
        int visible = 0;
        for (int i = 0; i < 20; i++) {
            int c = image[i] & 0xFF;
            if (c == 0) {
                continue;
            }
            if (c < 0x20 || c > 0x7E) {
                title = false;
                break;
            }
            if (c != ' ') {
                visible++;
            }
        }
        if (!title || visible < 8) {
            return 0;
        }
        for (int i = 0x14; i < 0x1C; i++) {
            if (image[i] != 0) {
                return 0;
            }
        }
        return 0x400;
    }

    public void reset() {
        Arrays.fill(wram, (byte) 0);
        Arrays.fill(dram, (byte) 0);
        Arrays.fill(chr, (byte) 0);
        Arrays.fill(fb, (byte) 0);
        Arrays.fill(vip, 0);
        vip[VIP_DPCTRL] = 0x0002;
        vip[VIP_BKCOL] = 0;
        buttons = 0;
        timerCount = 0;
        timerLatch = 0;
        timerSubCycle = 0;
        kcr = 0;
        frameCount = 0;
        stuckReason = null;
        cpu.reset(ENTRY);
        ppu.render(this);
    }

    public long frameCount() {
        return frameCount;
    }

    /** Reason the CPU stopped last frame (bad opcode, divide by zero), or null. */
    public String stuckReason() {
        return stuckReason;
    }

    public void setButtons(int mask) {
        buttons = mask & 0xFF;
    }

    public int buttons() {
        return buttons;
    }

    // ------------------------------------------------------------------ VIP access helpers (PPU)

    int vipRegister(int index) {
        return vip[index & 0x3F];
    }

    boolean displayEnabled() {
        return (vip[VIP_DPCTRL] & 0x0002) != 0;
    }

    int dram16(int byteOffset) {
        int o = byteOffset & DRAM_MASK & ~1;
        return (dram[o] & 0xFF) | ((dram[o + 1] & 0xFF) << 8);
    }

    int dram16s(int byteOffset) {
        return (short) dram16(byteOffset);
    }

    int chr16(int byteOffset) {
        int o = byteOffset & (CHR_SIZE - 1) & ~1;
        return (chr[o] & 0xFF) | ((chr[o + 1] & 0xFF) << 8);
    }

    // ------------------------------------------------------------------ V810 bus

    @Override
    public int read8(int address) {
        int word = read16(address & ~1);
        return (address & 1) == 0 ? word & 0xFF : (word >>> 8) & 0xFF;
    }

    @Override
    public int read16(int address) {
        int a = address & ~1;
        int low = read16Mapped(a);
        int high = read16Mapped(a + 1);      // registers are byte wide: read each half separately
        return (low & 0xFF) | ((high & 0xFF) << 8);
    }

    @Override
    public int read32(int address) {
        int a = address & ~3;
        return (read16(a) & 0xFFFF) | (read16(a + 2) << 16);
    }

    @Override
    public void write8(int address, int value) {
        int a = address & ~1;
        int word = read16(a);
        if ((address & 1) == 0) {
            word = (word & 0xFF00) | (value & 0xFF);
        } else {
            word = (word & 0x00FF) | ((value & 0xFF) << 8);
        }
        write16(a, word);
    }

    @Override
    public void write16(int address, int value) {
        int a = address & ~1;
        writeByteMapped(a, value & 0xFF);
        writeByteMapped(a + 1, (value >>> 8) & 0xFF);
    }

    @Override
    public void write32(int address, int value) {
        int a = address & ~3;
        write16(a, value & 0xFFFF);
        write16(a + 2, (value >>> 16) & 0xFFFF);
    }

    /** Byte read used by read16's halves; returns one byte's worth of the mapped word. */
    private int read16Mapped(int address) {
        int a = address & 0x07FFFFFF;
        switch (a >>> 24) {
            case 0x0:
                return vipRead(a);
            case 0x1:
                return 0;                                  // VSU: silent
            case 0x2:
                return hwReadByte(a & 0xFF);
            case 0x5:
                return wram[a & 0xFFFF] & 0xFF;
            case 0x7:
                return rom[(a - ENTRY) & romMask] & 0xFF;
            default:
                return 0;
        }
    }

    private void writeByteMapped(int address, int value) {
        int a = address & 0x07FFFFFF;
        switch (a >>> 24) {
            case 0x0:
                vipWrite(a, value);
                break;
            case 0x1:
                break;                                     // VSU: writes ignored
            case 0x2:
                hwWriteByte(a & 0xFF, value);
                break;
            case 0x5:
                wram[a & 0xFFFF] = (byte) value;
                break;
            case 0x6:
            case 0x7:
                break;                                     // cartridge RAM not emulated, ROM read-only
            default:
                break;
        }
    }

    // ------------------------------------------------------------------ VIP

    private int vipRead(int address) {
        if (address >= 0x5E000 && address < 0x60000) {
            int value = vipRegisterRead((address & 0x7E) >> 1);
            return (address & 1) == 0 ? value & 0xFF : (value >>> 8) & 0xFF;
        }
        if (address < 0x20000) {
            int bank = address >>> 15;
            int within = address & 0x7FFF;
            int frameBase = bank * 0x6000;
            int chrBase = bank * 0x2000;
            if (within >= 0x6000) {
                return chr[chrBase + (within - 0x6000)] & 0xFF;
            }
            return fb[frameBase + within] & 0xFF;
        }
        if (address < 0x40000) {
            return dram[(address - 0x20000) & DRAM_MASK] & 0xFF;
        }
        if (address >= 0x78000 && address < 0x80000) {
            int bank = (address - 0x78000) >>> 13;
            return chr[bank * 0x2000 + (address & 0x1FFF)] & 0xFF;
        }
        return 0;
    }

    private void vipWrite(int address, int value) {
        if (address >= 0x5E000 && address < 0x60000) {
            int index = (address & 0x7E) >> 1;
            int current = vip[index] & 0xFFFF;       // byte writes update one half of the register
            int merged = (address & 1) == 0
                    ? (current & 0xFF00) | (value & 0xFF)
                    : (current & 0x00FF) | ((value & 0xFF) << 8);
            vipRegisterWrite(index, merged);
            return;
        }
        if (address < 0x20000) {
            int bank = address >>> 15;
            int within = address & 0x7FFF;
            if (within >= 0x6000) {
                chr[bank * 0x2000 + (within - 0x6000)] = (byte) value;
            } else {
                fb[bank * 0x6000 + within] = (byte) value;
            }
            return;
        }
        if (address < 0x40000) {
            dram[(address - 0x20000) & DRAM_MASK] = (byte) value;
            return;
        }
        if (address >= 0x78000 && address < 0x80000) {
            int bank = (address - 0x78000) >>> 13;
            chr[bank * 0x2000 + (address & 0x1FFF)] = (byte) value;
        }
    }

    private int vipRegisterRead(int index) {
        switch (index) {
            case VIP_INTPND:
                return vip[VIP_INTPND] & 0xFFFF;
            case VIP_DPSTTS:
                return (vip[VIP_DPCTRL] & 0x0702) | 0x0040;
            case VIP_CTA:
                return 0xFFFF;
            case VIP_XPSTTS:
                return vip[VIP_XPCTRL] & 0x0002;
            case VIP_VER:
                return 0x0002;
            case VIP_BRTA:
            case VIP_BRTB:
            case VIP_BRTC:
            case VIP_REST:
                return vip[index] & 0xFF;
            default:
                return vip[index & 0x3F] & 0xFFFF;
        }
    }

    private void vipRegisterWrite(int index, int value) {
        switch (index) {
            case VIP_INTPND:
            case VIP_DPSTTS:
            case VIP_CTA:
            case VIP_XPSTTS:
            case VIP_VER:
                break;                                     // read-only
            case VIP_INTENB:
                vip[VIP_INTENB] = value & 0xE01F;
                break;
            case VIP_INTCLR:
                vip[VIP_INTPND] &= ~value;
                break;
            case VIP_DPCTRL:
                vip[VIP_DPCTRL] = value & 0x0703;
                if ((value & 0x0001) != 0) {               // DPRST: clears the display interrupts
                    vip[VIP_INTPND] &= 0xE000;
                }
                break;
            case VIP_BRTA:
            case VIP_BRTB:
            case VIP_BRTC:
            case VIP_REST:
                vip[index] = value & 0xFF;
                break;
            case VIP_FRMCYC:
                vip[VIP_FRMCYC] = value & 0x0F;
                break;
            case VIP_XPCTRL:
                vip[VIP_XPCTRL] = value & 0x1F02;
                if ((value & 0x0001) != 0) {               // XP reset
                    vip[VIP_INTPND] &= 0x1FFF;
                }
                break;
            case VIP_SPT:
            case VIP_SPT + 1:
            case VIP_SPT + 2:
            case VIP_SPT + 3:
                vip[index] = value & 0x03FF;
                break;
            case VIP_GPLT:
            case VIP_GPLT + 1:
            case VIP_GPLT + 2:
            case VIP_GPLT + 3:
            case VIP_JPLT:
            case VIP_JPLT + 1:
            case VIP_JPLT + 2:
            case VIP_JPLT + 3:
                vip[index] = value & 0x00FC;
                break;
            case VIP_BKCOL:
                vip[VIP_BKCOL] = value & 0x0003;
                break;
            default:
                break;
        }
    }

    // ------------------------------------------------------------------ hardware control / pad / timer

    private int hwReadByte(int offset) {
        switch (offset) {
            case 0x10:
                return keypadLow();
            case 0x11:
                return 0;
            case 0x14:
                return keypadHigh();
            case 0x15:
                return 0;
            case 0x18:
                return timerCount & 0xFF;
            case 0x19:
                return (timerCount >>> 8) & 0xFF;
            case 0x1C:
                return timerLatch & 0xFF;
            case 0x1D:
                return (timerLatch >>> 8) & 0xFF;
            case 0x20:
                return 0xE4;                               // TCR: unused bits read 1
            case 0x24:
                return timerLatch & 0xFF;
            case 0x25:
                return (timerLatch >>> 8) & 0xFF;
            case 0x28:
                return (kcr | 0x4C) & 0xFF;                // KCR: unused bits read 1
            default:
                return 0;
        }
    }

    private void hwWriteByte(int offset, int value) {
        switch (offset) {
            case 0x18:
            case 0x1C:
                timerLatch = (timerLatch & 0xFF00) | (value & 0xFF);
                break;
            case 0x19:
            case 0x1D:
                timerLatch = (timerLatch & 0x00FF) | ((value & 0xFF) << 8);
                break;
            case 0x20:
                // TCR: bit 0 timer enable, bit 1 zero-return, bit 2 clear-on-zero, bit 3 repeat.
                // The counter is modelled as a free-running 5 MHz tick source either way.
                break;
            case 0x24:
                timerLatch = (timerLatch & 0xFF00) | (value & 0xFF);
                break;
            case 0x25:
                timerLatch = (timerLatch & 0x00FF) | ((value & 0xFF) << 8);
                break;
            case 0x28:
                kcr = value & 0xB1;
                break;
            default:
                break;
        }
    }

    /** KLB: active-high pad byte the VIP latches (see class docs for the bit order). */
    int keypadLow() {
        int value = 0;
        if ((buttons & VbCore.BUTTON_RIGHT) != 0) {
            value |= 0x01;
        }
        if ((buttons & VbCore.BUTTON_LEFT) != 0) {
            value |= 0x02;
        }
        if ((buttons & VbCore.BUTTON_DOWN) != 0) {
            value |= 0x04;
        }
        if ((buttons & VbCore.BUTTON_UP) != 0) {
            value |= 0x08;
        }
        if ((buttons & VbCore.BUTTON_START) != 0) {
            value |= 0x10;
        }
        if ((buttons & VbCore.BUTTON_SELECT) != 0) {
            value |= 0x20;
        }
        if ((buttons & VbCore.BUTTON_B) != 0) {
            value |= 0x40;
        }
        if ((buttons & VbCore.BUTTON_A) != 0) {
            value |= 0x80;
        }
        return value;
    }

    /** KHB: bit1 reads 1, A/B in bits 2/3, R trigger in bit 4 (START), L trigger in bit 5. */
    int keypadHigh() {
        int value = 0x02;
        if ((buttons & VbCore.BUTTON_A) != 0) {
            value |= 0x04;
        }
        if ((buttons & VbCore.BUTTON_B) != 0) {
            value |= 0x08;
        }
        if ((buttons & VbCore.BUTTON_START) != 0) {
            value |= 0x10;
        }
        if ((buttons & VbCore.BUTTON_SELECT) != 0) {
            value |= 0x20;
        }
        return value;
    }

    // ------------------------------------------------------------------ frame

    /**
     * Runs one frame: up to {@link #CYCLES_PER_FRAME} V810 cycles (or until HALT / a bad opcode),
     * advances the timer, raises the VIP frame-start interrupt and re-renders the framebuffer.
     * The cycle budget guarantees termination on idle loops.
     */
    public void stepFrame() {
        if (stuckReason != null) {
            ppu.render(this);
            return;
        }
        serviceInterrupts();
        int used = 0;
        while (used < CYCLES_PER_FRAME && !cpu.halted()) {
            int cost;
            try {
                cost = cpu.step();
            } catch (IOException e) {
                stuckReason = e.getMessage();
                break;
            }
            used += cost;
            timerSubCycle += cost;
            if (timerSubCycle >= 4) {
                int ticks = timerSubCycle / 4;
                timerSubCycle &= 3;
                timerCount = (timerCount + ticks) & 0xFFFF;
            }
        }
        if (displayEnabled()) {
            vip[VIP_INTPND] |= (frameCount == 0 ? INT_FRAME_START | INT_GAME_START : INT_FRAME_START);
        }
        frameCount++;
        ppu.render(this);
    }

    private void serviceInterrupts() {
        int pending = vip[VIP_INTPND] & vip[VIP_INTENB] & 0x001F;
        if (pending != 0 && cpu.canInterrupt(1)) {
            cpu.interrupt(1);
        }
    }

    // ------------------------------------------------------------------ state (tests, introspection)

    public int vipRegisterValue(int index) {
        return vipRegisterRead(index & 0x3F);
    }

    public void setVipRegister(int index, int value) {
        vipRegisterWrite(index & 0x3F, value);
    }

    // ------------------------------------------------------------------ save state

    public void saveState(DataOutputStream out) throws IOException {
        cpu.saveState(out);
        out.writeInt(buttons);
        out.writeInt(timerCount);
        out.writeInt(timerLatch);
        out.writeInt(timerSubCycle);
        out.writeInt(kcr);
        out.writeLong(frameCount);
        for (int i = 0; i < vip.length; i++) {
            out.writeShort(vip[i] & 0xFFFF);
        }
        out.write(wram);
        out.write(dram);
        out.write(chr);
        out.write(fb);
        out.writeInt(romMask);
    }

    public void loadState(DataInputStream in) throws IOException {
        cpu.loadState(in);
        buttons = in.readInt();
        timerCount = in.readInt();
        timerLatch = in.readInt();
        timerSubCycle = in.readInt();
        kcr = in.readInt();
        frameCount = in.readLong();
        for (int i = 0; i < vip.length; i++) {
            vip[i] = in.readUnsignedShort();
        }
        readFully(in, wram);
        readFully(in, dram);
        readFully(in, chr);
        readFully(in, fb);
        in.readInt();
        stuckReason = null;
        ppu.render(this);
    }

    private static void readFully(DataInputStream in, byte[] target) throws IOException {
        int done = 0;
        while (done < target.length) {
            int n = in.read(target, done, target.length - done);
            if (n < 0) {
                throw new IOException("truncated Virtual Boy save state");
            }
            done += n;
        }
    }
}
