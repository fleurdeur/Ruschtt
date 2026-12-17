//! Faithful Rust port of `shared/cpp/easing.cpp` (Elysium/Schnitt `am::Ease`,
//! `am::ParseEasing`, `am::SimplexNoise2`). Behaviour, bugs included, is kept:
//! same constants, same branch structure, same iteration counts. The C++
//! original stays in the tree as reference until the lift for this unit.

#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub enum EasingType {
    Linear,
    CubicBezier,
    Bounce,
    Elastic,
    Cyclic,
    Random,
    Step,
    ElasticStep,
}

#[derive(Clone, Copy, Debug)]
pub struct Easing {
    pub typ: EasingType,
    pub p: [f32; 8],
    pub count: i32,
    pub reversals: i32,
}

impl Default for Easing {
    fn default() -> Self {
        Easing { typ: EasingType::Linear, p: [0.0; 8], count: 0, reversals: 0 }
    }
}

const PI: f64 = 3.14159265358979323846;

fn bezier_at(a: f64, b: f64, s: f64) -> f64 {
    let c1 = 3.0 * a;
    let c2 = 3.0 * (b - a) - c1;
    let c3 = 1.0 - c1 - c2;
    ((c3 * s + c2) * s + c1) * s
}

fn bezier_slope(a: f64, b: f64, s: f64) -> f64 {
    let c1 = 3.0 * a;
    let c2 = 3.0 * (b - a) - c1;
    let c3 = 1.0 - c1 - c2;
    (3.0 * c3 * s + 2.0 * c2) * s + c1
}

fn cubic_bezier(x1_in: f64, y1: f64, x2_in: f64, y2: f64, u: f64) -> f64 {
    let x1 = x1_in.clamp(0.0, 1.0);
    let x2 = x2_in.clamp(0.0, 1.0);
    if u <= 0.0 {
        return u * if x1 > 0.0 { y1 / x1 } else if y1 == 0.0 && x2 > 0.0 { y2 / x2 } else { 0.0 };
    }
    if u >= 1.0 {
        return 1.0 + (u - 1.0) * if x2 < 1.0 { (y2 - 1.0) / (x2 - 1.0) } else if y2 == 1.0 && x1 < 1.0 { (y1 - 1.0) / (x1 - 1.0) } else { 0.0 };
    }
    // Polynomial coefficients are constant for the whole solve: hoisting
    // them out of the Newton/bisection loops removes the per-iteration
    // recomputation (same arithmetic per evaluation -> identical results).
    let xc1 = 3.0 * x1;
    let xc2 = 3.0 * (x2 - x1) - xc1;
    let xc3 = 1.0 - xc1 - xc2;
    let yc1 = 3.0 * y1;
    let yc2 = 3.0 * (y2 - y1) - yc1;
    let yc3 = 1.0 - yc1 - yc2;
    #[inline(always)]
    fn at(c1: f64, c2: f64, c3: f64, s: f64) -> f64 {
        ((c3 * s + c2) * s + c1) * s
    }
    #[inline(always)]
    fn slope(c1: f64, c2: f64, c3: f64, s: f64) -> f64 {
        (3.0 * c3 * s + 2.0 * c2) * s + c1
    }
    let mut s = u;
    let mut found = false;
    for _ in 0..8 {
        let miss = at(xc1, xc2, xc3, s) - u;
        if miss.abs() < 1e-5 {
            found = (0.0..=1.0).contains(&s);
            break;
        }
        let sl = slope(xc1, xc2, xc3, s);
        if sl.abs() < 1e-6 {
            break;
        }
        s -= miss / sl;
    }
    if !found {
        let (mut lo, mut hi) = (0.0f64, 1.0f64);
        for _ in 0..60 {
            s = (lo + hi) / 2.0;
            if at(xc1, xc2, xc3, s) < u {
                lo = s;
            } else {
                hi = s;
            }
        }
    }
    at(yc1, yc2, yc3, s)
}

