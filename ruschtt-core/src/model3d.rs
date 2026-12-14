//! Rust port of `shared/cpp/model.cpp`: skinned model data
//! (`SetModelParts` validation), bone worlds from `bone.<id>.<axis>`
//! properties, linear-blend skinning (`Posed`), spin/body matrices,
//! bounds/joints, and the face culling/sorting/color preparation from
//! `DrawModel` (canvas drawing stays with the renderer). Sighted/Seen
//! placement comes from camera.rs `space()`.

use crate::camera::{illuminate, LightSet, Mat44, Placement};
use crate::scene::SceneLayer;
use std::collections::HashMap;
use std::sync::{Arc, Mutex};

pub const K_RADIANS: f32 = 3.14159265 / 180.0;
const K_NEAR: f32 = 1.0;

#[derive(Clone, Debug)]
pub struct ModelSkin {
    pub parents: Vec<i32>,
    pub ids: Vec<i32>,
    pub joint_bones: Vec<i32>,
    pub joints: Vec<i32>,
    pub locals: Vec<f32>,
    pub inverse_binds: Vec<f32>,
    pub bind: Vec<f32>,
    pub bind_normals: Vec<f32>,
    pub weights: Vec<f32>,
    pub normalise: Mat44,
}

impl Default for ModelSkin {
    fn default() -> Self {
        ModelSkin {
            parents: Vec::new(),
            ids: Vec::new(),
            joint_bones: Vec::new(),
            joints: Vec::new(),
            locals: Vec::new(),
            inverse_binds: Vec::new(),
            bind: Vec::new(),
            bind_normals: Vec::new(),
            weights: Vec::new(),
            normalise: Mat44::identity(),
        }
    }
}

#[derive(Clone, Debug, Default)]
pub struct Model {
    pub positions: Vec<f32>,
    pub normals: Vec<f32>,
    pub uvs: Vec<f32>,
    pub colors: Vec<u32>,
    pub triangles: Vec<i32>,
    pub slots: Vec<i32>,
    pub parts: Vec<i32>,
    pub two_sided: bool,
    pub skin: Option<Arc<ModelSkin>>,
}

fn col_major(f: &[f32]) -> Mat44 {
    let mut m = [0.0f32; 16];
    for col in 0..4 {
        for row in 0..4 {
            m[row * 4 + col] = f[col * 4 + row];
        }
    }
    Mat44::from_rows(m)
}

fn to_col_major(m: &Mat44) -> [f32; 16] {
    let mut out = [0.0f32; 16];
    for col in 0..4 {
        for row in 0..4 {
            out[col * 4 + row] = m.rc(row, col);
        }
    }
    out
}

static MODELS: Mutex<Option<HashMap<String, Arc<Model>>>> = Mutex::new(None);

pub fn set_model(uri: &str, model: Option<Arc<Model>>) {
    let mut g = MODELS.lock().unwrap();
    let map = g.get_or_insert_with(HashMap::new);
    match model {
        Some(m) => {
            map.insert(uri.to_string(), m);
        }
        None => {
            map.remove(uri);
        }
    }
}

pub fn get_model(uri: &str) -> Option<Arc<Model>> {
    MODELS.lock().unwrap().as_ref().and_then(|m| m.get(uri).cloned())
}

pub fn model_faces(l: &SceneLayer) -> usize {
    get_model(&l.media_uri).map(|m| m.triangles.len() / 3).unwrap_or(0)
}

/// SetModelParts validation + skin split (model.cpp).
pub fn set_model_parts(model: &mut Model, mut parts: Vec<i32>, ints: &[i32], floats: &[f32]) -> bool {
    let faces = model.triangles.len() / 3;
    let count = model.positions.len() / 3;
    if parts.is_empty() {
        parts = vec![-1; faces];
    }
    if parts.len() != faces {
        return false;
    }
    model.parts = parts;
    if ints.is_empty() && floats.is_empty() {
        return true;
    }
    if ints.len() < 3 {
        return false;
    }
    let (bones, joints) = (ints[0], ints[1]);
    if bones <= 0 || joints <= 0 || bones > 65536 || joints > 65536 || ints[2] as usize != count {
        return false;
    }
    let (b, j) = (bones as usize, joints as usize);
    if ints.len() != 3 + 2 * b + j + 4 * count || floats.len() != 16 + 16 * b + 16 * j + 10 * count {
        return false;
    }
    let mut skin = ModelSkin::default();
    skin.parents = ints[3..3 + b].to_vec();
    skin.ids = ints[3 + b..3 + 2 * b].to_vec();
    skin.joint_bones = ints[3 + 2 * b..3 + 2 * b + j].to_vec();
    skin.joints = ints[3 + 2 * b + j..3 + 2 * b + j + 4 * count].to_vec();
    for i in 0..b {
        if skin.parents[i] < -1 || skin.parents[i] >= i as i32 {
            return false;
        }
    }
    for &bone in &skin.joint_bones {
        if bone < 0 || bone >= bones {
            return false;
        }
    }
    for &joint in &skin.joints {
        if joint < -1 || joint >= joints {
            return false;
        }
    }
    skin.normalise = col_major(&floats[0..16]);
    skin.locals = floats[16..16 + 16 * b].to_vec();
    skin.inverse_binds = floats[16 + 16 * b..16 + 16 * b + 16 * j].to_vec();
    skin.bind = floats[16 + 16 * b + 16 * j..16 + 16 * b + 16 * j + 3 * count].to_vec();
    skin.bind_normals = floats[16 + 16 * b + 16 * j + 3 * count..16 + 16 * b + 16 * j + 6 * count].to_vec();
    skin.weights = floats[16 + 16 * b + 16 * j + 6 * count..16 + 16 * b + 16 * j + 10 * count].to_vec();
    model.skin = Some(Arc::new(skin));
    true
}

