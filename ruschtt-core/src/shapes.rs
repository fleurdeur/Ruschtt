//! Rust port of `shared/cpp/shapes.cpp`: parametric shape generators and
//! the named outline catalogue, over `path::Seg` contours.
//!
//! Differences vs Skia: boolean path ops (unite/difference/intersect) are
//! approximated by contour concatenation, filled even-odd (the fill rule
//! `MakeOutline` sets); overlapping unions may show seams at overlaps.
//! `Fitted` bounds use flattened cubics instead of Skia tight bounds.

use crate::path::Seg;

pub const K_PI: f32 = 3.14159265;
pub const K_KAPPA: f32 = 0.5522848;
const K_SMOOTH: f32 = 0.99939;
pub const K_MAX_SIZE: f32 = 100000.0;

pub type Pt = [f32; 2];

fn add(a: Pt, b: Pt) -> Pt { [a[0] + b[0], a[1] + b[1]] }
fn sub(a: Pt, b: Pt) -> Pt { [a[0] - b[0], a[1] - b[1]] }
fn mul(a: Pt, s: f32) -> Pt { [a[0] * s, a[1] * s] }
fn dot(a: Pt, b: Pt) -> f32 { a[0] * b[0] + a[1] * b[1] }
fn cross(a: Pt, b: Pt) -> f32 { a[0] * b[1] - a[1] * b[0] }
fn len(a: Pt) -> f32 { dot(a, a).sqrt() }
fn norm(mut a: Pt) -> Pt {
    let l = len(a);
    if l > 0.0 { a[0] /= l; a[1] /= l; }
    a
}
fn set_len(a: Pt, l: f32) -> Pt { mul(norm(a), l) }

/// Mirror of shapes.cpp `Params`: value lookup by (name, component index).
pub struct Params<'a> {
    pub get: &'a dyn Fn(&str, i32, f32) -> f32,
}

