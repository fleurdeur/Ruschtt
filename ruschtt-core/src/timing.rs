//! Rust port of the Kotlin model timing core:
//! - `Easing` data class + `parse`/`isLinear`/`reversed` (model/Keyframes.kt)
//! - keyframe track evaluation `valueAt` + `loopTime` + `blend`
//! - `floats`/`formatFloats`/`parseColor`/`formatColor` (model/Scene.kt)
//! - `VideoTiming` speed-map integration (model/VideoTiming.kt)
//! - speed-curve list operations + `SpeedRamp` presets (model/SpeedCurve.kt)

use crate::numbers::{finite_double, finite_float, java_parse_f32};

// ---- Easing model ----------------------------------------------------------

#[derive(Clone, Debug, Default)]
pub struct Easing {
    pub typ: String,
    pub p: Vec<f32>,
    pub prefixes: Vec<String>,
}

fn java_f32_to_string(v: f32) -> String {
    if v == 0.0 {
        return if v.is_sign_negative() { "-0.0".to_string() } else { "0.0".to_string() };
    }
    if !v.is_finite() {
        return format!("{v}");
    }
    let s = format!("{v}");
    if s.contains('.') || s.contains('e') {
        s
    } else {
        format!("{s}.0")
    }
}

impl Easing {
    pub fn linear() -> Easing {
        Easing { typ: "linear".to_string(), p: Vec::new(), prefixes: Vec::new() }
    }
    pub fn new(typ: &str, p: Vec<f32>, prefixes: Vec<String>) -> Easing {
        Easing { typ: typ.to_string(), p, prefixes }
    }
    pub fn to_string_joined(&self) -> String {
        let mut parts: Vec<String> = Vec::new();
        parts.extend(self.prefixes.iter().cloned());
        parts.push(self.typ.clone());
        parts.extend(self.p.iter().map(|v| java_f32_to_string(*v)));
        parts.join(" ")
    }
    pub fn is_linear(&self) -> bool {
        self.typ == "linear" || (self.typ == "cubicBezier" && self.p == [0.0, 0.0, 1.0, 1.0])
    }
    pub fn at(&self, u: f32) -> f32 {
        crate::easing::ease(&crate::easing::parse_easing(&self.to_string_joined()), u)
    }
    pub fn parse(text: Option<&str>) -> Easing {
        let Some(text) = text else { return Easing::linear() };
        let trimmed = text.trim();
        if trimmed.is_empty() {
            return Easing::linear();
        }
        parse_text(trimmed)
    }
    pub fn reversed(&self) -> Option<Easing> {
        if self.is_linear() {
            return None;
        }
        if let Some(pos) = self.prefixes.iter().rposition(|p| p == "reverse") {
            let mut prefixes = self.prefixes.clone();
            prefixes.remove(pos);
            return Some(Easing { typ: self.typ.clone(), p: self.p.clone(), prefixes });
        }
        if self.typ == "cubicBezier" {
            let q: Vec<f32> = (0..4)
                .map(|i| self.p.get(i).copied().unwrap_or(if i < 2 { 0.0 } else { 1.0 }))
                .collect();
            let rev = Easing {
                typ: self.typ.clone(),
                p: vec![1.0 - q[2], 1.0 - q[3], 1.0 - q[0], 1.0 - q[1]],
                prefixes: self.prefixes.clone(),
            };
            if matches(&rev, self) {
                return None;
            }
            return Some(rev);
        }
        let mut prefixes = self.prefixes.clone();
        prefixes.push("reverse".to_string());
        Some(Easing { typ: self.typ.clone(), p: self.p.clone(), prefixes })
    }
}

pub fn matches(a: &Easing, b: &Easing) -> bool {
    (a.is_linear() && b.is_linear())
        || (a.typ == b.typ && a.p.len() == b.p.len() && a.p.iter().zip(&b.p).all(|(x, y)| (x - y).abs() <= 1e-6))
}

