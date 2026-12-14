//! Rust port of the scalar/matrix core of `shared/cpp/camera.cpp`:
//! focal length, view/look projection, lens/space matrices, illumination,
//! camera-frame corners and depth helpers. Skia types are replaced by
//! plain row-major matrices with Skia's column-vector convention.
//! Scene-graph traversal (EffectivePlacement, Sight, layer splitting)
//! remains C++-side pending the scene-model port.

pub const K_DEFAULT_FOV: f32 = 60.0;
pub const K_NEAREST: f32 = 1.0;
pub const K_FOCUS_BLUR_PER_DEPTH: f32 = 0.1;
const PI_F: f32 = 3.14159265;
const DEG2RAD_F: f32 = PI_F / 180.0;

#[derive(Clone, Copy, PartialEq, Debug)]
pub struct Mat44 {
    pub m: [f32; 16], // row-major rc(r,c) = m[r*4+c]
}
impl Mat44 {
    pub fn identity() -> Mat44 {
        Mat44 {
            m: [1.0, 0.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 0.0, 1.0],
        }
    }
    pub fn from_rows(m: [f32; 16]) -> Mat44 {
        Mat44 { m }
    }
    pub fn rc(&self, r: usize, c: usize) -> f32 {
        self.m[r * 4 + c]
    }
    pub fn mul(&self, o: &Mat44) -> Mat44 {
        let mut out = [0.0f32; 16];
        for r in 0..4 {
            for c in 0..4 {
                let mut s = 0.0f32;
                for k in 0..4 {
                    s += self.m[r * 4 + k] * o.m[k * 4 + c];
                }
                out[r * 4 + c] = s;
            }
        }
        Mat44 { m: out }
    }
    pub fn map4(&self, x: f32, y: f32, z: f32, w: f32) -> [f32; 4] {
        [
            self.m[0] * x + self.m[1] * y + self.m[2] * z + self.m[3] * w,
            self.m[4] * x + self.m[5] * y + self.m[6] * z + self.m[7] * w,
            self.m[8] * x + self.m[9] * y + self.m[10] * z + self.m[11] * w,
            self.m[12] * x + self.m[13] * y + self.m[14] * z + self.m[15] * w,
        ]
    }
    pub fn transpose(&self) -> Mat44 {
        let mut out = [0.0f32; 16];
        for r in 0..4 {
            for c in 0..4 {
                out[r * 4 + c] = self.m[c * 4 + r];
            }
        }
        Mat44 { m: out }
    }
    pub fn translate(x: f32, y: f32, z: f32) -> Mat44 {
        Mat44::from_rows([1.0, 0.0, 0.0, x, 0.0, 1.0, 0.0, y, 0.0, 0.0, 1.0, z, 0.0, 0.0, 0.0, 1.0])
    }
    pub fn scale(x: f32, y: f32, z: f32) -> Mat44 {
        Mat44::from_rows([x, 0.0, 0.0, 0.0, 0.0, y, 0.0, 0.0, 0.0, 0.0, z, 0.0, 0.0, 0.0, 0.0, 1.0])
    }
    pub fn rotate_z(degrees: f32) -> Mat44 {
        let a = degrees * DEG2RAD_F;
        let (c, s) = (a.cos(), a.sin());
        Mat44::from_rows([c, -s, 0.0, 0.0, s, c, 0.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 0.0, 1.0])
    }
    pub fn is_identity(&self) -> bool {
        self.m == Mat44::identity().m
    }
}

#[derive(Clone, Copy, PartialEq, Debug)]
pub struct Mat33 {
    pub m: [f32; 9],
}
impl Mat33 {
    pub fn identity() -> Mat33 {
        Mat33 { m: [1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0] }
    }
    pub fn translate(x: f32, y: f32) -> Mat33 {
        Mat33 { m: [1.0, 0.0, x, 0.0, 1.0, y, 0.0, 0.0, 1.0] }
    }
    pub fn mul(&self, o: &Mat33) -> Mat33 {
        let mut out = [0.0f32; 9];
        for r in 0..3 {
            for c in 0..3 {
                let mut s = 0.0f32;
                for k in 0..3 {
                    s += self.m[r * 3 + k] * o.m[k * 3 + c];
                }
                out[r * 3 + c] = s;
            }
        }
        Mat33 { m: out }
    }
    pub fn map_point(&self, x: f32, y: f32) -> [f32; 2] {
        [
            self.m[0] * x + self.m[1] * y + self.m[2],
            self.m[3] * x + self.m[4] * y + self.m[5],
        ]
    }
    pub fn determinant(&self) -> f32 {
        let m = &self.m;
        m[0] * (m[4] * m[8] - m[5] * m[7]) - m[1] * (m[3] * m[8] - m[5] * m[6]) + m[2] * (m[3] * m[7] - m[4] * m[6])
    }
    pub fn is_finite(&self) -> bool {
        self.m.iter().all(|v| v.is_finite())
    }
}

