//! Faithful Rust port of `shared/cpp/particles.{h,cpp}`. The C++ reads the
//! preview divisor from a scene global (`PreviewDivisor()`); here it is an
//! explicit parameter. Callbacks become `Fn` trait objects. The C++ unit
//! stays as fallback/reference until the lift for this unit.

use std::collections::HashMap;

pub const K_SNOW: i32 = 0;
pub const K_SPARKS: i32 = 1;
pub const K_CONFETTI: i32 = 2;
pub const K_BUBBLES: i32 = 3;
pub const K_DUST: i32 = 4;
pub const K_HEARTS: i32 = 5;
pub const K_STARS: i32 = 6;
pub const K_PETALS: i32 = 7;
pub const K_LAYER: i32 = 8;

pub const K_POINT: i32 = 0;
pub const K_LINE: i32 = 1;
pub const K_AREA: i32 = 2;
pub const K_OUTLINE: i32 = 3;

pub const K_CONTINUOUS: i32 = 0;
pub const K_BURST: i32 = 1;
pub const K_BEATS_EMISSION: i32 = 2;

pub const K_SINGLE: i32 = 0;
pub const K_RANDOM_MIX: i32 = 1;
pub const K_OVER_LIFE: i32 = 2;

#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Settings {
    pub kind: i32,
    pub emission: i32,
    pub colouring: i32,
    pub beat_every: i32,
    pub follow: bool,
    pub prewarm: bool,
    pub depth: bool,
    pub rate: f32,
    pub count: f32,
    pub start: f32,
    pub every: f32,
    pub bpm: f32,
    pub lifetime: f32,
    pub life_variation: f32,
    pub speed: f32,
    pub speed_variation: f32,
    pub direction: f32,
    pub spread: f32,
    pub gravity: f32,
    pub wind: f32,
    pub drag: f32,
    pub swirl: f32,
    pub swirl_speed: f32,
    pub z_speed: f32,
    pub z_spread: f32,
    pub perspective: f32,
    pub size: f32,
    pub size_variation: f32,
    pub end_size: f32,
    pub spin: f32,
    pub spin_variation: f32,
    pub random_rotation: f32,
    pub fade_in: f32,
    pub fade_out: f32,
    pub twinkle: f32,
    pub color_variation: f32,
    pub color: [f32; 3],
    pub color2: [f32; 3],
}

impl Default for Settings {
    fn default() -> Self {
        Settings {
            kind: K_SNOW,
            emission: K_CONTINUOUS,
            colouring: K_SINGLE,
            beat_every: 1,
            follow: false,
            prewarm: true,
            depth: false,
            rate: 40.0,
            count: 100.0,
            start: 0.0,
            every: 0.0,
            bpm: 120.0,
            lifetime: 10.0,
            life_variation: 0.2,
            speed: 30.0,
            speed_variation: 0.5,
            direction: 90.0,
            spread: 40.0,
            gravity: 300.0,
            wind: 0.0,
            drag: 1.2,
            swirl: 18.0,
            swirl_speed: 0.25,
            z_speed: 0.0,
            z_spread: 0.0,
            perspective: 1.0,
            size: 1.0,
            size_variation: 0.6,
            end_size: 1.0,
            spin: 0.0,
            spin_variation: 0.5,
            random_rotation: 1.0,
            fade_in: 0.05,
            fade_out: 0.15,
            twinkle: 0.0,
            color_variation: 0.0,
            color: [1.0, 1.0, 1.0],
            color2: [1.0, 1.0, 1.0],
        }
    }
}

#[derive(Clone, Copy, Debug)]
pub struct Particle {
    pub x: f32,
    pub y: f32,
    pub z: f32,
    pub angle: f32,
    pub size: f32,
    pub alpha: f32,
    pub r: f32,
    pub g: f32,
    pub b: f32,
    pub frame: i32,
    pub key: u64,
}

impl Default for Particle {
    fn default() -> Self {
        // Matches the C++ member defaults (size/alpha/rgb start at 1).
        Particle {
            x: 0.0,
            y: 0.0,
            z: 0.0,
            angle: 0.0,
            size: 1.0,
            alpha: 1.0,
            r: 1.0,
            g: 1.0,
            b: 1.0,
            frame: 0,
            key: 0,
        }
    }
}

pub type AtFn<'a> = &'a dyn Fn(f64) -> Settings;
pub type EmitFn<'a> = &'a dyn Fn(f64, f32, f32, f32, &mut f32, &mut f32);