fn parse_text(text: &str) -> Easing {
    let parts: Vec<&str> = text.split_whitespace().collect();
    let mut prefix_end = 0;
    while prefix_end < parts.len() && (parts[prefix_end] == "local" || parts[prefix_end] == "reverse") {
        prefix_end += 1;
    }
    let Some(&typ) = parts.get(prefix_end) else {
        return Easing::linear();
    };
    let count: usize = match typ {
        "linear" => 0,
        "cubicBezier" | "elastic" => 4,
        "cyclic" => 5,
        "random" => {
            if parts.len() - prefix_end - 1 < 6 {
                3
            } else {
                6
            }
        }
        "bounce" | "step" | "elasticStep" => 2,
        _ => return Easing::linear(),
    };
    let mut values: Vec<f32> = Vec::new();
    for part in &parts[prefix_end + 1..] {
        match finite_float(Some(part)) {
            Some(v) => values.push(v),
            None => return Easing::linear(),
        }
    }
    if values.len() < count {
        return Easing::linear();
    }
    let take = if typ == "cyclic" {
        values.len().clamp(5, 7)
    } else {
        count
    };
    values.truncate(take);
    Easing {
        typ: typ.to_string(),
        p: values,
        prefixes: parts[..prefix_end].iter().map(|s| s.to_string()).collect(),
    }
}

// ---- floats / colors --------------------------------------------------------

pub fn floats(text: Option<&str>, defaults: &[f32]) -> Vec<f32> {
    let mut parsed: Vec<Option<f32>> = match text {
        Some(t) => t.split(',').map(|p| finite_float(Some(p.trim()))).collect(),
        None => Vec::new(),
    };
    while matches!(parsed.last(), Some(None)) {
        parsed.pop();
    }
    let n = parsed.len().max(defaults.len());
    (0..n)
        .map(|i| parsed.get(i).copied().flatten().or_else(|| defaults.get(i).copied()).unwrap_or(0.0))
        .collect()
}

pub fn format_floats(values: &[f32]) -> String {
    values
        .iter()
        .map(|v| format!("{:.6}", if v.is_finite() { *v } else { 0.0 }))
        .collect::<Vec<_>>()
        .join(",")
}

pub fn parse_color(text: Option<&str>) -> Option<i32> {
    let t = text?;
    let hex = t.strip_prefix('#')?;
    if hex.len() != 8 {
        return None;
    }
    let (sign, digits) = if let Some(d) = hex.strip_prefix('-') {
        (-1i64, d)
    } else if let Some(d) = hex.strip_prefix('+') {
        (1i64, d)
    } else {
        (1i64, hex)
    };
    let v = i64::from_str_radix(digits, 16).ok()?;
    Some((sign * v) as i32)
}

pub fn format_color(argb: i32) -> String {
    format!("#{:08x}", argb as u32)
}

// ---- keyframe tracks --------------------------------------------------------

#[derive(Clone, Debug, Default)]
pub struct Keyframe {
    pub t: f32,
    pub v: String,
    pub e: Option<String>,
    pub gen: Option<String>,
    pub extra: Vec<(String, String)>,
}

pub fn blend(a: &str, b: &str, u: f32) -> String {
    if a.starts_with('#') && b.starts_with('#') {
        let (Some(x), Some(y)) = (parse_color(Some(a)), parse_color(Some(b))) else {
            return a.to_string();
        };
        let mut out: i32 = 0;
        for shift in [24, 16, 8, 0] {
            let from = ((x as u32) >> shift) & 0xFF;
            let to = ((y as u32) >> shift) & 0xFF;
            let mixed = ((from as f32 + (to as f32 - from as f32) * u).round() as i32).clamp(0, 255);
            out |= mixed << shift;
        }
        return format_color(out);
    }
    let pa = parse_bool_strict(a);
    let pb = parse_bool_strict(b);
    if let (Some(p), Some(q)) = (pa, pb) {
        let from = if p { 1.0f32 } else { 0.0 };
        let to = if q { 1.0f32 } else { 0.0 };
        return (from + (to - from) * u >= 0.5).to_string();
    }
    let x: Vec<Option<f32>> = a.split(',').map(|p| finite_float(Some(p.trim()))).collect();
    let y: Vec<Option<f32>> = b.split(',').map(|p| finite_float(Some(p.trim()))).collect();
    if x.len() != y.len() || x.iter().any(|v| v.is_none()) || y.iter().any(|v| v.is_none()) {
        return if u < 1.0 { a.to_string() } else { b.to_string() };
    }
    let mixed: Vec<f32> = x.iter().zip(&y).map(|(p, q)| p.unwrap() + (q.unwrap() - p.unwrap()) * u).collect();
    format_floats(&mixed)
}

