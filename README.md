# MilliEmu — a multi-system emulator for Android

MilliEmu is an Android emulator **hub** with thirteen emulation cores and one PC-game runtime,
all written in plain Java with no third-party code. NES, Game Boy and the Sega 8-bit machines have
the broadest test coverage; treat GBA, Nintendo DS, SNES, Virtual Boy, Pokémon Mini, GameMaker,
Atari 2600 and Dreamcast as experimental. The Dreamcast core boots the disc's own `1ST_READ.BIN`; compressed disc images it
cannot read are handed to an installed Flycast app instead. MilliEmu does not embed Flycast.

| Core or handoff | Systems | Files |
| --- | --- | --- |
| `nes` | NES / Famicom | `.nes` |
| `gb` | Game Boy / Game Boy Color | `.gb`, `.gbc` |
| `gba` | Game Boy Advance | `.gba` |
| `nds` | Nintendo DS (2D; homebrew and encrypted retail images) | `.nds`, `.ds` |
| `sfc` | Super Nintendo | `.sfc`, `.smc` |
| `vb` | Virtual Boy (mono V810 core) | `.vb`, `.vboy` |
| `pm` | Pokémon Mini | `.min` |
| `gm` | GameMaker: Studio 1.x PC games (2D, partial VM) | `data.win` |
| `sms` | Sega Master System | `.sms` |
| `gg` | Sega Game Gear | `.gg` |
| `sg` | Sega SG-1000 | `.sg` |
| `a26` | Atari 2600 | `.a26` |
| `dc` | Dreamcast (SH-4 + GD-ROM bring-up; see limitations) | `.gdi` |
| `DreamcastHandoff` (external) | Compressed Dreamcast images through Flycast | `.chd`, `.cdi`, `.zip`, `.7z` |

![Nova the Squirrel running](artifacts/nova-f1200.png)
![dmg-acid2 running on the Game Boy core](artifacts/gb-acid2.png)

## Install it without building anything

Download the signed APK from the [Releases page](https://github.com/ugwanjegrandson2010/nes-emulator/releases/latest) —
`MilliEmu-2.1.apk`, ~300 KB, Android 5.0+ — copy it to your phone, tap it, allow
"install unknown apps" for your file manager, and open it. No JDK, SDK, Gradle or Android Studio
required.

**Warning:** The `2.1` APK uses a public signing key committed in `keystore/`. A matching
signature does not prove an APK came from this project. Use the linked release page, not a
third-party mirror.

**Encrypted DS ROMs** open directly: the published KEY1 key table is built in, so no BIOS is
needed. Importing an exactly 16 KiB ARM7 BIOS (`bios7.bin`) with **Import DS ARM7 BIOS…** is
optional and is tried first when present. The ROM is decrypted in memory; nothing is written back
to your file, and no BIOS or commercial ROM is bundled.

---

## First, the honest part: there is no "indie game emulator"

"Indie game" is not a platform. An indie game is an ordinary program compiled for a specific
machine (Windows, Linux, a console, or Android itself). Nothing can emulate "every indie game"
the way a single program cannot run every Windows `.exe` on a phone — the binaries, APIs and
hardware targets are all different.

What *does* exist, and what RetroArch, Lemuroid and Pizza Boy are built on, is exactly this
project's shape: **one hub + one core per platform**. Games distributed as console ROMs (the
overwhelming majority of classic-style indie/homebrew titles) run through the core for that
console. This repo has thirteen built-in cores. Compressed Dreamcast images use an explicit external handoff
because embedding Flycast would add a GPL-2.0 native C++ engine and an NDK build to a
dependency-free Java app; `.gdi` dumps run in this project's own SH-4 core.

## What is implemented

### NES / Famicom core

| Area | Status |
| --- | --- |
| 6502 CPU (official + undocumented opcodes) | Complete, cycle counted |
| NES 2A03 quirk (no decimal arithmetic) | Implemented |
| PPU (background, sprites, scrolling, NMI, sprite-0 hit, overflow) | Complete (scanline granularity) |
| APU (2× pulse, triangle, noise, envelopes, sweeps, frame counter) | Complete except DMC |
| iNES + NES 2.0 header parsing | Complete |
| Mappers | 0 (NROM), 1 (MMC1), 2 (UxROM), 3 (CNROM), 4 (MMC3+IRQ), 7 (AxROM) |
| Save states | Full machine state, single slot per game |

### Game Boy and Game Boy Color core

| Area | Status |
| --- | --- |
| Sharp LR35902 CPU (all opcodes + CB prefix) | Complete, hardware cycle counts, EI delay, HALT bug |
| PPU (background, window, 8×8 and 8×16 sprites, 10-per-line, DMG priority) | Complete, line renderer |
| CGB PPU (banked VRAM, BG attributes, 8 BG and 8 OBJ palettes, RGB555 output) | Implemented |
| CGB memory (WRAM banks, VRAM banks, double-speed KEY1, GDMA and HBlank DMA) | Implemented with approximate timing |
| APU (2× pulse incl. sweep, wave, noise, envelopes, frame sequencer) | Complete |
| Timer, DIV, joypad, serial, VBlank/STAT/LYC interrupts | Complete |
| Cartridges | ROM-only, MBC1, MBC2, MBC3, MBC5 |
| Save states | Full machine state, single slot per game; DMG v1 and CGB v2 |

Native CGB mode is selected from the cartridge header. CGB-only games run in color mode; dual-mode
games also run in color mode by default. A v1 DMG state switches a dual-mode game back to DMG mode,
while a v2 state restores native color mode. Tools can request DMG mode with `new GbCore(true)`.

### Nintendo DS core

