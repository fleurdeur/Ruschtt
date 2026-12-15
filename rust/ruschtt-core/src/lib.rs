//! Ruschtt Rust core (`libruschtt_core.so` on Android).
//!
//! Wave 1 units (see `rust/MAP.md`):
//! - `easing` — port of `shared/cpp/easing.cpp` (`am::Ease`/`ParseEasing`/`SimplexNoise2`)
//! - `speed_curve` — pure math from `model/SpeedCurve.kt`
//!
//! Third-party native libs (Skia, ncnn, whisper.cpp, ONNX/LiteRT via AARs,
//! LAME, FFamp, rnnoise, quickjs) are dependencies, not ported units.

pub mod audio_dsp;
pub mod cutout;
pub mod easing;
pub mod ffamp_clock;
pub mod frames;
pub mod particles;
pub mod speed_curve;
pub mod textanim;

#[cfg(target_os = "android")]
mod jni_bridge;

pub const CORE_VERSION: &str = "ruschtt-core 1.0.0 (easing, speed_curve, audio_dsp, textanim, cutout, particles, frames, ffamp_clock)";

// mimalloc on Android: lower allocation/GC-adjacent jitter for the audio
// rack and cutout scratch buffers than the default bionic allocator path
// through Rust's global allocator. Host builds keep the system allocator.
#[cfg(target_os = "android")]
#[global_allocator]
static GLOBAL: mimalloc::MiMalloc = mimalloc::MiMalloc;
