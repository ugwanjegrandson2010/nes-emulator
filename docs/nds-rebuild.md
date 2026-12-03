# Nintendo DS core rebuild notes

## Prior failures inventoried

- Rockwrestler rendered on the top screen but the bottom screen stayed black.
- No audio was produced for the available homebrew ROM (the ROM itself does not drive the SPU).
- Retail compatibility was unverified because the core lacked the ARM9 math coprocessor, VRAM bank routing, full BIOS HLE, and IPC/PXI stubs.
- Save-state round trips already worked and must keep working.

## Rebuild decisions (decider)

- Keep the public `NdsCore`/`NdsMachine`/`NdsBus`/`NdsPpu`/`NdsApu` entry points so Android/JVM callers and tests are unaffected.
- Preserve deterministic frame stepping: `NdsMachine.stepFrame()` runs bounded ARM9/ARM7 slices and then renders.
- Model the ARM9 math coprocessor as instant-completion hardware instead of leaving reads as zero.
- Keep audio generation in the core (`NdsApu`) and hand samples to the host through a bounded queue.
- Document unsupported features instead of silently degrading: VRAM bank router, CP15 timing accuracy, BIOS HLE completeness, IPC/PXI server, ADPCM edge cases, and 3D clear strips remain partial.

## Implemented in this pass

- Added DIV and SQRT coprocessor registers at `0x04000280..0x040002BF`, including mode, numerator, denominator, quotient, remainder, square-root parameter/result, divide-by-zero, and overflow handling.
- Routed those registers through `NdsMachine.readIo`/`writeIo`.
- Added a physical VRAM bank router (`vram` + `vramcnt`) to `NdsPpu`, with `resolveArm9Vram`/`resolveArm7Vram` and logical legacy-array fallbacks. `VRAMCNT_A..I` (0x04000240..0x04000249, excluding 0x04000247) are now readable and writable through `NdsMachine`.
- ARM7 VRAM accesses now use the ARM7 mapping instead of the ARM9 one.
- Added HBlank DMA triggers to `stepFrame` and serialized `vram`/`vramcnt` in save states (save-state version bumped to 2).
- Audio tests (`dsAudio`, `dsPsgAudio`) exercise the SPU deterministically and produce non-zero output.
- Added the 32-entry toon/highlight shading table at `0x04000380..0x040003BF`, routed through `NdsMachine.readIo`/`writeIo`, with `DISP3DCNT` bit 1 choosing toon or highlight for `POLYGON_ATTR` mode 2.
- Added the eight edge colours at `0x04000330..0x0400033F` as real ARM9 registers, a per-pixel polygon-ID buffer, depth/neighbour edge detection and the per-frame edge pass. `DISP3DCNT` bit 5 enables edge marking and bit 4 enables edge-only anti-aliasing; edge colour blends at 31/31 alpha, or 16/31 when AA is on.
- Re-ran the full suite and the Rockwrestler headless target.
- Interpreted `SWI 00h` as GBATEK's SoftReset instead of `reset()`: clear the caller's 200h-byte system area, reinitialise `sp_svc`/`sp_irq`/`sp_sys`, zero R0-R12 and the bank shadows, enter system mode, set ARM9 CP15 to `0x12078`, and branch to `[027FFE24h]` (ARM9) or `[027FFE34h]` (ARM7). Resetting the whole machine from inside a CPU step wiped main RAM on every call and turned a cartridge that calls SWI 00h in a loop into a multi-minute frame.

## Verification

- `javac --release 8` succeeds.
- Full JVM suite: 294 passed, 0 failed.
- Cross-core sweep (`tools/CoreSweep.java`): 560 cases over all fourteen extensions, 340 images executed, 0 bugs.
- DS `SWI 00h` SoftReset verified against GBATEK: jumps to `027FFE24h`, clears R0-R12, enters system mode, sets `SP` to DTCM+3EC0h, leaves main RAM and the ARM7 untouched, and completes a frame in milliseconds.
- Rockwrestler: 47,518 of 98,304 pixels non-black; audio is zero because that ROM does not use the SPU.

## Subsystem status

| Subsystem | Status |
|---|---|
| VRAM bank routing (physical banks + logical views) | Implemented (`NdsPpu.vram`, `vramcnt`, `resolveArm9Vram`, `resolveArm7Vram`) |
| ARM9/ARM7 memory maps and mirrors | Implemented (main RAM, WRAM, DTCM, ITCM, VRAM, IO) |
| Access widths | Implemented (8/16/32-bit bus paths) |
| Interrupt delivery | Implemented (IME/IE/IF, VBlank, IPCSYNC, timers) |
| DMA channels and triggers | Implemented (immediate, VBlank, HBlank; card-ready not implemented) |
| Timers | Implemented (4 channels per CPU, prescalers; cascade/count-up unsupported) |
| IPC/FIFO endpoints | Implemented (ARM9/ARM7 FIFOs, IPCSYNC) |
| BIOS/HLE | Partial: math coprocessor, `SWI 00h` SoftReset, Halt/IntrWait, CpuSet/CpuFastSet and the decompressors implemented; retail boot services unsupported |
| Input mapping | Implemented (button matrix via `setButtons`) |
| PPU timing and frame stepping | Implemented deterministic frame stepping; cycle-accurate scanline timing unsupported |
| Save-state serialization/reload | Implemented including derived VRAM state (version 2) |
| Audio (SPU) | Implemented and tested deterministically (`dsAudio`, `dsPsgAudio`, `dsAudioRom`) |
| 3D rendering | Partial: geometry FIFO, all GBATEK texture formats, non-square/repeat/flip sampling, lighting, fog, clipping, translucent sorting, toon/highlight shading, per-polygon edge marking and edge-only anti-aliasing; clear strips unsupported |

## Still open

- Card-ready DMA trigger and timer cascade/count-up.
- Full BIOS HLE and IPC/PXI services for retail SDK boot.
- Cycle-accurate DMA/timer/PPU timing.
- Clear-colour/clear-depth strips in the 3D renderer.
- Rockwrestler does not drive the SPU; audio acceptance is proven by the deterministic SPU tests/ROM above, not by Rockwrestler.
