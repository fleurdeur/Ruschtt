//! Faithful Rust port of `shared/cpp/cutout.{h,cpp}` (background-removal
//! matte math). Same constants, taps, fixed-point weights and band loop;
//! cancellation via `AtomicBool` mirrors `std::atomic<bool>`. The C++
//! original stays as fallback/reference until the lift for this unit.

use std::sync::atomic::{AtomicBool, Ordering};

const BAND: i32 = 256;
const FINE: i32 = 8;
const PRECISION: i32 = 22;
const CHANNELS: usize = 7;

#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Letterbox {
    pub left: i32,
    pub top: i32,
    pub width: i32,
    pub height: i32,
}

pub fn letterbox(width: i32, height: i32, size: i32) -> Letterbox {
    let scale = (size as f64 / width as f64).min(size as f64 / height as f64);
    let w = ((width as f64 * scale + 0.5) as i32).max(1);
    let h = ((height as f64 * scale + 0.5) as i32).max(1);
    Letterbox { left: (size - w) / 2, top: (size - h) / 2, width: w, height: h }
}

pub fn unpremultiply(rgba: &mut [u8], stride: usize, width: i32, height: i32) {
    for y in 0..height {
        let mut p = (y as usize) * stride;
        for _x in 0..width {
            let a = rgba[p + 3] as i32;
            if a != 255 {
                for c in 0..3 {
                    rgba[p + c] = if a == 0 {
                        0
                    } else {
                        ((rgba[p + c] as i32 * 255 + a / 2) / a).min(255) as u8
                    };
                }
            }
            p += 4;
        }
    }
}

struct Taps {
    i0: Vec<i32>,
    i1: Vec<i32>,
    f: Vec<f32>,
}
impl Taps {
    fn new(n_out: i32, n_in: i32, lo: i32, hi: i32) -> Taps {
        let mut t = Taps { i0: Vec::new(), i1: Vec::new(), f: Vec::new() };
        if hi <= lo {
            return t;
        }
        t.i0.resize((hi - lo) as usize, 0);
        t.i1.resize((hi - lo) as usize, 0);
        t.f.resize((hi - lo) as usize, 0.0);
        for i in lo..hi {
            let s = ((i as f32 + 0.5) * n_in as f32 / n_out as f32 - 0.5).max(0.0);
            let a = (s as i32).min(n_in - 1);
            t.i0[(i - lo) as usize] = a;
            t.i1[(i - lo) as usize] = (a + 1).min(n_in - 1);
            t.f[(i - lo) as usize] = s - a as f32;
        }
        t
    }
    fn ok(&self) -> bool {
        !self.i0.is_empty() || true
    }
}

#[inline]
fn mix(a00: f32, a01: f32, a10: f32, a11: f32, fx: f32, fy: f32) -> f32 {
    (a00 * (1.0 - fx) + a01 * fx) * (1.0 - fy) + (a10 * (1.0 - fx) + a11 * fx) * fy
}

#[inline]
fn byte(v: f32) -> u8 {
    (v * 255.0).round_ties_even().clamp(0.0, 255.0) as u8
}