pub struct Field<'a> {
    pub seed: u64,
    pub unit: f32,
    pub rate_most: f32,
    pub life_most: f32,
    pub animated: bool,
    pub fps: f64,
    pub origin: f64,
    pub beats: Vec<f64>,
    pub at: Option<AtFn<'a>>,
    pub emit: Option<EmitFn<'a>>,
    pub orient: [f32; 9],
}
impl<'a> Default for Field<'a> {
    fn default() -> Self {
        Field {
            seed: 0,
            unit: 1.0,
            rate_most: 0.0,
            life_most: 0.0,
            animated: false,
            fps: 30.0,
            origin: 0.0,
            beats: Vec::new(),
            at: None,
            emit: None,
            orient: [1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0],
        }
    }
}

#[derive(Clone, Copy, Debug)]
pub struct Beat {
    pub since: f64,
    pub index: i64,
}
impl Default for Beat {
    fn default() -> Self {
        Beat { since: 1e3, index: -1 }
    }
}

const TAU: f64 = 6.283185307179586;
const EARLY: f64 = 1e-3;

pub fn mix(x_in: u64) -> u64 {
    let mut x = x_in.wrapping_add(0x9e3779b97f4a7c15);
    x = (x ^ (x >> 30)).wrapping_mul(0xbf58476d1ce4e5b9);
    x = (x ^ (x >> 27)).wrapping_mul(0x94d049bb133111eb);
    x ^ (x >> 31)
}

fn unit(key: u64, channel: u64) -> f64 {
    (mix(key ^ mix(channel.wrapping_mul(0x9e3779b97f4a7c15).wrapping_add(0x632be59bd9b4e019))) >> 11) as f64
        * (1.0 / 9007199254740992.0)
}

fn period(bpm: f64) -> f64 {
    60.0 / (if bpm.is_finite() { bpm } else { 120.0 }).clamp(20.0, 400.0)
}

fn smooth(x_in: f32) -> f32 {
    let x = x_in.clamp(0.0, 1.0);
    x * x * (3.0 - 2.0 * x)
}

fn clamp01(v: f32) -> f32 {
    if v.is_finite() {
        v.clamp(0.0, 1.0)
    } else {
        0.0
    }
}

fn turn(c: &mut [f32; 3], turns: f64) {
    let a = turns * TAU;
    let k = a.cos();
    let s = a.sin() / 3.0f64.sqrt();
    let m = (1.0 - k) / 3.0;
    let (r, g, b) = (c[0] as f64, c[1] as f64, c[2] as f64);
    c[0] = (r * (k + m) + g * (m - s) + b * (m + s)).clamp(0.0, 1.0) as f32;
    c[1] = (r * (m + s) + g * (k + m) + b * (m - s)).clamp(0.0, 1.0) as f32;
    c[2] = (r * (m - s) + g * (m + s) + b * (k + m)).clamp(0.0, 1.0) as f32;
}

pub fn capacity(kind: i32, preview_divisor: i32) -> i32 {
    let base = if kind == K_LAYER { 400 } else { 1500 };
    (base / preview_divisor.max(1)).max(50)
}

pub fn envelope(since: f64, decay: f64) -> f32 {
    let decay = if decay.is_finite() { decay } else { 0.4 };
    let x = since / decay.max(0.01);
    if !(x >= 0.0) || x >= 1.0 {
        return if x < 0.0 { 1.0 } else { 0.0 };
    }
    ((1.0 - x) * (1.0 - x)) as f32
}

pub fn last_beat(beats: &[f64], seconds: f64, every_in: i32, offset: f64, bpm: f64) -> Beat {
    let mut out = Beat::default();
    let every = every_in.max(1) as i64;
    let at = seconds - offset + EARLY;
    let (k, when): (i64, f64);
    if beats.is_empty() {
        let p = period(bpm);
        if !(at >= 0.0) {
            return out;
        }
        let mut kk = (at / p).floor() as i64;
        kk -= kk % every;
        k = kk;
        when = k as f64 * p;
    } else {
        let idx = beats.partition_point(|&b| b <= at);
        let mut kk = idx as i64 - 1;
        if kk < 0 {
            return out;
        }
        kk -= kk % every;
        k = kk;
        when = beats[k as usize];
    }
    out.since = (seconds - offset - when).max(0.0);
    out.index = k / every;
    out
}

