//! CPU image buffer + color conversion + frame synthesis.
//!
//! YUV->RGB uses the exact matrix from `gl_yuv.cpp` (colorStandard
//! 1=BT709, 6=BT2020, else BT601; colorRange 1=full, else limited).
//! Frame synthesis ports the `interpolation.cpp` shaders to CPU:
//! crossfade blend, 4-frame Catmull-Rom ("soft"), flow warp, and the
//! 16-tap motion blur; flow estimation is a CPU block-matching fallback
//! producing the same fwd/backward flow layout the GPU warp consumes.

#[derive(Clone, Debug, PartialEq)]
pub struct RgbaImage {
    pub w: usize,
    pub h: usize,
    pub px: Vec<u8>, // RGBA8 row-major
}

impl RgbaImage {
    pub fn new(w: usize, h: usize, fill: [u8; 4]) -> RgbaImage {
        let mut px = vec![0u8; w * h * 4];
        for i in 0..w * h {
            px[i * 4..i * 4 + 4].copy_from_slice(&fill);
        }
        RgbaImage { w, h, px }
    }
    pub fn get(&self, x: usize, y: usize) -> [u8; 4] {
        let i = (y * self.w + x) * 4;
        [self.px[i], self.px[i + 1], self.px[i + 2], self.px[i + 3]]
    }
    pub fn set(&mut self, x: usize, y: usize, c: [u8; 4]) {
        let i = (y * self.w + x) * 4;
        self.px[i..i + 4].copy_from_slice(&c);
    }
    pub fn sample_f(&self, x: f32, y: f32) -> [f32; 4] {
        sample_bilinear(&self.px, self.w, self.h, x, y)
    }
    pub fn crop(&self, x: i32, y: i32, w: usize, h: usize) -> RgbaImage {
        let mut out = RgbaImage::new(w, h, [0, 0, 0, 0]);
        for yy in 0..h {
            for xx in 0..w {
                let sx = x + xx as i32;
                let sy = y + yy as i32;
                if sx >= 0 && sy >= 0 && (sx as usize) < self.w && (sy as usize) < self.h {
                    out.set(xx, yy, self.get(sx as usize, sy as usize));
                }
            }
        }
        out
    }
    pub fn flip_h(&self) -> RgbaImage {
        let mut out = RgbaImage::new(self.w, self.h, [0; 4]);
        for y in 0..self.h {
            for x in 0..self.w {
                out.set(x, y, self.get(self.w - 1 - x, y));
            }
        }
        out
    }
    pub fn flip_v(&self) -> RgbaImage {
        let mut out = RgbaImage::new(self.w, self.h, [0; 4]);
        for y in 0..self.h {
            for x in 0..self.w {
                out.set(x, y, self.get(x, self.h - 1 - y));
            }
        }
        out
    }
    pub fn grayscale(&self) -> Vec<u8> {
        self.px
            .chunks(4)
            .map(|c| (0.2126 * c[0] as f32 + 0.7152 * c[1] as f32 + 0.0722 * c[2] as f32).round().clamp(0.0, 255.0) as u8)
            .collect()
    }
    pub fn resize_bilinear(&self, nw: usize, nh: usize) -> RgbaImage {
        let mut out = RgbaImage::new(nw, nh, [0; 4]);
        if nw == 0 || nh == 0 || self.w == 0 || self.h == 0 {
            return out;
        }
        for y in 0..nh {
            let sy = (y as f32 + 0.5) * self.h as f32 / nh as f32 - 0.5;
            for x in 0..nw {
                let sx = (x as f32 + 0.5) * self.w as f32 / nw as f32 - 0.5;
                let v = self.sample_f(sx, sy);
                out.set(x, y, [v[0].round().clamp(0.0, 255.0) as u8, v[1].round().clamp(0.0, 255.0) as u8, v[2].round().clamp(0.0, 255.0) as u8, v[3].round().clamp(0.0, 255.0) as u8]);
            }
        }
        out
    }
    /// Box downscale (area average); bilinear fallback when upscaling.
    pub fn resize_box(&self, nw: usize, nh: usize) -> RgbaImage {
        if nw == 0 || nh == 0 || self.w == 0 || self.h == 0 || nw > self.w || nh > self.h {
            return self.resize_bilinear(nw, nh);
        }
        let mut out = RgbaImage::new(nw, nh, [0; 4]);
        for y in 0..nh {
            let y0 = y * self.h / nh;
            let y1 = ((y + 1) * self.h / nh).max(y0 + 1);
            for x in 0..nw {
                let x0 = x * self.w / nw;
                let x1 = ((x + 1) * self.w / nw).max(x0 + 1);
                let (mut sr, mut sg, mut sb, mut sa) = (0u64, 0u64, 0u64, 0u64);
                let mut n = 0u64;
                for yy in y0..y1.min(self.h) {
                    for xx in x0..x1.min(self.w) {
                        let c = self.get(xx, yy);
                        sr += c[0] as u64;
                        sg += c[1] as u64;
                        sb += c[2] as u64;
                        sa += c[3] as u64;
                        n += 1;
                    }
                }
                let n = n.max(1);
                out.set(x, y, [(sr / n) as u8, (sg / n) as u8, (sb / n) as u8, (sa / n) as u8]);
            }
        }
        out
    }
    pub fn resize(&self, nw: usize, nh: usize) -> RgbaImage {
        if nw < self.w || nh < self.h {
            self.resize_box(nw, nh)
        } else {
            self.resize_bilinear(nw, nh)
        }
    }
    /// Separable box blur, radius in pixels (0 = identity).
    pub fn blur_box(&self, radius: usize) -> RgbaImage {
        if radius == 0 || self.w == 0 || self.h == 0 {
            return self.clone();
        }
        let tmp = blur_pass(&self.px, self.w, self.h, radius as i32, true);
        let out = blur_pass(&tmp, self.w, self.h, radius as i32, false);
        RgbaImage { w: self.w, h: self.h, px: out }
    }
    /// Rotate about the center by `degrees` (clockwise in screen coords,
    /// y-down), bilinear, transparent outside.
    pub fn rotate_deg(&self, degrees: f32) -> RgbaImage {
        let mut out = RgbaImage::new(self.w, self.h, [0, 0, 0, 0]);
        if degrees.rem_euclid(360.0) == 0.0 {
            return self.clone();
        }
        let rad = (-degrees).to_radians();
        let (c, s) = (rad.cos(), rad.sin());
        let (cx, cy) = ((self.w as f32 - 1.0) / 2.0, (self.h as f32 - 1.0) / 2.0);
        for y in 0..self.h {
            for x in 0..self.w {
                let (dx, dy) = (x as f32 - cx, y as f32 - cy);
                let sx = cx + dx * c - dy * s;
                let sy = cy + dx * s + dy * c;
                if sx < -0.5 || sy < -0.5 || sx > self.w as f32 - 0.5 || sy > self.h as f32 - 0.5 {
                    continue;
                }
                let v = self.sample_f(sx, sy);
                out.set(x, y, [
                    v[0].round().clamp(0.0, 255.0) as u8,
                    v[1].round().clamp(0.0, 255.0) as u8,
                    v[2].round().clamp(0.0, 255.0) as u8,
                    v[3].round().clamp(0.0, 255.0) as u8,
                ]);
            }
        }
        out
    }
    /// Horizontal-only gaussian blur (single-axis pass).
    pub fn blur_horizontal(&self, radius: f32) -> RgbaImage {
        if !(radius > 0.0) || self.w == 0 || self.h == 0 {
            return self.clone();
        }
        let r = radius.ceil() as usize;
        let mut kernel: Vec<f32> = (-(r as i32)..=(r as i32))
            .map(|i| (-((i as f32 * i as f32) / (2.0 * radius * radius))).exp())
            .collect();
        let sum: f32 = kernel.iter().sum();
        for k in kernel.iter_mut() {
            *k /= sum;
        }
        RgbaImage { w: self.w, h: self.h, px: blur_kernel_pass(&self.px, self.w, self.h, &kernel, true) }
    }
    /// Directional blur: rotate by -angle, horizontal gaussian, rotate back
    /// (mirrors BuiltInFilter's smear/motionBlur tail).
    pub fn directional_blur(&self, length: f32, angle_deg: f32) -> RgbaImage {
        if !(length > 0.0) {
            return self.clone();
        }
        let turned = self.rotate_deg(-angle_deg);
        let blurred = turned.blur_horizontal((length * 0.3).max(0.01));
        blurred.rotate_deg(angle_deg)
    }
    /// Separable max/min filter on the alpha plane (silhouette dilate/erode).
    pub fn dilate_alpha(&self, radius: i32) -> Vec<u8> {
        alpha_morph(&self.alpha_plane(), self.w, self.h, radius, true)
    }
    pub fn erode_alpha(&self, radius: i32) -> Vec<u8> {
        alpha_morph(&self.alpha_plane(), self.w, self.h, radius, false)
    }
    /// Alpha plane (w*h) of this image.
    pub fn alpha_plane(&self) -> Vec<u8> {
        self.px.chunks(4).map(|c| c[3]).collect()
    }
    pub fn silhouette(&self, color: [u8; 4], alpha_scale: f32) -> RgbaImage {
        let mut out = RgbaImage::new(self.w, self.h, [0, 0, 0, 0]);
        for y in 0..self.h {
            for x in 0..self.w {
                let a = self.get(x, y)[3];
                let na = ((a as f32) * alpha_scale).round().clamp(0.0, 255.0) as u8;
                out.set(x, y, [color[0], color[1], color[2], (color[3] as u32 * na as u32 / 255) as u8]);
            }
        }
        out
    }
    pub fn blur_gaussian(&self, radius: f32) -> RgbaImage {
        if !(radius > 0.0) || self.w == 0 || self.h == 0 {
            return self.clone();
        }
        let r = radius.ceil() as usize;
        let kernel: Vec<f32> = (-(r as i32)..=(r as i32))
            .map(|i| (-((i as f32 * i as f32) / (2.0 * radius * radius))).exp())
            .collect();
        let sum: f32 = kernel.iter().sum();
        let kernel: Vec<f32> = kernel.iter().map(|k| k / sum).collect();
        let tmp = blur_kernel_pass(&self.px, self.w, self.h, &kernel, true);
        let out = blur_kernel_pass(&tmp, self.w, self.h, &kernel, false);
        RgbaImage { w: self.w, h: self.h, px: out }
    }
}