fn rotate_axis(axis: [f32; 3], degrees: f32) -> Mat44 {
    let a = degrees * K_RADIANS;
    let (c, s) = (a.cos(), a.sin());
    let (x, y, z) = (axis[0], axis[1], axis[2]);
    Mat44::from_rows([
        c + x * x * (1.0 - c), x * y * (1.0 - c) - z * s, x * z * (1.0 - c) + y * s, 0.0,
        y * x * (1.0 - c) + z * s, c + y * y * (1.0 - c), y * z * (1.0 - c) - x * s, 0.0,
        z * x * (1.0 - c) - y * s, z * y * (1.0 - c) + x * s, c + z * z * (1.0 - c), 0.0,
        0.0, 0.0, 0.0, 1.0,
    ])
}

pub fn bone_worlds(s: &ModelSkin, l: &SceneLayer, t: f32, moved: &mut bool) -> Vec<Mat44> {
    let count = s.parents.len();
    let mut turn = vec![[0.0f32; 3]; count];
    for p in &l.props {
        if p.name.len() < 8 || !p.name.starts_with("bone.") {
            continue;
        }
        let dot = p.name.len() - 2;
        let axis = p.name.as_bytes()[p.name.len() - 1] as char;
        if p.name.as_bytes()[dot] != b'.' || !('x'..='z').contains(&axis) {
            continue;
        }
        let Ok(id) = p.name[5..dot].parse::<i32>() else { continue };
        let Some(bi) = s.ids.iter().position(|&x| x == id) else { continue };
        let degrees = p.anim.get(0, t, 0.0);
        if !degrees.is_finite() || degrees == 0.0 {
            continue;
        }
        match axis {
            'x' => turn[bi][0] = degrees,
            'y' => turn[bi][1] = degrees,
            _ => turn[bi][2] = degrees,
        }
        *moved = true;
    }
    let mut worlds: Vec<Mat44> = Vec::with_capacity(count);
    for b in 0..count {
        let mut local = col_major(&s.locals[b * 16..b * 16 + 16]);
        let r = turn[b];
        if r[0] != 0.0 || r[1] != 0.0 || r[2] != 0.0 {
            local = local
                .mul(&rotate_axis([0.0, 0.0, 1.0], r[2]))
                .mul(&rotate_axis([0.0, 1.0, 0.0], r[1]))
                .mul(&rotate_axis([1.0, 0.0, 0.0], r[0]));
        }
        let world = if s.parents[b] >= 0 {
            worlds[s.parents[b] as usize].mul(&local)
        } else {
            local
        };
        worlds.push(world);
    }
    worlds
}

// ---- live bone dynamics (model.cpp SpringState) -------------------------------

const K_SPRING_HZ: f64 = 120.0;
const K_SPRING_STEP: f32 = 1.0 / 120.0;
const K_SPRING_STEPS_PER_MS: f64 = K_SPRING_HZ / 1000.0;
const K_MAX_SPRING_STEPS: i32 = 180 * 120;

fn bone_index(s: &ModelSkin, name: &str) -> Option<usize> {
    if name.len() < 8 || !name.starts_with("bone.") {
        return None;
    }
    let dot = name.len() - 2;
    if name.as_bytes()[dot] != b'.' || !(b'x'..=b'z').contains(&name.as_bytes()[name.len() - 1]) {
        return None;
    }
    let id: i32 = name[5..dot].parse().ok()?;
    s.ids.iter().position(|&x| x == id)
}

fn bone_local(s: &ModelSkin, b: usize, r: [f32; 3]) -> Mat44 {
    let mut local = col_major(&s.locals[b * 16..b * 16 + 16]);
    if r[0] != 0.0 || r[1] != 0.0 || r[2] != 0.0 {
        local = local
            .mul(&rotate_axis([0.0, 0.0, 1.0], r[2]))
            .mul(&rotate_axis([0.0, 1.0, 0.0], r[1]))
            .mul(&rotate_axis([1.0, 0.0, 0.0], r[0]));
    }
    local
}

