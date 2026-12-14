//! Rust port of `shared/cpp/pieces3d.{h,cpp}` mesh generation:
//! scatter3d (cube/plane/sphere/cone instancing) and fracture3d
//! (Voronoi pieces with thickness). Canvas/depth-pass drawing stays with
//! the renderer; triangles carry projected positions + uv + color.

use crate::camera::{illuminate, LightSet, Mat44};

pub const PI: f32 = 3.14159265359;
const MAX_PIECES: i64 = 20000;

#[derive(Clone, Copy, Debug, Default, PartialEq)]
pub struct V3 {
    pub x: f32,
    pub y: f32,
    pub z: f32,
}

impl V3 {
    pub fn new(x: f32, y: f32, z: f32) -> V3 {
        V3 { x, y, z }
    }
    fn add(self, b: V3) -> V3 {
        V3 { x: self.x + b.x, y: self.y + b.y, z: self.z + b.z }
    }
    fn sub(self, b: V3) -> V3 {
        V3 { x: self.x - b.x, y: self.y - b.y, z: self.z - b.z }
    }
    fn mul(self, s: f32) -> V3 {
        V3 { x: self.x * s, y: self.y * s, z: self.z * s }
    }
}

fn dot(a: V3, b: V3) -> f32 {
    a.x * b.x + a.y * b.y + a.z * b.z
}
fn cross(a: V3, b: V3) -> V3 {
    V3 { x: a.y * b.z - a.z * b.y, y: a.z * b.x - a.x * b.z, z: a.x * b.y - a.y * b.x }
}
fn unit(a: V3) -> V3 {
    let n = dot(a, a).sqrt();
    if n > 1e-6 { a.mul(1.0 / n) } else { V3 { x: 0.0, y: 0.0, z: -1.0 } }
}
fn map(m: &Mat44, v: V3) -> V3 {
    let p = m.map4(v.x, v.y, v.z, 0.0);
    V3 { x: p[0], y: p[1], z: p[2] }
}
fn rotate(axis: [f32; 3], degrees: f32) -> Mat44 {
    // Rodrigues via Mat44 elements.
    let a = degrees * PI / 180.0;
    let (c, s) = (a.cos(), a.sin());
    let (x, y, z) = (axis[0], axis[1], axis[2]);
    Mat44::from_rows([
        c + x * x * (1.0 - c), x * y * (1.0 - c) - z * s, x * z * (1.0 - c) + y * s, 0.0,
        y * x * (1.0 - c) + z * s, c + y * y * (1.0 - c), y * z * (1.0 - c) - x * s, 0.0,
        z * x * (1.0 - c) - y * s, z * y * (1.0 - c) + x * s, c + z * z * (1.0 - c), 0.0,
        0.0, 0.0, 0.0, 1.0,
    ])
}
pub fn turn(x: f32, y: f32, z: f32) -> Mat44 {
    rotate([0.0, 0.0, 1.0], z).mul(&rotate([0.0, 1.0, 0.0], y)).mul(&rotate([1.0, 0.0, 0.0], x))
}

pub fn mix(mut x: u32) -> u32 {
    x ^= x >> 16;
    x = x.wrapping_mul(0x7feb352d);
    x ^= x >> 15;
    x = x.wrapping_mul(0x846ca68b);
    x ^ (x >> 16)
}
pub fn random(seed: u32, n: u32) -> f32 {
    ((mix(seed ^ mix(n.wrapping_add(1))) >> 8) as f32) * (1.0 / 16777216.0)
}

#[derive(Clone, Copy, Debug)]
pub struct Tri {
    pub p: [[f32; 2]; 3],
    pub uv: [[f32; 2]; 3],
    pub color: [u32; 3],
    pub z: f32,
    pub zs: [f32; 3],
}

#[derive(Clone, Copy)]
struct Vertex {
    p: V3,
    uv: [f32; 2],
    color: u32,
}

pub struct Mesh {
    pub triangles: Vec<Tri>,
    pub center: [f32; 2],
    pub distance: f32,
    pub textured: bool,
    pub lens: Option<Mat44>,
    pub depth_key: f32,
}

