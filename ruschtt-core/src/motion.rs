//! Rust port of the motion-effects core of `shared/cpp/motion.cpp`:
//! Param lookup, Integral/Sum120 time integration, simplex/wave helpers,
//! Displacement, ApplyMotion branch set, ParentTerms/ParentRoll and
//! MotionOpacity, FaceTrack, EchoOf/ShutterBlurOf. Path following
//! (SkPathMeasure) lives in path.rs.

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
            "facetrack" => {
                face_track(l, e, t, p);
            }
            _ => {}
        }
    }
}

/// FaceTrack from motion.cpp: anchor a tracked face point at the
/// effect's position fraction of the frame, zooming by size/now.
fn face_track(l: &SceneLayer, e: &LayerEffect, t: f32, p: &mut Placement) {
    let (Some(path), Some(base)) = (find(e, "facepath"), find(e, "facebase")) else {
        return;
    };
    if path.keys.is_empty() || base.value.len() < 3 {
        return;
    }
    let (size, width, height) = (base.value[0], base.value[1], base.value[2]);
    let now = path.get(2, t, size);
    let frame = crate::scene::frame_size();
    if !(size > 0.0) || !(now > 0.0) || width < 1.0 || height < 1.0 || frame.0 <= 0.0 || frame.1 <= 0.0 {
        return;
    }
    let shape = crate::render::shape_path(l, t);
    let Some(bounds) = crate::shapes::bounds_of(&shape) else { return };
    if bounds.2 <= bounds.0 || bounds.3 <= bounds.1 {
        return;
    }
    let media = crate::scene::media_rect(l, bounds, width as i32, height as i32);
    let face = [
        media.0 + path.get(0, t, 0.5) * (media.2 - media.0),
        media.1 + path.get(1, t, 0.5) * (media.3 - media.1),
    ];
    let k = (param(e, "zoom", t, 1.0) * size / now).clamp(0.01, 100.0);
    p.scale[0] *= k;
    p.scale[1] *= k;
    // m = Rotate(p.rotation) * Skew(tan) * Scale(p.scale); offset = m * (face - pivot)
    let (dx, dy) = (face[0] - p.pivot[0], face[1] - p.pivot[1]);
    let (sx, sy) = (dx * p.scale[0], dy * p.scale[1]);
    let (skx, sky) = (l.skew.get(0, t, 0.0).tan(), l.skew.get(1, t, 0.0).tan());
    let (ux, uy) = (sx + skx * sy, sky * sx + sy);
    let rad = p.rotation.to_radians();
    let (ox, oy) = (ux * rad.cos() - uy * rad.sin(), ux * rad.sin() + uy * rad.cos());
    p.location = [
        param_at(e, "position", 0, t, 0.5) * frame.0 - ox,
        param_at(e, "position", 1, t, 0.5) * frame.1 - oy,
    ];
}

#[derive(Clone, Copy, Debug)]
pub struct Echo {
    pub seconds: f64,
    pub alpha: f32,
    pub atop: bool,
    pub standard: bool,
    pub count: i32,
}

/// EchoOf from motion.cpp.
pub fn echo_of(l: &SceneLayer, time_ms: f64) -> Option<Echo> {
    for e in &l.effects {
        if e.hidden || e.id != "absent.echo" {
            continue;
        }
        let t = l.local_time(time_ms);
        let count = param(e, "count", t, 1.0);
        let standard = param(e, "style", t, 0.0) >= 0.5;
        let count_i = if standard { count.round() as i32 } else { (count + 1e-4).floor() as i32 }.clamp(0, 20);
        let echo = Echo {
            standard,
            count: count_i,
            seconds: param(e, "seconds", t, 0.5).clamp(-60.0, 60.0) as f64,
            alpha: param(e, "alpha", t, 1.0).clamp(0.0, 1.0),
            atop: param(e, "mode", t, 1.0) < 0.5,
        };
        return if echo.count > 0 && echo.seconds != 0.0 { Some(echo) } else { None };
    }
    None
}

#[derive(Clone, Copy, Debug)]
pub struct ShutterBlur {
    pub angle: f32,
    pub samples: i32,
    pub adaptive: bool,
    pub any_time: bool,
    pub trailing: bool,
    pub position: bool,
    pub scale: bool,
    pub rotation: bool,
}

impl Default for ShutterBlur {
    fn default() -> Self {
        ShutterBlur { angle: 0.0, samples: 0, adaptive: false, any_time: false, trailing: false, position: true, scale: true, rotation: true }
    }
}

