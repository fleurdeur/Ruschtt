//! Rust port of `shared/cpp/drawing.{h,cpp}` logic: freehand stroke
//! parsing (`<stroke points="x,y,p;...">`), brush geometry (Band),
//! reveal/taper slicing, brush-mask tests, point-edit knots, and
//! `OutlineSvg` serialization. Canvas painting stays with the renderer.

use crate::path::{contains_point, contours_of, Seg};
use crate::xml::XmlNode;

pub const TOOL_PEN: i32 = 0;
pub const TOOL_BRUSH: i32 = 1;
pub const TOOL_FILL: i32 = 2;
pub const TOOL_ERASER: i32 = 3;

const ALIGHT_PEN_WIDTH: f32 = 0.888;
const ALIGHT_PEN_HARDNESS: f32 = 0.88;
const ALIGHT_BRUSH_WIDTH: f32 = 0.888;
const ALIGHT_BRUSH_HARDNESS: f32 = 0.9;

pub type Pt = [f32; 2];

fn sub(a: Pt, b: Pt) -> Pt { [a[0] - b[0], a[1] - b[1]] }
fn add(a: Pt, b: Pt) -> Pt { [a[0] + b[0], a[1] + b[1]] }
fn mul(a: Pt, s: f32) -> Pt { [a[0] * s, a[1] * s] }
fn dist(a: Pt, b: Pt) -> f32 { let d = sub(a, b); (d[0] * d[0] + d[1] * d[1]).sqrt() }

#[derive(Clone, Debug)]
pub struct FreehandStroke {
    pub tool: i32,
    pub width: f32,
    pub color: [f32; 4],
    pub hardness: f32,
    pub brushed: bool,
    pub min_size: f32,
    pub curve: f32,
    pub spacing: f32,
    pub flow: f32,
    pub fade: f32,
    pub grain: f32,
    pub grain_size: f32,
    pub tip_key: Option<String>,
    pub texture_key: Option<String>,
    pub geometry: Vec<Seg>,
    pub filled: bool,
    pub points: Vec<Pt>,
    pub radius: Vec<f32>,
    pub alpha: Vec<f32>,
}

impl Default for FreehandStroke {
    fn default() -> Self {
        FreehandStroke {
            tool: TOOL_PEN,
            width: 5.0,
            color: [1.0, 1.0, 1.0, 1.0],
            hardness: 1.0,
            brushed: false,
            min_size: 0.0,
            curve: 1.0,
            spacing: 0.0,
            flow: 1.0,
            fade: 0.0,
            grain: 0.0,
            grain_size: 1.0,
            tip_key: None,
            texture_key: None,
            geometry: Vec::new(),
            filled: false,
            points: Vec::new(),
            radius: Vec::new(),
            alpha: Vec::new(),
        }
    }
}

impl FreehandStroke {
    pub fn softness(&self) -> f32 {
        (1.0 - self.hardness) * self.width.max(0.0) / 4.0
    }
    pub fn length(&self) -> f32 {
        self.points.windows(2).map(|w| dist(w[0], w[1])).sum()
    }
}

/// Band geometry from drawing.cpp: circles at each point plus tangent
/// quads between consecutive points (filled union approximation).
pub fn band(pts: &[Pt], radius: &[f32]) -> Vec<Seg> {
    let mut out: Vec<Seg> = Vec::new();
    for (i, p) in pts.iter().enumerate() {
        out.extend(crate::shapes::oval(p[0], p[1], radius[i], radius[i]));
    }
    for i in 0..pts.len().saturating_sub(1) {
        let (a, c) = (pts[i], pts[i + 1]);
        let (r0, r1) = (radius[i], radius[i + 1]);
        let d = dist(a, c);
        if d <= (r0 - r1).abs() + 1e-4 {
            continue;
        }
        let u: Pt = [(c[0] - a[0]) / d, (c[1] - a[1]) / d];
        let n: Pt = [-u[1], u[0]];
        let k = (r0 - r1) / d;
        let h = (1.0 - k * k).max(0.0).sqrt();
        let m1: Pt = [k * u[0] + h * n[0], k * u[1] + h * n[1]];
        let m2: Pt = [k * u[0] - h * n[0], k * u[1] - h * n[1]];
        let mut q: [Pt; 4] = [
            [a[0] + r0 * m1[0], a[1] + r0 * m1[1]],
            [c[0] + r1 * m1[0], c[1] + r1 * m1[1]],
            [c[0] + r1 * m2[0], c[1] + r1 * m2[1]],
            [a[0] + r0 * m2[0], a[1] + r0 * m2[1]],
        ];
        let mut area = 0.0f32;
        for j in 0..4 {
            let p = q[j];
            let n2 = q[(j + 1) % 4];
            area += p[0] * n2[1] - n2[0] * p[1];
        }
        if area < 0.0 {
            q.swap(0, 3);
            q.swap(1, 2);
        }
        out.extend(crate::shapes::polygon(&q, true));
    }
    out
}