impl Mesh {
    pub fn new(center: [f32; 2], distance: f32, textured: bool, lens: Option<Mat44>) -> Mesh {
        Mesh { triangles: Vec::new(), center, distance, textured, lens, depth_key: 0.0 }
    }
    pub fn key(&self, p: V3) -> f32 {
        match &self.lens {
            Some(l) => l.map4(p.x, p.y, p.z, 1.0)[2],
            None => p.z,
        }
    }
    pub fn project(&self, p: V3) -> Option<[f32; 2]> {
        let out = if let Some(l) = &self.lens {
            let h = l.map4(p.x, p.y, p.z, 1.0);
            if !(h[2] >= 1.0 && h[3] > 0.0) {
                return None;
            }
            [h[0] / h[3], h[1] / h[3]]
        } else {
            if p.z <= -self.distance * 0.95 {
                return None;
            }
            let s = self.distance / (self.distance + p.z);
            [self.center[0] + p.x * s, self.center[1] + p.y * s]
        };
        if out[0].is_finite() && out[1].is_finite() {
            Some(out)
        } else {
            None
        }
    }
    pub(crate) fn add(&mut self, a: Vertex, b: Vertex, c: Vertex) {
        let (Some(pa), Some(pb), Some(pc)) = (self.project(a.p), self.project(b.p), self.project(c.p)) else {
            return;
        };
        self.triangles.push(Tri {
            p: [pa, pb, pc],
            uv: [a.uv, b.uv, c.uv],
            color: [a.color, b.color, c.color],
            z: self.depth_key,
            zs: [self.key(a.p), self.key(b.p), self.key(c.p)],
        });
    }
    pub(crate) fn quad(&mut self, a: Vertex, b: Vertex, c: Vertex, d: Vertex) {
        self.add(a, b, c);
        self.add(a, c, d);
    }
    pub fn sort_back_to_front(&mut self) {
        self.triangles.sort_by(|a, b| b.z.partial_cmp(&a.z).unwrap_or(std::cmp::Ordering::Equal));
    }
}

pub fn shade(c: u32, light: f32, alpha: f32) -> u32 {
    let ch = |v: u32| (v as f32 * light).round().clamp(0.0, 255.0) as u32;
    let a = (((c >> 24) & 0xff) as f32 * alpha.clamp(0.0, 1.0)) as u32;
    (a << 24) | (ch((c >> 16) & 0xff) << 16) | (ch((c >> 8) & 0xff) << 8) | ch(c & 0xff)
}

#[derive(Clone, Copy, Default)]
pub struct PieceView {
    pub origin: V3,
    pub shift: V3,
    pub unit: f32,
    pub turn: Option<Mat44>,
    pub tilted: bool,
    pub lens: Option<Mat44>,
}

pub fn shade_with_lights(c: u32, fallback: f32, lights: &LightSet, view: &PieceView, normal: V3, position: V3, alpha: f32) -> u32 {
    if lights.count == 0 {
        return shade(c, fallback, alpha);
    }
    let offset = V3 { x: (position.x + view.shift.x) * view.unit, y: (position.y + view.shift.y) * view.unit, z: (position.z + view.shift.z) * view.unit };
    let (n, at) = match &view.turn {
        Some(t) => (map(t, normal), map(t, offset)),
        None => (normal, offset),
    };
    let lit = illuminate(lights, [n.x, n.y, n.z], [view.origin.x + at.x, view.origin.y + at.y, view.origin.z + at.z]);
    let ch = |v: u32, intensity: f32| (v as f32 * intensity).round().clamp(0.0, 255.0) as u32;
    let a = (((c >> 24) & 0xff) as f32 * alpha.clamp(0.0, 1.0)) as u32;
    (a << 24) | (ch((c >> 16) & 0xff, lit[0]) << 16) | (ch((c >> 8) & 0xff, lit[1]) << 8) | ch(c & 0xff, lit[2])
}

fn aim(view: &PieceView, light: V3) -> V3 {
    match &view.turn {
        // view.turn == identity in C++ -> no transform. Option None = identity.
        None => light,
        Some(t) => unit(map(&t.transpose(), light)),
    }
}

