# Ruschtt (pure Rust) — port map

The app in this repo is 100% Rust: `ruschtt-app` (NativeActivity UI,
softbuffer rendering, fontdue text) + `ruschtt-core` (ported engine units).
No Kotlin, C++, Gradle or JNI anywhere. The earlier hybrid Kotlin/C++ build
is preserved on the `hybrid-kotlin` branch and the `v1.0.0` tag.

## Ported units (in ruschtt-core)

| Unit | Source | Status |
|---|---|---|
| easing | `easing.cpp` + Kotlin cubicBezier | parity-verified vs C++ (worst 2e-9) |
| speed_curve | `SpeedCurve.kt` scalars + list ops, `SpeedRamp` presets | ported |
| audio_dsp | `audio_dsp.{h,cpp}` + `audio_fx_jni.cpp` rack | parity worst 5e-7, all 17 kinds |
| textanim | `textanim.{h,cpp}` | parity exact (187/187 harness lines) |
| cutout | `cutout.{h,cpp}` | byte-identical refine output |
| particles | `particles.{h,cpp}` | parity all scenarios |
| frames | `frames.h` | ported |
| ffamp_clock | `ffamp_clock.h` | ported |
| numbers | Kotlin `finiteFloat/finiteDouble` (Java parseFloat grammar) | ported |
| xml | `xml.{h,cpp}` scene tree parser (expat-shaped) | ported; exotic expat error wording approximated |
| camera | `camera.cpp` projection core (focal/look/lens/space/illuminate/frame corners) | ported scalar/matrix core; scene-graph traversal pending model port |
| timing | Kotlin `VideoTiming`, keyframe `valueAt`/`blend`/`loopTime`, `floats`/`formatFloats`/colors, `Easing` model | ported |
| trails | `trails.h` cache fit/size/share math | ported scalar logic; image storage stays with renderer |
| scene | `scene.{h,cpp}` Anim sampling, ParseAnim/ParseLayer, EffectivePlacement | ported (link resolution + path-follow pending) |
| motion | `motion.cpp` ApplyMotion/Integral/Sum120/ParentTerms/ParentRoll, path follow | ported (facetrack pending media port) |
| effects | `EffectDefinition.kt` registry: params/passes/presets/stages from JSON packs | ported (`effects.rs`, serde_json) |
| wasm | `tool_wasm.c` validating compiler + executor | ported (`wasm.rs`), incl. inventory + typed memory helpers |
| tool_host | `tool_core.c` limits/interrupt/JSON host protocol | ported pure logic (`tool_host.rs`); JS engine binding pending |
| app model | Kotlin `Scene`/`Layer`/keyframes subset | ported in `ruschtt-app/src/model.rs` |
| servers | `server/upscale` (Python), `server/collab-relay` + `tiktok-profile` + `worker` (JS) | Rust ports in `server/*-rust` (upscale: ffmpeg pipeline, ONNX behind feature stub; collab: std WS relay; tiktok: profile + MP4 patcher; community: full API/auth/social port) |

Parity harnesses live in `ruschtt-core/examples/dump_*.rs`.

## Not yet rewritten (next waves)

- Skia GPU renderer + 600 effect shaders → wgpu/WGSL port (effect *definitions* are parsed in Rust already; shader execution is not)
- Scene-graph evaluation beyond placement: masks, groups, text layout, shape paths (path geometry + follow-path are in `path.rs`)
- Media decode/encode (FFmpeg), audio playback graph (on the ported DSP rack)
- ML features (Depth Anything, background removal, GM upscales, whisper captions)
  behind Rust inference bindings — the matte math (`cutout`) is already in Rust
- QuickJS engine binding for the tool host (protocol/limits ported in `tool_host.rs`)
- Full editor UI screens (the current app is the shell: preview, transport, timeline —
  timeline clips now come from a parsed Rust scene via `model.rs`/`scene.rs`)
- ValueLink resolution, movealongpath path sources from shape/text layers

Built with `python tools/build_apk.py --abi universal` (see README).