fn alpha_morph(alpha: &[u8], w: usize, h: usize, radius: i32, dilate: bool) -> Vec<u8> {
    if radius <= 0 || w == 0 || h == 0 {
        return alpha.to_vec();
    }
    let pass = |src: &[u8], horizontal: bool| -> Vec<u8> {
        let mut out = vec![0u8; src.len()];
        for y in 0..h as i32 {
            for x in 0..w as i32 {
                let mut best: i32 = if dilate { 0 } else { 255 };
                for k in -radius..=radius {
                    let (sx, sy) = if horizontal {
                        ((x + k).clamp(0, w as i32 - 1) as usize, y as usize)
                    } else {
                        (x as usize, (y + k).clamp(0, h as i32 - 1) as usize)
                    };
                    let v = src[sy * w + sx] as i32;
                    if dilate {
                        best = best.max(v);
                    } else {
                        best = best.min(v);
                    }
                }
                out[y as usize * w + x as usize] = best as u8;
            }
        }
        out
    };
    pass(&pass(alpha, true), false)
}

/// Box-blur an alpha plane (for shadow softness).
pub fn blur_alpha(alpha: &[u8], w: usize, h: usize, radius: i32) -> Vec<u8> {
    if radius <= 0 || w == 0 || h == 0 {
        return alpha.to_vec();
    }
    let pass = |src: &[u8], horizontal: bool| -> Vec<u8> {
        let mut out = vec![0u8; src.len()];
        for y in 0..h as i32 {
            for x in 0..w as i32 {
                let mut sum = 0i32;
                let mut n = 0i32;
                for k in -radius..=radius {
                    let (sx, sy) = if horizontal {
                        (x + k, y)
                    } else {
                        (x, y + k)
                    };
                    if sx >= 0 && sy >= 0 && sx < w as i32 && sy < h as i32 {
                        sum += src[sy as usize * w + sx as usize] as i32;
                        n += 1;
                    }
                }
                out[y as usize * w + x as usize] = (sum / n.max(1)) as u8;
            }
        }
        out
    };
    pass(&pass(alpha, true), false)
}

