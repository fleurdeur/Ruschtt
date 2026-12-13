//! Parity harness: same deterministic sequence as the C++ reference harness
//! (audio_dsp.cpp + audio_fx_jni rack semantics) — compare with its output.

use ruschtt_core::audio_dsp::Rack;

struct Lcg(u64);
impl Lcg {
    fn next_sample(&mut self) -> f64 {
        self.0 = self.0.wrapping_mul(6364136223846793005).wrapping_add(1442695040888963407);
        let u = (self.0 >> 11) as f64 / 9007199254740992.0;
        u * 1.8 - 0.9
    }
}

fn params_for(kind: i32) -> Vec<f32> {
    match kind {
        0 => vec![120.0, 6.0, 400.0, 3.0, 1.0, 1500.0, -4.0, 0.8, 5000.0, 2.0, 1.2, 10000.0, -3.0],
        1 => vec![8000.0, 0.9, 24.0, 1.0],
        2 => vec![100.0, 0.9, 24.0, 1.0],
        3 => vec![0.6, 0.4, 0.35, 0.9, 0.7, 25.0],
        4 => vec![320.0, 0.45, 0.3, 0.0, 120.0],
        5 => vec![-20.0, 3.0, 8.0, 120.0, 4.0, 2.0],
        6 => vec![-45.0, 4.0, 60.0, 110.0, 70.0],
        7 => vec![3.0, -1.5, 90.0],
        8 => vec![3.0],
        9 => vec![5.5, 0.4],
        10 => vec![220.0],
        11 => vec![50.0, 0.8],
        12 => vec![-28.0, 2.5, 6.0, 140.0],
        13 => vec![-2.0, 5.0],
        14 => vec![1.2, 0.6, 0.4],
        15 => vec![7000.0, -26.0, 0.8],
        16 => vec![0.25, 0.9],
        _ => vec![],
    }
}

fn main() {
    let mut lcg = Lcg(0x123456789abcdef);
    for kind in 0..=16 {
        let mut rack = Rack::create(&[kind], 48000, 1024).expect("create");
        let mut block = |rack: &mut Rack, lcg: &mut Lcg, frames: usize| {
            let mut buf: Vec<f32> = (0..2 * frames).map(|_| lcg.next_sample() as f32).collect();
            rack.process(&mut buf, frames as i32);
            let sum: f64 = buf.iter().map(|&s| s as f64).sum();
            let sumsq: f64 = buf.iter().map(|&s| (s as f64) * (s as f64)).sum();
            println!(
                "kind {kind} frames {frames} sum {sum:.9} sumsq {sumsq:.9} first {:.9} last {:.9}",
                buf[0] as f64,
                buf[buf.len() - 1] as f64
            );
        };
        let mut v1 = vec![1.0f32, 0.0];
        v1.extend(params_for(kind));
        assert!(rack.set(&v1));
        block(&mut rack, &mut lcg, 1024);
        block(&mut rack, &mut lcg, 777);
        let mut v2 = vec![0.7f32, 0.0];
        v2.extend(params_for(kind).iter().map(|p| p * 1.1));
        assert!(rack.set(&v2));
        block(&mut rack, &mut lcg, 1024);
        rack.reset();
        block(&mut rack, &mut lcg, 512);
        println!("kind {kind} latency {}", rack.latency());
    }
}