pub fn lighting(normal: V3, light: V3, intensity: f32, shading: f32) -> f32 {
    (1.0 - shading + shading * (0.25 + intensity * dot(unit(normal), light).max(0.0))).clamp(0.0, 1.5)
}

fn sample_pixel(pixels: &[u8], w: i32, h: i32, x: f32, y: f32, rect: (f32, f32, f32, f32)) -> u32 {
    let ix = (((x - rect.0) * w as f32 / (rect.2 - rect.0).max(1e-6)) as i32).clamp(0, (w - 1).max(0));
    let iy = (((y - rect.1) * h as f32 / (rect.3 - rect.1).max(1e-6)) as i32).clamp(0, (h - 1).max(0));
    let i = ((iy as usize * w as usize + ix as usize) * 4).min(pixels.len().saturating_sub(4));
    if pixels.len() < 4 {
        return 0;
    }
    ((pixels[i + 3] as u32) << 24) | ((pixels[i] as u32) << 16) | ((pixels[i + 1] as u32) << 8) | pixels[i + 2] as u32
}

pub type Setting<'a> = &'a dyn Fn(&str, i32, f32) -> f32;

fn val(v: Setting, name: &str, i: i32, fb: f32) -> f32 {
    let x = v(name, i, fb);
    if x.is_finite() { x } else { fb }
}

pub fn is_effect(id: &str) -> bool {
    id == "absent.scatter3d" || id == "absent.fracture3d"
}