fn sample_bilinear(px: &[u8], w: usize, h: usize, x: f32, y: f32) -> [f32; 4] {
    if w == 0 || h == 0 {
        return [0.0; 4];
    }
    let x = x.clamp(0.0, w as f32 - 1.0);
    let y = y.clamp(0.0, h as f32 - 1.0);
    let x0 = x.floor() as usize;
    let y0 = y.floor() as usize;
    let x1 = (x0 + 1).min(w - 1);
    let y1 = (y0 + 1).min(h - 1);
    let fx = x - x0 as f32;
    let fy = y - y0 as f32;
    let g = |xx: usize, yy: usize| -> [f32; 4] {
        let i = (yy * w + xx) * 4;
        [px[i] as f32, px[i + 1] as f32, px[i + 2] as f32, px[i + 3] as f32]
    };
    let (a, b, c, d) = (g(x0, y0), g(x1, y0), g(x0, y1), g(x1, y1));
    let mut out = [0.0f32; 4];
    for i in 0..4 {
        out[i] = a[i] * (1.0 - fx) * (1.0 - fy) + b[i] * fx * (1.0 - fy) + c[i] * (1.0 - fx) * fy + d[i] * fx * fy;
    }
    out
}

fn blur_pass(px: &[u8], w: usize, h: usize, radius: i32, horizontal: bool) -> Vec<u8> {
    let width = 2 * radius + 1;
    let kernel: Vec<f32> = vec![1.0 / width as f32; width as usize];
    blur_kernel_pass(px, w, h, &kernel, horizontal)
}

fn blur_kernel_pass(px: &[u8], w: usize, h: usize, kernel: &[f32], horizontal: bool) -> Vec<u8> {
    let r = (kernel.len() / 2) as i32;
    let mut out = vec![0u8; px.len()];
    for y in 0..h as i32 {
        for x in 0..w as i32 {
            let mut acc = [0f32; 4];
            for (ki, kw) in kernel.iter().enumerate() {
                let off = ki as i32 - r;
                let (sx, sy) = if horizontal {
                    ((x + off).clamp(0, w as i32 - 1) as usize, y as usize)
                } else {
                    (x as usize, (y + off).clamp(0, h as i32 - 1) as usize)
                };
                let i = (sy * w + sx) * 4;
                for c in 0..4 {
                    acc[c] += px[i + c] as f32 * kw;
                }
            }
            let j = (y as usize * w + x as usize) * 4;
            for c in 0..4 {
                out[j + c] = acc[c].round().clamp(0.0, 255.0) as u8;
            }
        }
    }
    out
}

/// The 3x3 YUV matrix + offset from gl_yuv.cpp, in 0..1 float space.
pub fn yuv_matrix(color_standard: i32, color_range: i32) -> ([f32; 9], [f32; 3]) {
    let kr = if color_standard == 1 {
        0.2126
    } else if color_standard == 6 {
        0.2627
    } else {
        0.299
    };
    let kb = if color_standard == 1 {
        0.0722
    } else if color_standard == 6 {
        0.0593
    } else {
        0.114
    };
    let kg = 1.0 - kr - kb;
    let limited = color_range != 1;
    let ys = if limited { 255.0 / 219.0 } else { 1.0 };
    let cs = if limited { 255.0 / 224.0 } else { 1.0 };
    // glUniformMatrix3fv uploads column-major; rows below are the
    // effective R=[ys,0,2(1-kb)cs], G, B rows of M*v.
    let m = [
        ys,
        0.0,
        2.0 * (1.0 - kb) * cs,
        ys,
        -2.0 * kb * (1.0 - kb) / kg * cs,
        -2.0 * kr * (1.0 - kr) / kg * cs,
        ys,
        2.0 * (1.0 - kr) * cs,
        0.0,
    ];
    let o = [if limited { 16.0 / 255.0 } else { 0.0 }, 128.0 / 255.0, 128.0 / 255.0];
    (m, o)
}

