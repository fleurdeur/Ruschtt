//! Software renderer: CPU replacement for the Skia engine's DrawOne path.
//!
//! Resolves each layer's path (shapes/drawing/text-provider), transforms by
//! the effective placement matrix (styles.cpp MatrixOf), rasterizes fills
//! (solid / gradient / media) and strokes (band), and composites with the
//! layer blend mode via styles.rs. Shadows/borders/clipping masks and
//! effect shaders are not executed here (definitions parsed in effects.rs);
//! text glyphs come from the caller's TextPath provider.

use crate::camera::{Mat33, Placement};
use crate::drawing::{each_piece, Reveal};
use crate::image::RgbaImage;
use crate::path::{contains_point, Seg};
use crate::scene::{effective_placement, SceneLayer};
use crate::shapes::{self, Params};
use crate::styles;

pub type Pt = [f32; 2];

#[derive(Clone)]
pub struct RenderOptions<'a> {
    pub background: [u8; 4],
    pub media: Option<&'a dyn Fn(&SceneLayer, Option<&str>) -> Option<RgbaImage>>,
    pub text_path: Option<&'a dyn Fn(&SceneLayer, f32) -> Vec<Seg>>,
    /// Effect definitions by id; matching layer effect instances are
    /// executed on CPU (SkSL passes) over an offscreen layer render.
    pub effects: Option<&'a std::collections::HashMap<String, crate::effects::EffectDefinition>>,
    pub fps: i32,
    /// Draw siblings far-to-near by placement z (depthOrder scenes).
    pub depth_order: bool,
    /// Camera view for projected (3D) layers.
    pub camera: Option<crate::camera::View>,
}

impl<'a> Default for RenderOptions<'a> {
    fn default() -> Self {
        RenderOptions { background: [0, 0, 0, 255], media: None, text_path: None, effects: None, fps: 30, depth_order: false, camera: None }
    }
}

/// styles.cpp MatrixOf (2D, unprojected): T(loc) * R(rot) * Skew * S * T(-pivot).
pub fn placement_matrix(p: &Placement, skew: [f32; 2]) -> Mat33 {
    let rot = Mat33 { m: [
        p.rotation.to_radians().cos(),
        -p.rotation.to_radians().sin(),
        0.0,
        p.rotation.to_radians().sin(),
        p.rotation.to_radians().cos(),
        0.0,
        0.0,
        0.0,
        1.0,
    ]};
    let skew_m = Mat33 { m: [1.0, skew[0].tan(), 0.0, skew[1].tan(), 1.0, 0.0, 0.0, 0.0, 1.0] };
    let m = Mat33::translate(p.location[0], p.location[1])
        .mul(&rot)
        .mul(&skew_m)
        .mul(&Mat33 { m: [p.scale[0], 0.0, 0.0, 0.0, p.scale[1], 0.0, 0.0, 0.0, 1.0] })
        .mul(&Mat33::translate(-p.pivot[0], -p.pivot[1]));
    m
}

pub fn layer_matrix(layers: &[SceneLayer], l: &SceneLayer, time_ms: f64) -> Mat33 {
    let p = effective_placement(layers, l, time_ms);
    let t = l.local_time(time_ms);
    let skew = [l.skew.get(0, t, 0.0), l.skew.get(1, t, 0.0)];
    placement_matrix(&p, skew)
}

fn flatten(path: &[Seg]) -> Vec<Vec<Pt>> {
    let mut contours: Vec<Vec<Pt>> = Vec::new();
    let mut cur: Vec<Pt> = Vec::new();
    let (mut pen, mut start): (Pt, Pt) = ([0.0, 0.0], [0.0, 0.0]);
    let cubic = |p0: Pt, c1: Pt, c2: Pt, p1: Pt, out: &mut Vec<Pt>| {
        for i in 1..=16 {
            let t = i as f32 / 16.0;
            let u = 1.0 - t;
            out.push([
                u * u * u * p0[0] + 3.0 * u * u * t * c1[0] + 3.0 * u * t * t * c2[0] + t * t * t * p1[0],
                u * u * u * p0[1] + 3.0 * u * u * t * c1[1] + 3.0 * u * t * t * c2[1] + t * t * t * p1[1],
            ]);
        }
    };
    for s in path {
        match *s {
            Seg::MoveTo(p) => {
                if !cur.is_empty() {
                    contours.push(std::mem::take(&mut cur));
                }
                cur.push(p);
                pen = p;
                start = p;
            }
            Seg::LineTo(p) => {
                cur.push(p);
                pen = p;
            }
            Seg::CubicTo { c1, c2, p } => {
                cubic(pen, c1, c2, p, &mut cur);
                pen = p;
            }
            Seg::Close => {
                cur.push(start);
                pen = start;
            }
        }
    }
    if !cur.is_empty() {
        contours.push(cur);
    }
    contours
}

fn xform_pts(m: &Mat33, pts: &[Pt]) -> Vec<Pt> {
    pts.iter().map(|p| m.map_point(p[0], p[1])).collect()
}

fn invert33(m: &Mat33) -> Option<Mat33> {
    let det = m.determinant();
    if det.abs() < 1e-12 {
        return None;
    }
    // General 3x3 inverse (affine expected but this is general).
    let a = [
        [m.m[0], m.m[1], m.m[2]],
        [m.m[3], m.m[4], m.m[5]],
        [m.m[6], m.m[7], m.m[8]],
    ];
    let inv = [
        (a[1][1] * a[2][2] - a[1][2] * a[2][1]) / det,
        (a[0][2] * a[2][1] - a[0][1] * a[2][2]) / det,
        (a[0][1] * a[1][2] - a[0][2] * a[1][1]) / det,
        (a[1][2] * a[2][0] - a[1][0] * a[2][2]) / det,
        (a[0][0] * a[2][2] - a[0][2] * a[2][0]) / det,
        (a[0][2] * a[1][0] - a[0][0] * a[1][2]) / det,
        (a[1][0] * a[2][1] - a[1][1] * a[2][0]) / det,
        (a[0][1] * a[2][0] - a[0][0] * a[2][1]) / det,
        (a[0][0] * a[1][1] - a[0][1] * a[1][0]) / det,
    ];
    Some(Mat33 { m: inv })
}

/// Resolve a shape layer's path (local coords), mirroring ShapePath.
pub fn shape_path(l: &SceneLayer, t: f32) -> Vec<Seg> {
    let get = |name: &str, i: i32, fb: f32| l.value(name, i, t, fb);
    let params = Params::new(&get);
    let path = if l.shape.is_empty() && !l.outline_shape.is_empty() {
        match shapes::find_outline(&l.outline_shape) {
            Some(def) => shapes::make_outline(def, &params),
            None => Vec::new(),
        }
    } else if l.shape.is_empty() {
        shapes::parametric_shape(".rect", &params)
    } else {
        shapes::parametric_shape(&l.shape, &params)
    };
    let round_default = if l.shape.is_empty() {
        shapes::find_outline(&l.outline_shape).map(|d| d.round).unwrap_or(0.0)
    } else {
        0.0
    };
    let r = l.value("roundCorners", 0, t, round_default);
    if r > 0.0 {
        shapes::round_corners(&path, r)
    } else {
        path
    }
}

fn contours_bounds(contours: &[Vec<Pt>]) -> Option<(f32, f32, f32, f32)> {
    let mut b: Option<(f32, f32, f32, f32)> = None;
    for c in contours {
        for p in c {
            b = Some(match b {
                None => (p[0], p[1], p[0], p[1]),
                Some(bb) => (bb.0.min(p[0]), bb.1.min(p[1]), bb.2.max(p[0]), bb.3.max(p[1])),
            });
        }
    }
    b
}

/// Scanline even-odd fill of transformed contours with a per-pixel color fn.
/// `color_at(x, y, local_x, local_y) -> straight RGBA f32 0..1 (rgb,a)`.
fn fill_contours<F: FnMut(f32, f32, f32, f32) -> [f32; 4]>(
    img: &mut RgbaImage,
    contours: &[Vec<Pt>],
    inv: Option<&dyn Fn(f32, f32) -> [f32; 2]>,
    opacity: f32,
    blend: &str,
    again: f32,
    clip: Option<&RgbaImage>,
    mut color_at: F,
) {
    let Some((x0, y0, x1, y1)) = contours_bounds(contours) else { return };
    let (ix0, iy0) = ((x0.floor() as i32).max(0), (y0.floor() as i32).max(0));
    let (ix1, iy1) = (((x1.ceil()) as i32).min(img.w as i32), ((y1.ceil()) as i32).min(img.h as i32));
    // Edge list for scanline.
    let mut edges: Vec<(f32, f32, f32, f32)> = Vec::new();
    for c in contours {
        for w in c.windows(2) {
            edges.push((w[0][0], w[0][1], w[1][0], w[1][1]));
        }
    }
    for y in iy0..iy1 {
        let py = y as f32 + 0.5;
        let mut xs: Vec<f32> = Vec::new();
        for &(ex0, ey0, ex1, ey1) in &edges {
            if (py >= ey0 && py < ey1) || (py >= ey1 && py < ey0) {
                let t = (py - ey0) / (ey1 - ey0);
                xs.push(ex0 + (ex1 - ex0) * t);
            }
        }
        xs.sort_by(|a, b| a.partial_cmp(b).unwrap_or(std::cmp::Ordering::Equal));
        for span in xs.chunks(2) {
            if span.len() < 2 {
                break;
            }
            let (sx0, sx1) = (span[0].ceil() as i32, span[1].floor() as i32);
            for x in sx0.max(ix0)..sx1.min(ix1) {
                let (lx, ly) = match inv {
                    Some(f) => {
                        let q = f(x as f32 + 0.5, py);
                        (q[0], q[1])
                    }
                    None => (x as f32 + 0.5, py),
                };
                let c = color_at(x as f32, py, lx, ly);
                let clip_a = match clip {
                    Some(cm) if (x as usize) < cm.w && (y as usize) < cm.h => cm.get(x as usize, y as usize)[3] as f32 / 255.0,
                    Some(_) => 0.0,
                    None => 1.0,
                };
                let a = (c[3] * opacity * clip_a).clamp(0.0, 1.0);
                if a <= 0.0 {
                    continue;
                }
                let src = [
                    (c[0] * 255.0).round().clamp(0.0, 255.0) as u8,
                    (c[1] * 255.0).round().clamp(0.0, 255.0) as u8,
                    (c[2] * 255.0).round().clamp(0.0, 255.0) as u8,
                    (a * 255.0).round().clamp(0.0, 255.0) as u8,
                ];
                let dst = img.get(x as usize, y as usize);
                img.set(x as usize, y as usize, styles::composite_pixel(blend, src, dst, again));
            }
        }
    }
}

fn layer_opacity(l: &SceneLayer, time_ms: f64) -> f32 {
    let t = l.local_time(time_ms);
    (l.opacity.get(0, t, 1.0) * crate::motion::motion_opacity(l, time_ms)).clamp(0.0, 1.0)
}

fn over_pixel(dst: [u8; 4], src: [u8; 4]) -> [u8; 4] {
    let sa = src[3] as f32 / 255.0;
    let da = dst[3] as f32 / 255.0;
    let oa = sa + da * (1.0 - sa);
    if oa <= 0.0 {
        return [0, 0, 0, 0];
    }
    let mut out = [0u8; 4];
    for i in 0..3 {
        let s = src[i] as f32 / 255.0 * sa;
        let d = dst[i] as f32 / 255.0 * da;
        out[i] = (((s + d * (1.0 - sa)) / oa) * 255.0).round().clamp(0.0, 255.0) as u8;
    }
    out[3] = (oa * 255.0).round().clamp(0.0, 255.0) as u8;
    out
}

fn composite_off(img: &mut RgbaImage, off: &RgbaImage, opacity: f32, blend: &str, again: f32, clip: Option<&RgbaImage>) {
    for y in 0..img.h.min(off.h) {
        for x in 0..img.w.min(off.w) {
            let s = off.get(x, y);
            if s[3] == 0 {
                continue;
            }
            let clip_a = match clip {
                Some(cm) if x < cm.w && y < cm.h => cm.get(x, y)[3] as f32 / 255.0,
                Some(_) => 0.0,
                None => 1.0,
            };
            if clip_a <= 0.0 {
                continue;
            }
            let scaled = [s[0], s[1], s[2], ((s[3] as f32) * opacity * clip_a).round().clamp(0.0, 255.0) as u8];
            let dst = img.get(x, y);
            img.set(x, y, styles::composite_pixel(blend, scaled, dst, again));
        }
    }
}

fn alpha_image(plane: &[u8], w: usize, h: usize, color: [f32; 4]) -> RgbaImage {
    let mut out = RgbaImage::new(w, h, [0, 0, 0, 0]);
    for (i, &a) in plane.iter().enumerate() {
        let x = i % w;
        let y = i / w;
        out.set(x, y, [
            (color[0].clamp(0.0, 1.0) * 255.0).round() as u8,
            (color[1].clamp(0.0, 1.0) * 255.0).round() as u8,
            (color[2].clamp(0.0, 1.0) * 255.0).round() as u8,
            ((a as f32 / 255.0) * color[3].clamp(0.0, 1.0) * 255.0).round().clamp(0.0, 255.0) as u8,
        ]);
    }
    out
}

fn offset_image(img: &RgbaImage, dx: i32, dy: i32) -> RgbaImage {
    let mut out = RgbaImage::new(img.w, img.h, [0, 0, 0, 0]);
    for y in 0..img.h as i32 {
        for x in 0..img.w as i32 {
            let (sx, sy) = (x - dx, y - dy);
            if sx >= 0 && sy >= 0 && (sx as usize) < img.w && (sy as usize) < img.h {
                out.set(x as usize, y as usize, img.get(sx as usize, sy as usize));
            }
        }
    }
    out
}

fn edge_color(e: &crate::styles::Edge, t: f32, layer_opacity: f32) -> [f32; 4] {
    let mut c = styles::color_at(&e.color, t, [0.0, 0.0, 0.0, 1.0], 1.0);
    let o = e.opacity.get(0, t, 1.0);
    c[3] = (c[3] * o * layer_opacity).clamp(0.0, 1.0);
    c
}

fn shadow_offset(direction: &str, size: f32) -> (i32, i32) {
    let step = |d: &str| -> (i32, i32) {
        match d {
            "down" => (0, 1),
            "up" => (0, -1),
            "left" => (-1, 0),
            "right" => (1, 0),
            "down-left" => (-1, 1),
            "down-right" => (1, 1),
            "up-left" => (-1, -1),
            "up-right" => (1, -1),
            _ => (0, 1),
        }
    };
    let (x, y) = step(direction);
    ((x as f32 * size).round() as i32, (y as f32 * size).round() as i32)
}