pub fn scatter(
    mesh: &mut Mesh,
    area: (f32, f32, f32, f32),
    orientation: &Mat44,
    v: Setting,
    pixels: &[u8],
    w: i32,
    h: i32,
    lights: &LightSet,
    view: &PieceView,
) {
    let shape = (val(v, "shape", 0, 0.0).round() as i32).clamp(0, 3);
    let depth = (val(v, "depth", 0, 1.0).round() as i32).clamp(1, 16);
    let (aw, ah) = (area.2 - area.0, area.3 - area.1);
    let mut spacing = val(v, "spacing", 0, 24.0).clamp(1.0, 10000.0);
    spacing = spacing.max((aw * ah * depth as f32 / (MAX_PIECES as f32 * 0.85)).sqrt());
    let (nx, ny) = loop {
        let nx = ((aw / spacing).ceil() as i32).max(1);
        let ny = ((ah / spacing).ceil() as i32).max(1);
        if nx as i64 * ny as i64 * depth as i64 <= MAX_PIECES {
            break (nx, ny);
        }
        spacing *= 1.05;
    };
    let size = spacing * val(v, "size", 0, 0.8).clamp(0.0, 2.0) * 0.5;
    let scatter_amt = val(v, "scatter", 0, 0.0).clamp(0.0, 5000.0);
    let spin = val(v, "spin", 0, 0.0).clamp(0.0, 3600.0);
    let dz = val(v, "depthSpacing", 0, 24.0).clamp(0.0, 5000.0);
    let twist = val(v, "twist", 0, 0.0).clamp(-3600.0, 3600.0);
    let axis = (val(v, "axis", 0, 1.0).round() as i32).clamp(0, 2);
    let seed = val(v, "seed", 0, 0.0).clamp(-1000000.0, 1000000.0) as i32 as u32;
    let grid = orientation.mul(&turn(val(v, "rotX", 0, 0.0), val(v, "rotY", 0, 0.0), val(v, "rotZ", 0, 0.0)));
    let angle = val(v, "light", 0, 135.0) * PI / 180.0;
    let light = aim(view, unit(V3 { x: angle.cos(), y: -angle.sin(), z: -val(v, "lightHeight", 0, 1.0).clamp(0.0, 4.0) }));
    let intensity = val(v, "intensity", 0, 1.0).clamp(0.0, 2.0);
    let shading = val(v, "shading", 0, 0.6).clamp(0.0, 1.0);
    const FACES: [[usize; 4]; 6] = [[0, 3, 2, 1], [4, 5, 6, 7], [0, 4, 7, 3], [1, 2, 6, 5], [0, 1, 5, 4], [3, 7, 6, 2]];
    const CORNERS: [V3; 8] = [
        V3 { x: -1.0, y: -1.0, z: -1.0 },
        V3 { x: 1.0, y: -1.0, z: -1.0 },
        V3 { x: 1.0, y: 1.0, z: -1.0 },
        V3 { x: -1.0, y: 1.0, z: -1.0 },
        V3 { x: -1.0, y: -1.0, z: 1.0 },
        V3 { x: 1.0, y: -1.0, z: 1.0 },
        V3 { x: 1.0, y: 1.0, z: 1.0 },
        V3 { x: -1.0, y: 1.0, z: 1.0 },
    ];
    for z in 0..depth {
        for y in 0..ny {
            for x in 0..nx {
                let sx = area.0 + (x as f32 + 0.5) * aw / nx as f32;
                let sy = area.1 + (y as f32 + 0.5) * ah / ny as f32;
                let color = sample_pixel(pixels, w, h, sx, sy, area);
                if (color >> 24) & 0xff == 0 {
                    continue;
                }
                let index = ((z * ny + y) * nx + x) as u32;
                let mut pos = V3 {
                    x: sx - (area.0 + area.2) / 2.0,
                    y: sy - (area.1 + area.3) / 2.0,
                    z: (z as f32 - (depth - 1) as f32 * 0.5) * dz,
                };
                let across = if axis == 0 {
                    pos.x / aw.max(1.0)
                } else if axis == 1 {
                    pos.y / ah.max(1.0)
                } else if depth > 1 {
                    z as f32 / (depth - 1) as f32 - 0.5
                } else {
                    0.0
                };
                let tw = turn(
                    if axis == 0 { twist * across } else { 0.0 },
                    if axis == 1 { twist * across } else { 0.0 },
                    if axis == 2 { twist * across } else { 0.0 },
                );
                pos = map(&tw, pos);
                pos = pos.add(V3 {
                    x: (random(seed, index * 6) - 0.5) * scatter_amt * 2.0,
                    y: (random(seed, index * 6 + 1) - 0.5) * scatter_amt * 2.0,
                    z: (random(seed, index * 6 + 2) - 0.5) * scatter_amt * 2.0,
                });
                let center = map(&grid, pos);
                mesh.depth_key = mesh.key(center);
                let rot = grid.mul(&tw).mul(&turn(
                    (random(seed, index * 6 + 3) - 0.5) * 2.0 * spin,
                    (random(seed, index * 6 + 4) - 0.5) * 2.0 * spin,
                    (random(seed, index * 6 + 5) - 0.5) * 2.0 * spin,
                ));
                let vert = |p: V3, c: u32| -> Vertex { Vertex { p: center.add(map(&rot, p.mul(size))), uv: [0.0, 0.0], color: c } };
                if shape == 0 {
                    for face in FACES {
                        let a = map(&rot, CORNERS[face[0]]);
                        let b = map(&rot, CORNERS[face[1]]);
                        let c = map(&rot, CORNERS[face[2]]);
                        let n = cross(b.sub(a), c.sub(a));
                        if n.z >= 0.0 {
                            continue;
                        }
                        let lit = shade_with_lights(color, lighting(n, light, intensity, shading), lights, view, n, center, 1.0);
                        mesh.quad(
                            vert(CORNERS[face[0]], lit),
                            vert(CORNERS[face[1]], lit),
                            vert(CORNERS[face[2]], lit),
                            vert(CORNERS[face[3]], lit),
                        );
                    }
                } else if shape == 2 {
                    let normal = map(&rot, V3 { x: 0.0, y: 0.0, z: -1.0 });
                    let lit = shade_with_lights(color, lighting(normal, light, intensity, shading), lights, view, normal, center, 1.0);
                    mesh.quad(
                        vert(V3 { x: -1.0, y: -1.0, z: 0.0 }, lit),
                        vert(V3 { x: 1.0, y: -1.0, z: 0.0 }, lit),
                        vert(V3 { x: 1.0, y: 1.0, z: 0.0 }, lit),
                        vert(V3 { x: -1.0, y: 1.0, z: 0.0 }, lit),
                    );
                } else {
                    const SEGMENTS: i32 = 12;
                    let sphere = shape == 1;
                    let normal = if sphere { V3 { x: 0.0, y: 0.0, z: -1.0 } } else { map(&rot, V3 { x: 0.0, y: 0.0, z: -1.0 }) };
                    let mid_light = if sphere {
                        (lighting(V3 { x: 0.0, y: 0.0, z: -1.0 }, light, intensity, shading) + intensity * shading * 0.3).min(1.3)
                    } else {
                        lighting(normal, light, intensity, shading)
                    };
                    let mid = shade_with_lights(color, mid_light, lights, view, normal, center, 1.0);
                    for i in 0..SEGMENTS {
                        let a = 2.0 * PI * i as f32 / SEGMENTS as f32;
                        let b = 2.0 * PI * (i + 1) as f32 / SEGMENTS as f32;
                        let p = V3 { x: a.cos(), y: a.sin(), z: 0.0 };
                        let q = V3 { x: b.cos(), y: b.sin(), z: 0.0 };
                        let (cp, cq) = if sphere {
                            let np = unit(V3 { x: p.x, y: p.y, z: -0.25 });
                            let nq = unit(V3 { x: q.x, y: q.y, z: -0.25 });
                            (
                                shade_with_lights(color, lighting(np, light, intensity, shading), lights, view, np, center.add(p.mul(size)), 1.0),
                                shade_with_lights(color, lighting(nq, light, intensity, shading), lights, view, nq, center.add(q.mul(size)), 1.0),
                            )
                        } else {
                            (mid, mid)
                        };
                        if sphere {
                            let highlight = center.add(V3 { x: light.x, y: light.y, z: 0.0 }.mul(size * 0.32));
                            mesh.add(Vertex { p: highlight, uv: [0.0, 0.0], color: mid }, Vertex { p: center.add(p.mul(size)), uv: [0.0, 0.0], color: cp }, Vertex { p: center.add(q.mul(size)), uv: [0.0, 0.0], color: cq });
                        } else {
                            mesh.add(vert(V3 { x: 0.0, y: 0.0, z: 0.0 }, mid), vert(p, cp), vert(q, cq));
                        }
                    }
                }
            }
        }
    }
}