pub fn rotate2d(degrees: f32, x: f32, y: f32) -> [f32; 2] {
    let a = degrees * DEG2RAD_F;
    let (c, s) = (a.cos(), a.sin());
    [x * c - y * s, x * s + y * c]
}

pub fn focal_length(width: i32, height: i32, fov: f32) -> f32 {
    let half = fov.clamp(0.1, 179.9) * 0.5 * PI_F / 180.0;
    width.max(height) as f32 / (2.0 * half.tan())
}

#[derive(Clone, Copy, Debug)]
pub struct View {
    pub eye: [f32; 2],
    pub middle: [f32; 2],
    pub eye_z: f32,
    pub rotation: f32,
    pub focal: f32,
    pub orthographic: bool,
    pub tilt: Mat44,
}

pub fn default_view(width: i32, height: i32) -> View {
    let focal = focal_length(width, height, K_DEFAULT_FOV);
    View {
        eye: [width as f32 / 2.0, height as f32 / 2.0],
        middle: [width as f32 / 2.0, height as f32 / 2.0],
        eye_z: -focal,
        rotation: 0.0,
        focal,
        orthographic: false,
        tilt: Mat44::identity(),
    }
}

#[derive(Clone, Copy, Debug)]
pub struct Placement {
    pub location: [f32; 2],
    pub pivot: [f32; 2],
    pub scale: [f32; 2],
    pub rotation: f32,
    pub z: f32,
    pub tilt: Mat44,
}
impl Default for Placement {
    fn default() -> Self {
        Placement {
            location: [0.0, 0.0],
            pivot: [0.0, 0.0],
            scale: [1.0, 1.0],
            rotation: 0.0,
            z: 0.0,
            tilt: Mat44::identity(),
        }
    }
}

#[derive(Clone, Copy, Debug)]
pub struct Seen {
    pub location: [f32; 2],
    pub scale: [f32; 2],
    pub rotation: f32,
    pub depth: f32,
    pub visible: bool,
}

pub fn look(v: &View, p: &Placement) -> Seen {
    let mut point = [p.location[0] - v.eye[0], p.location[1] - v.eye[1], p.z - v.eye_z, 0.0f32];
    if !v.tilt.is_identity() {
        let rotated = rotate2d(-v.rotation, point[0], point[1]);
        point = v.tilt.map4(rotated[0], rotated[1], point[2], 0.0);
    }
    let depth = point[2];
    let visible = depth >= K_NEAREST;
    let k = v.focal
        / if v.orthographic {
            (-v.eye_z).max(K_NEAREST)
        } else {
            depth.max(K_NEAREST)
        };
    let location = if v.tilt.is_identity() {
        let r = rotate2d(-v.rotation, point[0] * k, point[1] * k);
        [v.middle[0] + r[0], v.middle[1] + r[1]]
    } else {
        [v.middle[0] + point[0] * k, v.middle[1] + point[1] * k]
    };
    Seen {
        location,
        scale: [p.scale[0] * k, p.scale[1] * k],
        rotation: p.rotation - v.rotation,
        depth,
        visible,
    }
}

