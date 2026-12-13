//! Ruschtt Rust core: engine logic ported unit-by-unit from
//! Elysium/Schnitt (see MAP.md). Used directly by the pure-Rust
//! Ruschtt app — no JNI, no Kotlin, no C++.

pub mod audio_dsp;
pub mod camera;
pub mod cutout;
pub mod easing;
pub mod effects;
pub mod ffamp_clock;
pub mod frames;
pub mod motion;
pub mod numbers;
pub mod particles;
pub mod path;
pub mod scene;
pub mod speed_curve;
pub mod textanim;
pub mod timing;
pub mod tool_host;
pub mod trails;
pub mod wasm;
pub mod xml;

pub const CORE_VERSION: &str = "ruschtt-core 1.0.0 (easing, speed_curve, audio_dsp, textanim, cutout, particles, frames, ffamp_clock, numbers, xml, camera, timing, trails, scene, motion)";