impl<'a> Params<'a> {
    pub fn new(get: &'a dyn Fn(&str, i32, f32) -> f32) -> Params<'a> {
        Params { get }
    }
    pub fn num(&self, name: &str, fallback: f32) -> f32 {
        self.num_i(name, fallback, 0)
    }
    pub fn num_i(&self, name: &str, fallback: f32, i: i32) -> f32 {
        let v = (self.get)(name, i, fallback);
        if v.is_finite() { v } else { fallback }
    }
    pub fn point(&self, name: &str, x: f32, y: f32) -> Pt {
        [self.num_i(name, x, 0), self.num_i(name, y, 1)]
    }
    pub fn count(&self, name: &str, fallback: f32) -> i32 {
        self.count_range(name, fallback, 3.0, 360.0)
    }
    pub fn count_range(&self, name: &str, fallback: f32, lo: f32, hi: f32) -> i32 {
        self.num(name, fallback).round().clamp(lo, hi) as i32
    }
    pub fn part(&self, name: &str, fallback: f32, lo: f32, hi: f32) -> f32 {
        self.num(name, fallback).clamp(lo, hi) / 100.0
    }
    pub fn on(&self, name: &str, fallback: bool) -> bool {
        self.num(name, if fallback { 1.0 } else { 0.0 }) > 0.5
    }
}

pub fn on_ellipse(centre: Pt, rx: f32, ry: f32, degrees: f32) -> Pt {
    let a = degrees * K_PI / 180.0;
    [centre[0] + rx * a.cos(), centre[1] - ry * a.sin()]
}

pub fn polar(radius: f32, degrees: f32) -> Pt {
    on_ellipse([0.0, 0.0], radius, radius, degrees)
}

/// Append an elliptical arc (cubic segments as in shapes.cpp ArcTo).
pub fn arc_to(path: &mut Vec<Seg>, centre: Pt, rx: f32, ry: f32, from: f32, sweep: f32) {
    let n = ((sweep.abs() / 90.0).ceil() as i32).max(1);
    let step = sweep / n as f32;
    let k = 4.0 / 3.0 * (step * K_PI / 720.0).tan();
    for i in 0..n {
        let d0 = from + step * i as f32;
        let d1 = d0 + step;
        let (a0, a1) = (d0 * K_PI / 180.0, d1 * K_PI / 180.0);
        let p0 = on_ellipse(centre, rx, ry, d0);
        let p3 = on_ellipse(centre, rx, ry, d1);
        path.push(Seg::CubicTo {
            c1: [p0[0] - k * rx * a0.sin(), p0[1] - k * ry * a0.cos()],
            c2: [p3[0] + k * rx * a1.sin(), p3[1] + k * ry * a1.cos()],
            p: p3,
        });
    }
}

pub fn polygon(points: &[Pt], closed: bool) -> Vec<Seg> {
    let mut out = Vec::new();
    for (i, p) in points.iter().enumerate() {
        out.push(if i == 0 { Seg::MoveTo(*p) } else { Seg::LineTo(*p) });
    }
    if closed && !points.is_empty() {
        out.push(Seg::Close);
    }
    out
}

pub fn points_param(p: &Params, defaults: &[Pt]) -> Vec<Seg> {
    const NAMES: [&str; 5] = ["p1", "p2", "p3", "p4", "p5"];
    let mut out = Vec::new();
    for (i, d) in defaults.iter().enumerate() {
        let pt = if i < 5 { p.point(NAMES[i], d[0], d[1]) } else { *d };
        out.push(if i == 0 { Seg::MoveTo(pt) } else { Seg::LineTo(pt) });
    }
    if p.num("closed", 1.0) != 0.0 {
        out.push(Seg::Close);
    }
    out
}

pub fn corners(corners: i32, radius0: f32, radius1: f32, offset: f32) -> Vec<Seg> {
    let mut out = vec![Seg::MoveTo(polar(radius0, 90.0 + offset))];
    for k in 1..corners {
        let r = if k % 2 == 1 { radius1 } else { radius0 };
        out.push(Seg::LineTo(polar(r, 90.0 + offset + k as f32 * 360.0 / corners as f32)));
    }
    out.push(Seg::Close);
    out
}

pub fn multifoil(points: i32, outer: f32, inner: f32, offset: f32) -> Vec<Seg> {
    let half = 180.0 / points as f32;
    let handle = inner * K_PI / points as f32;
    let mut out = vec![Seg::MoveTo(polar(inner, 90.0 + offset - half))];
    for k in 0..points {
        let a = 90.0 + offset + k as f32 * 2.0 * half;
        let tip = polar(outer, a);
        let before = polar(inner, a - half);
        let after = polar(inner, a + half);
        let along = polar(handle, a + 90.0);
        out.push(Seg::CubicTo { c1: before, c2: sub(tip, along), p: tip });
        out.push(Seg::CubicTo { c1: add(tip, along), c2: after, p: after });
    }
    out.push(Seg::Close);
    out
}

pub fn clockwise_sweep(start: f32, end: f32) -> f32 {
    let sweep = (start - end) % 360.0;
    if sweep > 0.0 { sweep } else { sweep + 360.0 }
}

pub fn moon(radius: f32, offset: f32) -> Vec<Seg> {
    let cut = (1.0 - offset / 500.0).clamp(-1.0, 1.0) * radius;
    let mut out = vec![Seg::MoveTo([0.0, -radius])];
    arc_to(&mut out, [0.0, 0.0], radius, radius, 90.0, 180.0);
    arc_to(&mut out, [0.0, 0.0], cut, radius, 270.0, -180.0);
    out.push(Seg::Close);
    out
}

pub fn teardrop(radius: f32, tail: f32, squeeze: f32, tip_half: f32) -> Vec<Seg> {
    let s = squeeze.max(0.01);
    let (cx, cy, tx) = (radius / s, -tail / s, tip_half);
    let mut out = vec![
        Seg::MoveTo([radius, 0.0]),
        Seg::CubicTo { c1: [radius, -K_KAPPA * radius], c2: [cx, cy], p: [tx, -tail] },
        Seg::LineTo([-tx, -tail]),
        Seg::CubicTo { c1: [-cx, cy], c2: [-radius, -K_KAPPA * radius], p: [-radius, 0.0] },
    ];
    arc_to(&mut out, [0.0, 0.0], radius, radius, 180.0, 180.0);
    out.push(Seg::Close);
    out
}

fn rounded_box<F: FnMut(&mut Vec<Seg>, i32, Pt, Pt, f32)>(w: f32, h: f32, radius: f32, mut edge: F) -> Vec<Seg> {
    let r = radius.clamp(0.0, w.min(h));
    let starts: [Pt; 4] = [[-w + r, -h], [w, -h + r], [w - r, h], [-w, h - r]];
    let dirs: [Pt; 4] = [[1.0, 0.0], [0.0, 1.0], [-1.0, 0.0], [0.0, -1.0]];
    let mut out = vec![Seg::MoveTo(starts[0])];
    for i in 0..4 {
        let along = dirs[i];
        let inward: Pt = [-along[1], along[0]];
        let length = 2.0 * ((if i % 2 == 1 { h } else { w }) - r);
        edge(&mut out, i as i32, starts[i], along, length);
        let end = add(starts[i], mul(along, length));
        out.push(Seg::LineTo(end));
        let c = add(end, mul(inward, r));
        arc_to(&mut out, c, r, r, 90.0 - 90.0 * i as f32, -90.0);
    }
    out.push(Seg::Close);
    out
}

pub fn callout(w: f32, h: f32, radius: f32, tip: Pt, tail_width: f32) -> Vec<Seg> {
    let (ax, ay) = (tip[0].abs(), tip[1].abs());
    let mut side = -1i32;
    if ax > w || ay > h {
        side = if ay * w >= ax * h {
            if tip[1] > 0.0 { 2 } else { 0 }
        } else if tip[0] > 0.0 { 1 } else { 3 };
    }
    rounded_box(w, h, radius, |out, i, from, along, length| {
        if i != side {
            return;
        }
        let base = tail_width.clamp(0.0, length);
        let mid = add(from, mul(along, length / 2.0));
        let start = if dot(sub(tip, mid), along) < 0.0 { 0.0 } else { length - base };
        out.push(Seg::LineTo(add(from, mul(along, start))));
        out.push(Seg::LineTo(tip));
        out.push(Seg::LineTo(add(from, mul(along, start + base))));
    })
}

pub fn stamp(w: f32, h: f32, radius: f32, size: f32, spacing: f32) -> Vec<Seg> {
    rounded_box(w, h, radius, |out, _i, from, along, length| {
        let fit = if size > 0.0 && size + spacing > 0.0 { (length - spacing) / (size + spacing) } else { 0.0 };
        let count = if fit >= 1.0 { fit.min(512.0) as i32 } else { 0 };
        if count <= 0 {
            return;
        }
        let gap = (length - count as f32 * size) / (count as f32 + 1.0);
        let inward: Pt = [-along[1], along[0]];
        let handle = mul(along, K_KAPPA * size / 2.0);
        for k in 0..count {
            let inp = add(from, mul(along, gap + k as f32 * (size + gap)));
            let out_p = add(inp, mul(along, size));
            let bottom = add(inp, mul(add(along, inward), size / 2.0));
            out.push(Seg::LineTo(inp));
            out.push(Seg::CubicTo { c1: inp, c2: sub(bottom, handle), p: bottom });
            out.push(Seg::CubicTo { c1: add(bottom, handle), c2: out_p, p: out_p });
        }
    })
}

pub fn arrow(start: Pt, end: Pt, half: f32, head_half: f32, head_length: f32) -> Vec<Seg> {
    let dir0 = sub(end, start);
    if len(dir0) == 0.0 {
        return Vec::new();
    }
    let dir = norm(dir0);
    let n: Pt = [-dir[1], dir[0]];
    if head_length <= 0.0 {
        return polygon(&[add(start, mul(n, half)), add(end, mul(n, half)), sub(end, mul(n, half)), sub(start, mul(n, half))], true);
    }
    let neck = sub(end, mul(dir, head_length.min(len(dir0))));
    polygon(&[
        add(start, mul(n, half)),
        add(neck, mul(n, half)),
        add(neck, mul(n, head_half)),
        end,
        sub(neck, mul(n, head_half)),
        sub(neck, mul(n, half)),
        sub(start, mul(n, half)),
    ], true)
}

pub fn oval(cx: f32, cy: f32, rx: f32, ry: f32) -> Vec<Seg> {
    let mut out = vec![Seg::MoveTo([cx + rx, cy])];
    arc_to(&mut out, [cx, cy], rx, ry, 0.0, -360.0);
    out.push(Seg::Close);
    out
}

pub fn rect_path(left: f32, top: f32, right: f32, bottom: f32) -> Vec<Seg> {
    polygon(&[[left, top], [right, top], [right, bottom], [left, bottom]], true)
}

pub fn rounded_rect(left: f32, top: f32, right: f32, bottom: f32, radius: f32) -> Vec<Seg> {
    let r = radius.clamp(0.0, ((right - left) / 2.0).min((bottom - top) / 2.0).max(0.0));
    let (mut out, cx, cy) = (vec![Seg::MoveTo([left + r, top])], 0.0f32, 0.0f32);
    let _ = (cx, cy);
    out.push(Seg::LineTo([right - r, top]));
    arc_to(&mut out, [right - r, top + r], r, r, 90.0, -90.0);
    out.push(Seg::LineTo([right, bottom - r]));
    arc_to(&mut out, [right - r, bottom - r], r, r, 0.0, -90.0);
    out.push(Seg::LineTo([left + r, bottom]));
    arc_to(&mut out, [left + r, bottom - r], r, r, -90.0, -90.0);
    out.push(Seg::LineTo([left, top + r]));
    arc_to(&mut out, [left + r, top + r], r, r, 180.0, -90.0);
    out.push(Seg::Close);
    out
}

/// Concatenate contours (Skia `Join`; boolean ops approximated, see module docs).
pub fn join(parts: &[Vec<Seg>]) -> Vec<Seg> {
    let mut out = Vec::new();
    for p in parts {
        out.extend(p.iter().copied());
    }
    out
}

/// Transform all points by translate(-cx,-cy) then scale(sx,sy) about origin.
pub fn map_points(path: &[Seg], from_center: Pt, sx: f32, sy: f32) -> Vec<Seg> {
    let t = |p: Pt| [(p[0] - from_center[0]) * sx, (p[1] - from_center[1]) * sy];
    path.iter()
        .map(|s| match *s {
            Seg::MoveTo(p) => Seg::MoveTo(t(p)),
            Seg::LineTo(p) => Seg::LineTo(t(p)),
            Seg::CubicTo { c1, c2, p } => Seg::CubicTo { c1: t(c1), c2: t(c2), p: t(p) },
            Seg::Close => Seg::Close,
        })
        .collect()
}

pub fn bounds_of(path: &[Seg]) -> Option<(f32, f32, f32, f32)> {
    let mut b: Option<(f32, f32, f32, f32)> = None;
    let mut push = |p: Pt, b: &mut Option<(f32, f32, f32, f32)>| match b {
        None => *b = Some((p[0], p[1], p[0], p[1])),
        Some(bb) => {
            bb.0 = bb.0.min(p[0]);
            bb.1 = bb.1.min(p[1]);
            bb.2 = bb.2.max(p[0]);
            bb.3 = bb.3.max(p[1]);
        }
    };
    let mut cur: Pt = [0.0, 0.0];
    for s in path {
        match *s {
            Seg::MoveTo(p) | Seg::LineTo(p) => {
                push(p, &mut b);
                cur = p;
            }
            Seg::CubicTo { c1, c2, p } => {
                for i in 1..=16 {
                    let t = i as f32 / 16.0;
                    let u = 1.0 - t;
                    push([
                        u * u * u * cur[0] + 3.0 * u * u * t * c1[0] + 3.0 * u * t * t * c2[0] + t * t * t * p[0],
                        u * u * u * cur[1] + 3.0 * u * u * t * c1[1] + 3.0 * u * t * t * c2[1] + t * t * t * p[1],
                    ], &mut b);
                }
                cur = p;
            }
            Seg::Close => {}
        }
    }
    b
}

/// Fitted: scale tight bounds to 2w x 2h centred at origin.
pub fn fitted(design: &[Seg], w: f32, h: f32) -> Vec<Seg> {
    let Some(b) = bounds_of(design) else { return Vec::new() };
    let (bw, bh) = (b.2 - b.0, b.3 - b.1);
    if !(bw > 0.0 && bh > 0.0) {
        return Vec::new();
    }
    map_points(design, [(b.0 + b.2) / 2.0, (b.1 + b.3) / 2.0], 2.0 * w / bw, 2.0 * h / bh)
}

pub fn mapped(design: &[Seg], from: (f32, f32, f32, f32), w: f32, h: f32) -> Vec<Seg> {
    let (bw, bh) = (from.2 - from.0, from.3 - from.1);
    map_points(design, [(from.0 + from.2) / 2.0, (from.1 + from.3) / 2.0], 2.0 * w / bw, 2.0 * h / bh)
}

pub fn regular(corners: i32, outer: f32, inner: f32, start: f32) -> Vec<Seg> {
    let mut out = vec![Seg::MoveTo(polar(outer, start))];
    for k in 1..corners {
        let r = if k % 2 == 1 { inner } else { outer };
        out.push(Seg::LineTo(polar(r, start + k as f32 * 360.0 / corners as f32)));
    }
    out.push(Seg::Close);
    out
}

/// One cubic/line segment as in shapes.cpp `Bend`.
#[derive(Clone, Copy, Debug)]
pub struct Bend {
    pub p0: Pt,
    pub c1: Pt,
    pub c2: Pt,
    pub p3: Pt,
    pub line: bool,
}

impl Bend {
    pub fn straight(a: Pt, b: Pt) -> Bend {
        Bend {
            p0: a,
            c1: add(a, mul(sub(b, a), 1.0 / 3.0)),
            c2: add(a, mul(sub(b, a), 2.0 / 3.0)),
            p3: b,
            line: true,
        }
    }
    pub fn at_t(&self, t: f32) -> Pt {
        let u = 1.0 - t;
        add(
            add(mul(self.p0, u * u * u), mul(self.c1, 3.0 * u * u * t)),
            add(mul(self.c2, 3.0 * u * t * t), mul(self.p3, t * t * t)),
        )
    }
    pub fn direction(&self, t: f32) -> Pt {
        let u = 1.0 - t;
        let d = if self.line {
            sub(self.p3, self.p0)
        } else {
            add(add(mul(sub(self.c1, self.p0), u * u), mul(sub(self.c2, self.c1), 2.0 * u * t)), mul(sub(self.p3, self.c2), t * t))
        };
        if len(d) > 0.0 {
            return norm(d);
        }
        let cands = [if t < 0.5 { sub(self.c2, self.p0) } else { sub(self.p3, self.c1) }, sub(self.p3, self.p0)];
        for v in cands {
            if len(v) > 0.0 {
                return norm(v);
            }
        }
        [0.0, 0.0]
    }
    pub fn length(&self) -> f32 {
        if self.line {
            return len(sub(self.p3, self.p0));
        }
        let mut sum = 0.0;
        let mut last = self.p0;
        for i in 1..=16 {
            let next = self.at_t(i as f32 / 16.0);
            sum += len(sub(next, last));
            last = next;
        }
        sum
    }
    pub fn at_dist(&self, distance: f32, from_end: bool) -> f32 {
        let total = self.length();
        if !(total > 0.0) {
            return if from_end { 1.0 } else { 0.0 };
        }
        let want = if from_end { total - distance } else { distance };
        let want = want.clamp(0.0, total);
        if self.line {
            return want / total;
        }
        let mut sum = 0.0;
        let mut last = self.p0;
        for i in 1..=16 {
            let next = self.at_t(i as f32 / 16.0);
            let step = len(sub(next, last));
            if sum + step >= want {
                return ((i - 1) as f32 + if step > 0.0 { (want - sum) / step } else { 0.0 }) / 16.0;
            }
            sum += step;
            last = next;
        }
        1.0
    }
    pub fn part(&self, t0: f32, t1: f32) -> Bend {
        if self.line {
            return Bend::straight(
                add(self.p0, mul(sub(self.p3, self.p0), t0)),
                add(self.p0, mul(sub(self.p3, self.p0), t1)),
            );
        }
        fn split(b: &Bend, t: f32, left: bool) -> Bend {
            let lerp = |a: Pt, c: Pt| add(a, mul(sub(c, a), t));
            let (a, m, c) = (lerp(b.p0, b.c1), lerp(b.c1, b.c2), lerp(b.c2, b.p3));
            let (d, e) = (lerp(a, m), lerp(m, c));
            let f = lerp(d, e);
            if left { Bend { p0: b.p0, c1: a, c2: d, p3: f, line: false } } else { Bend { p0: f, c1: e, c2: c, p3: b.p3, line: false } }
        }
        let right = if t0 > 0.0 { split(self, t0, false) } else { *self };
        if t1 < 1.0 {
            split(&right, if t0 < 1.0 { (t1 - t0) / (1.0 - t0) } else { 0.0 }, true)
        } else {
            right
        }
    }
}

fn round_contour(bends_in: Vec<Bend>, closed: bool, radius: f32, out: &mut Vec<Seg>) {
    let mut bends: Vec<Bend> = bends_in.into_iter().filter(|b| b.length() >= 1e-4).collect();
    let n = bends.len();
    if n == 0 {
        return;
    }
    let lengths: Vec<f32> = bends.iter().map(|b| b.length()).collect();
    let mut cut = vec![0.0f32; n];
    let start_i = if closed { 0 } else { 1 };
    for i in start_i..n {
        let before = (i + n - 1) % n;
        if before == i || dot(bends[before].direction(1.0), bends[i].direction(0.0)) > K_SMOOTH {
            continue;
        }
        cut[i] = radius.min(lengths[before] / 2.0).min(lengths[i] / 2.0);
    }
    let (mut from, mut to) = (vec![0.0f32; n], vec![1.0f32; n]);
    let mut kept: Vec<Bend> = Vec::with_capacity(n);
    for i in 0..n {
        let end = if closed || i + 1 < n { cut[(i + 1) % n] } else { 0.0 };
        if cut[i] > 0.0 {
            from[i] = bends[i].at_dist(cut[i], false);
        }
        if end > 0.0 {
            to[i] = bends[i].at_dist(end, true);
        }
        kept.push(bends[i].part(from[i], to[i].max(from[i])));
    }
    let corner = |out: &mut Vec<Seg>, i: usize, kept: &[Bend], bends: &[Bend], from: &[f32], to: &[f32], cut: &[f32]| {
        let before = (i + n - 1) % n;
        let handle = cut[i] * 2.0 / 3.0;
        out.push(Seg::CubicTo {
            c1: add(kept[before].p3, mul(bends[before].direction(to[before]), handle)),
            c2: sub(kept[i].p0, mul(bends[i].direction(from[i]), handle)),
            p: kept[i].p0,
        });
    };
    out.push(Seg::MoveTo(kept[0].p0));
    for i in 0..n {
        if i > 0 && cut[i] > 0.0 {
            corner(out, i, &kept, &bends, &from, &to, &cut);
        }
        if kept[i].line {
            out.push(Seg::LineTo(kept[i].p3));
        } else {
            out.push(Seg::CubicTo { c1: kept[i].c1, c2: kept[i].c2, p: kept[i].p3 });
        }
    }
    let _ = &bends;
    if closed {
        if cut[0] > 0.0 {
            corner(out, 0, &kept, &bends, &from, &to, &cut);
        }
        out.push(Seg::Close);
    }
}

/// RoundCorners from shapes.cpp over Seg contours.
pub fn round_corners(path: &[Seg], radius_in: f32) -> Vec<Seg> {
    if !(radius_in > 0.0) || path.is_empty() {
        return path.to_vec();
    }
    let radius = radius_in.min(K_MAX_SIZE);
    let mut out: Vec<Seg> = Vec::new();
    let mut bends: Vec<Bend> = Vec::new();
    let (mut start, mut pen): (Pt, Pt) = ([0.0, 0.0], [0.0, 0.0]);
    let mut finish = |bends: &mut Vec<Bend>, pen: Pt, start: Pt, closed: bool, out: &mut Vec<Seg>| {
        if closed && len(sub(pen, start)) > 1e-4 {
            bends.push(Bend::straight(pen, start));
        }
        if !bends.is_empty() {
            round_contour(std::mem::take(bends), closed, radius, out);
        }
    };
    for s in path {
        match *s {
            Seg::MoveTo(p) => {
                finish(&mut bends, pen, start, false, &mut out);
                start = p;
                pen = p;
            }
            Seg::CubicTo { c1, c2, p } => {
                bends.push(Bend { p0: pen, c1, c2, p3: p, line: false });
                pen = p;
            }
            Seg::Close => {
                finish(&mut bends, pen, start, true, &mut out);
                pen = start;
            }
            Seg::LineTo(p) => {
                bends.push(Bend::straight(pen, p));
                pen = p;
            }
        }
    }
    finish(&mut bends, pen, start, false, &mut out);
    out
}

/// Minimal SVG path parser (M,L,H,V,C,S,Q,T,A,Z; absolute + relative),
/// replacing SkParsePath::FromSVGString for the design strings in shapes.cpp.
pub fn parse_svg_path(d: &str) -> Vec<Seg> {
    let toks = svg_tokens(d);
    let mut out: Vec<Seg> = Vec::new();
    let mut i = 0usize;
    let mut cur: Pt = [0.0, 0.0];
    let mut start: Pt = [0.0, 0.0];
    let mut prev_cubic: Option<Pt> = None;
    let mut prev_quad: Option<Pt> = None;
    let mut cmd = 'M';
    let num = |i: &mut usize, toks: &[SvgTok]| -> f32 {
        match toks.get(*i) {
            Some(SvgTok::Num(v)) => {
                *i += 1;
                *v
            }
            _ => 0.0,
        }
    };
    let has_num = |i: usize, toks: &[SvgTok]| matches!(toks.get(i), Some(SvgTok::Num(_)));
    while i < toks.len() {
        if let Some(SvgTok::Cmd(c)) = toks.get(i) {
            cmd = *c;
            i += 1;
            if cmd == 'Z' || cmd == 'z' {
                out.push(Seg::Close);
                cur = start;
                prev_cubic = None;
                prev_quad = None;
                continue;
            }
        }
        if !has_num(i, &toks) {
            break;
        }
        let rel = cmd.is_lowercase();
        let base = if rel { cur } else { [0.0, 0.0] };
        match cmd.to_ascii_uppercase() {
            'M' => {
                let p = add(base, [num(&mut i, &toks), num(&mut i, &toks)]);
                out.push(Seg::MoveTo(p));
                cur = p;
                start = p;
                prev_cubic = None;
                prev_quad = None;
                cmd = if rel { 'l' } else { 'L' };
            }
            'L' => {
                let p = add(base, [num(&mut i, &toks), num(&mut i, &toks)]);
                out.push(Seg::LineTo(p));
                cur = p;
                prev_cubic = None;
                prev_quad = None;
            }
            'H' => {
                let x = num(&mut i, &toks) + base[0];
                cur = [x, cur[1]];
                out.push(Seg::LineTo(cur));
                prev_cubic = None;
                prev_quad = None;
            }
            'V' => {
                let y = num(&mut i, &toks) + base[1];
                cur = [cur[0], y];
                out.push(Seg::LineTo(cur));
                prev_cubic = None;
                prev_quad = None;
            }
            'C' => {
                let c1 = add(base, [num(&mut i, &toks), num(&mut i, &toks)]);
                let c2 = add(base, [num(&mut i, &toks), num(&mut i, &toks)]);
                let p = add(base, [num(&mut i, &toks), num(&mut i, &toks)]);
                out.push(Seg::CubicTo { c1, c2, p });
                prev_cubic = Some(c2);
                prev_quad = None;
                cur = p;
            }
            'S' => {
                let c1 = match prev_cubic { Some(q) => [2.0 * cur[0] - q[0], 2.0 * cur[1] - q[1]], None => cur };
                let c2 = add(base, [num(&mut i, &toks), num(&mut i, &toks)]);
                let p = add(base, [num(&mut i, &toks), num(&mut i, &toks)]);
                out.push(Seg::CubicTo { c1, c2, p });
                prev_cubic = Some(c2);
                prev_quad = None;
                cur = p;
            }
            'Q' => {
                let q = add(base, [num(&mut i, &toks), num(&mut i, &toks)]);
                let p = add(base, [num(&mut i, &toks), num(&mut i, &toks)]);
                quad_to_cubic(&mut out, cur, q, p);
                prev_quad = Some(q);
                prev_cubic = None;
                cur = p;
            }
            'T' => {
                let q = match prev_quad { Some(q0) => [2.0 * cur[0] - q0[0], 2.0 * cur[1] - q0[1]], None => cur };
                let p = add(base, [num(&mut i, &toks), num(&mut i, &toks)]);
                quad_to_cubic(&mut out, cur, q, p);
                prev_quad = Some(q);
                prev_cubic = None;
                cur = p;
            }
            'A' => {
                let rx = num(&mut i, &toks).abs();
                let ry = num(&mut i, &toks).abs();
                let _rot = num(&mut i, &toks);
                let large = num(&mut i, &toks) != 0.0;
                let sweep = num(&mut i, &toks) != 0.0;
                let p = add(base, [num(&mut i, &toks), num(&mut i, &toks)]);
                arc_endpoint_to(&mut out, cur, rx, ry, large, sweep, p);
                prev_cubic = None;
                prev_quad = None;
                cur = p;
            }
            _ => break,
        }
    }
    out
}

#[derive(Clone, Copy)]
enum SvgTok {
    Cmd(char),
    Num(f32),
}

fn svg_tokens(d: &str) -> Vec<SvgTok> {
    let b = d.as_bytes();
    let mut out = Vec::new();
    let mut i = 0;
    while i < b.len() {
        let c = b[i] as char;
        if c.is_ascii_alphabetic() {
            out.push(SvgTok::Cmd(c));
            i += 1;
        } else if c == '-' || c == '+' || c == '.' || c.is_ascii_digit() {
            let start = i;
            i += 1;
            while i < b.len() {
                let ch = b[i] as char;
                if ch.is_ascii_digit() || ch == '.' || ch == 'e' || ch == 'E' || ((ch == '-' || ch == '+') && (b[i - 1] as char == 'e' || b[i - 1] as char == 'E')) {
                    i += 1;
                } else {
                    break;
                }
            }
            if let Ok(v) = d[start..i].parse::<f32>() {
                out.push(SvgTok::Num(v));
            }
        } else {
            i += 1;
        }
    }
    out
}

fn quad_to_cubic(out: &mut Vec<Seg>, p0: Pt, q: Pt, p1: Pt) {
    let c1 = add(p0, mul(sub(q, p0), 2.0 / 3.0));
    let c2 = add(p1, mul(sub(q, p1), 2.0 / 3.0));
    out.push(Seg::CubicTo { c1, c2, p: p1 });
}

/// SVG endpoint arc (x-axis-rotation assumed 0, as used by the design strings).
fn arc_endpoint_to(out: &mut Vec<Seg>, from: Pt, rx_in: f32, ry_in: f32, large: bool, sweep: bool, to: Pt) {
    let (mut rx, mut ry) = (rx_in.max(1e-6), ry_in.max(1e-6));
    let (dx, dy) = ((from[0] - to[0]) / 2.0, (from[1] - to[1]) / 2.0);
    let lam = dx * dx / (rx * rx) + dy * dy / (ry * ry);
    if lam > 1.0 {
        let s = lam.sqrt();
        rx *= s;
        ry *= s;
    }
    let num = (rx * rx * ry * ry - rx * rx * dy * dy - ry * ry * dx * dx).max(0.0);
    let den = rx * rx * dy * dy + ry * ry * dx * dx;
    let mut co = if den > 0.0 { (num / den).sqrt() } else { 0.0 };
    if large == sweep {
        co = -co;
    }
    let cx = co * rx * dy / ry + (from[0] + to[0]) / 2.0;
    let cy = -co * ry * dx / rx + (from[1] + to[1]) / 2.0;
    let angle = |ux: f32, uy: f32, vx: f32, vy: f32| -> f32 {
        let d = ((ux * vx + uy * vy) / ((ux * ux + uy * uy).sqrt() * (vx * vx + vy * vy).sqrt())).clamp(-1.0, 1.0);
        let a = d.acos();
        if ux * vy - uy * vx < 0.0 { -a } else { a }
    };
    let th1 = angle(1.0, 0.0, (dx - cx + (from[0] + to[0]) / 2.0 - (from[0] + to[0]) / 2.0) / rx, (dy) / ry);
    let _ = th1;
    let start_a = angle(1.0, 0.0, (from[0] - cx) / rx, (from[1] - cy) / ry);
    let mut delta = angle((from[0] - cx) / rx, (from[1] - cy) / ry, (to[0] - cx) / rx, (to[1] - cy) / ry);
    let neg = 1.0f32;
    let _ = neg;
    if !sweep && delta > 0.0 {
        delta -= 2.0 * K_PI;
    }
    if sweep && delta < 0.0 {
        delta += 2.0 * K_PI;
    }
    let start_deg = start_a * 180.0 / K_PI;
    let sweep_deg = delta * 180.0 / K_PI;
    // Our on_ellipse uses y-up angle convention; convert: SVG is y-down.
    arc_to(out, [cx, cy], rx, ry, -start_deg, -sweep_deg);
}

// ---- named outlines (shapes.cpp) -------------------------------------------
// Skia boolean ops become contour concatenation (even-odd fill).

fn heart(p: &Params, w: f32, h: f32) -> Vec<Seg> {
    let notch = p.part("notch", 37.0, 0.0, 90.0);
    let point = p.part("point", 50.0, 0.0, 100.0);
    let blunt: [Pt; 2] = [[-0.6, 1.0], [-1.0, 0.6]];
    let usual: [Pt; 2] = [[-0.25, 0.778], [-1.0, 0.222]];
    let sharp: [Pt; 2] = [[-0.38, 0.6], [-1.0, 0.05]];
    let (a, b) = if point < 0.5 { (blunt, usual) } else { (usual, sharp) };
    let k = if point < 0.5 { point * 2.0 } else { point * 2.0 - 1.0 };
    let li = |i: usize| -> Pt {
        match i {
            0 => add(a[0], mul(sub(b[0], a[0]), k)),
            1 => add(a[1], mul(sub(b[1], a[1]), k)),
            2 => [-1.0, -0.333],
            3 => [-1.0, -0.778],
            4 => [-0.7, -1.0],
            5 => [-0.45, -1.0],
            6 => [-0.22, -1.0],
            7 => [-0.06, 0.455 * notch - 1.0],
            _ => [0.0, notch - 1.0],
        }
    };
    let at = |idx: usize, side: f32| -> Pt { let q = li(idx); [side * q[0] * w, q[1] * h] };
    let mut out = vec![Seg::MoveTo([0.0, h])];
    for i in (0..9).step_by(3) {
        out.push(Seg::CubicTo { c1: at(i, 1.0), c2: at(i + 1, 1.0), p: at(i + 2, 1.0) });
    }
    for i in (1usize..8).rev().step_by(3) {
        let idx = [7usize, 4, 1][[7usize, 4, 1].iter().position(|&x| x == i).unwrap_or(0)];
        let _ = idx;
        let end = if i > 1 { at(i - 2, -1.0) } else { [0.0, h] };
        out.push(Seg::CubicTo { c1: at(i, -1.0), c2: at(i - 1, -1.0), p: end });
    }
    out.push(Seg::Close);
    out
}

fn cloud(p: &Params, w: f32, h: f32) -> Vec<Seg> {
    let n = p.count_range("bumps", 4.0, 2.0, 10.0) as usize;
    let mut r: Vec<f32> = (0..n).map(|i| 0.62 + 0.38 * (K_PI * (i as f32 + 0.5) / n as f32).sin()).collect();
    let most = r.iter().cloned().fold(0.0f32, f32::max);
    for v in r.iter_mut() {
        *v = (*v * h / most).min(w);
    }
    let (x0, x1) = if n >= 2 { (-w + r[0], w - r[n - 1]) } else { (-w + r[0], w - r[0]) };
    let mut parts: Vec<Vec<Seg>> = (0..n)
        .map(|i| {
            let cx = if n > 1 { x0 + (x1 - x0) * i as f32 / (n - 1) as f32 } else { x0 };
            oval(cx, h - r[i], r[i], r[i])
        })
        .collect();
    if p.on("flatBottom", true) && x1 > x0 {
        let min_r = r.iter().cloned().fold(f32::INFINITY, f32::min);
        parts.push(rect_path(x0, h - min_r, x1, h));
    }
    join(&parts)
}

fn lightning_bolt(_p: &Params, w: f32, h: f32) -> Vec<Seg> {
    fitted(&polygon(&[[34.0, -100.0], [-52.0, 8.0], [-6.0, 8.0], [-34.0, 100.0], [56.0, -26.0], [10.0, -26.0]], true), w, h)
}

fn check_mark(p: &Params, w: f32, h: f32) -> Vec<Seg> {
    let m = w.min(h);
    let half = (p.part("thickness", 24.0, 1.0, 100.0) * m).min(0.9 * m);
    let (iw, ih) = (w - half, h - half);
    let v: Pt = [-0.413 * iw, ih];
    let c: Pt = [iw, -ih];
    let mut arm = sub([-iw, 0.17 * ih], v);
    arm = set_len(arm, len(sub(c, v)) * p.part("shortArm", 41.0, 5.0, 100.0));
    let a = add(v, arm);
    let d1 = norm(sub(v, a));
    let d2 = norm(sub(c, v));
    if len(d1) == 0.0 || len(d2) == 0.0 {
        return Vec::new();
    }
    let (n1, n2): (Pt, Pt) = ([-d1[1], d1[0]], [-d2[1], d2[0]]);
    let side = if cross(d1, d2) < 0.0 { 1.0 } else { -1.0 };
    let miter0 = add(n1, n2);
    let spread = ((1.0 + dot(d1, d2)) / 2.0).max(0.0).sqrt();
    let joint = if spread > 0.25 && len(miter0) > 0.0 {
        let miter = set_len(miter0, half / spread);
        polygon(&[v, add(v, mul(n1, half * side)), add(v, mul(miter, side)), add(v, mul(n2, half * side))], true)
    } else {
        polygon(&[v, add(v, mul(n1, half * side)), add(v, mul(n2, half * side))], true)
    };
    join(&[
        polygon(&[add(a, mul(n1, half)), add(v, mul(n1, half)), sub(v, mul(n1, half)), sub(a, mul(n1, half))], true),
        polygon(&[add(v, mul(n2, half)), add(c, mul(n2, half)), sub(c, mul(n2, half)), sub(v, mul(n2, half))], true),
        joint,
    ])
}

fn x_mark(p: &Params, w: f32, h: f32) -> Vec<Seg> {
    let half = (p.part("thickness", 15.0, 1.0, 100.0) * w.min(h)).min(0.9 * w.min(h));
    let mut bars = Vec::new();
    for s in [1.0f32, -1.0] {
        let d = norm([w, s * h]);
        let n: Pt = [-d[1], d[0]];
        let k = ((w - half * n[0].abs()) / w).min((h - half * n[1].abs()) / h).max(0.05);
        let e: Pt = [w * k, s * h * k];
        bars.push(polygon(&[add(e, mul(n, half)), sub(e, mul(n, half)), sub(mul(e, -1.0), mul(n, half)), add(mul(e, -1.0), mul(n, half))], true));
    }
    join(&bars)
}

fn ring_outline(p: &Params, w: f32, h: f32) -> Vec<Seg> {
    let k = 1.0 - p.part("thickness", 38.0, 1.0, 100.0);
    let start = p.num("startAngle", 90.0);
    let sweep = p.num("sweep", 360.0).clamp(0.0, 360.0);
    if sweep >= 360.0 {
        return if k > 0.0 { join(&[oval(0.0, 0.0, w, h), oval(0.0, 0.0, w * k, h * k)]) } else { oval(0.0, 0.0, w, h) };
    }
    if !(sweep > 0.0) {
        return Vec::new();
    }
    let mut out = vec![Seg::MoveTo(on_ellipse([0.0, 0.0], w, h, start))];
    arc_to(&mut out, [0.0, 0.0], w, h, start, -sweep);
    if k > 0.0 {
        out.push(Seg::LineTo(on_ellipse([0.0, 0.0], w * k, h * k, start - sweep)));
        arc_to(&mut out, [0.0, 0.0], w * k, h * k, start - sweep, sweep);
    } else {
        out.push(Seg::LineTo([0.0, 0.0]));
    }
    out.push(Seg::Close);
    out
}

fn speech_bubble(p: &Params, w: f32, h: f32) -> Vec<Seg> {
    let tip = p.point("tail", -69.0, 111.0);
    let width = p.num("tailWidth", 34.0).clamp(1.0, 180.0);
    let (ux, uy) = (tip[0] / w, tip[1] / h);
    if ux * ux + uy * uy <= 1.0 {
        return oval(0.0, 0.0, w, h);
    }
    let facing = (-uy).atan2(ux) * 180.0 / K_PI;
    let mut out = vec![Seg::MoveTo(on_ellipse([0.0, 0.0], w, h, facing + width / 2.0))];
    arc_to(&mut out, [0.0, 0.0], w, h, facing + width / 2.0, 360.0 - width);
    out.push(Seg::LineTo(tip));
    out.push(Seg::Close);
    out
}

fn shield_outline(_p: &Params, w: f32, h: f32) -> Vec<Seg> {
    fitted(&parse_svg_path("M -85 -68 C -50 -68 -25 -84 0 -100 C 25 -84 50 -68 85 -68 C 88 -20 82 20 66 52 C 50 80 25 92 0 100 C -25 92 -50 80 -66 52 C -82 20 -88 -20 -85 -68 Z"), w, h)
}

fn house(p: &Params, w: f32, h: f32) -> Vec<Seg> {
    let eave = -h + 2.0 * h * p.part("roof", 48.0, 5.0, 95.0);
    let door = w * p.part("door", 20.0, 0.0, 75.0);
    let lintel = (h - 2.0 * h * p.part("doorHeight", 35.0, 5.0, 95.0)).max(eave + 0.02 * h);
    let mut pts: Vec<Pt> = vec![[0.0, -h], [w, eave], [0.8 * w, eave], [0.8 * w, h]];
    if door > 0.0 {
        pts.extend([[door, h], [door, lintel], [-door, lintel], [-door, h]]);
    }
    pts.extend([[-0.8 * w, h], [-0.8 * w, eave], [-w, eave]]);
    polygon(&pts, true)
}

fn bookmark(p: &Params, w: f32, h: f32) -> Vec<Seg> {
    polygon(&[[-w, -h], [w, -h], [w, h], [0.0, h - 2.0 * h * p.part("notch", 24.0, 0.0, 95.0)], [-w, h]], true)
}

fn flag_design(wave: f32) -> Vec<Seg> {
    vec![
        Seg::MoveTo([-80.0, -100.0]),
        Seg::LineTo([-62.0, -100.0]),
        Seg::CubicTo { c1: [-20.0, -100.0 - 25.0 * wave], c2: [25.0, -100.0 + 25.0 * wave], p: [90.0, -100.0] },
        Seg::LineTo([90.0, 10.0]),
        Seg::CubicTo { c1: [25.0, 10.0 + 25.0 * wave], c2: [-20.0, 10.0 - 25.0 * wave], p: [-62.0, 10.0] },
        Seg::LineTo([-62.0, 100.0]),
        Seg::LineTo([-80.0, 100.0]),
        Seg::Close,
    ]
}

fn flag_outline(p: &Params, w: f32, h: f32) -> Vec<Seg> {
    let frame = bounds_of(&flag_design(1.0)).unwrap_or((-80.0, -100.0, 90.0, 100.0));
    mapped(&flag_design(p.part("wave", 100.0, -200.0, 200.0)), frame, w, h)
}

fn crescent_and_star(_p: &Params, w: f32, h: f32) -> Vec<Seg> {
    let star = map_points(&regular(10, 34.0, 14.0, 90.0), [0.0, 0.0], 1.0, 1.0);
    let star = star.iter().map(|s| match *s {
        Seg::MoveTo(q) => Seg::MoveTo(add(q, [50.0, -8.0])),
        Seg::LineTo(q) => Seg::LineTo(add(q, [50.0, -8.0])),
        Seg::CubicTo { c1, c2, p } => Seg::CubicTo { c1: add(c1, [50.0, -8.0]), c2: add(c2, [50.0, -8.0]), p: add(p, [50.0, -8.0]) },
        Seg::Close => Seg::Close,
    }).collect();
    fitted(&join(&[oval(-14.0, 0.0, 90.0, 90.0), oval(24.0, -8.0, 72.0, 72.0), star]), w, h)
}

fn sun(p: &Params, w: f32, h: f32) -> Vec<Seg> {
    let n = p.count_range("rays", 8.0, 3.0, 32.0);
    let inner = 1.0 - p.part("rayLength", 35.0, 1.0, 100.0);
    let disc = p.part("disc", 45.0, 0.0, 100.0);
    let half = p.part("rayWidth", 22.0, 1.0, 100.0) / 2.0;
    let offset = p.num("offsetAngle", 0.0);
    let mut parts: Vec<Vec<Seg>> = Vec::new();
    if disc > 0.0 {
        parts.push(oval(0.0, 0.0, disc, disc));
    }
    for i in 0..n {
        let along = polar(1.0, offset + i as f32 * 360.0 / n as f32);
        let across: Pt = [-along[1], along[0]];
        parts.push(polygon(&[
            add(mul(along, inner), mul(across, half)),
            add(along, mul(across, 0.64 * half)),
            sub(along, mul(across, 0.64 * half)),
            sub(mul(along, inner), mul(across, half)),
        ], true));
    }
    let joined = join(&parts);
    map_points(&joined, [0.0, 0.0], w, h)
}

fn leaf_outline(_p: &Params, w: f32, h: f32) -> Vec<Seg> {
    let design = join(&[
        parse_svg_path("M -66 66 C -100 -20 -36 -92 82 -92 C 92 20 24 100 -66 66 Z"),
        polygon(&[[-62.0, 58.0], [-72.0, 70.0], [-98.0, 98.0], [-90.0, 106.0], [-62.0, 82.0]], true),
        parse_svg_path("M -52 52 Q 12 8 56 -56 Q -8 -12 -52 52 Z"),
    ]);
    fitted(&design, w, h)
}

fn seal_burst(p: &Params, w: f32, h: f32) -> Vec<Seg> {
    let n = p.count_range("pointCount", 12.0, 3.0, 64.0);
    let path = regular(2 * n, 1.0, p.part("innerRadius", 84.0, 1.0, 100.0), 90.0 + p.num("offsetAngle", 0.0));
    map_points(&path, [0.0, 0.0], w, h)
}

fn hexagon_outline(p: &Params, w: f32, h: f32) -> Vec<Seg> {
    let n = p.count_range("sideCount", 6.0, 3.0, 32.0);
    let inner = 1.0 - p.part("thickness", 32.0, 1.0, 100.0);
    let start = p.num("offsetAngle", 0.0);
    let outer = regular(n, 1.0, 1.0, start);
    let joined = if inner > 0.0 { join(&[outer, regular(n, inner, inner, start)]) } else { outer };
    map_points(&joined, [0.0, 0.0], w, h)
}

fn star_outline(p: &Params, w: f32, h: f32) -> Vec<Seg> {
    let n = p.count_range("pointCount", 5.0, 3.0, 32.0);
    let ratio = p.part("innerRadius", 40.0, 1.0, 100.0);
    let keep = 1.0 - p.part("thickness", 44.0, 1.0, 100.0);
    let start = 90.0 + p.num("offsetAngle", 0.0);
    let outer = regular(2 * n, 1.0, ratio, start);
    let joined = if keep > 0.0 { join(&[outer, regular(2 * n, keep, keep * ratio, start)]) } else { outer };
    map_points(&joined, [0.0, 0.0], w, h)
}

fn chevron(p: &Params, w: f32, h: f32) -> Vec<Seg> {
    let t = (2.0 * w * p.part("thickness", 34.0, 1.0, 100.0)).min(1.98 * w);
    polygon(&[[-w, -h], [-w + t, -h], [w, 0.0], [-w + t, h], [-w, h], [w - t, 0.0]], true)
}

fn double_arrow(p: &Params, w: f32, h: f32) -> Vec<Seg> {
    let s = h * p.part("shaft", 38.0, 1.0, 100.0);
    let l = 2.0 * w * p.part("headLength", 29.0, 1.0, 50.0);
    polygon(&[[-w, 0.0], [-w + l, -h], [-w + l, -s], [w - l, -s], [w - l, -h], [w, 0.0], [w - l, h], [w - l, s], [-w + l, s], [-w + l, h]], true)
}

fn curved_arrow(p: &Params, w: f32, h: f32) -> Vec<Seg> {
    let outer_r = 79.0f32;
    let inner_r = outer_r * (1.0 - p.part("thickness", 43.0, 5.0, 95.0));
    let band = outer_r - inner_r;
    let middle = (outer_r + inner_r) / 2.0;
    let sweep = p.num("sweep", 180.0).clamp(10.0, 340.0);
    let head = p.part("headSize", 100.0, 10.0, 300.0);
    let spread = (1.176 * band * head).min(middle * 0.98);
    let reach = 1.647 * band * head;
    let centre: Pt = [0.0, 14.0];
    let end = -180.0 - sweep;
    let radial = on_ellipse([0.0, 0.0], 1.0, 1.0, end);
    let along = [-radial[1], radial[0]];
    let mut out = vec![Seg::MoveTo(on_ellipse(centre, outer_r, outer_r, -180.0))];
    arc_to(&mut out, centre, outer_r, outer_r, -180.0, -sweep);
    out.push(Seg::LineTo(add(centre, mul(radial, middle + spread))));
    out.push(Seg::LineTo(add(add(centre, mul(radial, middle)), mul(along, reach))));
    out.push(Seg::LineTo(add(centre, mul(radial, middle - spread))));
    out.push(Seg::LineTo(on_ellipse(centre, inner_r, inner_r, end)));
    arc_to(&mut out, centre, inner_r, inner_r, end, sweep);
    out.push(Seg::Close);
    mapped(&out, (-79.0, -65.0, 102.0, 70.0), w, h)
}

fn parallelogram(p: &Params, w: f32, h: f32) -> Vec<Seg> {
    let o = 2.0 * w * p.num("slant", 25.0).clamp(-100.0, 100.0) / 100.0;
    let (pos, neg) = (o.max(0.0), o.min(0.0));
    polygon(&[[-w + pos, -h], [w + neg, -h], [w - pos, h], [-w - neg, h]], true)
}

fn trapezoid(p: &Params, w: f32, h: f32) -> Vec<Seg> {
    let top = w * p.part("topWidth", 55.0, 0.0, 200.0);
    polygon(&[[-top, -h], [top, -h], [w, h], [-w, h]], true)
}

fn ticket(p: &Params, w: f32, h: f32) -> Vec<Seg> {
    let notch = (h * p.part("notch", 30.0, 0.0, 100.0)).min(0.95 * h).min(w);
    let mut out = vec![Seg::MoveTo([-w, -h]), Seg::LineTo([w, -h])];
    if notch > 0.0 {
        out.push(Seg::LineTo([w, -notch]));
        arc_to(&mut out, [w, 0.0], notch, notch, 90.0, 180.0);
    }
    out.push(Seg::LineTo([w, h]));
    out.push(Seg::LineTo([-w, h]));
    if notch > 0.0 {
        out.push(Seg::LineTo([-w, notch]));
        arc_to(&mut out, [-w, 0.0], notch, notch, 270.0, 180.0);
    }
    out.push(Seg::Close);
    let mut parts = vec![out];
    let holes = p.count_range("holes", 5.0, 0.0, 20.0);
    let mut r = 0.0917 * h;
    if holes > 1 {
        r = r.min(0.4 * 1.2 * h / (holes - 1) as f32);
    }
    for i in 0..holes {
        let y = if holes > 1 { -0.6 * h + 1.2 * h * i as f32 / (holes - 1) as f32 } else { 0.0 };
        parts.push(oval(0.44 * w, y, r, r));
    }
    join(&parts)
}

fn tag(p: &Params, w: f32, h: f32) -> Vec<Seg> {
    let point = 2.0 * w * p.part("point", 28.0, 0.0, 100.0);
    let body = polygon(&[[-w, 0.0], [-w + point, -h], [w, -h], [w, h], [-w + point, h]], true);
    let r = (h * p.part("hole", 22.0, 0.0, 90.0)).min(0.9 * h);
    let centre = -w + point.max(1.05 * r * (h * h + point * point).sqrt() / h);
    if !(r > 0.0) || centre + r > 0.95 * w {
        return body;
    }
    join(&[body, oval(centre, 0.0, r, r)])
}

fn crown(p: &Params, w: f32, h: f32) -> Vec<Seg> {
    let n = p.count_range("pointCount", 3.0, 2.0, 9.0) as usize;
    let valley = -76.0 + 158.0 * p.part("depth", 46.0, 0.0, 100.0);
    let ball = 11.0 * p.part("balls", 100.0, 0.0, 200.0);
    let mut outline: Vec<Pt> = Vec::new();
    let mut parts: Vec<Vec<Seg>> = Vec::new();
    for i in 0..n {
        let peak: Pt = [-90.0 + 180.0 * i as f32 / (n - 1) as f32, -50.0 - 26.0 * (K_PI * i as f32 / (n - 1) as f32).sin()];
        if i > 0 {
            outline.push([peak[0] - 90.0 / (n - 1) as f32, valley]);
        }
        outline.push(peak);
        if ball > 0.5 {
            parts.push(oval(peak[0], peak[1] - 8.0, ball, ball));
        }
    }
    outline.push([78.0, 82.0]);
    outline.push([-78.0, 82.0]);
    parts.push(polygon(&outline, true));
    let mut joined = join(&parts);
    if p.on("jewels", true) {
        let r = (9.0f32).min(48.0 / n as f32);
        let mut extra = Vec::new();
        for j in 0..n {
            extra.push(oval(-60.0 + 120.0 * (j as f32 + 0.5) / n as f32, 50.0, r, r));
        }
        joined = join(&[joined, join(&extra)]);
    }
    mapped(&joined, (-101.0, -95.0, 101.0, 82.0), w, h)
}

fn eye(p: &Params, w: f32, h: f32) -> Vec<Seg> {
    let almond = vec![
        Seg::MoveTo([-w, 0.0]),
        Seg::CubicTo { c1: [-0.55 * w, -1.3333 * h], c2: [0.55 * w, -1.3333 * h], p: [w, 0.0] },
        Seg::CubicTo { c1: [0.55 * w, 1.3333 * h], c2: [-0.55 * w, 1.3333 * h], p: [-w, 0.0] },
        Seg::Close,
    ];
    let iris = h * p.part("iris", 76.0, 0.0, 100.0);
    let pupil = iris * p.part("pupil", 45.0, 0.0, 100.0);
    if !(iris > 0.0) {
        return almond;
    }
    let ring = oval(0.0, 0.0, iris, iris);
    if pupil > 0.0 && pupil < iris {
        join(&[almond, ring, oval(0.0, 0.0, pupil, pupil)])
    } else {
        join(&[almond, ring])
    }
}

fn umbrella_outline(_p: &Params, w: f32, h: f32) -> Vec<Seg> {
    let design = join(&[
        parse_svg_path("M -95 10 A 95 90 0 0 1 95 10 Q 63.33 -18 31.67 10 Q 0 -18 -31.67 10 Q -63.33 -18 -95 10 Z"),
        rect_path(-4.0, -102.0, 4.0, -70.0),
        parse_svg_path("M 5 -24 L 5 68 A 22 22 0 0 1 -39 68 L -29 68 A 12 12 0 0 0 -5 68 L -5 -24 Z"),
    ]);
    fitted(&design, w, h)
}

fn music_note(_p: &Params, w: f32, h: f32) -> Vec<Seg> {
    let rot = |q: Pt| -> Pt {
        let a = -25.0f32 * K_PI / 180.0;
        let (x, y) = (q[0], q[1]);
        // SkMatrix::RotateDeg(-25) then postTranslate(-34,70): translate applied after rotate in point order rotate->translate? post* over parent: final = T * R * p
        [x * a.cos() - y * a.sin() - 34.0, x * a.sin() + y * a.cos() + 70.0]
    };
    let xf = |path: &[Seg]| -> Vec<Seg> {
        path.iter().map(|s| match *s {
            Seg::MoveTo(q) => Seg::MoveTo(rot(q)),
            Seg::LineTo(q) => Seg::LineTo(rot(q)),
            Seg::CubicTo { c1, c2, p } => Seg::CubicTo { c1: rot(c1), c2: rot(c2), p: rot(p) },
            Seg::Close => Seg::Close,
        }).collect()
    };
    let design = join(&[
        xf(&oval(0.0, 0.0, 40.0, 28.0)),
        rect_path(-14.0, -100.0, 4.0, 66.0),
        parse_svg_path("M 0 -96 C 10 -62 72 -66 66 -8 C 60 -50 30 -44 0 -36 Z"),
    ]);
    fitted(&design, w, h)
}

fn droplet(cx: f32, cy: f32, r: f32, height: f32) -> Vec<Seg> {
    let tip: Pt = [cx, cy - height];
    let beta = (r / height).clamp(-1.0, 1.0).acos();
    let right: Pt = [cx + r * beta.sin(), cy - r * beta.cos()];
    let left: Pt = [cx - r * beta.sin(), cy - r * beta.cos()];
    let u0 = sub(right, tip);
    let reach = len(u0) * 0.35;
    let bulge = 0.05 * height;
    let u = norm(u0);
    let mirrored: Pt = [-u[0], u[1]];
    let mut out = vec![
        Seg::MoveTo(tip),
        Seg::CubicTo { c1: add(add(tip, mul(u, reach)), [bulge, 0.0]), c2: sub(right, mul(u, reach)), p: right },
    ];
    let bd = beta * 180.0 / K_PI;
    arc_to(&mut out, [cx, cy], r, r, 90.0 - bd, -(360.0 - 2.0 * bd));
    out.push(Seg::CubicTo {
        c1: sub(left, mul(mirrored, reach)),
        c2: sub(add(tip, mul(mirrored, reach)), [bulge, 0.0]),
        p: tip,
    });
    out.push(Seg::Close);
    out
}

fn droplet_pair(_p: &Params, w: f32, h: f32) -> Vec<Seg> {
    fitted(&join(&[droplet(-36.0, 28.0, 50.0, 104.0), droplet(62.0, 62.0, 30.0, 62.0)]), w, h)
}

fn key_outline(_p: &Params, w: f32, h: f32) -> Vec<Seg> {
    let design = join(&[
        oval(-58.0, 0.0, 42.0, 42.0),
        rect_path(-24.0, -10.0, 100.0, 10.0),
        rect_path(60.0, 2.0, 76.0, 38.0),
        rect_path(82.0, 2.0, 98.0, 28.0),
        oval(-58.0, 0.0, 18.0, 18.0),
    ]);
    fitted(&design, w, h)
}

fn location_pin(p: &Params, w: f32, h: f32) -> Vec<Seg> {
    let r = w.min(h);
    let centre: Pt = [0.0, -h + r];
    let reach = 2.0 * h - r;
    let hole = r * p.part("hole", 39.0, 0.0, 95.0);
    let mut body = oval(centre[0], centre[1], r, r);
    if reach > r * 1.02 {
        let alpha = (r / reach).clamp(-1.0, 1.0).acos() * 180.0 / K_PI;
        let mut b = vec![Seg::MoveTo([0.0, h]), Seg::LineTo(on_ellipse(centre, r, r, alpha - 90.0))];
        arc_to(&mut b, centre, r, r, alpha - 90.0, 360.0 - 2.0 * alpha);
        b.push(Seg::Close);
        body = b;
    }
    if hole > 0.0 {
        join(&[body, oval(centre[0], centre[1], hole, hole)])
    } else {
        body
    }
}

fn rounded_play(_p: &Params, w: f32, h: f32) -> Vec<Seg> {
    polygon(&[[-w, -h], [w, 0.0], [-w, h]], true)
}

fn pause_outline(p: &Params, w: f32, h: f32) -> Vec<Seg> {
    let n = p.count_range("bars", 2.0, 1.0, 8.0);
    let gaps = if n > 1 { 2.0 * w * p.part("gap", 26.0, 0.0, 95.0) } else { 0.0 };
    let gap = if n > 1 { gaps / (n - 1) as f32 } else { 0.0 };
    let bar = (2.0 * w - gaps) / n as f32;
    let mut bars = Vec::new();
    for i in 0..n {
        let x = -w + i as f32 * (bar + gap);
        bars.push(rect_path(x, -h, x + bar, h));
    }
    join(&bars)
}

fn record_outline(p: &Params, w: f32, h: f32) -> Vec<Seg> {
    let inner = 1.0 - p.part("ring", 16.0, 1.0, 100.0);
    let dot = p.part("dot", 60.0, 0.0, 100.0);
    if dot >= inner {
        return oval(0.0, 0.0, w, h);
    }
    if dot > 0.0 {
        join(&[oval(0.0, 0.0, w, h), oval(0.0, 0.0, w * inner, h * inner), oval(0.0, 0.0, w * dot, h * dot)])
    } else {
        join(&[oval(0.0, 0.0, w, h), oval(0.0, 0.0, w * inner, h * inner)])
    }
}

fn gear(p: &Params, w: f32, h: f32) -> Vec<Seg> {
    let n = p.count_range("teeth", 8.0, 3.0, 64.0);
    let root = 1.0 - p.part("toothDepth", 22.0, 1.0, 90.0);
    let pitch = 360.0 / n as f32;
    let tip = p.part("toothWidth", 40.0, 1.0, 100.0) * pitch / 2.0;
    let base = (p.part("toothBase", 62.0, 1.0, 100.0) * pitch / 2.0).max(tip);
    let hole = p.part("hole", 30.0, 0.0, 95.0).min(root * 0.95);
    let mut out: Vec<Seg> = Vec::new();
    for i in 0..n {
        let centre = 90.0 - i as f32 * pitch;
        let first = on_ellipse([0.0, 0.0], w * root, h * root, centre + base);
        if i == 0 {
            out.push(Seg::MoveTo(first));
        }
        out.push(Seg::LineTo(on_ellipse([0.0, 0.0], w, h, centre + tip)));
        out.push(Seg::LineTo(on_ellipse([0.0, 0.0], w, h, centre - tip)));
        out.push(Seg::LineTo(on_ellipse([0.0, 0.0], w * root, h * root, centre - base)));
        if pitch - 2.0 * base > 0.01 {
            arc_to(&mut out, [0.0, 0.0], w * root, h * root, centre - base, -(pitch - 2.0 * base));
        }
    }
    out.push(Seg::Close);
    if hole > 0.0 {
        join(&[out, oval(0.0, 0.0, w * hole, h * hole)])
    } else {
        out
    }
}

fn phone(p: &Params, w: f32, h: f32) -> Vec<Seg> {
    let m = w.min(h);
    let r = p.num("roundCorners", 14.0).clamp(0.0, m);
    let border = (2.0 * m * p.part("border", 7.0, 0.0, 100.0)).min(0.95 * m);
    let mut phone = rounded_rect(-w, -h, w, h, r);
    if p.on("buttons", false) {
        let out_s = (0.08 * m).max(1.0);
        phone = join(&[
            phone,
            rect_path(w - out_s, -0.42 * h, w + out_s, -0.18 * h),
            rect_path(-w - out_s, -0.5 * h, -w + out_s, -0.36 * h),
            rect_path(-w - out_s, -0.3 * h, -w + out_s, -0.16 * h),
        ]);
    }
    if !(border > 0.0) {
        return phone;
    }
    let notch = p.on("notch", false);
    let mut screen = rounded_rect(-w + border, -h + border, w - border, h - border, (r - border).max(0.0));
    let dot = (0.06 * m).max(0.5);
    let top = -h + border;
    if notch {
        screen = join(&[screen, rect_path(-0.42 * (w - border), top - 1.0, 0.42 * (w - border), top + (1.4 * border).max(0.07 * h))]);
    }
    let mut result = join(&[phone, screen]);
    if !notch && p.on("camera", true) && h - border > top + 6.0 * dot {
        result = join(&[result, oval(0.0, top + 2.5 * dot, dot, dot)]);
    }
    result
}

fn panel(p: &Params, w: f32, h: f32) -> Vec<Seg> {
    let m = w.min(h);
    let r = p.num("roundCorners", 10.0).clamp(0.0, m);
    let border = (2.0 * m * p.part("border", 5.0, 0.0, 100.0)).min(0.95 * m);
    let panel_path = rounded_rect(-w, -h, w, h, r);
    if !(border > 0.0) {
        return panel_path;
    }
    let columns = p.count_range("columns", 1.0, 1.0, 8.0);
    let rows = p.count_range("rows", 1.0, 1.0, 8.0);
    let top = -h + border + (2.0 * h - 2.0 * border) * p.part("header", 15.0, 0.0, 90.0);
    let cell = (2.0 * w - 2.0 * border - (columns - 1) as f32 * border) / columns as f32;
    let row = (h - border - top - (rows - 1) as f32 * border) / rows as f32;
    if !(cell > 0.0 && row > 0.0) {
        return panel_path;
    }
    let mut parts = vec![panel_path];
    let inner = (r - border).max(0.0).min(cell / 2.0).min(row / 2.0);
    for y in 0..rows {
        for x in 0..columns {
            let left = -w + border + x as f32 * (cell + border);
            let upper = top + y as f32 * (row + border);
            parts.push(rounded_rect(left, upper, left + cell, upper + row, inner));
        }
    }
    join(&parts)
}

pub struct OutlineDef {
    pub id: &'static str,
    pub w: f32,
    pub h: f32,
    pub round: f32,
    pub make: fn(&Params, f32, f32) -> Vec<Seg>,
}

pub static OUTLINES: &[OutlineDef] = &[
    OutlineDef { id: "heart", w: 100.0, h: 90.0, round: 0.0, make: heart },
    OutlineDef { id: "cloud", w: 100.0, h: 48.0, round: 0.0, make: cloud },
    OutlineDef { id: "lightning-bolt", w: 54.0, h: 100.0, round: 3.0, make: lightning_bolt },
    OutlineDef { id: "check-mark", w: 100.0, h: 80.0, round: 19.0, make: check_mark },
    OutlineDef { id: "x-mark", w: 100.0, h: 100.0, round: 4.0, make: x_mark },
    OutlineDef { id: "ring", w: 100.0, h: 100.0, round: 0.0, make: ring_outline },
    OutlineDef { id: "speech-bubble", w: 89.0, h: 89.0, round: 0.0, make: speech_bubble },
    OutlineDef { id: "shield", w: 86.0, h: 100.0, round: 0.0, make: shield_outline },
    OutlineDef { id: "house", w: 100.0, h: 96.0, round: 3.0, make: house },
    OutlineDef { id: "bookmark", w: 60.0, h: 100.0, round: 8.0, make: bookmark },
    OutlineDef { id: "flag", w: 82.0, h: 100.0, round: 0.0, make: flag_outline },
    OutlineDef { id: "crescent-and-star", w: 100.0, h: 97.0, round: 0.0, make: crescent_and_star },
    OutlineDef { id: "sun", w: 100.0, h: 100.0, round: 3.0, make: sun },
    OutlineDef { id: "leaf", w: 91.0, h: 100.0, round: 0.0, make: leaf_outline },
    OutlineDef { id: "seal-burst", w: 100.0, h: 100.0, round: 0.0, make: seal_burst },
    OutlineDef { id: "hexagon-outline", w: 100.0, h: 100.0, round: 0.0, make: hexagon_outline },
    OutlineDef { id: "star-outline", w: 100.0, h: 100.0, round: 0.0, make: star_outline },
    OutlineDef { id: "chevron", w: 58.0, h: 100.0, round: 5.0, make: chevron },
    OutlineDef { id: "double-arrow", w: 100.0, h: 58.0, round: 3.0, make: double_arrow },
    OutlineDef { id: "curved-arrow", w: 100.0, h: 75.0, round: 0.0, make: curved_arrow },
    OutlineDef { id: "parallelogram", w: 100.0, h: 62.0, round: 8.0, make: parallelogram },
    OutlineDef { id: "trapezoid", w: 100.0, h: 61.0, round: 8.0, make: trapezoid },
    OutlineDef { id: "ticket", w: 100.0, h: 60.0, round: 10.0, make: ticket },
    OutlineDef { id: "tag", w: 100.0, h: 64.0, round: 8.0, make: tag },
    OutlineDef { id: "crown", w: 100.0, h: 88.0, round: 4.0, make: crown },
    OutlineDef { id: "eye", w: 100.0, h: 56.0, round: 0.0, make: eye },
    OutlineDef { id: "umbrella", w: 99.0, h: 100.0, round: 0.0, make: umbrella_outline },
    OutlineDef { id: "music-note", w: 69.0, h: 100.0, round: 0.0, make: music_note },
    OutlineDef { id: "droplet-pair", w: 100.0, h: 94.0, round: 0.0, make: droplet_pair },
    OutlineDef { id: "key", w: 100.0, h: 42.0, round: 2.0, make: key_outline },
    OutlineDef { id: "location-pin", w: 65.0, h: 100.0, round: 0.0, make: location_pin },
    OutlineDef { id: "rounded-play", w: 93.0, h: 100.0, round: 24.0, make: rounded_play },
    OutlineDef { id: "pause", w: 84.0, h: 100.0, round: 15.0, make: pause_outline },
    OutlineDef { id: "record", w: 100.0, h: 100.0, round: 0.0, make: record_outline },
    OutlineDef { id: "gear", w: 100.0, h: 100.0, round: 0.0, make: gear },
    OutlineDef { id: "phone", w: 56.0, h: 100.0, round: 14.0, make: phone },
    OutlineDef { id: "panel", w: 100.0, h: 70.0, round: 10.0, make: panel },
];

pub fn find_outline(id: &str) -> Option<&'static OutlineDef> {
    OUTLINES.iter().find(|o| o.id == id)
}