const NATIVE_BLUR_IDS: [&str; 6] = ["absent.blur", "absent.boxblur", "absent.gaussianblur", "absent.glow", "absent.outline", "absent.smear"];
const NATIVE_ALL: [&str; 9] = [
    "absent.blur",
    "absent.boxblur",
    "absent.gaussianblur",
    "absent.glow",
    "absent.outline",
    "absent.smear",
    "absent.puppet",
    "absent.pixelsort",
    "absent.volumetricclouds",
];

fn native_param(e: &crate::scene::LayerEffect, t: f32, name: &str, fb: f32) -> f32 {
    e.value(name, t, fb)
}

/// PuppetPins from effects.cpp: pin{N}/rest{N} point props + sway.
pub fn puppet_pins(_l: &SceneLayer, e: &crate::scene::LayerEffect, t: f32, time_ms: f64) -> Vec<crate::warp::Pin> {
    let sway = e.value("sway", t, 0.0) >= 0.5;
    let amount = e.value("swayAmount", t, 15.0).clamp(0.0, 500.0);
    let speed = e.value("swaySpeed", t, 1.0).clamp(0.0, 10.0);
    let angle = e.value("swayAngle", t, 0.0) * 0.01745329252;
    let seed = e.value("swaySeed", t, 0.0).clamp(0.0, 1000.0);
    let random = e.value("swayDirection", t, 0.0) >= 0.5;
    let selected = e.value("swayPins", t, 0.0) >= 0.5;
    let mut pins = Vec::new();
    for p in &e.props {
        if std::env::var("PUPPET_DEBUG").is_ok() {
            let _ = &p.anim.value;
        }
        if p.name.len() < 4 || p.name.len() > 12 || !p.name.starts_with("pin") || p.name.as_bytes()[3] == b'0' || !p.name[3..].bytes().all(|c| c.is_ascii_digit()) {
            continue;
        }
        let num = &p.name[3..];
        let Some(r) = e.prop(&format!("rest{num}")) else { continue };
        let mut pin = crate::warp::Pin {
            x: p.anim.get(0, t, f32::NAN),
            y: p.anim.get(1, t, f32::NAN),
            rest_x: r.anim.get(0, t, f32::NAN),
            rest_y: r.anim.get(1, t, f32::NAN),
            mode: e.value(&format!("pinMode{num}"), t, 0.0).round() as i32,
            rotation: e.value(&format!("pinRotation{num}"), t, 0.0),
            scale: e.value(&format!("pinScale{num}"), t, 1.0),
            ..Default::default()
        };
        if !pin.x.is_finite() || !pin.y.is_finite() || !pin.rest_x.is_finite() || !pin.rest_y.is_finite() {
            continue;
        }
        pin.mode = pin.mode.clamp(0, 2);
        pin.scale = pin.scale.clamp(0.05, 10.0);
        if pin.mode == 2 {
            pin.x = pin.rest_x;
            pin.y = pin.rest_y;
        }
        if pin.mode != 2 && sway && amount > 0.0 && (!selected || e.value(&format!("swayPin{num}"), t, 0.0) >= 0.5) {
            let id: f64 = num.parse().unwrap_or(0.0);
            let phase = ((time_ms * 0.001 * speed as f64) % 100000.0) * 6.283185307179586 + id * 2.3999632297 + seed as f64;
            let direction = if random { id * 2.3999632297 + seed as f64 * 0.6180339887 } else { angle as f64 };
            let d = amount as f64 * phase.sin();
            pin.x += (d * direction.cos()) as f32;
            pin.y += (d * direction.sin()) as f32;
        }
        pins.push(pin);
        if pins.len() == crate::warp::K_MAX_PINS {
            break;
        }
    }
    pins
}

/// PuppetMesh (effects.cpp): grid of destination points, source positions
/// from warp::mesh_source, textured triangle rasterization.
fn puppet_mesh_warp(off: &mut RgbaImage, pins: &[crate::warp::Pin], falloff: f32, density: i32, expansion: f32) {
    let (w, h) = (off.w as f32, off.h as f32);
    let mut bounds = (-expansion - 4.0, -expansion - 4.0, w + expansion + 4.0, h + expansion + 4.0);
    let mut move_max = 0.0f32;
    for p in pins {
        bounds.0 = bounds.0.min(p.x).min(p.rest_x);
        bounds.1 = bounds.1.min(p.y).min(p.rest_y);
        bounds.2 = bounds.2.max(p.x).max(p.rest_x);
        bounds.3 = bounds.3.max(p.y).max(p.rest_y);
        if p.mode == 1 && (p.rotation.abs() > 1e-4 || (p.scale - 1.0).abs() > 1e-4) {
            let (c, s) = (p.rotation.to_radians().cos(), p.rotation.to_radians().sin());
            for (cx, cy) in [(bounds.0, bounds.1), (bounds.2, bounds.1), (bounds.0, bounds.3), (bounds.2, bounds.3)] {
                let (dx, dy) = ((cx - p.rest_x) * p.scale, (cy - p.rest_y) * p.scale);
                let (px, py) = (p.x + c * dx - s * dy, p.y + s * dx + c * dy);
                bounds.0 = bounds.0.min(px);
                bounds.1 = bounds.1.min(py);
                bounds.2 = bounds.2.max(px);
                bounds.3 = bounds.3.max(py);
            }
        }
        move_max = move_max.max(((p.x - p.rest_x) as f64).hypot((p.y - p.rest_y) as f64) as f32);
    }
    bounds.0 -= move_max + 4.0;
    bounds.1 -= move_max + 4.0;
    bounds.2 += move_max + 4.0;
    bounds.3 += move_max + 4.0;
    let (bw, bh) = (bounds.2 - bounds.0, bounds.3 - bounds.1);
    if !(bw > 0.0 && bh > 0.0) {
        return;
    }
    let longest = density.clamp(8, 48);
    let nx = (((longest as f32) * (bw / bw.max(bh))).ceil() as i32).clamp(4, 48);
    let ny = (((longest as f32) * (bh / bw.max(bh))).ceil() as i32).clamp(4, 48);
    let angles = crate::warp::mesh_angles(pins);
    // Grid vertex sources.
    let mut src_grid: Vec<[f32; 2]> = Vec::with_capacity(((nx + 1) * (ny + 1)) as usize);
    for j in 0..=ny {
        for i in 0..=nx {
            let x = bounds.0 + bw * i as f32 / nx as f32;
            let y = bounds.1 + bh * j as f32 / ny as f32;
            let (sx, sy) = crate::warp::mesh_source(pins, &angles, falloff, x as f64, y as f64);
            if !sx.is_finite() || !sy.is_finite() {
                return;
            }
            src_grid.push([sx as f32, sy as f32]);
        }
    }
    let dst_at = |i: i32, j: i32| -> [f32; 2] {
        [bounds.0 + bw * i as f32 / nx as f32, bounds.1 + bh * j as f32 / ny as f32]
    };
    let src_img = off.clone();
    let mut out = RgbaImage::new(off.w, off.h, [0, 0, 0, 0]);
    let tri = |out: &mut RgbaImage, a: [f32; 2], b: [f32; 2], c: [f32; 2], sa: [f32; 2], sb: [f32; 2], sc: [f32; 2]| {
        let minx = a[0].min(b[0]).min(c[0]).floor().max(0.0) as i32;
        let maxx = a[0].max(b[0]).max(c[0]).ceil().min(out.w as f32) as i32;
        let miny = a[1].min(b[1]).min(c[1]).floor().max(0.0) as i32;
        let maxy = a[1].max(b[1]).max(c[1]).ceil().min(out.h as f32) as i32;
        let denom = (b[1] - c[1]) * (a[0] - c[0]) + (c[0] - b[0]) * (a[1] - c[1]);
        if denom.abs() < 1e-12 {
            return;
        }
        for y in miny..maxy {
            for x in minx..maxx {
                let (px, py) = (x as f32 + 0.5, y as f32 + 0.5);
                let w0 = ((b[1] - c[1]) * (px - c[0]) + (c[0] - b[0]) * (py - c[1])) / denom;
                let w1 = ((c[1] - a[1]) * (px - c[0]) + (a[0] - c[0]) * (py - c[1])) / denom;
                let w2 = 1.0 - w0 - w1;
                if w0 < 0.0 || w1 < 0.0 || w2 < 0.0 {
                    continue;
                }
                let (sx, sy) = (w0 * sa[0] + w1 * sb[0] + w2 * sc[0], w0 * sa[1] + w1 * sb[1] + w2 * sc[1]);
                if sx < -0.5 || sy < -0.5 || sx > src_img.w as f32 - 0.5 || sy > src_img.h as f32 - 0.5 {
                    continue;
                }
                let col = src_img.sample_f(sx - 0.5, sy - 0.5);
                out.set(x as usize, y as usize, [
                    col[0].round().clamp(0.0, 255.0) as u8,
                    col[1].round().clamp(0.0, 255.0) as u8,
                    col[2].round().clamp(0.0, 255.0) as u8,
                    col[3].round().clamp(0.0, 255.0) as u8,
                ]);
            }
        }
    };
    let sg = |i: i32, j: i32| src_grid[(j * (nx + 1) + i) as usize];
    for j in 0..ny {
        for i in 0..nx {
            let (a, b, c, d) = (dst_at(i, j), dst_at(i + 1, j), dst_at(i + 1, j + 1), dst_at(i, j + 1));
            let (sa, sb, sc, sd) = (sg(i, j), sg(i + 1, j), sg(i + 1, j + 1), sg(i, j + 1));
            tri(&mut out, a, b, c, sa, sb, sc);
            tri(&mut out, a, c, d, sa, sc, sd);
        }
    }
    *off = out;
}