| Area | Status |
| --- | --- |
| ARM9 (ARMv5TE) + ARM7 (ARMv4T) instruction sets, ARM *and* Thumb, all condition codes, banked registers, exception entry/return | Complete |
| Memory map: 4 MiB main RAM, shared/ARM7 WRAM, ITCM/DTCM, BIOS stubs, VRAM windows, palette, OAM | Complete |
| Interrupts: IE/IME/IF, IRQ dispatch through the BIOS vector to the user handler at `0x03FFFFFC` | Complete |
| IPC: sync register and both 16-word FIFOs (with the empty/full status bits homebrew polls) | Complete |
| DMA (all 4 channels per core, immediate and VBlank start), timers (4 per core) | Complete |
| Keypad input | Complete |
| 2D engines (main + sub): text backgrounds 16/256 colour, affine backgrounds, OAM sprites (4/8bpp, flips, priority), 15-bit bitmap mode 5 | Complete |
| 3D geometry engine: command FIFO, four matrix stacks, 16/10-bit and differential vertices, triangle/quad lists and strips, vertex colours, polygon attributes, viewport, depth-tested rasteriser, buffer swap, BG0 compositing, all texture formats, lighting, fog, near-plane clipping, translucent sorting, toon/highlight shading, per-polygon edge marking and edge-only anti-aliasing | Partial — clear-colour/clear-depth strips remain (see limitations) |
| Sound: 16 channels (PCM8, PCM16, IMA-ADPCM, PSG square and noise), volume/divider, panning, master volume, 32.768 kHz mono mixer | Complete for playback (capture and microphone are not modelled) |
| BIOS calls used by homebrew: Div, CpuSet/CpuFastSet, BitUnPack, LZ77, Run-Length, Halt/VBlankIntrWait | Complete |
| Save states | Single slot per game; not all hardware state is saved (3D and sound state are not) |
| KEY1 secure-area decryption | Built in (published key table); a supplied ARM7 BIOS is used when present |
| ARM7 firmware images | **Not implemented** (see limitations) |

Retail DS images keep the first 2 KiB of ARM9 code — the secure area at ROM offset `0x4000` —
encrypted with KEY1. The core decrypts that area in memory with the published 1042-word key table
(`NdsKeyTables`), so **an encrypted retail image opens with no BIOS at all**. Importing an exactly
16 KiB `bios7.bin` from the hub is still supported and is tried first; if it does not decode the
area, the built-in table is used and a genuinely bad dump is rejected instead of booting garbage.
The KEY1 key schedule and block transform are checked against GBATEK's algorithm and melonDS's
`Key1_Decrypt`; the suite carries a known-answer vector that decrypts to `encryObj`, `MOV r0,#42`,
`B .`, plus a retail-shaped image that must decrypt with no BIOS argument. Decrypted, trimmed and
homebrew images load unchanged.

### Dreamcast core

| Area | Status |
| --- | --- |
| SH-4 integer CPU: data processing, all addressing modes, branches with correct delay slots, MAC multiply, T flag | Implemented |
| 16 MiB main RAM with the SH-4 P1/P2/P3 segment mirrors | Implemented |
| GD-ROM: GDI manifests (2048- and 2352-byte tracks, Mode 1 and Mode 2 Form 1 payloads) and raw ISO data tracks | Implemented |
| ISO9660 reader; self-boot path that loads `1ST_READ.BIN` at `0x8C010000` | Implemented |
| Video: linear RGB565 framebuffer in VRAM, output at 640x480 (4:3) | Implemented |
| Save states | CPU registers and picture; main RAM is not saved |
| PowerVR2, AICA audio, GD-ROM command interface/BIOS, interrupts, MMU, FPU | **Not implemented** (see limitations) |

This is a bring-up core, in the same spirit as the Virtual Boy and Pokémon Mini cores: it runs real
SH-4 code and reads real disc images in-process, verified with hand-assembled programs and
synthetic ISO/GDI fixtures. It is not a path to playing commercial GD-ROM games — those need the
PowerVR2 display list processor, AICA, and the BIOS, which are not emulated. Compressed images
(`.chd`, `.cdi`, `.zip`, `.7z`) still go to the Flycast handoff.

### Game Boy Advance core

| Area | Status |
| --- | --- |
| ARM7TDMI (shared with the DS core): ARM *and* Thumb, all condition codes, RRX/ROR #0, PC quirks | Complete |
| BIOS-free boot state (stacks, System/IRQ/Supervisor modes at `0x08000000`) | Complete |
| PPU: modes 0-5 (text, affine, bitmap with 15-bit direct colour), 4 backgrounds, 128 sprites, mosaic, windows/alpha ignored | Complete |
| DMA: all four channels, immediate and HBlank/VBlank start, ROM → VRAM copies | Complete |
| Timers, keypad IRQ, VBlank/HBlank/VCount IRQs, IME/IE/IF | Complete |
| BIOS calls: Div, DivArm, Sqrt, ArcTan/ArcTan2, CpuSet, CpuFastSet, BgAffineSet, ObjAffineSet, BitUnPack, LZ77, Run-Length, Halt, IntrWait | Complete |
| Save states | Single slot per game; not all hardware state is saved |
| Sound (4 PSG channels + DMA sound) | **Silent** (see limitations) |

The ARM core itself is exercised by `jsmolka/gba-tests`: `arm.gba` runs through the conditions,
branch, flag, shift and data-processing suites (200+ numbered checks) and draws its results
through the GBA PPU; `shades.gba` renders its gradient through bitmap mode 3.

### Sega Master System, Game Gear and SG-1000 core

| Area | Status |
| --- | --- |
| Z80 CPU (all base, CB, ED and DD/FD opcodes, interrupts, EI delay, HALT) | Complete |
| Master System mode-4 VDP: text backgrounds, 8x8/8x16 sprites, zoom, flips, priority, h-scroll/v-scroll, line and frame interrupts | Complete (192-line display) |
| Game Gear: 160x144 window, 12-bit palette, START on port 0x00 | Complete |
| SN76489 PSG: three tone channels and noise, volume attenuation, 44.1 kHz mixing | Complete |
| Sega bank mapper (0xFFFC-0xFFFF), 8 KiB work RAM, cartridge RAM | Complete |
| SG-1000: TMS9918A Graphics I/II, Multicolor and Text modes, 32 sprites, 4-per-line limit | Complete |
| Save states | CPU, RAM, VRAM, CRAM, registers and mapper |
| FM sound (YM2413), legacy TMS9918 modes on the Master System, 224-line mode, Game Gear scroll lock | **Not implemented** (see limitations) |

The three machines share one Z80 (`emu/z80/Z80.java`) and one PSG, so the CPU and sound paths are
identical across them. The Master System VDP advances line by line, so mid-frame scroll splits and
line interrupts behave like the hardware; the SG-1000 renders the complete TMS9918 frame.

### Atari 2600 core

| Area | Status |
| --- | --- |
| 6507 CPU (the tested 6502 core with a 13-bit address bus) | Complete |
| TIA: playfield (PF0-PF2, reflections, score mode, priority), two players, two missiles, ball, NUSIZ copies and widths, REFP, HMOVE, collisions | Implemented, colour-clock stepped |
| TIA video timing: VSYNC frame boundaries, VBLANK, WSYNC stalling, RSYNC | Implemented |
| TIA audio: two channels, AUDC/AUDF/AUDV, tone and noise modes at 31.44 kHz | Implemented |
| RIOT timer and joystick/fire ports | Complete |
| Cartridges | 2 KiB and 4 KiB images; larger bank-switched images are rejected |
| Save states | CPU, RAM, TIA registers and framebuffer |

