//! Rust port of the motion-effects core of `shared/cpp/motion.cpp`:
//! Param lookup, Integral/Sum120 time integration, simplex/wave helpers,
//! Displacement, ApplyMotion branch set, ParentTerms/ParentRoll and
//! MotionOpacity. Facetrack (media/face-guided) and path following
//! (SkPathMeasure) are pending the media/path ports.

use crate::camera::Placement;
use crate::scene::{Anim, LayerEffect, SceneLayer};

const TAU: f64 = 6.283185307179586;

pub fn find<'a>(e: &'a LayerEffect, name: &str) -> Option<&'a Anim> {
    e.props.iter().find(|p| p.name == name).map(|p| &p.anim)
}

pub fn param(e: &LayerEffect, name: &str, t: f32, fallback: f32) -> f32 {
    match find(e, name) {
        Some(a) => a.get(0, t, fallback),
        None => fallback,
    }
}

pub fn param_at(e: &LayerEffect, name: &str, i: i32, t: f32, fallback: f32) -> f32 {
    match find(e, name) {
        Some(a) => a.get(i, t, fallback),
        None => fallback,
    }
}

pub fn integral(e: &LayerEffect, name: &str, l: &SceneLayer, seconds: f64, fallback: f32) -> f64 {
    let Some(a) = find(e, name) else {
        return fallback as f64 * seconds;
    };
    let length = (l.end_time - l.start_time) as f64 / 1000.0;
    if (a.keys.is_empty() && a.links.is_empty()) || !(length > 0.0) {
        return a.get(0, 0.0, fallback) as f64 * seconds;
    }
    let f = |s: f64| a.get(0, (s / length) as f32, fallback) as f64;
    let mut marks: Vec<f64> = vec![0.0, seconds];
    for (k, key) in a.keys.iter().enumerate() {
        let mark = |marks: &mut Vec<f64>, s: f64| {
            if s > 0.0 && s < seconds {
                marks.push(s);
            }
        };
        mark(&mut marks, key.t as f64 * length);
        let step = key.easing.p[0];
        if k == 0 || key.easing.typ != crate::easing::EasingType::Step || !(step > 0.0) {
            continue;
        }
        let from = a.keys[k - 1].t as f64 * length;
        let span = key.t as f64 * length - from;
        let rise = (key.easing.p[1] as f64).clamp(0.0, 1.0) * step as f64;
        let reversed = key.easing.reversals & 1 == 1;
        for n in 1..=256 {
            if n as f64 * step as f64 - rise >= 1.0 {
                break;
            }
            for u in [n as f64 * step as f64 - rise, n as f64 * step as f64] {
                if u > 0.0 && u < 1.0 {
                    mark(&mut marks, from + span * if reversed { 1.0 - u } else { u });
                }
            }
        }
    }
    marks.sort_by(|x, y| x.partial_cmp(y).unwrap_or(std::cmp::Ordering::Equal));
    let inside = length * 1e-6;
    let mut sum = 0.0f64;
    for w in marks.windows(2) {
        let (a0, b) = (w[0], w[1]);
        let h = (b - a0) / 8.0;
        if !(h > 0.0) {
            continue;
        }
        let inn = inside.min(h);
        let mut part = f(a0 + inn) + f(b - inn);
        for k in 1..8 {
            part += (if k % 2 == 1 { 4.0 } else { 2.0 }) * f(a0 + k as f64 * h);
        }
        sum += part * h / 3.0;
    }
    if seconds < 0.0 {
        -sum
    } else {
        sum
    }
}

