//! Rust port of the portable parts of `shared/cpp/styles.cpp`:
//! blend-mode canonicalization + the shader blend formulas (as CPU math),
//! `PremulOpacity`, gradient parsing/sampling, stroke/edge/shadow parsing,
//! and `ColorAt`. Canvas painting stays with the renderer.

use crate::scene::{parse_anim, Anim};
use crate::xml::XmlNode;

pub fn canonical_blend(id: &str) -> &str {
    match id {
        "difference" => "diff",
        "add" => "linear-dodge",
        "luminosity" => "luminance",
        other => other,
    }
}

pub fn is_normal(id: &str) -> bool {
    id.is_empty() || id == "normal"
}

/// Modes implemented as Skia blend modes in SetBlend (not shader colors).
pub fn skia_blend_mode(id: &str) -> Option<&'static str> {
    match canonical_blend(id) {
        "screen" => Some("screen"),
        "mask" => Some("dst-in"),
        "exclude" => Some("dst-out"),
        "clipping-mask" => Some("src-atop"),
        _ => None,
    }
}

fn luma(c: [f32; 3]) -> f32 {
    c[0] * 0.299 + c[1] * 0.587 + c[2] * 0.114
}
fn hi_of(c: [f32; 3]) -> f32 {
    c[0].max(c[1]).max(c[2])
}
fn lo_of(c: [f32; 3]) -> f32 {
    c[0].min(c[1]).min(c[2])
}
fn hue_shape(c: [f32; 3]) -> [f32; 3] {
    let (hi, lo) = (hi_of(c), lo_of(c));
    if hi > lo {
        [(c[0] - lo) / (hi - lo), (c[1] - lo) / (hi - lo), (c[2] - lo) / (hi - lo)]
    } else {
        [1.0, 1.0, 1.0]
    }
}
fn hard_channel(light: f32, base: f32) -> f32 {
    if light <= 0.5 {
        base * 2.0 * light
    } else {
        1.0 - (1.0 - base) * (2.0 - 2.0 * light)
    }
}

/// Shader blend formulas from styles.cpp kShaderModes.
/// `s` = source color, `b` = backdrop (destination) color, both straight
/// (unpremultiplied) 0..1. Returns blended straight color clamped 0..1,
/// or None for modes handled as Skia blend modes / unknown.
pub fn blend_rgb(id_in: &str, s: [f32; 3], b: [f32; 3]) -> Option<[f32; 3]> {
    let id = canonical_blend(id_in);
    let sep = |f: &dyn Fn(f32, f32) -> f32| -> [f32; 3] { [f(s[0], b[0]), f(s[1], b[1]), f(s[2], b[2])] };
    let out = match id {
        "multiply" => sep(&|s, b| s * b),
        "diff" => sep(&|s, b| (b - s).abs()),
        "exclusion" => sep(&|s, b| s + b - 2.0 * s * b),
        "lighten" => sep(&|s, b| s.max(b)),
        "darken" => sep(&|s, b| s.min(b)),
        "lighter-color" => {
            if luma(s) > luma(b) { s } else { b }
        }
        "darker-color" => {
            if luma(s) < luma(b) { s } else { b }
        }
        "color-burn" => sep(&|s, b| {
            if b >= 1.0 { 1.0 } else { 1.0 - ((1.0 - b) / s.max(1e-6)).min(1.0) }
        }),
        "linear-burn" => sep(&|s, b| s + b - 1.0),
        "color-dodge" => sep(&|s, b| {
            if b <= 0.0 { 0.0 } else { (b / (1.0 - s).max(1e-6)).min(1.0) }
        }),
        "linear-dodge" => sep(&|s, b| s + b),
        "overlay" => sep(&|s, b| hard_channel(b, s)),
        "soft-light" => sep(&|s, b| 0.5 * (b + hard_channel(s, b))),
        "hard-light" => sep(&|s, b| hard_channel(s, b)),
        "soft-overlay" => sep(&|s, b| 0.5 * (b + hard_channel(b, s))),
        "vivid-light" => sep(&|s, b| {
            if s <= 0.5 {
                if b >= 1.0 { 1.0 } else { 1.0 - ((1.0 - b) / (2.0 * s).max(1e-6)).min(1.0) }
            } else if b <= 0.0 {
                0.0
            } else {
                (b / (2.0 - 2.0 * s).max(1e-6)).min(1.0)
            }
        }),
        "linear-light" => sep(&|s, b| b + 2.0 * s - 1.0),
        "pin-light" => sep(&|s, b| {
            if s <= 0.5 {
                b.min(2.0 * s)
            } else {
                b.max(2.0 * s - 1.0)
            }
        }),
        "hue" => {
            let (hi, lo) = (hi_of(b), lo_of(b));
            let hs = hue_shape(s);
            [lo + (hi - lo) * hs[0], lo + (hi - lo) * hs[1], lo + (hi - lo) * hs[2]]
        }
        "saturation" => {
            let hi = hi_of(s);
            let sat = if hi > 0.0 { (hi - lo_of(s)) / hi } else { 0.0 };
            let hb = hi_of(b);
            let hsb = hue_shape(b);
            [
                hb * (1.0 - sat * (1.0 - hsb[0])),
                hb * (1.0 - sat * (1.0 - hsb[1])),
                hb * (1.0 - sat * (1.0 - hsb[2])),
            ]
        }
        "color" => {
            let d = luma(b) - luma(s);
            [s[0] + d, s[1] + d, s[2] + d]
        }
        "luminance" => {
            let d = luma(s) - luma(b);
            [b[0] + d, b[1] + d, b[2] + d]
        }
        "subtract" => sep(&|s, b| b - s),
        "divide" => sep(&|s, b| b / s.max(1e-6)),
        "screen" => sep(&|s, b| 1.0 - (1.0 - s) * (1.0 - b)),
        "normal" => s,
        _ => return None,
    };
    Some([out[0].clamp(0.0, 1.0), out[1].clamp(0.0, 1.0), out[2].clamp(0.0, 1.0)])
}