fn parse_bool_strict(s: &str) -> Option<bool> {
    match s {
        "true" => Some(true),
        "false" => Some(false),
        _ => None,
    }
}

fn loop_time(t: f32, start: f32, end: f32, loop_attr: Option<&str>, loop_pause_attr: Option<&str>) -> f32 {
    let mode = match loop_attr {
        Some("repeat") => 1,
        Some("pingpong") => 2,
        _ => return t,
    };
    let span = end - start;
    if span <= 1e-6 || t < start {
        return t;
    }
    let pause = loop_pause_attr
        .and_then(|s| java_parse_f32(s))
        .filter(|v| v.is_finite())
        .unwrap_or(0.0)
        .clamp(0.0, 0.95);
    let cycle = if mode == 2 { 2.0 * span + pause } else { span + pause };
    let phase = (t - start) % cycle;
    if phase < span {
        start + phase
    } else if mode == 1 || phase < span + pause {
        end
    } else if phase < 2.0 * span + pause {
        start + (2.0 * span + pause - phase)
    } else {
        start
    }
}

/// `XmlNode.keyframes` (model/Keyframes.kt): kf children sorted by t;
/// missing/unparseable t becomes 0 (kept), non-finite parsed t drops the key.
pub fn keys_of_node(node: &crate::xml::XmlNode) -> Vec<Keyframe> {
    let mut out: Vec<Keyframe> = Vec::new();
    for n in node.children.iter().filter(|c| c.name == "kf") {
        let t = match n.attr("t") {
            Some(s) => match java_parse_f32(s) {
                Some(v) if v.is_finite() => v,
                Some(_) => continue,
                None => 0.0,
            },
            None => 0.0,
        };
        let extra: Vec<(String, String)> = n
            .attrs
            .iter()
            .filter(|(k, _)| !matches!(k.as_str(), "t" | "v" | "e" | "gen"))
            .cloned()
            .collect();
        out.push(Keyframe {
            t,
            v: n.attr("v").unwrap_or("").to_string(),
            e: n.attr("e").map(|s| s.to_string()),
            gen: n.attr("gen").map(|s| s.to_string()),
            extra,
        });
    }
    out.sort_by(|a, b| a.t.partial_cmp(&b.t).unwrap_or(std::cmp::Ordering::Equal));
    out
}

pub fn value_at_track(
    keys: &[Keyframe],
    time: f32,
    fallback: Option<&str>,
    loop_attr: Option<&str>,
    loop_pause_attr: Option<&str>,
) -> Option<String> {
    if keys.is_empty() {
        return fallback.map(|s| s.to_string());
    }
    let t = loop_time(time, keys.first().unwrap().t, keys.last().unwrap().t, loop_attr, loop_pause_attr);
    if t <= keys.first().unwrap().t {
        return Some(keys.first().unwrap().v.clone());
    }
    if t >= keys.last().unwrap().t {
        return Some(keys.last().unwrap().v.clone());
    }
    let next = keys.iter().position(|k| k.t > t)?;
    let a = &keys[next - 1];
    let b = &keys[next];
    let span = b.t - a.t;
    if span <= 0.0 {
        return Some(b.v.clone());
    }
    let u = (t - a.t) / span;
    let factor = match &b.e {
        None => u,
        Some(easing) if easing.is_empty() => u,
        Some(easing) => {
            let parsed = Easing::parse(Some(easing));
            if parsed.typ == "cubicBezier" {
                parsed.at(u)
            } else {
                crate::easing::ease(&crate::easing::parse_easing(easing), u)
            }
        }
    };
    Some(blend(&a.v, &b.v, factor))
}

// ---- VideoTiming ------------------------------------------------------------

pub const MIN_SPEED: f64 = 0.00001;
pub const SLOWEST_SPEED: f64 = 0.05;
pub const FASTEST_SPEED: f64 = 100.0;

#[derive(Clone, Copy, Debug)]
struct Point {
    media: f64,
    speed: f64,
    item: f64,
}