pub fn sum120(e: &LayerEffect, name: &str, l: &SceneLayer, seconds: f64, fallback: f32) -> f64 {
    let Some(a) = find(e, name).cloned_anim() else {
        return integral(e, name, l, seconds, fallback);
    };
    let span = (((l.end_time - l.start_time) as f64 * 0.12).round()) / 120.0;
    if a.keys.is_empty() && a.links.is_empty() || !(span > 0.0) {
        return integral(e, name, l, seconds, fallback);
    }
    let n: i64 = (seconds * 120.0).round() as i64;
    let first: i64 = if n >= 0 { 0 } else { n + 1 };
    let last: i64 = if n >= 0 { n } else { -1 };
    let at = |k: i64| -> f32 { (k as f64 / 120.0 / span) as f32 };
    let value = |k: i64| (a.get(0, at(k), fallback) as f64) / 120.0;
    let (mut from, mut to) = (first, last + 1);
    let mut sum = 0.0f64;
    let head = if a.keys.is_empty() { 0.0 } else { a.keys[0].t };
    let tail = if a.keys.is_empty() { 0.0 } else { head.max(a.keys.last().unwrap().t) };
    if a.links.is_empty() && !a.has_lead && !a.keys.is_empty() && head.is_finite() && tail.is_finite() && first <= last {
        let split = |lo_in: i64, hi_in: i64, past: &dyn Fn(f32) -> bool| -> i64 {
            let (mut lo, mut hi) = (lo_in, hi_in);
            while lo < hi {
                let mid = lo + (hi - lo) / 2;
                if past(at(mid)) {
                    hi = mid;
                } else {
                    lo = mid + 1;
                }
            }
            lo
        };
        from = split(first, last + 1, &|t| t > head);
        to = split(from, last + 1, &|t| t > head && t >= tail);
        if from > first {
            sum += value(first) * (from - first) as f64;
        }
        if to <= last {
            sum += value(to) * (last + 1 - to) as f64;
        }
    }
    for k in from..to {
        sum += value(k);
    }
    if n >= 0 {
        sum
    } else {
        -sum
    }
}

trait ClonedAnim {
    fn cloned_anim(&self) -> Option<Anim>;
}
impl ClonedAnim for Option<&Anim> {
    fn cloned_anim(&self) -> Option<Anim> {
        self.map(|a| a.clone())
    }
}

pub fn mix(x_in: u64) -> u64 {
    crate::textanim::mix(x_in)
}

pub fn seed_of(l: &SceneLayer, e: &LayerEffect, t: f32, channel: u64) -> u64 {
    let seed = (param(e, "seed", t, 1.0) as f64 * 1000.0).round() as i64;
    mix(mix((if l.noise_id != 0 { l.noise_id } else { l.id }) as u64)
        ^ mix((seed as u64).wrapping_add(0x51ed27))
        ^ channel.wrapping_mul(0x632be59bd9b4e019))
}

pub fn unit(seed: u64, k: i64) -> f64 {
    (mix(seed ^ mix(k as u64)) >> 11) as f64 * (1.0 / 9007199254740992.0)
}

pub fn noise(x: f64, y: f64, standard: bool) -> f64 {
    crate::easing::simplex_noise2(x, y, standard).clamp(-1.0, 1.0)
}

pub fn plane(seed: f32, channel: i32) -> f64 {
    seed as f64 * 7.919 + channel as f64 * 101.37 + 0.5
}

pub fn wave(cycles: f64, kind: f32) -> f64 {
    let f = cycles - cycles.floor();
    if kind >= 0.5 {
        1.0 - 4.0 * ((f + 0.25) % 1.0 - 0.5).abs()
    } else {
        (TAU * f).sin()
    }
}