/// ShutterBlurOf from motion.cpp (preview divisor 1 on CPU renderer).
pub fn shutter_blur_of(l: &SceneLayer, time_ms: f64) -> Option<ShutterBlur> {
    for e in &l.effects {
        if e.hidden || (e.id != "absent.shutterblur" && e.id != "absent.motionblur") {
            continue;
        }
        let t = l.local_time(time_ms);
        if e.id == "absent.shutterblur" {
            let angle = param(e, "shutter", t, 180.0).clamp(0.0, 360.0);
            let samples = (param(e, "samples", t, 8.0).round() as i32).clamp(2, 32).max(2);
            return if angle > 0.0 {
                Some(ShutterBlur { angle, samples, ..Default::default() })
            } else {
                None
            };
        }
        let tune = param(e, "tune", t, 1.0).clamp(0.0, 4.0);
        let mut blur = ShutterBlur {
            angle: 360.0 * tune,
            samples: (8.0 * tune).round() as i32,
            adaptive: true,
            any_time: true,
            ..Default::default()
        };
        blur.samples = blur.samples.clamp(8, 32);
        blur.position = param(e, "position", t, 1.0) >= 0.5;
        blur.scale = param(e, "scale", t, 1.0) >= 0.5;
        blur.rotation = param(e, "rotation", t, 1.0) >= 0.5;
        return if tune > 0.0 && (blur.position || blur.scale || blur.rotation) { Some(blur) } else { None };
    }
    None
}

// ---- repeat copies (motion.cpp RepeatCopies family) ---------------------------

#[derive(Clone, Copy, Debug)]
pub struct RepeatCopy {
    pub outer: crate::camera::Mat33,
    pub local: crate::camera::Mat33,
    pub shift_ms: f64,
    pub alpha: f32,
    pub tint: [f32; 4],
    pub tinted: f32,
    /// Blend mode index (scatterfield modes[] order; 0 = src-over).
    pub mode: i32,
    /// Tint mode: 0=src-in, 1=color, 2=hue.
    pub tint_mode: i32,
}

impl Default for RepeatCopy {
    fn default() -> Self {
        RepeatCopy {
            outer: crate::camera::Mat33::identity(),
            local: crate::camera::Mat33::identity(),
            shift_ms: 0.0,
            alpha: 1.0,
            tint: [1.0, 1.0, 1.0, 1.0],
            tinted: 0.0,
            mode: 0,
            tint_mode: 0,
        }
    }
}

fn rgb_to_hsv(c: [f32; 3]) -> [f32; 3] {
    let (r, g, b) = (c[0], c[1], c[2]);
    let max = r.max(g).max(b);
    let min = r.min(g).min(b);
    let d = max - min;
    let h = if d == 0.0 {
        0.0
    } else if max == r {
        (60.0 * (((g - b) / d) % 6.0) + 360.0) % 360.0
    } else if max == g {
        60.0 * ((b - r) / d + 2.0)
    } else {
        60.0 * ((r - g) / d + 4.0)
    };
    let s = if max == 0.0 { 0.0 } else { d / max };
    [h, s, max]
}

fn hsv_to_rgb(hsv: [f32; 3]) -> [f32; 3] {
    let (h, s, v) = (hsv[0], hsv[1], hsv[2]);
    let c = v * s;
    let x = c * (1.0 - ((h / 60.0) % 2.0 - 1.0).abs());
    let m = v - c;
    let (r, g, b) = if h < 60.0 {
        (c, x, 0.0)
    } else if h < 120.0 {
        (x, c, 0.0)
    } else if h < 180.0 {
        (0.0, c, x)
    } else if h < 240.0 {
        (0.0, x, c)
    } else if h < 300.0 {
        (x, 0.0, c)
    } else {
        (c, 0.0, x)
    };
    [r + m, g + m, b + m]
}

fn gradient3(c: [[f32; 4]; 3], u_in: f32, hue: bool) -> [f32; 4] {
    let u = (u_in.clamp(0.0, 1.0)) * 2.0;
    let i = (u as i32).min(1) as usize;
    let f = u - i as f32;
    let (a, b) = (c[i], c[i + 1]);
    if !hue {
        return [lerp(a[0], b[0], f), lerp(a[1], b[1], f), lerp(a[2], b[2], f), 1.0];
    }
    let ha = rgb_to_hsv([a[0], a[1], a[2]]);
    let hb = rgb_to_hsv([b[0], b[1], b[2]]);
    let mut dh = hb[0] - ha[0];
    if dh > 180.0 {
        dh -= 360.0;
    }
    if dh < -180.0 {
        dh += 360.0;
    }
    let mixed = [(ha[0] + dh * f + 360.0) % 360.0, lerp(ha[1], hb[1], f), lerp(ha[2], hb[2], f)];
    let rgb = hsv_to_rgb(mixed);
    [rgb[0], rgb[1], rgb[2], 1.0]
}