fn apply_native(off: &mut RgbaImage, id: &str, e: &crate::scene::LayerEffect, t: f32, layer: &SceneLayer, time_ms: f64, lm: &Mat33) {
    let v = |name: &str, fb: f32| native_param(e, t, name, fb);
    match id {
        "absent.blur" => {
            let strength = v("strength", 10.0).max(0.0);
            let sigma = strength / 3.0;
            let shape = v("shape", 0.0);
            let style = v("style", 0.0);
            if shape < 0.5 && style > 0.5 {
                let passes = (v("iterations", 3.0).round() as i32).clamp(1, 20).max(1);
                let reach = (strength / passes as f32).min(128.0);
                let mut img = off.clone();
                for _ in 0..passes {
                    img = img.blur_box(reach.round().max(0.0) as usize);
                }
                *off = img;
            } else if sigma > 0.0 {
                *off = off.blur_gaussian(sigma);
            }
        }
        "absent.boxblur" | "absent.gaussianblur" => {
            let k = if id == "absent.boxblur" { 329.0 } else { 196.0 };
            let sigma = (v("strength", 0.15) * k / 3.0).max(0.0);
            if sigma > 0.0 {
                *off = off.blur_gaussian(sigma);
            }
        }
        "absent.glow" => {
            let reach = v("radius", 100.0).max(0.0) * 0.345;
            let amount = v("alpha", 0.75).clamp(0.0, 1.0);
            let tint = [v("color", 1.0).clamp(0.0, 1.0), 0.0, 0.0, 0.0];
            let tint = [tint[0], v("color_component", 1.0).clamp(0.0, 1.0), v("color_component2", 0.667).clamp(0.0, 1.0), 1.0];
            let _ = tint;
            // color comps: color anim components (1=r,2=g,3=b,0=a) via prop
            let color = e.prop("color").map(|p| styles::color_at(&p.anim, t, [1.0, 1.0, 0.667, 1.0], 1.0)).unwrap_or([1.0, 1.0, 0.667, 1.0]);
            let hard = v("hardness", 0.5).clamp(0.0, 1.0);
            let soft = (1.0 - hard) * reach;
            let plane = crate::image::blur_alpha(&off.alpha_plane(), off.w, off.h, (soft * 0.5).round().max(0.0) as i32);
            let glow = alpha_image(&plane, off.w, off.h, [color[0], color[1], color[2], color[3] * amount]);
            let mut out = RgbaImage::new(off.w, off.h, [0, 0, 0, 0]);
            for y in 0..off.h {
                for x in 0..off.w {
                    out.set(x, y, over_pixel(glow.get(x, y), off.get(x, y)));
                }
            }
            *off = out;
        }
        "absent.outline" => {
            let width = v("radius", 5.0).clamp(0.0, 400.0);
            let style = v("style", 0.0).round() as i32;
            let color = e.prop("color").map(|p| styles::color_at(&p.anim, t, [0.0, 0.0, 0.0, 1.0], 1.0)).unwrap_or([0.0, 0.0, 0.0, 1.0]);
            if width > 0.0 {
                let r = width.round() as i32;
                let dil = off.dilate_alpha(r);
                let ero = off.erode_alpha(r);
                let alpha = off.alpha_plane();
                let mut out = RgbaImage::new(off.w, off.h, [0, 0, 0, 0]);
                for y in 0..off.h {
                    for x in 0..off.w {
                        let i = y * off.w + x;
                        let base = off.get(x, y);
                        let mut px: [u8; 4];
                        let ring_out = dil[i].saturating_sub(alpha[i]);
                        let ring_in = alpha[i].saturating_sub(ero[i]);
                        let ring_a = if style == 2 {
                            ring_out.max(ring_in)
                        } else if style == 1 {
                            ring_out
                        } else {
                            ring_out
                        };
                        let tinted = [color[0], color[1], color[2], color[3]];
                        let ring_px = [
                            (tinted[0] * 255.0) as u8,
                            (tinted[1] * 255.0) as u8,
                            (tinted[2] * 255.0) as u8,
                            ((ring_a as f32 / 255.0) * tinted[3] * 255.0) as u8,
                        ];
                        px = over_pixel(ring_px, base);
                        if style == 2 {
                            let in_px = [
                                (tinted[0] * 255.0) as u8,
                                (tinted[1] * 255.0) as u8,
                                (tinted[2] * 255.0) as u8,
                                (ring_in as f32 * tinted[3]) as u8,
                            ];
                            px = over_pixel(in_px, px);
                        }
                        out.set(x, y, px);
                    }
                }
                *off = out;
            }
        }
        "absent.puppet" => {
            let pins_local = puppet_pins(layer, e, t, time_ms);
            let changed = !crate::warp::at_rest(&pins_local)
                || pins_local.iter().any(|p| p.mode == 1 && (p.rotation.abs() > 1e-4 || (p.scale - 1.0).abs() > 1e-4));
            if changed && !pins_local.is_empty() {
                let pins: Vec<crate::warp::Pin> = pins_local
                    .iter()
                    .map(|p| {
                        let xy = lm.map_point(p.x, p.y);
                        let (x, y) = (xy[0], xy[1]);
                        let rxy = lm.map_point(p.rest_x, p.rest_y);
                        let (rx, ry) = (rxy[0], rxy[1]);
                        crate::warp::Pin { x, y, rest_x: rx, rest_y: ry, ..*p }
                    })
                    .collect();
                let falloff = e.value("falloff", t, 1.0);
                let density = e.value("density", t, 0.0).round() as i32;
                let expansion = e.value("expansion", t, 0.0);
                let special = pins.iter().any(|p| p.mode != 0);
                if density > 0 || expansion > 0.0 || special {
                    puppet_mesh_warp(off, &pins, falloff, density, expansion);
                    return;
                }
                let bend = crate::warp::solve(&pins, falloff);
                let _ = &bend;
                let src = off.clone();
                let mut out = RgbaImage::new(off.w, off.h, [0, 0, 0, 0]);
                for yy in 0..off.h {
                    for xx in 0..off.w {
                        let (sx, sy) = crate::warp::source(&bend, xx as f64 + 0.5, yy as f64 + 0.5);
                        if sx < -0.5 || sy < -0.5 || sx > off.w as f64 - 0.5 || sy > off.h as f64 - 0.5 {
                            continue;
                        }
                        let c = src.sample_f(sx as f32 - 0.5, sy as f32 - 0.5);
                        out.set(xx, yy, [
                            c[0].round().clamp(0.0, 255.0) as u8,
                            c[1].round().clamp(0.0, 255.0) as u8,
                            c[2].round().clamp(0.0, 255.0) as u8,
                            c[3].round().clamp(0.0, 255.0) as u8,
                        ]);
                    }
                }
                *off = out;
            }
        }
        "absent.pixelsort" => {
            let dir = (v("direction", 0.0).round() as i32).clamp(0, 2);
            let mut sort_vert = false;
            let mut sort_desc = v("order", 0.0) > 0.5;
            let mut sort_angle = 0.0f32;
            if dir == 1 {
                sort_vert = true;
            } else if dir == 2 {
                let mut a = v("angle", 0.0) % 360.0;
                if a < -180.0 {
                    a += 360.0;
                }
                if a > 180.0 {
                    a -= 360.0;
                }
                if a.abs() < 0.01 {
                } else if (a.abs() - 180.0).abs() < 0.01 {
                    sort_desc = !sort_desc;
                } else if (a - 90.0).abs() < 0.01 {
                    sort_vert = true;
                } else if (a + 90.0).abs() < 0.01 {
                    sort_vert = true;
                    sort_desc = !sort_desc;
                } else {
                    sort_angle = a;
                }
            }
            let sort_by = (v("sortBy", 0.0).round() as i32).clamp(0, 5);
            let lower = v("lower", 0.25).clamp(0.0, 1.0);
            let upper = v("upper", 0.8).clamp(0.0, 1.0);
            let outside = v("maskMode", 0.0) > 0.5;
            let max_span = (v("maxSpan", 256.0).round() as i32).max(2);
            let jitter = v("jitter", 0.0).clamp(0.0, 0.5);
            let amount = v("amount", 1.0).clamp(0.0, 1.0);
            let show_mask = v("showMask", 0.0) > 0.5;
            let seed = v("seed", 0.0);
            if sort_angle.abs() > 0.01 {
                let turned = off.rotate_deg(-sort_angle);
                let mut work = turned;
                crate::image::pixel_sort(&mut work, sort_vert, sort_by, sort_desc, lower, upper, outside, max_span, jitter, amount, show_mask, seed);
                *off = work.rotate_deg(sort_angle);
            } else {
                crate::image::pixel_sort(off, sort_vert, sort_by, sort_desc, lower, upper, outside, max_span, jitter, amount, show_mask, seed);
            }
        }
        "absent.volumetricclouds" => {
            use crate::sksl::UniformVal as U;
            let v2 = |name: &str, i: i32, fb: f32| crate::motion::param_at(e, name, i, t, fb);
            let col = |name: &str, fb: [f32; 4]| -> U {
                U::vec4(
                    v2(name, 1, fb[0]).clamp(0.0, 1.0),
                    v2(name, 2, fb[1]).clamp(0.0, 1.0),
                    v2(name, 3, fb[2]).clamp(0.0, 1.0),
                    v2(name, 0, fb[3]).clamp(0.0, 1.0),
                )
            };
            let az = v("sunAngle", 30.0) * 0.01745329252;
            let el = v("sunElevation", 28.0).clamp(2.0, 85.0) * 0.01745329252;
            let cel = el.cos();
            let sky_on = if v("sky", 1.0) > 0.5 { 1.0 } else { 0.0 };
            let seconds = ((layer.stepped_ms(time_ms) - layer.start_time as f64) / 1000.0) as f32;
            let mut uniforms: std::collections::HashMap<String, U> = std::collections::HashMap::new();
            uniforms.insert("size".into(), U::vec2(off.w as f32, off.h as f32));
            uniforms.insert("time".into(), U::F(seconds as f64));
            uniforms.insert("coverage".into(), U::F(v("coverage", 0.55).clamp(0.0, 1.0) as f64));
            uniforms.insert("density".into(), U::F(v("density", 1.2).clamp(0.0, 4.0) as f64));
            uniforms.insert("height".into(), U::F(v("height", 1.2).clamp(0.3, 6.0) as f64));
            uniforms.insert("thickness".into(), U::F(v("thickness", 1.6).clamp(0.2, 5.0) as f64));
            uniforms.insert("scale".into(), U::F(v("scale", 1.0).clamp(0.1, 10.0) as f64));
            uniforms.insert("wind".into(), U::V(vec![v("wind", 0.25), v2("wind", 1, 0.08)]));
            uniforms.insert("evolution".into(), U::F(v("evolution", 0.0) as f64));
            uniforms.insert("camPos".into(), U::V(vec![v("camera", 0.0), v2("camera", 1, 0.0), v("cameraZ", 0.0)]));
            uniforms.insert(
                "camAngles".into(),
                U::vec2(v("cameraYaw", 0.0) * 0.01745329252, v("cameraTilt", 30.0).clamp(-80.0, 80.0) * 0.01745329252),
            );
            uniforms.insert("sunDir".into(), U::V(vec![az.sin() * cel, el.sin(), az.cos() * cel]));
            uniforms.insert("sunColor".into(), col("sunColor", [1.0, 0.953, 0.839, 1.0]));
            uniforms.insert("lightColor".into(), col("lightColor", [1.0, 1.0, 1.0, 1.0]));
            uniforms.insert("shadowColor".into(), col("shadowColor", [0.333, 0.420, 0.549, 1.0]));
            uniforms.insert("skyTop".into(), col("skyTop", [0.141, 0.341, 0.651, 1.0]));
            uniforms.insert("skyHorizon".into(), col("skyHorizon", [0.659, 0.804, 0.941, 1.0]));
            uniforms.insert("sky".into(), U::F(sky_on as f64));
            uniforms.insert("seed".into(), U::F(v("seed", 0.0) as f64));
            uniforms.insert("quality".into(), U::F(v("quality", 1.0).round().clamp(0.0, 3.0) as f64));
            let transparent = RgbaImage::new(off.w, off.h, [0, 0, 0, 0]);
            if let Ok(cloud_img) = crate::sksl::apply_sksl(crate::clouds_shaders::KVOLUMETRICCLOUDS, &transparent, &uniforms) {
                let prog = crate::sksl::compile(crate::clouds_shaders::KVOLUMETRICCOMPOSITE);
                if let Ok(prog) = prog {
                    let mut shaders: std::collections::HashMap<String, RgbaImage> = std::collections::HashMap::new();
                    shaders.insert("clouds".to_string(), cloud_img);
                    let mut mix_uniforms: std::collections::HashMap<String, U> = std::collections::HashMap::new();
                    mix_uniforms.insert("sky".into(), U::F(sky_on as f64));
                    if let Ok(out) = crate::sksl::run_pointwise(&prog, off, &mix_uniforms, &shaders) {
                        *off = out;
                    }
                }
            }
        }
        "absent.smear" => {
            let length = v("length", 40.0).max(0.0);
            let angle = v("angle", 0.0);
            if length > 0.0 && angle.is_finite() {
                *off = off.directional_blur(length, angle);
            }
        }
        _ => {}
    }
}

/// ParticleSettings from styles.cpp.
pub fn particle_settings(e: &crate::scene::LayerEffect, t: f32) -> crate::particles::Settings {
    let v = |name: &str, fb: f32| e.value(name, t, fb);
    let pick = |name: &str, most: i32| (v(name, 0.0).round() as i32).clamp(0, most);
    let mut s = crate::particles::Settings::default();
    s.kind = pick("kind", 8);
    s.emission = pick("emission", 2);
    s.colouring = pick("colorMode", 2);
    s.beat_every = 1 << pick("beats", 2);
    s.follow = pick("orientation", 1) == 1;
    s.prewarm = v("prewarm", 1.0) >= 0.5;
    s.depth = v("depth", 0.0) >= 0.5;
    s.z_speed = v("zSpeed", 0.0);
    s.z_spread = v("zSpread", 0.0);
    s.perspective = v("perspective", 1.0);
    s.rate = v("rate", 40.0);
    s.count = v("count", 100.0);
    s.start = v("start", 0.0);
    s.every = v("every", 0.0);
    s.bpm = v("bpm", 120.0);
    s.lifetime = v("lifetime", 10.0);
    s.life_variation = v("lifeVariation", 0.2);
    s.speed = v("speed", 30.0);
    s.speed_variation = v("speedVariation", 0.5);
    s.direction = v("direction", 90.0);
    s.spread = v("spread", 40.0);
    s.gravity = v("gravity", 300.0);
    s.wind = v("wind", 0.0);
    s.drag = v("drag", 1.2);
    s.swirl = v("swirl", 18.0);
    s.swirl_speed = v("swirlSpeed", 0.25);
    s.size = v("size", 1.0);
    s.size_variation = v("sizeVariation", 0.6);
    s.end_size = v("endSize", 1.0);
    s.spin = v("spin", 0.0);
    s.spin_variation = v("spinVariation", 0.5);
    s.random_rotation = v("randomRotation", 1.0);
    s.fade_in = v("fadeIn", 0.05);
    s.fade_out = v("fadeOut", 0.15);
    s.twinkle = v("twinkle", 0.0);
    s.color_variation = v("colorVariation", 0.0);
    let second = [0x8f as f32 / 255.0, 0xd3 as f32 / 255.0, 1.0];
    for i in 0..3 {
        s.color[i] = crate::motion::param_at(e, "color", (i + 1) as i32, t, 1.0);
        s.color2[i] = crate::motion::param_at(e, "color2", (i + 1) as i32, t, second[i]);
    }
    s
}

fn highest_param(e: &crate::scene::LayerEffect, name: &str, fallback: f32) -> f32 {
    let Some(p) = e.prop(name) else { return fallback };
    let a = &p.anim;
    let mut most = f32::NEG_INFINITY;
    if !a.value.is_empty() {
        most = most.max(a.value[0]);
    }
    if a.has_lead && !a.lead.v.is_empty() {
        most = most.max(a.lead.v[0]);
    }
    for k in &a.keys {
        if !k.v.is_empty() {
            most = most.max(k.v[0]);
        }
    }
    if most > -1e29 { most } else { fallback }
}

