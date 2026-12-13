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
| app model | Kotlin `Scene`/`Layer`/keyframes subset | ported in `ruschtt-app/src/model.rs` |

Parity harnesses live in `ruschtt-core/examples/dump_*.rs`.

## Not yet rewritten (next waves)

- Skia GPU renderer + 600 effect shaders → wgpu/WGSL port
- Scene-graph evaluation (placements, parenting, masks) on top of the model core
- Media decode/encode (FFmpeg), audio playback graph (on the ported DSP rack)
- ML features (Depth Anything, background removal, GM upscales, whisper captions)
  behind Rust inference bindings — the matte math (`cutout`) is already in Rust
- `tool_wasm` interpreter (evaluate wasmtime) and QuickJS plugin host
- Full editor UI screens (the current app is the shell: preview, transport, timeline)

Built with `python tools/build_apk.py --abi universal` (see README).
