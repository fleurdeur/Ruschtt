# Ruschtt — Rust port map

Goal (user-confirmed 2026-12-13): Ruschtt is a rebuild of Elysium/Schnitt
5.33.7 as an Android app (`com.fleurdeur.ruschtt`) with Kotlin/Compose UI and
platform code, and a Rust core replacing portable logic unit by unit.
Elysium (`C:\Users\Rogie\AndroidStudioProjects\Elysium`) is read-only
reference; nothing there is modified. All port work lives in this `Ruschtt`
tree under `rust/`.

## Units

| Unit | Original | Rust | State |
|---|---|---|---|
| easing | `shared/cpp/easing.cpp` via `NativeEngine.ease` | `easing.rs`, JNI-preferred with C++ fallback | **done** — parity vs C++ worst diff 2e-9 (examples/dump_easing.rs) |
| cubic-bezier Kotlin copy | `Keyframes.kt` private cubicBezier | same easing.rs | **done** — Kotlin copy deleted; `Easing.at` delegates to native (Rust-first) |
| speed_curve (pure math) | `SpeedCurve.kt` scalars | `speed_curve.rs` | **done** — `curveHeight`/`curveSpeed` wired Rust-first in Kotlin |
| audio_dsp | `shared/cpp/audio_dsp.{h,cpp}` + `audio_fx_jni.cpp` rack | `audio_dsp.rs` (all 17 kinds + Chain rack), JNI via `RuschttRust.audio*`, `NativeFx` prefers Rust | **done** — parity worst diff 5e-7 all kinds (examples/dump_audio.rs) |
| textanim | `shared/cpp/textanim.{h,cpp}` | `textanim.rs` (full port) | **done** — parity 187/187 lines (examples/dump_textanim.rs); `blipTimes` wired Rust-first; remaining fns used inside C++ text.cpp pending FFI wiring |
| cutout | `shared/cpp/cutout.{h,cpp}` | `cutout.rs` (full port) + `ruschtt_cutout_refine` C ABI export | **done** — byte-identical refine output (examples/dump_cutout.rs); C++ `cutout::refine` dlopens `libruschtt_core.so` and prefers the Rust port, C++ implementation is the fallback |
| particles | `shared/cpp/particles.{h,cpp}` | `particles.rs` (full port; PreviewDivisor explicit) | **done (port)** — parity all scenarios (examples/dump_particles.rs); FFI wiring intentionally not done: C++ `Field` carries a `std::function` emit callback, so there is no POD-stable ABI to mirror — the C++ caller stays authoritative |
| frames | `shared/cpp/frames.h` | `frames.rs` | **done** — unit tests |
| ffamp_clock | `shared/cpp/ffamp_clock.h` | `ffamp_clock.rs` | **done** — unit tests |
| C++ Skia engine | `styles/effects/engine/text/shapes/scene/motion/drawing/depth/camera/interpolation/warp/pieces3d/model/preview/gl_yuv/encoder_copy/trails` + JNI glue | — | **blocked** — Skia/GPU-coupled types; needs a skia-safe binding layer (rewrite, not a line port) |
| ML/inference JNI | `ai_jni/depth/inpaint/faces/tracker/absent_bg/deepfilter/dpdfnet/whisper_jni/ffamp_jni/lame_jni/denoise_jni` | — | **blocked** — ncnn/ONNX/LiteRT/whisper/FFamp model runtimes (third-party deps per ADR-001) |
| tool_wasm + tool_core | `shared/cpp/tool_wasm.c` (2,131-line WASM interpreter), `tool_core.c` (QuickJS host) | — | **blocked** — interpreter rewrite (evaluate wasmtime separately); not line-portable |
| xml | `shared/cpp/xml.cpp` (expat tree builder) | — | open — needs expat-equivalent parser/error parity |
| Kotlin editor model/UI/platform | `shared/kotlin`, `android/src` (~950 files) | stays Kotlin by ADR-001 | keep (not ported). Pure-but-entangled leftovers (BoneDynamics, FlexLayout, Datamosh, TransformRecord) depend on Layer/Scene/EditorState; `Numbers.finiteFloat` needs a JVM parity harness (Java parseFloat grammar) |
| server/upscale (Python), server/collab-relay + worker (JS) | `server/`, `worker/` | — | open, later waves |
| tools (Python/shell checks) | `tools/` | — | open |

## Branding rename (2026-12-13, user instruction)

All display/brand names `Schnitt` -> `Ruschtt` in app code, resources (all
27 locales), native strings and in-app assets/help (10,126 asset hits),
including storage folder (`AppFolder`), JS bridge names, User-Agent
headers, MCP snippets (`RUSCHTT_MCP_TOKEN`), mDNS type
(`_ruschttcollab._tcp`) and the about icon asset (`ruschtt-icon.png`).
Exceptions, deliberately kept: class/object names (`Schnitt*` classes),
external URLs (upstream GitHub repo/site, `*.workers.dev` services,
t.me/schnitts), and German common nouns (*Schnittmaske*, and 6 hand-fixed
"cut point" idioms in de help/strings).

`rust-anything analyze --whole-app` was run (see `rust/plan.md`): it
mis-detects this repo as a 43-file Java project in `third_party/` because
it does not follow the Gradle `android/`+`shared/` source-set layout, so
this MAP (from reading the source) is the plan of record.

## Open questions

- End-state per unit is recorded in DECISIONS.md as units land.
- `rust-anything obligations --check` blockers are waived/attested only by
  the user (skill rule); none have been waived by the agent.