pub fn yuv_to_rgb(y: f32, u: f32, v: f32, m: &[f32; 9], o: &[f32; 3]) -> [u8; 3] {
    let d = [y - o[0], u - o[1], v - o[2]];
    let mut out = [0u8; 3];
    for i in 0..3 {
        let val = m[i * 3] * d[0] + m[i * 3 + 1] * d[1] + m[i * 3 + 2] * d[2];
        out[i] = (val.clamp(0.0, 1.0) * 255.0).round() as u8;
    }
    out
}

/// Planar I420 (Y plane, then U, then V) -> RGBA.
pub fn i420_to_rgba(y: &[u8], u: &[u8], v: &[u8], w: usize, h: usize, y_stride: usize, uv_stride: usize, color_standard: i32, color_range: i32) -> RgbaImage {
    let (m, o) = yuv_matrix(color_standard, color_range);
    let mut out = RgbaImage::new(w, h, [0, 0, 0, 255]);
    for yy in 0..h {
        for xx in 0..w {
            let yv = y[yy * y_stride + xx] as f32 / 255.0;
            let uv = u[(yy / 2) * uv_stride + xx / 2] as f32 / 255.0;
            let vv = v[(yy / 2) * uv_stride + xx / 2] as f32 / 255.0;
            let rgb = yuv_to_rgb(yv, uv, vv, &m, &o);
            out.set(xx, yy, [rgb[0], rgb[1], rgb[2], 255]);
        }
    }
    out
}

/// Semi-planar NV12 (Y plane, interleaved UV) -> RGBA.
pub fn nv12_to_rgba(y: &[u8], uv: &[u8], w: usize, h: usize, y_stride: usize, uv_stride: usize, color_standard: i32, color_range: i32) -> RgbaImage {
    let (m, o) = yuv_matrix(color_standard, color_range);
    let mut out = RgbaImage::new(w, h, [0, 0, 0, 255]);
    for yy in 0..h {
        for xx in 0..w {
            let yv = y[yy * y_stride + xx] as f32 / 255.0;
            let base = (yy / 2) * uv_stride + (xx / 2) * 2;
            let uvv = uv[base] as f32 / 255.0;
            let vv = uv[base + 1] as f32 / 255.0;
            let rgb = yuv_to_rgb(yv, uvv, vv, &m, &o);
            out.set(xx, yy, [rgb[0], rgb[1], rgb[2], 255]);
        }
    }
    out
}

pub fn premultiply(c: [u8; 4]) -> [u8; 4] {
    let a = c[3] as u32;
    [((c[0] as u32 * a) / 255) as u8, ((c[1] as u32 * a) / 255) as u8, ((c[2] as u32 * a) / 255) as u8, c[3]]
}

pub fn unpremultiply(c: [u8; 4]) -> [u8; 4] {
    if c[3] == 0 {
        return [0, 0, 0, 0];
    }
    let a = c[3] as u32;
    [
        ((c[0] as u32 * 255 + a / 2) / a).min(255) as u8,
        ((c[1] as u32 * 255 + a / 2) / a).min(255) as u8,
        ((c[2] as u32 * 255 + a / 2) / a).min(255) as u8,
        c[3],
    ]
}

#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub enum BlendMode {
    Normal,
    Multiply,
    Screen,
    Overlay,
    Difference,
    Add,
    Darken,
    Lighten,
}

pub fn blend_channel(mode: BlendMode, dst: u8, src: u8) -> u8 {
    let d = dst as f32 / 255.0;
    let s = src as f32 / 255.0;
    let r = match mode {
        BlendMode::Normal => s,
        BlendMode::Multiply => d * s,
        BlendMode::Screen => 1.0 - (1.0 - d) * (1.0 - s),
        BlendMode::Overlay => {
            if d < 0.5 {
                2.0 * d * s
            } else {
                1.0 - 2.0 * (1.0 - d) * (1.0 - s)
            }
        }
        BlendMode::Difference => (d - s).abs(),
        BlendMode::Add => (d + s).min(1.0),
        BlendMode::Darken => d.min(s),
        BlendMode::Lighten => d.max(s),
    };
    (r.clamp(0.0, 1.0) * 255.0).round() as u8
}

/// Composite src over dst (same size) with a blend mode + opacity.
pub fn composite(dst: &RgbaImage, src: &RgbaImage, mode: BlendMode, opacity: f32) -> RgbaImage {
    let mut out = RgbaImage::new(dst.w, dst.h, [0; 4]);
    for y in 0..dst.h {
        for x in 0..dst.w {
            let d = dst.get(x, y);
            let s = if x < src.w && y < src.h { src.get(x, y) } else { [0, 0, 0, 0] };
            let sa = s[3] as f32 / 255.0 * opacity.clamp(0.0, 1.0);
            let mut c = [0u8; 4];
            for i in 0..3 {
                let blended = blend_channel(mode, d[i], s[i]) as f32;
                c[i] = (d[i] as f32 * (1.0 - sa) + blended * sa).round().clamp(0.0, 255.0) as u8;
            }
            c[3] = ((d[3] as f32 + s[3] as f32 * opacity.clamp(0.0, 1.0) * (1.0 - d[3] as f32 / 255.0)).round()).clamp(0.0, 255.0) as u8;
            out.set(x, y, c);
        }
    }
    out
}