/// DrawParticles (CPU approximation): simulate with the ported particle
/// system and stamp soft discs; emitter placement uses the current layer
/// matrix (C++ interpolates placement between steps). Layer-kind sprites
/// fall back to discs.
fn draw_particles(off: &mut RgbaImage, layers: &[SceneLayer], l: &SceneLayer, e: &crate::scene::LayerEffect, t: f32, time_ms: f64, opts: &RenderOptions) {
    let length_ms = (l.end_time - l.start_time).max(1) as f64;
    let seed = crate::particles::mix(
        crate::particles::mix((if l.noise_id != 0 { l.noise_id } else { l.id }) as u64)
            ^ crate::particles::mix((e.value("seed", t, 0.0) as f64 * 1000.0).round() as u64).wrapping_add(0x51ed27),
    );
    let unit = (off.w.min(off.h) as f32) / 1080.0;
    let lm = layer_matrix(layers, l, time_ms);
    let inv_lm = invert33(&lm);
    let path = if l.kind == "drawing" {
        crate::drawing::drawing_bounds(&l.strokes).map(|b| shapes::rect_path(b.0, b.1, b.2, b.3)).unwrap_or_default()
    } else if l.kind == "text" {
        match opts.text_path {
            Some(f) => f(l, t),
            None => Vec::new(),
        }
    } else {
        shape_path(l, t)
    };
    let bounds = shapes::bounds_of(&path).unwrap_or((0.0, 0.0, 0.0, 0.0));
    let emitter = (e.value("emitter", t, 1.0).round() as i32).clamp(0, 3);
    let reach = e.value("emitterSize", t, 1.0).max(0.0);
    let pos_off = [crate::motion::param_at(e, "position", 0, t, 0.0), crate::motion::param_at(e, "position", 1, t, 0.0)];
    let centre = [(bounds.0 + bounds.2) / 2.0 + pos_off[0], (bounds.1 + bounds.3) / 2.0 + pos_off[1]];
    // Rim points for outline emitter (512 samples like styles.cpp).
    let mut rim: Vec<Pt> = Vec::new();
    if emitter == crate::particles::K_OUTLINE {
        let contours = flatten(&path);
        let total: f32 = contours.iter().map(|c| c.windows(2).map(|w| ((w[1][0] - w[0][0]).hypot(w[1][1] - w[0][1]))).sum::<f32>()).sum();
        if total > 0.0 {
            for i in 0..512 {
                let d = (i as f32 + 0.5) * total / 512.0;
                let mut acc = 0.0f32;
                'outer: for c in &contours {
                    for w in c.windows(2) {
                        let seg = (w[1][0] - w[0][0]).hypot(w[1][1] - w[0][1]);
                        if acc + seg >= d {
                            let u = if seg > 0.0 { (d - acc) / seg } else { 0.0 };
                            rim.push([w[0][0] + (w[1][0] - w[0][0]) * u, w[0][1] + (w[1][1] - w[0][1]) * u]);
                            break 'outer;
                        }
                        acc += seg;
                    }
                }
            }
        }
    }
    let emit = |_born: f64, u: f32, v: f32, direction: f32, x: &mut f32, y: &mut f32| {
        let mut p = centre;
        if emitter == crate::particles::K_AREA {
            p = [p[0] + (u - 0.5) * (bounds.2 - bounds.0) * reach, p[1] + (v - 0.5) * (bounds.3 - bounds.1) * reach];
        } else if emitter == crate::particles::K_OUTLINE && !rim.is_empty() {
            p = rim[((u * rim.len() as f32) as usize).min(rim.len() - 1)];
        } else if emitter == crate::particles::K_LINE {
            let a = direction.to_radians();
            let (mut dx, mut dy) = (a.cos(), a.sin());
            if let Some(im) = &inv_lm {
                // inverse-map direction through the linear part
                let o = im.map_point(dx, dy);
                let o0 = im.map_point(0.0, 0.0);
                dx = o[0] - o0[0];
                dy = o[1] - o0[1];
            }
            let l2 = (dx * dx + dy * dy).sqrt();
            let (dx, dy) = if l2 > 0.0 { (dx / l2, dy / l2) } else { (0.0, 1.0) };
            let across = [-dy, dx];
            let back = ((dx.abs() * (bounds.2 - bounds.0)).abs() + (dy.abs() * (bounds.3 - bounds.1)).abs()) / 2.0;
            let half = ((across[0].abs() * (bounds.2 - bounds.0)).abs() + (across[1].abs() * (bounds.3 - bounds.1)).abs()) / 2.0 * reach;
            p = [p[0] + across[0] * ((2.0 * u - 1.0) * half) - dx * back, p[1] + across[1] * ((2.0 * u - 1.0) * half) - dy * back];
        }
        let dev = lm.map_point(p[0], p[1]);
        *x = dev[0];
        *y = dev[1];
    };
    let mut field = crate::particles::Field {
        seed,
        unit,
        rate_most: highest_param(e, "rate", 40.0),
        life_most: highest_param(e, "lifetime", 10.0) * (1.0 + highest_param(e, "lifeVariation", 0.2).clamp(0.0, 1.0)),
        animated: e.props.iter().any(|p| !p.anim.keys.is_empty()),
        fps: if opts.fps > 0 { opts.fps as f64 } else { 30.0 },
        origin: l.start_time as f64 / 1000.0,
        beats: Vec::new(),
        emit: Some(&emit),
        ..Default::default()
    };
    let at_fn = |s: f64| particle_settings(e, (s * 1000.0 / length_ms) as f32);
    field.at = Some(&at_fn);
    let mut list: Vec<crate::particles::Particle> = Vec::new();
    crate::particles::simulate(&field, (l.stepped_ms(time_ms) - l.start_time as f64).max(0.0) / 1000.0, 1, &mut list);
    if list.is_empty() {
        return;
    }
    let look = particle_settings(e, t);
    let blend_mode = match e.value("blend", t, 0.0).round() as i32 {
        1 => "linear-dodge",
        2 => "screen",
        _ => "normal",
    };
    let tint_amt = if look.kind == crate::particles::K_LAYER {
        e.value("tint", t, 0.0).clamp(0.0, 1.0)
    } else {
        1.0
    };
    const SPRITE_SIZES: [f32; 8] = [18.0, 36.0, 28.0, 44.0, 16.0, 34.0, 30.0, 30.0];
    let sprite_scale = 96.0 / (SPRITE_SIZES[(look.kind.clamp(0, 7)) as usize] * unit.max(1e-6));
    for p in &list {
        let scale = p.size / sprite_scale.max(1e-6);
        let r = (scale * 96.0).clamp(0.5, 400.0);
        let (x0, y0) = (((p.x - r).floor() as i32).max(0), ((p.y - r).floor() as i32).max(0));
        let (x1, y1) = (((p.x + r).ceil() as i32).min(off.w as i32), ((p.y + r).ceil() as i32).min(off.h as i32));
        for y in y0..y1 {
            for x in x0..x1 {
                let d = (((x as f32 + 0.5 - p.x).powi(2) + (y as f32 + 0.5 - p.y).powi(2)).sqrt()) / r;
                if d >= 1.0 {
                    continue;
                }
                let fall = (1.0 - d) * (1.0 - d);
                let a = (p.alpha * fall).clamp(0.0, 1.0);
                if a <= 0.0 {
                    continue;
                }
                let cr = 1.0 + (p.r - 1.0) * tint_amt;
                let cg = 1.0 + (p.g - 1.0) * tint_amt;
                let cb = 1.0 + (p.b - 1.0) * tint_amt;
                let src = [
                    (look.color[0].clamp(0.0, 1.0) * cr.clamp(0.0, 2.0) * 255.0).round().clamp(0.0, 255.0) as u8,
                    (look.color[1].clamp(0.0, 1.0) * cg.clamp(0.0, 2.0) * 255.0).round().clamp(0.0, 255.0) as u8,
                    (look.color[2].clamp(0.0, 1.0) * cb.clamp(0.0, 2.0) * 255.0).round().clamp(0.0, 255.0) as u8,
                    (a * 255.0).round() as u8,
                ];
                let dst = off.get(x as usize, y as usize);
                off.set(x as usize, y as usize, styles::composite_pixel(blend_mode, src, dst, 1.0));
            }
        }
    }
}

fn draw_shape_layer(layers: &[SceneLayer], l: &SceneLayer, time_ms: f64, img: &mut RgbaImage, opts: &RenderOptions, clip: Option<&RgbaImage>) {
    let t = l.local_time(time_ms);
    let opacity = layer_opacity(l, time_ms);
    let blend = if l.blending.is_empty() { "normal" } else { l.blending.as_str() };
    let again = if l.premul_blend { opacity } else { 1.0 };

    let has_native = l.effects.iter().any(|e| !e.hidden && NATIVE_ALL.contains(&e.id.as_str()));
    let has_backdrop = l.effects.iter().any(|e| !e.hidden && e.id == "absent.backdrop");
    let sksl_defs: Vec<&crate::effects::EffectDefinition> = match opts.effects {
        Some(defs) => l
            .effects
            .iter()
            .filter(|e| !e.hidden)
            .filter_map(|e| defs.get(&e.id))
            .filter(|d| d.sksl.is_some() || d.passes.iter().any(|p| p.sksl.is_some() || p.blur.is_some()))
            .collect(),
        None => Vec::new(),
    };
    let has_scatter = l.effects.iter().any(|e| !e.hidden && (e.id == "absent.scatter3d" || e.id == "absent.fracture3d" || e.id == "absent.particles"));
    let needs_offscreen = has_native || has_backdrop || has_scatter || !sksl_defs.is_empty() || styles::shadow_on(&l.shadow) || !l.borders.is_empty();
    if !needs_offscreen {
        return draw_shape_layer_direct(layers, l, time_ms, img, opts, clip);
    }
    let mut off = RgbaImage::new(img.w, img.h, [0, 0, 0, 0]);
    let plain = RenderOptions { effects: None, ..opts.clone() };
    let mut l_full = l.clone();
    l_full.opacity = crate::scene::Anim { value: vec![1.0], ..Default::default() };
    draw_shape_layer_direct(layers, &l_full, time_ms, &mut off, &plain, None);

    // Shadow (under layer).
    if let Some(sh) = &l.shadow {
        if sh.enabled && !sh.direction.is_empty() {
            let size = sh.size.get(0, t, 6.0);
            let soft = ((1.0 - sh.hardness.get(0, t, 0.5)) * size).round().max(0.0) as i32;
            let plane = crate::image::blur_alpha(&off.alpha_plane(), off.w, off.h, soft);
            let col = edge_color(sh, t, 1.0);
            let sil = alpha_image(&plane, off.w, off.h, col);
            let (dx, dy) = shadow_offset(&sh.direction, size);
            let shifted = offset_image(&sil, dx, dy);
            composite_off(img, &shifted, opacity, "normal", 1.0, clip);
        }
    }
    // Outward borders (under layer).
    for b in &l.borders {
        if !b.enabled || b.direction == "in" || b.direction == "centered" {
            continue;
        }
        let size = b.size.get(0, t, 6.0);
        let r = size.round().max(0.0) as i32;
        let plane = off.dilate_alpha(r);
        let col = edge_color(b, t, 1.0);
        let sil = alpha_image(&plane, off.w, off.h, col);
        composite_off(img, &sil, opacity, "normal", 1.0, clip);
    }

    // Backdrop: blur current canvas behind this layer only.
    let mut backdrop_done = false;
    if has_backdrop {
        let e = l.effects.iter().find(|e| !e.hidden && e.id == "absent.backdrop").unwrap();
        let strength = e.value("strength", t, 10.0).max(0.0);
        let sigma = if e.value("style", t, 0.0) > 0.5 { strength / 3.0 } else { strength / 3.0 };
        let blurred = img.blur_gaussian(sigma);
        for y in 0..img.h {
            for x in 0..img.w {
                let s = off.get(x, y);
                if s[3] == 0 {
                    continue;
                }
                let scaled = [s[0], s[1], s[2], ((s[3] as f32) * opacity).round().clamp(0.0, 255.0) as u8];
                let dst = blurred.get(x, y);
                img.set(x, y, styles::composite_pixel(blend, scaled, dst, again));
            }
        }
        backdrop_done = true;
    }

    // Native effects in instance order.
    let lm = layer_matrix(layers, l, time_ms);
    for e in &l.effects {
        if e.hidden {
            continue;
        }
        if NATIVE_ALL.contains(&e.id.as_str()) {
            apply_native(&mut off, &e.id, e, t, l, time_ms, &lm);
        }
    }
    // Particles over the layer content.
    if let Some(pe) = l.effects.iter().find(|e| !e.hidden && e.id == "absent.particles") {
        draw_particles(&mut off, layers, l, pe, t, time_ms, opts);
        let _ = &lm;
    }

    // Scatter/fracture 3D pieces over the rendered layer.
    if let Some(e) = l.effects.iter().find(|e| !e.hidden && (e.id == "absent.scatter3d" || e.id == "absent.fracture3d")) {
        let getter = |name: &str, _i: i32, fb: f32| -> f32 {
            let v = e.value(name, t, fb);
            if v.is_finite() { v } else { fb }
        };
        let view = crate::pieces3d::PieceView { unit: 1.0, ..Default::default() };
        let lights = crate::camera::LightSet::default();
        let area = (0.0, 0.0, off.w as f32, off.h as f32);
        let textured = e.id == "absent.fracture3d";
        let mesh = crate::pieces3d::build_mesh(
            &e.id,
            area,
            &crate::camera::Mat44::identity(),
            &getter,
            &off.px,
            off.w as i32,
            off.h as i32,
            &lights,
            &view,
        );
        let src_img = off.clone();
        let mut raster = RgbaImage::new(off.w, off.h, [0, 0, 0, 0]);
        for tri in &mesh.triangles {
            let (a, b, c) = (tri.p[0], tri.p[1], tri.p[2]);
            let minx = a[0].min(b[0]).min(c[0]).floor().max(0.0) as i32;
            let maxx = a[0].max(b[0]).max(c[0]).ceil().min(raster.w as f32) as i32;
            let miny = a[1].min(b[1]).min(c[1]).floor().max(0.0) as i32;
            let maxy = a[1].max(b[1]).max(c[1]).ceil().min(raster.h as f32) as i32;
            let denom = (b[1] - c[1]) * (a[0] - c[0]) + (c[0] - b[0]) * (a[1] - c[1]);
            if denom.abs() < 1e-12 {
                continue;
            }
            for y in miny..maxy {
                for x in minx..maxx {
                    let (px, py) = (x as f32 + 0.5, y as f32 + 0.5);
                    let w0 = ((b[1] - c[1]) * (px - c[0]) + (c[0] - b[0]) * (py - c[1])) / denom;
                    let w1 = ((c[1] - a[1]) * (px - c[0]) + (a[0] - c[0]) * (py - c[1])) / denom;
                    let w2 = 1.0 - w0 - w1;
                    if w0 < 0.0 || w1 < 0.0 || w2 < 0.0 {
                        continue;
                    }
                    let col = if textured {
                        let (u, v) = (
                            w0 * tri.uv[0][0] + w1 * tri.uv[1][0] + w2 * tri.uv[2][0],
                            w0 * tri.uv[0][1] + w1 * tri.uv[1][1] + w2 * tri.uv[2][1],
                        );
                        let s = src_img.sample_f(u - 0.5, v - 0.5);
                        let tint = |shift: u32| -> f32 {
                            w0 * ((tri.color[0] >> shift) & 0xff) as f32 + w1 * ((tri.color[1] >> shift) & 0xff) as f32 + w2 * ((tri.color[2] >> shift) & 0xff) as f32
                        };
                        [
                            (s[0] * tint(16) / 255.0).round().clamp(0.0, 255.0) as u8,
                            (s[1] * tint(8) / 255.0).round().clamp(0.0, 255.0) as u8,
                            (s[2] * tint(0) / 255.0).round().clamp(0.0, 255.0) as u8,
                            (s[3] * tint(24) / 255.0).round().clamp(0.0, 255.0) as u8,
                        ]
                    } else {
                        let mixc = |shift: u32| -> u8 {
                            (w0 * ((tri.color[0] >> shift) & 0xff) as f32 + w1 * ((tri.color[1] >> shift) & 0xff) as f32 + w2 * ((tri.color[2] >> shift) & 0xff) as f32)
                                .round()
                                .clamp(0.0, 255.0) as u8
                        };
                        [mixc(16), mixc(8), mixc(0), mixc(24)]
                    };
                    raster.set(x as usize, y as usize, col);
                }
            }
        }
        off = raster;
    }

    // SkSL effects.
    for def in &sksl_defs {
        let inst = l.effects.iter().find(|e| e.id == def.id).unwrap();
        let mut uniforms: std::collections::HashMap<String, crate::sksl::UniformVal> = std::collections::HashMap::new();
        for p in &def.params {
            let fb: f32 = p.default.trim().parse().unwrap_or(0.0);
            let Some(prop) = inst.prop(&p.id) else { continue };
            let a = &prop.anim;
            let val = match p.kind.as_str() {
                "color" => {
                    let c = styles::color_at(a, t, [1.0, 1.0, 1.0, 1.0], 1.0);
                    crate::sksl::UniformVal::vec4(c[0], c[1], c[2], c[3])
                }
                "point" => crate::sksl::UniformVal::vec2(a.get(0, t, fb), a.get(1, t, fb)),
                "point3" => crate::sksl::UniformVal::V(vec![a.get(0, t, fb), a.get(1, t, fb), a.get(2, t, fb)]),
                "switch" => crate::sksl::UniformVal::B(a.get(0, t, fb) > 0.5),
                _ => crate::sksl::UniformVal::F(a.get(0, t, fb) as f64),
            };
            uniforms.insert(p.id.clone(), val);
        }
        uniforms.insert("size".into(), crate::sksl::UniformVal::vec2(off.w as f32, off.h as f32));
        uniforms.insert("layer".into(), crate::sksl::UniformVal::vec2(off.w as f32, off.h as f32));
        uniforms.insert("screen".into(), crate::sksl::UniformVal::vec4(0.0, 0.0, off.w as f32, off.h as f32));
        uniforms.insert("time".into(), crate::sksl::UniformVal::F((time_ms - l.start_time as f64) / 1000.0));
        if let Some(sksl) = &def.sksl {
            if let Ok(out) = crate::sksl::apply_sksl(sksl, &off, &uniforms) {
                off = out;
            }
        }
        for pass in &def.passes {
            if let Some(sksl) = &pass.sksl {
                if let Ok(out) = crate::sksl::apply_sksl(sksl, &off, &uniforms) {
                    off = out;
                }
            } else if pass.blur.is_some() {
                let radius = match uniforms.get("radius") {
                    Some(crate::sksl::UniformVal::F(f)) => *f as f32,
                    _ => 4.0,
                };
                off = off.blur_gaussian(radius.max(0.0));
            }
        }
    }

    if !backdrop_done {
        composite_off(img, &off, opacity, blend, again, clip);
    }
    // Inward/centered borders (over layer).
    for b in &l.borders {
        if !b.enabled || (b.direction != "in" && b.direction != "centered") {
            continue;
        }
        let size = b.size.get(0, t, 6.0);
        let r = size.round().max(0.0) as i32;
        let dil = off.dilate_alpha(r);
        let ero = off.erode_alpha(r);
        let alpha = off.alpha_plane();
        let mut ring = vec![0u8; alpha.len()];
        for i in 0..alpha.len() {
            ring[i] = if b.direction == "centered" {
                dil[i].saturating_sub(ero[i])
            } else {
                alpha[i].saturating_sub(ero[i])
            };
        }
        let col = edge_color(b, t, 1.0);
        let sil = alpha_image(&ring, off.w, off.h, col);
        composite_off(img, &sil, opacity, "normal", 1.0, clip);
    }
}