const MIN_BOUNCE: f64 = 0.0055;
const BOUNCE_SLACK: f64 = 1e-6;

fn bounce(l: f64, b: f64, u: f64) -> f64 {
    if !(l > 0.0) {
        return u;
    }
    let drop = l / 2.0;
    if u < drop {
        return (u / drop) * (u / drop);
    }
    let (mut start, mut length, mut height) = (drop, l * b, b);
    let mut i = 0;
    while i < 10000
        && height >= MIN_BOUNCE
        && (start + length <= 1.0 + BOUNCE_SLACK || (u < 1.0 && length >= 0.1 && 3.0 * (1.0 - start) >= length))
    {
        i += 1;
        if u < start + length {
            return 1.0 - 4.0 * height * (u - start) * (start + length - u) / (length * length);
        }
        start += length;
        length *= b;
        height *= b;
    }
    1.0
}

fn elastic(a: f64, c: f64, d: f64, u: f64) -> f64 {
    if !(a > 0.0) {
        return u;
    }
    let power = 1.0 + 15.0 * c * c;
    let ring = |t: f64| 1.0 - d * (1.0 - t).abs().powf(power) * (PI * t / a).cos();
    let x = u / a;
    if x >= 1.0 {
        return ring(u);
    }
    let fade = x * x * x;
    fade * ring(u) + (1.0 - fade) * ring(a) * (1.0 - (PI * x).cos()) / 2.0
}

fn cyclic(a: f64, b: f64, c: f64, d: f64, pause: f64, alt: f64, u: f64) -> f64 {
    if !(a > 0.0) {
        return u;
    }
    let scaled = u / a;
    let cycle = scaled.floor() as i64;
    let phase = scaled - cycle as f64;
    let hold = pause.clamp(0.0, 0.9);
    let active = 1.0 - hold;
    let wave;
    if alt >= 0.5 {
        if phase >= active {
            wave = 0.5;
        } else {
            let lp = if active > 1e-6 { phase / active } else { 0.0 };
            let eased = (1.0 - b) * (1.0 - (PI * lp).cos()) / 2.0 + b * lp;
            wave = if cycle & 1 == 0 { 0.5 * (1.0 - eased) } else { 0.5 * (1.0 + eased) };
        }
    } else if phase >= active {
        wave = 0.0;
    } else {
        let lp = if active > 1e-6 { phase / active } else { 0.0 };
        let s = if c >= 1.0 - 1e-6 { lp } else if lp < c { lp / c } else { (lp - c) / (1.0 - c) };
        wave = (1.0 - b) * (1.0 - (PI * s).cos()) / 2.0 + b * s;
    }
    d * u + (1.0 - d * u) * wave
}

fn random(e: &Easing, u_in: f64) -> f64 {
    let u = u_in.clamp(0.0, 1.0);
    let p = &e.p;
    let (frequency, magnitude, seed) = (p[0] as f64, p[1] as f64, p[2] as f64);
    let attenuation = if e.count > 3 { p[3] as f64 } else { 0.5 };
    let warp = if e.count > 4 { p[4] as f64 } else { 0.5 };
    let tilt = if e.count > 5 { p[5] as f64 } else { 0.0 };
    let k = 1.0 + 10.0 * (warp - 0.5).abs();
    let line = if warp < 0.5 { u.powf(k) } else { 1.0 - (1.0 - u).powf(k) };
    let trend = line + tilt * (1.0 - 2.0 * line);
    let ends = 1.0 - (1.0 - 2.0 * u).abs().powi(3);
    let envelope = (1.0f64).min(2.0 - 2.0 * attenuation) * u + (1.0f64).min(2.0 * attenuation) * (1.0 - u);
    let noise = simplex_noise2(frequency * 30.0 * u, seed * 10.0, false)
        + 0.5 * simplex_noise2(frequency * 60.0 * u, seed * 10.0 + 23453.234534, false);
    trend + magnitude * ends * envelope * envelope * noise
}