pub fn beats_between(
    beats: &[f64],
    from: f64,
    to: f64,
    every_in: i32,
    offset: f64,
    bpm: f64,
) -> Vec<(f64, i64)> {
    let mut out: Vec<(f64, i64)> = Vec::new();
    let every = every_in.max(1) as i64;
    let lo = from - offset;
    let hi = to - offset + EARLY;
    if !(hi >= lo) {
        return out;
    }
    if beats.is_empty() {
        let p = period(bpm);
        let mut k = ((lo / p).ceil() as i64).max(0);
        k += (every - k % every) % every;
        while k as f64 * p <= hi && out.len() < 4096 {
            out.push((k as f64 * p + offset, k));
            k += every;
        }
        return out;
    }
    let start = beats.partition_point(|&b| b < lo);
    for (idx, &bt) in beats.iter().enumerate().skip(start) {
        if bt > hi {
            break;
        }
        if (idx as i64) % every == 0 {
            out.push((bt + offset, idx as i64));
        }
    }
    out
}

pub fn simulate(f: &Field, t: f64, preview_divisor: i32, out: &mut Vec<Particle>) {
    out.clear();
    let (Some(at), Some(emit)) = (f.at, f.emit) else { return };
    if !t.is_finite() {
        return;
    }
    let now = at(t);
    let cap = capacity(now.kind, preview_divisor) as usize;
    let longest = (if f.life_most.is_finite() { f.life_most as f64 } else { 0.0 }).clamp(0.02, 120.0);
    let from = t - longest;
    let fps = f.fps.clamp(1.0, 240.0);
    let mut made: HashMap<i64, Settings> = HashMap::new();
    // settled()/amount() need the cache; implemented as inline closures via a macro-like helper fn.
    fn settled<'m>(
        f: &Field,
        at: &dyn Fn(f64) -> Settings,
        now: &'m Settings,
        made: &'m mut HashMap<i64, Settings>,
        fps: f64,
        b: f64,
    ) -> &'m Settings {
        if !f.animated {
            return now;
        }
        let frame = (b * fps).floor() as i64;
        made.entry(frame).or_insert_with(|| at(frame as f64 / fps))
    }
    let amount = |made: &mut HashMap<i64, Settings>, b: f64, room: usize| -> usize {
        let n = settled(f, at, &now, made, fps, b).count;
        if n.is_finite() {
            room.min((n.clamp(0.0, 100000.0) as f64).round() as usize)
        } else {
            0
        }
    };

    // `cap` (computed above) bounds the live particle count, so it is an
    // exact-enough capacity hint: no growth reallocations per frame.
    let mut births: Vec<(f64, u64)> = Vec::with_capacity(cap.min(4096));
    if now.emission == K_CONTINUOUS {
        let most = if f.rate_most.is_finite() {
            (f.rate_most as f64).min(1000.0)
        } else {
            0.0
        };
        if most > 0.0 {
            let keep = (1.0f64).min(cap as f64 / (most * longest));
            let last = (t * most).floor() as i64;
            let mut k = (from * most).floor() as i64 - 1;
            while k <= last {
                let key = mix(f.seed ^ mix(k as u64));
                let b = (k as f64 + unit(key, 0)) / most;
                if !(b > t || b < from || (!now.prewarm && b < 0.0)) {
                    let rate = settled(f, at, &now, &mut made, fps, b).rate as f64;
                    if unit(key, 1) * most < rate * keep {
                        births.push((b, key));
                    }
                }
                k += 1;
            }
        }
    } else if now.emission == K_BURST {
        let every = if now.every > 0.0 { (now.every as f64).max(0.05) } else { 0.0 };
        let first = if now.start.is_finite() {
            (now.start as f64).clamp(-1e9, 1e9)
        } else {
            0.0
        };
        let mut j0: i64 = 0;
        let mut j1: i64 = if first <= t && first >= from { 0 } else { -1 };
        if every > 0.0 {
            j0 = (((from - first) / every).ceil() as i64).max(0);
            j1 = ((t - first) / every).floor() as i64;
        }
        let denom = if every > 0.0 { (longest / every).ceil() as usize } else { 1 };
        let share = (cap / denom.max(1)).max(1);
        let mut j = j0;
        while j <= j1 {
            let b = first + j as f64 * every;
            let n = amount(&mut made, b, share);
            for m in 0..n {
                births.push((b, mix(f.seed ^ mix((j as u64).wrapping_mul(0x100000001b3).wrapping_add(m as u64)) ^ 0xb5)));
            }
            j += 1;
        }
    } else {
        let beats = beats_between(&f.beats, f.origin + from, f.origin + t, now.beat_every, 0.0, now.bpm as f64);
        let mut room = cap;
        for it in beats.iter().rev() {
            if room == 0 {
                break;
            }
            let b = t.min(it.0 - f.origin);
            if !now.prewarm && b < 0.0 {
                continue;
            }
            let n = amount(&mut made, b, room);
            room -= n;
            for m in 0..n {
                births.push((b, mix(f.seed ^ mix((it.1 as u64).wrapping_mul(0x100000001b3).wrapping_add(m as u64)) ^ 0xbe)));
            }
        }
        births.sort_by(|a, b| a.0.partial_cmp(&b.0).unwrap_or(std::cmp::Ordering::Equal));
    }

    let unit_f = f.unit as f64;
    let gx = (if now.wind.is_finite() { now.wind as f64 } else { 0.0 }) * unit_f;
    let gy = (if now.gravity.is_finite() { now.gravity as f64 } else { 0.0 }) * unit_f;
    let k_drag = if now.drag.is_finite() { (now.drag as f64).clamp(0.0, 50.0) } else { 0.0 };
    let swirl = if now.swirl.is_finite() { (now.swirl.max(0.0)) as f64 * unit_f } else { 0.0 };
    let swirl_speed = if now.swirl_speed.is_finite() { now.swirl_speed as f64 } else { 0.0 };
    let fade_in = clamp01(now.fade_in);
    let fade_out = clamp01(now.fade_out);
    let twinkle = clamp01(now.twinkle);
    let end_size = if now.end_size.is_finite() { now.end_size.max(0.0) } else { 1.0 };

    out.reserve(births.len().min(cap));
    for &(b, key) in &births {
        let s = settled(f, at, &now, &mut made, fps, b);
        let life = (s.lifetime as f64 * (1.0 + clamp01(s.life_variation) as f64 * (2.0 * unit(key, 2) - 1.0))).max(0.02);
        let age = t - b;
        if !(age >= 0.0) || age >= life {
            continue;
        }
        let u = (age / life) as f32;
        let (mut ex, mut ey) = (0.0f32, 0.0f32);
        emit(b, unit(key, 3) as f32, unit(key, 4) as f32, s.direction, &mut ex, &mut ey);
        let heading = (s.direction as f64 + s.spread as f64 * (unit(key, 5) - 0.5)) * TAU / 360.0;
        let speed = (s.speed as f64 * (1.0 + clamp01(s.speed_variation) as f64 * (2.0 * unit(key, 6) - 1.0))).max(0.0) * unit_f;
        let vx = speed * heading.cos();
        let vy = speed * heading.sin();
        let (f1, f2, fade) = if k_drag * age < 1e-4 {
            (
                age - 0.5 * k_drag * age * age,
                0.5 * age * age - k_drag * age * age * age / 6.0,
                1.0 - k_drag * age,
            )
        } else {
            let fade = (-k_drag * age).exp();
            let f1 = (1.0 - fade) / k_drag;
            let f2 = (age - f1) / k_drag;
            (f1, f2, fade)
        };
        let mut x = ex as f64 + vx * f1 + gx * f2;
        let mut y = ey as f64 + vy * f1 + gy * f2;
        let mut dx = vx * fade + gx * f1;
        let mut dy = vy * fade + gy * f1;
        if swirl > 0.0 && swirl_speed != 0.0 {
            let radius = swirl * (0.5 + unit(key, 7));
            let w = TAU * swirl_speed * (0.6 + 0.8 * unit(key, 8)) * if unit(key, 9) < 0.5 { -1.0 } else { 1.0 };
            let phase = TAU * unit(key, 10);
            let turn_a = w * age + phase;
            x += radius * (turn_a.cos() - phase.cos());
            y += radius * (turn_a.sin() - phase.sin());
            dx -= radius * w * turn_a.sin();
            dy += radius * w * turn_a.cos();
        }
        if !x.is_finite() || !y.is_finite() {
            continue;
        }
        let mut p = Particle::default();
        if now.depth {
            let z = (if s.z_spread.is_finite() { s.z_spread as f64 } else { 0.0 }) * unit_f * (2.0 * unit(key, 21) - 1.0)
                + (if s.z_speed.is_finite() { s.z_speed as f64 } else { 0.0 }) * unit_f * f1;
            let m = &f.orient;
            let (ox, oy) = (x - ex as f64, y - ey as f64);
            let rx = m[0] as f64 * ox + m[1] as f64 * oy + m[2] as f64 * z;
            let ry = m[3] as f64 * ox + m[4] as f64 * oy + m[5] as f64 * z;
            let rz = m[6] as f64 * ox + m[7] as f64 * oy + m[8] as f64 * z;
            let perspective = (if now.perspective.is_finite() { now.perspective as f64 } else { 1.0 }).clamp(0.0, 10.0);
            let scale = (1.0 / (1.0 + rz * perspective / (1080.0 * unit_f).max(1.0)).max(0.1)).clamp(0.1, 10.0);
            x = ex as f64 + rx * scale;
            y = ey as f64 + ry * scale;
            p.z = rz as f32;
            p.size = scale as f32;
        }
        p.key = key;
        p.x = x as f32;
        p.y = y as f32;
        if now.follow {
            p.angle = if dx * dx + dy * dy > 1e-9 { dy.atan2(dx) } else { heading } as f32;
        } else {
            let spread = clamp01(s.spin_variation);
            let spin = s.spin as f64
                * (1.0 + spread as f64 * (2.0 * unit(key, 11) - 1.0))
                * if unit(key, 12) < 0.5 * spread as f64 { -1.0 } else { 1.0 };
            p.angle = ((clamp01(s.random_rotation) as f64 * (unit(key, 13) - 0.5) * TAU + spin * age * TAU / 360.0) % TAU) as f32;
        }
        p.size *= s.size * (1.0 + clamp01(s.size_variation) * (2.0 * unit(key, 14) - 1.0) as f32) * (1.0 + (end_size - 1.0) * u);
        if !(p.size > 0.0) || !p.size.is_finite() {
            continue;
        }
        p.alpha = (if fade_in > 0.0 { smooth(u / fade_in) } else { 1.0 })
            * (if fade_out > 0.0 { smooth((1.0 - u) / fade_out) } else { 1.0 });
        if twinkle > 0.0 {
            p.alpha *= 1.0
                - twinkle
                    * (0.5 + 0.5 * (TAU * ((1.5 + 2.5 * unit(key, 15)) * age + unit(key, 16))).sin()) as f32;
        }
        if !(p.alpha > 0.002) {
            continue;
        }
        let blend = if s.colouring == K_RANDOM_MIX {
            unit(key, 17) as f32
        } else if s.colouring == K_OVER_LIFE {
            u
        } else {
            0.0
        };
        let mut c = [0.0f32; 3];
        for i in 0..3 {
            c[i] = clamp01(s.color[i] + (s.color2[i] - s.color[i]) * blend);
        }
        if s.color_variation > 0.0 {
            turn(&mut c, clamp01(s.color_variation) as f64 * (unit(key, 18) - 0.5));
        }
        p.r = c[0];
        p.g = c[1];
        p.b = c[2];
        if now.kind == K_CONFETTI {
            let flip = (TAU * ((0.6 + 1.6 * unit(key, 19)) * age + unit(key, 20))).cos().abs();
            p.frame = ((1.0 - flip) * 4.0) as i32;
            if p.frame > 3 {
                p.frame = 3;
            }
        }
        out.push(p);
    }
    if out.len() > cap {
        let excess = out.len() - cap;
        out.drain(..excess);
    }
    if now.depth {
        out.sort_by(|a, b| b.z.partial_cmp(&a.z).unwrap_or(std::cmp::Ordering::Equal));
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn envelope_edges() {
        assert_eq!(envelope(-1.0, 0.4), 1.0);
        assert_eq!(envelope(0.4, 0.4), 0.0);
        assert!((envelope(0.2, 0.4) - 0.25).abs() < 1e-6);
    }

    #[test]
    fn capacity_and_beats() {
        assert_eq!(capacity(K_LAYER, 2), 200);
        assert_eq!(capacity(K_SNOW, 1), 1500);
        let b = last_beat(&[0.5, 1.0, 1.5], 1.2, 1, 0.0, 120.0);
        assert_eq!(b.index, 1);
    }

    #[test]
    fn simulate_continuous_deterministic() {
        let settings = Settings::default();
        let at = move |_t: f64| settings;
        let emit = |_b: f64, u1: f32, u2: f32, _d: f32, ex: &mut f32, ey: &mut f32| {
            *ex = u1 * 100.0 - 50.0;
            *ey = u2 * 80.0;
        };
        let field = Field { seed: 7, rate_most: 40.0, life_most: 10.0, at: Some(&at), emit: Some(&emit), ..Default::default() };
        let mut out = Vec::new();
        simulate(&field, 2.0, 2, &mut out);
        assert!(!out.is_empty());
        let mut out2 = Vec::new();
        simulate(&field, 2.0, 2, &mut out2);
        assert_eq!(out.len(), out2.len());
        assert_eq!(out[0].x, out2[0].x);
    }
}