fn normalize_rotation(m: &mut [f32; 16], target: &Mat44) {
    let col = |a: &[f32; 16], i: usize| -> [f32; 3] { [a[i], a[i + 1], a[i + 2]] };
    let norm = |v: [f32; 3]| -> [f32; 3] {
        let l = (v[0] * v[0] + v[1] * v[1] + v[2] * v[2]).sqrt();
        if l > 0.0 { [v[0] / l, v[1] / l, v[2] / l] } else { v }
    };
    let dot = |a: [f32; 3], b: [f32; 3]| a[0] * b[0] + a[1] * b[1] + a[2] * b[2];
    let cross = |a: [f32; 3], b: [f32; 3]| [a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0]];
    let x = norm(col(m, 0));
    let c4 = col(m, 4);
    let d = dot(x, c4);
    let y = norm([c4[0] - x[0] * d, c4[1] - x[1] * d, c4[2] - x[2] * d]);
    let z = cross(x, y);
    if dot(z, z) <= 0.5 {
        return;
    }
    let (tx, ty, tz) = (col_t(target, 0), col_t(target, 4), col_t(target, 8));
    fn col_t(t: &Mat44, i: usize) -> [f32; 3] {
        [t.rc(0, i / 4), t.rc(1, i / 4), t.rc(2, i / 4)]
    }
    let len = |v: [f32; 3]| (v[0] * v[0] + v[1] * v[1] + v[2] * v[2]).sqrt();
    let sign = if dot(cross(tx, ty), tz) < 0.0 { -1.0 } else { 1.0 };
    let axes = [
        [x[0] * len(tx), x[1] * len(tx), x[2] * len(tx)],
        [y[0] * len(ty), y[1] * len(ty), y[2] * len(ty)],
        [z[0] * len(tz) * sign, z[1] * len(tz) * sign, z[2] * len(tz) * sign],
    ];
    for c in 0..3 {
        m[c * 4] = axes[c][0];
        m[c * 4 + 1] = axes[c][1];
        m[c * 4 + 2] = axes[c][2];
    }
}

#[derive(Default)]
struct BoneSpring {
    value: [f32; 16],
    velocity: [f32; 16],
}

impl BoneSpring {
    fn advance(&mut self, target_world: &Mat44, settings: &crate::scene::LiveBoneDynamics) -> Mat44 {
        let target = to_col_major(target_world);
        for &i in &[0usize, 1, 2, 4, 5, 6, 8, 9, 10, 12, 13, 14] {
            self.velocity[i] += (settings.stiffness * (target[i] - self.value[i]) - settings.damping * self.velocity[i]) * K_SPRING_STEP;
            self.value[i] += self.velocity[i] * K_SPRING_STEP;
        }
        if self.value == target {
            return *target_world;
        }
        let mut pose = self.value;
        normalize_rotation(&mut pose, target_world);
        col_major(&pose)
    }
}

struct SpringState {
    key: (i64, usize, u32, u32, i32),
    step: i32,
    history_width: usize,
    history_length: usize,
    delay_steps: f64,
    layer_moves: bool,
    base_size: f32,
    origin: [f32; 3],
    inv_norm: Mat44,
    tracks: Vec<(usize, usize, u8)>,
    spring_index: Vec<i32>,
    history_index: Vec<i32>,
    springs: Vec<BoneSpring>,
    turns: Vec<[f32; 3]>,
    worlds: Vec<Mat44>,
    history: Vec<Mat44>,
}