pub struct VideoTiming {
    origin: f64,
    points: Vec<Point>,
    span: f64,
    remap: Option<Box<dyn Fn(f32) -> Option<f64>>>,
}

impl VideoTiming {
    /// `speed_keys`: (t_ns, v_text, ease) as stored in the speedMap node.
    /// `constant_speed`: fallback speed when the map has no finite value.
    pub fn new(
        origin: f64,
        span_ms: f64,
        speed_keys: &[(f32, String, Option<String>)],
        constant_speed: f64,
        remap: Option<Box<dyn Fn(f32) -> Option<f64>>>,
    ) -> VideoTiming {
        let span = span_ms.max(1.0);
        let mut seen_t: Vec<f32> = Vec::new();
        let keys: Vec<&(f32, String, Option<String>)> = speed_keys
            .iter()
            .filter(|(t, v, _)| {
                if seen_t.contains(t) {
                    return false;
                }
                seen_t.push(*t);
                finite_double(Some(v)).is_some()
            })
            .collect();
        let mut samples: Vec<(f64, f64)> = Vec::new();
        if keys.is_empty() {
            samples.push((0.0, constant_speed.clamp(SLOWEST_SPEED, FASTEST_SPEED)));
        } else {
            let first = keys[0];
            samples.push((
                first.0 as f64 / 1_000_000.0,
                finite_double(Some(&first.1)).unwrap_or(1.0).clamp(MIN_SPEED, FASTEST_SPEED),
            ));
            for w in keys.windows(2) {
                let (a, b) = (w[0], w[1]);
                let easing_model = Easing::parse(b.2.as_deref());
                let (av, bv) = (
                    finite_double(Some(&a.1)).unwrap_or(1.0),
                    finite_double(Some(&b.1)).unwrap_or(1.0),
                );
                let raw_count: i32 = if easing_model.is_linear() {
                    1
                } else {
                    (((b.0 - a.0) as f64) / 50_000_000.0).ceil() as i32
                };
                let count: usize = raw_count.clamp(1, 250) as usize;
                let eased: Option<Vec<f32>> = if easing_model.is_linear() {
                    None
                } else {
                    let easing_text = b.2.clone().unwrap_or_default();
                    let parsed = crate::easing::parse_easing(&easing_text);
                    Some(
                        (1..=count)
                            .map(|i| crate::easing::ease(&parsed, i as f32 / count as f32))
                            .collect(),
                    )
                };
                for i in 1..=count {
                    let u = i as f32 / count as f32;
                    let value = av + (bv - av) * (eased.as_ref().map(|e| e[i - 1] as f64).unwrap_or(u as f64));
                    samples.push((
                        (a.0 + (b.0 - a.0) * u) as f64 / 1_000_000.0,
                        value.clamp(MIN_SPEED, FASTEST_SPEED),
                    ));
                }
            }
        }
        let mut item = 0.0f64;
        let mut points: Vec<Point> = Vec::with_capacity(samples.len());
        for (i, &(media, speed)) in samples.iter().enumerate() {
            if i > 0 {
                item += 2.0 * (media - samples[i - 1].0) / (speed + samples[i - 1].1);
            }
            points.push(Point { media, speed, item });
        }
        VideoTiming { origin, points, span, remap }
    }

    fn remapped(&self, local_ms: f64) -> Option<f64> {
        let f = self.remap.as_ref()?;
        let v = f((local_ms / self.span) as f32).filter(|x| x.is_finite()).unwrap_or(0.0);
        Some(v * 1000.0)
    }

    fn item_at(&self, media: f64) -> f64 {
        let first = self.points.first().unwrap();
        let last = self.points.last().unwrap();
        if media <= first.media {
            return first.item + (media - first.media) / first.speed;
        }
        if media >= last.media {
            return last.item + (media - last.media) / last.speed;
        }
        let next = self.points.iter().position(|p| p.media > media).unwrap();
        let (a, b) = (self.points[next - 1], self.points[next]);
        let acceleration = (b.speed - a.speed) / (b.item - a.item);
        let distance = media - a.media;
        let time = if acceleration.abs() < 1e-12 {
            distance / a.speed
        } else {
            2.0 * distance / ((a.speed * a.speed + 2.0 * acceleration * distance).sqrt() + a.speed)
        };
        a.item + time
    }