pub fn build_geometry(s: &mut FreehandStroke, pts: &[Pt], pressure: &[f32]) {
    if pts.is_empty() {
        return;
    }
    s.points = pts.to_vec();
    let size = |p: f32| -> f32 {
        if s.brushed {
            s.min_size + (1.0 - s.min_size) * p.min(1.0).powf(s.curve)
        } else {
            p
        }
    };
    for (i, pt) in pts.iter().enumerate() {
        let _ = pt;
        let pr = pressure.get(i).cloned().unwrap_or(1.0);
        let r = if s.tool == TOOL_BRUSH { size(pr) } else { 1.0 } * s.width / 2.0;
        s.radius.push(r.max(0.01));
    }
    if s.brushed {
        for &p in pressure {
            s.alpha.push((s.flow * (1.0 - s.fade * (1.0 - p.min(1.0)))).clamp(0.0, 1.0));
        }
    }
    match s.tool {
        TOOL_FILL => {
            s.geometry = crate::shapes::polygon(pts, true);
            s.filled = true;
        }
        TOOL_BRUSH => {
            let radius: Vec<f32> = pressure.iter().map(|&pr| (size(pr) * s.width / 2.0).max(0.01)).collect();
            s.geometry = band(pts, &radius);
            s.filled = true;
        }
        _ => {
            if pts.len() == 1 {
                s.geometry = crate::shapes::oval(pts[0][0], pts[0][1], (s.width / 2.0).max(0.01), (s.width / 2.0).max(0.01));
                s.filled = true;
            } else {
                s.geometry = crate::shapes::polygon(pts, false);
            }
        }
    }
}

fn parse_f32_prefix(s: &str) -> Option<(f32, usize)> {
    let b = s.as_bytes();
    let mut i = 0;
    if i < b.len() && (b[i] == b'-' || b[i] == b'+') {
        i += 1;
    }
    let mut seen_digit = false;
    let mut seen_dot = false;
    while i < b.len() {
        match b[i] {
            b'0'..=b'9' => {
                seen_digit = true;
                i += 1;
            }
            b'.' if !seen_dot => {
                seen_dot = true;
                i += 1;
            }
            b'e' | b'E' => {
                i += 1;
                if i < b.len() && (b[i] == b'-' || b[i] == b'+') {
                    i += 1;
                }
                let mut exp_digits = false;
                while i < b.len() && b[i].is_ascii_digit() {
                    exp_digits = true;
                    i += 1;
                }
                if !exp_digits {
                    i -= 1;
                }
                break;
            }
            _ => break,
        }
    }
    if !seen_digit {
        return None;
    }
    s[..i].parse::<f32>().ok().map(|v| (v, i))
}

