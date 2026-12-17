//! Micro-benchmarks for the Rust core hot paths (easing, speed curve, the
//! audio DSP rack). Prints ns/op plus a checksum so the optimizer cannot
//! remove the work. Run before/after a change to see real numbers:
//!   cargo run --release --example bench_core

use ruschtt_core::{audio_dsp, easing, speed_curve};
use std::hint::black_box;
use std::time::Instant;

fn bench<F: FnMut() -> f64>(name: &str, iters: u32, mut f: F) {
    // warmup
    for _ in 0..(iters / 10).max(1) {
        black_box(f());
    }
    let t = Instant::now();
    let mut acc = 0.0;
    for _ in 0..iters {
        acc += f();
    }
    let ns = t.elapsed().as_nanos() as f64 / iters as f64;
    println!("{name:<40} {ns:>12.1} ns/op   checksum {:.6}", black_box(acc));
}

fn main() {
    let us: Vec<f32> = (0..1024).map(|i| i as f32 / 1023.0).collect();
    let text = "cubicBezier 0.25 0.1 0.25 1";
    bench("easing ease_many x1024", 400, || {
        let out = easing::ease_many(black_box(text), black_box(&us));
        out.iter().map(|&v| v as f64).sum()
    });

    bench("easing ease_text single", 2_000_000, || {
        easing::ease_text(black_box(text), black_box(0.37)) as f64
    });

    bench("easing ease_many 3-param bounce", 400, || {
        let out = easing::ease_many(black_box("bounce 1 2 3"), black_box(&us));
        out.iter().map(|&v| v as f64).sum()
    });

    bench("speed curve height+speed", 2_000_000, || {
        let s = speed_curve::curve_height(black_box(3.7));
        speed_curve::curve_speed(black_box(s)) as f64
    });

    // Audio rack: EQ + reverb + limiter chain, 1024-frame blocks.
    let kinds = [0i32, 3, 16];
    let mut rack = audio_dsp::Rack::create(&kinds, 48000, 1024).expect("rack");
    let mut block: Vec<f32> = (0..2048).map(|i| ((i as f32) * 0.01).sin() * 0.3).collect();
    bench("audio rack 1024 frames (3 fx)", 4000, || {
        rack.process(black_box(&mut block), 1024);
        block.iter().map(|&v| v as f64).sum()
    });
}
