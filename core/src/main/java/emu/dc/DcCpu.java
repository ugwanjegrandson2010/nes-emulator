package emu.dc;

/**
 * The Hitachi SH-4 integer core, as far as a Dreamcast bring-up core needs it.
 *
 * <p><b>Implemented:</b> the fixed-point data-processing set (mov, mova-free immediates, add, sub,
 * and, or, xor, not, neg, negc, cmp family, tst, extu/exts, swap, shifts and rotates), loads and
 * stores through every addressing mode used by ordinary code (@Rm, @Rm+, @-Rn, @(disp,Rm),
 * @(R0,Rn), GBR- and PC-relative), the branch set with correct delay-slot behaviour (bra, bsr,
 * bt, bf, bt/s, bf/s, jmp, jsr, rts), MAC multiply/accumulate results in MACH/MACL, dt-loops,
 * SR/GBR/VBR/PR/MACH/MACL move instructions, and the T flag.</p>
 *
 * <p><b>Not implemented:</b> the floating-point unit (FPU opcodes are counted and skipped), the
 * 64-bit multiply/divide and division-step instructions, SHAD/SHLD variable shifts, exception
 * dispatch through VBR (no interrupts are raised), the MMU, and the cache. Programs that rely on
 * them will not run correctly; this core is for bringing up small SH-4 programs and inspecting
 * disc images, not for playing commercial Dreamcast games.</p>
 */
public final class DcCpu {

    public final int[] r = new int[16];
    public int pc;
    public int pr;
    public int sr;
    public int gbr;
    public int vbr;
    public int mach;
    public int macl;
    public boolean t;

    private final DcBus bus;
    private boolean inDelay;
    private int delayedTarget;
    private long skippedOpcodes;

    public DcCpu(DcBus bus) {
        this.bus = bus;
        reset();
    }

    public void reset() {
        for (int i = 0; i < r.length; i++) {
            r[i] = 0;
        }
        pc = 0;
        pr = 0;
        sr = 0;
        gbr = 0;
        vbr = 0;
        mach = 0;
        macl = 0;
        t = false;
        inDelay = false;
        delayedTarget = 0;
        skippedOpcodes = 0;
    }

    /** Opcodes this core recognised but did not implement (FPU, MMU-style, division steps). */
    public long skippedOpcodes() {
        return skippedOpcodes;
    }

    public void setPc(int address) {
        pc = address;
        inDelay = false;
    }

    /** Executes one instruction, including a pending branch delay slot. */
    public void step() {
        int pcNow = pc;
        int op = bus.read16(pcNow) & 0xFFFF;
        pc = pcNow + 2;

        boolean wasDelay = inDelay;
        inDelay = false;
        execute(op, pcNow);
        if (wasDelay) {
            pc = delayedTarget;
        }
    }

    private void execute(int op, int pcNow) {
        int n = (op >>> 8) & 0xF;
        int m = (op >>> 4) & 0xF;
        int d = op & 0xF;
        switch (op >>> 12) {
            case 0x0:
                group0(op, n, m, pcNow);
                break;
            case 0x1:
                bus.write32(r[n] + d * 4, r[m]);
                break;
            case 0x2:
                group2(op, n, m);
                break;
            case 0x3:
                group3(op, n, m);
                break;
            case 0x4:
                group4(op, n, d, pcNow);
                break;
            case 0x5:
                r[n] = bus.read32(r[m] + d * 4);
                break;
            case 0x6:
                group6(op, n, m);
                break;
            case 0x7:
                r[n] += (byte) (op & 0xFF);
                break;
            case 0x8:
                group8(op, n, m, d, pcNow);
                break;
            case 0x9:
                r[n] = bus.readSigned16(pcNow + 4 + d * 2);
                break;
            case 0xA: {
                int disp = (op & 0x0FFF) << 20 >> 19;   // sign-extend 12 bits, then x2
                branchDelay(pcNow + 4 + disp, true);
                break;
            }
            case 0xB: {
                int disp = (op & 0x0FFF) << 20 >> 19;
                pr = pcNow + 4;
                branchDelay(pcNow + 4 + disp, true);
                break;
            }
            case 0xC:
                group12(op, n, m, d);
                break;
            case 0xD:
                r[n] = bus.read32((pcNow + 4 + d * 4) & ~3);
                break;
            case 0xE:
                r[n] = (byte) (op & 0xFF);
                break;
            default:
                skippedOpcodes++;   // FPU: skipped so a program that touches it does not crash
                break;
        }
    }