pub fn parse_stroke_list(holder: &XmlNode, alight: bool) -> Vec<FreehandStroke> {
    let mut out = Vec::new();
    for n in &holder.children {
        if n.name != "stroke" {
            continue;
        }
        let mut s = FreehandStroke::default();
        s.color = [1.0, 0.0, 0.0, 1.0];
        if let Some(c) = n.attr("color") {
            if let Some(hex) = c.strip_prefix('#') {
                let argb = u32::from_str_radix(hex, 16).unwrap_or(0);
                for i in 0..4 {
                    s.color[i] = ((argb >> (24 - 8 * i)) & 0xff) as f32 / 255.0;
                }
            }
        }
        if let Some(w) = n.attr("width") {
            s.width = w.parse::<f32>().unwrap_or(5.0);
        }
        if let Some(h) = n.attr("hardness") {
            if let Ok(v) = h.parse::<f32>() {
                if v.is_finite() {
                    s.hardness = v.clamp(0.0, 1.0);
                }
            }
        }
        if n.attr("brush").is_some() {
            let number = |name: &str, fallback: f32, lo: f32, hi: f32| -> f32 {
                let f = n.attr(name).and_then(|v| v.parse::<f32>().ok()).unwrap_or(fallback);
                if f.is_finite() { f.clamp(lo, hi) } else { fallback }
            };
            s.brushed = true;
            s.min_size = number("minSize", 0.0, 0.0, 1.0);
            s.curve = number("curve", 1.0, 0.1, 5.0);
            s.spacing = number("spacing", 0.0, 0.0, 2.0);
            s.flow = number("flow", 1.0, 0.0, 1.0);
            s.fade = number("fade", 0.0, 0.0, 1.0);
            s.grain = number("grain", 0.0, 0.0, 1.0);
            s.grain_size = number("grainSize", 1.0, 0.05, 1000.0);
            s.tip_key = n.attr("tip").map(|v| v.to_string());
            s.texture_key = n.attr("texture").map(|v| v.to_string());
            if s.tip_key.is_some() && s.spacing <= 0.0 {
                s.spacing = 0.1;
            }
        }
        if let Some(ty) = n.attr("type") {
            if ty.eq_ignore_ascii_case("brush") {
                s.tool = TOOL_BRUSH;
            } else if ty.eq_ignore_ascii_case("fill") {
                s.tool = TOOL_FILL;
            } else if ty.eq_ignore_ascii_case("eraser") {
                s.tool = TOOL_ERASER;
            }
        }
        let (mut pts, mut pressure) = (Vec::new(), Vec::new());
        if let Some(p) = n.attr("points") {
            for chunk in p.split(';') {
                let mut vals: Vec<f32> = Vec::new();
                let mut rest = chunk;
                loop {
                    let trimmed = rest.trim_start_matches(|c: char| c == ',' || c.is_whitespace());
                    match parse_f32_prefix(trimmed) {
                        Some((f, used)) => {
                            vals.push(f);
                            rest = &trimmed[used..];
                            if vals.len() >= 3 && !rest.contains(',') {
                                // keep consuming like strtof loop but cap storage
                            }
                        }
                        None => break,
                    }
                    if vals.len() > 8 {
                        break;
                    }
                }
                if vals.len() >= 3 && vals[0].is_finite() && vals[1].is_finite() {
                    pts.push([vals[0], vals[1]]);
                    pressure.push(if vals[2].is_finite() { vals[2].max(0.0) } else { 1.0 });
                }
            }
        }
        if alight && (s.tool == TOOL_PEN || s.tool == TOOL_BRUSH) {
            s.width *= if s.tool == TOOL_BRUSH { ALIGHT_BRUSH_WIDTH } else { ALIGHT_PEN_WIDTH };
            s.hardness = s.hardness.min(if s.tool == TOOL_BRUSH { ALIGHT_BRUSH_HARDNESS } else { ALIGHT_PEN_HARDNESS });
        }
        build_geometry(&mut s, &pts, &pressure);
        if s.tool == TOOL_ERASER && n.attr("fill") == Some("true") && pts.len() > 2 {
            s.geometry = crate::shapes::polygon(&pts, true);
            s.filled = true;
        }
        out.push(s);
    }
    out
}

pub fn parse_strokes(drawing: &XmlNode) -> Vec<FreehandStroke> {
    let alight = drawing.attr("strokeLook") == Some("alight");
    parse_stroke_list(drawing, alight)
}