    fn media_at(&self, item: f64) -> f64 {
        let first = self.points.first().unwrap();
        let last = self.points.last().unwrap();
        if item <= first.item {
            return first.media + (item - first.item) * first.speed;
        }
        if item >= last.item {
            return last.media + (item - last.item) * last.speed;
        }
        let next = self.points.iter().position(|p| p.item > item).unwrap();
        let (a, b) = (self.points[next - 1], self.points[next]);
        let elapsed = item - a.item;
        a.media + a.speed * elapsed + (b.speed - a.speed) * elapsed * elapsed / (2.0 * (b.item - a.item))
    }

    pub fn media_ms(&self, local_ms: f64) -> f64 {
        self.remapped(local_ms).unwrap_or_else(|| self.media_at(self.item_at(self.origin) + local_ms))
    }

    pub fn local_ms(&self, media_ms: f64) -> f64 {
        if self.remap.is_none() {
            return self.item_at(media_ms) - self.item_at(self.origin);
        }
        let mut best = 0.0f64;
        let mut best_diff = f64::INFINITY;
        for i in 0..=400 {
            let cand = self.span * i as f64 / 400.0;
            let d = (self.remapped(cand).unwrap() - media_ms).abs();
            if d < best_diff {
                best_diff = d;
                best = cand;
            }
        }
        best
    }

    pub fn speed(&self, local_ms: f64) -> f32 {
        if self.remap.is_some() {
            let at = local_ms.clamp(1.0, (self.span - 1.0).max(1.0));
            return ((self.remapped(at + 1.0).unwrap() - self.remapped(at - 1.0).unwrap()).abs() / 2.0) as f32;
        }
        let item = self.item_at(self.origin) + local_ms;
        if item <= self.points.first().unwrap().item {
            return self.points.first().unwrap().speed as f32;
        }
        if item >= self.points.last().unwrap().item {
            return self.points.last().unwrap().speed as f32;
        }
        let next = self.points.iter().position(|p| p.item > item).unwrap();
        let (a, b) = (self.points[next - 1], self.points[next]);
        (a.speed + (b.speed - a.speed) * (item - a.item) / (b.item - a.item)) as f32
    }
}

// ---- speed-curve lists --------------------------------------------------------

#[derive(Clone, Debug, PartialEq)]
pub struct CurvePoint {
    pub u: f32,
    pub speed: f32,
    pub ease: Option<String>,
}

pub const RAMP_EASE: &str = "cubicBezier 0.42 0.0 0.58 1.0";

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum SpeedRamp {
    Montage,
    Hero,
    Bullet,
    JumpCut,
    FlashIn,
    FlashOut,
}

impl SpeedRamp {
    pub fn points(&self) -> Vec<(f32, f32)> {
        (match self {
            SpeedRamp::Montage => &[(0.0, 1.0), (0.25, 2.5), (0.5, 0.6), (0.75, 2.5), (1.0, 1.0)][..],
            SpeedRamp::Hero => &[(0.0, 2.5), (0.4, 0.3), (0.6, 0.3), (1.0, 2.5)][..],
            SpeedRamp::Bullet => &[(0.0, 3.0), (0.3, 0.2), (0.7, 0.2), (1.0, 3.0)][..],
            SpeedRamp::JumpCut => &[(0.0, 1.0), (0.4, 1.0), (0.5, 4.0), (0.6, 1.0), (1.0, 1.0)][..],
            SpeedRamp::FlashIn => &[(0.0, 4.0), (0.4, 1.0), (1.0, 1.0)][..],
            SpeedRamp::FlashOut => &[(0.0, 1.0), (0.6, 1.0), (1.0, 4.0)][..],
        })
        .to_vec()
    }
    pub fn curve(&self) -> Vec<CurvePoint> {
        self.points()
            .iter()
            .enumerate()
            .map(|(i, &(u, speed))| CurvePoint {
                u,
                speed,
                ease: if i > 0 { Some(RAMP_EASE.to_string()) } else { None },
            })
            .collect()
    }
    pub fn all() -> [SpeedRamp; 6] {
        [
            SpeedRamp::Montage,
            SpeedRamp::Hero,
            SpeedRamp::Bullet,
            SpeedRamp::JumpCut,
            SpeedRamp::FlashIn,
            SpeedRamp::FlashOut,
        ]
    }
}