struct Weights {
    start: Vec<i32>,
    count: Vec<i32>,
    k: Vec<i32>,
    span: i32,
    ready: bool,
}
impl Weights {
    fn new(input: i32, out: i32) -> Weights {
        let span = ((0.5 * (input as f64 / out as f64).max(1.0)).ceil() as i32) * 2 + 1;
        let mut w = Weights {
            start: vec![0; out.max(0) as usize],
            count: vec![0; out.max(0) as usize],
            k: vec![0; (out.max(0) as usize) * (span.max(0) as usize)],
            span,
            ready: false,
        };
        if out <= 0 || input <= 0 {
            return w;
        }
        let scale = input as f64 / out as f64;
        let filter = scale.max(1.0);
        let support = 0.5 * filter;
        let mut ws = vec![0.0f64; span.max(0) as usize];
        for o in 0..out {
            let center = (o as f64 + 0.5) * scale;
            let lo = ((center - support + 0.5) as i32).max(0);
            let mut n = ((center + support + 0.5) as i32).min(input) - lo;
            n = n.clamp(0, span);
            let mut sum = 0.0f64;
            for x in 0..n {
                let t = (x + lo) as f64 - center + 0.5;
                let t = t / filter;
                // C++: (x + lo - center + 0.5) / filter with x+lo int arithmetic in double.
                ws[x as usize] = if t > -0.5 && t <= 0.5 { 1.0 } else { 0.0 };
                sum += ws[x as usize];
            }
            w.start[o as usize] = lo;
            w.count[o as usize] = n;
            for x in 0..n {
                let frac = if sum != 0.0 { ws[x as usize] / sum } else { ws[x as usize] };
                w.k[o as usize * span as usize + x as usize] = (0.5 + frac * (1 << PRECISION) as f64) as i32;
            }
        }
        w.ready = true;
        w
    }
    fn ok(&self) -> bool {
        self.ready
    }
    fn apply(&self, o: i32, src: &[u8], step: usize) -> u8 {
        let mut s: i64 = 1 << (PRECISION - 1);
        let base = o as usize * self.span as usize;
        let p0 = self.start[o as usize] as usize * step;
        for x in 0..self.count[o as usize] {
            s += src[p0 + x as usize * step] as i64 * self.k[base + x as usize] as i64;
        }
        (s >> PRECISION).clamp(0, 255) as u8
    }
}

fn shrink(rgba: &[u8], stride: usize, width: i32, height: i32, w: i32, h: i32) -> Option<Vec<f32>> {
    let across = Weights::new(width, w);
    let down = Weights::new(height, h);
    if !across.ok() || !down.ok() || width <= 0 || height <= 0 || w <= 0 || h <= 0 {
        return None;
    }
    let mut rows = vec![0u8; height as usize * w as usize * 3];
    for y in 0..height {
        let row = &rgba[y as usize * stride..];
        let dst = y as usize * w as usize * 3;
        for x in 0..w {
            for c in 0..3 {
                rows[dst + x as usize * 3 + c] = across.apply(x, &row[c..], 4);
            }
        }
    }
    let mut out = vec![0.0f32; w as usize * h as usize * 3];
    for y in 0..h {
        for x in 0..(w * 3) {
            out[y as usize * w as usize * 3 + x as usize] =
                down.apply(y, &rows[x as usize..], w as usize * 3) as f32 / 255.0;
        }
    }
    Some(out)
}

fn box_blur(src: &[f32], dst: &mut [f32], h: i32, w: i32, ch: i32, r: i32) -> bool {
    if h <= 0 || w <= 0 || ch <= 0 {
        return false;
    }
    let line = w as usize * ch as usize;
    let mut tmp = vec![0.0f32; h as usize * line];
    let mut acc = vec![0.0f64; line.max(ch as usize)];
    let size = (2 * r + 1) as f64;
    for k in -r..=r {
        let row = &src[k.clamp(0, h - 1) as usize * line..];
        for j in 0..line {
            acc[j] += row[j] as f64;
        }
    }
    for y in 0..h {
        let in_row = &src[(y + r + 1).clamp(0, h - 1) as usize * line..];
        let gone_row = &src[(y - r).clamp(0, h - 1) as usize * line..];
        for j in 0..line {
            tmp[y as usize * line + j] = (acc[j] / size) as f32;
            acc[j] += in_row[j] as f64 - gone_row[j] as f64;
        }
    }
    for y in 0..h {
        let row = &tmp[y as usize * line..];
        for c in 0..ch {
            let c = c as usize;
            let mut s = 0.0f64;
            for k in -r..=r {
                s += row[k.clamp(0, w - 1) as usize * ch as usize + c] as f64;
            }
            for x in 0..w {
                dst[y as usize * line + x as usize * ch as usize + c] = (s / size) as f32;
                s += row[(x + r + 1).clamp(0, w - 1) as usize * ch as usize + c] as f64
                    - row[(x - r).clamp(0, w - 1) as usize * ch as usize + c] as f64;
            }
        }
    }
    true
}