/// Scatter field (motion.cpp Scatter): 3D lattice of copies sorted far-to-near.
fn scatterfield(l: &SceneLayer, e: &LayerEffect, t: f32, space: &RepeatSpace, out: &mut Vec<RepeatCopy>) {
    use crate::camera::Mat33;
    let w = space.width.max(1.0);
    let h = space.height.max(1.0);
    let focal = w.max(h);
    let cell = focal * 0.2 * param(e, "scale", t, 1.0).clamp(0.05, 20.0);
    let density = param(e, "density", t, 0.3).clamp(0.0, 1.0);
    let near_z = cell;
    let far_z = (param(e, "amount", t, 15.0).clamp(0.0, 40.0) * cell).max(near_z + 1.0);
    let shift = [param_at(e, "position", 0, t, 0.0), param_at(e, "position", 1, t, 0.0)];
    let depth = param(e, "z", t, 0.0);
    let evolution = param(e, "evolution", t, 0.0);
    let slack = param(e, "slack", t, 1.0).clamp(0.0, 1.0);
    let size = param(e, "size", t, 0.5).max(0.0);
    let size_variance = param(e, "sizeVariance", t, 0.5).clamp(0.0, 1.0);
    let angle = param(e, "angle", t, 0.0);
    let angle_variance = param(e, "angleVariance", t, 0.0).clamp(0.0, 1.0);
    let fade = param(e, "fade", t, 1.0).clamp(0.0, 1.0);
    let alpha_p = param(e, "alpha", t, 1.0).clamp(0.0, 1.0);
    let mode = param(e, "blending", t, 0.0).round().clamp(0.0, 7.0) as i32;
    let coloring = param(e, "coloring", t, 0.0).round() as i32;
    let colours = [
        colour_of(e, "color1", t, [1.0, 0.333, 0.667, 1.0]),
        colour_of(e, "color2", t, [0.333, 0.667, 1.0, 1.0]),
        colour_of(e, "color3", t, [1.0, 0.667, 0.333, 1.0]),
    ];
    let lock_luma = param(e, "lockLuminance", t, 1.0) >= 0.5;
    let lock_sat = param(e, "lockSaturation", t, 0.0) >= 0.5;
    let hue = param(e, "interpolateHue", t, 0.0) >= 0.5;
    let tint_mode = if lock_sat { 2 } else if lock_luma { 1 } else { 0 };
    if !(density > 0.0) || !(alpha_p > 0.0) || !(size > 0.0) {
        return;
    }
    let seed = seed_of(l, e, t, 11);
    let mut found: Vec<(f32, RepeatCopy)> = Vec::new();
    let mut visited = 0usize;
    let z0 = ((near_z + depth) / cell).floor() as i32 - 1;
    let z1 = ((far_z + depth) / cell).ceil() as i32 + 1;
    let margin = (cell + space.radius).min(cell * (1.5 + size * (1.0 + size_variance) * 0.5));
    let mut iz = z0;
    while iz <= z1 && found.len() < 25000 && visited < 1_000_000 {
        let reach = ((iz as f32 + 1.5) * cell - depth) / focal;
        if reach > 0.0 {
            let (hx, hy) = (w / 2.0 * reach + margin, h / 2.0 * reach + margin);
            let x0 = ((shift[0] - hx) / cell).floor() as i32;
            let x1 = ((shift[0] + hx) / cell).ceil() as i32;
            let y0 = ((shift[1] - hy) / cell).floor() as i32;
            let y1 = ((shift[1] + hy) / cell).ceil() as i32;
            let mut iy = y0;
            'iyloop: while iy <= y1 {
                let mut ix = x0;
                while ix <= x1 {
                    visited += 1;
                    if found.len() >= 25000 || visited >= 1_000_000 {
                        break 'iyloop;
                    }
                    let k = mix(seed ^ mix((ix as i64).wrapping_mul(0x9e37) as u64) ^ mix((iy as i64).wrapping_mul(0x85eb) as u64).wrapping_add(7) ^ mix((iz as i64).wrapping_mul(0xc2b2) as u64).wrapping_add(13));
                    if unit(k, 0) < density as f64 {
                        let jitter = |ch: i64| -> f32 {
                            (slack as f64 * (unit(k, ch) - 0.5 + 0.35 * crate::easing::simplex_noise2(evolution as f64 * 0.5 + unit(k, ch + 10) * 97.0, ch as f64 * 3.7, false))) as f32
                        };
                        let z = (iz as f32 + 0.5 + jitter(3)) * cell - depth;
                        if z > near_z && z < far_z {
                            let k3 = focal / z;
                            let world = [(ix as f32 + 0.5 + jitter(1)) * cell - shift[0], (iy as f32 + 0.5 + jitter(2)) * cell - shift[1]];
                            let at = [w / 2.0 + world[0] * k3, h / 2.0 + world[1] * k3];
                            let scale = size * (1.0 + size_variance * (2.0 * unit(k, 4) as f32 - 1.0)).max(0.0) * k3 * cell * 0.5 / space.radius.max(1.0);
                            let reach_out = space.radius * scale;
                            if scale > 0.0 && !(at[0] + reach_out < 0.0 || at[0] - reach_out > w || at[1] + reach_out < 0.0 || at[1] - reach_out > h) {
                                let depth_u = (z - near_z) / (far_z - near_z);
                                let rot_deg = angle + angle_variance * 180.0 * (2.0 * unit(k, 5) as f32 - 1.0);
                                let rot = Mat33 { m: [rot_deg.to_radians().cos(), -rot_deg.to_radians().sin(), 0.0, rot_deg.to_radians().sin(), rot_deg.to_radians().cos(), 0.0, 0.0, 0.0, 1.0] };
                                let outer = Mat33::translate(at[0], at[1])
                                    .mul(&rot)
                                    .mul(&Mat33 { m: [scale, 0.0, 0.0, 0.0, scale, 0.0, 0.0, 0.0, 1.0] })
                                    .mul(&Mat33::translate(-space.anchor[0], -space.anchor[1]));
                                let near_fade = ((z - near_z) / cell).clamp(0.0, 1.0);
                                let a = alpha_p * (1.0 - fade * depth_u) * near_fade * near_fade * (3.0 - 2.0 * near_fade);
                                if a > 0.002 {
                                    let mut c = RepeatCopy { outer, alpha: a, mode, tint_mode, ..Default::default() };
                                    if coloring > 0 {
                                        c.tint = gradient3(colours, if coloring == 1 { unit(k, 6) as f32 } else { depth_u }, hue);
                                        c.tinted = 1.0;
                                        c.tint_mode = tint_mode;
                                    }
                                    found.push((z, c));
                                }
                            }
                        }
                    }
                    ix += 1;
                }
                iy += 1;
            }
        }
        iz += 1;
    }
    found.sort_by(|a, b| b.0.partial_cmp(&a.0).unwrap_or(std::cmp::Ordering::Equal));
    out.extend(found.into_iter().map(|(_, c)| c));
}