/// Pixel-level shader-blend composite (styles.cpp main()): straight RGBA
/// in/out. `again` is extra opacity multiplier (premul path), 1.0 normally.
pub fn composite_pixel(id: &str, src: [u8; 4], dst: [u8; 4], again: f32) -> [u8; 4] {
    let sa = src[3] as f32 / 255.0;
    let da = dst[3] as f32 / 255.0;
    if sa <= 0.0 {
        return dst;
    }
    let s = [src[0] as f32 / 255.0, src[1] as f32 / 255.0, src[2] as f32 / 255.0];
    let b = if da > 0.0 {
        [dst[0] as f32 / 255.0, dst[1] as f32 / 255.0, dst[2] as f32 / 255.0]
    } else {
        [0.0, 0.0, 0.0]
    };
    let Some(mixed) = blend_rgb(id, s, b) else {
        // Unknown/skia-handled modes fall through to normal over.
        let a = sa * again.clamp(0.0, 1.0);
        let mut out = [0u8; 4];
        for i in 0..3 {
            out[i] = (src[i] as f32 * a + dst[i] as f32 * (1.0 - a)).round().clamp(0.0, 255.0) as u8;
        }
        out[3] = dst[3];
        return out;
    };
    let w = sa * again.max(0.0);
    let alpha = sa + da * (1.0 - sa);
    let src_pm = [s[0] * sa, s[1] * sa, s[2] * sa];
    let dst_pm = [b[0] * da, b[1] * da, b[2] * da];
    let mut rgb = [0.0f32; 3];
    for i in 0..3 {
        rgb[i] = (1.0 - da) * src_pm[i] + (1.0 - w) * dst_pm[i] + w * da * mixed[i];
        rgb[i] = rgb[i].min(alpha);
    }
    let mut out = [255u8; 4];
    for i in 0..3 {
        let straight = if alpha > 0.0 { rgb[i] / alpha } else { 0.0 };
        out[i] = (straight.clamp(0.0, 1.0) * 255.0).round() as u8;
    }
    out[3] = (alpha.clamp(0.0, 1.0) * 255.0).round() as u8;
    out
}

pub fn color_at(a: &Anim, t: f32, fallback: [f32; 4], alpha: f32) -> [f32; 4] {
    if a.empty() {
        return [fallback[0], fallback[1], fallback[2], (fallback[3] * alpha).clamp(0.0, 1.0)];
    }
    [
        a.get(1, t, fallback[0]),
        a.get(2, t, fallback[1]),
        a.get(3, t, fallback[2]),
        (a.get(0, t, fallback[3]) * alpha).clamp(0.0, 1.0),
    ]
}

/// PremulOpacity(l, timeMs) with premulBlend assumed on: opacity at the
/// layer's local time times motion opacity, clamped. Callers gate on the
/// layer's premulBlend flag (-1 = unused) as in styles.cpp.
pub fn premul_opacity(l: &crate::scene::SceneLayer, time_ms: f64) -> f32 {
    (l.opacity.get(0, l.local_time(time_ms), 1.0) * crate::motion::motion_opacity(l, time_ms)).clamp(0.0, 1.0)
}

// ---- gradient -----------------------------------------------------------------

#[derive(Clone, Debug)]
pub struct Gradient {
    pub present: bool,
    pub typ: String,
    pub start_color: [f32; 4],
    pub end_color: [f32; 4],
    pub start: [f32; 2],
    pub end: [f32; 2],
}

