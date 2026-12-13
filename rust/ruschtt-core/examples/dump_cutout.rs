//! Parity harness for cutout vs the C++ original. Mirror of the C++ main.

use ruschtt_core::cutout::*;
use std::sync::atomic::AtomicBool;

struct Lcg(u64);
impl Lcg {
    fn next_byte(&mut self) -> u8 {
        self.0 = self.0.wrapping_mul(6364136223846793005).wrapping_add(1442695040888963407);
        (self.0 >> 33) as u8
    }
    fn next_alpha(&mut self) -> f32 {
        self.0 = self.0.wrapping_mul(6364136223846793005).wrapping_add(1442695040888963407);
        (((self.0 >> 40) & 0xFFFF) as f32) / 65535.0
    }
}

fn checksum(name: &str, p: &[u8]) {
    let sum: u64 = p.iter().map(|&b| b as u64).sum();
    let sq: u64 = p.iter().map(|&b| (b as u64) * (b as u64)).sum();
    print!("{name} sum {sum} sq {sq} hex64=");
    for b in p.iter().take(64) {
        print!("{b:02x}");
    }
    println!();
}

fn main() {
    let (w, h, stride) = (37i32, 23i32, 152usize);
    let mut lcg = Lcg(0x9e3779b97f4a7c15);
    let img: Vec<u8> = (0..stride * h as usize).map(|_| lcg.next_byte()).collect();
    for (bw, bh, s) in [(37, 23, 16), (100, 50, 256), (1, 1, 8), (640, 480, 320)] {
        let lb = letterbox(bw, bh, s);
        println!("lb {bw} {bh} {s} -> {} {} {} {}", lb.left, lb.top, lb.width, lb.height);
    }
    {
        let mut copy = img.clone();
        unpremultiply(&mut copy, stride, w, h);
        checksum("unprem", &copy);
    }
    {
        let lb = letterbox(w, h, 16);
        let mut planes = vec![0.0f32; 3 * 16 * 16];
        let ok = net_input(&img, stride, w, h, 16, &lb, &mut planes);
        let sum: f64 = planes.iter().map(|&v| v as f64).sum();
        let sq: f64 = planes.iter().map(|&v| (v as f64) * (v as f64)).sum();
        print!("net ok {} sum {sum:.9} sq {sq:.9} samples", if ok { 1 } else { 0 });
        for v in planes.iter().step_by(37) {
            print!(" {v:.9}");
        }
        println!();
    }
    let alpha: Vec<f32> = (0..9 * 6).map(|_| lcg.next_alpha()).collect();
    {
        let mut a = alpha.clone();
        clean(&mut a, 9, 6);
        print!("clean");
        for v in &a {
            print!(" {v:.9}");
        }
        println!();
    }
    {
        let cancel = AtomicBool::new(false);
        let mut copy = img.clone();
        let rc = refine(&mut copy, stride, w, h, &alpha, 9, 6, &cancel);
        println!("refine rc {rc}");
        checksum("refined", &copy);
    }
    {
        let cancel = AtomicBool::new(true);
        let mut copy = img.clone();
        let rc = refine(&mut copy, stride, w, h, &alpha, 9, 6, &cancel);
        println!("refine-cancel rc {rc}");
        checksum("refined-cancel", &copy);
    }
    {
        let mut one = vec![200u8, 100, 50, 128];
        let a1 = vec![0.5f32];
        let cancel = AtomicBool::new(false);
        let rc = refine(&mut one, 4, 1, 1, &a1, 1, 1, &cancel);
        println!("refine1 rc {rc} bytes {} {} {} {}", one[0], one[1], one[2], one[3]);
    }
}
