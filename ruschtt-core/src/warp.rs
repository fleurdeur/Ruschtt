//! Rust port of `shared/cpp/warp.{h,cpp}`: pin-warp bending math
//! (thin-plate-style radial solve + mesh-weight fallback), path anchoring
//! helpers shared with the shape/text path code.

pub const K_MAX_PINS: usize = 32;
pub const K_MERGE_DISTANCE: f64 = 0.5;

#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Pin {
    pub x: f32,
    pub y: f32,
    pub rest_x: f32,
    pub rest_y: f32,
    pub mode: i32,
    pub rotation: f32,
    pub scale: f32,
}

impl Default for Pin {
    fn default() -> Self {
        Pin { x: 0.0, y: 0.0, rest_x: 0.0, rest_y: 0.0, mode: 0, rotation: 0.0, scale: 1.0 }
    }
}

#[derive(Clone, Copy, Debug, Default, PartialEq)]
pub struct Spot {
    pub at: f32,
    pub beyond: f32,
}

#[derive(Clone, Copy, Debug, Default, PartialEq)]
pub struct Start {
    pub at: f32,
    pub flip: bool,
}

#[derive(Clone, Debug)]
pub struct Bend {
    pub x: Vec<f64>,
    pub y: Vec<f64>,
    pub cx: Vec<f64>,
    pub cy: Vec<f64>,
    pub center_x: f64,
    pub center_y: f64,
    pub ar: f64,
    pub ai: f64,
    pub tx: f64,
    pub ty: f64,
    pub power: f64,
}

impl Default for Bend {
    fn default() -> Self {
        Bend {
            x: Vec::new(),
            y: Vec::new(),
            cx: Vec::new(),
            cy: Vec::new(),
            center_x: 0.0,
            center_y: 0.0,
            ar: 1.0,
            ai: 0.0,
            tx: 0.0,
            ty: 0.0,
            power: 0.75,
        }
    }
}

pub fn along(distance: f32, length: f32, closed: bool) -> Spot {
    if !(length > 0.0) || !distance.is_finite() {
        return Spot { at: 0.0, beyond: 0.0 };
    }
    if closed {
        let mut d = distance % length;
        if d < 0.0 {
            d += length;
        }
        return Spot { at: d.min(length), beyond: 0.0 };
    }
    if distance < 0.0 {
        return Spot { at: 0.0, beyond: distance };
    }
    if distance > length {
        return Spot { at: length, beyond: distance - length };
    }
    Spot { at: distance, beyond: 0.0 }
}

pub fn anchor(align: i32, left: f32, right: f32) -> f32 {
    if align <= 0 {
        left
    } else if align >= 2 {
        right
    } else {
        (left + right) / 2.0
    }
}

pub fn top_start(x: &[f32], y: &[f32], length: f32) -> Start {
    let n = x.len().min(y.len());
    if n < 3 || !(length > 0.0) {
        return Start::default();
    }
    let mut area = 0.0f64;
    let mut lowest = 0usize;
    for i in 0..n {
        let j = (i + 1) % n;
        area += x[i] as f64 * y[j] as f64 - x[j] as f64 * y[i] as f64;
        if y[i] < y[lowest] {
            lowest = i;
        }
    }
    let near = length * 1e-6 + 1e-4;
    let (mut c, mut s) = (0.0f64, 0.0f64);
    let mut ties = 0;
    for i in 0..n {
        if !(y[i] <= y[lowest] + near) {
            continue;
        }
        let angle = 2.0 * std::f64::consts::PI * i as f64 / n as f64;
        c += angle.cos();
        s += angle.sin();
        ties += 1;
    }
    let mut step = s.atan2(c) / (2.0 * std::f64::consts::PI) * n as f64;
    if ties == 1 {
        let before = y[(lowest + n - 1) % n];
        let at = y[lowest];
        let after = y[(lowest + 1) % n];
        let bend = before - 2.0 * at + after;
        step = lowest as f64
            + if bend > 0.0 {
                (0.5 * (before - after) / bend).clamp(-0.5, 0.5) as f64
            } else {
                0.0
            };
    }
    let turn = (step / n as f64 + 1.0) % 1.0;
    Start { at: (turn * length as f64) as f32, flip: area < 0.0 }
}

pub fn at_rest(pins: &[Pin]) -> bool {
    pins.iter().all(|p| (p.x - p.rest_x).abs() < 1e-4 && (p.y - p.rest_y).abs() < 1e-4)
}

pub fn power(falloff: f32) -> f64 {
    let a = if falloff.is_finite() { falloff as f64 } else { 1.0 }.clamp(0.1, 4.0);
    0.5 + 0.5 / (1.0 + a)
}