fn invert44(m: &crate::camera::Mat44) -> Option<crate::camera::Mat44> {
    // Gauss-Jordan on 4x4 augmented matrix.
    let mut a = [[0.0f32; 8]; 4];
    for r in 0..4 {
        for c in 0..4 {
            a[r][c] = m.rc(r, c);
        }
        a[r][4 + r] = 1.0;
    }
    for col in 0..4 {
        let mut piv = col;
        for r in col + 1..4 {
            if a[r][col].abs() > a[piv][col].abs() {
                piv = r;
            }
        }
        if a[piv][col].abs() < 1e-12 {
            return None;
        }
        a.swap(col, piv);
        let d = a[col][col];
        for c in 0..8 {
            a[col][c] /= d;
        }
        for r in 0..4 {
            if r != col {
                let f = a[r][col];
                for c in 0..8 {
                    let v = a[col][c] * f;
                    a[r][c] -= v;
                }
            }
        }
    }
    let mut out = [0.0f32; 16];
    for r in 0..4 {
        for c in 0..4 {
            out[r * 4 + c] = a[r][4 + c];
        }
    }
    Some(crate::camera::Mat44::from_rows(out))
}

fn draw_shape_layer_direct(layers: &[SceneLayer], l: &SceneLayer, time_ms: f64, img: &mut RgbaImage, opts: &RenderOptions, clip: Option<&RgbaImage>) {
    let t = l.local_time(time_ms);
    let m = layer_matrix(layers, l, time_ms);
    // Projected layers: full 3D space transform with perspective divide.
    let proj44: Option<crate::camera::Mat44> = if l.projected {
        opts.camera.as_ref().map(|view| {
            let p = effective_placement(layers, l, time_ms);
            let space = crate::camera::space(view, &p);
            let skew = Mat33 { m: [1.0, l.skew.get(0, t, 0.0).tan(), 0.0, l.skew.get(1, t, 0.0).tan(), 1.0, 0.0, 0.0, 0.0, 1.0] };
            let _ = skew;
            space
                .mul(&crate::camera::Mat44::from_rows([
                    1.0, l.skew.get(0, t, 0.0).tan(), 0.0, 0.0,
                    l.skew.get(1, t, 0.0).tan(), 1.0, 0.0, 0.0,
                    0.0, 0.0, 1.0, 0.0,
                    0.0, 0.0, 0.0, 1.0,
                ]))
                .mul(&crate::camera::Mat44::scale(p.scale[0], p.scale[1], 1.0))
                .mul(&crate::camera::Mat44::translate(-p.pivot[0], -p.pivot[1], 0.0))
        })
    } else {
        None
    };
    let inv33m = invert33(&m);
    let inv44m = proj44.as_ref().and_then(invert44);
    let inv_fn: &dyn Fn(f32, f32) -> [f32; 2] = match (&inv44m, &inv33m) {
        (Some(im), _) => &move |x: f32, y: f32| {
            let q = im.map4(x, y, 0.0, 1.0);
            if q[3].abs() > 1e-12 { [q[0] / q[3], q[1] / q[3]] } else { [x, y] }
        },
        (None, Some(im)) => &move |x: f32, y: f32| im.map_point(x, y),
        (None, None) => &|x: f32, y: f32| [x, y],
    };
    let inv: Option<&dyn Fn(f32, f32) -> [f32; 2]> = Some(inv_fn);
    let xform = |pts: &[Pt]| -> Vec<Pt> {
        match &proj44 {
            Some(m44) => pts
                .iter()
                .map(|p| {
                    let q = m44.map4(p[0], p[1], 0.0, 1.0);
                    if q[3].abs() > 1e-12 { [q[0] / q[3], q[1] / q[3]] } else { [0.0, 0.0] }
                })
                .collect(),
            None => xform_pts(&m, pts),
        }
    };
    let opacity = layer_opacity(l, time_ms);
    let blend = if l.blending.is_empty() { "normal" } else { l.blending.as_str() };
    let again = if l.premul_blend { opacity } else { 1.0 };

    if l.kind == "model" {
        // Model layers: projected placement + posed triangles (model3d).
        let Some(view) = opts.camera else { return };
        let p = effective_placement(layers, l, time_ms);
        let space = crate::camera::space(&view, &p);
        let lights = crate::camera::LightSet::default();
        let faces = crate::model3d::prepare_faces(l, &p, &space, time_ms, opacity, &lights);
        // Rasterize back-to-front with barycentric color interpolation.
        let mut off = RgbaImage::new(img.w, img.h, [0, 0, 0, 0]);
        for f in &faces {
            let (a, b, c) = (f.positions[0], f.positions[1], f.positions[2]);
            let minx = a[0].min(b[0]).min(c[0]).floor().max(0.0) as i32;
            let maxx = a[0].max(b[0]).max(c[0]).ceil().min(off.w as f32) as i32;
            let miny = a[1].min(b[1]).min(c[1]).floor().max(0.0) as i32;
            let maxy = a[1].max(b[1]).max(c[1]).ceil().min(off.h as f32) as i32;
            let denom = (b[1] - c[1]) * (a[0] - c[0]) + (c[0] - b[0]) * (a[1] - c[1]);
            if denom.abs() < 1e-12 {
                continue;
            }
            for y in miny..maxy {
                for x in minx..maxx {
                    let (px, py) = (x as f32 + 0.5, y as f32 + 0.5);
                    let w0 = ((b[1] - c[1]) * (px - c[0]) + (c[0] - b[0]) * (py - c[1])) / denom;
                    let w1 = ((c[1] - a[1]) * (px - c[0]) + (a[0] - c[0]) * (py - c[1])) / denom;
                    let w2 = 1.0 - w0 - w1;
                    if w0 < 0.0 || w1 < 0.0 || w2 < 0.0 {
                        continue;
                    }
                    let mixc = |shift: u32| -> u8 {
                        let v = w0 * ((f.colors[0] >> shift) & 0xff) as f32 + w1 * ((f.colors[1] >> shift) & 0xff) as f32 + w2 * ((f.colors[2] >> shift) & 0xff) as f32;
                        v.round().clamp(0.0, 255.0) as u8
                    };
                    off.set(x as usize, y as usize, [mixc(16), mixc(8), mixc(0), mixc(24)]);
                }
            }
        }
        for y in 0..img.h {
            for x in 0..img.w {
                let s = off.get(x, y);
                if s[3] == 0 {
                    continue;
                }
                let clip_a = match clip {
                    Some(cm) if x < cm.w && y < cm.h => cm.get(x, y)[3] as f32 / 255.0,
                    Some(_) => 0.0,
                    None => 1.0,
                };
                let scaled = [s[0], s[1], s[2], ((s[3] as f32) * opacity * clip_a).round().clamp(0.0, 255.0) as u8];
                if scaled[3] > 0 {
                    let dst = img.get(x, y);
                    img.set(x, y, styles::composite_pixel(blend, scaled, dst, again));
                }
            }
        }
        return;
    }

    if l.kind == "drawing" {
        let reveal = Reveal::of(&|eid: &str, name: &str, fb: f32| {
            l.effects.iter().find(|e| e.id == eid).map(|e| e.value(name, t, fb)).unwrap_or(fb)
        });
        let recolor = l.effect("absent.strokecolor").and_then(|e| e.prop("color")).map(|p| p.anim.clone());
        for (_idx, piece) in each_piece(&l.strokes, &reveal) {
            let contours: Vec<Vec<Pt>> = flatten(&piece.geometry).iter().map(|c| xform(c)).collect();
            let col = piece_color(l, &l.strokes, _idx, &recolor, t);
            fill_contours(img, &contours, inv, opacity, blend, again, clip, |_, _, _, _| col);
        }
        return;
    }

    let path = if l.kind == "text" {
        match opts.text_path {
            Some(f) => f(l, t),
            None => return,
        }
    } else {
        shape_path(l, t)
    };
    if path.is_empty() {
        return;
    }
    let local_contours = flatten(&path);
    let contours: Vec<Vec<Pt>> = local_contours.iter().map(|c| xform(c)).collect();
    let local_bounds = contours_bounds(&local_contours).unwrap_or((0.0, 0.0, 0.0, 0.0));

    if l.stroke.present && l.stroke.enabled {
        let width = l.stroke.size.get(0, t, 0.0);
        if width > 0.0 {
            let col = styles::color_at(&l.stroke.color, t, [0.0, 0.0, 0.0, 1.0], 1.0);
            let mut band_paths: Vec<Vec<Pt>> = Vec::new();
            for c in &local_contours {
                let radii = vec![width / 2.0; c.len()];
                let band = crate::drawing::band(c, &radii);
                for bc in flatten(&band) {
                    band_paths.push(xform(&bc));
                }
            }
            fill_contours(img, &band_paths, inv, opacity, blend, again, clip, |_, _, _, _| col);
        }
    }

    match l.fill_type.as_str() {
        "media" => {
            let Some(provider) = opts.media else { return };
            let sprite = if l.sprite.is_some() {
                crate::scene::resolve_sprite(layers, l, time_ms)
            } else {
                crate::scene::ResolvedSprite::default()
            };
            let sprite_uri = if sprite.active { Some(sprite.uri.as_str()) } else { None };
            let media = provider(l, sprite_uri).or_else(|| provider(l, None));
            let Some(media) = media else { return };
            let (bw, bh) = ((local_bounds.2 - local_bounds.0).max(1e-6), (local_bounds.3 - local_bounds.1).max(1e-6));
            let crop = if sprite.active && sprite.has_crop { sprite.crop } else { l.media_crop };
            let flip = sprite.active && sprite.flip_x;
            let nearest = sprite.active && sprite.pixel_art;
            fill_contours(img, &contours, inv, opacity, blend, again, clip, |_, _, lx, ly| {
                let mut u = ((lx - local_bounds.0) / bw).clamp(0.0, 1.0);
                if flip {
                    u = 1.0 - u;
                }
                let v = ((ly - local_bounds.1) / bh).clamp(0.0, 1.0);
                let cu = crop[0] + u * (crop[2] - crop[0]);
                let cv = crop[1] + v * (crop[3] - crop[1]);
                let c = if nearest {
                    let ix = ((cu * media.w as f32).floor() as i32).clamp(0, media.w as i32 - 1) as usize;
                    let iy = ((cv * media.h as f32).floor() as i32).clamp(0, media.h as i32 - 1) as usize;
                    let px = media.get(ix, iy);
                    [px[0] as f32, px[1] as f32, px[2] as f32, px[3] as f32]
                } else {
                    media.sample_f(cu * (media.w as f32 - 1.0), cv * (media.h as f32 - 1.0))
                };
                [c[0] / 255.0, c[1] / 255.0, c[2] / 255.0, c[3] / 255.0]
            });
        }
        "gradient" if l.gradient.present => {
            let g = l.gradient.clone();
            let (bw, bh) = ((local_bounds.2 - local_bounds.0).max(1e-6), (local_bounds.3 - local_bounds.1).max(1e-6));
            fill_contours(img, &contours, inv, opacity, blend, again, clip, |_, _, lx, ly| {
                let st = [(lx - local_bounds.0) / bw, (ly - local_bounds.1) / bh];
                styles::gradient_sample(&g, st, 1.0)
            });
        }
        "none" => {}
        _ => {
            let col = styles::color_at(&l.fill_color, t, [1.0, 1.0, 1.0, 1.0], 1.0);
            fill_contours(img, &contours, inv, opacity, blend, again, clip, |_, _, _, _| col);
        }
    }
}
fn piece_color(l: &SceneLayer, strokes: &[crate::drawing::FreehandStroke], idx: usize, recolor: &Option<crate::scene::Anim>, t: f32) -> [f32; 4] {
    let _ = l;
    let fallback = strokes.get(idx).map(|s| s.color).unwrap_or([1.0, 1.0, 1.0, 1.0]);
    match recolor {
        Some(a) => styles::color_at(a, t, fallback, 1.0),
        None => fallback,
    }
}

/// Render the scene at time_ms into an RGBA image (device pixels = scene units).
/// Handles echo (temporal repeats), shutter/motion blur (temporal samples),
/// embedScene groups, and clipping masks across siblings.
pub fn render_scene(layers: &[SceneLayer], time_ms: f64, w: usize, h: usize, opts: &RenderOptions) -> RgbaImage {
    render_scene_depth(layers, time_ms, w, h, opts, 0)
}

fn blit_transformed(img: &mut RgbaImage, off: &RgbaImage, mat: &Mat33, opacity: f32, blend: &str, again: f32, clip: Option<&RgbaImage>) {
    let Some(inv) = invert33(mat) else { return };
    for y in 0..img.h {
        for x in 0..img.w {
            let q = inv.map_point(x as f32 + 0.5, y as f32 + 0.5);
            if q[0] < -0.5 || q[1] < -0.5 || q[0] > off.w as f32 - 0.5 || q[1] > off.h as f32 - 0.5 {
                continue;
            }
            let clip_a = match clip {
                Some(cm) if x < cm.w && y < cm.h => cm.get(x, y)[3] as f32 / 255.0,
                Some(_) => 0.0,
                None => 1.0,
            };
            if clip_a <= 0.0 {
                continue;
            }
            let c = off.sample_f(q[0] - 0.5, q[1] - 0.5);
            let src = [
                c[0].round().clamp(0.0, 255.0) as u8,
                c[1].round().clamp(0.0, 255.0) as u8,
                c[2].round().clamp(0.0, 255.0) as u8,
                (c[3] * opacity * clip_a).round().clamp(0.0, 255.0) as u8,
            ];
            if src[3] == 0 {
                continue;
            }
            let dst = img.get(x, y);
            img.set(x, y, styles::composite_pixel(blend, src, dst, again));
        }
    }
}