pub fn simplex3(x: f64, y: f64, z: f64) -> f64 {
    const TABLE: [u8; 256] = [
        151, 160, 137, 91, 90, 15, 131, 13, 201, 95, 96, 53, 194, 233, 7, 225, 140, 36, 103, 30, 69, 142, 8, 99, 37,
        240, 21, 10, 23, 190, 6, 148, 247, 120, 234, 75, 0, 26, 197, 62, 94, 252, 219, 203, 117, 35, 11, 32, 57, 177,
        33, 88, 237, 149, 56, 87, 174, 20, 125, 136, 171, 168, 68, 175, 74, 165, 71, 134, 139, 48, 27, 166, 77, 146,
        158, 231, 83, 111, 229, 122, 60, 211, 133, 230, 220, 105, 92, 41, 55, 46, 245, 40, 244, 102, 143, 54, 65, 25,
        63, 161, 1, 216, 80, 73, 209, 76, 132, 187, 208, 89, 18, 169, 200, 196, 135, 130, 116, 188, 159, 86, 164, 100,
        109, 198, 173, 186, 3, 64, 52, 217, 226, 250, 124, 123, 5, 202, 38, 147, 118, 126, 255, 82, 85, 212, 207, 206,
        59, 227, 47, 16, 58, 17, 182, 189, 28, 42, 223, 183, 170, 213, 119, 248, 152, 2, 44, 154, 163, 70, 221, 153,
        101, 155, 167, 43, 172, 9, 129, 22, 39, 253, 19, 98, 108, 110, 79, 113, 224, 232, 178, 185, 112, 104, 218,
        246, 97, 228, 251, 34, 242, 193, 238, 210, 144, 12, 191, 179, 162, 241, 81, 51, 145, 235, 249, 14, 239, 107,
        49, 192, 214, 31, 181, 199, 106, 157, 184, 84, 204, 176, 115, 121, 50, 45, 127, 4, 150, 254, 138, 236, 205,
        93, 222, 114, 67, 29, 24, 72, 243, 141, 128, 195, 78, 66, 215, 61, 156, 180,
    ];
    const GRAD: [[i32; 3]; 12] = [
        [1, 1, 0], [-1, 1, 0], [1, -1, 0], [-1, -1, 0], [1, 0, 1], [-1, 0, 1], [1, 0, -1], [-1, 0, -1], [0, 1, 1],
        [0, -1, 1], [0, 1, -1], [0, -1, -1],
    ];
    if !((x.abs() < 1e9) && (y.abs() < 1e9) && (z.abs() < 1e9)) {
        return 0.0;
    }
    let perm = |i: i32| -> i32 { TABLE[(i % 255) as usize] as i32 };
    let skew = (x + y + z) / 3.0;
    let (i, j, k) = ((x + skew).floor(), (y + skew).floor(), (z + skew).floor());
    let unskew = (i + j + k) / 6.0;
    let (x0, y0, z0) = (x - (i - unskew), y - (j - unskew), z - (k - unskew));
    let (o1, o2): ([i32; 3], [i32; 3]) = if x0 >= y0 {
        if y0 >= z0 {
            ([1, 0, 0], [1, 1, 0])
        } else if x0 >= z0 {
            ([1, 0, 0], [1, 0, 1])
        } else {
            ([0, 0, 1], [1, 0, 1])
        }
    } else if y0 < z0 {
        ([0, 0, 1], [0, 1, 1])
    } else if x0 < z0 {
        ([0, 1, 0], [0, 1, 1])
    } else {
        ([0, 1, 0], [1, 1, 0])
    };
    let corner = [[0, 0, 0], o1, o2, [1, 1, 1]];
    let (ii, jj, kk) = (i as i32 & 255, j as i32 & 255, k as i32 & 255);
    let mut sum = 0.0f64;
    for (c, o) in corner.iter().enumerate() {
        let (dx, dy, dz) = (x0 - o[0] as f64 + c as f64 / 6.0, y0 - o[1] as f64 + c as f64 / 6.0, z0 - o[2] as f64 + c as f64 / 6.0);
        let mut w = 0.6 - dx * dx - dy * dy - dz * dz;
        if w <= 0.0 {
            continue;
        }
        let g = &GRAD[(perm(ii + o[0] + perm(jj + o[1] + perm(kk + o[2]))) % 12) as usize];
        w *= w;
        sum += w * w * (g[0] as f64 * dx + g[1] as f64 * dy + g[2] as f64 * dz);
    }
    32.0 * sum
}