pub fn matching_ramp(points: &[CurvePoint]) -> Option<SpeedRamp> {
    const MATCH: f32 = 0.01;
    SpeedRamp::all().iter().copied().find(|ramp| {
        let curve = ramp.curve();
        curve.len() == points.len()
            && curve
                .iter()
                .zip(points)
                .all(|(a, b)| (a.u - b.u).abs() < MATCH && (a.speed - b.speed).abs() < MATCH && a.ease == b.ease)
    })
}

pub fn speed_at(points: &[CurvePoint], u: f32) -> f32 {
    assert!(!points.is_empty(), "speed_at on empty curve");
    if u <= points.first().unwrap().u {
        return points.first().unwrap().speed;
    }
    if u >= points.last().unwrap().u {
        return points.last().unwrap().speed;
    }
    let next = points.iter().position(|p| p.u > u).unwrap();
    let (a, b) = (&points[next - 1], &points[next]);
    let easing = Easing::parse(b.ease.as_deref());
    let x = (u - a.u) / (b.u - a.u);
    a.speed + (b.speed - a.speed) * if easing.is_linear() { x } else { easing.at(x) }
}

pub fn outline(points: &[CurvePoint], steps: i32) -> Vec<(f32, f32)> {
    assert!(!points.is_empty(), "outline on empty curve");
    let mut out = vec![(points.first().unwrap().u, points.first().unwrap().speed)];
    let steps = steps.max(0);
    for w in points.windows(2) {
        let (a, b) = (w[0].clone(), w[1].clone());
        let easing = Easing::parse(b.ease.as_deref());
        for i in 0..steps {
            let u = (i as f32 + 1.0) / steps as f32;
            let e = if easing.is_linear() { u } else { easing.at(u) };
            out.push((a.u + (b.u - a.u) * u, a.speed + (b.speed - a.speed) * e));
        }
    }
    out
}

pub const CURVE_GAP: f32 = 0.04;
pub const CURVE_MOST_POINTS: usize = 10;

pub fn moved(points: &[CurvePoint], index: usize, u: f32, speed: f32) -> Vec<CurvePoint> {
    if index >= points.len() {
        return points.to_vec();
    }
    let x = if index == 0 {
        0.0
    } else if index == points.len() - 1 {
        1.0
    } else {
        let lo = points[index - 1].u + CURVE_GAP;
        let hi = points[index + 1].u - CURVE_GAP;
        if lo <= hi {
            u.clamp(lo, hi)
        } else {
            points[index].u
        }
    };
    let mut out = points.to_vec();
    out[index] = CurvePoint { u: x, speed, ease: out[index].ease.clone() };
    out
}

pub fn with_point_near(points: &[CurvePoint], u: f32) -> Option<(Vec<CurvePoint>, usize)> {
    if points.len() < 2 || points.len() >= CURVE_MOST_POINTS {
        return None;
    }
    let clear = |x: f32| points.iter().all(|p| (p.u - x).abs() >= CURVE_GAP);
    let widest = points
        .windows(2)
        .enumerate()
        .max_by(|(_, p), (_, q)| {
            (p[1].u - p[0].u)
                .partial_cmp(&(q[1].u - q[0].u))
                .unwrap_or(std::cmp::Ordering::Equal)
        })
        .map(|(i, _)| i)
        .unwrap_or(0);
    let (a, b) = (&points[widest], &points[widest + 1]);
    let x = if (0.0..=1.0).contains(&u) && clear(u) {
        u
    } else {
        let mid = (a.u + b.u) / 2.0;
        if clear(mid) {
            mid
        } else {
            return None;
        }
    };
    let index = points.iter().position(|p| p.u > x).unwrap_or(points.len());
    let mut out: Vec<CurvePoint> = points[..index].to_vec();
    out.push(CurvePoint { u: x, speed: speed_at(points, x), ease: points[index].ease.clone() });
    out.extend_from_slice(&points[index..]);
    Some((out, index))
}