#[derive(Clone, Debug)]
pub struct BrushMask {
    pub strokes: Vec<FreehandStroke>,
    pub on: bool,
    pub invert: bool,
}

impl Default for BrushMask {
    fn default() -> Self {
        BrushMask { strokes: Vec::new(), on: true, invert: false }
    }
}

pub fn parse_paint(node: &XmlNode) -> (Vec<FreehandStroke>, BrushMask) {
    let paint = node.child("paint").map(|p| parse_stroke_list(p, false)).unwrap_or_default();
    let mut mask = BrushMask::default();
    if let Some(m) = node.child("brushMask") {
        mask.strokes = parse_stroke_list(m, false);
        mask.on = m.attr("on") != Some("false");
        mask.invert = m.attr("invert") == Some("true");
    }
    (paint, mask)
}

pub fn brush_masked(mask: &BrushMask) -> bool {
    mask.on && (mask.invert || !mask.strokes.is_empty())
}

/// Stroke outline test: filled geometry contains point, else a band of
/// width/2 around the polyline (approximates Skia's stroked outline).
fn stroke_contains(s: &FreehandStroke, local: Pt) -> bool {
    if s.geometry.is_empty() {
        return false;
    }
    if s.filled {
        return contains_point(&contours_of(&s.geometry), local[0], local[1]);
    }
    band(&s.points, &s.radius.iter().map(|r| r.max(s.width / 2.0)).collect::<Vec<_>>()).is_empty()
        || contains_point(&contours_of(&band(&s.points, &vec![s.width / 2.0; s.points.len()])), local[0], local[1])
}

pub fn brush_mask_hides(mask: &BrushMask, local: Pt) -> bool {
    let mut covered = false;
    for s in mask.strokes.iter().rev() {
        if s.geometry.is_empty() || !stroke_contains(s, local) {
            continue;
        }
        covered = s.tool != TOOL_ERASER && s.color[0] > 0.0;
        break;
    }
    covered != mask.invert
}

pub fn drawing_contains(strokes: &[FreehandStroke], local: Pt) -> bool {
    for s in strokes.iter().rev() {
        if s.geometry.is_empty() || (s.tool != TOOL_ERASER && s.color[0] <= 0.0) {
            continue;
        }
        if stroke_contains(s, local) {
            return s.tool != TOOL_ERASER;
        }
    }
    false
}

pub fn drawing_bounds(strokes: &[FreehandStroke]) -> Option<(f32, f32, f32, f32)> {
    let mut all: Option<(f32, f32, f32, f32)> = None;
    for s in strokes {
        if s.tool == TOOL_ERASER || s.geometry.is_empty() {
            continue;
        }
        let Some(mut r) = crate::shapes::bounds_of(&s.geometry) else { continue };
        if !s.filled {
            r.0 -= s.width / 2.0;
            r.1 -= s.width / 2.0;
            r.2 += s.width / 2.0;
            r.3 += s.width / 2.0;
        }
        let o = s.softness() * 3.0;
        r.0 -= o;
        r.1 -= o;
        r.2 += o;
        r.3 += o;
        all = Some(match all {
            None => r,
            Some(a) => (a.0.min(r.0), a.1.min(r.1), a.2.max(r.2), a.3.max(r.3)),
        });
    }
    all
}

pub fn drawing_strokes_path(strokes: &[FreehandStroke]) -> Vec<Seg> {
    let mut out = Vec::new();
    for s in strokes {
        if s.tool != TOOL_ERASER && s.points.len() > 1 {
            out.extend(crate::shapes::polygon(&s.points, s.tool == TOOL_FILL));
        }
    }
    out
}

#[derive(Clone, Copy, Debug)]
pub struct Reveal {
    pub start: f32,
    pub end: f32,
    pub taper_start: f32,
    pub taper_end: f32,
    pub squeeze: f32,
    pub tapered: bool,
    pub drawings_only: bool,
}

impl Default for Reveal {
    fn default() -> Self {
        Reveal { start: 0.0, end: 1.0, taper_start: 0.0, taper_end: 1.0, squeeze: 0.0, tapered: false, drawings_only: false }
    }
}

