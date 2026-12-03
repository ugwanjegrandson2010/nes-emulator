# MilliEmu status and roadmap

## Verification status (this pass)

- Ran the cross-core debug sweep (`tools/CoreSweep.java`) over all fourteen registered extensions: **560 cases, 340 images executed, 220 rejected cleanly, 0 bugs**.
- Three defects were found and fixed: the Pokémon Mini core threw out of `stepFrame()` on an unsupported opcode, and both DS and GBA implemented `SWI 00h` as a full machine reset, which stalled frames for minutes when a cartridge called it in a loop.
- Java 8 compile succeeded for core sources and tests.
- Full JVM suite passed: **294 passed, 0 failed** (13 new checks for the fixes above).
- Gradle debug and release builds succeeded.

## Current state

### Cores shipped

Thirteen built-in cores plus one external Dreamcast handoff:

- `nes`, `gb`/`gbc`, `gba`, `nds`, `sfc`/`smc`, `vb`, `pm`, `gm`, `sms`, `gg`, `sg`, `a26`, `dc`, plus `DreamcastHandoff` for compressed images.
- NES, Game Boy/Color, Sega 8-bit machines and Atari 2600 have the broadest coverage.
- GBA, DS, SNES, Virtual Boy, Pokemon Mini, GameMaker, and Dreamcast are experimental but functional for their tested paths.

### 3D / rendering

- DS has a partial geometry engine: command FIFO, matrix stacks, vertices, triangle/quad lists and strips, colours, viewport, depth-tested rasteriser, buffer swap, and BG0 compositing.
- DS 3D now offers full GBATEK texture-format decoding (4/16/256-colour palettes, A3I5, A5I3, 4x4 compressed and direct colour), non-square sizes, repeat/clamp, flip, colour-zero transparency, basic lighting, fog, near-plane clipping, deterministic translucent sorting (v1.8), toon/highlight shading from the 32-entry `0x04000380` table with `DISP3DCNT` bit 1 selecting the mode (v1.9), and per-polygon edge marking plus edge-only anti-aliasing from the eight-entry `0x04000330` table with `DISP3DCNT` bits 5 and 4 (v2.0).
- No hardware-accelerated or GPU rendering; all output is software framebuffer rendering.

### UI / UX

- Native Android app (Java framework views), no web/React frontend.
- Animated library and in-game overlay, per-system colours, ripples, press physics, staggered entrances.
- One save/load slot workflow, immersive landscape play screen, system file picker, no permissions.

### Packaging

- Android app module `emu.android`, minSdk 21, targetSdk/compileSdk 34.
- Debug and signed release APK builds.
- No continuous integration or automated release workflow in repo.

## Main gaps against the mission

1. DS 3D still lacks clear-colour/clear-depth strips, and its anti-aliasing uses a deterministic neighbour average rather than hardware per-edge coverage.
2. Several cores are experimental or silent: GBA/SNES/Dreamcast audio, DS capture/microphone, save-state coverage gaps.
3. No hardware-accelerated rendering or advanced UI framework; UI is native Android views.
4. No automated CI, on-device verification, or commercial-ROM compatibility matrix.
5. Single save slot and limited settings/debug tooling.

## Shipped milestone (v2.0)

Goal: per-polygon edge marking and edge-only anti-aliasing on top of the existing 3D pipeline.

Acceptance criteria:

- `0x04000330..0x0400033F` holds eight RGB555 edge colours, readable and writable through the ARM9 bus, selected by `polygonID >> 3` (GBATEK groups IDs by eight).
- The rasteriser records a polygon ID per pixel; a pixel is an edge when an orthogonal neighbour has a different ID and this pixel is nearer, with the clear plane treated as ID 0 at maximum depth.
- `DISP3DCNT` bit 5 enables edge marking; edge colour blends at 31/31 alpha, or 16/31 when bit 4 enables anti-aliasing (DeSmuME's edge blend).
- Anti-aliasing softens only detected edge pixels toward their drawn differing neighbours; interiors are byte-identical to the unshaded render.
- Record corrected: `0x04000340` is `ALPHA_TEST_REF` (bits 0-4), not an edge-alpha register; no edge-alpha register exists.
- New deterministic tests cover boundary outline, edge-alpha blending, AA-only softening and edge-colour bus readback; every older test stays green.
- Full JVM suite remains 0 failures, both Gradle assembles succeed, and the signed 2.0 APK ships in `dist/`.

## Shipped milestone (v2.1)

Goal: deep-debug every core end to end, with no commercial ROMs and no unverified claims.

Acceptance criteria:

- A repeatable sweep loads every registered extension through `CoreRegistry` with real test ROMs, truncations, header-less blobs and byte-mutated images.
- Invariants enforced: `loadRom(null)` and unusable images raise `IOException` (never a JVM fault); a loaded image never throws or hangs a frame; two fresh runs of one image produce identical video and audio; `reset()` replays like a fresh load; opening a second ROM leaks no state; save-state replay is byte-exact; a truncated save state is refused.
- Pokémon Mini: an unsupported S1C88 opcode freezes the core and records `faultReason()` instead of throwing out of `stepFrame()` and tearing down the host frame loop.
- DS and GBA `SWI 00h`: implemented per GBATEK (clear the caller's 200h-byte system area, reinitialise its three stack pointers, enter system mode, branch to the stored return address, ARM9 CP15 = `0x12078`) instead of resetting the whole machine.
- New deterministic tests cover both fixes plus the PM freeze/reset behaviour; every older test stays green.
- Full JVM suite remains 0 failures, both Gradle assembles succeed, and the signed 2.1 APK ships in `dist/`.

## Later milestones

- v2.2: clear-colour/clear-depth strips in DS 3D; GBA and SNES audio; expanded save states; better UI polish.
- v2.3: hardware-accelerated rendering investigation, broader core compatibility, CI/release automation.