/// Flow field image: RGBA channels repurposed as f32 (fwd.x, fwd.y, bwd.x, bwd.y)
/// in full-res pixel units, stored at divisor resolution.
#[derive(Clone, Debug)]
pub struct FlowField {
    pub w: usize,
    pub h: usize,
    pub v: Vec<[f32; 4]>,
}

impl FlowField {
    pub fn sample(&self, x: f32, y: f32, divisor: f32) -> [f32; 4] {
        if self.w == 0 || self.h == 0 {
            return [0.0; 4];
        }
        let sx = (x / divisor).clamp(0.0, self.w as f32 - 1.0);
        let sy = (y / divisor).clamp(0.0, self.h as f32 - 1.0);
        let x0 = sx.floor() as usize;
        let y0 = sy.floor() as usize;
        let x1 = (x0 + 1).min(self.w - 1);
        let y1 = (y0 + 1).min(self.h - 1);
        let fx = sx - x0 as f32;
        let fy = sy - y0 as f32;
        let g = |xx: usize, yy: usize| self.v[yy * self.w + xx];
        let (a, b, c, d) = (g(x0, y0), g(x1, y0), g(x0, y1), g(x1, y1));
        let mut out = [0.0f32; 4];
        for i in 0..4 {
            out[i] = a[i] * (1.0 - fx) * (1.0 - fy) + b[i] * fx * (1.0 - fy) + c[i] * (1.0 - fx) * fy + d[i] * fx * fy;
        }
        out
    }
}

/// CPU block-matching flow (fallback for the GPU pyramid estimator).
/// Per-block best SAD displacement; backward flow is its negation.
pub fn estimate_flow_cpu(a: &RgbaImage, b: &RgbaImage, block: usize, radius: i32) -> FlowField {
    let (w, h) = (a.w.min(b.w), a.h.min(b.h));
    let ga = a.grayscale();
    let gb = b.grayscale();
    let block = block.max(4);
    let mut disp = vec![[0f32; 2]; w * h];
    let mut by = 0usize;
    while by < h {
        let mut bx = 0usize;
        while bx < w {
            let bw = block.min(w - bx);
            let bh = block.min(h - by);
            let mut best = (i64::MAX, 0i32, 0i32);
            for dy in -radius..=radius {
                for dx in -radius..=radius {
                    let mut sad: i64 = 0;
                    for yy in 0..bh {
                        for xx in 0..bw {
                            let sx = bx as i32 + xx as i32 + dx;
                            let sy = by as i32 + yy as i32 + dy;
                            if sx < 0 || sy < 0 || sx as usize >= w || sy as usize >= h {
                                sad += 255;
                                continue;
                            }
                            let va = ga[(by + yy) * w + bx + xx] as i32;
                            let vb = gb[sy as usize * w + sx as usize] as i32;
                            sad += (va - vb).abs() as i64;
                        }
                    }
                    if sad < best.0 {
                        best = (sad, dx, dy);
                    }
                }
            }
            for yy in 0..bh {
                for xx in 0..bw {
                    disp[(by + yy) * w + bx + xx] = [best.1 as f32, best.2 as f32];
                }
            }
            bx += block;
        }
        by += block;
    }
    FlowField {
        w,
        h,
        v: disp.iter().map(|d| [d[0], d[1], -d[0], -d[1]]).collect(),
    }
}

fn smoothstep(a: f32, b: f32, x: f32) -> f32 {
    let t = ((x - a) / (b - a)).clamp(0.0, 1.0);
    t * t * (3.0 - 2.0 * t)
}