impl Mat44 {
    /// General 4x4 inverse (Gauss-Jordan); None when singular.
    pub fn invert(&self) -> Option<Mat44> {
        let mut a = [[0.0f32; 8]; 4];
        for r in 0..4 {
            for c in 0..4 {
                a[r][c] = self.rc(r, c);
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
        Some(Mat44::from_rows(out))
    }
}

pub fn lens(v: &View) -> Mat44 {
    let (mx, my, f) = (v.middle[0], v.middle[1], v.focal);
    let c = (-v.eye_z).max(K_NEAREST);
    if v.orthographic {
        Mat44::from_rows([f, 0.0, 0.0, mx * c, 0.0, f, 0.0, my * c, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 0.0, c])
    } else {
        Mat44::from_rows([f, 0.0, mx, 0.0, 0.0, f, my, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0, 0.0])
    }
}

pub fn space(v: &View, p: &Placement) -> Mat44 {
    let world = Mat44::translate(p.location[0], p.location[1], p.z)
        .mul(&Mat44::rotate_z(p.rotation))
        .mul(&p.tilt);
    let eye = v.tilt.mul(&Mat44::rotate_z(-v.rotation)).mul(&Mat44::translate(-v.eye[0], -v.eye[1], -v.eye_z));
    lens(v).mul(&eye).mul(&world)
}

pub fn depth_per_pixel_factor(v: &View, depth: f32) -> f32 {
    let d = if v.orthographic {
        (-v.eye_z).max(K_NEAREST)
    } else {
        depth.max(K_NEAREST)
    };
    d / v.focal
}

/// 2D plane matrix (the non-tilted branch of PlaneMatrix), plus the tilted
/// branch evaluated through `space`.
pub fn plane_matrix(v: &View, p: &Placement) -> Mat33 {
    if !v.tilt.is_identity() {
        let mut plane = Placement::default();
        plane.z = p.z;
        let m = space(v, &plane);
        let (x, y) = (p.location[0], p.location[1]);
        let u = m.rc(0, 0) * x + m.rc(0, 1) * y + m.rc(0, 3);
        let w = m.rc(3, 0) * x + m.rc(3, 1) * y + m.rc(3, 3);
        let s = m.rc(1, 0) * x + m.rc(1, 1) * y + m.rc(1, 3);
        if w > 0.0 {
            let a = (m.rc(0, 0) * w - u * m.rc(3, 0)) / (w * w);
            let b = (m.rc(0, 1) * w - u * m.rc(3, 1)) / (w * w);
            let c = (m.rc(1, 0) * w - s * m.rc(3, 0)) / (w * w);
            let d = (m.rc(1, 1) * w - s * m.rc(3, 1)) / (w * w);
            let local = Mat33 { m: [a, b, u / w - a * x - b * y, c, d, s / w - c * x - d * y, 0.0, 0.0, 1.0] };
            if local.is_finite() && local.determinant() != 0.0 {
                return local;
            }
        }
    }
    let depth = p.z - v.eye_z;
    let k = v.focal
        / if v.orthographic {
            (-v.eye_z).max(K_NEAREST)
        } else {
            depth.max(K_NEAREST)
        };
    // Translate(middle) * Rotate(-rotation) * Scale(k) * Translate(-eye)
    let rot = {
        let a = -v.rotation * DEG2RAD_F;
        let (c, s) = (a.cos(), a.sin());
        Mat33 { m: [c, -s, 0.0, s, c, 0.0, 0.0, 0.0, 1.0] }
    };
    let scale = Mat33 { m: [k, 0.0, 0.0, 0.0, k, 0.0, 0.0, 0.0, 1.0] };
    Mat33::translate(v.middle[0], v.middle[1])
        .mul(&rot)
        .mul(&scale)
        .mul(&Mat33::translate(-v.eye[0], -v.eye[1]))
}

#[derive(Clone, Copy, Default, Debug)]
pub struct Light {
    pub typ: i32, // 0 ambient, 1 directional, 2 point
    pub position: [f32; 3],
    pub direction: [f32; 3],
    pub color: [f32; 3],
    pub intensity: f32,
    pub falloff: f32,
}

#[derive(Clone, Copy, Debug)]
pub struct LightSet {
    pub lights: [Light; 4],
    pub count: usize,
}
impl Default for LightSet {
    fn default() -> Self {
        LightSet { lights: [Light::default(); 4], count: 0 }
    }
}
impl LightSet {
    pub fn push(&mut self, light: Light) -> bool {
        if self.count >= self.lights.len() {
            return false;
        }
        self.lights[self.count] = light;
        self.count += 1;
        true
    }
}

pub fn illuminate(lights: &LightSet, normal_in: [f32; 3], position: [f32; 3]) -> [f32; 3] {
    let mut sum = [0.0f32; 3];
    let length = (normal_in[0] * normal_in[0] + normal_in[1] * normal_in[1] + normal_in[2] * normal_in[2]).sqrt();
    if length <= 0.0 {
        return sum;
    }
    let normal = [normal_in[0] / length, normal_in[1] / length, normal_in[2] / length];
    for l in lights.lights.iter().take(lights.count) {
        let mut amount = l.intensity;
        if l.typ != 0 {
            let mut direction = l.direction;
            if l.typ == 2 {
                direction = [
                    l.position[0] - position[0],
                    l.position[1] - position[1],
                    l.position[2] - position[2],
                ];
                let distance = (direction[0] * direction[0] + direction[1] * direction[1] + direction[2] * direction[2]).sqrt();
                if distance > 0.0 {
                    direction = [direction[0] / distance, direction[1] / distance, direction[2] / distance];
                }
                let scaled = distance / 1000.0;
                amount /= 1.0 + l.falloff * scaled * scaled;
            }
            let dot = normal[0] * direction[0] + normal[1] * direction[1] + normal[2] * direction[2];
            amount *= dot.max(0.0);
        }
        sum[0] += amount * l.color[0];
        sum[1] += amount * l.color[1];
        sum[2] += amount * l.color[2];
    }
    sum
}

/// CameraFrame corners (port of the C++ ray/rect computation).
pub fn camera_frame_corners(
    location: [f32; 2],
    z: f32,
    rotation: f32,
    tilt: &Mat44,
    depth_order: bool,
    orthographic: bool,
    fov: f32,
    width: i32,
    height: i32,
) -> Option<[f32; 8]> {
    if width <= 0 || height <= 0 {
        return None;
    }
    let focal = focal_length(width, height, fov);
    let reach = if orthographic { (-z).max(K_NEAREST) } else { 1.0 } / focal;
    let identity = Mat44::identity();
    let turn = Mat44::rotate_z(rotation).mul(if depth_order { tilt } else { &identity });
    let (hw, hh) = (width as f32 * 0.5 * reach, height as f32 * 0.5 * reach);
    let offsets = [[-hw, -hh], [hw, -hh], [hw, hh], [-hw, hh]];
    let mut corners = [0.0f32; 8];
    let mut seen = true;
    for i in 0..4 {
        let side = turn.map4(offsets[i][0], offsets[i][1], if orthographic { 0.0 } else { 1.0 }, 0.0);
        let ray = if orthographic { turn.map4(0.0, 0.0, 1.0, 0.0) } else { side };
        let from = if orthographic {
            [location[0] + side[0], location[1] + side[1], z + side[2], 1.0]
        } else {
            [location[0], location[1], z, 1.0]
        };
        let t = -from[2] / ray[2];
        seen = t.is_finite() && (orthographic || t > 0.0);
        if seen {
            corners[i * 2] = from[0] + t * ray[0];
            corners[i * 2 + 1] = from[1] + t * ray[1];
        }
    }
    if seen {
        return Some(corners);
    }
    let distance = if orthographic { (-z).max(K_NEAREST) } else { -z };
    if !(distance > 0.0) {
        return None;
    }
    let side = distance / focal;
    let hw = width as f32 * 0.5 * side;
    let hh = height as f32 * 0.5 * side;
    let rect = [[-hw, -hh], [hw, -hh], [hw, hh], [-hw, hh]];
    for i in 0..4 {
        let r = rotate2d(rotation, rect[i][0], rect[i][1]);
        corners[i * 2] = location[0] + r[0];
        corners[i * 2 + 1] = location[1] + r[1];
    }
    Some(corners)
}

pub fn focus_blur_radius(depth: f32, focus_distance: f32, focus_depth: f32, strength: f32) -> f32 {
    let band = focus_depth / 2.0;
    let outside = (depth - focus_distance).abs() - band;
    strength * outside * K_FOCUS_BLUR_PER_DEPTH
}

pub fn fog_amount(depth: f32, near_z: f32, far_z: f32) -> f32 {
    if far_z > near_z {
        ((depth - near_z) / (far_z - near_z)).clamp(0.0, 1.0)
    } else if depth >= near_z {
        1.0
    } else {
        0.0
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn focal_and_default_view() {
        let f = focal_length(1920, 1080, 60.0);
        assert!((f - 1920.0 / (2.0 * (30.0f32 * PI_F / 180.0).tan())).abs() < 1e-3);
        let v = default_view(100, 50);
        assert_eq!(v.eye, [50.0, 25.0]);
        assert_eq!(v.eye_z, -v.focal);
    }

    #[test]
    fn look_identity_places_at_eye() {
        let v = default_view(100, 100);
        let seen = look(&v, &Placement::default());
        // Placement at origin: point = (-50,-50, focal) -> depth == focal, visible,
        // k=1, location = middle + rotated(-50,-50)*1 = (0,0).
        assert!(seen.visible);
        assert_eq!(seen.location, [0.0, 0.0]);
    }

    #[test]
    fn illuminate_ambient_and_directional() {
        let mut set = LightSet::default();
        set.push(Light { typ: 0, color: [1.0, 0.5, 0.25], intensity: 2.0, ..Default::default() });
        set.push(Light { typ: 1, direction: [0.0, 0.0, 1.0], color: [1.0, 1.0, 1.0], intensity: 0.5, ..Default::default() });
        let out = illuminate(&set, [0.0, 0.0, 2.0], [0.0, 0.0, 0.0]);
        assert_eq!(out, [2.5, 1.5, 1.0]);
    }

    #[test]
    fn fog_and_focus() {
        assert_eq!(fog_amount(50.0, 0.0, 100.0), 0.5);
        assert_eq!(fog_amount(50.0, 100.0, 100.0), 0.0);
        assert_eq!(focus_blur_radius(600.0, 500.0, 100.0, 0.5), 0.5 * 50.0 * 0.1);
    }
}
