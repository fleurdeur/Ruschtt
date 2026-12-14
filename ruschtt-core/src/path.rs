//! Rust path geometry + the `movealongpath` follow logic from
//! `shared/cpp/motion.cpp` (`FollowPath`). Cubic lengths/positions use
//! 32-segment subdivision (Skia's SkPathMeasure integrates analytically;
//! differences are sub-pixel at scene scales and documented here).
//! Contour splitting mirrors SkPathMeasure's per-contour walk.

use crate::camera::Placement;
use crate::scene::SceneLayer;

#[derive(Clone, Copy, Debug, PartialEq)]
pub enum Seg {
    MoveTo([f32; 2]),
    LineTo([f32; 2]),
    CubicTo { c1: [f32; 2], c2: [f32; 2], p: [f32; 2] },
    Close,
}

pub type Contour = Vec<Seg>;

pub fn contours_of(path: &[Seg]) -> Vec<Contour> {
    let mut out: Vec<Contour> = Vec::new();
    for s in path {
        if matches!(s, Seg::MoveTo(_)) || out.is_empty() {
            out.push(Vec::new());
        }
        out.last_mut().unwrap().push(*s);
    }
    out
}

fn cubic_at(p0: [f32; 2], c1: [f32; 2], c2: [f32; 2], p1: [f32; 2], t: f32) -> [f32; 2] {
    let u = 1.0 - t;
    [
        u * u * u * p0[0] + 3.0 * u * u * t * c1[0] + 3.0 * u * t * t * c2[0] + t * t * t * p1[0],
        u * u * u * p0[1] + 3.0 * u * u * t * c1[1] + 3.0 * u * t * t * c2[1] + t * t * t * p1[1],
    ]
}

fn cubic_tangent(p0: [f32; 2], c1: [f32; 2], c2: [f32; 2], p1: [f32; 2], t: f32) -> [f32; 2] {
    let u = 1.0 - t;
    [
        3.0 * u * u * (c1[0] - p0[0]) + 6.0 * u * t * (c2[0] - c1[0]) + 3.0 * t * t * (p1[0] - c2[0]),
        3.0 * u * u * (c1[1] - p0[1]) + 6.0 * u * t * (c2[1] - c1[1]) + 3.0 * t * t * (p1[1] - c2[1]),
    ]
}

const SUBDIV: i32 = 32;

fn contour_points(contour: &[Seg]) -> Vec<[f32; 2]> {
    let mut pts: Vec<[f32; 2]> = Vec::new();
    let mut cur = [0.0f32; 2];
    let mut start = [0.0f32; 2];
    for seg in contour {
        match *seg {
            Seg::MoveTo(p) => {
                cur = p;
                start = p;
                pts.push(p);
            }
            Seg::LineTo(p) => {
                pts.push(p);
                cur = p;
            }
            Seg::CubicTo { c1, c2, p } => {
                for i in 1..=SUBDIV {
                    pts.push(cubic_at(cur, c1, c2, p, i as f32 / SUBDIV as f32));
                }
                cur = p;
            }
            Seg::Close => {
                if cur != start {
                    pts.push(start);
                }
                cur = start;
            }
        }
    }
    pts
}

pub fn contour_length(contour: &[Seg]) -> f64 {
    let pts = contour_points(contour);
    let mut total = 0.0f64;
    for w in pts.windows(2) {
        total += ((w[1][0] - w[0][0]) as f64).hypot((w[1][1] - w[0][1]) as f64);
    }
    total
}

pub fn contour_closed(contour: &[Seg]) -> bool {
    matches!(contour.last(), Some(Seg::Close))
}