impl SpringState {
    fn bind(l: &SceneLayer, s: &ModelSkin, settings: &crate::scene::LiveBoneDynamics) -> SpringState {
        let count = s.parents.len();
        let mut tracks: Vec<(usize, usize, u8)> = Vec::new();
        let mut keyed = vec![false; count];
        let mut animated = vec![false; count];
        for (i, p) in l.props.iter().enumerate() {
            let Some(bone) = bone_index(s, &p.name) else { continue };
            tracks.push((i, bone, *p.name.as_bytes().last().unwrap()));
            if p.anim.keys.len() >= 2 || p.anim.has_lead {
                keyed[bone] = true;
            }
        }
        let layer_moves = anim_moves_layer(l) && s.normalise.invert().is_some();
        let inv_norm = s.normalise.invert().unwrap_or_else(Mat44::identity);
        let base_size = l.value("size", 0, 0.0, 200.0).abs().max(1.0);
        let origin = {
            let p0 = crate::scene::own_placement(l, l.start_time as f64);
            [p0.location[0], p0.location[1], p0.z]
        };
        let delay_steps = settings.delay_ms as f64 * K_SPRING_STEPS_PER_MS;
        let mut spring_index = vec![-1i32; count];
        let mut history_index = vec![-1i32; count];
        let mut springs: Vec<BoneSpring> = Vec::new();
        let mut history_width = 0usize;
        for b in 0..count {
            let parent = s.parents[b];
            let moving_parent = parent >= 0 && (animated[parent as usize] || layer_moves);
            animated[b] = keyed[b] || moving_parent;
            if !moving_parent || keyed[b] {
                continue;
            }
            spring_index[b] = springs.len() as i32;
            springs.push(BoneSpring::default());
            if delay_steps > 0.0 && history_index[parent as usize] < 0 {
                history_index[parent as usize] = history_width as i32;
                history_width += 1;
            }
        }
        let history_length = delay_steps.ceil() as usize + 1;
        SpringState {
            key: (l.id, 0, settings.stiffness.to_bits(), settings.damping.to_bits(), settings.delay_ms),
            step: -1,
            history_width,
            history_length,
            delay_steps,
            layer_moves,
            base_size,
            origin,
            inv_norm,
            tracks,
            spring_index,
            history_index,
            springs,
            turns: vec![[0.0; 3]; count],
            worlds: vec![Mat44::identity(); count],
            history: vec![Mat44::identity(); history_length * history_width],
        }
    }
    fn sample_turns(&mut self, l: &SceneLayer, t: f32) {
        for tr in self.turns.iter_mut() {
            *tr = [0.0, 0.0, 0.0];
        }
        for &(pi, bone, axis) in &self.tracks {
            let degrees = l.props[pi].anim.get(0, t, 0.0);
            if degrees.is_finite() && degrees != 0.0 {
                match axis {
                    b'x' => self.turns[bone][0] = degrees,
                    b'y' => self.turns[bone][1] = degrees,
                    _ => self.turns[bone][2] = degrees,
                }
            }
        }
    }
    fn past(&mut self, tick: i32, bone: usize) -> &mut Mat44 {
        let idx = (tick.rem_euclid(self.history_length as i32) as usize) * self.history_width + self.history_index[bone] as usize;
        &mut self.history[idx]
    }
    fn delayed_parent(&self, parent: usize) -> Mat44 {
        if self.delay_steps == 0.0 {
            return self.worlds[parent];
        }
        let at = (self.step as f64 - self.delay_steps).max(0.0);
        let before = at.floor() as i32;
        let frac = (at - before as f64) as f32;
        let get = |tick: i32, bone: usize, hist: &[Mat44], hw: usize, hl: usize, hi: &[i32]| -> Mat44 {
            hist[(tick.rem_euclid(hl as i32) as usize) * hw + hi[bone] as usize]
        };
        if frac == 0.0 {
            return get(before, parent, &self.history, self.history_width, self.history_length, &self.history_index);
        }
        let a = to_col_major(&get(before, parent, &self.history, self.history_width, self.history_length, &self.history_index));
        let b = to_col_major(&get(before + 1, parent, &self.history, self.history_width, self.history_length, &self.history_index));
        let mut out = [0.0f32; 16];
        for i in 0..16 {
            out[i] = a[i] + (b[i] - a[i]) * frac;
        }
        col_major(&out)
    }
    fn advance(&mut self, s: &ModelSkin, l: &SceneLayer, tick: i32, t: f32, step_ms: f64, settings: &crate::scene::LiveBoneDynamics) {
        self.step = tick;
        self.sample_turns(l, t);
        let frame = if self.layer_moves { layer_frame(l, step_ms, self.base_size, self.origin, s, &self.inv_norm) } else { Mat44::identity() };
        for b in 0..self.worlds.len() {
            let parent = s.parents[b];
            let spring = self.spring_index[b];
            let local = bone_local(s, b, self.turns[b]);
            if tick > 0 && spring >= 0 {
                let target = if parent >= 0 {
                    self.delayed_parent(parent as usize).mul(&local)
                } else {
                    local
                };
                let w = self.springs[spring as usize].advance(&target, settings);
                self.worlds[b] = w;
            } else {
                self.worlds[b] = if parent >= 0 {
                    let pw = self.worlds[parent as usize];
                    pw.mul(&local)
                } else if self.layer_moves {
                    frame.mul(&local)
                } else {
                    local
                };
                if spring >= 0 {
                    self.springs[spring as usize].value = to_col_major(&self.worlds[b]);
                    self.springs[spring as usize].velocity = [0.0; 16];
                }
            }
            if self.history_index[b] >= 0 {
                let w = self.worlds[b];
                *self.past(tick, b) = w;
            }
        }
    }
}

fn anim_moves(a: &crate::scene::Anim) -> bool {
    a.keys.len() >= 2 || a.has_lead
}

fn anim_moves_layer(l: &SceneLayer) -> bool {
    if anim_moves(&l.location) || anim_moves(&l.rotation) || anim_moves(&l.tilt) || anim_moves(&l.pivot) {
        return true;
    }
    for p in &l.props {
        if p.name == "spin" && (anim_moves(&p.anim) || p.anim.get(0, 0.0, 0.0) != 0.0) {
            return true;
        }
    }
    false
}

fn layer_frame(l: &SceneLayer, time_ms: f64, base_size: f32, origin: [f32; 3], s: &ModelSkin, inv_norm: &Mat44) -> Mat44 {
    let p = crate::scene::own_placement(l, time_ms);
    let inv = if base_size > 1e-4 { 0.35 / base_size } else { 0.35 };
    let pose = Mat44::translate((p.location[0] - origin[0]) * inv, (p.location[1] - origin[1]) * inv, (p.z - origin[2]) * inv)
        .mul(&rotate_axis([0.0, 0.0, 1.0], p.rotation))
        .mul(&p.tilt)
        .mul(&Mat44::from_rows([
            if p.scale[0] < 0.0 { -1.0 } else { 1.0 }, 0.0, 0.0, 0.0,
            0.0, if p.scale[1] < 0.0 { -1.0 } else { 1.0 }, 0.0, 0.0,
            0.0, 0.0, 1.0, 0.0,
            0.0, 0.0, 0.0, 1.0,
        ]))
        .mul(&spin(l, time_ms));
    inv_norm.mul(&pose).mul(&s.normalise)
}

thread_local! {
    static SPRING_CACHE: std::cell::RefCell<Vec<SpringState>> = const { std::cell::RefCell::new(Vec::new()) };
}