pub fn displacement(e: &LayerEffect, t: f32, drift: f64, at: [f32; 2]) -> [f32; 2] {
    if param(e, "style", t, 0.0) < 0.5 {
        let scatter = param(e, "scatter", t, 0.5) as f64 / 100.0;
        let m = param(e, "magnitude", t, 50.0) as f64;
        let x = param(e, "evolution", t, 0.0) as f64 + drift + scatter * at[0] as f64;
        let y = plane(param(e, "seed", t, 0.0), 0) + scatter * at[1] as f64;
        return [
            (m * noise(x, y, false)) as f32,
            (m * noise(x + 57.31, y + 23.17, false)) as f32,
        ];
    }
    let scatter = param(e, "scatter", t, 0.5) as f64;
    let m = param(e, "magnitude", t, 50.0) as f64;
    let seed = param(e, "seed", t, 0.0) as f64;
    let (x, y, z) = (
        scatter * at[0] as f64 / 50.0,
        scatter * at[1] as f64 / 500.0,
        param(e, "evolution", t, 0.0) as f64 + drift,
    );
    [
        (m * simplex3(x + seed * 54623.245, y, z + seed * 49235.3198)) as f32,
        (m * simplex3(x, y + seed * 8723.5647, z + seed * 19337.9404 - 211.671)) as f32,
    ]
}

pub fn toward(degrees: f32, distance: f64) -> [f32; 2] {
    let a = degrees as f64 * TAU / 360.0;
    [(a.cos() * distance) as f32, (a.sin() * distance) as f32]
}

pub fn seconds(l: &SceneLayer, time_ms: f64, shutter_any_time: bool) -> f64 {
    let s = (l.stepped_ms(time_ms) - l.start_time as f64) / 1000.0;
    if shutter_any_time {
        s
    } else {
        s.max(0.0)
    }
}

pub const MOTION_IDS: [&str; 18] = [
    "absent.autoshake",
    "absent.randomdisplace",
    "absent.randomjitter",
    "absent.oscillate",
    "absent.swing",
    "absent.spin",
    "absent.pulsesize",
    "absent.pulseopacity",
    "absent.echo",
    "absent.videofeedback",
    "absent.timequant",
    "absent.shutterblur",
    "absent.motionblur",
    "absent.movealongpath",
    "absent.scaleassist",
    "absent.parenthelper",
    "absent.facetrack",
    "absent.stabilizer",
];

pub fn motion_effect(id: &str) -> bool {
    MOTION_IDS.contains(&id)
}

pub const REPEAT_IDS: [&str; 7] = [
    "absent.repeat",
    "absent.linearrepeat",
    "absent.radialrepeat",
    "absent.gridrepeat",
    "absent.repeatalongpath",
    "absent.scatterfield",
    "absent.scatterrepeat",
];

pub fn repeat_effect(id: &str) -> bool {
    REPEAT_IDS.contains(&id)
}