### Super Nintendo core

| Area | Status |
| --- | --- |
| 65C816 interpreter: full opcode map, 8/16-bit accumulator and index modes, decimal mode, block moves | Complete |
| LoROM + HiROM mapping, 128 KiB WRAM, SRAM, header detection | Complete |
| PPU: background modes 0-7 (2/4/8 bpp, per-tile priority, flips, 32x32-64x64 maps), 128 sprites, 15-bit colour, brightness/fade, Mode 7 affine | Complete |
| DMA: all 8 channels and the 8 HDMA channels (table-driven per-scanline register writes) | Complete |
| NMI/VBlank, VCount IRQ, joypad auto-read, timers | Complete |
| Save states | Single slot per game; not all hardware state is saved |
| S-SMP audio CPU, windows, colour maths, interlace | **Not implemented** (see limitations) |

The core is verified with a hand-written test ROM built into a script (`tools/make-snes-test.py` is
not shipped; the ROM is generated in a few lines of Python) that sets a palette, uploads two tiles,
fills a map and enables BG1 — the core renders exactly the expected 50 % white stripe pattern,
which proves the CPU → VRAM → PPU → framebuffer path. Public PeterLemon demos boot and run too,
though their text screens are not pixel-exact.

### Virtual Boy core

| Area | Status |
| --- | --- |
| V810 CPU: 16- and 32-bit formats, condition flags, 9-bit and 26-bit branches, JAL/JR, load/store, MUL/DIV, HALT | Complete for the documented integer subset |
| VIP renderer: BG maps, 8x8 characters with interleaved 2-bit pixels, GPLT palettes, world list, SPT object lists, JX/JY/JP/JPLT, LON | Complete (mono output) |
| Memory: 64 KiB WRAM, 128 KiB DRAM, 32 KiB character RAM, mirrored VIP registers, keypad, 16-bit timer | Complete |
| Save states: CPU, WRAM, DRAM, character RAM, VIP registers and framebuffer | Complete |
| VSU sound CPU, floating point, TRAP/exception dispatch, bit-string instructions, IPL boot ROM, affine worlds, right-eye parallax, brightness registers | **Not implemented** (see limitations) |

Verified with hand-assembled V810 programs — every test instruction is written halfword by halfword
from the manual's `opcode[15:10] reg2[9:5] reg1[4:0]` encoding — and with VRAM scenes built by hand
in the documented BG map, character, palette, world-list and object-list layouts. The checks assert
CPU results and flags, memory mapping and exact rendered pixels. No commercial Virtual Boy ROM is
bundled or tested; execution starts at the cartridge entry point because the IPL ROM is not
emulated.

### Pokémon Mini core

| Area | Status |
| --- | --- |
| S1C88 CPU: 8/16-bit arithmetic, flags, branches, calls, stack, indexed and `[N+#nn]` addressing, MUL/DIV, CRASH and undefined-opcode traps | Complete for the documented subset |
| LCD: 96x64 one-bit display RAM, invert-all, display enable, four-shade mono output | Complete |
| Memory: 4 KiB internal RAM, 8 KiB LCD RAM, 2 MiB cartridge bank window, keypad (A/B/C/Power/D-pad) | Complete |
| Save states: CPU, RAM, LCD RAM and framebuffer | Complete |
| Audio (piezo speaker and sample playback), cartridge EEPROM, IR, real-time clock, interrupt sources beyond the frame tick | **Not implemented** (see limitations) |

Verified with hand-assembled S1C88 programs and synthetic `.min` images built inside the test. A
`.min` image with its 0x100-byte header boots the built-in stub BIOS; a headerless image is padded
the same way. No commercial Pokémon Mini ROM is bundled or tested.

### GameMaker 1.x core

GameMaker games are not console ROMs. A GameMaker: Studio 1.x game ships as a `data.win` file that
contains its GML bytecode, rooms, objects, sprites, texture pages and audio. The `gm` core reads
that container directly and interprets the bytecode on a small GML VM; no Windows runner, native
library or Wine is involved.

| Area | Status |
| --- | --- |
| `FORM`/`GEN8` container, string table, absolute pointer lists | Complete for bytecode 15 and 16 (GameMaker: Studio 1.4) |
| GML VM: stack ops, arithmetic, comparisons/branches, locals, globals, instance and builtin variables | Complete |
| Instances, rooms, Create/Step/Alarm/Draw/Room-start events, instance creation and destruction | Complete |
| Script functions and a curated set of builtin functions (draw, maths, strings, input, rooms, instances) | Implemented subset |
| Sprites, backgrounds, tiles, texture page items and PNG texture pages, scaled/rotated/alpha blitted | Complete |
| Rooms with views, background colour, depths and draw order | Complete |
| Save states (room, instances, variables, RNG) | Complete |
| Surfaces, shaders, fonts/`draw_text`, audio, timelines, particles, physics, collisions, Data Structures, file I/O | **Not implemented** (see limitations) |

The parser is validated against a hand-built `data.win` fixture in the test suite: absolute
pointers, chunk lengths, bytecode blobs, reference chains and texture blobs are all real, and the
fixture's GML exercises variables, a script call, a comparison branch, room boot and `draw_self`.
The test asserts the resulting pixels, not just the parse.

### Built-in cores that could be added next

The hub only needs one new `EmulatorCore` per system; nothing in the UI changes. In rough order of
effort versus payoff for a Java, dependency-free codebase:

| System | What it needs |
| --- | --- |
| Sega Genesis / Mega Drive | 68000 + Z80 + VDP; the 68000 is the big piece |
| PC Engine / TurboGrafx-16 | 65C02 (already have 6502) + HuC6270 VDP |
| Neo Geo Pocket (Colour) | TLCS-900H + K2GE |
| WonderSwan | V30MZ (8086-like) + custom LCD |
| Atari 7800 | MARIA display lists; the 6502 and TIA audio already exist here |
| Dreamcast (fully playable) | PowerVR2 display lists and rasteriser, AICA, BIOS and GD-ROM protocol — the built-in core stops short of these |
| Commodore 64 | 6510 + VIC-II + SID (audio is the hard part) |
| PlayStation | MIPS R3000 + GTE + CD-ROM; a different order of magnitude, not planned |
| Nintendo 64 | MIPS R4300i + RSP/RDP microcode; the largest project on this list |