impl Reveal {
    /// `get(effect_id, name, fallback) -> value` resolves effect params.
    pub fn of<F: Fn(&str, &str, f32) -> f32>(get: &F) -> Reveal {
        let mut r = Reveal::default();
        if is_drawing_effect_present(get, "absent.drawingprogress") {
            r.start = get("absent.drawingprogress", "start", 0.0).clamp(0.0, 1.0);
            r.end = get("absent.drawingprogress", "end", 1.0).clamp(0.0, 1.0);
        }
        if is_drawing_effect_present(get, "absent.stroketaper") {
            r.taper_start = get("absent.stroketaper", "start", 0.0).clamp(0.0, 1.0);
            r.taper_end = get("absent.stroketaper", "end", 1.0).clamp(0.0, 1.0);
            r.squeeze = get("absent.stroketaper", "squeeze", 0.0).clamp(0.0, 100.0);
            r.tapered = r.taper_start > 0.0 || r.taper_end < 1.0;
            r.drawings_only = get("absent.stroketaper", "style", 0.0) >= 0.5;
            if r.drawings_only {
                r.tapered = r.taper_start < 1.0 || r.taper_end < 1.0;
            }
        }
        r
    }
    pub fn taper(&self, u: f32) -> f32 {
        if self.drawings_only {
            return (self.taper_start + (self.taper_end - self.taper_start) * u).clamp(0.0, 1.0);
        }
        let mut f = 1.0f32;
        if self.taper_start > 0.0 && u < self.taper_start {
            f = f.min(u / self.taper_start);
        }
        if self.taper_end < 1.0 && u > self.taper_end {
            f = f.min((1.0 - u) / (1.0 - self.taper_end));
        }
        f.clamp(0.0, 1.0).powf(1.0 + self.squeeze / 25.0)
    }
}

fn is_drawing_effect_present<F: Fn(&str, &str, f32) -> f32>(_get: &F, _id: &str) -> bool {
    // Presence is encoded by the caller's getter returning non-fallback
    // sentinel handling; default true when any param differs is unreliable,
    // so callers that care pass Reveal::of_with_presence instead.
    true
}

pub fn drawing_effect(id: &str) -> bool {
    matches!(id, "absent.drawingprogress" | "absent.stroketaper" | "absent.strokecolor")
}

/// Slice a stroke polyline between arc lengths lo..hi (drawing.cpp Slice).
pub fn slice(s: &FreehandStroke, lo: f32, hi: f32, step: f32) -> (Vec<Pt>, Vec<f32>, Vec<f32>, Vec<f32>) {
    let (mut pts, mut radius, mut along, mut index) = (Vec::new(), Vec::new(), Vec::new(), Vec::new());
    let p = &s.points;
    if p.len() == 1 {
        pts.push(p[0]);
        radius.push(s.radius[0]);
        along.push(0.0);
        index.push(0.0);
        return (pts, radius, along, index);
    }
    let mut a0 = 0.0f32;
    for i in 0..p.len().saturating_sub(1) {
        let d = dist(p[i], p[i + 1]);
        let a1 = a0 + d;
        let from = lo.max(a0);
        let to = hi.min(a1);
        if to >= from && !(d <= 0.0 && !pts.is_empty()) {
            let mut emit = |a: f32, pts: &mut Vec<Pt>, radius: &mut Vec<f32>, along: &mut Vec<f32>, index: &mut Vec<f32>| {
                let u = if d > 0.0 { (a - a0) / d } else { 0.0 };
                pts.push(add(p[i], mul(sub(p[i + 1], p[i]), u)));
                let r0 = s.radius.get(i).cloned().unwrap_or(0.0);
                let r1 = s.radius.get(i + 1).cloned().unwrap_or(r0);
                radius.push(r0 + (r1 - r0) * u);
                along.push(a);
                index.push(i as f32 + u);
            };
            if pts.is_empty() {
                let a = from;
                let u = if d > 0.0 { (a - a0) / d } else { 0.0 };
                pts.push(add(p[i], mul(sub(p[i + 1], p[i]), u)));
                let r0 = s.radius.get(i).cloned().unwrap_or(0.0);
                let r1 = s.radius.get(i + 1).cloned().unwrap_or(r0);
                radius.push(r0 + (r1 - r0) * u);
                along.push(a);
                index.push(i as f32 + u);
                let _ = &mut emit;
            }
            let pieces = if step > 0.0 { ((to - from) / step).ceil() as i32 } else { 1 }.max(1);
            for k in 1..=pieces {
                let a = from + (to - from) * k as f32 / pieces as f32;
                let u = if d > 0.0 { (a - a0) / d } else { 0.0 };
                pts.push(add(p[i], mul(sub(p[i + 1], p[i]), u)));
                let r0 = s.radius.get(i).cloned().unwrap_or(0.0);
                let r1 = s.radius.get(i + 1).cloned().unwrap_or(r0);
                radius.push(r0 + (r1 - r0) * u);
                along.push(a);
                index.push(i as f32 + u);
            }
        }
        a0 = a1;
    }
    (pts, radius, along, index)
}