pub fn make_outline(def: &OutlineDef, p: &Params) -> Vec<Seg> {
    let size = p.point("size", def.w, def.h);
    let (w, h) = (size[0].abs().min(K_MAX_SIZE), size[1].abs().min(K_MAX_SIZE));
    if !(w > 0.0 && h > 0.0) {
        return Vec::new();
    }
    (def.make)(p, w, h)
}

/// Parametric shapes (`.rect`, `.circle`, ...) from shapes.cpp Parametric().
pub fn parametric_shape(shape: &str, p: &Params) -> Vec<Seg> {
    if shape != ".rect" {
        // Caller resolves outlines first (ShapePath); here fall through.
    }
    let size_default = if shape == ".stamp" { 150.0 } else { 100.0 };
    let size = p.point("size", size_default, size_default);
    let (w, h) = (size[0].abs(), size[1].abs());
    let offset = p.num("offsetAngle", 0.0);
    match shape {
        ".circle" | ".ellipse" => oval(0.0, 0.0, w, h),
        ".roundrect" => rounded_rect(-w, -h, w, h, p.num("cornerRadius", 25.0)),
        ".plus" => {
            let stem = (p.num("stemSize", 50.0) / 2.0).clamp(0.0, w.min(h));
            polygon(&[[-stem, -h], [stem, -h], [stem, -stem], [w, -stem], [w, stem], [stem, stem], [stem, h], [-stem, h], [-stem, stem], [-w, stem], [-w, -stem], [-stem, -stem]], true)
        }
        ".triangle" => points_param(p, &[[-100.0, 100.0], [0.0, -100.0], [100.0, 100.0]]),
        ".quad" => points_param(p, &[[-100.0, -100.0], [50.0, -100.0], [100.0, 100.0], [-100.0, 100.0]]),
        ".penta" => points_param(p, &[[-100.0, -100.0], [0.0, -100.0], [0.0, 0.0], [100.0, 100.0], [-100.0, 100.0]]),
        ".line" => polygon(&[p.point("p1", -100.0, 100.0), p.point("p2", 100.0, -100.0)], false),
        ".poly" => {
            let r = p.num("radius", 100.0);
            corners(p.count("sideCount", 6.0), r, r, offset)
        }
        ".star" => corners(2 * p.count("pointCount", 5.0), p.num("outerRadius", 100.0), p.num("innerRadius", 50.0), offset),
        ".multifoil" => multifoil(p.count("pointCount", 5.0), p.num("outerRadius", 100.0), p.num("innerRadius", 50.0), offset),
        ".arc" | ".pie" => {
            let r = p.num("radius", 100.0);
            let start = p.num("startAngle", if shape == ".pie" { 45.0 } else { 0.0 });
            let end = p.num("endAngle", 90.0);
            let mut out = if shape == ".pie" {
                vec![Seg::MoveTo([0.0, 0.0]), Seg::LineTo(polar(r, start))]
            } else {
                vec![Seg::MoveTo(polar(r, start))]
            };
            arc_to(&mut out, [0.0, 0.0], r, r, start, -clockwise_sweep(start, end));
            if shape == ".pie" || p.num("closed", 0.0) != 0.0 {
                out.push(Seg::Close);
            }
            out
        }
        ".moon" => moon(p.num("radius", 100.0), p.num("offset", 250.0)),
        ".teardrop" => teardrop(p.num("radius", 100.0), p.num("tail", 200.0), p.num("squeeze", 2.5), p.num("tailWidth", 0.0)),
        ".callout.roundrect" => callout(w, h, p.num("cornerRadius", 25.0), p.point("tail", -50.0, 150.0), p.num("tailWidth", 40.0)),
        ".stamp" => stamp(w, h, p.num("cornerRadius", 5.0), p.num("perforationSize", 40.0), p.num("perforationSpacing", 20.0)),
        ".arrow" | ".wideline" => arrow(
            p.point("start", 0.0, 0.0),
            p.point("end", 250.0, -250.0),
            p.num("lineWidth", 40.0).abs(),
            p.num("headWidth", 120.0).abs(),
            if shape == ".arrow" { p.num("headLength", 130.0).abs() } else { 0.0 },
        ),
        _ => rect_path(-w, -h, w, h),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn defaults() -> impl Fn(&str, i32, f32) -> f32 {
        |_n: &str, _i: i32, f: f32| f
    }

    #[test]
    fn all_outlines_produce_paths() {
        let get = defaults();
        let p = Params::new(&get);
        for def in OUTLINES {
            let path = make_outline(def, &p);
            assert!(!path.is_empty(), "outline {}", def.id);
            assert!(bounds_of(&path).is_some(), "bounds {}", def.id);
        }
    }

    #[test]
    fn parametric_basics() {
        let get = defaults();
        let p = Params::new(&get);
        for s in [".rect", ".circle", ".roundrect", ".plus", ".triangle", ".line", ".poly", ".star", ".arc", ".pie", ".moon", ".arrow", ".stamp"] {
            assert!(!parametric_shape(s, &p).is_empty(), "{s}");
        }
    }

    #[test]
    fn svg_parser_basic() {
        let path = parse_svg_path("M 0 0 L 10 0 L 10 10 Z");
        assert_eq!(path.len(), 4);
        let arc = parse_svg_path("M -95 10 A 95 90 0 0 1 95 10");
        assert!(!arc.is_empty());
        if let Some(last) = arc.last() {
            match last {
                Seg::CubicTo { p, .. } => assert!((p[0] - 95.0).abs() < 1.0 && (p[1] - 10.0).abs() < 1.0, "{p:?}"),
                other => panic!("unexpected {other:?}"),
            }
        }
    }

    #[test]
    fn round_corners_smooths_square() {
        let sq = rect_path(-10.0, -10.0, 10.0, 10.0);
        let rounded = round_corners(&sq, 4.0);
        assert!(rounded.iter().any(|s| matches!(s, Seg::CubicTo { .. })));
    }

    #[test]
    fn outline_bounds_match_size() {
        let get = defaults();
        let p = Params::new(&get);
        let def = find_outline("bookmark").unwrap();
        let path = make_outline(def, &p);
        let b = bounds_of(&path).unwrap();
        assert!((b.2 - b.0 - 120.0).abs() < 1.0, "{b:?}");
    }
}