/// Port of the kWarp shader: backward-warp both frames by flow, blend by
/// occlusion confidence, fall back to crossfade where flow disagrees.
pub fn synthesize_warp(a: &RgbaImage, b: &RgbaImage, flow: &FlowField, t: f32, divisor: f32) -> RgbaImage {
    let (w, h) = (a.w, a.h);
    let d = divisor.max(1.0);
    let mut out = RgbaImage::new(w, h, [0; 4]);
    let fwd = |x: f32, y: f32| -> [f32; 2] {
        let f = flow.sample(x, y, d);
        [f[0] * d, f[1] * d]
    };
    let bwd = |x: f32, y: f32| -> [f32; 2] {
        let f = flow.sample(x, y, d);
        [f[2] * d, f[3] * d]
    };
    let inside = |x: f32, y: f32| -> f32 {
        if x >= 0.0 && y >= 0.0 && x <= w as f32 && y <= h as f32 { 1.0 } else { 0.0 }
    };
    for yy in 0..h {
        for xx in 0..w {
            let (px, py) = (xx as f32 + 0.5, yy as f32 + 0.5);
            let mut pa = [px, py];
            for _ in 0..3 {
                let f = fwd(pa[0], pa[1]);
                pa = [px - t * f[0], py - t * f[1]];
            }
            let mut pb = [px, py];
            for _ in 0..3 {
                let g = bwd(pb[0], pb[1]);
                pb = [px - (1.0 - t) * g[0], py - (1.0 - t) * g[1]];
            }
            let fa = fwd(pa[0], pa[1]);
            let gb = bwd(pb[0], pb[1]);
            let ga2 = bwd(pa[0] + fa[0], pa[1] + fa[1]);
            let fb = fwd(pb[0] + gb[0], pb[1] + gb[1]);
            let ra = [pa[0] + t * fa[0] - px, pa[1] + t * fa[1] - py];
            let rb = [pb[0] + (1.0 - t) * gb[0] - px, pb[1] + (1.0 - t) * gb[1] - py];
            let la = ((fa[0] + ga2[0]).powi(2) + (fa[1] + ga2[1]).powi(2)) * inside(pa[0] + fa[0], pa[1] + fa[1]) + (ra[0].powi(2) + ra[1].powi(2));
            let lb = ((gb[0] + fb[0]).powi(2) + (gb[1] + fb[1]).powi(2)) * inside(pb[0] + gb[0], pb[1] + gb[1]) + (rb[0].powi(2) + rb[1].powi(2));
            let ka = 0.01 * (fa[0].powi(2) + fa[1].powi(2) + ga2[0].powi(2) + ga2[1].powi(2)) + 0.5 * d * d;
            let kb = 0.01 * (gb[0].powi(2) + gb[1].powi(2) + fb[0].powi(2) + fb[1].powi(2)) + 0.5 * d * d;
            let ca = (1.0 - smoothstep(ka, 4.0 * ka, la)) * inside(pa[0], pa[1]);
            let cb = (1.0 - smoothstep(kb, 4.0 * kb, lb)) * inside(pb[0], pb[1]);
            let blend = [
                a.get(xx, yy)[0] as f32 * (1.0 - t) + b.get(xx, yy)[0] as f32 * t,
                a.get(xx, yy)[1] as f32 * (1.0 - t) + b.get(xx, yy)[1] as f32 * t,
                a.get(xx, yy)[2] as f32 * (1.0 - t) + b.get(xx, yy)[2] as f32 * t,
                a.get(xx, yy)[3] as f32 * (1.0 - t) + b.get(xx, yy)[3] as f32 * t,
            ];
            let wa = (1.0 - t).max(0.01) * ca;
            let wb = t.max(0.01) * cb;
            let result = if wa + wb <= 1e-5 {
                blend
            } else {
                let inv = 1.0 / (wa + wb);
                let sa = a.sample_f(pa[0], pa[1]);
                let sb = b.sample_f(pb[0], pb[1]);
                let mut warped = [0.0f32; 4];
                for i in 0..4 {
                    warped[i] = sa[i] * wa * inv + sb[i] * wb * inv;
                }
                let m = ca.max(cb);
                [
                    blend[0] * (1.0 - m) + warped[0] * m,
                    blend[1] * (1.0 - m) + warped[1] * m,
                    blend[2] * (1.0 - m) + warped[2] * m,
                    blend[3] * (1.0 - m) + warped[3] * m,
                ]
            };
            out.set(xx, yy, [
                result[0].round().clamp(0.0, 255.0) as u8,
                result[1].round().clamp(0.0, 255.0) as u8,
                result[2].round().clamp(0.0, 255.0) as u8,
                result[3].round().clamp(0.0, 255.0) as u8,
            ]);
        }
    }
    out
}

/// Crossfade blend (kBlend shader).
pub fn synthesize_blend(a: &RgbaImage, b: &RgbaImage, t: f32) -> RgbaImage {
    let mut out = RgbaImage::new(a.w, a.h, [0; 4]);
    for y in 0..a.h {
        for x in 0..a.w {
            let ca = a.get(x, y);
            let cb = b.get(x, y);
            let mut c = [0u8; 4];
            for i in 0..4 {
                c[i] = (ca[i] as f32 * (1.0 - t) + cb[i] as f32 * t).round().clamp(0.0, 255.0) as u8;
            }
            out.set(x, y, c);
        }
    }
    out
}

/// 4-frame Catmull-Rom weights from SynthesizeFrame's `four` path (kSoft).
pub fn soft_weights(t: f32) -> [f32; 4] {
    let u = 1.0 - t;
    [
        u * u * u / 6.0,
        (3.0 * t * t * t - 6.0 * t * t + 4.0) / 6.0,
        (-3.0 * t * t * t + 3.0 * t * t + 3.0 * t + 1.0) / 6.0,
        t * t * t / 6.0,
    ]
}

pub fn synthesize_soft(p: &RgbaImage, a: &RgbaImage, b: &RgbaImage, n: &RgbaImage, t: f32) -> RgbaImage {
    let w = soft_weights(t);
    let frames = [p, a, b, n];
    let mut out = RgbaImage::new(a.w, a.h, [0; 4]);
    for y in 0..a.h {
        for x in 0..a.w {
            let mut c = [0f32; 4];
            for (i, f) in frames.iter().enumerate() {
                let v = f.get(x, y);
                for ch in 0..4 {
                    c[ch] += v[ch] as f32 * w[i];
                }
            }
            out.set(x, y, [
                c[0].round().clamp(0.0, 255.0) as u8,
                c[1].round().clamp(0.0, 255.0) as u8,
                c[2].round().clamp(0.0, 255.0) as u8,
                c[3].round().clamp(0.0, 255.0) as u8,
            ]);
        }
    }
    out
}

