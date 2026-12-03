# MilliEmu 2.1 — deep debug across every core

Released 2026-12-03.

- **Package:** `emu.android` · **Android 5.0+ (API 21)** · no permissions, no network
- **Size:** 307,120 bytes
- **SHA-256:** `495e33c48724b16e59baf459d85dc5561ad0ef4c8165416cdd01be9ec1dc7f7f`
- **Signed:** v1 + v2 schemes, self-signed key `CN=MilliEmu` (committed in `keystore/`)

## Three bugs found by testing every core at once

A new harness, `tools/CoreSweep.java`, opens all fourteen registered extensions the way the app
does and throws real test ROMs, truncations, header-less blobs and byte-mutated images at them. It
checks the invariants the app silently relies on: bad images raise `IOException` and never a JVM
fault, a loaded image never throws or hangs a frame, two fresh runs produce identical video and
audio, `reset()` replays like a fresh load, opening a second ROM leaks no state, save-state replay
is byte-exact, and a truncated save state is refused.

It ran 560 cases (340 images actually executed) and surfaced three real defects:

- **Pokémon Mini could take the whole session down.** A `.min` cartridge that hit an unsupported
  S1C88 opcode threw `IllegalStateException` out of `stepFrame()`, which the Android frame loop
  treats as fatal. The core now freezes with a recorded `faultReason()`, exactly like the Virtual
  Boy core already did.
- **DS `SWI 00h` reset the entire machine.** GBATEK defines it as SoftReset: clear the caller's
  200h-byte system area, reinitialise its stack pointers, and jump to the return address the
  program stored at `027FFE24h`/`027FFE34h`. The core called `reset()`, wiping main RAM from inside
  a CPU step — a cartridge calling it in a loop turned one frame into minutes of work.
- **GBA `SWI 00h` had the same defect** and now follows GBATEK too: clear `03007E00h..03007FFFh`,
  set the three stack pointers, and branch to the ROM or RAM entry the flag byte at `03007FFAh`
  selects, with main RAM and video memory intact.

Thirteen new deterministic checks cover the fixes; the suite is now 294 checks with 0 failures, and
both Gradle assembles pass. No commercial ROMs were used or downloaded: the sweep runs the
self-checking test ROMs already in the repository plus generated images.

---

# MilliEmu 2.0 — DS 3D edge marking and anti-aliasing

Released 2026-12-03.

- **Package:** `emu.android` · **Android 5.0+ (API 21)** · no permissions, no network
- **Size:** 306,705 bytes
- **SHA-256:** `b5d4935c7411d97ecc8cca71a3faf25de04cb729e1b0be8c928d2bb6b8b1d0c6`
- **Signed:** v1 + v2 schemes, self-signed key `CN=MilliEmu` (committed in `keystore/`)

## Polygons get outlined and softened edges

DS games rely on edge marking for cell-shaded outlines and on anti-aliasing to hide polygon stair
steps. 2.0 adds both to the software renderer:

- `0x04000330..0x0400033F` is a real eight-entry RGB555 edge-colour table, readable and writable
  through the ARM9 bus. GBATEK groups polygon IDs by eight, so a pixel uses entry `polygonID >> 3`.
- The rasteriser keeps a polygon ID per pixel. A pixel is an edge when an orthogonal neighbour has
  a different ID and this pixel is nearer; the clear/rear plane counts as ID 0 at maximum depth, so
  silhouettes against the backdrop are outlined too.