#[derive(Clone, Debug)]
pub struct RepeatSpace {
    pub pivot: [f32; 2],
    pub layer: crate::camera::Mat33,
    pub anchor: [f32; 2],
    pub width: f32,
    pub height: f32,
    pub radius: f32,
    pub below: Vec<crate::path::Seg>,
}

pub fn has_repeat(l: &SceneLayer) -> bool {
    l.effects.iter().any(|e| !e.hidden && repeat_effect(&e.id))
}

pub fn repeats_along_path(l: &SceneLayer) -> bool {
    l.effects.iter().any(|e| !e.hidden && e.id == "absent.repeatalongpath")
}

#[derive(Clone, Copy, Default)]
struct Spot {
    at: [f32; 2],
    turn: f32,
    size: f32,
    u: f32,
    grows: bool,
    outer: Option<crate::camera::Mat33>,
}

fn count_of(e: &LayerEffect, t: f32, fallback: f32, most: f32) -> i32 {
    let c = param(e, "count", t, fallback);
    if c.is_finite() {
        c.clamp(0.0, most).round() as i32
    } else {
        0
    }
}

fn along(i: i32, n: i32) -> f32 {
    if n > 1 { i as f32 / (n - 1) as f32 } else { 0.5 }
}

fn eased(kind: i32, x: f32) -> f32 {
    match kind {
        1 => x * x,
        2 => 1.0 - (1.0 - x) * (1.0 - x),
        3 => x * x * (3.0 - 2.0 * x),
        _ => x,
    }
}