/// One visible piece of a stroke after reveal/taper (drawing.cpp EachPiece).
#[derive(Clone, Debug)]
pub struct StrokePiece {
    pub geometry: Vec<Seg>,
    pub filled: bool,
    pub points: Vec<Pt>,
    pub radius: Vec<f32>,
    pub alpha: Vec<f32>,
}

pub fn each_piece(strokes: &[FreehandStroke], reveal: &Reveal) -> Vec<(usize, StrokePiece)> {
    let lengths: Vec<f32> = strokes.iter().map(|s| s.length()).collect();
    let total: f32 = lengths.iter().sum();
    let (start, end) = (reveal.start * total, reveal.end * total);
    let mut out = Vec::new();
    let mut at = 0.0f32;
    for (k, s) in strokes.iter().enumerate() {
        let length = lengths[k];
        let lo = (start - at).max(0.0);
        let hi = (end - at).min(length);
        let seen = if length > 0.0 {
            hi > lo
        } else if total > 0.0 {
            at >= start && at <= end && end > start
        } else {
            reveal.end > reveal.start
        };
        at += length;
        if s.geometry.is_empty() || !seen {
            continue;
        }
        let taper = reveal.tapered && (s.tool == TOOL_PEN || s.tool == TOOL_BRUSH);
        if !taper && lo <= 0.0 && hi >= length {
            out.push((k, StrokePiece { geometry: s.geometry.clone(), filled: s.filled, points: s.points.clone(), radius: s.radius.clone(), alpha: s.alpha.clone() }));
            continue;
        }
        let (mut pts, mut radius, along, index) = slice(s, lo, hi, if taper { (length / 200.0).max(1.5) } else { 0.0 });
        if pts.is_empty() {
            continue;
        }
        let mut alpha: Vec<f32> = Vec::new();
        for &kk in &index {
            if s.alpha.is_empty() {
                break;
            }
            let i = (kk as usize).min(s.alpha.len() - 1);
            let j = (i + 1).min(s.alpha.len() - 1);
            alpha.push(s.alpha[i] + (s.alpha[j] - s.alpha[i]) * (kk - i as f32));
        }
        let piece = if s.tool == TOOL_FILL {
            StrokePiece { geometry: crate::shapes::polygon(&pts, true), filled: true, points: pts.clone(), radius: radius.clone(), alpha }
        } else if taper {
            for i in 0..pts.len() {
                let u = if reveal.drawings_only {
                    index[i] / s.points.len().max(1) as f32
                } else if length > 0.0 {
                    along[i] / length
                } else {
                    0.0
                };
                radius[i] = (radius[i] * reveal.taper(u)).max(0.01);
            }
            StrokePiece { geometry: band(&pts, &radius), filled: true, points: pts.clone(), radius: radius.clone(), alpha }
        } else if s.tool == TOOL_BRUSH {
            StrokePiece { geometry: band(&pts, &radius), filled: true, points: pts.clone(), radius: radius.clone(), alpha }
        } else if pts.len() == 1 {
            let r = (s.width / 2.0).max(0.01);
            StrokePiece { geometry: crate::shapes::oval(pts[0][0], pts[0][1], r, r), filled: true, points: pts.clone(), radius: radius.clone(), alpha }
        } else {
            StrokePiece { geometry: crate::shapes::polygon(&pts, false), filled: false, points: pts.clone(), radius: radius.clone(), alpha }
        };
        let _ = &pts;
        pts.clear();
        out.push((k, piece));
    }
    out
}