- `DISP3DCNT` bit 5 enables edge marking. The edge colour blends into the pixel at full alpha, or at
  16/31 when anti-aliasing is on (DeSmuME's edge blend).
- `DISP3DCNT` bit 4 enables anti-aliasing, which softens only detected edge pixels toward their
  drawn differing neighbours. Interiors are never touched.
- Edge marking and AA run after the existing opaque and translucent passes, so lighting, texture,
  fog, clipping, sorting and toon/highlight shading all compose exactly as before.

## A correction to the record

`0x04000340` is **`ALPHA_TEST_REF`** (bits 0-4), not an edge-alpha register; the DS has no
programmed edge-alpha register. Edge blending strength comes from the anti-aliasing mode, and the
edge table index is `polygonID >> 3`, not the low three ID bits.

## Verification

`280 passed, 0 failed` with `java -cp build/classes:build/test-classes emu.test.TestRunner`,
including four new checks: a two-polygon boundary outlined with the correct edge colour, edge alpha
blending over the pixel beneath while the backdrop stays clear, AA changing only boundary pixels
with both interiors byte-exact, and the edge-colour registers round-tripping through the ARM9 bus.
With the edge pass disabled, the three behaviour checks fail and the rest stay green. Debug and
signed release Gradle builds succeed.

Not modelled yet: clear-colour/clear-depth strips, and AA is a deterministic neighbour average
rather than the hardware's per-edge coverage value. No on-device Android run or commercial-ROM
compatibility test was performed.

# MilliEmu 1.9 — DS 3D toon and highlight shading

Released 2026-12-03.

- **Package:** `emu.android` · **Android 5.0+ (API 21)** · no permissions, no network
- **Size:** 305,794 bytes
- **SHA-256:** `0a2ea9fbecfe7b4b208ba795a9bb260b13a8e8c83009be80ddcc5fba38876413`
- **Signed:** v1 + v2 schemes, self-signed key `CN=MilliEmu` (committed in `keystore/`)

## Shaded polygons use the real shading table

The DS geometry engine can swap its lighting result for a stylised colour from a 32-entry table.
1.9 wires that path end to end:

- `0x04000380..0x040003BF` is a real 32-entry RGB555 table: halfword and word writes from either
  core reach it and read back unchanged.
- Polygons drawn with `POLYGON_ATTR` bits 4-5 set to 2 take their vertex colour from the table
  entry selected by the shaded vertex's 6-bit red component, exactly as GBATEK describes.
- `DISP3DCNT` bit 1 picks toon shading (the entry replaces the colour) or highlight shading (the
  entry is added and clamped). Polygons in modulation or decal mode ignore the table.
- Texturing, lighting, fog, clipping and translucent sorting from 1.8 are unchanged on top of the
  shaded colour.

## Verification

`276 passed, 0 failed` with `java -cp build/classes:build/test-classes emu.test.TestRunner`,
including four new shading checks: toon replacement, highlight addition, modulation ignoring the
table, and the table round-tripping through the ARM9 bus. Both new shading checks were confirmed
to fail with the renderer hook removed. Debug and signed release Gradle builds succeed.

Still not modelled in the DS 3D engine: edge marking, anti-aliasing and clear-colour/clear-depth
strips.

# MilliEmu 1.5 — keyless DS decryption and a Dreamcast core

Released 2026-11-30.

- **Package:** `emu.android` · **Android 5.0+ (API 21)** · no permissions, no network
- **Size:** 266,938 bytes
- **SHA-256:** `4895577c362979a10c38fa84d138bbc507e29d4b4bc7fd45d929d8892e5a4b38`
- **Signed:** v1 + v2 schemes, self-signed key `CN=MilliEmu` (committed in `keystore/`)

## Encrypted retail DS ROMs open without a BIOS

1.4 could decode a secure area but only with a user-supplied 16 KiB ARM7 BIOS, so a retail image
still failed to load on a fresh install. 1.5 carries the published 1042-word KEY1 table
(`NdsKeyTables`) and uses it automatically:

- Encrypted retail `.nds` images now open on a clean install. No BIOS, no extra step.
- An imported `bios7.bin` is still tried first and wins when it decodes; if it does not, the
  built-in table is used, and a genuinely corrupt dump is rejected rather than booting garbage.
- The ROM file is never written to; decryption happens on a copy in memory.
- Homebrew, trimmed and already-decrypted images load exactly as before.

## A built-in Dreamcast core

`.gdi` dumps now run in-process in a new `dc` core instead of being refused:

- SH-4 integer CPU with correct branch delay slots, `bsr`/`rts`, MAC multiply and the T flag.
- 16 MiB main RAM with the SH-4 segment mirrors, and a linear RGB565 framebuffer at 640x480.
- GDI manifests (2048- and 2352-byte tracks, Mode 1 and Mode 2 Form 1 payloads) and raw ISO data
  tracks, read through an ISO9660 implementation.
- The self-boot path copies `1ST_READ.BIN` to `0x8C010000` and starts it there with a stack.

This is a bring-up core, verified with hand-assembled SH-4 programs and synthetic ISO/GDI images.
It is **not** a way to play commercial GD-ROM games: PowerVR2, AICA audio, the BIOS and interrupt
handling are not emulated. Those discs still work through the Flycast handoff, which keeps
`.chd`, `.cdi`, `.zip` and `.7z` and now shares the hub with the built-in core.

## Verification

`217 passed, 0 failed` with `java -cp build/classes:build/test-classes emu.test.TestRunner`,
covering the 196 checks from 1.4 plus 21 new Dreamcast checks and the new BIOS-free KEY1 path.

# MilliEmu 1.4 — encrypted DS carts and seven systems

Released 2026-11-28. This is the first release that contains the Nintendo DS KEY1 work and every
core added since 1.3.

- **Package:** `emu.android` · **Android 5.0+ (API 21)** · no permissions, no network
- **Size:** 254,197 bytes
- **SHA-256:** `250bd938c60bed60a70f1279e5135427aafd5214587c00e76072c541e326806a`
- **Signed:** v1 + v2 schemes, self-signed key `CN=MilliEmu` (committed in `keystore/`)

## Encrypted Nintendo DS ROMs now open

Retail `.nds` images keep the first 2 KiB of ARM9 code — the secure area at ROM offset `0x4000` —
encrypted with KEY1. 1.3 refused those images. 1.4 decrypts the area in memory:

1. Tap **Import DS ARM7 BIOS…** on the hub and select an exactly 16 KiB `bios7.bin`.
2. Open the `.nds` (or `.ds`) image.

The ROM file is never modified. A missing or wrong BIOS is rejected with a clear message instead of
booting garbage. Decrypted, trimmed and homebrew images still load with no BIOS. The KEY1 key
schedule and block transform were checked against GBATEK's algorithm and melonDS's `Key1_Decrypt`;
the suite carries a known-answer vector that decrypts to `encryObj`, `MOV r0,#42`, `B .`.

## What's new since 1.3

### Added

- Native Game Boy Color mode with banked memory, color palettes, double-speed switching, GDMA,
  HBlank DMA, and mode-tagged save states.
- Nintendo DS KEY1 secure-area decryption using an exactly 16 KiB ARM7 BIOS dump, with a
  known-answer vector and no vendor BIOS or commercial ROM bundled.
- An explicit external Dreamcast handoff for `.chd`, `.cdi`, `.zip`, and `.7z` images. It opens
  an installed Flycast app; it does not embed a Dreamcast core.
- A GameMaker: Studio 1.x runtime (`gm`, `data.win`): `FORM`/`GEN8` chunk parser, GML bytecode 15/16
  interpreter, instances, rooms, events, sprite/background/tile rendering and save states. It is a
  working VM foundation, not a finished GameMaker runner — surfaces, shaders, fonts/text, audio,
  collisions and Data Structures are not implemented, so Undertale itself does not run end-to-end.
- A Virtual Boy core (`vb`, `.vb`/`.vboy`): V810 integer CPU, VIP background/world/object
  renderer with GPLT/JPLT palettes, WRAM/DRAM/character RAM, keypad and save states. It renders
  mono output and is verified with hand-assembled V810 programs and hand-built VRAM scenes, not
  with commercial cartridges.
- A Pokémon Mini core (`pm`, `.min`): S1C88 CPU, 96x64 one-bit LCD with invert-all, internal and
  LCD RAM, cartridge bank window, keypad and save states. It is verified with synthetic S1C88
  programs and `.min` images; audio and cartridge EEPROM are not implemented.
- `.ds` is accepted as an alias for `.nds`.
- Regression checks for CGB conformance, legacy DMG save migration, DS KEY1 vectors, Dreamcast
  handoff metadata, the GameMaker parser/VM/renderer, and the two new cores.

### Fixed

- SNES save states restore SRAM, work RAM, and CPU registers with the correct stream layout.
- The Game Boy frame loop yields while the LCD is off.
- Shared ARM Thumb stack-relative word stores execute on both GBA and DS CPUs.
- GBA mode 5 renders both framebuffer pages at 160×128, and GBA save states include cartridge SRAM
  while remaining compatible with older states.
- V810 overflow flags now test the sign bit instead of any matching bit, so signed branches such as
  BLT/BGT and signed arithmetic take the correct path.

### Verification

- The dependency-free JVM suite reports **196 passed, 0 failed**.
- `:app:assembleDebug` and `:app:assembleRelease` succeed with Gradle 8.7, Android Gradle Plugin
  8.4.0, JDK 17, and SDK 34. The release APK is 254,197 bytes, versionCode 5, versionName 1.4,
  contains no native libraries, declares no app permissions, and is signed with the committed
  `CN=MilliEmu` key (SHA-256 above). The release dex contains `NdsSecureArea`.
- An upstream parallel-dc headless suite passed during research; MilliEmu does not ship that core.
- No on-device Android run or commercial-game compatibility test was performed. The APK was built
  and inspected in this environment, not launched on hardware.

---

# MilliEmu 1.3 — five systems, a real DS fix, and a proper look

MilliEmu now runs **NES, Game Boy, Game Boy Advance, Nintendo DS and Super Nintendo** through the
same hub. Two of those cores are new in this release, the DS core got the two bugs that made
Rockwrestler look frozen, and the app finally has its own icon and a coloured interface.

- **Package:** `emu.android` · **Android 5.0+ (API 21)** · no permissions, no network
- **Size:** 194,539 bytes
- **SHA-256:** `9275692668957cf01f456e3dbad7921943192888a1e4e2d201c98de0bff054be`
- **Signed:** v1 + v2 schemes, self-signed key `CN=MilliEmu` (committed in `keystore/`)

## New: Game Boy Advance core (`gba`, `.gba`)

A complete second ARM7TDMI machine on top of the DS core's CPU: BIOS-free boot state, modes 0-5
PPU (text, affine, bitmap) with 128 sprites, four DMA channels, timers and the standard IRQs, and
in-place BIOS calls for everything games actually use (Div, Sqrt, ArcTan, CpuSet, BgAffineSet,
LZ77, Run-Length, BitUnPack, Halt, IntrWait).

What it runs today:

- `jsmolka/gba-tests` `arm.gba` — the condition-code, branch, flag, shift and data-processing
  suites all pass (200+ numbered checks, each one a real ARM instruction); the ROM draws its
  progress through the GBA PPU.
- `shades.gba` renders its gradient through bitmap mode 3.
- Fixing those tests also fixed the DS: three genuine decoder bugs came out of it —
  `RRX` (ROR #0) now feeds the old carry in, `LSL` computes the carry from the right bit, and a
  register-specified shift leaves the carry alone when the shift count is zero.

## New: Super Nintendo core (`sfc`, `.smc`)

A full 65C816 interpreter (both accumulator/index widths, decimal mode, block moves, every
addressing mode), LoROM and HiROM mapping, PPU background modes 0-7 with 128 sprites and Mode 7,
all eight DMA channels plus HDMA, NMI/VBlank/VCount IRQs and joypad auto-read.

Verified with a hand-written test ROM (palette → two tiles → a filled map → BG1 on) that renders
exactly the expected 50 % white stripe pattern, which exercises the whole CPU → VRAM → PPU →
framebuffer path. Public PeterLemon demos boot and run through the same code.

## Fixed: Rockwrestler no longer looks stalled

The DS test ROM was never actually stuck in the CPU — its menu was running the whole time. Two
real bugs hid it:

1. **ARM single data transfer with a register-specified offset** was silently skipped by the
   decoder (the group switch never routed to it), so register-offset loads/stores did nothing.
2. **VRAM display mode (DISPCNT display mode 2)** was not rendered, and `DISPCNT` was read as a
   16-bit register, losing bits 16-17 — the ROM turns the screen on with `0x20000` and the PPU
   ignored it.

Also fixed in the DS core: the ARM `SWI` number is now taken from bits 16-23 (the field the
hardware uses), so `swi 6` no longer runs SoftReset; TCM is honoured for 16- and 32-bit accesses;
the IPC block was rewritten with independent sync/status registers per core and correct
empty/full/error bits. Rockwrestler now shows its menu, enters **ARMv4** and reports **OK** for its
CONDITION CODES suite (`artifacts/nds-rockwrestler.png`).

## New: the app has an icon, and colour

- A designed launcher icon (controller over a pixel grid, indigo → magenta, cyan rim) replaces the
  default Android robot, in all five densities.
- The library is rebuilt: gradient background, per-system colour chips, a gradient "Open ROM…"
  button, and recent games as cards with a colour strip tinted by the system they belong to
  (orange NES, green Game Boy, blue GBA, pink DS).
- The in-game toolbar chips are rounded and violet, and the status line uses the system colour.

## Everything else

- `CoreRegistry` learns `.gba`, `.sfc` and `.smc`; the library hint lists them.
- New headless tools: `tools/GbaRun.java`, `tools/SnesRun.java` (with `GBA_TRACE`/`GBA_STEPS`,
  `SNES_TRACE`/`SNES_DUMP`) and `tools/IconGen.java` (crops the artwork into the mipmaps).
- Verification suite: **74 checks, 0 failures** (`java -cp build/classes:build/test-classes
  emu.test.TestRunner`).

## Not there yet (unchanged honesty)

- **No sound in the GBA, DS or SNES cores.** `readAudio` returns silence for those three; NES and
  Game Boy audio are complete.
- **No 3D** on the DS and no DS BIOS firmware. (KEY1-encrypted retail ROMs were refused in 1.3; 1.4 adds in-memory decryption with a user-supplied BIOS.)
- **SNES windows, colour maths, interlace and offset-per-tile** are not applied; Mode 5/6 render
  at 256 pixels wide. GBA windows and alpha blending are likewise not applied.
- **No commercial cartridge has been run** through the GBA or SNES cores — they are verified with
  public test ROMs and hand-written programs, not with retail games.
- **The APK was built and inspected, not launched on hardware here** (no device or KVM in this
  environment). The screenshot-worthy evidence is in `artifacts/`: Rockwrestler's menu, the GBA
  ARM test output, the GBA shade gradient, and the SNES stripe test.