fn lerp(a: f32, b: f32, u: f32) -> f32 {
    a + (b - a) * u
}

fn colour_of(e: &LayerEffect, name: &str, t: f32, fallback: [f32; 4]) -> [f32; 4] {
    match find(e, name) {
        Some(a) => [a.get(1, t, fallback[0]), a.get(2, t, fallback[1]), a.get(3, t, fallback[2]), a.get(0, t, fallback[3])],
        None => fallback,
    }
}

fn basic_repeat(e: &LayerEffect, t: f32, out: &mut Vec<RepeatCopy>) {
    use crate::camera::Mat33;
    let n = count_of(e, t, 10.0, 9999.0);
    let mut each = Mat33::translate(param_at(e, "offset", 0, t, 0.0), param_at(e, "offset", 1, t, 0.0));
    let rot = Mat33 { m: [param(e, "angle", t, 0.0).to_radians().cos(), -param(e, "angle", t, 0.0).to_radians().sin(), 0.0, param(e, "angle", t, 0.0).to_radians().sin(), param(e, "angle", t, 0.0).to_radians().cos(), 0.0, 0.0, 0.0, 1.0] };
    each = each.mul(&rot);
    let scale = param(e, "scale", t, 1.0).max(0.0);
    each = each.mul(&Mat33 { m: [scale, 0.0, 0.0, 0.0, scale, 0.0, 0.0, 0.0, 1.0] });
    let alpha = param(e, "alpha", t, 1.0).clamp(0.0, 1.0);
    let step = (param(e, "time", t, 0.0).max(0.0) * 1000.0) as f64;
    let mut copies: Vec<RepeatCopy> = Vec::new();
    let mut m = Mat33::identity();
    for i in 0..n {
        if !m.m.iter().all(|v| v.is_finite()) {
            break;
        }
        copies.push(RepeatCopy {
            local: m,
            shift_ms: -step * i as f64,
            alpha: if n > 1 { lerp(1.0, alpha, i as f32 / (n - 1) as f32) } else { 1.0 },
            ..Default::default()
        });
        m = m.mul(&each);
    }
    if param(e, "style", t, 0.0) >= 0.5 {
        out.extend(copies);
    } else {
        out.extend(copies.into_iter().rev());
    }
}

fn linear_repeat(e: &LayerEffect, t: f32, spots: &mut Vec<Spot>) {
    let n = count_of(e, t, 5.0, 150.0);
    let span = [param_at(e, "position", 0, t, 500.0), param_at(e, "position", 1, t, 0.0)];
    let alight = param(e, "alight", t, 0.0) >= 0.5;
    for i in 0..n {
        let mut s = Spot { size: 1.0, ..Default::default() };
        s.u = along(i, n);
        let from = if param(e, "style", t, 0.0) >= 0.5 { if n > 1 { s.u } else { 0.0 } } else { s.u - 0.5 };
        s.at = [from * span[0], from * span[1]];
        if n == 1 {
            s.u = 0.0;
        }
        if alight {
            s.u = (i as f32 + 1.5) / (n as f32 + 1.0);
        }
        spots.push(s);
    }
}

fn grid_repeat(e: &LayerEffect, t: f32, spots: &mut Vec<Spot>, most: i32) {
    let n = count_of(e, t, 5.0, most as f32);
    let span = [param_at(e, "position", 0, t, 500.0), param_at(e, "position", 1, t, 500.0)];
    let stagger = param(e, "stagger", t, 0.0);
    let corner = param(e, "style", t, 0.0) >= 0.5;
    let alight = param(e, "alight", t, 0.0) >= 0.5;
    let total = n * n;
    for row in 0..n {
        for col in 0..n {
            let mut s = Spot { size: 1.0, ..Default::default() };
            let x = if corner { col as f32 / n as f32 } else { along(col, n) - 0.5 };
            let y = if corner { row as f32 / n as f32 } else { along(row, n) - 0.5 };
            s.at = [x * span[0] + if row % 2 == 1 { stagger } else { 0.0 }, y * span[1]];
            s.u = if alight {
                (row * n + col) as f32 + 1.5
            } else if total > 1 {
                (row * n + col) as f32 / (total - 1) as f32
            } else {
                0.0
            };
            if alight {
                s.u /= (total + 1) as f32;
            }
            spots.push(s);
        }
    }
    let _ = most;
}