pub fn apply_motion(l: &SceneLayer, time_ms: f64, p: &mut Placement, from: usize) {
    if l.placed {
        return;
    }
    let t = l.local_time(time_ms);
    let s = seconds(l, time_ms, false);
    let mut repeated = false;
    for (k, e) in l.effects.iter().enumerate() {
        if e.hidden || !e.id.starts_with("absent.") {
            continue;
        }
        let id = &e.id[7..];
        if repeat_effect(&e.id) {
            repeated = true;
            continue;
        }
        if k < from {
            continue;
        }
        match id {
            "autoshake" => {
                let m0 = param(e, "magnitude", t, 50.0);
                if !(m0 == 0.0 && param(e, "zshake", t, 0.0) == 0.0) {
                    let x = integral(e, "frequency", l, s, 2.0) + param(e, "evolution", t, 0.0) as f64;
                    let seed = param(e, "seed", t, 0.0);
                    let m = m0 as f64;
                    let angle = param(e, "angle", t, 45.0);
                    let standard = param(e, "pattern", t, 0.0) > 0.5;
                    let alight = param(e, "style", t, 0.0) > 0.5;
                    let along = if alight {
                        noise(x, seed as f64, false)
                    } else if standard {
                        noise(x, seed as f64, true)
                    } else {
                        noise(x, plane(seed, 0), false)
                    };
                    let (across, depth) = if alight {
                        (
                            noise(x - 12.6135, seed as f64 - 56.9425, false),
                            noise(x, plane(seed, 2), false),
                        )
                    } else if standard {
                        (
                            noise(x + 7.225, seed as f64 - 8.075, true),
                            noise(x + 3.61, seed as f64 + 5.27, true),
                        )
                    } else {
                        (noise(x, plane(seed, 1), false), noise(x, plane(seed, 2), false))
                    };
                    let a1 = toward(angle, m * along);
                    let a2 = toward(angle + 90.0, m * param(e, "slack", t, 0.25) as f64 * across);
                    p.location[0] += a1[0] + a2[0];
                    p.location[1] += a1[1] + a2[1];
                    p.z += (param(e, "zshake", t, 0.0) as f64 * depth) as f32;
                }
            }
            "randomdisplace" => {
                if !repeated {
                    let d = displacement(e, t, integral(e, "speed", l, s, 1.0), p.location);
                    p.location[0] += d[0];
                    p.location[1] += d[1];
                }
            }
            "randomjitter" => {
                let kk = integral(e, "frequency", l, crate::frames::latest_ms(s * 1000.0) / 1000.0, 30.0);
                let k = kk.floor() as i64;
                let seed = mix(((param(e, "seed", t, 0.0) as f64 * 1000.0).round() as u64).wrapping_add(0x51ed27));
                let m = param(e, "magnitude", t, 25.0) as f64;
                let angle = param(e, "angle", t, 45.0);
                let along = (if k & 1 != 0 { -1.0 } else { 1.0 }) * (0.35 + 0.65 * unit(seed, k));
                let a1 = toward(angle, m * along);
                let a2 = toward(
                    angle + 90.0,
                    m * param(e, "slack", t, 0.0) as f64 * (2.0 * unit(seed ^ 1, k) - 1.0),
                );
                p.location[0] += a1[0] + a2[0];
                p.location[1] += a1[1] + a2[1];
                p.z += (param(e, "zjitter", t, 0.0) as f64 * (2.0 * unit(seed ^ 2, k) - 1.0)) as f32;
            }
            "oscillate" => {
                let kind = param(e, "wave", t, 0.0);
                let m = param(e, "magnitude", t, 25.0);
                let angle = param(e, "angle", t, 45.0);
                if m != 0.0 {
                    let c = integral(e, "frequency", l, s, 2.0) + param(e, "phase", t, 0.0) as f64 / 2.0;
                    let direction = param(e, "direction", t, 0.0).round() as i64;
                    let mf = m as f64;
                    if direction == 1 {
                        p.z += (mf * wave(c, kind)) as f32;
                    } else if direction == 2 {
                        let a1 = toward(angle, mf * wave(c + 0.25, kind));
                        let a2 = toward(angle + 90.0, mf * wave(c, kind));
                        p.location[0] += a1[0] + a2[0];
                        p.location[1] += a1[1] + a2[1];
                    } else {
                        let a1 = toward(angle, mf * wave(c, kind));
                        p.location[0] += a1[0];
                        p.location[1] += a1[1];
                    }
                }
            }
            "swing" => {
                let cycles = if param(e, "style", t, 0.0) > 0.5 {
                    param(e, "freq", t, 2.0) as f64 * s
                } else {
                    sum120(e, "freq", l, s, 2.0)
                };
                let w = wave((cycles + param(e, "phase", t, 0.0) as f64) / 2.0, param(e, "wave", t, 0.0));
                let a1 = param(e, "angle1", t, -30.0) as f64;
                let a2 = param(e, "angle2", t, 30.0) as f64;
                p.rotation += ((a1 + a2) / 2.0 + (a2 - a1) / 2.0 * w) as f32;
            }
            "spin" => {
                let v = if param(e, "style", t, 0.0) > 0.5 {
                    sum120(e, "rpm", l, s, 60.0)
                } else {
                    integral(e, "rpm", l, s, 60.0)
                };
                p.rotation += ((6.0 * v) % 360.0) as f32;
            }
            "pulsesize" => {
                let lo = param(e, "shrink", t, 0.9);
                let hi = param(e, "grow", t, 1.1);
                if lo != 1.0 || hi != 1.0 {
                    let style = param(e, "style", t, 0.0);
                    let c = if style > 1.5 {
                        sum120(e, "frequency", l, s, 2.0)
                    } else if style > 0.5 {
                        param(e, "frequency", t, 2.0) as f64 * s
                    } else {
                        integral(e, "frequency", l, s, 2.0)
                    };
                    let w = wave(c + param(e, "phase", t, 0.0) as f64 / 2.0, param(e, "wave", t, 0.0));
                    let k = ((lo + hi) as f64 / 2.0 + (hi - lo) as f64 / 2.0 * w).max(0.0) as f32;
                    p.scale[0] *= k;
                    p.scale[1] *= k;
                }
            }
            "scaleassist" => {
                let s = param(e, "scale", t, 1.0);
                let damp = param(e, "damp", t, 1.0);
                let axis = param(e, "axis", t, 3.0).round() as i64;
                if axis != 1 {
                    p.scale[0] *= s;
                }
                if axis == 1 {
                    p.scale[1] *= s;
                } else if axis == 2 {
                    p.scale[1] *= s * damp;
                } else if axis == 3 {
                    p.scale[1] *= 1.0 - damp * (s - 1.0);
                }
            }
            // facetrack needs media face guides (pending media port).
            _ => {}
        }
    }
}