fn step(l: f64, smoothing: f64, u: f64) -> f64 {
    if !(l > 0.0) {
        return u;
    }
    let stair = (u / l).floor();
    let rise = smoothing * l;
    let into = u - stair * l - (l - rise);
    let mut up = 0.0;
    if rise > 0.0 && into > 0.0 {
        let x = into / rise;
        up = x * x * (3.0 - 2.0 * x);
    }
    l * (stair + up)
}

fn elastic_step(l: f64, magnitude: f64, u: f64) -> f64 {
    if !(l > 0.0) {
        return u;
    }
    let stair = (u / l).floor();
    if stair < 1.0 {
        return 0.0;
    }
    let spring = 1.0 - magnitude / 2.0;
    l * (stair - 1.0 + elastic(0.5 - 0.45 * magnitude, spring, spring, u / l - stair))
}

fn curve(e: &Easing, u: f64) -> f64 {
    let p = e.p.map(|v| v as f64);
    match e.typ {
        EasingType::CubicBezier => cubic_bezier(p[0], p[1], p[2], p[3], u),
        EasingType::Bounce => bounce(p[0], p[1], u),
        EasingType::Elastic => elastic(p[0], p[2], p[3], u),
        EasingType::Cyclic => cyclic(p[0], p[1], p[2], p[3], if e.count > 5 { p[5] } else { 0.0 }, if e.count > 6 { p[6] } else { 0.0 }, u),
        EasingType::Random => random(e, u),
        EasingType::Step => step(p[0], p[1], u),
        EasingType::ElasticStep => elastic_step(p[0], p[1], u),
        EasingType::Linear => u,
    }
}

/// Port of `am::ParseEasing`: leading `reverse`/`local` words are prefixes
/// (reversals counted per `reverse`), then the type word, then up to 8 floats.
pub fn parse_easing(text: &str) -> Easing {
    let mut e = Easing::default();
    let mut words = text.split_whitespace();
    // Borrowed word slice: the old `w.to_string()` allocated once per word
    // on every parse (i.e. every cache miss while scrubbing).
    let word: &str;
    loop {
        match words.next() {
            None => return e,
            Some(w) => {
                if w == "reverse" {
                    if e.reversals < i32::MAX {
                        e.reversals += 1;
                    }
                } else if w != "local" {
                    word = w;
                    break;
                }
            }
        }
    }
    e.typ = match word {
        "cubicBezier" => EasingType::CubicBezier,
        "bounce" => EasingType::Bounce,
        "elastic" => EasingType::Elastic,
        "cyclic" => EasingType::Cyclic,
        "random" => EasingType::Random,
        "step" => EasingType::Step,
        "elasticStep" => EasingType::ElasticStep,
        _ => EasingType::Linear,
    };
    if e.typ == EasingType::Linear {
        return e;
    }
    for w in words {
        if e.count >= 8 {
            break;
        }
        match w.parse::<f32>() {
            Ok(v) => {
                e.p[e.count as usize] = v;
                e.count += 1;
            }
            Err(_) => break,
        }
    }
    e
}

/// Port of `am::Ease`.
#[inline(always)]
pub fn ease(easing: &Easing, time: f32) -> f32 {
    let mut u: f64 = if time.is_finite() {
        time as f64
    } else if time > 0.0 {
        1.0
    } else {
        0.0
    };
    let reversed = easing.reversals & 1 == 1;
    if reversed {
        u = 1.0 - u;
    }
    let mut v = curve(easing, u);
    if !v.is_finite() {
        v = u;
    }
    if reversed {
        v = 1.0 - v;
    }
    (v.clamp(-(f32::MAX as f64), f32::MAX as f64)) as f32
}

thread_local! {
    static PARSE_CACHE: std::cell::RefCell<Option<(String, Easing)>> = const { std::cell::RefCell::new(None) };
}