fn radial_repeat(e: &LayerEffect, t: f32, spots: &mut Vec<Spot>) {
    let n = count_of(e, t, 8.0, 150.0);
    let radius = param(e, "radius", t, 300.0);
    let orientation = param(e, "orientation", t, 0.0);
    let angle = param(e, "angle", t, 0.0);
    let sweep = param(e, "sweep", t, 360.0);
    let size = param(e, "scale", t, 1.0).max(0.0);
    let round = sweep.abs() >= 360.0 - 1e-3;
    let alight = param(e, "alight", t, 0.0) >= 0.5;
    for i in 0..n {
        let a = if alight {
            angle + (360.0 - sweep) / 2.0 + sweep * i as f32 / n as f32
        } else {
            angle + if n > 1 { sweep * i as f32 / if round { n as f32 } else { (n - 1) as f32 } } else { 0.0 }
        };
        let r = a as f64 * TAU / 360.0;
        let mut s = Spot { size: 1.0, ..Default::default() };
        s.at = [(r.sin() as f32) * radius, (-(r.cos() as f32)) * radius];
        s.turn = a + orientation + if param(e, "style", t, 0.0) >= 0.5 { 180.0 } else { 0.0 };
        s.size = size;
        s.u = if alight { (i as f32 + 1.5) / (n as f32 + 1.0) } else if n > 1 { i as f32 / (n - 1) as f32 } else { 0.0 };
        s.grows = alight;
        spots.push(s);
    }
}

fn scattered_repeat(l: &SceneLayer, e: &LayerEffect, t: f32, spots: &mut Vec<Spot>) {
    let n = count_of(e, t, 20.0, 150.0);
    let radius = param(e, "radius", t, 300.0).max(0.0);
    let evolution = param(e, "evolution", t, 0.0);
    let base = mix(mix((if l.noise_id != 0 { l.noise_id } else { l.id }) as u64) ^ mix((param(e, "scatterSeed", t, 0.0) as f64 * 1000.0).round() as u64 ^ 0x5ca7));
    for i in 0..n {
        let a = TAU * (unit(base, (i * 3) as i64) + evolution as f64 * (unit(base, (i * 3 + 1) as i64) * 2.0 - 1.0));
        let r = radius as f64 * unit(base, (i * 3 + 2) as i64).sqrt();
        let mut s = Spot { size: 1.0, ..Default::default() };
        s.at = [(a.cos() * r) as f32, (a.sin() * r) as f32];
        s.u = if n > 1 { i as f32 / (n - 1) as f32 } else { 0.0 };
        spots.push(s);
    }
}

fn on_path_repeat(e: &LayerEffect, t: f32, space: &RepeatSpace, spots: &mut Vec<Spot>) {
    use crate::camera::Mat33;
    let n = count_of(e, t, 25.0, 150.0);
    if n == 0 {
        return;
    }
    let contours = crate::path::contours_of(&space.below);
    let lengths: Vec<f64> = contours.iter().map(|c| crate::path::contour_length(c)).collect();
    let total: f64 = lengths.iter().sum();
    if !(total > 0.0) {
        spots.push(Spot { size: 1.0, ..Default::default() });
        return;
    }
    let closed = contours.len() == 1 && crate::path::contour_closed(&contours[0]);
    let start = param(e, "start", t, 0.0).clamp(0.0, 1.0);
    let end = param(e, "end", t, 1.0).clamp(0.0, 1.0);
    let phase = param(e, "phase", t, 0.0);
    let span = end - start;
    let ends = param(e, "style", t, 0.0) >= 0.5;
    let spacing = if n > 1 {
        span / if closed && span >= 1.0 - 1e-4 && !ends { n as f32 } else { (n - 1) as f32 }
    } else {
        0.0
    };
    let tangent = param(e, "tangent", t, 0.0) >= 0.5;
    let mut placed: Vec<(f64, f32)> = Vec::new();
    for i in 0..n {
        let mut f = start + phase + spacing * i as f32;
        if closed {
            f -= f.floor();
        } else if f < -1e-4 || f > 1.0 + 1e-4 {
            continue;
        }
        placed.push((f.clamp(0.0, 1.0) as f64 * total, if n > 1 { i as f32 / (n - 1) as f32 } else { 0.0 }));
    }
    placed.sort_by(|a, b| a.0.partial_cmp(&b.0).unwrap_or(std::cmp::Ordering::Equal));
    for &(d, u) in &placed {
        let mut rem = d;
        let mut found: Option<([f32; 2], [f32; 2])> = None;
        for (ci, contour) in contours.iter().enumerate() {
            let clen = lengths[ci];
            if rem <= clen || ci == contours.len() - 1 {
                found = crate::path::pos_tan(contour, rem);
                break;
            }
            rem -= clen;
        }
        if let Some((pos, tan)) = found {
            let mut outer = Mat33::translate(pos[0], pos[1]);
            if tangent {
                let deg = (tan[1] as f64).atan2(tan[0] as f64) * 360.0 / TAU + if ends { -90.0 } else { 0.0 };
                let rot = Mat33 { m: [(deg as f32).to_radians().cos(), -(deg as f32).to_radians().sin(), 0.0, (deg as f32).to_radians().sin(), (deg as f32).to_radians().cos(), 0.0, 0.0, 0.0, 1.0] };
                outer = outer.mul(&rot);
            }
            outer = outer.mul(&Mat33::translate(-space.anchor[0], -space.anchor[1]));
            spots.push(Spot { u, outer: Some(outer), size: 1.0, ..Default::default() });
        }
    }
}