fn low_fuse(image: &[f32], alpha: &[f32], w: i32, h: i32, fore: &mut [f32], back: &mut [f32]) -> bool {
    let count = w as usize * h as usize;
    let mut packed = vec![0.0f32; count * CHANNELS];
    let mut boxed = vec![0.0f32; count * CHANNELS];
    for i in 0..count {
        let a = alpha[i];
        let p = &mut packed[i * CHANNELS..];
        p[0] = a;
        for c in 0..3 {
            p[1 + c] = image[i * 3 + c] * a;
            p[4 + c] = image[i * 3 + c] * (1.0 - a);
        }
    }
    let radius = (90.0 * w as f64 / 1024.0) as i32;
    if !box_blur(&packed, &mut boxed, h, w, CHANNELS as i32, radius.max(2)) {
        return false;
    }
    for i in 0..count {
        let s = &boxed[i * CHANNELS..];
        let a = alpha[i];
        for c in 0..3 {
            let f = s[1 + c] / (s[0] + 1e-5);
            let b = s[4 + c] / ((1.0 - s[0]) + 1e-5);
            let e = image[i * 3 + c] - a * f - (1.0 - a) * b;
            fore[i * 3 + c] = (f + a * e).clamp(0.0, 1.0);
            back[i * 3 + c] = (b + (1.0 - a) * e).clamp(0.0, 1.0);
        }
    }
    true
}

#[inline]
fn edge(a: f32) -> bool {
    a > 0.004 && a < 0.996
}

pub fn net_input(
    rgba: &[u8],
    stride: usize,
    width: i32,
    height: i32,
    size: i32,
    bx: &Letterbox,
    planes: &mut [f32],
) -> bool {
    let plane = size as usize * size as usize;
    planes.iter_mut().for_each(|v| *v = 0.5);
    let ys = Taps::new(bx.height, height, 0, bx.height);
    let xs = Taps::new(bx.width, width, 0, bx.width);
    if !ys.ok() || !xs.ok() {
        return false;
    }
    for y in 0..bx.height {
        let r0 = &rgba[ys.i0[y as usize] as usize * stride..];
        let r1 = &rgba[ys.i1[y as usize] as usize * stride..];
        let fy = ys.f[y as usize];
        let at = (bx.top + y) as usize * size as usize + bx.left as usize;
        for x in 0..bx.width {
            let c0 = xs.i0[x as usize] as usize * 4;
            let c1 = xs.i1[x as usize] as usize * 4;
            let fx = xs.f[x as usize];
            for c in 0..3 {
                planes[c * plane + at + x as usize] = mix(
                    r0[c0 + c] as f32 / 255.0,
                    r0[c1 + c] as f32 / 255.0,
                    r1[c0 + c] as f32 / 255.0,
                    r1[c1 + c] as f32 / 255.0,
                    fx,
                    fy,
                );
            }
        }
    }
    true
}