/// Parse with a one-entry thread-local cache: scrubbing re-evaluates the
/// same easing string per sample batch, and parsing dominated single calls.
pub fn parse_cached(text: &str) -> Easing {
    PARSE_CACHE.with(|c| {
        let mut slot = c.borrow_mut();
        match &*slot {
            Some((k, v)) if k == text => *v,
            _ => {
                let parsed = parse_easing(text);
                *slot = Some((text.to_string(), parsed));
                parsed
            }
        }
    })
}

/// Evaluate a textual easing at one `u`, reusing the cached parse.
#[inline(always)]
pub fn ease_text(text: &str, u: f32) -> f32 {
    ease(&parse_cached(text), u)
}

/// Convenience used by the JNI layer: parse `text`, evaluate at each `u`.
pub fn ease_many(text: &str, us: &[f32]) -> Vec<f32> {
    let e = parse_cached(text);
    us.iter().map(|&u| ease(&e, u)).collect()
}

const TABLE: [u8; 256] = [
    151, 160, 137, 91, 90, 15, 131, 13, 201, 95, 96, 53, 194, 233, 7, 225, 140, 36, 103, 30, 69, 142, 8, 99, 37, 240, 21, 10, 23, 190, 6, 148, 247, 120, 234, 75, 0, 26, 197, 62, 94, 252, 219, 203, 117, 35, 11, 32, 57, 177, 33, 88, 237, 149, 56, 87, 174, 20, 125, 136, 171, 168, 68, 175, 74, 165, 71, 134, 139, 48, 27, 166, 77, 146, 158, 231, 83, 111, 229, 122, 60, 211, 133, 230, 220, 105, 92, 41, 55, 46, 245, 40, 244, 102, 143, 54, 65, 25, 63, 161, 1, 216, 80, 73, 209, 76, 132, 187, 208, 89, 18, 169, 200, 196, 135, 130, 116, 188, 159, 86, 164, 100, 109, 198, 173, 186, 3, 64, 52, 217, 226, 250, 124, 123, 5, 202, 38, 147, 118, 126, 255, 82, 85, 212, 207, 206, 59, 227, 47, 16, 58, 17, 182, 189, 28, 42, 223, 183, 170, 213, 119, 248, 152, 2, 44, 154, 163, 70, 221, 153, 101, 155, 167, 43, 172, 9, 129, 22, 39, 253, 19, 98, 108, 110, 79, 113, 224, 232, 178, 185, 112, 104, 218, 246, 97, 228, 251, 34, 242, 193, 238, 210, 144, 12, 191, 179, 162, 241, 81, 51, 145, 235, 249, 14, 239, 107, 49, 192, 214, 31, 181, 199, 106, 157, 184, 84, 204, 176, 115, 121, 50, 45, 127, 4, 150, 254, 138, 236, 205, 93, 222, 114, 67, 29, 24, 72, 243, 141, 128, 195, 78, 66, 215, 61, 156, 180,
];
const GRAD: [[i32; 2]; 12] = [
    [1, 1], [-1, 1], [1, -1], [-1, -1], [1, 0], [-1, 0], [1, 0], [-1, 0], [0, 1], [0, -1], [0, 1], [0, -1],
];

