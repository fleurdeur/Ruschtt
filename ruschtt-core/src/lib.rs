//! Ruschtt Rust core: engine logic ported unit-by-unit from
//! Elysium/Schnitt (see MAP.md). Used directly by the pure-Rust
//! Ruschtt app — no JNI, no Kotlin, no C++.

pub mod audio_dsp;
pub mod camera;
pub mod clouds_shaders;
pub mod cutout;
pub mod depth;
pub mod drawing;
pub mod easing;
pub mod effects;
pub mod ffamp_clock;
pub mod frames;
pub mod image;
#[cfg(feature = "gpu")]
pub mod gpu;
#[cfg(feature = "js")]
pub mod js_host;
pub mod media;
pub mod ml;
pub mod model3d;
pub mod motion;
pub mod numbers;
pub mod particles;
pub mod pieces3d;
pub mod path;
pub mod render;
pub mod scene;
pub mod sksl;
pub mod shapes;
pub mod speed_curve;
pub mod styles;
pub mod textanim;
pub mod textlayout;
pub mod timing;
pub mod tool_host;
pub mod trails;
pub mod updates;
pub mod valuelink;
pub mod warp;
pub mod wasm;
pub mod xml;

pub const CORE_VERSION: &str = "ruschtt-core 1.0.0 (easing, speed_curve, audio_dsp, textanim, cutout, particles, frames, ffamp_clock, numbers, xml, camera, timing, trails, scene, motion, warp, depth, image, shapes, drawing, textlayout, media, valuelink)";