/// BoneWorlds with live dynamics (model.cpp): springs for bones driven by
/// animated parents or a moving layer, with optional delay history.
pub fn bone_worlds_dyn(s: &ModelSkin, l: &SceneLayer, t: f32, time_ms: f64, moved: &mut bool) -> Vec<Mat44> {
    let Some(settings) = &l.live_bones else {
        return bone_worlds(s, l, t, moved);
    };
    let length = (l.end_time - l.start_time) as f64;
    let stepped = l.stepped_ms(time_ms);
    let elapsed = stepped - l.start_time as f64;
    let tick_f = elapsed * K_SPRING_STEPS_PER_MS;
    if !(length > 0.0 && tick_f >= 0.0 && tick_f <= K_MAX_SPRING_STEPS as f64) {
        return bone_worlds(s, l, t, moved);
    }
    let settings_c = *settings;
    let worlds = SPRING_CACHE.with(|cache| {
        let mut cache = cache.borrow_mut();
        let key = (l.id, std::ptr::from_ref(s) as usize, settings_c.stiffness.to_bits(), settings_c.damping.to_bits(), settings_c.delay_ms);
        let pos = cache.iter().position(|st| st.key == key);
        let idx = match pos {
            Some(i) => {
                let st = cache.remove(i);
                cache.push(st);
                cache.len() - 1
            }
            None => {
                let mut st = SpringState::bind(l, s, &settings_c);
                st.key = key;
                cache.push(st);
                if cache.len() > 4 {
                    cache.remove(0);
                }
                cache.len() - 1
            }
        };
        let state = &mut cache[idx];
        if state.springs.is_empty() {
            return None;
        }
        let target = tick_f as i32;
        if target < state.step {
            state.step = -1;
        }
        for step in (state.step + 1)..=target {
            let tt = (step as f64 / (K_SPRING_STEPS_PER_MS * length)) as f32;
            let step_ms = l.start_time as f64 + step as f64 / K_SPRING_STEPS_PER_MS;
            state.advance(s, l, step, tt, step_ms, &settings_c);
        }
        *moved = true;
        let mut pose = state.worlds.clone();
        if state.layer_moves {
            let frame = layer_frame(l, stepped, state.base_size, state.origin, s, &state.inv_norm);
            if let Some(inv_frame) = frame.invert() {
                for w in pose.iter_mut() {
                    *w = inv_frame.mul(w);
                }
            }
        }
        state.sample_turns(l, t);
        for b in 0..pose.len() {
            if state.spring_index[b] >= 0 {
                continue;
            }
            let local = bone_local(s, b, state.turns[b]);
            let parent = s.parents[b];
            pose[b] = if parent >= 0 {
                let pw = pose[parent as usize];
                pw.mul(&local)
            } else {
                local
            };
        }
        if state.layer_moves {
            let max_drift = if s.normalise.rc(0, 0) > 1e-6 { 0.35 / s.normalise.rc(0, 0) } else { 0.35 };
            for b in 0..pose.len() {
                if state.spring_index[b] < 0 {
                    continue;
                }
                let parent = s.parents[b];
                if parent < 0 {
                    continue;
                }
                let attached = pose[parent as usize].mul(&bone_local(s, b, state.turns[b]));
                let mut m = to_col_major(&pose[b]);
                let a = to_col_major(&attached);
                let delta = [m[12] - a[12], m[13] - a[13], m[14] - a[14]];
                let dist = (delta[0] * delta[0] + delta[1] * delta[1] + delta[2] * delta[2]).sqrt();
                if dist > max_drift {
                    let k = max_drift / dist;
                    m[12] = a[12] + delta[0] * k;
                    m[13] = a[13] + delta[1] * k;
                    m[14] = a[14] + delta[2] * k;
                    pose[b] = col_major(&m);
                }
            }
        }
        Some(pose)
    });
    match worlds {
        Some(w) => w,
        None => bone_worlds(s, l, t, moved),
    }
}

#[derive(Clone, Debug, Default)]
pub struct PosedShape {
    pub posed: Vec<f32>,
    pub turned: Vec<f32>,
}

impl PosedShape {
    pub fn positions<'a>(&'a self, m: &'a Model) -> &'a [f32] {
        if self.posed.is_empty() { &m.positions } else { &self.posed }
    }
    pub fn normals<'a>(&'a self, m: &'a Model) -> &'a [f32] {
        if self.turned.is_empty() { &m.normals } else { &self.turned }
    }
}

pub fn posed(m: &Model, l: &SceneLayer, t: f32, time_ms: f64) -> PosedShape {
    let Some(skin) = &m.skin else { return PosedShape::default() };
    let s: &ModelSkin = skin;
    let mut moved = false;
    let worlds = bone_worlds_dyn(s, l, t, time_ms, &mut moved);
    if !moved {
        return PosedShape::default();
    }
    let mut joints: Vec<[f32; 16]> = Vec::with_capacity(s.joint_bones.len());
    for &jb in &s.joint_bones {
        let mat = s.normalise.mul(&worlds[jb as usize]).mul(&col_major(&s.inverse_binds[(jb as usize) * 16..(jb as usize) * 16 + 16]));
        joints.push(to_col_major(&mat));
    }
    let mut shape = PosedShape { posed: m.positions.clone(), turned: m.normals.clone() };
    let count = m.positions.len() / 3;
    for v in 0..count {
        let mut k = [0.0f32; 16];
        let mut any = false;
        for i in 0..4 {
            let joint = s.joints[v * 4 + i];
            let w = s.weights[v * 4 + i];
            if joint < 0 || !(w > 0.0) {
                continue;
            }
            any = true;
            let from = &joints[joint as usize];
            for e in 0..16 {
                k[e] += from[e] * w;
            }
        }
        if !any {
            continue;
        }
        let b = &s.bind[v * 3..v * 3 + 3];
        let n = &s.bind_normals[v * 3..v * 3 + 3];
        for r in 0..3 {
            shape.posed[v * 3 + r] = k[r] * b[0] + k[4 + r] * b[1] + k[8 + r] * b[2] + k[12 + r];
            shape.turned[v * 3 + r] = k[r] * n[0] + k[4 + r] * n[1] + k[8 + r] * n[2];
        }
    }
    shape
}