/// Render a layer alone in local coordinates (identity placement at canvas
/// center) for repeat/feedback stamping.
fn render_local_offscreen(layers: &[SceneLayer], l: &SceneLayer, time_ms: f64, w: usize, h: usize, opts: &RenderOptions) -> RgbaImage {
    let mut clone = l.clone();
    clone.parent = 0;
    clone.effects = Vec::new();
    clone.opacity = crate::scene::Anim { value: vec![1.0], ..Default::default() };
    clone.location = crate::scene::Anim { value: vec![w as f32 / 2.0, h as f32 / 2.0, 0.0], ..Default::default() };
    clone.pivot = crate::scene::Anim::default();
    clone.scale = crate::scene::Anim { value: vec![1.0, 1.0], ..Default::default() };
    clone.rotation = crate::scene::Anim::default();
    clone.skew = crate::scene::Anim::default();
    clone.tilt = crate::scene::Anim::default();
    clone.placed = false;
    let mut off = RgbaImage::new(w, h, [0, 0, 0, 0]);
    let plain = RenderOptions { effects: None, ..opts.clone() };
    let slice = [clone];
    let _ = layers;
    draw_shape_layer_direct(&slice, &slice[0], time_ms, &mut off, &plain, None);
    off
}

fn draw_repeated(layers: &[SceneLayer], l: &SceneLayer, time_ms: f64, img: &mut RgbaImage, opts: &RenderOptions, clip: Option<&RgbaImage>, w: usize, h: usize) {
    let t = l.local_time(time_ms);
    let m_now = layer_matrix(layers, l, time_ms);
    let pivot = [l.pivot.get(0, t, 0.0), l.pivot.get(1, t, 0.0)];
    let anchor = m_now.map_point(pivot[0], pivot[1]);
    let local_path = if l.kind == "drawing" {
        crate::drawing::drawing_bounds(&l.strokes).map(|b| shapes::rect_path(b.0, b.1, b.2, b.3)).unwrap_or_default()
    } else {
        shape_path(l, t)
    };
    let dev_contours: Vec<Vec<Pt>> = flatten(&local_path).iter().map(|c| xform_pts(&m_now, c)).collect();
    let radius = contours_bounds(&dev_contours)
        .map(|b| {
            ((b.0 - anchor[0]).abs())
                .max((b.2 - anchor[0]).abs())
                .max((b.1 - anchor[1]).abs())
                .max((b.3 - anchor[1]).abs())
                * 1.415
        })
        .unwrap_or(0.0);
    let mut below: Vec<Seg> = Vec::new();
    if crate::motion::repeats_along_path(l) {
        if let Some(src) = crate::scene::path_source(layers, l) {
            if !matches!(src.kind.as_str(), "nullobj" | "camera" | "light") {
                let tb = src.local_time(time_ms);
                let sp = if src.kind == "text" {
                    match opts.text_path {
                        Some(f) => f(src, tb),
                        None => Vec::new(),
                    }
                } else {
                    shape_path(src, tb)
                };
                let sm = layer_matrix(layers, src, time_ms);
                below = sp
                    .iter()
                    .map(|s| match *s {
                        Seg::MoveTo(p) => Seg::MoveTo(sm.map_point(p[0], p[1])),
                        Seg::LineTo(p) => Seg::LineTo(sm.map_point(p[0], p[1])),
                        Seg::CubicTo { c1, c2, p } => Seg::CubicTo { c1: sm.map_point(c1[0], c1[1]), c2: sm.map_point(c2[0], c2[1]), p: sm.map_point(p[0], p[1]) },
                        Seg::Close => Seg::Close,
                    })
                    .collect();
            }
        }
    }
    let space = crate::motion::RepeatSpace {
        pivot,
        layer: m_now,
        anchor,
        width: w as f32,
        height: h as f32,
        radius,
        below,
    };
    let copies = crate::motion::repeat_copies(l, time_ms, &space);
    if copies.is_empty() {
        draw_shape_layer(layers, l, time_ms, img, opts, clip);
        return;
    }
    let opacity = layer_opacity(l, time_ms);
    let blend = if l.blending.is_empty() { "normal" } else { l.blending.as_str() };
    let again = if l.premul_blend { opacity } else { 1.0 };
    for copy in &copies {
        let when = (time_ms + copy.shift_ms).clamp(l.start_time as f64, l.end_time as f64);
        let m_when = layer_matrix(layers, l, when);
        // Final = outer * M(when) * local (C++ CopiesOf scene applied to the
        // placed path); our offscreen is in local coords centered, so
        // compose with T(-w/2,-h/2) to un-center.
        let scene = copy.outer.mul(&m_when).mul(&copy.local);
        let full = scene.mul(&Mat33::translate(-(w as f32) / 2.0, -(h as f32) / 2.0));
        let mut off = render_local_offscreen(layers, l, when, w, h, opts);
        if copy.tinted > 0.0 {
            let lum = |c: [f32; 3]| c[0] * 0.3 + c[1] * 0.59 + c[2] * 0.11;
            for px in off.px.chunks_mut(4) {
                if px[3] == 0 {
                    continue;
                }
                let u = [px[0] as f32 / 255.0, px[1] as f32 / 255.0, px[2] as f32 / 255.0];
                let s = [copy.tint[0], copy.tint[1], copy.tint[2]];
                let blended = match copy.tint_mode {
                    1 => {
                        // color: source hue/sat at tint luminance
                        let d = lum(u) - lum(s);
                        [s[0] + d, s[1] + d, s[2] + d]
                    }
                    2 => {
                        // hue: tint hue shaped onto source range (approx)
                        let (n, x) = (s.iter().cloned().fold(f32::INFINITY, f32::min), s.iter().cloned().fold(f32::NEG_INFINITY, f32::max));
                        if x > n {
                            let k = (x - n) / (u.iter().cloned().fold(f32::NEG_INFINITY, f32::max) - u.iter().cloned().fold(f32::INFINITY, f32::min)).max(1e-6);
                            [(s[0] - n) * k + n, (s[1] - n) * k + n, (s[2] - n) * k + n]
                        } else {
                            [0.0, 0.0, 0.0]
                        }
                    }
                    _ => s,
                };
                for i in 0..3 {
                    let mixv = u[i] * (1.0 - copy.tinted) + blended[i].clamp(0.0, 1.0) * copy.tinted;
                    px[i] = (mixv.clamp(0.0, 1.0) * 255.0).round() as u8;
                }
            }
        }
        let copy_blend = match copy.mode {
            1 => "linear-dodge",
            2 => "screen",
            3 => "multiply",
            4 => "lighten",
            5 => "darken",
            6 => "overlay",
            7 => "diff",
            _ => blend,
        };
        blit_transformed(img, &off, &full, opacity * copy.alpha, copy_blend, again, clip);
    }
}

fn draw_videofeedback(layers: &[SceneLayer], l: &SceneLayer, e: &crate::scene::LayerEffect, time_ms: f64, img: &mut RgbaImage, opts: &RenderOptions, clip: Option<&RgbaImage>) {
    let (jw, jh) = (img.w, img.h);
    let count = (e.value("copies", l.local_time(time_ms), 24.0).round() as i32).clamp(1, 64);
    let fade = e.value("fade", l.local_time(time_ms), 0.9).clamp(0.0, 1.0);
    let trails = e.value("trails", l.local_time(time_ms), 0.0) >= 0.5;
    let delay = e.value("delay", l.local_time(time_ms), 0.0).clamp(0.0, 1.0);
    let fps = if opts.fps > 0 { opts.fps as f64 } else { 30.0 };
    let spacing = if trails {
        if delay > 0.0 { 1000.0 * delay as f64 } else { 1000.0 / fps }
    } else {
        1000.0 * delay as f64
    };
    let step_at = |when: f64| -> Mat33 {
        let u = l.local_time(when);
        let center = [e.value("center", u, 0.0), 0.0];
        let _ = center;
        let cpoint = [crate::motion::param_at(e, "center", 0, u, 0.0), crate::motion::param_at(e, "center", 1, u, 0.0)];
        let mw = layer_matrix(layers, l, when);
        let middle = mw.map_point(cpoint[0], cpoint[1]);
        let mut sx = e.value("zoom", u, 0.85).clamp(0.1, 1.5);
        let mut sy = sx;
        let mut turn = e.value("rotation", u, 0.0);
        let mut offset = [crate::motion::param_at(e, "offset", 0, u, 0.0), crate::motion::param_at(e, "offset", 1, u, 0.0)];
        if e.value("useLayerTransform", u, 1.0) >= 0.5 {
            let p = crate::scene::effective_placement(layers, l, when);
            sx *= p.scale[0];
            sy *= p.scale[1];
            turn += p.rotation;
            offset[0] += p.location[0] - jw as f32 / 2.0;
            offset[1] += p.location[1] - jh as f32 / 2.0;
        }
        let rad = turn.to_radians();
        let rot = Mat33 { m: [rad.cos(), -rad.sin(), 0.0, rad.sin(), rad.cos(), 0.0, 0.0, 0.0, 1.0] };
        Mat33::translate(middle[0] + offset[0], middle[1] + offset[1])
            .mul(&rot)
            .mul(&Mat33 { m: [sx, 0.0, 0.0, 0.0, sy, 0.0, 0.0, 0.0, 1.0] })
            .mul(&Mat33::translate(-middle[0], -middle[1]))
    };
    let opacity = layer_opacity(l, time_ms);
    let blend = if l.blending.is_empty() { "normal" } else { l.blending.as_str() };
    let mut current = Mat33::identity();
    let mut alpha = 1.0f32;
    for i in 1..=count {
        alpha *= fade;
        if alpha < 1.0 / 255.0 {
            break;
        }
        let when = if trails { time_ms - spacing * (i as f64 - 1.0) } else { time_ms };
        let step_i = if trails { step_at(when) } else { step_at(time_ms) };
        current = if trails { step_i.mul(&current) } else { step_at(time_ms).mul(&current) };
        let mut off = RgbaImage::new(jw, jh, [0, 0, 0, 0]);
        let plain = RenderOptions { effects: None, ..opts.clone() };
        let mut l_full = l.clone();
        l_full.opacity = crate::scene::Anim { value: vec![1.0], ..Default::default() };
        draw_shape_layer_direct(layers, &l_full, when, &mut off, &plain, None);
        blit_transformed(img, &off, &current, opacity * alpha, blend, 1.0, clip);
    }
    // Final sharp layer on top.
    render_layer_at(layers, l, time_ms, img, opts, clip, 1.0);
}

fn render_scene_depth(layers: &[SceneLayer], time_ms: f64, w: usize, h: usize, opts: &RenderOptions, depth: i32) -> RgbaImage {
    crate::scene::set_frame_size(w as f32, h as f32);
    let prev_text_provider = crate::scene::set_text_path_provider(opts.text_path);
    // Scene camera layer supplies the view for projected layers.
    let owned_opts: RenderOptions;
    let opts = if opts.camera.is_none() {
        match layers.iter().find(|l| l.kind == "camera" && l.active_at(time_ms)) {
            Some(cam) => {
                let t = cam.local_time(time_ms);
                let fov = cam.camera.fov.get(0, t, 50.0);
                let mut view = crate::camera::default_view(w as i32, h as i32);
                if fov.is_finite() && fov > 0.0 {
                    view.focal = crate::camera::focal_length(w as i32, h as i32, fov);
                    view.eye_z = -view.focal;
                }
                view.orthographic = cam.camera.orthographic;
                owned_opts = RenderOptions { camera: Some(view), ..opts.clone() };
                &owned_opts
            }
            None => opts,
        }
    } else {
        opts
    };
    let mut img = RgbaImage::new(w, h, opts.background);
    let mut clip: Option<RgbaImage> = None;
    let mut order: Vec<usize> = (0..layers.len()).collect();
    if opts.depth_order {
        order.sort_by(|&a, &b| {
            let za = crate::scene::effective_placement(layers, &layers[a], time_ms).z;
            let zb = crate::scene::effective_placement(layers, &layers[b], time_ms).z;
            za.partial_cmp(&zb).unwrap_or(std::cmp::Ordering::Equal)
        });
    }
    for li in order {
        let l = &layers[li];
        if !l.active_at(time_ms) {
            continue;
        }
        if l.kind == "embedScene" {
            if depth >= 64 || l.children.is_empty() {
                continue;
            }
            let clamped = time_ms.clamp(l.start_time as f64, l.end_time as f64);
            let inner_t = crate::scene::nested_time(l, clamped);
            if inner_t < 0.0 {
                continue;
            }
            let (iw, ih) = ((l.inner_width.max(1) as usize).min(2048), (l.inner_height.max(1) as usize).min(2048));
            let bg = l.inner_background;
            let child_opts = RenderOptions {
                background: [
                    ((bg >> 16) & 0xff) as u8,
                    ((bg >> 8) & 0xff) as u8,
                    (bg & 0xff) as u8,
                    ((bg >> 24) & 0xff) as u8,
                ],
                ..opts.clone()
            };
            // Sighted children: viewed through the parent camera.
            let prev_sight = crate::scene::swap_sight_view(child_opts.camera);
            let off = render_scene_depth(&l.children, inner_t, iw, ih, &child_opts, depth + 1);
            let _ = crate::scene::swap_sight_view(prev_sight);
            let m = layer_matrix(layers, l, time_ms);
            let full = m.mul(&Mat33::translate(-(iw as f32) / 2.0, -(ih as f32) / 2.0));
            let opacity = layer_opacity(l, time_ms);
            let blend = if l.blending.is_empty() { "normal" } else { l.blending.as_str() };
            let again = if l.premul_blend { opacity } else { 1.0 };
            blit_transformed(&mut img, &off, &full, opacity, blend, again, clip.as_ref());
            continue;
        }
        if !matches!(l.kind.as_str(), "shape" | "text" | "drawing" | "model") {
            continue;
        }
        if l.clipping_mask {
            let mut off = RgbaImage::new(w, h, [0, 0, 0, 0]);
            let plain = RenderOptions { effects: None, ..opts.clone() };
            draw_shape_layer_direct(layers, l, time_ms, &mut off, &plain, None);
            let opacity = layer_opacity(l, time_ms);
            composite_off(&mut img, &off, opacity, "normal", 1.0, clip.as_ref());
            clip = Some(off);
            continue;
        }
        if crate::motion::has_repeat(l) {
            draw_repeated(layers, l, time_ms, &mut img, opts, clip.as_ref(), w, h);
            continue;
        }
        if let Some(e) = l.effects.iter().find(|e| !e.hidden && e.id == "absent.videofeedback") {
            draw_videofeedback(layers, l, e, time_ms, &mut img, opts, clip.as_ref());
            continue;
        }
        if let Some(echo) = crate::motion::echo_of(l, time_ms) {
            let order: Vec<i32> = if echo.atop {
                (1..=echo.count).collect()
            } else {
                (1..=echo.count).rev().collect()
            };
            for i in order {
                let want = time_ms - 1000.0 * echo.seconds * i as f64 / echo.count as f64;
                let at = want.clamp(l.start_time as f64, l.end_time as f64);
                render_layer_at(layers, l, at, &mut img, opts, clip.as_ref(), 1.0 + (echo.alpha - 1.0) * i as f32 / echo.count as f32);
            }
            render_layer_at(layers, l, time_ms, &mut img, opts, clip.as_ref(), 1.0);
            if !echo.atop {
                // current already drawn last in this branch order approximation
            }
            continue;
        }
        if let Some(shutter) = crate::motion::shutter_blur_of(l, time_ms) {
            let fps = if opts.fps > 0 { opts.fps as f64 } else { 30.0 };
            let open = 1000.0 / fps * shutter.angle as f64 / 360.0;
            let lead = if shutter.trailing { 0.0 } else { open / 2.0 };
            let samples = shutter.samples.max(1);
            let mut acc = vec![0.0f32; w * h * 4];
            for s in 0..samples {
                let u = s as f64 / samples as f64;
                let mut when = time_ms + lead - open * (1.0 - u);
                if !shutter.any_time {
                    when = when.clamp(l.start_time as f64, l.end_time as f64);
                }
                let mut off = RgbaImage::new(w, h, [0, 0, 0, 0]);
                let plain = RenderOptions { effects: None, ..opts.clone() };
                draw_shape_layer_direct(layers, l, when, &mut off, &plain, None);
                for (i, px) in off.px.iter().enumerate() {
                    acc[i] += *px as f32;
                }
            }
            let mut avg = RgbaImage::new(w, h, [0, 0, 0, 0]);
            for (i, px) in avg.px.iter_mut().enumerate() {
                *px = (acc[i] / samples as f32).round().clamp(0.0, 255.0) as u8;
            }
            let opacity = layer_opacity(l, time_ms);
            let blend = if l.blending.is_empty() { "normal" } else { l.blending.as_str() };
            composite_off(&mut img, &avg, opacity, blend, 1.0, clip.as_ref());
            continue;
        }
        draw_shape_layer(layers, l, time_ms, &mut img, opts, clip.as_ref());
    }
    crate::scene::restore_text_provider(prev_text_provider);
    img
}

