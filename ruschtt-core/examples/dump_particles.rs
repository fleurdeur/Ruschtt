//! Parity harness for particles vs the C++ original. Mirror of the C++ main
//! (preview divisor 2 passed explicitly).

use ruschtt_core::particles::*;

fn run(name: &str, f: &Field, t: f64) {
    let mut out = Vec::new();
    simulate(f, t, 2, &mut out);
    let (mut sx, mut sy, mut sz, mut sa, mut ss, mut sal, mut sr, mut sg, mut sb) =
        (0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0);
    for p in &out {
        sx += p.x as f64;
        sy += p.y as f64;
        sz += p.z as f64;
        sa += p.angle as f64;
        ss += p.size as f64;
        sal += p.alpha as f64;
        sr += p.r as f64;
        sg += p.g as f64;
        sb += p.b as f64;
    }
    println!(
        "{name} count {} sx {sx:.9} sy {sy:.9} sz {sz:.9} sa {sa:.9} ss {ss:.9} sal {sal:.9} srgb {sr:.9} {sg:.9} {sb:.9}",
        out.len()
    );
    if let (Some(a), Some(b)) = (out.first(), out.last()) {
        println!(
            "{name} first {:.9} {:.9} {:.9} {:.9} {:.9} {:.9} {} {}",
            a.x, a.y, a.z, a.angle, a.size, a.alpha, a.frame, a.key
        );
        println!(
            "{name} last {:.9} {:.9} {:.9} {:.9} {:.9} {:.9} {} {}",
            b.x, b.y, b.z, b.angle, b.size, b.alpha, b.frame, b.key
        );
    }
    println!(
        "{name} env {:.9} {:.9} {:.9} cap {} {}",
        envelope(0.1, 0.4),
        envelope(-1.0, 0.4),
        envelope(2.0, 0.4),
        capacity(K_SNOW, 2),
        capacity(K_LAYER, 2)
    );
    let lb = last_beat(&f.beats, t, 2, 0.25, 128.0);
    println!("{name} lastbeat {:.9} {}", lb.since, lb.index);
    let bb = beats_between(&f.beats, 0.0, t, 2, 0.25, 128.0);
    print!("{name} beatsbetween");
    for (when, idx) in &bb {
        print!(" {when:.9}:{idx}");
    }
    println!();
}

fn main() {
    let emit = |_b: f64, u1: f32, u2: f32, _d: f32, ex: &mut f32, ey: &mut f32| {
        *ex = u1 * 200.0 - 100.0;
        *ey = u2 * 150.0;
    };
    {
        let s = Settings::default();
        let at = move |_t: f64| s;
        let f = Field { seed: 7, rate_most: 60.0, life_most: 12.0, at: Some(&at), emit: Some(&emit), ..Default::default() };
        run("cont", &f, 2.0);
    }
    {
        let s = Settings { emission: K_BURST, every: 0.7, start: 0.3, count: 25.0, ..Default::default() };
        let at = move |_t: f64| s;
        let f = Field { seed: 99, rate_most: 60.0, life_most: 12.0, at: Some(&at), emit: Some(&emit), ..Default::default() };
        run("burst", &f, 2.3);
    }
    {
        let s = Settings { emission: K_BEATS_EMISSION, beat_every: 2, bpm: 128.0, count: 30.0, ..Default::default() };
        let at = move |_t: f64| s;
        let f = Field {
            seed: 5,
            rate_most: 60.0,
            life_most: 12.0,
            origin: 0.5,
            beats: vec![0.5, 1.0, 1.47, 2.0, 2.5, 3.0],
            at: Some(&at),
            emit: Some(&emit),
            ..Default::default()
        };
        run("beats", &f, 2.8);
    }
    {
        let at = |t: f64| Settings {
            kind: K_CONFETTI,
            depth: true,
            follow: true,
            colouring: K_OVER_LIFE,
            color: [1.0, 0.2, 0.3],
            color2: [0.2, 0.4, 1.0],
            color_variation: 0.5,
            twinkle: 0.3,
            speed: 40.0 + t as f32 * 10.0,
            spin: 25.0,
            perspective: 1.5,
            ..Default::default()
        };
        let f = Field {
            seed: 123456,
            rate_most: 80.0,
            life_most: 12.0,
            animated: true,
            fps: 30.0,
            at: Some(&at),
            emit: Some(&emit),
            ..Default::default()
        };
        run("fancy", &f, 1.7);
    }
}