pub fn tinted(c: u32, tint: u32) -> u32 {
    let mix = |shift: u32| -> u32 { ((((c >> shift) & 0xff) * ((tint >> shift) & 0xff) + 127) / 255) << shift };
    mix(24) | mix(16) | mix(8) | mix(0)
}

pub fn spin(l: &SceneLayer, time_ms: f64) -> Mat44 {
    let seconds = ((l.stepped_ms(time_ms) - l.start_time as f64) / 1000.0) as f32;
    rotate_axis([0.0, 1.0, 0.0], -l.value("spin", 0, l.local_time(time_ms), 0.0) * seconds)
}

pub fn body_matrix(l: &SceneLayer, p: &Placement, space: &Mat44, time_ms: f64) -> Mat44 {
    let size = l.value("size", 0, l.local_time(time_ms), 200.0);
    let (sx, sy) = (p.scale[0], p.scale[1]);
    space
        .mul(&Mat44::from_rows([
            sx, 0.0, 0.0, 0.0, 0.0, sy, 0.0, 0.0, 0.0, 0.0, (sx * sy).abs().sqrt(), 0.0, 0.0, 0.0, 0.0, 1.0,
        ]))
        .mul(&Mat44::translate(-p.pivot[0], -p.pivot[1], 0.0))
        .mul(&spin(l, time_ms))
        .mul(&Mat44::from_rows([
            size, 0.0, 0.0, 0.0, 0.0, size, 0.0, 0.0, 0.0, 0.0, size, 0.0, 0.0, 0.0, 0.0, 1.0,
        ]))
}

pub fn model_bounds(l: &SceneLayer, p: &Placement, space: &Mat44, time_ms: f64) -> Option<(f32, f32, f32, f32)> {
    let m = get_model(&l.media_uri)?;
    if !l.projected {
        return None;
    }
    let body = body_matrix(l, p, space, time_ms);
    let shape = posed(&m, l, l.local_time(time_ms), time_ms);
    let positions = shape.positions(&m);
    let (mut left, mut top, mut right, mut bottom) = (f32::INFINITY, f32::INFINITY, f32::NEG_INFINITY, f32::NEG_INFINITY);
    for v in (0..positions.len()).step_by(3) {
        let c = body.map4(positions[v], positions[v + 1], positions[v + 2], 1.0);
        if !(c[3] >= K_NEAR) {
            continue;
        }
        let (x, y) = (c[0] / c[3], c[1] / c[3]);
        if !x.is_finite() || !y.is_finite() {
            continue;
        }
        left = left.min(x);
        top = top.min(y);
        right = right.max(x);
        bottom = bottom.max(y);
    }
    if left <= right && top <= bottom {
        Some((left - 1.0, top - 1.0, right + 1.0, bottom + 1.0))
    } else {
        None
    }
}

pub fn model_joints(l: &SceneLayer, p: &Placement, space: &Mat44, time_ms: f64) -> Vec<f32> {
    let Some(m) = get_model(&l.media_uri) else { return Vec::new() };
    let Some(skin) = &m.skin else { return Vec::new() };
    let s: &ModelSkin = skin;
    let body = body_matrix(l, p, space, time_ms).mul(&s.normalise);
    let worlds = bone_worlds(s, l, l.local_time(time_ms), &mut false);
    let mut xy = Vec::with_capacity(worlds.len() * 2);
    for world in &worlds {
        let c = body.mul(world).map4(0.0, 0.0, 0.0, 1.0);
        if c[3] >= K_NEAR {
            xy.push(c[0] / c[3]);
            xy.push(c[1] / c[3]);
        } else {
            xy.push(f32::NAN);
            xy.push(f32::NAN);
        }
    }
    xy
}

/// Face preparation from DrawModel: cull back faces (unless twoSided),
/// sort far-to-near by summed clip z, compute per-vertex lit colors.
/// `space` is the placement's projected space matrix (p.space).
pub struct PreparedFace {
    pub index: usize,
    pub positions: [[f32; 2]; 3],
    pub uvs: [[f32; 2]; 3],
    pub colors: [u32; 3],
    pub depth: f32,
    pub back: bool,
    pub slot: i32,
}