fn parent_helper(l: &SceneLayer) -> Option<&LayerEffect> {
    if l.placed {
        return None;
    }
    l.effects.iter().find(|e| !e.hidden && e.id == "absent.parenthelper")
}

fn pulled(mode: i64, weight: f32, neutral: f32, parent: f32) -> f32 {
    if mode == 1 {
        neutral
    } else if mode == 2 {
        neutral + (parent - neutral) * weight
    } else {
        parent
    }
}

pub fn parent_terms(l: &SceneLayer, time_ms: f64, parent: &Placement) -> ([f32; 2], f32) {
    let mut scale = parent.scale;
    let mut rotation = parent.rotation;
    let Some(e) = parent_helper(l) else {
        return (scale, rotation);
    };
    let t = l.local_time(time_ms);
    let scale_mode = param(e, "scaleMode", t, 0.0).round() as i64;
    let rotate_mode = param(e, "rotateMode", t, 0.0).round() as i64;
    let scale_weight = param(e, "scaleWeight", t, 1.0);
    let rotate_weight = param(e, "rotateWeight", t, 1.0);
    scale = [
        pulled(scale_mode, scale_weight, 1.0, parent.scale[0]),
        pulled(scale_mode, scale_weight, 1.0, parent.scale[1]),
    ];
    rotation = pulled(rotate_mode, rotate_weight, 0.0, parent.rotation);
    (scale, rotation)
}

pub fn parent_roll(l: &SceneLayer, time_ms: f64, own: &mut Placement, shape_w: f32, shape_h: f32) {
    let Some(e) = parent_helper(l) else { return };
    let t = l.local_time(time_ms);
    let axis = param(e, "autoRotate", t, 0.0).round() as i64;
    if axis != 1 && axis != 2 {
        return;
    }
    let across = (shape_w * own.scale[0]).abs();
    let along = (shape_h * own.scale[1]).abs();
    let narrow = across <= along;
    let radius = across.min(along) / 2.0
        + param(e, "radiusAdjust", t, 0.0) * (if narrow { own.scale[0] } else { own.scale[1] }).abs();
    if !radius.is_finite() || radius.abs() < 1e-3 {
        return;
    }
    let roll = (if axis == 1 { own.location[0] } else { own.location[1] }) / radius * 180.0 / (TAU as f32 / 2.0);
    if roll.is_finite() {
        own.rotation += roll;
    }
}