pub fn clean(alpha: &mut [f32], w: i32, h: i32) {
    if w <= 0 || h <= 0 {
        return;
    }
    let (w_u, h_u) = (w as usize, h as usize);
    let n = w_u * h_u;
    let reach = (8.0 * (w.max(h) as f64) / 1024.0).round() as i32;
    let reach = reach.max(2);
    let small = (n as f64 * 0.0003) as usize;
    let small = small.max(16);
    const FLOOR: f32 = 0.04;
    const CEIL: f32 = 0.12;
    const CORE: f32 = 0.6;
    const FAINT: f32 = 0.3;
    let mut label = vec![-1i32; n];
    let mut queue = vec![0i32; n];
    let mut alive = vec![0u8; n];
    let mut near = vec![0u8; n];
    let mut grown = vec![0u8; n];
    let mut found = 0;
    for seed in 0..n {
        if alpha[seed] < CEIL || label[seed] >= 0 {
            continue;
        }
        let mut head = 0usize;
        let mut tail = 0usize;
        let mut area = 0usize;
        let mut core = 0usize;
        let mut peak = 0.0f32;
        queue[tail] = seed as i32;
        tail += 1;
        label[seed] = 0;
        while head < tail {
            let at = queue[head] as usize;
            head += 1;
            area += 1;
            if alpha[at] >= CORE {
                core += 1;
            }
            peak = peak.max(alpha[at]);
            let x = (at % w_u) as i32;
            let y = (at / w_u) as i32;
            let next = [
                if x > 0 { at as i32 - 1 } else { -1 },
                if x + 1 < w { at as i32 + 1 } else { -1 },
                if y > 0 { at as i32 - w } else { -1 },
                if y + 1 < h { at as i32 + w } else { -1 },
            ];
            for to in next {
                if to >= 0 && label[to as usize] < 0 && alpha[to as usize] >= CEIL {
                    label[to as usize] = 0;
                    queue[tail] = to;
                    tail += 1;
                }
            }
        }
        let keep = core >= small || (peak >= FAINT && area >= small * 8);
        if keep {
            found += 1;
        }
        for slot in queue.iter_mut().take(tail) {
            alive[*slot as usize] = if keep { 1 } else { 2 };
        }
    }
    if found == 0 {
        return;
    }
    for i in 0..n {
        near[i] = (alive[i] == 1) as u8;
    }
    for pass in 0..2 {
        let rows = pass == 0;
        let (length, lines) = if rows { (w, h) } else { (h, w) };
        for line in 0..lines {
            for i in 0..length {
                let at = if rows {
                    line as usize * w_u + i as usize
                } else {
                    i as usize * w_u + line as usize
                };
                let lo = (i - reach).max(0);
                let hi = (length - 1).min(i + reach);
                let mut hit = 0u8;
                let mut k = lo;
                while k <= hi && hit == 0 {
                    hit = near[if rows { line as usize * w_u + k as usize } else { k as usize * w_u + line as usize }];
                    k += 1;
                }
                grown[at] = hit;
            }
        }
        near.copy_from_slice(&grown);
    }
    for i in 0..n {
        if alive[i] == 2 {
            alpha[i] = 0.0;
        } else if alpha[i] < CEIL && near[i] == 0 {
            if alpha[i] <= FLOOR {
                alpha[i] = 0.0;
            } else {
                let t = (alpha[i] - FLOOR) / (CEIL - FLOOR);
                alpha[i] *= t * t * (3.0 - 2.0 * t);
            }
        }
    }
}

/// Per-thread scratch for refine: during AI background removal refine runs
/// once per frame, and these buffers are several hundred KB each. They are
/// fully written before being read, so they can be resized and reused
/// instead of heap-allocating (and freeing) on every frame.
#[derive(Default)]
struct Scratch {
    fore: Vec<f32>,
    back: Vec<f32>,
    al: Vec<f32>,
}

thread_local! {
    static SCRATCH: std::cell::RefCell<Scratch> = std::cell::RefCell::new(Scratch::default());
}

fn reuse(buf: &mut Vec<f32>, len: usize) -> &mut [f32] {
    buf.clear();
    buf.resize(len, 0.0);
    buf
}

pub fn refine(
    rgba: &mut [u8],
    stride: usize,
    width: i32,
    height: i32,
    alpha: &[f32],
    w: i32,
    h: i32,
    cancel: &AtomicBool,
) -> i32 {
    SCRATCH.with(|cell| {
        let mut sc = cell.borrow_mut();
        refine_with(rgba, stride, width, height, alpha, w, h, cancel, &mut sc)
    })
}