fn ranged(l: &SceneLayer, e: &LayerEffect, t: f32, spots: Vec<Spot>, out: &mut Vec<RepeatCopy>) {
    use crate::camera::Mat33;
    let shift = [param_at(e, "rangePosition", 0, t, 0.0), param_at(e, "rangePosition", 1, t, 0.0)];
    let scale = param(e, "rangeScale", t, 1.0).max(0.0);
    let turn = param(e, "rangeRotation", t, 0.0);
    let opacity = param(e, "rangeOpacity", t, 1.0).clamp(0.0, 1.0);
    let fill = colour_of(e, "fillColor", t, [1.0, 1.0, 1.0, 1.0]);
    let fill_amount = param(e, "fillAmount", t, 0.0).clamp(0.0, 1.0);
    let offset = param(e, "rangeOffset", t, 0.0);
    let start = param(e, "rangeStart", t, 0.0) + offset;
    let end = param(e, "rangeEnd", t, 1.0) + offset;
    let easing = param(e, "easing", t, 0.0).round() as i32;
    let mut spots = spots;
    if param(e, "randomOrder", t, 0.0) >= 0.5 && spots.len() > 1 {
        let seed = seed_of(l, e, t, 9);
        let mut order: Vec<usize> = (0..spots.len()).collect();
        order.sort_by(|&a, &b| unit(seed, a as i64).partial_cmp(&unit(seed, b as i64)).unwrap_or(std::cmp::Ordering::Equal));
        for (k, &idx) in order.iter().enumerate() {
            spots[idx].u = k as f32 / (spots.len() - 1) as f32;
        }
    }
    let delay = param(e, "copyDelay", t, 0.0).clamp(-60.0, 60.0);
    let random_x = param_at(e, "randomPosition", 0, t, 0.0).clamp(0.0, 99999.0);
    let random_y = param_at(e, "randomPosition", 1, t, 0.0).clamp(0.0, 99999.0);
    let random_turn = param(e, "randomRotation", t, 0.0).clamp(0.0, 3600.0);
    let random_scale = param(e, "randomScale", t, 0.0).clamp(0.0, 10.0);
    let random_alpha = param(e, "randomOpacity", t, 0.0).clamp(0.0, 1.0);
    let seed = seed_of(l, e, t, 21);
    if (delay != 0.0 || random_x != 0.0 || random_y != 0.0 || random_turn != 0.0 || random_scale != 0.0 || random_alpha != 0.0) && spots.len() > 256 {
        spots.truncate(256);
    }
    let last_on_top = param(e, "style", t, 0.0) >= 0.5;
    for at in 0..spots.len() {
        let index = if last_on_top { at } else { spots.len() - 1 - at };
        let s = &spots[index];
        let x = if end - start > 1e-6 {
            ((s.u - start) / (end - start)).clamp(0.0, 1.0)
        } else if s.u >= start {
            1.0
        } else {
            0.0
        };
        let w = eased(easing, x);
        let random = |ch: i64| (unit(seed, index as i64 * 5 + ch) * 2.0 - 1.0) as f32;
        let grow = if s.grows { lerp(1.0, scale, w) } else { 1.0 };
        let rot_deg = s.turn + turn * w + random_turn * random(2);
        let rot = Mat33 { m: [rot_deg.to_radians().cos(), -rot_deg.to_radians().sin(), 0.0, rot_deg.to_radians().sin(), rot_deg.to_radians().cos(), 0.0, 0.0, 0.0, 1.0] };
        let k = s.size * lerp(1.0, scale, w) * (1.0 + random_scale * random(3)).max(0.0);
        let local = Mat33::translate(s.at[0] * grow + shift[0] * w + random_x * random(0), s.at[1] * grow + shift[1] * w + random_y * random(1))
            .mul(&rot)
            .mul(&Mat33 { m: [k, 0.0, 0.0, 0.0, k, 0.0, 0.0, 0.0, 1.0] });
        out.push(RepeatCopy {
            outer: s.outer.unwrap_or_else(Mat33::identity),
            local,
            shift_ms: -delay as f64 * 1000.0 * index as f64,
            alpha: (lerp(1.0, opacity, w) + random_alpha * random(4)).clamp(0.0, 1.0),
            tint: fill,
            tinted: fill_amount * w,
            mode: 0,
            tint_mode: 0,
        });
    }
}