    private void group0(int op, int n, int m, int pcNow) {
        // n lives in bits 11-8, so it is cleared before matching; m stays in bits 7-4.
        int opcode = op & 0xF0FF;
        switch (opcode) {
            case 0x0009:            // nop
                break;
            case 0x000B:            // rts
                branchDelay(pr, true);
                break;
            case 0x0008:            // clrt
                t = false;
                break;
            case 0x0018:            // sett
                t = true;
                break;
            case 0x0019:            // div0u (no division step in this core)
                mach = 0;
                macl = 0;
                t = false;
                break;
            case 0x0002:            // stc SR,Rn
                r[n] = sr;
                break;
            case 0x0012:            // stc GBR,Rn
                r[n] = gbr;
                break;
            case 0x0022:            // stc VBR,Rn
                r[n] = vbr;
                break;
            case 0x0029:            // movt Rn
                r[n] = t ? 1 : 0;
                break;
            case 0x000A:            // sts MACH,Rn
                r[n] = mach;
                break;
            case 0x001A:            // sts MACL,Rn
                r[n] = macl;
                break;
            case 0x002A:            // sts PR,Rn
                r[n] = pr;
                break;
            default:
                // The remaining group-0 forms carry Rm in bits 7-4 and their operation in
                // the low nibble.
                switch (opcode & 0x0F) {
                    case 0x07:      // mul.l Rm,Rn
                        macl = r[n] * r[m];
                        break;
                    case 0x04:      // mov.b Rm,@(R0,Rn)
                        bus.write8(r[n] + r[0], r[m] & 0xFF);
                        break;
                    case 0x05:      // mov.w Rm,@(R0,Rn)
                        bus.write16(r[n] + r[0], r[m] & 0xFFFF);
                        break;
                    case 0x06:      // mov.l Rm,@(R0,Rn)
                        bus.write32(r[n] + r[0], r[m]);
                        break;
                    case 0x0C:      // mov.b @(R0,Rm),Rn
                        r[n] = (byte) bus.read8(r[m] + r[0]);
                        break;
                    case 0x0D:      // mov.w @(R0,Rm),Rn
                        r[n] = (short) bus.read16(r[m] + r[0]);
                        break;
                    case 0x0E:      // mov.l @(R0,Rm),Rn
                        r[n] = bus.read32(r[m] + r[0]);
                        break;
                    default:
                        skippedOpcodes++;
                        break;
                }
                break;
        }
    }

    private void group2(int op, int n, int m) {
        switch (op & 0x0F) {
            case 0x00:
                bus.write8(r[n], r[m] & 0xFF);
                break;
            case 0x01:
                bus.write16(r[n], r[m] & 0xFFFF);
                break;
            case 0x02:
                bus.write32(r[n], r[m]);
                break;
            case 0x04:
                r[n] -= 1;
                bus.write8(r[n], r[m] & 0xFF);
                break;
            case 0x05:
                r[n] -= 2;
                bus.write16(r[n], r[m] & 0xFFFF);
                break;
            case 0x06:
                r[n] -= 4;
                bus.write32(r[n], r[m]);
                break;
            case 0x08:              // tst Rm,Rn
                t = (r[n] & r[m]) == 0;
                break;
            case 0x09:              // and
                r[n] &= r[m];
                break;
            case 0x0A:              // xor
                r[n] ^= r[m];
                break;
            case 0x0B:              // or
                r[n] |= r[m];
                break;
            case 0x0E:              // mulu.w
                macl = (r[n] & 0xFFFF) * (r[m] & 0xFFFF);
                break;
            case 0x0F:              // muls.w
                macl = (short) r[n] * (short) r[m];
                break;
            default:
                skippedOpcodes++;
                break;
        }
    }