/// Position + tangent at distance `d` along one contour (clamped to ends).
pub fn pos_tan(contour: &[Seg], d_in: f64) -> Option<([f32; 2], [f32; 2])> {
    if contour.is_empty() {
        return None;
    }
    let mut d = d_in;
    let mut cur = [0.0f32; 2];
    let mut start = [0.0f32; 2];
    let mut last_tangent = [1.0f32, 0.0];
    for seg in contour {
        match *seg {
            Seg::MoveTo(p) => {
                cur = p;
                start = p;
            }
            Seg::LineTo(p) => {
                let len = ((p[0] - cur[0]) as f64).hypot((p[1] - cur[1]) as f64);
                if d <= len {
                    let t = if len > 0.0 { (d / len) as f32 } else { 0.0 };
                    let pos = [cur[0] + (p[0] - cur[0]) * t, cur[1] + (p[1] - cur[1]) * t];
                    if len > 0.0 {
                        last_tangent = [(p[0] - cur[0]) / len as f32, (p[1] - cur[1]) / len as f32];
                    }
                    return Some((pos, last_tangent));
                }
                d -= len;
                if len > 0.0 {
                    last_tangent = [(p[0] - cur[0]) / len as f32, (p[1] - cur[1]) / len as f32];
                }
                cur = p;
            }
            Seg::CubicTo { c1, c2, p } => {
                let pts: Vec<[f32; 2]> = (0..=SUBDIV).map(|i| cubic_at(cur, c1, c2, p, i as f32 / SUBDIV as f32)).collect();
                let mut seg_len = 0.0f64;
                for w in pts.windows(2) {
                    seg_len += ((w[1][0] - w[0][0]) as f64).hypot((w[1][1] - w[0][1]) as f64);
                }
                if d <= seg_len {
                    let mut acc = 0.0f64;
                    for i in 0..SUBDIV as usize {
                        let a = pts[i];
                        let b = pts[i + 1];
                        let l = ((b[0] - a[0]) as f64).hypot((b[1] - a[1]) as f64);
                        if d <= acc + l {
                            let lt = if l > 0.0 { ((d - acc) / l) as f32 } else { 0.0 };
                            let local_t = (i as f32 + lt) / SUBDIV as f32;
                            let pos = cubic_at(cur, c1, c2, p, local_t);
                            let tan = cubic_tangent(cur, c1, c2, p, local_t);
                            let tl = (tan[0] as f64).hypot(tan[1] as f64);
                            let tan_norm = if tl > 0.0 {
                                [tan[0] / tl as f32, tan[1] / tl as f32]
                            } else {
                                last_tangent
                            };
                            return Some((pos, tan_norm));
                        }
                        acc += l;
                    }
                    return Some((p, last_tangent));
                }
                d -= seg_len;
                cur = p;
            }
            Seg::Close => {
                let len = ((start[0] - cur[0]) as f64).hypot((start[1] - cur[1]) as f64);
                if d <= len {
                    let t = if len > 0.0 { (d / len) as f32 } else { 0.0 };
                    let pos = [cur[0] + (start[0] - cur[0]) * t, cur[1] + (start[1] - cur[1]) * t];
                    if len > 0.0 {
                        last_tangent = [(start[0] - cur[0]) / len as f32, (start[1] - cur[1]) / len as f32];
                    }
                    return Some((pos, last_tangent));
                }
                d -= len;
                cur = start;
            }
        }
    }
    Some((cur, last_tangent))
}

/// Nonzero-winding point-in-path test over flattened contours.
pub fn contains_point(contours: &[Contour], x: f32, y: f32) -> bool {
    let mut winding: i32 = 0;
    for contour in contours {
        let pts = contour_points(contour);
        for w in pts.windows(2) {
            let (x0, y0, x1, y1) = (w[0][0], w[0][1], w[1][0], w[1][1]);
            if y0 <= y {
                if y1 > y && is_left(x0, y0, x1, y1, x, y) > 0.0 {
                    winding += 1;
                }
            } else if y1 <= y && is_left(x0, y0, x1, y1, x, y) < 0.0 {
                winding -= 1;
            }
        }
    }
    winding != 0
}

fn is_left(x0: f32, y0: f32, x1: f32, y1: f32, x: f32, y: f32) -> f32 {
    (x1 - x0) * (y - y0) - (x - x0) * (y1 - y0)
}

/// FollowPath from motion.cpp, over pre-flattened contours.
pub fn follow_path(l: &SceneLayer, time_ms: f64, contours: &[Contour], p: &mut Placement) {
    let Some(e) = l.effects.iter().find(|e| !e.hidden && e.id == "absent.movealongpath") else {
        return;
    };
    let t = l.local_time(time_ms);
    let lengths: Vec<f64> = contours.iter().map(|c| contour_length(c)).collect();
    let total: f64 = lengths.iter().sum();
    if !(total > 0.0) {
        return;
    }
    let mut at = (crate::motion::param(e, "progress", t, 0.0) as f64).clamp(0.0, 1.0) * total;
    let mut contour_idx = 0usize;
    while contour_idx + 1 < lengths.len() && (at > lengths[contour_idx] || !(lengths[contour_idx] > 0.0)) {
        at -= lengths[contour_idx];
        contour_idx += 1;
    }
    let Some((pos, tangent)) = pos_tan(&contours[contour_idx], at) else {
        return;
    };
    let mut out = [tangent[1], -tangent[0]];
    let facing = crate::motion::param(e, "style", t, 0.0) >= 0.5;
    let path_length = total;
    if contour_closed(&contours[contour_idx]) {
        if !facing && contains_point(contours, pos[0] + out[0] * 0.5, pos[1] + out[1] * 0.5) {
            out = [-out[0], -out[1]];
        }
    } else {
        let mut area = 0.0f64;
        let mut prev: Option<[f32; 2]> = None;
        let mut first: Option<[f32; 2]> = None;
        for k in 0..=64 {
            let d = path_length * k as f64 / 64.0;
            let mut rem = d;
            let mut sample: Option<[f32; 2]> = None;
            for (ci, contour) in contours.iter().enumerate() {
                let clen = lengths[ci];
                if rem <= clen || ci == contours.len() - 1 {
                    sample = pos_tan(contour, rem).map(|(p, _)| p);
                    break;
                }
                rem -= clen;
            }
            let Some(q) = sample else { continue };
            if k == 0 {
                first = Some(q);
            } else if let Some(pr) = prev {
                area += pr[0] as f64 * q[1] as f64 - q[0] as f64 * pr[1] as f64;
            }
            prev = Some(q);
        }
        if let (Some(pr), Some(f)) = (prev, first) {
            area += pr[0] as f64 * f[1] as f64 - f[0] as f64 * pr[1] as f64;
        }
        if area < -1e-3 * path_length * path_length {
            out = [-out[0], -out[1]];
        }
    }
    let legacy = crate::motion::param(e, "legacyCoordinates", t, 0.0) >= 0.5;
    let heading = (tangent[1] as f64).atan2(tangent[0] as f64) * 360.0 / 6.283185307179586;
    let mut turn = crate::motion::param(e, "orientation", t, 0.0) as f64;
    if crate::motion::param(e, "rotate", t, 1.0) >= 0.5 {
        turn += heading + if legacy || facing { 180.0 } else { 0.0 };
    }
    let offset = [
        crate::motion::param_at(e, "offset", 0, t, 0.0),
        crate::motion::param_at(e, "offset", 1, t, 0.0),
    ];
    let shift = if legacy || facing {
        offset
    } else {
        crate::camera::rotate2d(turn as f32, offset[0], offset[1])
    };
    let inset = crate::motion::param(e, "inset", t, 0.0);
    let mut moved = *p;
    moved.location = [
        pos[0] + out[0] * inset + shift[0],
        pos[1] + out[1] * inset + shift[1],
    ];
    let effect_index = l.effects.iter().position(|x| std::ptr::eq(x, e)).unwrap_or(0);
    crate::motion::apply_motion(l, time_ms, &mut moved, effect_index + 1);
    p.location = moved.location;
    p.rotation += turn as f32;
}