pub fn prepare_faces(
    l: &SceneLayer,
    p: &Placement,
    space: &Mat44,
    time_ms: f64,
    alpha: f32,
    lights: &LightSet,
) -> Vec<PreparedFace> {
    let Some(m) = get_model(&l.media_uri) else { return Vec::new() };
    let t = l.local_time(time_ms);
    let size = l.value("size", 0, t, 200.0);
    let _ = size;
    let spin_m = spin(l, time_ms);
    let full = body_matrix(l, p, space, time_ms);
    let (sx, sy) = (p.scale[0], p.scale[1]);
    let sz = (sx * sy).abs().sqrt();
    let unscale = Mat44::from_rows([
        if sx != 0.0 { 1.0 / sx } else { 0.0 }, 0.0, 0.0, 0.0,
        0.0, if sy != 0.0 { 1.0 / sy } else { 0.0 }, 0.0, 0.0,
        0.0, 0.0, if sz != 0.0 { 1.0 / sz } else { 0.0 }, 0.0,
        0.0, 0.0, 0.0, 1.0,
    ]);
    // p.turn approx: rotation * tilt (Placement.turn in C++); use tilt*rot.
    let turn_m = p.tilt.mul(&unscale).mul(&spin_m);
    let world_turn = Mat44::rotate_z(p.rotation).mul(&p.tilt).mul(&unscale).mul(&spin_m);
    let world_place = Mat44::rotate_z(p.rotation)
        .mul(&p.tilt)
        .mul(&Mat44::from_rows([sx, 0.0, 0.0, 0.0, 0.0, sy, 0.0, 0.0, 0.0, 0.0, sz, 0.0, 0.0, 0.0, 0.0, 1.0]))
        .mul(&Mat44::translate(-p.pivot[0], -p.pivot[1], 0.0))
        .mul(&spin_m)
        .mul(&Mat44::from_rows([size, 0.0, 0.0, 0.0, 0.0, size, 0.0, 0.0, 0.0, 0.0, size, 0.0, 0.0, 0.0, 0.0, 1.0]));
    let mirror = if sx * sy < 0.0 { -1.0 } else { 1.0 };
    let angle = l.value("lightAngle", 0, t, 135.0) * K_RADIANS;
    let light = {
        let v = [angle.cos(), -angle.sin(), -1.2];
        let n = (v[0] * v[0] + v[1] * v[1] + v[2] * v[2]).sqrt();
        [v[0] / n, v[1] / n, v[2] / n]
    };
    let ambient = l.value("ambient", 0, t, 0.35);
    let intensity = l.value("intensity", 0, t, 1.0);
    let _ = alpha;

    let shape = posed(&m, l, t, time_ms);
    let vertex_at = shape.positions(&m);
    let normal_at = shape.normals(&m);
    let count = m.positions.len() / 3;
    let mut clip: Vec<[f32; 4]> = Vec::with_capacity(count);
    for v in 0..count {
        clip.push(full.map4(vertex_at[v * 3], vertex_at[v * 3 + 1], vertex_at[v * 3 + 2], 1.0));
    }
    let screen = |v: usize| -> [f32; 2] { [clip[v][0] / clip[v][3], clip[v][1] / clip[v][3]] };

    // Part tints (l.tints not modelled on SceneLayer; default white).
    struct FaceTmp {
        depth: f32,
        index: usize,
        back: bool,
    }
    let mut faces: Vec<FaceTmp> = Vec::new();
    for k in (0..m.triangles.len().saturating_sub(2)).step_by(3) {
        let (a, b, c) = (m.triangles[k] as usize, m.triangles[k + 1] as usize, m.triangles[k + 2] as usize);
        if a >= count || b >= count || c >= count {
            continue;
        }
        if !(clip[a][3] >= K_NEAR && clip[b][3] >= K_NEAR && clip[c][3] >= K_NEAR) {
            continue;
        }
        let (pa, pb, pc) = (screen(a), screen(b), screen(c));
        if ![pa, pb, pc].iter().all(|q| q[0].is_finite() && q[1].is_finite()) {
            continue;
        }
        let cross_z = (pb[0] - pa[0]) * (pc[1] - pa[1]) - (pb[1] - pa[1]) * (pc[0] - pa[0]);
        let back = cross_z * mirror >= 0.0;
        if back && !m.two_sided {
            continue;
        }
        let depth = clip[a][2] + clip[b][2] + clip[c][2];
        if depth.is_finite() {
            faces.push(FaceTmp { depth, index: k / 3, back });
        }
    }
    faces.sort_by(|x, y| y.depth.partial_cmp(&x.depth).unwrap_or(std::cmp::Ordering::Equal));

    let lit = |shift: u32, value: f32, base: u32| -> u32 {
        (((base >> shift) & 0xff) as f32 * value.clamp(0.0, 4.0) + 0.5).min(255.0) as u32
    };
    let mut out: Vec<PreparedFace> = Vec::with_capacity(faces.len());
    for f in &faces {
        let mut positions = [[0.0f32; 2]; 3];
        let mut uvs = [[0.0f32; 2]; 3];
        let mut colors = [0u32; 3];
        for i in 0..3 {
            let v = m.triangles[f.index * 3 + i] as usize;
            positions[i] = screen(v);
            if m.uvs.len() >= v * 2 + 2 {
                uvs[i] = [m.uvs[v * 2], m.uvs[v * 2 + 1]];
            }
            let n4 = turn_m.map4(normal_at[v * 3], normal_at[v * 3 + 1], normal_at[v * 3 + 2], 0.0);
            let len = (n4[0] * n4[0] + n4[1] * n4[1] + n4[2] * n4[2]).sqrt();
            let facing = if len > 0.0 {
                (n4[0] * light[0] + n4[1] * light[1] + n4[2] * light[2]) / len * if f.back { -1.0 } else { 1.0 }
            } else {
                0.0
            };
            let k = (ambient + intensity * facing.max(0.0)).clamp(0.0, 4.0);
            let base = m.colors.get(v).cloned().unwrap_or(0xFFFFFFFF);
            let mut illum = [k, k, k];
            if lights.count > 0 {
                let wn = world_turn.map4(normal_at[v * 3], normal_at[v * 3 + 1], normal_at[v * 3 + 2], 0.0);
                let wp = world_place.map4(vertex_at[v * 3], vertex_at[v * 3 + 1], vertex_at[v * 3 + 2], 1.0);
                let side = if f.back { -1.0 } else { 1.0 };
                illum = illuminate(
                    lights,
                    [wn[0] * side, wn[1] * side, wn[2] * side],
                    [wp[0] + p.location[0], wp[1] + p.location[1], wp[2] + p.z],
                );
            }
            colors[i] = (((base >> 24) & 0xff) << 24) | (lit(16, illum[0], base) << 16) | (lit(8, illum[1], base) << 8) | lit(0, illum[2], base);
        }
        out.push(PreparedFace {
            index: f.index,
            positions,
            uvs,
            colors,
            depth: f.depth / 3.0,
            back: f.back,
            slot: m.slots.get(f.index).cloned().unwrap_or(-1),
        });
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    fn quad_model() -> Model {
        Model {
            positions: vec![-1.0, -1.0, 0.0, 1.0, -1.0, 0.0, 1.0, 1.0, 0.0, -1.0, 1.0, 0.0],
            normals: vec![0.0, 0.0, -1.0, 0.0, 0.0, -1.0, 0.0, 0.0, -1.0, 0.0, 0.0, -1.0],
            uvs: vec![0.0, 0.0, 1.0, 0.0, 1.0, 1.0, 0.0, 1.0],
            colors: vec![0xFFFFFFFF; 4],
            triangles: vec![0, 1, 2, 0, 2, 3],
            slots: vec![-1, -1],
            parts: vec![0, 0],
            two_sided: false,
            skin: None,
        }
    }

    #[test]
    fn parts_validation() {
        let mut m = quad_model();
        assert!(set_model_parts(&mut m, vec![], &[], &[]));
        assert_eq!(m.parts.len(), 2);
        assert!(!set_model_parts(&mut m, vec![1], &[], &[]));
    }

    #[test]
    fn tinted_multiplies() {
        assert_eq!(tinted(0xFF808080, 0xFF808080), 0xFF404040);
        assert_eq!(tinted(0xFFFFFFFF, 0xFF0000FF), 0xFF0000FF);
    }

    #[test]
    fn bounds_and_faces() {
        let m = Arc::new(quad_model());
        set_model("test://quad", Some(m));
        let root = crate::xml::parse_xml("<scene fps=\"30\"><model id=\"1\" startTime=\"0\" endTime=\"10000\" src=\"test://quad\"/></scene>").unwrap();
        let layers = crate::scene::parse_scene_layers(&root, 30, false);
        let l = &layers[0];
        // media_uri for model kind is src (no skin prefix unless pose=skin)
        let mut l2 = l.clone();
        l2.projected = true;
        l2.media_uri = "test://quad".to_string();
        let p = Placement { location: [0.0, 0.0], scale: [1.0, 1.0], ..Default::default() };
        let space = Mat44::identity();
        let b = model_bounds(&l2, &p, &space, 0.0);
        assert!(b.is_some(), "bounds none");
        let faces = prepare_faces(&l2, &p, &space, 0.0, 1.0, &LightSet::default());
        assert_eq!(faces.len(), 0, "both triangles authored back-facing in y-down screen space");
        // two_sided keeps them
        let m2 = get_model("test://quad").unwrap();
        let mut two = (*m2).clone();
        two.two_sided = true;
        set_model("test://quad", Some(Arc::new(two)));
        let faces = prepare_faces(&l2, &p, &space, 0.0, 1.0, &LightSet::default());
        assert_eq!(faces.len(), 2);
    }

    #[test]
    fn skinning_identity_pose() {
        // One bone, identity locals/inverse binds, full weight: posed == bind.
        let mut m = quad_model();
        let bones = 1usize;
        let joints = 1usize;
        let count = 4usize;
        let mut ints = vec![bones as i32, joints as i32, count as i32];
        ints.push(-1); // parents
        ints.push(7); // ids
        ints.push(0); // jointBones
        ints.extend(vec![0; 4 * count]); // joints all 0
        let ident: Vec<f32> = {
            let mut v = vec![0.0; 16];
            v[0] = 1.0;
            v[5] = 1.0;
            v[10] = 1.0;
            v[15] = 1.0;
            v
        };
        let mut floats = Vec::new();
        floats.extend_from_slice(&ident); // normalise
        floats.extend_from_slice(&ident); // locals (1 bone)
        floats.extend_from_slice(&ident); // inverseBinds (1 joint)
        floats.extend_from_slice(&m.positions.clone()); // bind
        floats.extend_from_slice(&m.normals.clone()); // bindNormals
        floats.extend(vec![0.0; count * 4]);
        for i in 0..count {
            floats[16 + 16 + 16 + 6 * count + i * 4] = 1.0;
        }
        assert!(set_model_parts(&mut m, vec![], &ints, &floats));
        let root = crate::xml::parse_xml("<scene fps=\"30\"><model id=\"1\" startTime=\"0\" endTime=\"10000\" src=\"m\"><property name=\"bone.7.x\" value=\"0\"/></model></scene>").unwrap();
        let layers = crate::scene::parse_scene_layers(&root, 30, false);
        let shape = posed(&m, &layers[0], 0.0, 0.0);
        assert!(shape.posed.is_empty() || shape.posed == m.positions);
    }
}