Native Game Boy Color support is already built into `gb`. Dreamcast is not a built-in core: see
[Dreamcast external handoff](#dreamcast-external-handoff) for the integration boundary.

All thirteen cores and the GameMaker runtime are plain Java 8 with zero dependencies, so the
exact sources compile for Android and for the JVM test harness.

## Prerequisites

- **JDK 17** (the build and the cores target Java 8 bytecode; the JDK itself must be 17+).
- **Android SDK**: `platforms;android-34`, `build-tools;34.0.0`, `platform-tools`.
  Point to it with `ANDROID_HOME` or a `local.properties` containing `sdk.dir=/path/to/sdk`,
  then accept licenses:
  ```bash
  yes | $ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager --licenses
  sdkmanager "platforms;android-34" "build-tools;34.0.0" "platform-tools"
  ```
- **Gradle 8.7** — or just use the included wrapper (`./gradlew`), which downloads it.
- MilliEmu itself needs no NDK, native code, third-party libraries, or network permissions.
- **Optional:** install the Flycast app (`com.flycast.emulator`) to use the Dreamcast handoff. No
  Flycast source, APK, BIOS, firmware, or commercial game is bundled.

## Build and install

```bash
export JAVA_HOME=/path/to/jdk-17
export ANDROID_HOME=/path/to/android-sdk
./gradlew assembleDebug          # -> app/build/outputs/apk/debug/app-debug.apk
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

A **signed, installable** release build (what the Releases page ships):

```bash
./gradlew assembleRelease        # -> app/build/outputs/apk/release/app-release.apk
```

Signing is configured from `keystore.properties` (committed on purpose, see the comment inside).
If that file is absent the release APK is built unsigned, which Android will not install — use
the debug build in that case.

On the device:

1. Select **Open ROM…** and pick a `.nes`, `.gb`, `.gbc`, `.gba`, `.nds`, `.sfc`, `.smc`, `.vb`,
   `.min`, `.sms`, `.gg`, `.sg`, `.a26` or `.gdi` file, or a GameMaker `data.win` file.
   MilliEmu chooses the core from the file extension. The gamepad appears over the video, and
   `Save` / `Load` write a state file next to the app's private data.
2. Encrypted retail `.nds` images now open directly — no BIOS needed. **Import DS ARM7 BIOS…** is
   optional: a real 16 KiB `bios7.bin` is tried first when one is installed, and is only ever used
   for KEY1 decryption. Nothing is written back to the ROM.
3. A Dreamcast `.gdi` disc opens in the built-in core; keep its track files next to the manifest.
   For `.chd`, `.cdi`, `.zip`, or `.7z`, select **Open Dreamcast disc…** and MilliEmu forwards the
   document URI to an installed Flycast app instead. A `.cue` needs its companion tracks, so open
   that folder directly in Flycast.

## Run the verification suite

Run these commands from the repository root with JDK 17 on your `PATH`. The tests don't need
an Android SDK, network access, or a test framework:

```bash
mkdir -p build/classes build/test-classes
javac --release 8 -encoding UTF-8 -d build/classes \
  $(find core/src/main/java -name '*.java')
javac --release 8 -encoding UTF-8 -cp build/classes -d build/test-classes \
  $(find core/src/test/java -name '*.java')
java -cp build/classes:build/test-classes emu.test.TestRunner
```

A successful run reports `0 failed`. The suite covers these systems:

**NES**

- **Klaus Dormann's 6502 functional test** — every official opcode, all addressing modes,
  all flags including decimal mode, run to its success trap.
- **nestest.nes + its reference log** — 8991 instructions compared one by one, including
  undocumented opcodes and exact cycle counts.
- **blargg's instr_test-v5** — all 16 sub-tests, end to end through CPU + PPU + cartridge.
- **PPU rendering**, **mappers**, **APU** and a byte-identical **save-state** round trip.

**Game Boy**

- **cpu_instrs** — all 11 sub-tests, each verified by comparing the rendered result screen to a
  verified reference frame (they all print `Passed`).
- **instr_timing** — instruction cycle counts, verified the same way.
- **halt_bug** — the HALT bug (pending interrupt with `IME=0` repeats the next byte).
- **dmg-acid2** — Matt Currie's PPU conformance test, compared pixel-for-pixel against the
  official reference image: **23040/23040 pixels identical**.
- **MBC1 banking**, **APU output**, and a byte-identical **save-state** round trip.
- **LCD off/on** — the frame loop returns while the screen is off and resumes VBlank interrupts
  when the screen turns back on.
- **cgb-acid2** — Matt Currie's CGB conformance test, compared pixel-for-pixel against the
  upstream reference image.
- **CGB banked state, double speed, and video DMA** — WRAM/VRAM banks, palettes, KEY1 timing,
  GDMA, HBlank DMA, cancellation, and state restoration.
- **Dual-mode save migration** — a v1 DMG state resumes in DMG mode without losing data, a v2
  state resumes in CGB mode, truncated states leave the running state intact, and CGB-only
  cartridges reject DMG states.

**Nintendo DS and shared ARM CPU**

There is no public conformance suite for the DS in the shape of `nestest`, so the DS checks run
hand-assembled ARM and Thumb programs through the real decoder and assert their results, then boot
complete DS ROM images (header, ARM9 and ARM7 programs, built inside the test) through the actual
cartridge loader, memory map and both picture engines:

- **ARM decoding**: data processing, all shifts, every flag (carry, zero, signed overflow),
  conditional execution, MUL/MLA/UMULL, word/byte/halfword loads and stores with writeback,
  LDM/STM, block-transfer writeback, MRS/MSR, BX, SWI dispatch, IRQ entry *and* exception return.
- **Thumb decoding**: MOV/CMP/ADD/SUB immediate, LSL, conditional branches, BL, BX LR, and
  stack-relative word transfers on ARM7 and ARM9.
- **Machine level**: cartridge header parsing, private ARM9 DTCM vs shared main RAM, text
  background rendering through palette + tile map + `DISPCNT`, the sub engine on the second
  screen, OAM sprites, mode 5 direct colour, the ARM9→ARM7 IPC FIFO handshake, and a
  byte-identical save-state round trip.
- **3D**: a triangle sent through the real geometry FIFO (viewport, polygon attribute, colour and
  three 16-bit vertices, then a buffer swap) lands on the screen in the right pixels, and the rest
  of the screen keeps the 2D backdrop. Toon/highlight shading is checked through the real ARM9 bus:
  a shaded polygon takes its colour from the 32-entry `0x04000380` table, highlight mode adds it,
  modulation mode ignores it, and the table reads back unchanged. Edge marking and anti-aliasing
  are checked through the same bus: a two-polygon scene is outlined with the `0x04000330` colour
  for the nearer polygon's ID group, the edge alpha blends the colour over the pixel beneath, and
  anti-aliasing changes only boundary pixels while both interiors stay exact.
- **Sound**: a looping PCM8 channel and a PSG square wave each produce non-silent samples with the
  expected polarity changes, read back through `NdsCore.readAudio`.
- **KEY1 secure area**: encrypted images require a 16 KiB BIOS, a wrong BIOS is rejected, a
  known-answer vector cross-checked against GBATEK/melonDS decrypts to the documented ARM9 code,
  the source ROM is not mutated, and pre-decrypted images still load without a BIOS. The vector
  uses synthetic BIOS bytes; no vendor firmware is committed.

A third-party ROM is not committed, but the core boots **Rockwrestler**, a public NDS test ROM:
it loads, runs its ARM9/ARM7 initialisation (stack setup, CP15, TCM, IPC reset), executes its
CPU test suite for hundreds of millions of instructions and idles in its per-frame loop. It does
not yet finish that ROM's full suite — see the limitations.

**Sega Master System, Game Gear, SG-1000 and Atari 2600**

- **Z80**: a hand-assembled program run through the real cartridge bus stores `0x46` for
  `0x12 + 0x34`, `0x00` after `SLA 0x80`, `0x2345` for a 16-bit add, and `0x00` for `0xFF + 1`.
- **Master System mode 4**: a program uploaded through the actual VDP control/data ports (mode 4,
  name table 0x3800, opaque tile data, CRAM) fills the screen with the tile colour; a sprite placed
  with `Y=50, X=100` lands at column `X-8` on its eight lines and nowhere else.
- **PSG**: a tone channel at full volume produces a non-silent square wave whose sign changes.
- **Mapper**: writing `0xFFFE` switches the slot-2 bank (verified with a 64 KiB image), and the
  Game Gear window is exactly 160x144 with START active low on port 0x00.
- **SG-1000**: a Graphics I tile and its colour byte uploaded through the TMS9918 ports render as
  white pixels, and the shared PSG produces sound.
- **Atari 2600**: a hand-assembled 6507 program proves ADC and zero-page stores, VSYNC frame
  boundaries, VBLANK gating, a solid playfield reaching the framebuffer, audible TIA output,
  joystick/fire lines and a save-state round trip; 8 KiB bank-switched images are refused.

**Game Boy Advance and Super Nintendo**

- **GBA mode 5** — both framebuffer pages render at 160×128 pixels, leaving the backdrop outside
  the bitmap.
- **GBA save states** — restore cartridge SRAM into a fresh core and rewind changes in the same
  core. Older states still load but leave SRAM unchanged because they don't contain it.
- **SNES save states** — restore work RAM, cartridge SRAM, and CPU registers into a fresh core.

**Virtual Boy and Pokémon Mini**

- **V810 integer core** — hand-assembled programs exercise arithmetic, logic, shifts, signed and
  unsigned branches, JAL/JMP r31, load/store addressing, MUL/DIV, the HALT and idle-loop paths, and
  invalid-opcode reporting with the opcode and PC in the message.
- **Virtual Boy machine** — WRAM/character-RAM/ROM mirrors, VIP register mirroring, keypad bit
  mapping, tile background with GPLT shades, objects with JX/JY/JP/JPLT and LON, and a byte-identical
  save-state round trip that redraws the framebuffer from restored VRAM.
- **S1C88 core** — 8/16-bit arithmetic, flags, logic, shifts/rotates, MUL/DIV, branches, calls,
  stack order, `[N+#nn]` addressing, and the CRASH/undefined-opcode traps.
- **Pokémon Mini machine** — LCD pixel writes, invert-all, display-off blanking, keypad mapping and
  a program reading the key register, the frame-loop budget, a byte-identical save state, and the
  `.min` header loader.

**GameMaker 1.x**

- The fixture `data.win` parses as bytecode 15 with its room, object, sprite and texture page.
- Booting the room creates the authored instance; Step runs, calls a user script, writes instance
  and builtin variables, and takes a comparison branch that clamps the instance at the room edge.
- Draw calls `draw_self`, and the test checks the exact ARGB pixel in the framebuffer.
- A save-state round trip restores the room, instance variables and VM position.
- A bytecode-17 file is rejected instead of being misread.

**Dreamcast core**

- Hand-assembled SH-4 programs cover mov/add/sub, shifts, extu/exts, `mul.l`, PC-relative literals,
  load/store, `cmp/eq` with `bt`, a countdown loop, and both branch-delay and `bsr`/`rts` semantics.
- A synthetic ISO9660 image is read back byte-for-byte; a GDI manifest with 2352-byte Mode 1
  sectors is unwrapped and read the same way.
- The boot path loads `1ST_READ.BIN` at `0x8C010000` and the program runs to a known register value;
  a disc without `1ST_READ.BIN` is refused.
- A program writing an RGB565 pixel into VRAM must reach the ARGB framebuffer.

**Dreamcast handoff**

- Pure-JVM checks cover case-insensitive recognition of self-contained and multipart image names,
  the external component name, and immutable extension lists. No Dreamcast game data or native
  library is needed.

These are targeted regression checks, not game-compatibility tests.

Headless tools in `tools/` render frames to PNG without a phone:

```bash
javac -cp build/classes -d /tmp tools/FrameDump.java tools/GbDump.java
java -cp build/classes:/tmp FrameDump game.nes out.png 180
java -cp build/classes:/tmp GbDump game.gb out.png 300
javac -cp build/classes -d /tmp tools/NdsRun.java
java -cp build/classes:/tmp NdsRun game.nds 120 out.png
java -cp build/classes:/tmp NdsRun encrypted.nds 120 out.png BIOS7_PATH
javac -cp build/classes -d /tmp tools/GmRun.java
java -cp build/classes:/tmp GmRun data.win 120 gm-frame.png
javac -cp build/classes -d /tmp tools/VbRun.java tools/PmRun.java
java -cp build/classes:/tmp VbRun game.vb 120 vb-frame.png
java -cp build/classes:/tmp PmRun game.min 120 pm-frame.png
```

`GmRun` prints the GameMaker container summary and, if a game stops, the exact missing GML
function or opcode — that is the fastest way to see what a particular title still needs.

Replace `BIOS7_PATH` with the path to your exactly 16 KiB ARM7 BIOS dump.

`NdsRun` also prints both CPUs' state, the instruction throughput and how much of the frame is
non-black, which is how the Rockwrestler run above was measured.

`tools/GbSuite.java` runs several Game Boy ROMs and tiles their final frames into one contact
sheet (`artifacts/gb-suite.png` is that sheet for the test suite).

`tools/CoreSweep.java` is the cross-core debug sweep. It opens every registered extension through
`CoreRegistry` and feeds it real test ROMs, truncations, header-less blobs and byte-mutated images,
then asserts the invariants the app depends on: a bad image is rejected with `IOException` (never a
JVM fault), a loaded image never throws or hangs a frame, two fresh runs of the same image produce
identical video and audio, `reset()` replays like a fresh load, opening a second ROM leaks no state
from the first, and save-state replay is byte-exact. It found the Pokémon Mini CPU-fault crash and
the DS/GBA `SWI 00h` runaway described in `dist/RELEASE_NOTES.md`.

```bash
javac -cp build/classes -d /tmp tools/CoreSweep.java
java -Xss4m -cp build/classes:/tmp CoreSweep
```

## Architecture

```
core/   plain Java 8, zero dependencies — this is the emulator
  emu/EmulatorCore.java     the contract the UI uses
  emu/z80/Z80.java          Z80: base, CB, ED, DD/FD, interrupts, EI delay, HALT
  emu/sms/                  Master System / Game Gear: mode-4 VDP, PSG, mapper, core
  emu/vdp/Tms9918.java      TMS9918A: Graphics I/II, Multicolor, Text, sprite limit
  emu/sg/                   SG-1000 machine and core
  emu/a26/                  6507 bus, TIA, core
  emu/CoreRegistry.java     extension -> core factory (the hub's plug-in point)
  emu/DreamcastHandoff.java external Flycast handoff metadata (not an EmulatorCore)
  emu/nes/                  6502, 2C02 PPU, 2A03 APU, iNES mappers, machine, save states
  emu/gb/GbCpu.java         LR35902: opcodes, cycle counts, EI delay, HALT bug
  emu/gb/GbPpu.java         160x144 LCD: BG/window/sprites, STAT/LYC, 456-dot lines
  emu/gb/GbApu.java         4 channels + frame sequencer, 44.1 kHz resampling
  emu/gb/GbCartridge.java   header parsing, MBC1/2/3/5 banking, cart RAM
  emu/gb/GbMachine.java     bus, timer/DIV, joypad, serial, interrupts, frame loop
  emu/gb/GbCore.java        EmulatorCore implementation + save states
  emu/nds/NdsCpu.java       ARM9/ARM7: ARM + Thumb decoders, exceptions, CP15 hooks
  emu/nds/NdsBus.java       memory map, BIOS IRQ trampoline, TCM, I/O translation
  emu/nds/NdsPpu.java       two 2D engines: text/affine BGs, sprites, bitmap mode
  emu/nds/NdsCartridge.java NDS header parsing, ROM image loading
  emu/nds/NdsMachine.java   both CPUs, timers, DMA, IPC, interrupts, frame loop
  emu/nds/NdsCore.java      EmulatorCore implementation + save states
  emu/gba/GbaMachine.java   ARM7TDMI bus, IO, timers, DMA, BIOS HLE, frame loop
  emu/gba/GbaPpu.java       modes 0-5, 4 backgrounds, 128 sprites, bitmap modes
  emu/gba/GbaCore.java      EmulatorCore implementation + save states
  emu/snes/SnesCpu.java     65C816: full opcode map, 8/16-bit modes, decimal mode
  emu/snes/SnesPpu.java     background modes 0-7, sprites, Mode 7, brightness
  emu/snes/SnesMachine.java LoROM/HiROM bus, DMA/HDMA, timers, joypad, frame loop
  emu/snes/SnesCore.java    EmulatorCore implementation + save states
  emu/vb/V810Cpu.java       V810 integer core: decoders, flags, branches, HALT
  emu/vb/VbPpu.java         BG/world/object renderer, four red shades, 384x224
  emu/vb/VbMachine.java     VIP memory map, DRAM/VRAM/character RAM, keypad, timer
  emu/vb/VbCore.java        EmulatorCore implementation + save states
  emu/pm/PmCpu.java         S1C88: decoders, flags, indexed addressing, CRASH traps
  emu/pm/PmPpu.java         96x64 mono LCD, invert-all, display enable
  emu/pm/PmMachine.java     RAM/LCD RAM/cartridge map, keypad, frame loop
  emu/pm/PmCore.java        EmulatorCore implementation + save states
app/    Android app (plain Java, no AndroidX)
  Ui.java                   shared colours, gradients and card styling
  MainActivity              coloured ROM library with per-system accent cards
  EmulatorActivity          hosting, overlay controls, state files
  EmulatorView              SurfaceView renderer + touch gamepad + frame thread
  AudioOutput               AudioTrack streaming
```

The emulation thread owns the core exclusively; UI actions are posted to it as commands, so no
two threads ever touch machine state. Frames are paced to 60 Hz, audio writes provide the
back-pressure that keeps sync, and the video is letterboxed to the core's aspect ratio (4:3 for
the NES, 10:9 for the Game Boy, 12:7 for the Virtual Boy).

### Adding a built-in platform

1. Write `MyCore implements EmulatorCore` (load, step one frame, framebuffer, audio, buttons,
   save state).
2. Register it once:
   ```java
   CoreRegistry.register("snes", "SNES", new CoreRegistry.Factory() {
       public EmulatorCore create() { return new SnesCore(); }
   });
   ```
3. Nothing else changes: the library lists the new extension, the picker accepts it, and the
   activity drives it through the same interface. This is exactly how the Game Boy and the
   Nintendo DS were added — no changes to the UI code beyond using the core's aspect ratio.

An external handoff follows a different path: `DreamcastHandoff` identifies the supported files,
`MainActivity` starts the installed app, and the manifest declares package visibility. It never
creates an `EmulatorCore`.

## Known limitations (measured, not guessed)

**NES**

- **No DMC channel.** A few games' sampled drums will be silent.
- **PPU is scanline-accurate, not dot-accurate.** Normal games, scrolling, split screens and
  MMC3 IRQ timing work; exotic mid-scanline raster tricks and the strict `ppu_vbl_nmi`
  dot-level tests are not guaranteed.
- **Mappers are limited to 0, 1, 2, 3, 4, 7.** Unknown mappers fall back to NROM and will not
  boot correctly.

**Game Boy / Game Boy Color**

- **No boot ROM**, so the Nintendo logo animation is skipped — registers start in their
  post-boot state, which is what games expect.
- **`mem_timing` fails (3 sub-tests).** Instruction *totals* are exact (`instr_timing` passes),
  but individual memory accesses inside an instruction are not spread across their exact
  T-cycles, so blargg's sub-instruction bus-timing test detects the difference. No known game
  depends on it.
- **CGB speed switching and video DMA use approximate timing.** The hardware transition pause and
  exact per-dot DMA stalls are not modelled.
- **CGB conformance is narrow.** `cgb-acid2` matches pixel-for-pixel; no commercial CGB cartridge
  has been verified.
- **No link cable, no RTC, no MBC3 clock.** MBC3 carts work as ROM+RAM; time-based events stay
  at their initial values.
- **No battery saves**: cartridge RAM lives in memory and in save states, not in a `.sav` file.
- **Save states are mode-tagged.** Version 1 stores DMG state and version 2 stores CGB state.
  Dual-mode cartridges can resume legacy v1 states by switching to DMG mode; CGB-only cartridges
  reject DMG states.

**Nintendo DS**

- **3D is textured but not fully shaded.** The geometry engine runs polygons through the real
  FIFO, matrices, viewport and depth buffer, decodes every GBATEK texture format (4/16/256-colour
  palettes, A3I5, A5I3, 4x4 compressed and direct colour), handles non-square sizes, repeat/clamp,
  flip and colour-zero transparency, and applies basic lighting, fog, near-plane clipping and
  painter's-order translucent sorting. Toon/highlight shading from the 32-entry shading table also
  works, selected per polygon and switched between toon and highlight by `DISP3DCNT` bit 1. Edge
  marking reads the eight RGB555 colours at `0x04000330` (entry `polygonID >> 3`) and outlines
  pixels whose orthogonal neighbour has a different polygon ID and is farther away; `DISP3DCNT`
  bit 5 enables it. Anti-aliasing (`DISP3DCNT` bit 4) softens only those detected edge pixels and
  never the interiors. Clear-colour/clear-depth strips are still not modelled, texture alpha is
  composed inside the 3D buffer rather than against the 2D layers, and edge anti-aliasing is a
  deterministic neighbour-average rather than the hardware's per-edge coverage value.
- **Sound is playback only.** All 16 channels decode PCM8, PCM16, IMA-ADPCM, PSG square and noise
  at 32.768 kHz into a mono mixer, but the DS capture unit, microphone input, surround and the
  ARM7 timer-driven sample clock edge cases are not modelled.
- **Retail compatibility is unverified.** Encrypted images decrypt with the built-in published
  key table, so no BIOS is required; no vendor BIOS or commercial game is bundled.
  Decryption does not add the missing firmware, cartridge commands, texture unit, or accurate
  IRQ/IPC behavior, so an encrypted image can still fail to boot or play.
- **No BIOS firmware.** The parts of the firmware homebrew actually uses are emulated in place
  (IRQ trampoline, the Div/CpuSet/LZ77/RL/BitUnPack SWIs, Halt/VBlankIntrWait), but anything that
  probes the real BIOS will see stubs.
- **VRAM is kept as the four default windows** rather than a full bank mapper, so unusual custom
  bank layouts (main-engine OBJ in a non-default window, extended palettes) are not supported.
- **Verified end to end against one public test ROM** (Rockwrestler boots and runs its init and
  CPU suite, but does not finish its full suite). No commercial DS game has been verified through
  this core.
- **Speed:** the JVM harness runs the DS at roughly 55–65 fps on one desktop core, so a mid-range
  phone will be near or below full speed.

**Sega Master System / Game Gear / SG-1000**

- **PSG only.** The Japanese Master System's YM2413 FM pack and the Game Gear's stereo output are
  not emulated; every machine plays through the SN76489.
- **Mode 4 at 192 lines.** The 224-line display variant and legacy TMS9918 modes 0-3 on the Master
  System are not implemented; Game Gear scroll locking is not applied either.
- **Sprite collision and overflow flags are approximate**, and the SG-1000's TMS9918 sprite
  collision flag only notices overlapping sprites, not playfield overlap.
- **SG-1000 Multicolor mode is approximate** and the SC-3000 keyboard is absent.
- **Fixed 60 Hz timing**, so PAL-only releases run slightly fast.
- **Verified with hand-assembled programs and synthetic VRAM scenes**, not with commercial carts.

**Atari 2600**

- **Instruction-granular TIA timing.** WSYNC, VSYNC and mid-line register writes work because the
  TIA is stepped three colour clocks per CPU cycle, but the last few pixels written by an
  instruction can land a cycle late. Games that reprogram the TIA every few pixels may show small
  artefacts.
- **Approximate colours and audio.** The palette is a generated hue table rather than the measured
  NTSC curve, and the audio channels approximate the polynomial counters instead of emulating them.
- **2 KiB and 4 KiB cartridges only.** Bank-switched images (8 KiB and up, "F8"/"F6"/"E0" and the
  Supercharger) are rejected instead of being executed incorrectly.
- **No paddles, driving controllers or keyboard.**
- **Verified with hand-assembled 6507 programs and synthetic scenes**, not with commercial carts.

**Game Boy Advance**

- **No sound.** The four PSG channels and the DMA sound FIFOs are not modelled; `readAudio`
  returns silence.
- **Affine backgrounds ignore per-scanline matrix changes**, and window effects / alpha blending
  are not applied — sprites and backgrounds draw in plain priority order.
- **No BIOS.** The handful of BIOS calls games actually use are emulated in place (Div, Sqrt,
  ArcTan, CpuSet, LZ77, RL, BitUnPack, Halt, IntrWait); anything that calls other SWIs gets a
  return, not the real routine.
- **Verified with `jsmolka/gba-tests`**, not with commercial cartridges.

**Super Nintendo**

- **No sound.** The S-SMP audio CPU is not emulated at all, so `readAudio` returns silence.
- **Windows, colour maths (add/sub/half), interlace and offset-per-tile are not applied.** The
  background and sprite layers themselves, Mode 7 and HDMA are.
- **Mode 5/6 are drawn at 256 pixels wide** rather than 512 (hi-res), and Mode 7 uses a simplified
  character layout.
- **Timing is per-scanline**, not cycle-exact, so raster tricks that depend on exact dot timing
  will differ.
- **Verified with hand-written and public demo ROMs**, not with commercial cartridges.

**Virtual Boy**

- **Mono only.** Only the LON bit is honoured; right-eye parallax and the LED interlace are not
  modelled, so both eyes would render identically. Brightness registers (BRTA/BRTB/BRTC/REST) and
  the OVR overdraw character are ignored.
- **No VSU sound.** The sound CPU and wave memory are absent; `readAudio` returns silence.
- **No IPL boot ROM.** The cartridge is entered directly at 0x07000000, so software that depends
  on the boot ROM's hand-off will not run. TRAP/exception dispatch, the floating-point unit and
  bit-string instructions are not implemented; an unknown opcode raises an exception naming it
  instead of executing it.
- **Affine (BGM type 2) worlds draw nothing.** Normal, H-bias and object worlds are rendered.
- **No commercial game verification.** The core is verified with synthetic V810 programs and
  hand-built VRAM scenes, not with a Virtual Boy cartridge.

**Pokémon Mini**

- **No audio.** The piezo speaker and sample playback are not modelled; `readAudio` returns
  silence.
- **No cartridge EEPROM, IR, or real-time clock.** Save states preserve emulator state only; the
  game's own EEPROM writes are not persisted to a file.
- **Interrupts are limited to the per-frame tick.** Timer and keypad interrupt sources are not
  wired, so software that waits on them can stall until the frame budget expires.
- **No commercial game verification.** The core is verified with synthetic S1C88 programs and
  `.min` images, not with a Pokémon Mini cartridge.

### GameMaker 1.x

- **Undertale does not run end-to-end yet.** Its data file parses, but the game immediately needs
  features this runtime does not implement: surfaces (every room transition and most menus),
  shaders, the `FONT`-based `draw_text` family, audio, Data Structures (`ds_map`, `ds_list`),
  collisions, and `with` over `all`. These fail with a message naming the missing function rather
  than a silent wrong frame. The core is a working GML VM and 2D renderer, not a finished
  GameMaker runner.
- **GameMaker 2 and YYC builds are rejected.** Only GameMaker: Studio 1.x bytecode 15/16 is read;
  the container layout differs in later releases and a YYC build has no bytecode at all.
- **One step per host frame.** GameMaker games commonly run at 30 or 60 steps per second; room
  speed is used for time and alarm maths, but the host does not yet accumulate fractional steps.
- **No audio, no collisions, no surfaces, no shaders, no text, no file persistence.** Save states
  cover the VM and instance state only.
- **Verified with synthetic GML, not with a commercial game.** No Undertale, Deltarune or other
  commercial `data.win` is bundled or tested; supply your own lawfully obtained game data.

### Dreamcast external handoff

- **No embedded core.** MilliEmu does not include Flycast source, native libraries, or APK. Flycast
  2.7 is GPL-2.0 and uses native C++; bundling it would change this repository's build and license
  obligations.
- **Self-contained images only.** The handoff accepts `.chd`, `.cdi`, `.zip`, and `.7z`. It
  recognizes `.cue` and `.gdi` but asks you to open the containing folder directly in Flycast
  because those formats need companion track files.
- **No bundled app or media.** Install Flycast separately and supply your own lawfully obtained
  disc images.
- **Verification boundary.** The JVM suite checks the handoff metadata. The upstream parallel-dc
  headless suite passed during research, but MilliEmu has no on-device Flycast run, no commercial
  game verification, and no claim that any emulator is bug-free.

The external app is [Flycast 2.7](https://github.com/flyinghead/flycast/tree/v2.7), distributed
under [GPL-2.0](https://github.com/flyinghead/flycast/blob/v2.7/LICENSE). The handoff uses its
exported `MainActivity`, `ACTION_VIEW` URI forwarding, and `content://` storage support. See the
[upstream manifest](https://github.com/flyinghead/flycast/blob/v2.7/shell/android-studio/flycast/src/main/AndroidManifest.xml),
[`BaseGLActivity`](https://github.com/flyinghead/flycast/blob/v2.7/shell/android-studio/flycast/src/main/java/com/flycast/emulator/BaseGLActivity.java),
and [`android_storage.h`](https://github.com/flyinghead/flycast/blob/v2.7/shell/android-studio/flycast/src/main/jni/src/android_storage.h).
Android 11+ package visibility follows the [`<queries>` reference](https://developer.android.com/guide/topics/manifest/queries-element)
and [package visibility guide](https://developer.android.com/training/package-visibility/declaring);
URI forwarding uses [`FLAG_GRANT_READ_URI_PERMISSION`](https://developer.android.com/reference/android/content/Intent#FLAG_GRANT_READ_URI_PERMISSION).

**App**

- **One save-state slot per game**, no rewind, no netplay, no turbo.
- The JVM suite exercises the emulator cores, not Android import, playback, or lifecycle
  behavior. The rendered frames in `artifacts/` are headless examples.

## Test material

`core/src/test/resources/roms` contains freely redistributable test material:

- NES: Klaus Dormann's 6502 functional test, `nestest.nes`/`nestest.log`, blargg's instr_test-v5.
- Game Boy: blargg's cpu_instrs (11 sub-tests), instr_timing and halt_bug, plus Matt Currie's
  dmg-acid2 and cgb-acid2. `gb/expected/` holds the reference screens the suite compares against;
  the dmg-acid2 reference is the upstream `img/reference-dmg.png`. The cgb-acid2 ROM, reference
  image, and MIT license notice are in `core/src/test/resources/roms/gb/`.
- Game Boy Advance: none committed — `jsmolka/gba-tests` ROMs are downloaded into `/tmp` when
  running the headless tools.
- Super Nintendo: none committed — the PPU check uses a ROM generated on the fly by a short
  Python script, and the PeterLemon demos are downloaded when needed.
- Nintendo DS: nothing to commit — the DS ROMs and synthetic KEY1 BIOS vector used by the suite
  are built inside the test in memory, so the DS checks need no third-party binaries at all.
- Dreamcast: nothing to commit — the handoff checks use file names only.

They are test fixtures, not playable games. The NES screenshot uses *Nova the Squirrel*, an
open-source homebrew game that is not included in this repository.