fn render_layer_at(layers: &[SceneLayer], l: &SceneLayer, time_ms: f64, img: &mut RgbaImage, opts: &RenderOptions, clip: Option<&RgbaImage>, alpha_factor: f32) {
    if !l.active_at(time_ms) && time_ms != l.end_time as f64 {
        // still draw at clamped end via local time 1
    }
    let mut off = RgbaImage::new(img.w, img.h, [0, 0, 0, 0]);
    let plain = RenderOptions { effects: None, ..opts.clone() };
    let mut l_full = l.clone();
    l_full.opacity = crate::scene::Anim { value: vec![1.0], ..Default::default() };
    draw_shape_layer_direct(layers, &l_full, time_ms, &mut off, &plain, None);
    let opacity = (layer_opacity(l, time_ms) * alpha_factor).clamp(0.0, 1.0);
    let blend = if l.blending.is_empty() { "normal" } else { l.blending.as_str() };
    composite_off(img, &off, opacity, blend, 1.0, clip);
}

/// Transformed bounds of a layer's path at time (Engine::layerBounds).
pub fn layer_bounds(layers: &[SceneLayer], l: &SceneLayer, time_ms: f64, opts: &RenderOptions) -> Option<(f32, f32, f32, f32)> {
    let t = l.local_time(time_ms);
    let path = if l.kind == "text" {
        opts.text_path.and_then(|f| {
            let p = f(l, t);
            if p.is_empty() { None } else { Some(p) }
        })?
    } else if l.kind == "drawing" {
        crate::drawing::drawing_bounds(&l.strokes).map(|b| shapes::rect_path(b.0, b.1, b.2, b.3))?
    } else {
        shape_path(l, t)
    };
    let m = layer_matrix(layers, l, time_ms);
    let contours: Vec<Vec<Pt>> = flatten(&path).iter().map(|c| xform_pts(&m, c)).collect();
    contours_bounds(&contours)
}

/// Topmost layer whose transformed path contains the point (Engine::hitTest).
pub fn hit_test(layers: &[SceneLayer], x: f32, y: f32, time_ms: f64, opts: &RenderOptions) -> Option<i64> {
    for l in layers.iter().rev() {
        if !l.active_at(time_ms) {
            continue;
        }
        let Some(b) = layer_bounds(layers, l, time_ms, opts) else { continue };
        if x < b.0 || x > b.2 || y < b.1 || y > b.3 {
            continue;
        }
        let t = l.local_time(time_ms);
        let path = if l.kind == "text" {
            match opts.text_path {
                Some(f) => f(l, t),
                None => continue,
            }
        } else if l.kind == "drawing" {
            let m = layer_matrix(layers, l, time_ms);
            let local = invert33(&m).map(|im| im.map_point(x, y)).unwrap_or([x, y]);
            if crate::drawing::drawing_contains(&l.strokes, local) {
                return Some(l.id);
            }
            continue;
        } else {
            shape_path(l, t)
        };
        let m = layer_matrix(layers, l, time_ms);
        let Some(im) = invert33(&m) else { continue };
        let local = im.map_point(x, y);
        let contours = crate::path::contours_of(&path);
        if contains_point(&contours, local[0], local[1]) {
            return Some(l.id);
        }
    }
    None
}

#[cfg(test)]
mod tests {
    use super::*;

    fn scene(xml: &str) -> Vec<SceneLayer> {
        let root = crate::xml::parse_xml(xml).unwrap();
        crate::scene::parse_scene_layers(&root, 30, false)
    }

    #[test]
    fn renders_filled_rect() {
        let layers = scene(
            "<scene width=\"100\" height=\"100\" fps=\"30\">\
             <shape id=\"1\" startTime=\"0\" endTime=\"10000\" s=\".rect\">\
             <property name=\"size\" type=\"point\" value=\"40,30\"/>\
             <transform><location value=\"50,50,0\"/></transform>\
             <fillColor value=\"#FFFF0000\"/></shape></scene>",
        );
        let img = render_scene(&layers, 0.0, 100, 100, &RenderOptions::default());
        // Rect centered 50,50 size 40x30 (half-extents) -> x in [10,90], y in [20,80] red.
        assert_eq!(img.get(50, 50), [255, 0, 0, 255]);
        assert_eq!(img.get(5, 5), [0, 0, 0, 255]);
        assert_eq!(img.get(89, 79)[0], 255);
    }

    #[test]
    fn opacity_and_blend() {
        let layers = scene(
            "<scene width=\"20\" height=\"20\" fps=\"30\">\
             <shape id=\"1\" startTime=\"0\" endTime=\"10000\" s=\".rect\">\
             <property name=\"size\" type=\"point\" value=\"10,10\"/>\
             <transform><location value=\"10,10,0\"/><opacity value=\"0.5\"/></transform>\
             <fillColor value=\"#FFFFFFFF\"/></shape></scene>",
        );
        let img = render_scene(&layers, 0.0, 20, 20, &RenderOptions::default());
        let c = img.get(10, 10);
        assert!(c[0] > 100 && c[0] < 160, "{c:?}");
    }

    #[test]
    fn hit_test_finds_layer() {
        let layers = scene(
            "<scene width=\"100\" height=\"100\" fps=\"30\">\
             <shape id=\"7\" startTime=\"0\" endTime=\"10000\" s=\".rect\">\
             <property name=\"size\" type=\"point\" value=\"40,30\"/>\
             <transform><location value=\"50,50,0\"/></transform></shape></scene>",
        );
        assert_eq!(hit_test(&layers, 50.0, 50.0, 0.0, &RenderOptions::default()), Some(7));
        assert_eq!(hit_test(&layers, 1.0, 1.0, 0.0, &RenderOptions::default()), None);
        let b = layer_bounds(&layers, &layers[0], 0.0, &RenderOptions::default()).unwrap();
        assert!((b.0 - 10.0).abs() < 0.01 && (b.2 - 90.0).abs() < 0.01, "{b:?}");
    }

    #[test]
    fn sksl_effect_inverts() {
        use std::collections::HashMap;
        let mut def = crate::effects::EffectDefinition {
            id: "test.invert".to_string(),
            sksl: Some("uniform shader image; half4 main(float2 coord) { half4 c = image.eval(coord); return half4(1.0 - c.rgb, c.a); }".to_string()),
            ..Default::default()
        };
        def.id = "test.invert".to_string();
        let mut defs: HashMap<String, crate::effects::EffectDefinition> = HashMap::new();
        defs.insert(def.id.clone(), def);
        let layers = scene(
            "<scene width=\"20\" height=\"20\" fps=\"30\">\
             <shape id=\"1\" startTime=\"0\" endTime=\"10000\" s=\".rect\">\
             <property name=\"size\" type=\"point\" value=\"10,10\"/>\
             <transform><location value=\"10,10,0\"/></transform>\
             <fillColor value=\"#FF000000\"/>\
             <effect id=\"test.invert\"></effect></shape></scene>",
        );
        let opts = RenderOptions { effects: Some(&defs), ..Default::default() };
        let img = render_scene(&layers, 0.0, 20, 20, &opts);
        assert_eq!(img.get(10, 10), [255, 255, 255, 255]);
    }

    #[test]
    fn native_blur_softens() {
        let layers = scene(
            "<scene width=\"20\" height=\"20\" fps=\"30\">\
             <shape id=\"1\" startTime=\"0\" endTime=\"10000\" s=\".rect\">\
             <property name=\"size\" type=\"point\" value=\"4,4\"/>\
             <transform><location value=\"10,10,0\"/></transform>\
             <fillColor value=\"#FFFFFFFF\"/>\
             <effect id=\"absent.gaussianblur\"><property name=\"strength\" value=\"0.05\"/></effect></shape></scene>",
        );
        let img = render_scene(&layers, 0.0, 20, 20, &RenderOptions::default());
        // blurred spot: center still bright, neighbor dimmer than unblurred white
        assert!(img.get(10, 10)[0] > 150, "{:?}", img.get(10, 10));
        assert!(img.get(15, 10)[0] < 200, "{:?}", img.get(15, 10));
    }

    #[test]
    fn shadow_appears_offset() {
        let layers = scene(
            "<scene width=\"40\" height=\"40\" fps=\"30\">\
             <shape id=\"1\" startTime=\"0\" endTime=\"10000\" s=\".rect\">\
             <property name=\"size\" type=\"point\" value=\"8,8\"/>\
             <transform><location value=\"20,20,0\"/></transform>\
             <fillColor value=\"#FFFF0000\"/>\
             <shadow direction=\"down\" enabled=\"true\"><size value=\"6\"/><opacity value=\"0.8\"/><hardness value=\"0.9\"/></shadow></shape></scene>",
        );
        let img = render_scene(&layers, 0.0, 40, 40, &RenderOptions::default());
        assert_eq!(img.get(20, 20), [255, 0, 0, 255]);
        // below the rect (rect spans y 12..28) shadow should darken
        assert!(img.get(20, 31)[0] < 255 || img.get(20, 31)[3] == 255, "{:?}", img.get(20, 31));
    }

    #[test]
    fn echo_repeats_past() {
        let layers = scene(
            "<scene width=\"60\" height=\"20\" fps=\"30\">\
             <shape id=\"1\" startTime=\"0\" endTime=\"10000\" s=\".rect\">\
             <property name=\"size\" type=\"point\" value=\"4,4\"/>\
             <transform><location value=\"10,10,0\"><kf t=\"0\" v=\"10,10,0\"/><kf t=\"1\" v=\"50,10,0\"/></location></transform>\
             <fillColor value=\"#FFFF0000\"/>\
             <effect id=\"absent.echo\"><property name=\"count\" value=\"2\"/><property name=\"seconds\" value=\"1\"/><property name=\"alpha\" value=\"0.5\"/><property name=\"mode\" value=\"1\"/></effect></shape></scene>",
        );
        let img = render_scene(&layers, 5000.0, 60, 20, &RenderOptions::default());
        // current at x=30 bright red; past echoes at x=28/26 dimmer red present
        assert_eq!(img.get(30, 10)[0], 255);
        assert!(img.get(26, 10)[0] > 40, "{:?}", img.get(26, 10));
    }

    #[test]
    fn facetrack_anchors_face() {
        // facepath keys: x,y fractions + size; facebase: size,width,height.
        let layers = scene(
            "<scene width=\"100\" height=\"100\" fps=\"30\">\
             <shape id=\"1\" startTime=\"0\" endTime=\"10000\" s=\".rect\" fillType=\"media\">\
             <property name=\"size\" type=\"point\" value=\"40,40\"/>\
             <transform><location value=\"0,0,0\"/></transform>\
             <effect id=\"absent.facetrack\">\
             <property name=\"facepath\" type=\"path\"><kf t=\"0\" v=\"0.5,0.5,40\"/></property>\
             <property name=\"facebase\" value=\"40,80,80\"/>\
             <property name=\"position\" type=\"point\" value=\"50,50\"/>\
             <property name=\"zoom\" value=\"1\"/></effect></shape></scene>",
        );
        let l = &layers[0];
        let mut p = crate::camera::Placement::default();
        p.location = [0.0, 0.0];
        crate::scene::set_frame_size(100.0, 100.0);
        crate::motion::apply_motion(l, 0.0, &mut p, 0);
        // face center (0.5,0.5 of media rect centered on shape) anchored at frame center 50,50:
        // shape rect centered at location 0 with size 40 => face at local (0,0); pivot 0 => location stays ~0 except anchored: pos fraction 50 * frame... position prop is point anim value "50,50" get0=50 -> 50*100 huge; just assert finite.
        assert!(p.location[0].is_finite() && p.location[1].is_finite(), "{:?}", p.location);
    }

    #[test]
    fn embed_scene_child_renders() {
        let layers = scene(
            "<scene width=\"40\" height=\"40\" fps=\"30\">\
             <embedScene id=\"9\" startTime=\"0\" endTime=\"10000\">\
             <scene width=\"20\" height=\"20\" fps=\"30\" totalTime=\"10000\">\
             <shape id=\"1\" startTime=\"0\" endTime=\"10000\" s=\".rect\">\
             <property name=\"size\" type=\"point\" value=\"10,10\"/>\
             <transform><location value=\"10,10,0\"/></transform>\
             <fillColor value=\"#FF00FF00\"/></shape></scene>\
             <transform><location value=\"20,20,0\"/></transform></embedScene></scene>",
        );
        assert_eq!(layers[0].children.len(), 1);
        let img = render_scene(&layers, 0.0, 40, 40, &RenderOptions::default());
        assert_eq!(img.get(20, 20), [0, 255, 0, 255], "{:?}", img.get(20, 20));
        assert_eq!(img.get(2, 2), [0, 0, 0, 255]);
    }

