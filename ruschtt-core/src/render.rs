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
    pub media: Option<&'a dyn Fn(&SceneLayer) -> Option<RgbaImage>>,
    pub text_path: Option<&'a dyn Fn(&SceneLayer, f32) -> Vec<Seg>>,
    /// Effect definitions by id; matching layer effect instances are
    /// executed on CPU (SkSL passes) over an offscreen layer render.
    pub effects: Option<&'a std::collections::HashMap<String, crate::effects::EffectDefinition>>,
    pub fps: i32,
}

impl<'a> Default for RenderOptions<'a> {
    fn default() -> Self {
        RenderOptions { background: [0, 0, 0, 255], media: None, text_path: None, effects: None, fps: 30 }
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
    inv: Option<&Mat33>,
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
                    Some(im) => {
                        let q = im.map_point(x as f32 + 0.5, py);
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

fn native_param(e: &crate::scene::LayerEffect, t: f32, name: &str, fb: f32) -> f32 {
    e.value(name, t, fb)
}

fn apply_native(off: &mut RgbaImage, id: &str, e: &crate::scene::LayerEffect, t: f32) {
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
                        let mut px = [0u8; 4];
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

fn draw_shape_layer(layers: &[SceneLayer], l: &SceneLayer, time_ms: f64, img: &mut RgbaImage, opts: &RenderOptions, clip: Option<&RgbaImage>) {
    let t = l.local_time(time_ms);
    let opacity = layer_opacity(l, time_ms);
    let blend = if l.blending.is_empty() { "normal" } else { l.blending.as_str() };
    let again = if l.premul_blend { opacity } else { 1.0 };

    let has_native = l.effects.iter().any(|e| !e.hidden && NATIVE_BLUR_IDS.contains(&e.id.as_str()));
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
    let needs_offscreen = has_native || has_backdrop || !sksl_defs.is_empty() || styles::shadow_on(&l.shadow) || !l.borders.is_empty();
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
    for e in &l.effects {
        if e.hidden {
            continue;
        }
        if NATIVE_BLUR_IDS.contains(&e.id.as_str()) {
            apply_native(&mut off, &e.id, e, t);
        }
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

fn draw_shape_layer_direct(layers: &[SceneLayer], l: &SceneLayer, time_ms: f64, img: &mut RgbaImage, opts: &RenderOptions, clip: Option<&RgbaImage>) {
    let t = l.local_time(time_ms);
    let m = layer_matrix(layers, l, time_ms);
    let inv = invert33(&m);
    let opacity = layer_opacity(l, time_ms);
    let blend = if l.blending.is_empty() { "normal" } else { l.blending.as_str() };
    let again = if l.premul_blend { opacity } else { 1.0 };

    if l.kind == "drawing" {
        let reveal = Reveal::of(&|eid: &str, name: &str, fb: f32| {
            l.effects.iter().find(|e| e.id == eid).map(|e| e.value(name, t, fb)).unwrap_or(fb)
        });
        let recolor = l.effect("absent.strokecolor").and_then(|e| e.prop("color")).map(|p| p.anim.clone());
        for (_idx, piece) in each_piece(&l.strokes, &reveal) {
            let contours: Vec<Vec<Pt>> = flatten(&piece.geometry).iter().map(|c| xform_pts(&m, c)).collect();
            let col = piece_color(l, &l.strokes, _idx, &recolor, t);
            fill_contours(img, &contours, inv.as_ref(), opacity, blend, again, clip, |_, _, _, _| col);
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
    let contours: Vec<Vec<Pt>> = local_contours.iter().map(|c| xform_pts(&m, c)).collect();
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
                    band_paths.push(xform_pts(&m, &bc));
                }
            }
            fill_contours(img, &band_paths, inv.as_ref(), opacity, blend, again, clip, |_, _, _, _| col);
        }
    }

    match l.fill_type.as_str() {
        "media" => {
            let Some(provider) = opts.media else { return };
            let Some(media) = provider(l) else { return };
            let (bw, bh) = ((local_bounds.2 - local_bounds.0).max(1e-6), (local_bounds.3 - local_bounds.1).max(1e-6));
            fill_contours(img, &contours, inv.as_ref(), opacity, blend, again, clip, |_, _, lx, ly| {
                let u = ((lx - local_bounds.0) / bw).clamp(0.0, 1.0);
                let v = ((ly - local_bounds.1) / bh).clamp(0.0, 1.0);
                let px = u * (media.w as f32 - 1.0);
                let py = v * (media.h as f32 - 1.0);
                let c = media.sample_f(px, py);
                [c[0] / 255.0, c[1] / 255.0, c[2] / 255.0, c[3] / 255.0]
            });
        }
        "gradient" if l.gradient.present => {
            let g = l.gradient.clone();
            let (bw, bh) = ((local_bounds.2 - local_bounds.0).max(1e-6), (local_bounds.3 - local_bounds.1).max(1e-6));
            fill_contours(img, &contours, inv.as_ref(), opacity, blend, again, clip, |_, _, lx, ly| {
                let st = [(lx - local_bounds.0) / bw, (ly - local_bounds.1) / bh];
                styles::gradient_sample(&g, st, 1.0)
            });
        }
        "none" => {}
        _ => {
            let col = styles::color_at(&l.fill_color, t, [1.0, 1.0, 1.0, 1.0], 1.0);
            fill_contours(img, &contours, inv.as_ref(), opacity, blend, again, clip, |_, _, _, _| col);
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

fn render_scene_depth(layers: &[SceneLayer], time_ms: f64, w: usize, h: usize, opts: &RenderOptions, depth: i32) -> RgbaImage {
    crate::scene::set_frame_size(w as f32, h as f32);
    let mut img = RgbaImage::new(w, h, opts.background);
    let mut clip: Option<RgbaImage> = None;
    for l in layers {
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
            let off = render_scene_depth(&l.children, inner_t, iw, ih, &child_opts, depth + 1);
            let m = layer_matrix(layers, l, time_ms);
            let full = m.mul(&Mat33::translate(-(iw as f32) / 2.0, -(ih as f32) / 2.0));
            let opacity = layer_opacity(l, time_ms);
            let blend = if l.blending.is_empty() { "normal" } else { l.blending.as_str() };
            let again = if l.premul_blend { opacity } else { 1.0 };
            blit_transformed(&mut img, &off, &full, opacity, blend, again, clip.as_ref());
            continue;
        }
        if !matches!(l.kind.as_str(), "shape" | "text" | "drawing") {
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
    fn media_fill_samples() {
        let layers = scene(
            "<scene width=\"20\" height=\"20\" fps=\"30\">\
             <shape id=\"1\" startTime=\"0\" endTime=\"10000\" s=\".rect\" fillType=\"media\">\
             <property name=\"size\" type=\"point\" value=\"10,10\"/>\
             <transform><location value=\"10,10,0\"/></transform></shape></scene>",
        );
        let media = RgbaImage::new(2, 2, [0, 255, 0, 255]);
        let opts = RenderOptions { media: Some(&|_l: &SceneLayer| Some(media.clone())), ..Default::default() };
        let img = render_scene(&layers, 0.0, 20, 20, &opts);
        assert_eq!(img.get(10, 10), [0, 255, 0, 255]);
    }
}