/// Port of `am::SimplexNoise2` (default non-standard permutation).
pub fn simplex_noise2(x: f64, y: f64, standard: bool) -> f64 {
    if !(x.abs() < 1e9 && y.abs() < 1e9) {
        return 0.0;
    }
    // ii/jj are masked to 0..=255 below and perm values are 0..=255, so every
    // index here is >= 0 and Euclidean remainder matches C++ `%` exactly.
    let perm_euclid = |i: i32| -> i32 {
        let idx = if standard { (i & 255) as usize } else { i.rem_euclid(255) as usize };
        TABLE[idx] as i32
    };
    let f2 = 0.36602540378443864676f64;
    let g2 = 0.21132486540518711775f64;
    let skew = (x + y) * f2;
    let i = (x + skew).floor();
    let j = (y + skew).floor();
    let unskew = (i + j) * g2;
    let (x0, y0) = (x - (i - unskew), y - (j - unskew));
    let (i1, j1) = if x0 > y0 { (1i32, 0i32) } else { (0i32, 1i32) };
    let dx = [x0, x0 - i1 as f64 + g2, x0 - 1.0 + 2.0 * g2];
    let dy = [y0, y0 - j1 as f64 + g2, y0 - 1.0 + 2.0 * g2];
    let (ii, jj) = (i as i32 & 255, j as i32 & 255);
    let grad = [
        perm_euclid(ii + perm_euclid(jj)) % 12,
        perm_euclid(ii + i1 + perm_euclid(jj + j1)) % 12,
        perm_euclid(ii + 1 + perm_euclid(jj + 1)) % 12,
    ];
    let mut sum = 0.0f64;
    for c in 0..3 {
        let mut w = 0.5 - dx[c] * dx[c] - dy[c] * dy[c];
        if w > 0.0 {
            w *= w;
            let g = GRAD[grad[c].rem_euclid(12) as usize];
            sum += w * w * (g[0] as f64 * dx[c] + g[1] as f64 * dy[c]);
        }
    }
    70.0 * sum
}

#[cfg(test)]
mod tests {
    use super::*;

    fn approx(a: f32, b: f64) {
        assert!((a as f64 - b).abs() < 1e-5, "{a} != {b}");
    }

    #[test]
    fn linear_is_identity() {
        for u in [-0.5f32, 0.0, 0.25, 1.0, 1.5, f32::NAN, f32::INFINITY] {
            let e = parse_easing("linear");
            let got = ease(&e, u);
            let want = if u.is_finite() { u } else if u > 0.0 { 1.0 } else { 0.0 };
            approx(got, want as f64);
        }
    }

    #[test]
    fn cubic_bezier_endpoints_and_midpoint() {
        // easeInOut-like symmetric bezier -> 0.5 at u=0.5 (C++ CubicBezier).
        let e = parse_easing("cubicBezier 0.42 0 0.58 1");
        approx(ease(&e, 0.0), 0.0);
        approx(ease(&e, 1.0), 1.0);
        approx(ease(&e, 0.5), 0.5);
    }

    #[test]
    fn reverse_prefix_flips() {
        let a = parse_easing("cubicBezier 0.42 0 0.58 1");
        let b = parse_easing("reverse cubicBezier 0.42 0 0.58 1");
        for u in [0.1f32, 0.33, 0.9] {
            approx(ease(&b, u), 1.0 - ease(&a, 1.0 - u) as f64);
        }
        // double reverse cancels
        let c = parse_easing("reverse reverse cubicBezier 0.42 0 0.58 1");
        approx(ease(&c, 0.33), ease(&a, 0.33) as f64);
    }

    #[test]
    fn bounce_and_step_ranges() {
        let b = parse_easing("bounce 1 0.5");
        for i in 0..=20 {
            let v = ease(&b, i as f32 / 20.0);
            assert!(v.is_finite());
        }
        approx(ease(&b, 1.0), 1.0);
        let s = parse_easing("step 0.25 0.5");
        approx(ease(&s, 0.0), 0.0);
        approx(ease(&s, 0.3), 0.25);
    }

    #[test]
    fn simplex_is_deterministic_and_bounded() {
        let a = simplex_noise2(3.7, -2.1, false);
        let b = simplex_noise2(3.7, -2.1, false);
        assert_eq!(a, b);
        assert!(a.abs() < 1.0);
        assert_eq!(simplex_noise2(1e10, 0.0, false), 0.0);
    }

    #[test]
    fn unknown_type_is_linear() {
        let e = parse_easing("wobble 1 2 3");
        assert_eq!(e.typ, EasingType::Linear);
        approx(ease(&e, 0.42), 0.42);
    }
}