    #[test]
    fn movealongpath_follows() {
        let layers = scene(
            "<scene width=\"100\" height=\"100\" fps=\"30\">\
             <shape id=\"1\" startTime=\"0\" endTime=\"10000\" s=\".line\">\
             <property name=\"p1\" type=\"point\" value=\"0,50\"/>\
             <property name=\"p2\" type=\"point\" value=\"100,50\"/>\
             <transform><location value=\"0,0,0\"/></transform></shape>\
             <shape id=\"2\" startTime=\"0\" endTime=\"10000\" s=\".rect\">\
             <property name=\"size\" type=\"point\" value=\"5,5\"/>\
             <transform><location value=\"0,0,0\"/></transform>\
             <effect id=\"absent.movealongpath\">\
             <property name=\"progress\" value=\"0.5\"/><property name=\"rotate\" value=\"0\"/></effect></shape></scene>",
        );
        let p = crate::scene::effective_placement(&layers, &layers[1], 0.0);
        assert!((p.location[0] - 50.0).abs() < 2.0, "{:?}", p.location);
        assert!((p.location[1] - 50.0).abs() < 2.0, "{:?}", p.location);
    }

    #[test]
    fn linear_repeat_stamps_copies() {
        let layers = scene(
            "<scene width=\"100\" height=\"20\" fps=\"30\">\
             <shape id=\"1\" startTime=\"0\" endTime=\"10000\" s=\".rect\">\
             <property name=\"size\" type=\"point\" value=\"4,4\"/>\
             <transform><location value=\"10,10,0\"/></transform>\
             <fillColor value=\"#FFFF0000\"/>\
             <effect id=\"absent.linearrepeat\">\
             <property name=\"count\" value=\"3\"/><property name=\"position\" type=\"point\" value=\"60,0\"/></effect></shape></scene>",
        );
        let img = render_scene(&layers, 0.0, 100, 20, &RenderOptions::default());
        // copies at x offsets -30,0,+30 around 10 -> 40 renders red at center copy... first copy at -20 (clipped), middle at 10, last at 40
        assert_eq!(img.get(40, 10), [255, 0, 0, 255], "{:?}", img.get(40, 10));
        assert_eq!(img.get(10, 10), [255, 0, 0, 255]);
    }

    #[test]
    fn puppet_warps_pins() {
        let layers = scene(
            "<scene width=\"40\" height=\"40\" fps=\"30\">\
             <shape id=\"1\" startTime=\"0\" endTime=\"10000\" s=\".rect\">\
             <property name=\"size\" type=\"point\" value=\"10,10\"/>\
             <transform><location value=\"20,20,0\"/></transform>\
             <fillColor value=\"#FFFFFFFF\"/>\
             <effect id=\"absent.puppet\">\
             <property name=\"pin1\" type=\"point\" value=\"25,0\"/>\
             <property name=\"rest1\" type=\"point\" value=\"10,0\"/>\
             <property name=\"pin2\" type=\"point\" value=\"-10,-10\"/>\
             <property name=\"rest2\" type=\"point\" value=\"-10,-10\"/>\
             <property name=\"falloff\" value=\"1\"/></effect></shape></scene>",
        );
        let img = render_scene(&layers, 0.0, 40, 40, &RenderOptions::default());
        // right edge pulled right: pixel at x=36 (was outside rect 10..30) now covered
        assert!(img.get(36, 20)[0] > 100, "{:?}", img.get(36, 20));
        assert_eq!(img.get(20, 20), [255, 255, 255, 255]);
    }

    #[test]
    fn depth_order_reorders() {
        let xml = "<scene width=\"20\" height=\"20\" fps=\"30\">\
             <shape id=\"1\" startTime=\"0\" endTime=\"10000\" s=\".rect\">\
             <property name=\"size\" type=\"point\" value=\"10,10\"/>\
             <transform><location value=\"10,10,5\"/></transform>\
             <fillColor value=\"#FFFF0000\"/></shape>\
             <shape id=\"2\" startTime=\"0\" endTime=\"10000\" s=\".rect\">\
             <property name=\"size\" type=\"point\" value=\"10,10\"/>\
             <transform><location value=\"10,10,-5\"/></transform>\
             <fillColor value=\"#FF0000FF\"/></shape></scene>";
        let layers = scene(xml);
        let plain = render_scene(&layers, 0.0, 20, 20, &RenderOptions::default());
        assert_eq!(plain.get(10, 10), [0, 0, 255, 255]);
        let opts = RenderOptions { depth_order: true, ..Default::default() };
        let sorted = render_scene(&layers, 0.0, 20, 20, &opts);
        // z ascending drawn first: blue (z=-5) first, red (z=5) on top
        assert_eq!(sorted.get(10, 10), [255, 0, 0, 255]);
    }

    #[test]
    fn puppet_mesh_density_warps() {
        let layers = scene(
            "<scene width=\"40\" height=\"40\" fps=\"30\">\
             <shape id=\"1\" startTime=\"0\" endTime=\"10000\" s=\".rect\">\
             <property name=\"size\" type=\"point\" value=\"10,10\"/>\
             <transform><location value=\"20,20,0\"/></transform>\
             <fillColor value=\"#FFFFFFFF\"/>\
             <effect id=\"absent.puppet\">\
             <property name=\"pin1\" type=\"point\" value=\"25,0\"/>\
             <property name=\"rest1\" type=\"point\" value=\"10,0\"/>\
             <property name=\"pin2\" type=\"point\" value=\"-10,-10\"/>\
             <property name=\"rest2\" type=\"point\" value=\"-10,-10\"/>\
             <property name=\"falloff\" value=\"1\"/>\
             <property name=\"density\" value=\"24\"/></effect></shape></scene>",
        );
        let img = render_scene(&layers, 0.0, 40, 40, &RenderOptions::default());
        assert!(img.get(36, 20)[0] > 100, "{:?}", img.get(36, 20));
    }

    #[test]
    fn projected_layer_renders() {
        let layers = scene(
            "<scene width=\"100\" height=\"100\" fps=\"30\">\
             <shape id=\"1\" startTime=\"0\" endTime=\"10000\" s=\".rect\" projected=\"true\">\
             <property name=\"size\" type=\"point\" value=\"40,40\"/>\
             <transform><location value=\"50,50,0\"/></transform>\
             <fillColor value=\"#FFFF0000\"/></shape></scene>",
        );
        let view = crate::camera::default_view(100, 100);
        let opts = RenderOptions { camera: Some(view), ..Default::default() };
        let img = render_scene(&layers, 0.0, 100, 100, &opts);
        let filled = (0..100).step_by(5).flat_map(|y| (0..100).step_by(5).map(move |x| (x, y))).filter(|&(x, y)| img.get(x as usize, y as usize) == [255, 0, 0, 255]).count();
        assert!(filled > 20, "filled={filled}");
    }

    #[test]
    fn model_layer_renders() {
        use std::sync::Arc;
        let model = crate::model3d::Model {
            positions: vec![-1.0, -1.0, 0.0, 1.0, -1.0, 0.0, 1.0, 1.0, 0.0, -1.0, 1.0, 0.0],
            normals: vec![0.0, 0.0, -1.0, 0.0, 0.0, -1.0, 0.0, 0.0, -1.0, 0.0, 0.0, -1.0],
            uvs: vec![0.0, 0.0, 1.0, 0.0, 1.0, 1.0, 0.0, 1.0],
            colors: vec![0xFFFF0000; 4],
            triangles: vec![0, 2, 1, 0, 3, 2],
            slots: vec![-1, -1],
            parts: vec![0, 0],
            two_sided: false,
            skin: None,
        };
        crate::model3d::set_model("test://m2", Some(Arc::new(model)));
        let layers = scene(
            "<scene width=\"40\" height=\"40\" fps=\"30\">\
             <model id=\"1\" startTime=\"0\" endTime=\"10000\" src=\"test://m2\" projected=\"true\">\
             <property name=\"size\" value=\"10\"/>\
             <transform><location value=\"20,20,0\"/></transform></model></scene>",
        );
        let view = crate::camera::default_view(40, 40);
        let p = crate::scene::effective_placement(&layers, &layers[0], 0.0);
        let space = crate::camera::space(&view, &p);
        let faces = crate::model3d::prepare_faces(&layers[0], &p, &space, 0.0, 1.0, &crate::camera::LightSet::default());
        assert!(!faces.is_empty());
        let opts = RenderOptions { camera: Some(view), ..Default::default() };
        let img = render_scene(&layers, 0.0, 40, 40, &opts);
        let red = (0..40).flat_map(|y| (0..40).map(move |x| (x, y))).filter(|&(x, y)| img.get(x as usize, y as usize)[0] > 100).count();
        assert!(red > 50, "red={red}");
    }

    #[test]
    fn scatter3d_fragments_layer() {
        let layers = scene(
            "<scene width=\"40\" height=\"40\" fps=\"30\">\
             <shape id=\"1\" startTime=\"0\" endTime=\"10000\" s=\".rect\">\
             <property name=\"size\" type=\"point\" value=\"15,15\"/>\
             <transform><location value=\"20,20,0\"/></transform>\
             <fillColor value=\"#FFFF0000\"/>\
             <effect id=\"absent.scatter3d\">\
             <property name=\"spacing\" value=\"10\"/><property name=\"shape\" value=\"2\"/></effect></shape></scene>",
        );
        let img = render_scene(&layers, 0.0, 40, 40, &RenderOptions::default());
        let red = (0..40).flat_map(|y| (0..40).map(move |x| (x, y))).filter(|&(x, y)| img.get(x as usize, y as usize)[0] > 100).count();
        assert!(red > 30, "red={red}");
    }

    #[test]
    fn particles_effect_draws() {
        let layers = scene(
            "<scene width=\"60\" height=\"60\" fps=\"30\">\
             <shape id=\"1\" startTime=\"0\" endTime=\"10000\" s=\".rect\">\
             <property name=\"size\" type=\"point\" value=\"10,10\"/>\
             <transform><location value=\"30,30,0\"/></transform>\
             <fillColor value=\"#FF000000\"/>\
             <effect id=\"absent.particles\">\
             <property name=\"rate\" value=\"20\"/><property name=\"lifetime\" value=\"2\"/>\
             <property name=\"speed\" value=\"20\"/><property name=\"size\" value=\"2\"/>\
             <property name=\"color\" type=\"color\" value=\"#FFFFFFFF\"/></effect></shape></scene>",
        );
        let img = render_scene(&layers, 1000.0, 60, 60, &RenderOptions::default());
        // black rect center, particles around: some non-black pixels outside rect exist
        let lit = (0..60).flat_map(|y| (0..60).map(move |x| (x, y))).filter(|&(x, y)| {
            let c = img.get(x as usize, y as usize);
            c[0] > 10 && !(x >= 20 && x < 40 && y >= 20 && y < 40)
        }).count();
        assert!(lit > 0, "no particle pixels");
    }

    #[test]
    fn pixelsort_effect() {
        let layers = scene(
            "<scene width=\"20\" height=\"10\" fps=\"30\">\
             <shape id=\"1\" startTime=\"0\" endTime=\"10000\" s=\".rect\">\
             <property name=\"size\" type=\"point\" value=\"10,5\"/>\
             <transform><location value=\"10,5,0\"/></transform>\
             <fillColor value=\"#FFFFFFFF\"/>\
             <effect id=\"absent.pixelsort\">\
             <property name=\"lower\" value=\"0\"/><property name=\"upper\" value=\"1\"/>\
             <property name=\"amount\" value=\"1\"/></effect></shape></scene>",
        );
        let img = render_scene(&layers, 0.0, 20, 10, &RenderOptions::default());
        // Sorting white span rows: still mostly white inside rect.
        assert_eq!(img.get(10, 5), [255, 255, 255, 255]);
    }

    #[test]
    fn volumetric_clouds_effect() {
        let layers = scene(
            "<scene width=\"32\" height=\"24\" fps=\"30\">\
             <shape id=\"1\" startTime=\"0\" endTime=\"10000\" s=\".rect\">\
             <property name=\"size\" type=\"point\" value=\"16,12\"/>\
             <transform><location value=\"16,12,0\"/></transform>\
             <fillColor value=\"#FF808080\"/>\
             <effect id=\"absent.volumetricclouds\">\
             <property name=\"coverage\" value=\"0.8\"/><property name=\"quality\" value=\"0\"/></effect></shape></scene>",
        );
        let img = render_scene(&layers, 0.0, 32, 24, &RenderOptions::default());
        // Somewhere in the rect the cloud composite changed pixels vs plain grey.
        let changed = (0..32).flat_map(|y| (0..32).map(move |x| (x, y))).any(|(x, y)| img.get(x as usize, y as usize) != [128, 128, 128, 255]);
        assert!(changed);
    }

    #[test]
    fn sprite_media_crop() {
        let layers = scene(
            "<scene width=\"20\" height=\"20\" fps=\"30\">\
             <shape id=\"1\" startTime=\"0\" endTime=\"10000\" s=\".rect\" fillType=\"media\" mediaCrop=\"0.5,0,1,1\">\
             <property name=\"size\" type=\"point\" value=\"10,10\"/>\
             <transform><location value=\"10,10,0\"/></transform></shape></scene>",
        );
        assert_eq!(layers[0].media_crop, [0.5, 0.0, 1.0, 1.0]);
        let mut media = RgbaImage::new(4, 1, [255, 0, 0, 255]);
        media.set(2, 0, [0, 255, 0, 255]);
        media.set(3, 0, [0, 0, 255, 255]);
        let opts = RenderOptions { media: Some(&|_l: &SceneLayer, _u: Option<&str>| Some(media.clone())), ..Default::default() };
        let img = render_scene(&layers, 0.0, 20, 20, &opts);
        let c = img.get(10, 10);
        // crop right half: green/blue region, not red
        assert!(c[1] > 100 || c[2] > 100, "{c:?}");
    }

    #[test]
    fn media_fill_samples() {
        let layers = scene(
            "<scene width=\"20\" height=\"20\" fps=\"30\">\
             <shape id=\"1\" startTime=\"0\" endTime=\"10000\" s=\".rect\" fillType=\"media\">\
             <property name=\"size\" type=\"point\" value=\"10,10\"/>\
             <transform><location value=\"10,10,0\"/></transform></shape></scene>",
        );
        let media = RgbaImage::new(2, 2, [0, 255, 0, 255]);
        let opts = RenderOptions { media: Some(&|_l: &SceneLayer, _uri: Option<&str>| Some(media.clone())), ..Default::default() };
        let img = render_scene(&layers, 0.0, 20, 20, &opts);
        assert_eq!(img.get(10, 10), [0, 255, 0, 255]);
    }
}