pub fn motion_opacity(l: &SceneLayer, time_ms: f64) -> f32 {
    let mut opacity = 1.0f32;
    for e in &l.effects {
        if e.hidden || e.id != "absent.pulseopacity" {
            continue;
        }
        let t = l.local_time(time_ms);
        let strength = param(e, "strength", t, 1.0).max(0.0);
        if strength == 0.0 {
            continue;
        }
        let w = wave(
            integral(e, "frequency", l, seconds(l, time_ms, false), 2.0) + param(e, "phase", t, 0.0) as f64 / 2.0,
            param(e, "wave", t, 0.0),
        );
        opacity *= (1.0 - strength * (0.5 - 0.5 * w as f32)).max(0.0);
    }
    opacity
}

pub fn follows_path(l: &SceneLayer) -> bool {
    !l.placed
        && l.effects
            .iter()
            .any(|e| !e.hidden && e.id == "absent.movealongpath")
}

pub fn uses_legacy_path_coordinates(l: &SceneLayer, time_ms: f64) -> bool {
    for e in &l.effects {
        if !e.hidden && e.id == "absent.movealongpath" {
            return param(e, "legacyCoordinates", l.local_time(time_ms), 0.0) >= 0.5;
        }
    }
    false
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::scene::{Anim, AnimKeyframe, Property, SceneLayer};

    fn layer_with(effect: LayerEffect) -> SceneLayer {
        let mut l = SceneLayer::default();
        l.start_time = 0;
        l.end_time = 2000;
        l.effects = vec![effect];
        l
    }

    #[test]
    fn wave_shapes() {
        assert!((wave(0.25, 0.0) - 1.0).abs() < 1e-9);
        assert!((wave(0.0, 1.0) - 0.0).abs() < 1e-9);
        assert!((wave(0.25, 1.0) - 1.0).abs() < 1e-9);
    }

    #[test]
    fn oscillate_moves_location() {
        let mut anim = Anim::default();
        anim.value = vec![2.0];
        let e = LayerEffect {
            id: "absent.oscillate".into(),
            hidden: false,
            locally_applied: false,
            to_children: false,
            owner: 0,
            owner_start: 0,
            props: vec![
                Property { name: "wave".into(), typ: "float".into(), anim: Anim::default(), text: String::new() },
                Property { name: "magnitude".into(), typ: "float".into(), anim: { let mut a = Anim::default(); a.value = vec![10.0]; a }, text: String::new() },
                Property { name: "angle".into(), typ: "float".into(), anim: Anim::default(), text: String::new() },
                Property { name: "frequency".into(), typ: "float".into(), anim, text: String::new() },
            ],
        };
        let l = layer_with(e);
        let mut p = Placement::default();
        apply_motion(&l, 250.0, &mut p, 0);
        // frequency 2 * 0.25s = 0.5 cycles -> sin(2pi*0.5)=0 approx
        assert!(p.location[0].abs() < 1e-4);
    }

    #[test]
    fn integral_constant() {
        let mut anim = Anim::default();
        anim.value = vec![3.0];
        let e = LayerEffect {
            id: "absent.spin".into(),
            hidden: false,
            locally_applied: false,
            to_children: false,
            owner: 0,
            owner_start: 0,
            props: vec![Property { name: "rpm".into(), typ: "float".into(), anim, text: String::new() }],
        };
        let l = layer_with(e.clone());
        let v = integral(&e, "rpm", &l, 2.0, 60.0);
        assert!((v - 6.0).abs() < 1e-9, "{v}");
        assert_eq!(e.value("rpm", 0.5, -1.0), 3.0);
        let _ = AnimKeyframe::default();
    }
}