/// DrawingProgressPath: sub-path of `path` between length fractions.
pub fn drawing_progress_path(path: &[Seg], start: f32, end: f32) -> Vec<Seg> {
    crate::path::trim_path(path, start as f64, end as f64)
}

/// TaperedStroke: band along path with tapered radius (drawing.cpp).
pub fn tapered_stroke(path: &[Seg], width: f32, reveal: &Reveal) -> Vec<Seg> {
    if !reveal.tapered || reveal.drawings_only || !(width > 0.0) {
        return Vec::new();
    }
    let mut out = Vec::new();
    for contour in contours_of(path) {
        let length = crate::path::contour_length(&contour) as f32;
        if !(length > 0.0) {
            continue;
        }
        let pieces = ((length / (width / 4.0).max(1.5)).ceil() as i32).clamp(8, 600);
        let (mut pts, mut radius) = (Vec::new(), Vec::new());
        for i in 0..=pieces {
            let u = i as f32 / pieces as f32;
            if let Some((pos, _)) = crate::path::pos_tan(&contour, u as f64 * length as f64) {
                pts.push(pos);
                radius.push((width / 2.0 * reveal.taper(u)).max(0.01));
            }
        }
        if !pts.is_empty() {
            out.extend(band(&pts, &radius));
        }
    }
    out
}

// ---- point-edit knots + OutlineSvg ------------------------------------------

#[derive(Clone, Copy, Debug, PartialEq)]
pub enum PieceVerb {
    Move,
    Line,
    Cubic,
    Close,
}

#[derive(Clone, Copy, Debug)]
pub struct Piece {
    pub verb: PieceVerb,
    pub c1: Pt,
    pub c2: Pt,
    pub p: Pt,
}

pub fn pieces(path: &[Seg]) -> Vec<Piece> {
    let mut out = Vec::new();
    for s in path {
        match *s {
            Seg::MoveTo(p) => out.push(Piece { verb: PieceVerb::Move, c1: [0.0; 2], c2: [0.0; 2], p }),
            Seg::LineTo(p) => out.push(Piece { verb: PieceVerb::Line, c1: [0.0; 2], c2: [0.0; 2], p }),
            Seg::CubicTo { c1, c2, p } => out.push(Piece { verb: PieceVerb::Cubic, c1, c2, p }),
            Seg::Close => out.push(Piece { verb: PieceVerb::Close, c1: [0.0; 2], c2: [0.0; 2], p: [0.0; 2] }),
        }
    }
    out
}

#[derive(Clone, Debug, Default)]
pub struct Knot {
    pub p: Pt,
    pub in_pt: Pt,
    pub out_pt: Pt,
    pub has_in: bool,
    pub has_out: bool,
}

#[derive(Clone, Debug, Default)]
pub struct Sub {
    pub knots: Vec<Knot>,
    pub closed: bool,
}