pub fn fracture(
    mesh: &mut Mesh,
    area: (f32, f32, f32, f32),
    orientation: &Mat44,
    v: Setting,
    w: i32,
    h: i32,
    lights: &LightSet,
    view: &PieceView,
) {
    let count = (val(v, "pieces", 0, 40.0).round() as i32).clamp(1, 128);
    let seed = val(v, "seed", 0, 0.0).clamp(-1000000.0, 1000000.0) as i32 as u32;
    let progress = val(v, "progress", 0, 0.0).clamp(0.0, 1.0);
    let force = val(v, "force", 0, 300.0).clamp(0.0, 5000.0);
    let spread = val(v, "spread", 0, 1.0).clamp(0.0, 1.0);
    let direction = val(v, "direction", 0, 0.0) * PI / 180.0;
    let gravity = val(v, "gravity", 0, 100.0).clamp(-5000.0, 5000.0);
    let spin = val(v, "spin", 0, 180.0).clamp(0.0, 3600.0);
    let push = val(v, "depthPush", 0, 150.0).clamp(-5000.0, 5000.0);
    let thickness = val(v, "thickness", 0, 4.0).clamp(0.0, 100.0);
    let fade = 1.0 - val(v, "fade", 0, 1.0).clamp(0.0, 1.0) * ((progress - 0.7) / 0.3).clamp(0.0, 1.0);
    let angle = val(v, "light", 0, 135.0) * PI / 180.0;
    let light = aim(view, unit(V3 { x: angle.cos(), y: -angle.sin(), z: -1.2 }));
    let intensity = val(v, "intensity", 0, 1.0).clamp(0.0, 2.0);
    let impact = [((area.0 + area.2) / 2.0) + val(v, "impact", 0, 0.0), ((area.1 + area.3) / 2.0) + val(v, "impact", 1, 0.0)];
    let (aw, ah) = (area.2 - area.0, area.3 - area.1);
    let mut sites: Vec<[f32; 2]> = Vec::with_capacity(count as usize);
    for i in 0..count {
        sites.push([area.0 + aw * random(seed, (i * 2) as u32), area.1 + ah * random(seed, (i * 2 + 1) as u32)]);
    }
    let uv = |p: [f32; 2]| -> [f32; 2] { [(p[0] - area.0) * w as f32 / aw.max(1e-6), (p[1] - area.1) * h as f32 / ah.max(1e-6)] };
    for i in 0..count {
        let mut a: Vec<[f32; 2]> = vec![[area.0, area.1], [area.2, area.1], [area.2, area.3], [area.0, area.3]];
        for j in 0..count {
            if a.len() < 3 {
                break;
            }
            if i == j {
                continue;
            }
            let normal = [sites[j as usize][0] - sites[i as usize][0], sites[j as usize][1] - sites[i as usize][1]];
            let limit = (sites[j as usize][0].powi(2) + sites[j as usize][1].powi(2) - sites[i as usize][0].powi(2) - sites[i as usize][1].powi(2)) * 0.5;
            let side = |p: [f32; 2]| p[0] * normal[0] + p[1] * normal[1] - limit;
            let mut b: Vec<[f32; 2]> = Vec::new();
            let n = a.len();
            for k in 0..n {
                let p = a[k];
                let q = a[(k + 1) % n];
                let dp = side(p);
                let dq = side(q);
                if dp <= 0.0 && b.len() < 256 {
                    b.push(p);
                }
                if (dp < 0.0 && dq > 0.0) || (dp > 0.0 && dq < 0.0) {
                    let f = dp / (dp - dq);
                    if b.len() < 256 {
                        b.push([p[0] + (q[0] - p[0]) * f, p[1] + (q[1] - p[1]) * f]);
                    }
                }
            }
            a = b;
        }
        let n = a.len();
        if n < 3 {
            continue;
        }
        let mut center = [0.0f32, 0.0f32];
        for p in &a {
            center[0] += p[0];
            center[1] += p[1];
        }
        center[0] /= n as f32;
        center[1] /= n as f32;
        let radial = unit(V3 { x: center[0] - impact[0], y: center[1] - impact[1], z: 0.0 });
        let heading = unit(radial.mul(spread).add(V3 { x: direction.cos(), y: -direction.sin(), z: 0.0 }.mul(1.0 - spread)));
        let variation = 0.6 + 0.8 * random(seed, 1000 + i as u32);
        let move_v = V3 {
            x: heading.x * force * progress * variation,
            y: heading.y * force * progress * variation + gravity * progress * progress,
            z: push * progress * variation,
        };
        let rot = orientation.mul(&turn(
            (random(seed, 2000 + (i * 3) as u32) - 0.5) * 2.0 * spin * progress,
            (random(seed, 2001 + (i * 3) as u32) - 0.5) * 2.0 * spin * progress,
            (random(seed, 2002 + (i * 3) as u32) - 0.5) * 2.0 * spin * progress,
        ));
        let origin = map(orientation, V3 { x: center[0] - (area.0 + area.2) / 2.0, y: center[1] - (area.1 + area.3) / 2.0, z: 0.0 }.add(move_v));
        mesh.depth_key = mesh.key(origin);
        let point = |p: [f32; 2], z: f32| -> V3 { origin.add(map(&rot, V3 { x: p[0] - center[0], y: p[1] - center[1], z })) };
        let normal0 = map(&rot, V3 { x: 0.0, y: 0.0, z: -1.0 });
        let normal = if normal0.z < 0.0 { normal0 } else { normal0.mul(-1.0) };
        let face_light = 1.0 + (lighting(normal, light, intensity, 0.35) - 1.0) * progress;
        let face = shade_with_lights(0xFFFFFFFF, face_light, lights, view, normal, origin, fade);
        let vertex = |p: [f32; 2], z: f32, color: u32| -> Vertex { Vertex { p: point(p, z), uv: uv(p), color } };
        if thickness > 0.0 && progress > 0.0 {
            for k in 0..n {
                let p = a[k];
                let q = a[(k + 1) % n];
                let edge = map(&rot, V3 { x: q[0] - p[0], y: q[1] - p[1], z: 0.0 });
                let side_v = cross(edge, map(&rot, V3 { x: 0.0, y: 0.0, z: 1.0 }));
                if side_v.z >= 0.0 {
                    continue;
                }
                let color = shade_with_lights(0xFFFFFFFF, lighting(side_v, light, intensity, 0.8), lights, view, side_v, origin, fade);
                mesh.quad(vertex(p, 0.0, color), vertex(q, 0.0, color), vertex(q, thickness, color), vertex(p, thickness, color));
            }
        }
        for k in 1..n - 1 {
            mesh.add(vertex(a[0], 0.0, face), vertex(a[k], 0.0, face), vertex(a[k + 1], 0.0, face));
        }
    }
}