impl Default for Gradient {
    fn default() -> Self {
        Gradient {
            present: false,
            typ: "linear".to_string(),
            start_color: [1.0, 0.0, 0.0, 0.0],
            end_color: [1.0, 1.0, 1.0, 1.0],
            start: [0.0, 0.0],
            end: [1.0, 1.0],
        }
    }
}

pub fn parse_gradient(node: &XmlNode) -> Gradient {
    let mut g = Gradient::default();
    let Some(c) = node.child("gradient") else { return g };
    g.present = true;
    if let Some(t) = c.attr("type") {
        if !t.is_empty() {
            g.typ = t.to_string();
        }
    }
    let colour = |key: &str, out: &mut [f32; 4]| {
        if let Some(v) = c.attr(key) {
            if v.len() == 9 && v.starts_with('#') {
                if let Ok(argb) = u32::from_str_radix(&v[1..], 16) {
                    for i in 0..4 {
                        out[i] = ((argb >> (24 - 8 * i)) & 0xff) as f32 / 255.0;
                    }
                }
            }
        }
    };
    let point = |key: &str, out: &mut [f32; 2]| {
        if let Some(v) = c.attr(key) {
            if let Some((x, y)) = v.split_once(',') {
                if let (Ok(x), Ok(y)) = (x.trim().parse::<f32>(), y.trim().parse::<f32>()) {
                    if x.is_finite() && y.is_finite() {
                        out[0] = x;
                        out[1] = y;
                    }
                }
            }
        }
    };
    colour("startColor", &mut g.start_color);
    colour("endColor", &mut g.end_color);
    point("start", &mut g.start);
    point("end", &mut g.end);
    g
}

fn smoothstep01(x: f32) -> f32 {
    let t = x.clamp(0.0, 1.0);
    t * t * (3.0 - 2.0 * t)
}

/// Gradient sample at normalized layer coords (GradientShader math).
/// `st` is (xy - box.xy)/box.zw in the shader; here callers pass st directly.
pub fn gradient_sample(g: &Gradient, st: [f32; 2], alpha: f32) -> [f32; 4] {
    let f = if g.typ == "radial" {
        let d0 = (st[0] - g.start[0]).hypot(st[1] - g.start[1]);
        let d1 = (g.end[0] - g.start[0]).hypot(g.end[1] - g.start[1]);
        smoothstep01(d0 / d1.max(1e-6))
    } else if g.typ == "sweep" {
        let a = (st[0] - g.start[0]).atan2(st[1] - g.start[1]);
        let b = (g.end[0] - g.start[0]).atan2(g.end[1] - g.start[1]);
        (((a - b) + 6.28) % 6.28) / 6.28
    } else {
        let b = [g.end[0] - g.start[0], g.end[1] - g.start[1]];
        let denom = (b[0] * b[0] + b[1] * b[1]).max(1e-9);
        let u = (((st[0] - g.start[0]) * b[0] + (st[1] - g.start[1]) * b[1]) / denom).clamp(0.0, 1.0);
        smoothstep01(u)
    };
    [
        g.start_color[0] + (g.end_color[0] - g.start_color[0]) * f,
        g.start_color[1] + (g.end_color[1] - g.start_color[1]) * f,
        g.start_color[2] + (g.end_color[2] - g.start_color[2]) * f,
        (g.start_color[3] + (g.end_color[3] - g.start_color[3]) * f) * alpha,
    ]
}

// ---- stroke / edge / shadow ----------------------------------------------------

#[derive(Clone, Debug)]
pub struct StrokeStyle {
    pub present: bool,
    pub direction: String,
    pub enabled: bool,
    pub cap: String,
    pub join: String,
    pub start: String,
    pub end: String,
    pub end_size: f32,
    pub color: Anim,
    pub size: Anim,
    pub links: Vec<crate::scene::ValueLink>,
}

impl Default for StrokeStyle {
    fn default() -> Self {
        StrokeStyle {
            present: false,
            direction: String::new(),
            enabled: true,
            cap: "round".to_string(),
            join: "bevel".to_string(),
            start: "none".to_string(),
            end: "none".to_string(),
            end_size: 1.0,
            color: Anim::default(),
            size: Anim::default(),
            links: Vec::new(),
        }
    }
}

pub fn parse_stroke(node: &XmlNode) -> StrokeStyle {
    let mut s = StrokeStyle::default();
    let parse = |s: &mut StrokeStyle, c: &XmlNode, with_anims: bool| {
        s.present = true;
        if let Some(d) = c.attr("direction") {
            s.direction = d.to_string();
        }
        s.enabled = c.attr("enabled") != Some("false");
        if let Some(v) = c.attr("cap") {
            if !v.is_empty() {
                s.cap = v.to_string();
            }
        }
        if let Some(v) = c.attr("join") {
            if !v.is_empty() {
                s.join = v.to_string();
            }
        }
        if let Some(v) = c.attr("start") {
            if !v.is_empty() {
                s.start = v.to_string();
            }
        }
        if let Some(v) = c.attr("end") {
            if !v.is_empty() {
                s.end = v.to_string();
            }
        }
        if with_anims {
            if let Some(v) = c.attr("end-size") {
                s.end_size = v.parse::<f32>().unwrap_or(1.0);
            }
            if let Some(n) = c.child("color") {
                s.color = parse_anim(Some(n));
            }
            if let Some(n) = c.child("size") {
                s.size = parse_anim(Some(n));
            }
        }
    };
    if let Some(c) = node.child("path-stroke") {
        parse(&mut s, c, true);
    }
    s
}