fn solve_linear(a: &mut Vec<f64>, b: &mut Vec<f64>, n: usize) -> bool {
    for c in 0..n {
        let mut best = c;
        for r in c + 1..n {
            if a[r * n + c].abs() > a[best * n + c].abs() {
                best = r;
            }
        }
        if !(a[best * n + c].abs() > 1e-300) {
            return false;
        }
        if best != c {
            for k in 0..n {
                a.swap(c * n + k, best * n + k);
            }
            b.swap(c, best);
        }
        for r in c + 1..n {
            let f = a[r * n + c] / a[c * n + c];
            if f == 0.0 {
                continue;
            }
            for k in c..n {
                a[r * n + k] -= f * a[c * n + k];
            }
            b[r] -= f * b[c];
        }
    }
    for c in (0..n).rev() {
        let mut s = b[c];
        for k in c + 1..n {
            s -= a[c * n + k] * b[k];
        }
        b[c] = s / a[c * n + c];
        if !b[c].is_finite() {
            return false;
        }
    }
    true
}

struct Group {
    first_x: f64,
    first_y: f64,
    x: f64,
    y: f64,
    rest_x: f64,
    rest_y: f64,
    count: i32,
}

pub fn solve(pins: &[Pin], falloff: f32) -> Bend {
    let mut bend = Bend::default();
    bend.power = power(falloff);
    let mut groups: Vec<Group> = Vec::new();
    let used = pins.len().min(K_MAX_PINS);
    for p in &pins[..used] {
        let gi = groups.iter().position(|g| {
            let dx = p.x as f64 - g.first_x;
            let dy = p.y as f64 - g.first_y;
            dx * dx + dy * dy < K_MERGE_DISTANCE * K_MERGE_DISTANCE
        });
        let gi = match gi {
            Some(i) => i,
            None => {
                groups.push(Group {
                    first_x: p.x as f64,
                    first_y: p.y as f64,
                    x: 0.0,
                    y: 0.0,
                    rest_x: 0.0,
                    rest_y: 0.0,
                    count: 0,
                });
                groups.len() - 1
            }
        };
        let g = &mut groups[gi];
        g.x += p.x as f64;
        g.y += p.y as f64;
        g.rest_x += p.rest_x as f64;
        g.rest_y += p.rest_y as f64;
        g.count += 1;
    }
    let n = groups.len();
    if n == 0 {
        return bend;
    }
    for g in &groups {
        bend.center_x += g.x / g.count as f64 / n as f64;
        bend.center_y += g.y / g.count as f64 / n as f64;
    }
    let (mut qx0, mut qy0) = (0.0, 0.0);
    let mut qx: Vec<f64> = Vec::new();
    let mut qy: Vec<f64> = Vec::new();
    for g in &groups {
        bend.x.push(g.x / g.count as f64 - bend.center_x);
        bend.y.push(g.y / g.count as f64 - bend.center_y);
        qx.push(g.rest_x / g.count as f64 - bend.center_x);
        qy.push(g.rest_y / g.count as f64 - bend.center_y);
        qx0 += (qx.last().unwrap() - bend.x.last().unwrap()) / n as f64;
        qy0 += (qy.last().unwrap() - bend.y.last().unwrap()) / n as f64;
    }
    bend.tx = qx0;
    bend.ty = qy0;
    if n == 1 {
        bend.x.clear();
        bend.y.clear();
        return bend;
    }
    let m = 2 * n + 4;
    let mut a = vec![0.0f64; m * m];
    let mut b = vec![0.0f64; m];
    for i in 0..n {
        for j in 0..n {
            let dx = bend.x[i] - bend.x[j];
            let dy = bend.y[i] - bend.y[j];
            let k = if i == j { 0.0 } else { (dx * dx + dy * dy).powf(bend.power) };
            a[2 * i * m + 2 * j] = k;
            a[(2 * i + 1) * m + 2 * j + 1] = k;
        }
        let row_x = [bend.x[i], -bend.y[i], 1.0, 0.0];
        let row_y = [bend.y[i], bend.x[i], 0.0, 1.0];
        for k in 0..4 {
            a[2 * i * m + 2 * n + k] = row_x[k];
            a[(2 * n + k) * m + 2 * i] = row_x[k];
            a[(2 * i + 1) * m + 2 * n + k] = row_y[k];
            a[(2 * n + k) * m + 2 * i + 1] = row_y[k];
        }
        b[2 * i] = qx[i];
        b[2 * i + 1] = qy[i];
    }
    if !solve_linear(&mut a, &mut b, m) {
        bend.x.clear();
        bend.y.clear();
        return bend;
    }
    for i in 0..n {
        bend.cx.push(b[2 * i]);
        bend.cy.push(b[2 * i + 1]);
    }
    bend.ar = b[2 * n];
    bend.ai = b[2 * n + 1];
    bend.tx = b[2 * n + 2];
    bend.ty = b[2 * n + 3];
    bend
}