pub fn build_mesh(
    id: &str,
    area: (f32, f32, f32, f32),
    orientation: &Mat44,
    v: Setting,
    pixels: &[u8],
    w: i32,
    h: i32,
    lights: &LightSet,
    view: &PieceView,
) -> Mesh {
    let textured = id == "absent.fracture3d";
    let perspective = if textured { 0.5 } else { val(v, "perspective", 0, 0.5).clamp(0.0, 1.0) };
    let (aw, ah) = (area.2 - area.0, area.3 - area.1);
    let distance = (aw.min(ah) * 0.5 * (2.0 + 40.0 * (1.0 - perspective).powi(3))).max(1.0);
    let lens = if view.tilted { view.lens } else { None };
    let mut mesh = Mesh::new([(area.0 + area.2) / 2.0, (area.1 + area.3) / 2.0], distance, textured, lens);
    if textured {
        fracture(&mut mesh, area, orientation, v, w, h, lights, view);
    } else {
        scatter(&mut mesh, area, orientation, v, pixels, w, h, lights, view);
    }
    mesh.sort_back_to_front();
    mesh
}

#[cfg(test)]
mod tests {
    use super::*;

    fn defaults() -> impl Fn(&str, i32, f32) -> f32 {
        |_n: &str, _i: i32, f: f32| f
    }

