//! Ruschtt Rust core (`libruschtt_core.so` on Android).
//!
//! Wave 1 units (see `rust/MAP.md`):
//! - `easing` — port of `shared/cpp/easing.cpp` (`am::Ease`/`ParseEasing`/`SimplexNoise2`)
//! - `speed_curve` — pure math from `model/SpeedCurve.kt`
//!
//! Third-party native libs (Skia, ncnn, whisper.cpp, ONNX/LiteRT via AARs,
//! LAME, FFamp, rnnoise, quickjs) are dependencies, not ported units.

pub mod easing;
pub mod speed_curve;

#[cfg(target_os = "android")]
mod jni_bridge;

pub const CORE_VERSION: &str = "ruschtt-core 1.0.0 (easing, speed_curve)";