/// Port of the kMotionBlur shader: 16 taps along the flow direction.
pub fn motion_blur(image: &RgbaImage, flow: &FlowField, t: f32, length: f32, divisor: f32) -> RgbaImage {
    let d = divisor.max(1.0);
    let mut out = RgbaImage::new(image.w, image.h, [0; 4]);
    for yy in 0..image.h {
        for xx in 0..image.w {
            let (px, py) = (xx as f32 + 0.5, yy as f32 + 0.5);
            let f = flow.sample(px, py, d);
            let vx = (f[0] * (1.0 - t) + -f[2] * t) * d * length;
            let vy = (f[1] * (1.0 - t) + -f[3] * t) * d * length;
            let mut acc = [0f32; 4];
            for i in 0..16 {
                let s = (i as f32 + 0.5) / 16.0 - 0.5;
                let cx = (px + vx * s).clamp(0.5, (image.w as f32 - 0.5).max(0.5));
                let cy = (py + vy * s).clamp(0.5, (image.h as f32 - 0.5).max(0.5));
                let v = image.sample_f(cx - 0.5, cy - 0.5);
                for ch in 0..4 {
                    acc[ch] += v[ch];
                }
            }
            out.set(xx, yy, [
                (acc[0] / 16.0).round().clamp(0.0, 255.0) as u8,
                (acc[1] / 16.0).round().clamp(0.0, 255.0) as u8,
                (acc[2] / 16.0).round().clamp(0.0, 255.0) as u8,
                (acc[3] / 16.0).round().clamp(0.0, 255.0) as u8,
            ]);
        }
    }
    out
}

/// PixelSortKey from effects.cpp (sortBy: 0 luminance, 1 hue, 2 saturation, 3/4/5 = r/g/b).
pub fn pixel_sort_key(r: i32, g: i32, b: i32, sort_by: i32) -> u16 {
    if sort_by == 0 {
        return (((54 * r + 183 * g + 19 * b) as u32 * 65535 + 32640) / 65280) as u16;
    }
    if sort_by == 3 {
        return (r as u32 * 257) as u16;
    }
    if sort_by == 4 {
        return (g as u32 * 257) as u16;
    }
    if sort_by == 5 {
        return (b as u32 * 257) as u16;
    }
    let mx = r.max(g).max(b);
    let mn = r.min(g).min(b);
    let d = mx - mn;
    if sort_by == 2 {
        return if mx == 0 { 0 } else { (((d as u32) * 65535 + (mx / 2) as u32) / mx as u32) as u16 };
    }
    if d == 0 {
        return 0;
    }
    let h = if mx == r {
        (g - b) as f32 / d as f32 + if g < b { 6.0 } else { 0.0 }
    } else if mx == g {
        (b - r) as f32 / d as f32 + 2.0
    } else {
        (r - g) as f32 / d as f32 + 4.0
    };
    (h * (65535.0_f32 / 6.0)).round().clamp(0.0, 65535.0) as u16
}

fn row_jitter_hash(line: i32, seed: f32) -> f32 {
    let mut x = (line as u32 as u64) ^ ((seed * 1000.0).round() as u64).wrapping_mul(0x9e3779b97f4a7c15);
    x = x.wrapping_add(0x9e3779b97f4a7c15);
    x = (x ^ (x >> 30)).wrapping_mul(0xbf58476d1ce4e5b9);
    x = (x ^ (x >> 27)).wrapping_mul(0x94d049bb133111eb);
    x ^= x >> 31;
    (((x >> 40) & 0xffffff) as f32) / 16777215.0 - 0.5
}

fn sort_span(a: &mut [u64], tmp: &mut [u64]) {
    let n = a.len();
    if n <= 1 {
        return;
    }
    if n <= 48 {
        for i in 1..n {
            let v = a[i];
            let k = v >> 32;
            let mut j = i as i32 - 1;
            while j >= 0 && (a[j as usize] >> 32) > k {
                a[(j + 1) as usize] = a[j as usize];
                j -= 1;
            }
            a[(j + 1) as usize] = v;
        }
        return;
    }
    let (mut c0, mut c1) = ([0u32; 256], [0u32; 256]);
    for i in 0..n {
        let k = (a[i] >> 32) as u32;
        c0[(k & 255) as usize] += 1;
        c1[((k >> 8) & 255) as usize] += 1;
    }
    let (mut s0, mut s1) = (0u32, 0u32);
    for i in 0..256 {
        let t0 = c0[i];
        c0[i] = s0;
        s0 += t0;
        let t1 = c1[i];
        c1[i] = s1;
        s1 += t1;
    }
    for i in 0..n {
        let k = (a[i] >> 32) as u32;
        tmp[c0[(k & 255) as usize] as usize] = a[i];
        c0[(k & 255) as usize] += 1;
    }
    for i in 0..n {
        let k = (tmp[i] >> 32) as u32;
        a[c1[((k >> 8) & 255) as usize] as usize] = tmp[i];
        c1[((k >> 8) & 255) as usize] += 1;
    }
}