pub fn source(bend: &Bend, x: f64, y: f64) -> (f64, f64) {
    let vx = x - bend.center_x;
    let vy = y - bend.center_y;
    let (mut sx, mut sy) = (
        bend.ar * vx - bend.ai * vy + bend.tx,
        bend.ai * vx + bend.ar * vy + bend.ty,
    );
    for i in 0..bend.cx.len() {
        let dx = bend.x[i] - vx;
        let dy = bend.y[i] - vy;
        let r = (dx * dx + dy * dy).powf(bend.power);
        sx += bend.cx[i] * r;
        sy += bend.cy[i] * r;
    }
    (sx + bend.center_x, sy + bend.center_y)
}

pub fn mesh_angles(pins: &[Pin]) -> Vec<f32> {
    let mut angles = vec![0.0f32; pins.len() * 2];
    for (i, p) in pins.iter().enumerate() {
        if p.mode == 1 {
            angles[2 * i] = -p.rotation * 0.01745329252;
            continue;
        }
        if p.mode == 2 || ((p.x - p.rest_x) as f64).hypot((p.y - p.rest_y) as f64) < 1e-4 {
            continue;
        }
        let mut best = 1e100f64;
        for (j, q) in pins.iter().enumerate() {
            if i == j {
                continue;
            }
            let rx = q.rest_x - p.rest_x;
            let ry = q.rest_y - p.rest_y;
            let dx = q.x - p.x;
            let dy = q.y - p.y;
            let r = rx as f64 * rx as f64 + ry as f64 * ry as f64;
            if r < best && r > 1e-4 && dx as f64 * dx as f64 + dy as f64 * dy as f64 > 1e-4 {
                best = r;
                angles[2 * i] = ((ry as f64).atan2(rx as f64) - (dy as f64).atan2(dx as f64)) as f32;
            }
        }
    }
    for i in 0..pins.len() {
        let a = angles[2 * i];
        angles[2 * i] = a.cos();
        angles[2 * i + 1] = a.sin();
    }
    angles
}

pub fn mesh_source(pins: &[Pin], angles: &[f32], falloff: f32, x: f64, y: f64) -> (f64, f64) {
    if pins.is_empty() {
        return (x, y);
    }
    let mut sum = 0.0;
    let (mut sx, mut sy) = (0.0, 0.0);
    let p = if falloff.is_finite() { falloff as f64 } else { 1.0 }.clamp(0.1, 4.0) * 0.5 + 0.75;
    for (i, pin) in pins.iter().enumerate() {
        let dx = x - pin.x as f64;
        let dy = y - pin.y as f64;
        let r = dx * dx + dy * dy;
        if r < 1e-12 {
            return (pin.rest_x as f64, pin.rest_y as f64);
        }
        let weight = if p == 1.25 {
            1.0 / (r * r.sqrt().sqrt())
        } else {
            1.0 / r.powf(p)
        };
        let (c, s) = (angles[2 * i] as f64, angles[2 * i + 1] as f64);
        let scale = if pin.mode == 1 { 1.0 / pin.scale as f64 } else { 1.0 };
        sx += weight * (pin.rest_x as f64 + scale * (c * dx - s * dy));
        sy += weight * (pin.rest_y as f64 + scale * (s * dx + c * dy));
        sum += weight;
    }
    (sx / sum, sy / sum)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn pin(x: f32, y: f32, rx: f32, ry: f32) -> Pin {
        Pin { x, y, rest_x: rx, rest_y: ry, ..Default::default() }
    }

    #[test]
    fn rest_maps_to_itself() {
        let pins = vec![pin(0.0, 0.0, 0.0, 0.0), pin(10.0, 0.0, 0.0, 0.0), pin(0.0, 10.0, 0.0, 10.0)];
        let b = solve(&pins, 1.0);
        for p in &pins {
            let (sx, sy) = source(&b, p.x as f64, p.y as f64);
            assert!((sx - p.rest_x as f64).abs() < 1e-6, "{sx}");
            assert!((sy - p.rest_y as f64).abs() < 1e-6, "{sy}");
        }
    }

    #[test]
    fn single_pin_translates() {
        let b = solve(&[pin(5.0, 5.0, 8.0, 9.0)], 1.0);
        let (sx, sy) = source(&b, 5.0, 5.0);
        assert!((sx - 8.0).abs() < 1e-9 && (sy - 9.0).abs() < 1e-9);
    }

    #[test]
    fn along_closed_wraps() {
        assert_eq!(along(-1.0, 10.0, true).at, 9.0);
        assert_eq!(along(11.0, 10.0, true).at, 1.0);
        assert_eq!(along(11.0, 10.0, false).beyond, 1.0);
    }

    #[test]
    fn mesh_source_at_pin_is_rest() {
        let pins = vec![pin(3.0, 4.0, 0.0, 0.0)];
        let angles = mesh_angles(&pins);
        assert_eq!(mesh_source(&pins, &angles, 1.0, 3.0, 4.0), (0.0, 0.0));
    }
}