pub fn knots(path: &[Seg]) -> Vec<Sub> {
    let mut subs: Vec<Sub> = Vec::new();
    let mut cur = Sub::default();
    let mut finish = |cur: &mut Sub, closed: bool, subs: &mut Vec<Sub>| {
        if cur.knots.is_empty() {
            cur.closed = closed;
            return;
        }
        if closed && cur.knots.len() > 2 && cur.knots.last().unwrap().p == cur.knots.first().unwrap().p && !cur.knots.last().unwrap().has_out {
            let last = cur.knots.pop().unwrap();
            if !cur.knots[0].has_in && last.has_in {
                cur.knots[0].in_pt = last.in_pt;
                cur.knots[0].has_in = true;
            }
        }
        cur.closed = closed;
        subs.push(std::mem::take(cur));
    };
    for s in pieces(path) {
        match s.verb {
            PieceVerb::Move => finish(&mut cur, false, &mut subs),
            PieceVerb::Close => {
                finish(&mut cur, true, &mut subs);
                continue;
            }
            _ => {}
        }
        let mut next = Knot { p: s.p, ..Default::default() };
        if s.verb == PieceVerb::Cubic {
            if let Some(last) = cur.knots.last_mut() {
                if s.c1 != last.p {
                    last.out_pt = s.c1;
                    last.has_out = true;
                }
            }
            if s.c2 != s.p {
                next.in_pt = s.c2;
                next.has_in = true;
            }
        }
        cur.knots.push(next);
    }
    finish(&mut cur, false, &mut subs);
    subs
}

fn svg_num(v: f32) -> String {
    let mut n = format!("{v:.4}");
    while n.ends_with('0') {
        n.pop();
    }
    if n.ends_with('.') {
        n.pop();
    }
    if n == "-0" { "0".to_string() } else { n }
}

/// OutlineSvg from drawing.cpp (note: segments joined without spaces
/// between commands, exactly as the C++ builder does).
pub fn outline_svg(path: &[Seg]) -> String {
    let pt = |p: Pt| format!("{} {}", svg_num(p[0]), svg_num(p[1]));
    let mut d = String::new();
    for s in pieces(path) {
        match s.verb {
            PieceVerb::Move => d += &format!("M {}", pt(s.p)),
            PieceVerb::Cubic => d += &format!("C {}, {}, {}", pt(s.c1), pt(s.c2), pt(s.p)),
            PieceVerb::Close => d += "Z",
            PieceVerb::Line => d += &format!("L {}", pt(s.p)),
        }
    }
    d
}

#[cfg(test)]
mod tests {
    use super::*;

    fn stroke_xml() -> XmlNode {
        crate::xml::parse_xml("<drawing><stroke color=\"#FF0000FF\" width=\"10\" type=\"pen\" points=\"0,0,1;10,0,0.5;10,10,1\"/></drawing>").unwrap()
    }

    #[test]
    fn parse_stroke_points() {
        let drawing = stroke_xml();
        let strokes = parse_strokes(&drawing);
        assert_eq!(strokes.len(), 1);
        assert_eq!(strokes[0].points.len(), 3);
        assert_eq!(strokes[0].points[1], [10.0, 0.0]);
        assert!((strokes[0].radius[1] - 5.0).abs() < 1e-6);
    }

    #[test]
    fn band_contains_midpoint() {
        let s = parse_strokes(&stroke_xml())[0].clone();
        assert!(stroke_contains(&s, [10.0, 5.0]));
        assert!(drawing_contains(&[s], [5.0, 0.0]));
    }

    #[test]
    fn taper_fades_ends() {
        let r = Reveal { taper_start: 0.25, taper_end: 0.75, tapered: true, ..Default::default() };
        assert_eq!(r.taper(0.0), 0.0);
        assert!((r.taper(0.5) - 1.0).abs() < 1e-6);
        assert_eq!(r.taper(1.0), 0.0);
    }

    #[test]
    fn outline_svg_roundtrip() {
        let path = crate::shapes::polygon(&[[0.0, 0.0], [1.5, 0.0], [1.5, 1.0]], true);
        let svg = outline_svg(&path);
        assert!(svg.starts_with("M 0 0"), "{svg}");
        assert!(svg.contains("Z"), "{svg}");
        let reparsed = crate::shapes::parse_svg_path(&svg);
        assert_eq!(reparsed.len(), path.len());
    }

    #[test]
    fn knots_of_square() {
        let path = crate::shapes::rect_path(0.0, 0.0, 10.0, 10.0);
        let subs = knots(&path);
        assert_eq!(subs.len(), 1);
        assert!(subs[0].closed);
    }
}