/// PixelSort from effects.cpp, operating in place on RGBA pixels.
pub fn pixel_sort(img: &mut RgbaImage, vertical: bool, sort_by: i32, descending: bool, lower: f32, upper: f32, outside: bool, max_span: i32, jitter: f32, amount: f32, show_mask: bool, seed: f32) {
    let (w, h) = (img.w as i32, img.h as i32);
    if w <= 0 || h <= 0 {
        return;
    }
    if !show_mask && amount <= 0.0001 {
        return;
    }
    let lines = if vertical { w } else { h };
    let len = if vertical { h } else { w };
    let span_cap = max_span.clamp(2, len.max(2));
    let blend = !show_mask && amount < 0.9999;
    let mut line_px = vec![0u32; len as usize];
    let mut keys = vec![0u16; len as usize];
    let mut masked = vec![0u8; len as usize];
    let mut span = vec![0u64; len as usize];
    let mut tmp = vec![0u64; len as usize];
    let off_at = |i: i32, l: i32| -> usize {
        if vertical {
            (i * w + l) as usize * 4
        } else {
            (l * w + i) as usize * 4
        }
    };
    for l in 0..lines {
        let j = if jitter > 0.0 { row_jitter_hash(l, seed) * jitter } else { 0.0 };
        let lo_f = (lower + j).clamp(0.0, 1.0);
        let hi_f = (upper + j).clamp(0.0, 1.0);
        let k_lo = (lo_f.min(hi_f) * 65535.0).round() as u16;
        let k_hi = (lo_f.max(hi_f) * 65535.0).round() as u16;
        for i in 0..len {
            let off = off_at(i, l);
            let px = [img.px[off], img.px[off + 1], img.px[off + 2], img.px[off + 3]];
            line_px[i as usize] = u32::from_le_bytes(px);
            let a = px[3] as i32;
            if a == 0 {
                keys[i as usize] = 0;
                masked[i as usize] = 0;
            } else {
                let k = pixel_sort_key(px[0] as i32, px[1] as i32, px[2] as i32, sort_by);
                keys[i as usize] = k;
                let inside = k >= k_lo && k <= k_hi;
                masked[i as usize] = if if outside { !inside } else { inside } { 1 } else { 0 };
            }
        }
        if show_mask {
            for i in 0..len {
                let off = off_at(i, l);
                let v = if masked[i as usize] != 0 { 255 } else { 0 };
                img.px[off] = v;
                img.px[off + 1] = v;
                img.px[off + 2] = v;
            }
            continue;
        }
        let mut i = 0i32;
        while i < len {
            if masked[i as usize] == 0 {
                i += 1;
                continue;
            }
            let mut end = i + 1;
            while end < len && masked[end as usize] != 0 && end - i < span_cap {
                end += 1;
            }
            let n = (end - i) as usize;
            if n > 1 {
                for m in 0..n {
                    let k = if descending { 65535u32 - keys[(i as usize) + m] as u32 } else { keys[(i as usize) + m] as u32 };
                    span[m] = ((k as u64) << 32) | line_px[(i as usize) + m] as u64;
                }
                sort_span(&mut span[..n], &mut tmp[..n]);
                for m in 0..n {
                    let off = off_at(i + m as i32, l);
                    let spx = (span[m] & 0xffffffff) as u32;
                    let sb = spx.to_le_bytes();
                    if !blend {
                        img.px[off..off + 4].copy_from_slice(&sb);
                    } else {
                        for c in 0..4 {
                            img.px[off + c] = (img.px[off + c] as f32 + (sb[c] as f32 - img.px[off + c] as f32) * amount + 0.5) as u8;
                        }
                    }
                }
            }
            i = end;
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn yuv_matrix_limited_709() {
        let (m, o) = yuv_matrix(1, 0);
        // mid grey limited: Y=128 -> approx 0.5 grey
        let rgb = yuv_to_rgb(128.0 / 255.0, 128.0 / 255.0, 128.0 / 255.0, &m, &o);
        assert!((rgb[0] as i32 - 128).abs() <= 2, "{rgb:?}");
        assert!((rgb[1] as i32 - 128).abs() <= 2, "{rgb:?}");
    }

    #[test]
    fn yuv_full_range_red() {
        let (m, o) = yuv_matrix(1, 1);
        // BT709 full-range red: Y=0.2126, Cb=0.4127? use known: R=1,G=0,B=0 -> Y .2126, U -.1146+.5, V .5+.5
        let rgb = yuv_to_rgb(0.2126, 0.3854, 1.0, &m, &o);
        assert!(rgb[0] > 240, "{rgb:?}");
        assert!(rgb[1] < 30, "{rgb:?}");
        assert!(rgb[2] < 30, "{rgb:?}");
    }

    #[test]
    fn blend_and_soft_weights_sum_to_one() {
        for t in [0.0, 0.25, 0.5, 0.9, 1.0] {
            let s: f32 = soft_weights(t).iter().sum();
            assert!((s - 1.0).abs() < 1e-5, "$t $s");
        }
    }

    #[test]
    fn flow_warp_zero_flow_is_blend() {
        let a = RgbaImage::new(4, 4, [255, 0, 0, 255]);
        let b = RgbaImage::new(4, 4, [0, 0, 255, 255]);
        let flow = FlowField { w: 4, h: 4, v: vec![[0.0; 4]; 16] };
        let out = synthesize_warp(&a, &b, &flow, 0.5, 1.0);
        assert_eq!(out.get(1, 1), [128, 0, 128, 255]);
    }

    #[test]
    fn estimate_flow_recovers_shift() {
        let mut a = RgbaImage::new(16, 16, [0, 0, 0, 255]);
        for y in 4..8 {
            for x in 4..8 {
                a.set(x, y, [255, 255, 255, 255]);
            }
        }
        let mut b = RgbaImage::new(16, 16, [0, 0, 0, 255]);
        for y in 4..8 {
            for x in 6..10 {
                b.set(x, y, [255, 255, 255, 255]);
            }
        }
        let flow = estimate_flow_cpu(&a, &b, 8, 3);
        let mid = flow.v[5 * 16 + 5];
        assert_eq!(mid[0], 2.0, "{mid:?}");
        assert_eq!(mid[1], 0.0);
    }

    #[test]
    fn resize_and_blur_keep_solid() {
        let img = RgbaImage::new(8, 8, [100, 150, 200, 255]);
        assert_eq!(img.resize(4, 4).get(0, 0), [100, 150, 200, 255]);
        assert_eq!(img.blur_box(2).get(3, 3), [100, 150, 200, 255]);
        assert_eq!(img.blur_gaussian(2.0).get(3, 3), [100, 150, 200, 255]);
    }
}