/// RepeatCopies from motion.cpp (scatterfield 3D field omitted: falls back
/// to a single copy, documented in MAP.md).
pub fn repeat_copies(l: &SceneLayer, time_ms: f64, space: &RepeatSpace) -> Vec<RepeatCopy> {
    use crate::camera::Mat33;
    let t = l.local_time(time_ms);
    let s = seconds(l, time_ms, false);
    let mut result: Vec<RepeatCopy> = vec![RepeatCopy::default()];
    let mut repeated = false;
    let mut limit: usize = 25000;
    for e in &l.effects {
        if e.hidden {
            continue;
        }
        if e.id == "absent.randomdisplace" {
            if !repeated {
                continue;
            }
            let drift = integral(e, "speed", l, s, 1.0);
            for c in result.iter_mut() {
                let m = c.outer.mul(&space.layer).mul(&c.local);
                let at = m.map_point(space.pivot[0], space.pivot[1]);
                let d = displacement(e, t, drift, at);
                c.outer = Mat33::translate(d[0], d[1]).mul(&c.outer);
            }
            continue;
        }
        if !repeat_effect(&e.id) {
            continue;
        }
        repeated = true;
        for key in ["copyDelay", "randomRotation", "randomScale", "randomOpacity"] {
            if param(e, key, t, 0.0) != 0.0 {
                limit = 256;
            }
        }
        if param_at(e, "randomPosition", 0, t, 0.0) != 0.0 || param_at(e, "randomPosition", 1, t, 0.0) != 0.0 {
            limit = 256;
        }
        let id = &e.id[7..];
        let mut made: Vec<RepeatCopy> = Vec::new();
        match id {
            "repeat" => basic_repeat(e, t, &mut made),
            "scatterfield" => {
                scatterfield(l, e, t, &space.clone(), &mut made);
            }
            _ => {
                let mut spots: Vec<Spot> = Vec::new();
                match id {
                    "linearrepeat" => linear_repeat(e, t, &mut spots),
                    "gridrepeat" => grid_repeat(e, t, &mut spots, if limit == 256 { 16 } else { 150 }),
                    "radialrepeat" => radial_repeat(e, t, &mut spots),
                    "scatterrepeat" => scattered_repeat(l, e, t, &mut spots),
                    _ => on_path_repeat(e, t, space, &mut spots),
                }
                ranged(l, e, t, spots, &mut made);
            }
        }
        let mut next: Vec<RepeatCopy> = Vec::new();
        'outer: for m in &made {
            if next.len() >= limit {
                break;
            }
            for r in &result {
                if next.len() >= limit {
                    break 'outer;
                }
                let mut c = r.clone();
                c.outer = m.outer.mul(&r.outer);
                c.local = m.local.mul(&r.local);
                if !c.outer.m.iter().all(|v| v.is_finite()) || !c.local.m.iter().all(|v| v.is_finite()) {
                    continue;
                }
                c.shift_ms = r.shift_ms + m.shift_ms;
                c.alpha = r.alpha * m.alpha;
                if m.tinted > r.tinted {
                    c.tint = m.tint;
                    c.tinted = m.tinted;
                    c.tint_mode = m.tint_mode;
                }
                if m.mode != 0 {
                    c.mode = m.mode;
                }
                next.push(c);
            }
        }
        result = next;
    }
    result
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
