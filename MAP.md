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
| valuelink | `LinkedValue`/`LinkAnim` (scene.cpp) + Kotlin ValueLinks.kt | ported (`valuelink.rs`): resolution with cycle/work guards, canLink, node stripping |
| warp | `warp.{h,cpp}` pin bend solve + mesh warp | ported (`warp.rs`), tests pin rest-mapping |
| depth | `depth.cpp` BSP painter solver (Solve/Inside/Clip) | ported solver core (`depth.rs`); Skia Pass recording stays with renderer |
| image | `gl_yuv.cpp` color matrix + `interpolation.cpp` shaders | ported (`image.rs`): YUV420->RGB, resize/blur/blend, CPU flow estimate + warp/motion-blur synthesis |
| shapes | `shapes.cpp` parametric shapes + 37 named outlines + RoundCorners | ported (`shapes.rs`) with SVG path parser; Skia boolean ops approximated by contour concatenation (even-odd) |
| drawing | `drawing.cpp` freehand strokes, Band geometry, reveal/taper, brush masks, OutlineSvg, point-edit knots | ported (`drawing.rs`) |
| textlayout | `text.cpp` ParseText/layout/Stack/Shown | ported (`textlayout.rs`) with Measurer trait replacing Skia Paragraph; RTL by Unicode ranges |
| styles | `styles.cpp` blend shader modes, gradients, stroke/edge/shadow parse, PremulOpacity | ported (`styles.rs`) |
| render | engine DrawOne/MatrixOf (CPU) | ported (`render.rs`): scanline fill, gradient/media fills, strokes, drawing layers, SkSL effect execution, hit test/bounds |
| sksl | effect shaders (`effects/*.json` SkSL) | CPU SkSL interpreter (`sksl.rs`): **212/213 SkSL effect definitions execute** (verified over the real catalogue, 16x16); 52 native effects are no-ops pending native ports |
| pieces3d | `pieces3d.cpp` scatter/fracture meshes | ported (`pieces3d.rs`) mesh generation (projected triangles) |
| model3d | `model.cpp` SetModelParts/BoneWorlds/Posed/DrawModel prep | ported (`model3d.rs`); sighted placement approximated via camera::space |
| media | WAV/PCM + ffmpeg pipeline + `encoder_copy` fast path concept | ported (`media.rs`): WAV codec, resample/mixdown/trim/fade, offline DSP-rack render, peaks/meters, ffprobe parse, ffmpeg arg builders, MP4 mux from rendered frames |
| absproj | hybrid project bundles (`Exporter.kt` ZIP: project.xml + manifest.json + media/fonts, stored) | ported (`media.rs`): central-directory ZIP reader (stored+deflate, data-descriptor safe) + stored writer; verified against Python-produced deflated bundle |
| ml | ncnn/ONNX/whisper inference (ai_jni/depth/whisper_jni) | trait + pipelines (`ml.rs`): depth + matte (cutout refine) glue; backends not linked |
| motion | `motion.cpp` ApplyMotion/Integral/Sum120/ParentTerms/ParentRoll, path follow | ported (facetrack pending media port) |
| effects | `EffectDefinition.kt` registry: params/passes/presets/stages from JSON packs | ported (`effects.rs`, serde_json) |
| wasm | `tool_wasm.c` validating compiler + executor | ported (`wasm.rs`), incl. inventory + typed memory helpers |
| tool_host | `tool_core.c` limits/interrupt/JSON host protocol | ported (`tool_host.rs`) |
| js_host | `tool_run` QuickJS binding + `tool_wasm_bind` | ported (`js_host.rs`, feature `js`, rquickjs 0.15): am object, namespaces, freeze, wasm load/call/read/write/text, interrupt limits. Host-verified end-to-end (JS->host calls, JS->wasm->JS, loop interruption). Android cross-compile verified with `--features js-bindgen` (NDK clang + LIBCLANG_PATH + BINDGEN_EXTRA_CLANG_ARGS with target/sysroot/resource-dir); linked into the APK since v0.2.0 via `tools/build_apk.py --js` |
| app model | Kotlin `Scene`/`Layer`/keyframes subset | ported in `ruschtt-app/src/model.rs` |
| updates | GitHub latest-release check | ported (`updates.rs`): `fleurdeur/Ruschtt` latest API, universal-APK asset preferred; Check for Update in Settings drawer via ureq/rustls |
| UI screens | Schnitt Compose screens (`HomeScreen.kt`, `EditorScreen.kt`, `ExportScreen.kt`, `SettingsDrawer.kt`) | ported to the NativeActivity framebuffer in `ruschtt-app/src/lib.rs`: Home with Projects/Assets chips + bottom bar (Projects/Community/+/Templates/Tools), Editor with top bar, preview, PlayBar, timeline (ruler/playhead/track headers/trim-mode + beat-snap) and inspector panel tabs, Export with kind cards/options/running/done, Settings drawer with Schnitt's labels |
| icon | adaptive launcher icon | Ruschtt-drawn vector icon (`ruschtt-app/res/`): continuous-stroke R + rust-orange slash on warm dark gradient |
| servers | `server/upscale` (Python), `server/collab-relay` + `tiktok-profile` + `worker` (JS) | Rust ports in `server/*-rust` (upscale: ffmpeg pipeline, ONNX behind feature stub; collab: std WS relay; tiktok: profile + MP4 patcher; community: full API/auth/social port) |

Parity harnesses live in `ruschtt-core/examples/dump_*.rs`.

## Not yet rewritten (next waves)

- GPU renderer (wgpu/WGSL): the CPU renderer (`render.rs`) + CPU SkSL
  interpreter execute every SkSL effect, but at CPU speed. A wgpu present
  path exists behind feature `gpu` (`gpu.rs`: adapter/device, WGSL
  fullscreen blit, readback — verified on host Vulkan/DX12 hardware and
  cross-checked for aarch64-linux-android);
  a fully GPU-resident scene renderer behind `render_scene` is the
  remaining rendering work
- Native effects done: blur/glow/outline/backdrop/smear, puppet warp
  (bend + mesh-density paths), videofeedback, repeat family
  (linear/grid/radial/scatter/along-path/scatterfield-3D + ranged
  composition, per-copy blend/tint modes)
- Scene-graph leftovers: sight projection beyond projected-layer space
  matrices (done in renderer via camera::space), movealongpath sources
  from text layers (shape sources done), group borders/shadows
  interplay, depth-sorted Pass recording (depth_order option sorts by z;
  per-triangle depth.warp pieces3d/model3d feed the same triangles)
- Media decode/encode beyond WAV/ffmpeg-subprocess (in-process codec),
  audio playback graph device output (on the ported DSP rack)
- ML backends behind the `ml.rs` traits (ncnn/ONNX/whisper linking;
  probed 2026-12: ort 2.0.0-rc has no windows-gnu prebuilt and 1.x is
  yanked on crates.io, so no backend is linked yet)
- Device/emulator verification of the v0.2.0 APK (icon on launcher, Update
  button network check) pending a real device pass
- Full editor UI screens: Home (Projects/Assets + bottom bar), Editor
  (EditorTopBar, Preview, PlayBar, Timeline with ruler/headers/playhead,
  inspector panels), Export and Settings drawer are now ported from Schnitt;
  the remaining gap is deep tool screens (keyframe curve editor, font/brush
  browsers, camera screen) and gesture math on preview/timeline
- `gl_yuv`/`encoder_copy` GL paths: CPU equivalents live in `image.rs`/`media.rs`

Built with `python tools/build_apk.py --abi universal --js` (v0.2.0 release, QuickJS linked; see README).