pub fn without(points: &[CurvePoint], index: usize) -> Vec<CurvePoint> {
    if index >= 1 && index < points.len().saturating_sub(1) {
        points.iter().enumerate().filter(|(i, _)| *i != index).map(|(_, p)| p.clone()).collect()
    } else {
        points.to_vec()
    }
}

pub fn flat_curve(speed: f32, count: usize) -> Vec<CurvePoint> {
    (0..count)
        .map(|i| CurvePoint {
            u: i as f32 / (count - 1) as f32,
            speed,
            ease: if i > 0 { Some(RAMP_EASE.to_string()) } else { None },
        })
        .collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn easing_model_parse_rules() {
        assert!(Easing::parse(Some("linear")).is_linear());
        assert!(Easing::parse(None).is_linear());
        assert!(Easing::parse(Some("cubicBezier 0 0 1 1")).is_linear());
        assert!(!Easing::parse(Some("cubicBezier 0.42 0 0.58 1")).is_linear());
        assert!(Easing::parse(Some("cubicBezier 0.42 0")).is_linear()); // too few -> Linear
        let cyc = Easing::parse(Some("cyclic 1 2 3 4 5 6 7"));
        assert_eq!(cyc.p.len(), 7);
    }

    #[test]
    fn easing_reversed() {
        // Symmetric ease-in-out reversed is itself -> None (Kotlin takeUnless matches).
        let sym = Easing::parse(Some("cubicBezier 0.42 0 0.58 1"));
        assert!(sym.reversed().is_none());
        let e = Easing::parse(Some("cubicBezier 0.42 0 1 1"));
        let r = e.reversed().unwrap();
        assert_eq!(r.p.len(), 4);
        assert!((r.p[2] - 0.58).abs() < 1e-6 && (r.p[3] - 1.0).abs() < 1e-6);
        assert!(Easing::linear().reversed().is_none());
        let b = Easing::parse(Some("bounce 1 0.5"));
        assert_eq!(b.reversed().unwrap().prefixes, vec!["reverse"]);
        assert!(b.reversed().unwrap().reversed().unwrap().prefixes.is_empty());
    }

    #[test]
    fn blend_cases() {
        assert_eq!(blend("0", "10", 0.5), "5.000000");
        assert_eq!(blend("#00000000", "#FFFFFFFF", 0.5), "#80808080");
        assert_eq!(blend("true", "false", 0.4), "true");
        assert_eq!(blend("true", "false", 0.6), "false");
        assert_eq!(blend("abc", "1,2", 0.5), "abc");
    }

    #[test]
    fn timing_constant_speed_is_identity() {
        let vt = VideoTiming::new(0.0, 1000.0, &[], 2.0, None);
        assert!((vt.media_ms(500.0) - 1000.0).abs() < 1e-9);
        assert!((vt.local_ms(1000.0) - 500.0).abs() < 1e-9);
        assert_eq!(vt.speed(100.0), 2.0);
    }

    #[test]
    fn speed_curve_ops() {
        let pts = flat_curve(2.0, 5);
        assert_eq!(pts.len(), 5);
        assert_eq!(speed_at(&pts, 0.5), 2.0);
        assert_eq!(matching_ramp(&SpeedRamp::Hero.curve()), Some(SpeedRamp::Hero));
        let moved = moved(&pts, 2, 0.9, 3.0);
        assert_eq!(moved[2].speed, 3.0);
        // clamped by neighbour-gap: hi = pts[3].u - CURVE_GAP = 0.75 - 0.04
        assert!((moved[2].u - 0.71).abs() < 1e-6);
    }

    #[test]
    fn floats_and_colors() {
        // trailing nulls dropped first; defaults only fill missing slots
        assert_eq!(floats(Some("1,2,x"), &[9.0]), vec![1.0, 2.0]);
        assert_eq!(floats(Some("1,x,3"), &[9.0, 8.0, 7.0]), vec![1.0, 8.0, 3.0]);
        assert_eq!(format_floats(&[1.0, 2.5]), "1.000000,2.500000");
        assert_eq!(parse_color(Some("#FF8000FF")), Some(0xFF8000FFu32 as i32));
        assert_eq!(format_color(0xFF8000FFu32 as i32), "#ff8000ff");
    }
}
