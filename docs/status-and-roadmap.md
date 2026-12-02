# MilliEmu status and roadmap

## Verification status (this pass)

- Verified the DS 3D texture-format pass on `main`.
- Java 8 compile succeeded for core sources and tests.
- Full JVM suite passed: **272 passed, 0 failed** (includes 10 v1.8 DS 3D tests).
- Gradle debug and release builds succeeded.

## Current state

### Cores shipped

Thirteen built-in cores plus one external Dreamcast handoff:

- `nes`, `gb`/`gbc`, `gba`, `nds`, `sfc`/`smc`, `vb`, `pm`, `gm`, `sms`, `gg`, `sg`, `a26`, `dc`, plus `DreamcastHandoff` for compressed images.
- NES, Game Boy/Color, Sega 8-bit machines and Atari 2600 have the broadest coverage.
- GBA, DS, SNES, Virtual Boy, Pokemon Mini, GameMaker, and Dreamcast are experimental but functional for their tested paths.

### 3D / rendering

- DS has a partial geometry engine: command FIFO, matrix stacks, vertices, triangle/quad lists and strips, colours, viewport, depth-tested rasteriser, buffer swap, and BG0 compositing.
- DS 3D now offers full GBATEK texture-format decoding (4/16/256-colour palettes, A3I5, A5I3, 4x4 compressed and direct colour), non-square sizes, repeat/clamp, flip, colour-zero transparency, basic lighting, fog, near-plane clipping, and deterministic translucent sorting (v1.8).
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

1. DS 3D still lacks toon/highlight shading, edge marking, anti-aliasing and clear-colour/depth strips.
2. Several cores are experimental or silent: GBA/SNES/Dreamcast audio, DS capture/microphone, save-state coverage gaps.
3. No hardware-accelerated rendering or advanced UI framework; UI is native Android views.
4. No automated CI, on-device verification, or commercial-ROM compatibility matrix.
5. Single save slot and limited settings/debug tooling.

## Shipped milestone (v1.8)

Goal: complete DS 3D rendering and end-to-end DS audio validation while preserving all existing tests.

Acceptance criteria:

- DS 3D supports every GBATEK texture format, non-square/repeat/flip sampling, basic lighting, fog, clipping, and deterministic translucent draw order.
- New deterministic tests cover texture format decoding, non-square/repeat/flip sampling, lighting, fog, clipping, and sort order.
- Existing SPU tests (`dsAudio`, `dsPsgAudio`, `dsAudioRom`) remain green.
- Full JVM suite remains 0 failures.
- Gradle debug and release builds succeed.
- Release notes document supported and unsupported DS 3D features.

## Later milestones

- v1.9: GBA and SNES audio, expanded save states, better UI polish.
- v2.0: hardware-accelerated rendering investigation, broader core compatibility, CI/release automation.