    #[test]
    fn scatter_cubes_produce_triangles() {
        let get = defaults();
        let px = vec![255u8; 100 * 100 * 4];
        let lights = LightSet::default();
        let view = PieceView { unit: 1.0, ..Default::default() };
        let mut mesh = Mesh::new([50.0, 50.0], 1000.0, false, None);
        scatter(&mut mesh, (0.0, 0.0, 100.0, 100.0), &Mat44::identity(), &get, &px, 100, 100, &lights, &view);
        assert!(!mesh.triangles.is_empty());
        assert!(mesh.triangles.iter().all(|t| t.p.iter().all(|p| p[0].is_finite() && p[1].is_finite())));
    }

    #[test]
    fn fracture_pieces_cover_area() {
        let get = |n: &str, i: i32, f: f32| -> f32 {
            match n {
                "pieces" => 8.0,
                "progress" => 0.5,
                _ => {
                    let _ = i;
                    f
                }
            }
        };
        let lights = LightSet::default();
        let view = PieceView { unit: 1.0, ..Default::default() };
        let mut mesh = Mesh::new([50.0, 50.0], 1000.0, true, None);
        fracture(&mut mesh, (0.0, 0.0, 100.0, 100.0), &Mat44::identity(), &get, 100, 100, &lights, &view);
        assert!(!mesh.triangles.is_empty(), "fracture produced no triangles");
        assert!(is_effect("absent.scatter3d") && is_effect("absent.fracture3d"));
    }

    #[test]
    fn deterministic_random() {
        assert_eq!(random(42, 7), random(42, 7));
        assert!(random(42, 7) >= 0.0 && random(42, 7) < 1.0);
    }
}