/// Port of SkPathMeasure::getSegment over all contours for a length window
/// given as fractions of total length (drawing.cpp DrawingProgressPath).
/// Output is polyline-sampled (32 subdivisions per cubic).
pub fn trim_path(path: &[Seg], start_frac: f64, end_frac: f64) -> Vec<Seg> {
    let contours = contours_of(path);
    let lengths: Vec<f64> = contours.iter().map(|c| contour_length(c)).collect();
    let total: f64 = lengths.iter().sum();
    let mut out: Vec<Seg> = Vec::new();
    if !(total > 0.0) || end_frac <= start_frac {
        return out;
    }
    let (win_start, win_end) = (start_frac * total, end_frac * total);
    let mut at = 0.0f64;
    for (ci, contour) in contours.iter().enumerate() {
        let len = lengths[ci];
        let lo = (win_start - at).max(0.0);
        let hi = (win_end - at).min(len);
        if hi > lo {
            let pts = contour_points(contour);
            // Emit sampled points whose arc position falls in [lo, hi].
            let mut acc = 0.0f64;
            let mut started = false;
            let emit = |out: &mut Vec<Seg>, p: [f32; 2], started: &mut bool| {
                if *started {
                    out.push(Seg::LineTo(p));
                } else {
                    out.push(Seg::MoveTo(p));
                    *started = true;
                }
            };
            if let Some((p, _)) = pos_tan(contour, lo) {
                emit(&mut out, p, &mut started);
            }
            for w in pts.windows(2) {
                let seg_len = ((w[1][0] - w[0][0]) as f64).hypot((w[1][1] - w[0][1]) as f64);
                let mid = acc + seg_len / 2.0;
                if mid > lo && mid <= hi {
                    emit(&mut out, w[1], &mut started);
                }
                acc += seg_len;
            }
            if let Some((p, _)) = pos_tan(contour, hi) {
                emit(&mut out, p, &mut started);
            }
            if lo <= 0.0 && hi >= len && contour_closed(contour) {
                out.push(Seg::Close);
            }
        }
        at += len;
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn line_and_cubic_lengths() {
        let line = vec![Seg::MoveTo([0.0, 0.0]), Seg::LineTo([3.0, 4.0])];
        assert!((contour_length(&line) - 5.0).abs() < 1e-6);
        let (pos, tan) = pos_tan(&line, 2.5).unwrap();
        assert_eq!(pos, [1.5, 2.0]);
        assert!((tan[0] - 0.6).abs() < 1e-6 && (tan[1] - 0.8).abs() < 1e-6);
        let cubic = vec![
            Seg::MoveTo([0.0, 0.0]),
            Seg::CubicTo { c1: [0.0, 10.0], c2: [10.0, 10.0], p: [10.0, 0.0] },
        ];
        let len = contour_length(&cubic);
        assert!(len > 14.0 && len < 22.0, "{len}");
        let (end, _) = pos_tan(&cubic, 1e9).unwrap();
        assert_eq!(end, [10.0, 0.0]);
    }

    #[test]
    fn contains_square() {
        let contours = contours_of(&[
            Seg::MoveTo([0.0, 0.0]),
            Seg::LineTo([10.0, 0.0]),
            Seg::LineTo([10.0, 10.0]),
            Seg::LineTo([0.0, 10.0]),
            Seg::Close,
        ]);
        assert!(contains_point(&contours, 5.0, 5.0));
        assert!(!contains_point(&contours, 15.0, 5.0));
    }
}