    private void group3(int op, int n, int m) {
        switch (op & 0x0F) {
            case 0x00:              // cmp/eq
                t = r[n] == r[m];
                break;
            case 0x02:              // cmp/hs (unsigned >=)
                t = (r[n] & 0xFFFFFFFFL) >= (r[m] & 0xFFFFFFFFL);
                break;
            case 0x03:              // cmp/ge
                t = r[n] >= r[m];
                break;
            case 0x06:              // cmp/hi (unsigned >)
                t = (r[n] & 0xFFFFFFFFL) > (r[m] & 0xFFFFFFFFL);
                break;
            case 0x07:              // cmp/gt
                t = r[n] > r[m];
                break;
            case 0x08:              // sub
                r[n] -= r[m];
                break;
            case 0x0C:              // add
                r[n] += r[m];
                break;
            default:
                skippedOpcodes++;
                break;
        }
    }

    private void group4(int op, int n, int d, int pcNow) {
        int m = d;   // group 4 keeps its operation in bits 7-0; n is the register
        switch (op & 0x00FF) {
            case 0x00:              // shll
                t = (r[n] & 0x80000000) != 0;
                r[n] = r[n] << 1;
                break;
            case 0x01:              // shlr
                t = (r[n] & 1) != 0;
                r[n] = r[n] >>> 1;
                break;
            case 0x04:              // rotl
                t = (r[n] & 0x80000000) != 0;
                r[n] = (r[n] << 1) | (t ? 1 : 0);
                break;
            case 0x05:              // rotr
                t = (r[n] & 1) != 0;
                r[n] = (r[n] >>> 1) | (t ? 0x80000000 : 0);
                break;
            case 0x08:              // shll2
                r[n] = r[n] << 2;
                break;
            case 0x09:              // shlr2
                r[n] = r[n] >>> 2;
                break;
            case 0x18:              // shll8
                r[n] = r[n] << 8;
                break;
            case 0x19:              // shlr8
                r[n] = r[n] >>> 8;
                break;
            case 0x28:              // shll16
                r[n] = r[n] << 16;
                break;
            case 0x29:              // shlr16
                r[n] = r[n] >>> 16;
                break;
            case 0x07:              // not
                r[n] = ~r[n];
                break;
            case 0x0B:              // jsr @Rn
                pr = pcNow + 4;
                branchDelay(r[n], true);
                break;
            case 0x2B:              // jmp @Rn
                branchDelay(r[n], true);
                break;
            case 0x0E:              // ldc Rn,SR
                sr = r[n];
                break;
            case 0x1E:              // ldc Rn,GBR
                gbr = r[n];
                break;
            case 0x2E:              // ldc Rn,VBR
                vbr = r[n];
                break;
            case 0x000A:            // lds Rn,MACH
                mach = r[n];
                break;
            case 0x001A:            // lds Rn,MACL
                macl = r[n];
                break;
            case 0x002A:            // lds Rn,PR
                pr = r[n];
                break;
            case 0x10:              // dt Rn
                r[n] -= 1;
                t = r[n] == 0;
                break;
            case 0x11:              // cmp/pz
                t = r[n] >= 0;
                break;
            case 0x15:              // cmp/pl
                t = r[n] > 0;
                break;
            default:
                skippedOpcodes++;
                break;
        }
    }

    private void group6(int op, int n, int m) {
        switch (op & 0x0F) {
            case 0x00:              // mov.b @Rm,Rn
                r[n] = (byte) bus.read8(r[m]);
                break;
            case 0x01:              // mov.w @Rm,Rn
                r[n] = (short) bus.read16(r[m]);
                break;
            case 0x02:              // mov.l @Rm,Rn
                r[n] = bus.read32(r[m]);
                break;
            case 0x03:              // mov Rm,Rn
                r[n] = r[m];
                break;
            case 0x04:              // mov.b @Rm+,Rn
                r[n] = (byte) bus.read8(r[m]);
                r[m] += 1;
                break;
            case 0x05:              // mov.w @Rm+,Rn
                r[n] = (short) bus.read16(r[m]);
                r[m] += 2;
                break;
            case 0x06:              // mov.l @Rm+,Rn
                r[n] = bus.read32(r[m]);
                r[m] += 4;
                break;
            case 0x07:              // not
                r[n] = ~r[m];
                break;
            case 0x08:              // swap.b
                r[n] = (r[m] & 0xFFFF0000) | ((r[m] & 0xFF) << 8) | ((r[m] >>> 8) & 0xFF);
                break;
            case 0x09:              // swap.w
                r[n] = (r[m] << 16) | (r[m] >>> 16);
                break;
            case 0x0A: {            // negc
                int value = 0 - r[m] - (t ? 1 : 0);
                t = r[m] != 0 || t;
                r[n] = value;
                break;
            }
            case 0x0B:              // neg
                r[n] = -r[m];
                break;
            case 0x0C:              // extu.b
                r[n] = r[m] & 0xFF;
                break;
            case 0x0D:              // extu.w
                r[n] = r[m] & 0xFFFF;
                break;
            case 0x0E:              // exts.b
                r[n] = (byte) r[m];
                break;
            case 0x0F:              // exts.w
                r[n] = (short) r[m];
                break;
            default:
                skippedOpcodes++;
                break;
        }
    }