#[derive(Clone, Debug, Default)]
pub struct Edge {
    pub enabled: bool,
    pub direction: String,
    pub color: Anim,
    pub size: Anim,
    pub opacity: Anim,
    pub hardness: Anim,
    pub offset: Anim,
}

pub fn parse_edges(node: &XmlNode) -> (Vec<Edge>, Option<Edge>) {
    let mut borders = Vec::new();
    let mut shadow: Option<Edge> = None;
    for c in &node.children {
        if c.name != "border" && c.name != "shadow" {
            continue;
        }
        let mut e = Edge { enabled: true, ..Default::default() };
        e.enabled = c.attr("enabled") != Some("false");
        e.direction = c.attr("direction").unwrap_or("").to_string();
        let parse = |name: &str| c.child(name).map(|n| parse_anim(Some(n))).unwrap_or_default();
        e.color = parse("color");
        e.size = parse("size");
        e.opacity = parse("opacity");
        e.hardness = parse("hardness");
        e.offset = parse("offset");
        if c.name == "border" {
            borders.push(e);
        } else {
            shadow = Some(e);
        }
    }
    (borders, shadow)
}

pub fn shadow_on(shadow: &Option<Edge>) -> bool {
    matches!(shadow, Some(e) if !e.direction.is_empty() && e.enabled)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn aliases_and_modes() {
        assert_eq!(canonical_blend("difference"), "diff");
        assert_eq!(canonical_blend("add"), "linear-dodge");
        assert_eq!(canonical_blend("luminosity"), "luminance");
        assert!(is_normal("normal") && is_normal(""));
        // overlay on mid grey with black source
        let out = blend_rgb("overlay", [0.0, 0.0, 0.0], [0.5, 0.5, 0.5]).unwrap();
        assert!((out[0] - 0.0).abs() < 1e-6, "{out:?}");
        // multiply white = identity
        let out = blend_rgb("multiply", [1.0, 1.0, 1.0], [0.2, 0.4, 0.6]).unwrap();
        assert_eq!(out, [0.2, 0.4, 0.6]);
        // hue of grey source over red backdrop keeps red hue, sat 0 -> grey at backdrop hi
        let out = blend_rgb("hue", [0.5, 0.5, 0.5], [1.0, 0.0, 0.0]).unwrap();
        assert!(out[0] > 0.9, "{out:?}");
    }

    #[test]
    fn gradient_parse_and_sample() {
        let n = crate::xml::parse_xml("<shape><gradient type=\"linear\" startColor=\"#FFFF0000\" endColor=\"#FF0000FF\" start=\"0,0\" end=\"1,0\"/></shape>").unwrap();
        let g = parse_gradient(&n);
        assert!(g.present);
        assert_eq!(g.start_color, [1.0, 1.0, 0.0, 0.0]);
        let mid = gradient_sample(&g, [0.5, 0.0], 1.0);
        assert!((mid[1] - 0.5).abs() < 0.01 && (mid[3] - 0.5).abs() < 0.01 && mid[2].abs() < 0.01, "{mid:?}");
    }

    #[test]
    fn stroke_and_edge_parse() {
        let n = crate::xml::parse_xml("<shape><path-stroke direction=\"out\" end-size=\"2\"><size value=\"6\"/><color value=\"#FF112233\"/></path-stroke><border direction=\"in\" enabled=\"true\"><size value=\"3\"/></border><shadow direction=\"down\"><size value=\"8\"/></shadow></shape>").unwrap();
        let s = parse_stroke(&n);
        assert!(s.present);
        assert_eq!(s.end_size, 2.0);
        let (borders, shadow) = parse_edges(&n);
        assert_eq!(borders.len(), 1);
        assert!(shadow_on(&shadow));
    }

    #[test]
    fn composite_blend_pixel() {
        // multiply opaque red over opaque white = red
        let out = composite_pixel("multiply", [255, 0, 0, 255], [255, 255, 255, 255], 1.0);
        assert_eq!(out, [255, 0, 0, 255]);
        // transparent source leaves dst
        let out = composite_pixel("multiply", [255, 0, 0, 0], [10, 20, 30, 255], 1.0);
        assert_eq!(out, [10, 20, 30, 255]);
    }
}