fn refine_with(
    rgba: &mut [u8],
    stride: usize,
    width: i32,
    height: i32,
    alpha: &[f32],
    w: i32,
    h: i32,
    cancel: &AtomicBool,
    sc: &mut Scratch,
) -> i32 {
    if width <= 0 || height <= 0 || w <= 0 || h <= 0 {
        return -2;
    }
    let low = w as usize * h as usize;
    let cols = Taps::new(width, w, 0, width);
    if !cols.ok() {
        return -2;
    }
    let fore = reuse(&mut sc.fore, low * 3);
    let back = reuse(&mut sc.back, low * 3);
    let al = reuse(&mut sc.al, (BAND + 2 * FINE) as usize * width as usize);
    {
        let Some(image) = shrink(rgba, stride, width, height, w, h) else {
            return -2;
        };
        if !low_fuse(&image, alpha, w, h, fore, back) {
            return -2;
        }
    }
    if cancel.load(Ordering::Relaxed) {
        return 1;
    }
    let mut y0 = 0;
    while y0 < height {
        if cancel.load(Ordering::Relaxed) {
            return 1;
        }
        let y1 = (y0 + BAND).min(height);
        let ya = (y0 - FINE).max(0);
        let yb = (y1 + FINE).min(height);
        let n = yb - ya;
        let rows = Taps::new(height, h, ya, yb);
        if !rows.ok() {
            return -2;
        }
        for r in 0..n {
            let a0 = &alpha[rows.i0[r as usize] as usize * w as usize..];
            let a1 = &alpha[rows.i1[r as usize] as usize * w as usize..];
            let fy = rows.f[r as usize];
            let out_off = r as usize * width as usize;
            for x in 0..width {
                let v = mix(
                    a0[cols.i0[x as usize] as usize],
                    a0[cols.i1[x as usize] as usize],
                    a1[cols.i0[x as usize] as usize],
                    a1[cols.i1[x as usize] as usize],
                    cols.f[x as usize],
                    fy,
                );
                al[out_off + x as usize] = if v > 0.999 { 1.0 } else if v < 0.001 { 0.0 } else { v };
            }
        }
        let (mut ex0, mut ex1) = (width, -1i32);
        for y in y0..y1 {
            let row = &al[(y - ya) as usize * width as usize..];
            for x in 0..width {
                if edge(row[x as usize]) {
                    ex0 = ex0.min(x);
                    ex1 = ex1.max(x);
                }
            }
        }
        if ex1 >= 0 {
            let c0 = (ex0 - FINE).max(0);
            let c1 = (width - 1).min(ex1 + FINE);
            let span = ex1 - ex0 + 1;
            let wide = c1 - c0 + 1;
            let mut sums = vec![0.0f32; CHANNELS * n as usize * span as usize];
            let mut prod = vec![0.0f32; CHANNELS * wide as usize];
            for r in 0..n {
                let f0 = &fore[rows.i0[r as usize] as usize * w as usize * 3..];
                let f1 = &fore[rows.i1[r as usize] as usize * w as usize * 3..];
                let b0 = &back[rows.i0[r as usize] as usize * w as usize * 3..];
                let b1 = &back[rows.i1[r as usize] as usize * w as usize * 3..];
                let arow = &al[r as usize * width as usize..];
                let fy = rows.f[r as usize];
                for x in c0..=c1 {
                    let a = arow[x as usize];
                    let i0 = cols.i0[x as usize] as usize * 3;
                    let i1 = cols.i1[x as usize] as usize * 3;
                    let fx = cols.f[x as usize];
                    prod[(x - c0) as usize] = a;
                    for c in 0..3 {
                        prod[(1 + c) * wide as usize + (x - c0) as usize] =
                            mix(f0[i0 + c], f0[i1 + c], f1[i0 + c], f1[i1 + c], fx, fy) * a;
                        prod[(4 + c) * wide as usize + (x - c0) as usize] =
                            mix(b0[i0 + c], b0[i1 + c], b1[i0 + c], b1[i1 + c], fx, fy) * (1.0 - a);
                    }
                }
                for ch in 0..CHANNELS {
                    let p = &prod[ch * wide as usize..];
                    let out_off = (ch * n as usize + r as usize) * span as usize;
                    let mut s = 0.0f64;
                    for k in -FINE..=FINE {
                        s += p[(ex0 + k).clamp(0, width - 1) as usize - c0 as usize] as f64;
                    }
                    for x in ex0..=ex1 {
                        sums[out_off + (x - ex0) as usize] = (s / (2 * FINE + 1) as f64) as f32;
                        s += p[(x + FINE + 1).clamp(0, c1) as usize - c0 as usize] as f64
                            - p[(x - FINE).clamp(0, width - 1) as usize - c0 as usize] as f64;
                    }
                }
            }
            for y in y0..y1 {
                let arow = &al[(y - ya) as usize * width as usize..];
                let px_off = y as usize * stride;
                for x in ex0..=ex1 {
                    let a = arow[x as usize];
                    if !edge(a) {
                        continue;
                    }
                    let mut s = [0.0f32; CHANNELS];
                    for ch in 0..CHANNELS {
                        let mut t = 0.0f64;
                        for k in -FINE..=FINE {
                            let ry = (y + k).clamp(0, height - 1);
                            t += sums[(ch * n as usize + (ry - ya) as usize) * span as usize + (x - ex0) as usize] as f64;
                        }
                        s[ch] = (t / (2 * FINE + 1) as f64) as f32;
                    }
                    let p = px_off + x as usize * 4;
                    for c in 0..3 {
                        let f = s[1 + c] / (s[0] + 1e-5);
                        let b = s[4 + c] / ((1.0 - s[0]) + 1e-5);
                        let e = rgba[p + c] as f32 / 255.0 - a * f - (1.0 - a) * b;
                        rgba[p + c] = byte((f + a * e).clamp(0.0, 1.0));
                    }
                }
            }
        }
        for y in y0..y1 {
            let arow = &al[(y - ya) as usize * width as usize..];
            let mut p = y as usize * stride + 3;
            for x in 0..width {
                let a = byte(arow[x as usize]) as i32;
                let cur = rgba[p] as i32;
                rgba[p] = if cur == 255 { a as u8 } else { ((a * cur + 127) / 255) as u8 };
                p += 4;
            }
        }
        y0 += BAND;
    }
    0
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn letterbox_cases() {
        assert_eq!(letterbox(100, 50, 256), Letterbox { left: 0, top: 64, width: 256, height: 128 });
        assert_eq!(letterbox(50, 100, 256).left, 64);
    }

    #[test]
    fn unpremultiply_round_trip_edges() {
        let mut px = vec![128u8, 64, 255, 128, 10, 20, 30, 0, 5, 5, 5, 255];
        unpremultiply(&mut px, 12, 3, 1);
        assert_eq!(px[0], 255);
        assert_eq!(px[1], 128);
        assert_eq!(px[3], 128);
        assert_eq!(px[4], 0);
        assert_eq!(px[8], 5);
    }

    #[test]
    fn clean_and_refine_run() {
        let mut alpha = vec![0.0f32; 8 * 8];
        alpha[3 * 8 + 3] = 0.9;
        alpha[3 * 8 + 4] = 0.05;
        clean(&mut alpha, 8, 8);
        let mut rgba = vec![200u8; 8 * 8 * 4];
        for i in (3..rgba.len()).step_by(4) {
            rgba[i] = 255;
        }
        let cancel = AtomicBool::new(false);
        let a2 = vec![0.5f32; 4 * 4];
        assert_eq!(refine(&mut rgba, 32, 8, 8, &a2, 4, 4, &cancel), 0);
        let cancelled = AtomicBool::new(true);
        assert_eq!(refine(&mut rgba, 32, 8, 8, &a2, 4, 4, &cancelled), 1);
    }
}

/// C ABI entry used by the C++ engine (`ai_jni` background removal): the
/// engine `dlopen`s `libruschtt_core.so` and falls back to its own C++
/// `refine` when this symbol is unavailable. Signatures mirror
/// `shared/cpp/cutout.h` exactly (POD + `&AtomicBool`).
#[no_mangle]
pub extern "C" fn ruschtt_cutout_refine(
    rgba: *mut u8,
    stride: usize,
    width: i32,
    height: i32,
    alpha: *const f32,
    w: i32,
    h: i32,
    cancel: *const AtomicBool,
) -> i32 {
    if rgba.is_null() || alpha.is_null() || width <= 0 || height <= 0 || w <= 0 || h <= 0 {
        return -2;
    }
    static NEVER: AtomicBool = AtomicBool::new(false);
    let cancel_ref = if cancel.is_null() { &NEVER } else { unsafe { &*cancel } };
    let len = (height as usize - 1) * stride + width as usize * 4;
    let img = unsafe { std::slice::from_raw_parts_mut(rgba, len) };
    let alpha_slice = unsafe { std::slice::from_raw_parts(alpha, w as usize * h as usize) };
    refine(img, stride, width, height, alpha_slice, w, h, cancel_ref)
}