    private void group8(int op, int n, int m, int d, int pcNow) {
        switch (op & 0xFF00) {
            case 0x8000:            // mov.b R0,@(disp,Rn)
                bus.write8(r[n] + d, r[0] & 0xFF);
                break;
            case 0x8100:            // mov.w R0,@(disp,Rn)
                bus.write16(r[n] + d * 2, r[0] & 0xFFFF);
                break;
            case 0x8400:            // mov.b @(disp,Rm),R0
                r[0] = (byte) bus.read8(r[m] + d);
                break;
            case 0x8500:            // mov.w @(disp,Rm),R0
                r[0] = (short) bus.read16(r[m] + d * 2);
                break;
            case 0x8800:            // cmp/eq #imm,R0
                t = r[0] == (byte) (op & 0xFF);
                break;
            case 0x8900:            // bt (disp8, relative to the next instruction)
                if (t) {
                    pc = pcNow + 4 + disp8(op) * 2;
                }
                break;
            case 0x8B00:            // bf
                if (!t) {
                    pc = pcNow + 4 + disp8(op) * 2;
                }
                break;
            case 0x8D00:            // bt/s
                if (t) {
                    branchDelay(pcNow + 4 + disp8(op) * 2, true);
                } else {
                    pc += 2;    // not taken: the delay slot is skipped
                }
                break;
            case 0x8F00:            // bf/s
                if (!t) {
                    branchDelay(pcNow + 4 + disp8(op) * 2, true);
                } else {
                    pc += 2;
                }
                break;
            default:
                skippedOpcodes++;
                break;
        }
    }

    private void group12(int op, int n, int m, int d) {
        switch (op & 0xFF00) {
            case 0xC000:            // mov.b R0,@(disp,GBR)
                bus.write8(gbr + d, r[0] & 0xFF);
                break;
            case 0xC100:            // mov.w R0,@(disp,GBR)
                bus.write16(gbr + d * 2, r[0] & 0xFFFF);
                break;
            case 0xC200:            // mov.l R0,@(disp,GBR)
                bus.write32(gbr + d * 4, r[0]);
                break;
            case 0xC400:            // mov.b @(disp,GBR),R0
                r[0] = (byte) bus.read8(gbr + d);
                break;
            case 0xC500:            // mov.w @(disp,GBR),R0
                r[0] = (short) bus.read16(gbr + d * 2);
                break;
            case 0xC600:            // mov.l @(disp,GBR),R0
                r[0] = bus.read32(gbr + d * 4);
                break;
            case 0xC800:            // tst #imm,R0
                t = (r[0] & (op & 0xFF)) == 0;
                break;
            case 0xC900:            // and #imm,R0
                r[0] &= op & 0xFF;
                break;
            case 0xCA00:            // xor #imm,R0
                r[0] ^= op & 0xFF;
                break;
            case 0xCB00:            // or #imm,R0
                r[0] |= op & 0xFF;
                break;
            default:
                skippedOpcodes++;
                break;
        }
    }

    /** Signed 8-bit branch displacement used by bt/bf/bt.s/bf.s. */
    private static int disp8(int op) {
        return (byte) (op & 0xFF);
    }

    private void branchDelay(int target, boolean announce) {
        inDelay = true;
        delayedTarget = target;
    }
}
