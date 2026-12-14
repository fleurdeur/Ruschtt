//! Rust port of the scene data/evaluation core from
//! `shared/cpp/scene.{h,cpp}` + `styles.cpp` placement:
//! `Anim::get/steady`, `ParseValue/ParseAnim/LeadIn`, the placement-relevant
//! subset of `ParseLayer`, and `EffectivePlacement` parent composition.
//! ValueLink *resolution* (global LinkContext in the C++) is parsed but not
//! yet evaluated — `Anim::get` follows the unlinked path. Path-following
//! (movealongpath, SkPathMeasure) and sight projection are pending the
//! path/camera-scene ports; see MAP.md.

use crate::camera::{Mat33, Mat44, Placement};
use crate::xml::XmlNode;

pub const K_NO_SLOT: i32 = 0;
pub const K_LOCATION: i32 = 1;
pub const K_SCALE: i32 = 2;
pub const K_ROTATION: i32 = 3;
pub const K_OPACITY: i32 = 4;
pub const K_PIVOT: i32 = 5;
pub const K_TILT: i32 = 6;
pub const K_SKEW: i32 = 7;
pub const K_EFFECT_SLOT: i32 = 8;

pub fn slot_of(kind: &str, property: &str) -> i32 {
    if kind == "effect" {
        return K_EFFECT_SLOT;
    }
    if kind != "transform" {
        return K_NO_SLOT;
    }
    match property {
        "location" => K_LOCATION,
        "scale" => K_SCALE,
        "rotation" => K_ROTATION,
        "opacity" => K_OPACITY,
        "pivot" => K_PIVOT,
        "tilt" => K_TILT,
        "skew" => K_SKEW,
        _ => K_NO_SLOT,
    }
}

#[derive(Clone, Debug)]
pub struct ValueLink {
    pub component: i32,
    pub source_component: i32,
    pub effect: i32,
    pub slot: i32,
    pub layer: i64,
    pub kind: String,
    pub property: String,
    pub multiply: f32,
    pub add: f32,
    pub delay: f32,
    pub fallback: f32,
}

#[derive(Clone, Debug)]
pub struct AnimKeyframe {
    pub t: f32,
    pub v: Vec<f32>,
    pub easing: crate::easing::Easing,
}
impl Default for AnimKeyframe {
    fn default() -> Self {
        AnimKeyframe { t: 0.0, v: Vec::new(), easing: crate::easing::Easing::default() }
    }
}

#[derive(Clone, Debug, Default)]
pub struct Anim {
    pub value: Vec<f32>,
    pub keys: Vec<AnimKeyframe>,
    pub lead: AnimKeyframe,
    pub has_lead: bool,
    pub extend: bool,
    pub links: Vec<ValueLink>,
    /// Mirrors the C++ thread-local `gShutterAnyTime` gate for the extend branch.
    pub shutter_any_time: bool,
}

impl Anim {
    pub fn empty(&self) -> bool {
        self.value.is_empty() && self.keys.is_empty() && self.links.is_empty()
    }
    fn at(&self, v: &[f32], i: i32, fallback: f32) -> f32 {
        if i >= 0 && (i as usize) < v.len() {
            v[i as usize]
        } else {
            fallback
        }
    }
    pub fn get(&self, i: i32, t: f32, fallback: f32) -> f32 {
        // NOTE: valueLink resolution (LinkContext) is not ported yet; when
        // links exist the C++ would resolve them first. Unlinked semantics
        // below are exact.
        if self.keys.is_empty() {
            return if self.value.is_empty() { fallback } else { self.at(&self.value.clone(), i, fallback) };
        }
        if !t.is_finite() {
            return self.at(&self.keys[0].v.clone(), i, fallback);
        }
        if self.has_lead && t < self.keys[0].t {
            if t <= self.lead.t {
                return self.at(&self.lead.v.clone(), i, fallback);
            }
            let u = (t - self.lead.t) / (self.keys[0].t - self.lead.t);
            return self.at(&self.lead.v.clone(), i, fallback)
                + (self.at(&self.keys[0].v.clone(), i, fallback) - self.at(&self.lead.v.clone(), i, fallback)) * u;
        }
        if self.extend
            && self.keys.len() > 1
            && ((t < self.keys[0].t && self.keys[0].t <= 0.0) || (t > self.keys.last().unwrap().t && self.keys.last().unwrap().t >= 1.0))
            && self.shutter_any_time
        {
            let early = t < self.keys[0].t;
            let (a, b) = if early {
                (&self.keys[0], &self.keys[1])
            } else {
                (&self.keys[self.keys.len() - 2], self.keys.last().unwrap())
            };
            if b.t > a.t && matches!(b.easing.typ, crate::easing::EasingType::Linear | crate::easing::EasingType::CubicBezier) {
                let u = crate::easing::ease(&b.easing, (t - a.t) / (b.t - a.t));
                return self.at(&a.v.clone(), i, fallback)
                    + (self.at(&b.v.clone(), i, fallback) - self.at(&a.v.clone(), i, fallback)) * u;
            }
        }
        if t <= self.keys[0].t {
            return self.at(&self.keys[0].v.clone(), i, fallback);
        }
        if t >= self.keys.last().unwrap().t {
            return self.at(&self.keys.last().unwrap().v.clone(), i, fallback);
        }
        let next = self.keys.iter().position(|k| k.t > t).unwrap_or(self.keys.len() - 1);
        let b = &self.keys[next];
        let a = &self.keys[next - 1];
        let u = crate::easing::ease(&b.easing, if b.t > a.t { (t - a.t) / (b.t - a.t) } else { 0.0 });
        self.at(&a.v.clone(), i, fallback)
            + (self.at(&b.v.clone(), i, fallback) - self.at(&a.v.clone(), i, fallback)) * u
    }
    pub fn steady(&self, from: f32, to: f32) -> bool {
        if !self.links.is_empty() {
            return false;
        }
        if self.keys.is_empty() {
            return true;
        }
        if !from.is_finite() || !to.is_finite() || from > to {
            return false;
        }
        for k in 1..self.keys.len() {
            if !(self.keys[k - 1].t <= self.keys[k].t) {
                return false;
            }
        }
        let mut first = 0usize;
        let mut last = self.keys.len() - 1;
        if from > self.keys[0].t {
            while first + 1 < self.keys.len() && self.keys[first + 1].t <= from {
                first += 1;
            }
        }
        if to <= self.keys[0].t {
            last = 0;
        }
        while last > first && self.keys[last - 1].t > to {
            last -= 1;
        }
        for k in (first + 1)..=last {
            if self.keys[k].v != self.keys[first].v {
                return false;
            }
        }
        !self.has_lead || from >= self.keys[0].t || self.lead.v == self.keys[first].v
    }
}

// C strtof prefix scan (decimal/hex/inf/nan), skipping leading whitespace.
fn strtof_prefix(s: &[u8]) -> Option<(f32, usize)> {
    let mut i = 0;
    while i < s.len() && matches!(s[i], b' ' | b'\t' | b'\n' | 0x0B | 0x0C | b'\r') {
        i += 1;
    }
    let start = i;
    let lower = |b: &[u8]| b.iter().map(|c| c.to_ascii_lowercase()).collect::<Vec<u8>>();
    let rest_lower = lower(&s[i..]);
    let signed_rest = if rest_lower.starts_with(b"-") || rest_lower.starts_with(b"+") {
        &rest_lower[1..]
    } else {
        &rest_lower[..]
    };
    let neg = rest_lower.starts_with(b"-");
    if signed_rest.starts_with(b"infinity") || signed_rest.starts_with(b"inf") {
        let n = if signed_rest.starts_with(b"infinity") { 8 } else { 3 };
        return Some((if neg { f32::NEG_INFINITY } else { f32::INFINITY }, i + if neg || rest_lower.starts_with(b"+") { 1 } else { 0 } + n));
    }
    if signed_rest.starts_with(b"nan") {
        let mut n = 3;
        let after = &signed_rest[3..];
        if after.starts_with(b"(") {
            if let Some(close) = after.iter().position(|&c| c == b')') {
                n += close + 1;
            }
        }
        return Some((f32::NAN, i + if neg || rest_lower.starts_with(b"+") { 1 } else { 0 } + n));
    }
    // hex float?
    let hex_body = signed_rest.strip_prefix(b"0x").or_else(|| signed_rest.strip_prefix(b"0X"));
    if let Some(hex) = hex_body {
        let text = std::str::from_utf8(&s[start..]).ok()?;
        let mut j = i + if neg || text.starts_with('+') { 1 } else { 0 } + 2;
        let bytes = s;
        let int_start = j;
        while j < bytes.len() && (bytes[j] as char).is_ascii_hexdigit() {
            j += 1;
        }
        let int_part = &bytes[int_start..j];
        let mut frac_part: &[u8] = &[];
        if j < bytes.len() && bytes[j] == b'.' {
            j += 1;
            let fs = j;
            while j < bytes.len() && (bytes[j] as char).is_ascii_hexdigit() {
                j += 1;
            }
            frac_part = &bytes[fs..j];
        }
        if int_part.is_empty() && frac_part.is_empty() {
            return None;
        }
        let mut exp: i32 = 0;
        if j < bytes.len() && (bytes[j] == b'p' || bytes[j] == b'P') {
            j += 1;
            let mut esign = 1i32;
            if j < bytes.len() && (bytes[j] == b'+' || bytes[j] == b'-') {
                if bytes[j] == b'-' {
                    esign = -1;
                }
                j += 1;
            }
            let es = j;
            while j < bytes.len() && bytes[j].is_ascii_digit() {
                exp = exp.saturating_mul(10).saturating_add((bytes[j] - b'0') as i32);
                j += 1;
            }
            if j == es {
                j = int_start; // no digits after p: strtof stops before p
                let _ = esign;
                // rebuild without exponent part
                let mut m: f64 = 0.0;
                for &c in int_part.iter().chain(frac_part.iter()) {
                    m = m * 16.0 + (c as char).to_digit(16).unwrap() as f64;
                }
                let v = m * (exp - 4 * frac_part.len() as i32) as f64;
                let _ = v;
                let val = m * ((-(4 * frac_part.len() as i32)) as f64).exp2();
                return Some((if neg { -(val as f32) } else { val as f32 }, j));
            }
            exp *= esign;
        }
        let mut m: f64 = 0.0;
        for &c in int_part.iter().chain(frac_part.iter()) {
            m = m * 16.0 + (c as char).to_digit(16).unwrap() as f64;
        }
        let val = m * (exp - 4 * frac_part.len() as i32) as f64;
        let val = if val == 0.0 { val } else { m * ((exp - 4 * frac_part.len() as i32) as f64).exp2() };
        return Some((if neg { -(val as f32) } else { val as f32 }, j));
    }
    // decimal prefix
    let text = std::str::from_utf8(&s[i..]).ok()?;
    let bytes = text.as_bytes();
    let mut j = 0;
    if j < bytes.len() && (bytes[j] == b'+' || bytes[j] == b'-') {
        j += 1;
    }
    let ds = j;
    while j < bytes.len() && bytes[j].is_ascii_digit() {
        j += 1;
    }
    let int_len = j - ds;
    let mut frac_len = 0;
    if j < bytes.len() && bytes[j] == b'.' {
        j += 1;
        let fs = j;
        while j < bytes.len() && bytes[j].is_ascii_digit() {
            j += 1;
        }
        frac_len = j - fs;
    }
    if int_len == 0 && frac_len == 0 {
        return None;
    }
    if j < bytes.len() && (bytes[j] == b'e' || bytes[j] == b'E') {
        let save = j;
        j += 1;
        if j < bytes.len() && (bytes[j] == b'+' || bytes[j] == b'-') {
            j += 1;
        }
        let es = j;
        while j < bytes.len() && bytes[j].is_ascii_digit() {
            j += 1;
        }
        if j == es {
            j = save;
        }
    }
    let slice = &text[..j.min(text.len())];
    let v: f32 = if slice.starts_with('.') || slice.starts_with("+.") || slice.starts_with("-.") {
        format!("0{slice}").parse().ok()?
    } else {
        slice.parse().ok()?
    };
    Some((v, i + j))
}

pub fn parse_value(s: Option<&str>) -> Vec<f32> {
    let Some(s) = s else { return Vec::new() };
    if s == "true" || s == "false" {
        return vec![if s == "true" { 1.0 } else { 0.0 }];
    }
    if let Some(hex) = s.strip_prefix('#') {
        let mut v: u64 = 0;
        for c in hex.bytes() {
            match (c as char).to_digit(16) {
                Some(d) => v = v.wrapping_mul(16).wrapping_add(d as u64),
                None => break,
            }
        }
        let argb = v as u32;
        return (0..4).map(|i| (((argb >> (24 - 8 * i)) & 0xFF) as f32) / 255.0).collect();
    }
    let bytes = s.as_bytes();
    let mut out = Vec::new();
    let mut rest = bytes;
    loop {
        match strtof_prefix(rest) {
            Some((f, consumed)) => {
                out.push(f);
                rest = &rest[consumed..];
                while matches!(rest.first(), Some(b',' | b' ')) {
                    rest = &rest[1..];
                }
                if rest.is_empty() {
                    break;
                }
            }
            None => break,
        }
    }
    out
}

fn strtof_or(s: Option<&str>, fallback: f32) -> f32 {
    match s.and_then(|t| strtof_prefix(t.as_bytes())) {
        Some((v, _)) if v.is_finite() => v,
        _ => fallback,
    }
}

pub fn parse_anim(node: Option<&XmlNode>) -> Anim {
    let mut a = Anim::default();
    let Some(node) = node else { return a };
    a.value = parse_value(node.attr("value"));
    for c in node.children.iter().filter(|c| c.name == "valueLink") {
        if a.links.len() >= 3 {
            continue;
        }
        let number = |key: &str, fallback: f32| strtof_or(c.attr(key), fallback);
        let kind = c.attr("kind").unwrap_or("transform").to_string();
        let property = c.attr("property").unwrap_or("").to_string();
        a.links.push(ValueLink {
            component: number("component", 0.0).clamp(0.0, 2.0) as i32,
            source_component: number("sourceComponent", 0.0).clamp(0.0, 2.0) as i32,
            effect: number("effect", -1.0).clamp(-1.0, 10000.0) as i32,
            slot: slot_of(&kind, &property),
            layer: c.attr("layer").and_then(|t| strtoll10(t)).unwrap_or(0),
            kind,
            property,
            multiply: number("multiply", 1.0).clamp(-100000.0, 100000.0),
            add: number("add", 0.0).clamp(-1000000.0, 1000000.0),
            delay: number("delay", 0.0).clamp(-3600.0, 3600.0),
            fallback: number("fallback", 0.0),
        });
    }
    for c in node.children.iter().filter(|c| c.name == "kf") {
        let time = strtof_or(c.attr("t"), 0.0);
        if time.is_finite() {
            a.keys.push(AnimKeyframe {
                t: time,
                v: parse_value(c.attr("v")),
                easing: crate::easing::parse_easing(c.attr("e").unwrap_or("")),
            });
        }
    }
    a.keys.sort_by(|x, y| x.t.partial_cmp(&y.t).unwrap_or(std::cmp::Ordering::Equal));
    a
}

pub fn lead_in(location: &mut Anim, frame: f32) {
    let k = &location.keys;
    if k.len() < 2 || !(k[0].t > 0.0 && k[0].t < frame) || !(k[1].t > k[0].t) {
        return;
    }
    let back = 0.75f32 * k[0].t / (k[1].t - k[0].t);
    let mut lead = AnimKeyframe { t: 0.0, v: k[0].v.clone(), easing: k[0].easing.clone() };
    for i in 0..lead.v.len().min(k[1].v.len()) {
        lead.v[i] -= back * (k[1].v[i] - k[0].v[i]);
    }
    location.lead = lead;
    location.has_lead = true;
}

pub fn strtoll10(s: &str) -> Option<i64> {
    let b = s.as_bytes();
    let mut i = 0;
    while i < b.len() && matches!(b[i], b' ' | b'\t' | b'\n' | 0x0B | 0x0C | b'\r') {
        i += 1;
    }
    let neg = i < b.len() && b[i] == b'-';
    if i < b.len() && (b[i] == b'+' || b[i] == b'-') {
        i += 1;
    }
    let start = i;
    let mut v: u64 = 0;
    while i < b.len() && b[i].is_ascii_digit() {
        v = v.wrapping_mul(10).wrapping_add((b[i] - b'0') as u64);
        i += 1;
    }
    if i == start {
        return None;
    }
    Some(if neg { (v as i64).wrapping_neg() } else { v as i64 })
}

pub fn int_attr(node: &XmlNode, key: &str, fallback: i32) -> i32 {
    match node.attr(key).and_then(strtoll10) {
        Some(v) => v.clamp(i32::MIN as i64, i32::MAX as i64) as i32,
        None => fallback,
    }
}

pub fn fps_attr(node: &XmlNode) -> i32 {
    match node.attr("fps") {
        None => 30,
        Some(v) if v.is_empty() => 30,
        Some(v) => {
            // strtoll with full-consumption check
            let t = v.trim_matches(|c: char| c <= ' ');
            match t.parse::<i64>() {
                Ok(fps) if fps > 0 && fps <= i32::MAX as i64 && !t.is_empty() && t.bytes().all(|c| c.is_ascii_digit() || c == b'+' || c == b'-') => fps as i32,
                _ => 30,
            }
        }
    }
}

pub fn str_attr<'a>(node: &'a XmlNode, key: &str) -> &'a str {
    node.attr(key).unwrap_or("")
}

#[derive(Clone, Debug, Default)]
pub struct Property {
    pub name: String,
    pub typ: String,
    pub anim: Anim,
    pub text: String,
}

#[derive(Clone, Debug, Default)]
pub struct LayerEffect {
    pub id: String,
    pub hidden: bool,
    pub locally_applied: bool,
    pub to_children: bool,
    pub owner: i64,
    pub owner_start: i32,
    pub props: Vec<Property>,
}

impl LayerEffect {
    pub fn prop(&self, name: &str) -> Option<&Property> {
        self.props.iter().find(|p| p.name == name)
    }
    pub fn value(&self, name: &str, t: f32, fallback: f32) -> f32 {
        match self.prop(name) {
            Some(p) => p.anim.get(0, t, fallback),
            None => fallback,
        }
    }
}

#[derive(Clone, Debug, Default)]
pub struct CameraAnim {
    pub orthographic: bool,
    pub focus_blur: bool,
    pub fog: bool,
    pub fov: Anim,
    pub focus_strength: Anim,
    pub focus_depth: Anim,
    pub focus_distance: Anim,
    pub fog_color: Anim,
    pub fog_near: Anim,
    pub fog_far: Anim,
}

#[derive(Clone, Debug)]
pub struct SceneLayer {
    pub id: i64,
    pub noise_id: i64,
    pub kind: String,
    pub label: String,
    pub shape: String,
    pub fill_type: String,
    pub media_uri: String,
    pub media_fill_mode: String,
    pub start_time: i32,
    pub end_time: i32,
    pub hidden: bool,
    pub video: bool,
    pub force3d: bool,
    pub mix_pieces: bool,
    pub location: Anim,
    pub pivot: Anim,
    pub scale: Anim,
    pub rotation: Anim,
    pub skew: Anim,
    pub opacity: Anim,
    pub fill_color: Anim,
    pub tilt: Anim,
    pub props: Vec<Property>,
    pub effects: Vec<LayerEffect>,
    pub parent: i64,
    pub path_layer: i64,
    pub blending: String,
    pub clipping_mask: bool,
    pub steps: Anim,
    pub step_middle: bool,
    pub camera: CameraAnim,
    pub light_type: String,
    pub placed: bool,
    pub projected: bool,
    pub frame: Anim,
    // embedScene retiming scalars used by placement consumers
    pub retime_speed: f32,
    pub outline_shape: String,
    pub outline_edited: bool,
    pub premul_blend: bool,
    pub strokes: Vec<crate::drawing::FreehandStroke>,
    pub paint_strokes: Vec<crate::drawing::FreehandStroke>,
    pub brush_mask: crate::drawing::BrushMask,
    pub gradient: crate::styles::Gradient,
    pub stroke: crate::styles::StrokeStyle,
    pub borders: Vec<crate::styles::Edge>,
    pub shadow: Option<crate::styles::Edge>,
    pub text: Option<crate::textlayout::TextLayout>,
    /// embedScene children (ParseGroup).
    pub children: Vec<SceneLayer>,
    pub inner_width: i32,
    pub inner_height: i32,
    pub inner_background: u32,
    pub retime_method: String,
    pub retime_length: i32,
    pub retime_fps: f64,
    pub retime_in: i32,
    pub retime_out: i32,
    pub retime_host_fps: i32,
    pub retime_cut: i32,
    pub retime_clock: i32,
    pub media_crop: [f32; 4],
    pub sprite: Option<SpriteController>,
    pub live_bones: Option<LiveBoneDynamics>,
}

pub fn to_last_frame_middle(length: f64, fps: f64) -> f64 {
    let fps = if fps > 0.0 { fps } else { 30.0 };
    let last_frame = (length * fps / 1000.0 + 1e-9).floor();
    ((2.0 * last_frame + 1.0) * 500.0 / fps).floor()
}

/// RetimedTime from scene.cpp.
pub fn retimed_time(l: &SceneLayer, at_ms: f64) -> f64 {
    let origin = l.start_time as f64 - l.retime_cut as f64;
    let local = at_ms - origin;
    if l.retime_method == "off" {
        return local * l.retime_speed as f64;
    }
    let scene_end = to_last_frame_middle(l.retime_length.max(0) as f64, l.retime_fps);
    if l.retime_method == "blank" {
        return if local < scene_end { local.round() } else { -1.0 };
    }
    let layer_end = to_last_frame_middle(
        if l.retime_clock >= 0 { l.retime_clock as f64 } else { l.end_time as f64 - origin },
        l.retime_host_fps as f64,
    );
    let rin = (l.retime_in as f64).clamp(0.0, scene_end);
    let rout = if l.retime_out > 0 { (l.retime_out as f64).clamp(rin, scene_end) } else { scene_end };
    let outro_start = layer_end - (scene_end - rout);
    let t = if local >= outro_start {
        rout + (local - outro_start)
    } else if local < rin {
        local
    } else {
        let (into, room, middle) = (local - rin, outro_start - rin, rout - rin);
        match l.retime_method.as_str() {
            "stretch" => rin + into * middle / room.max(1e-9),
            "loop" => rin + if middle > 0.0 { into % middle } else { 0.0 },
            "loop-stretch" if middle > 0.0 => {
                let each = room / (room / middle).round().max(1.0);
                rin + (into % each) * middle / each
            }
            _ => rin + into.min(middle),
        }
    };
    t.round()
}

fn picked_time(l: &SceneLayer, frame: f32) -> f64 {
    let fps = if l.retime_fps > 0.0 { l.retime_fps } else { 30.0 };
    let count = ((l.retime_length.max(0) as f64) * fps / 1000.0 + 1e-9).floor() + 1.0;
    let f = if frame.is_finite() { (frame as f64 + 1e-4).floor() } else { 0.0 };
    let wrapped = f - count * (f / count).floor();
    ((2.0 * wrapped + 1.0) * 500.0 / fps).floor()
}

/// NestedTime from scene.cpp.
pub fn nested_time(l: &SceneLayer, time_ms: f64) -> f64 {
    if !l.frame.empty() {
        let fps = (l.retime_host_fps.max(1)) as f64;
        let ms = l.stepped_ms(time_ms).floor() as i64;
        let at = (4.0 * (((ms + 1) as f64 * fps + 999.0) / 1000.0 - 1.0) + 3.0) * 250.0 / fps;
        let t = if l.end_time > l.start_time {
            ((at - l.start_time as f64) / (l.end_time - l.start_time) as f64) as f32
        } else {
            0.0
        };
        return picked_time(l, l.frame.get(0, t, 0.0));
    }
    retimed_time(l, l.stepped_ms(time_ms))
}

impl Default for SceneLayer {
    fn default() -> Self {
        SceneLayer {
            id: 0,
            noise_id: 0,
            kind: String::new(),
            label: String::new(),
            shape: String::new(),
            fill_type: String::new(),
            media_uri: String::new(),
            media_fill_mode: String::new(),
            start_time: 0,
            end_time: 0,
            hidden: false,
            video: false,
            force3d: false,
            mix_pieces: true,
            location: Anim::default(),
            pivot: Anim::default(),
            scale: Anim::default(),
            rotation: Anim::default(),
            skew: Anim::default(),
            opacity: Anim::default(),
            fill_color: Anim::default(),
            tilt: Anim::default(),
            props: Vec::new(),
            effects: Vec::new(),
            parent: 0,
            path_layer: 0,
            blending: String::new(),
            clipping_mask: false,
            steps: Anim::default(),
            step_middle: false,
            camera: CameraAnim::default(),
            light_type: String::new(),
            placed: false,
            projected: false,
            frame: Anim::default(),
            retime_speed: 1.0,
            outline_shape: String::new(),
            outline_edited: false,
            premul_blend: false,
            strokes: Vec::new(),
            paint_strokes: Vec::new(),
            brush_mask: crate::drawing::BrushMask::default(),
            gradient: crate::styles::Gradient::default(),
            stroke: crate::styles::StrokeStyle::default(),
            borders: Vec::new(),
            shadow: None,
            text: None,
            children: Vec::new(),
            inner_width: 0,
            inner_height: 0,
            inner_background: 0,
            retime_method: "off".to_string(),
            retime_length: 0,
            retime_fps: 30.0,
            retime_in: 0,
            retime_out: 0,
            retime_host_fps: 30,
            retime_cut: 0,
            retime_clock: -1,
            media_crop: [0.0, 0.0, 1.0, 1.0],
            sprite: None,
            live_bones: None,
        }
    }
}

impl SceneLayer {
    pub fn prop(&self, name: &str) -> Option<&Property> {
        self.props.iter().find(|p| p.name == name)
    }
    pub fn effect(&self, id: &str) -> Option<&LayerEffect> {
        self.effects.iter().find(|e| !e.hidden && e.id == id)
    }
    pub fn value(&self, name: &str, i: i32, t: f32, fallback: f32) -> f32 {
        match self.prop(name) {
            Some(p) => p.anim.get(i, t, fallback),
            None => fallback,
        }
    }
    pub fn active_at(&self, time_ms: f64) -> bool {
        !self.hidden && time_ms >= self.start_time as f64 && time_ms < self.end_time as f64 + 1.0
    }
    pub fn step_rate(&self, time_ms: f64) -> f32 {
        if self.steps.empty() || self.end_time <= self.start_time {
            return 0.0;
        }
        self.steps.get(0, ((time_ms - self.start_time as f64) / (self.end_time - self.start_time) as f64) as f32, 0.0)
    }
    pub fn stepped_ms(&self, time_ms: f64) -> f64 {
        let fps = self.step_rate(time_ms) as f64;
        if fps > 0.0 {
            if self.step_middle {
                crate::frames::middle_ms(time_ms, self.start_time as f64, fps)
            } else {
                crate::frames::held_ms(time_ms, self.start_time as f64, fps)
            }
        } else {
            time_ms
        }
    }
    pub fn local_time(&self, time_ms: f64) -> f32 {
        if self.end_time > self.start_time {
            ((self.stepped_ms(time_ms) - self.start_time as f64) / (self.end_time - self.start_time) as f64) as f32
        } else {
            0.0
        }
    }
}

/// Port of scene.cpp MediaRect: fit/fill/stretch media into bounds.
pub fn media_rect(layer: &SceneLayer, bounds: (f32, f32, f32, f32), width: i32, height: i32) -> (f32, f32, f32, f32) {
    media_rect_f(layer, bounds, width as f32, height as f32)
}

pub fn media_rect_f(layer: &SceneLayer, bounds: (f32, f32, f32, f32), width: f32, height: f32) -> (f32, f32, f32, f32) {
    if layer.media_fill_mode == "stretch" || width <= 0.0 || height <= 0.0 {
        return bounds;
    }
    let (bw, bh) = (bounds.2 - bounds.0, bounds.3 - bounds.1);
    let (w0, h0) = (width.max(1e-3), height.max(1e-3));
    let (sx, sy) = (bw / w0, bh / h0);
    let scale = if layer.media_fill_mode == "fit" { sx.min(sy) } else { sx.max(sy) };
    let (w, h) = (w0 * scale, h0 * scale);
    let cx = (bounds.0 + bounds.2) / 2.0;
    let cy = (bounds.1 + bounds.3) / 2.0;
    (cx - w / 2.0, cy - h / 2.0, cx + w / 2.0, cy + h / 2.0)
}

/// MediaSourceRect: layer mediaCrop applied to source pixel dims.
pub fn media_source_rect(layer: &SceneLayer, width: i32, height: i32) -> (f32, f32, f32, f32) {
    let l = layer.media_crop[0].clamp(0.0, 1.0);
    let t = layer.media_crop[1].clamp(0.0, 1.0);
    let r = layer.media_crop[2].clamp(l, 1.0);
    let b = layer.media_crop[3].clamp(t, 1.0);
    (l * width as f32, t * height as f32, r * width as f32, b * height as f32)
}

#[derive(Clone, Copy, Debug)]
pub struct LiveBoneDynamics {
    pub stiffness: f32,
    pub damping: f32,
    pub delay_ms: i32,
}

#[derive(Clone, Debug)]
pub struct SpriteFrame {
    pub uri: String,
    pub crop: [f32; 4],
    pub has_crop: bool,
}

#[derive(Clone, Debug)]
pub struct SpriteState {
    pub id: String,
    pub name: String,
    pub trigger: String,
    pub fps: f32,
    pub loop_: bool,
    pub flip_x: bool,
    pub frames: Vec<SpriteFrame>,
}

#[derive(Clone, Debug)]
pub struct SpriteController {
    pub mode: String,
    pub threshold: f32,
    pub idle_mode: String,
    pub pixel_art: bool,
    pub states: Vec<SpriteState>,
}

#[derive(Clone, Debug, Default)]
pub struct ResolvedSprite {
    pub active: bool,
    pub uri: String,
    pub crop: [f32; 4],
    pub has_crop: bool,
    pub flip_x: bool,
    pub pixel_art: bool,
    pub state_index: i32,
    pub frame_index: i32,
}

fn find_sprite_state_by_trigger(sc: &SpriteController, trigger: &str) -> i32 {
    for (i, s) in sc.states.iter().enumerate() {
        if s.trigger == trigger && !s.frames.is_empty() {
            return i as i32;
        }
    }
    -1
}

fn find_sprite_state_for_dir(sc: &SpriteController, dir: &str, auto_flip: &mut bool) -> i32 {
    *auto_flip = false;
    let idx = find_sprite_state_by_trigger(sc, dir);
    if idx >= 0 {
        return idx;
    }
    if dir == "left" {
        let idx = find_sprite_state_by_trigger(sc, "right");
        if idx >= 0 {
            *auto_flip = true;
            return idx;
        }
    } else if dir == "right" {
        let idx = find_sprite_state_by_trigger(sc, "left");
        if idx >= 0 {
            *auto_flip = true;
            return idx;
        }
    }
    -1
}

fn find_fallback_sprite_state(sc: &SpriteController) -> i32 {
    let idx = find_sprite_state_by_trigger(sc, "idle");
    if idx >= 0 {
        return idx;
    }
    let idx = find_sprite_state_by_trigger(sc, "down");
    if idx >= 0 {
        return idx;
    }
    for (i, s) in sc.states.iter().enumerate() {
        if !s.frames.is_empty() {
            return i as i32;
        }
    }
    -1
}

fn sprite_pos_at(siblings: &[SceneLayer], layer: &SceneLayer, ms: f64) -> [f32; 2] {
    if !siblings.is_empty() {
        return effective_placement(siblings, layer, ms).location;
    }
    let u = layer.local_time(ms);
    [layer.location.get(0, u, 0.0), layer.location.get(1, u, 0.0)]
}

fn sprite_velocity_at(siblings: &[SceneLayer], layer: &SceneLayer, ms: f64) -> [f32; 2] {
    let span = ((layer.end_time - layer.start_time) as f64).max(1.0);
    let eps = (span * 0.25).min(4.0);
    let t0 = (layer.start_time as f64).max(ms - eps * 0.5);
    let t1 = (layer.end_time as f64).min(ms + eps * 0.5);
    if t1 - t0 < 0.1 {
        return [0.0, 0.0];
    }
    let p0 = sprite_pos_at(siblings, layer, t0);
    let p1 = sprite_pos_at(siblings, layer, t1);
    let dt = (t1 - t0) / 1000.0;
    [((p1[0] - p0[0]) as f64 / dt) as f32, ((p1[1] - p0[1]) as f64 / dt) as f32]
}

fn sprite_dir_of(v: [f32; 2], sc: &SpriteController) -> String {
    let speed = (v[0] * v[0] + v[1] * v[1]).sqrt();
    if !speed.is_finite() || speed < sc.threshold {
        return String::new();
    }
    if sc.mode == "auto2" {
        if v[1].abs() > v[0].abs() * 1.25 {
            if v[1] < 0.0 && find_sprite_state_by_trigger(sc, "up") >= 0 {
                return "up".to_string();
            }
            if v[1] > 0.0 && find_sprite_state_by_trigger(sc, "down") >= 0 {
                return "down".to_string();
            }
        }
        return if v[0] < 0.0 { "left".to_string() } else { "right".to_string() };
    }
    if v[1].abs() > v[0].abs() * 1.25 {
        return if v[1] < 0.0 { "up".to_string() } else { "down".to_string() };
    }
    if v[0] < 0.0 { "left".to_string() } else { "right".to_string() }
}

/// ResolveSprite from scene.cpp.
pub fn resolve_sprite(siblings: &[SceneLayer], layer: &SceneLayer, time_ms: f64) -> ResolvedSprite {
    let mut out = ResolvedSprite::default();
    let Some(sc) = &layer.sprite else { return out };
    if sc.states.is_empty() {
        return out;
    }
    out.pixel_art = sc.pixel_art;
    let (mut chosen, mut auto_flip, mut hold_first) = (-1i32, false, false);
    let mut elapsed_sec = 0.0f64;
    if time_ms < 0.0 {
        chosen = find_fallback_sprite_state(sc);
        hold_first = true;
    } else {
        let mut manual = 0i32;
        let mut manual_start_ms = layer.start_time as f64;
        if let Some(p) = layer.prop("spriteState") {
            let u = layer.local_time(time_ms);
            if p.anim.keys.is_empty() {
                let mv = p.anim.get(0, u, 0.0);
                manual = if mv.is_finite() { mv.clamp(-1000.0, 1000.0).round() as i32 } else { 0 };
                manual_start_ms = layer.start_time as f64;
            } else {
                let mut active = &p.anim.keys[0];
                for k in &p.anim.keys {
                    if k.t <= u + 1e-5 {
                        active = k;
                    } else {
                        break;
                    }
                }
                manual = if active.v.is_empty() || !active.v[0].is_finite() {
                    0
                } else {
                    active.v[0].clamp(-1000.0, 1000.0).round() as i32
                };
                manual_start_ms = layer.start_time as f64 + active.t as f64 * (layer.end_time - layer.start_time) as f64;
            }
        }
        if manual > 0 && manual <= sc.states.len() as i32 && !sc.states[(manual - 1) as usize].frames.is_empty() {
            chosen = manual - 1;
            elapsed_sec = ((time_ms - manual_start_ms) / 1000.0).max(0.0);
        } else if sc.mode == "manual" {
            chosen = find_fallback_sprite_state(sc);
            elapsed_sec = ((time_ms - layer.start_time as f64) / 1000.0).max(0.0);
        } else {
            let cur_dir = sprite_dir_of(sprite_velocity_at(siblings, layer, time_ms), sc);
            if !cur_dir.is_empty() {
                chosen = find_sprite_state_for_dir(sc, &cur_dir, &mut auto_flip);
                if chosen < 0 {
                    chosen = find_fallback_sprite_state(sc);
                }
                let mut run_start = layer.start_time as f64;
                let limit = (layer.start_time as f64).max(time_ms - 10000.0);
                let mut probe = time_ms - 40.0;
                let mut found_edge = false;
                while probe >= limit {
                    if sprite_dir_of(sprite_velocity_at(siblings, layer, probe), sc) != cur_dir {
                        let (mut lo, mut hi) = (probe, (probe + 40.0).min(time_ms));
                        for _ in 0..6 {
                            let mid = (lo + hi) * 0.5;
                            if sprite_dir_of(sprite_velocity_at(siblings, layer, mid), sc) == cur_dir {
                                hi = mid;
                            } else {
                                lo = mid;
                            }
                        }
                        run_start = hi;
                        found_edge = true;
                        break;
                    }
                    probe -= 40.0;
                }
                let mut coarse = limit - 400.0;
                while !found_edge && coarse >= layer.start_time as f64 {
                    if sprite_dir_of(sprite_velocity_at(siblings, layer, coarse), sc) != cur_dir {
                        let (mut lo, mut hi) = (coarse, coarse + 400.0);
                        for _ in 0..9 {
                            let mid = (lo + hi) * 0.5;
                            if sprite_dir_of(sprite_velocity_at(siblings, layer, mid), sc) == cur_dir {
                                hi = mid;
                            } else {
                                lo = mid;
                            }
                        }
                        run_start = hi;
                        found_edge = true;
                    }
                    coarse -= 400.0;
                }
                if !found_edge {
                    run_start = layer.start_time as f64;
                }
                elapsed_sec = ((time_ms - run_start) / 1000.0).max(0.0);
            } else {
                let mut last_dir = String::new();
                if sc.idle_mode == "lastDir" {
                    let limit = (layer.start_time as f64).max(time_ms - 10000.0);
                    let mut probe = time_ms - 25.0;
                    while probe >= limit {
                        let d = sprite_dir_of(sprite_velocity_at(siblings, layer, probe), sc);
                        if !d.is_empty() {
                            last_dir = d;
                            break;
                        }
                        probe -= 50.0;
                    }
                    if last_dir.is_empty() && !layer.location.keys.is_empty() && layer.end_time > layer.start_time {
                        let cur_t = layer.local_time(time_ms);
                        for k in (1..layer.location.keys.len()).rev() {
                            let (ta, tb) = (layer.location.keys[k - 1].t, layer.location.keys[k].t);
                            if ta >= cur_t {
                                continue;
                            }
                            let mid_ms = layer.start_time as f64 + ((ta + tb.min(cur_t)) * 0.5) as f64 * (layer.end_time - layer.start_time) as f64;
                            let d = sprite_dir_of(sprite_velocity_at(siblings, layer, mid_ms), sc);
                            if !d.is_empty() {
                                last_dir = d;
                                break;
                            }
                        }
                    }
                }
                if !last_dir.is_empty() {
                    let dir_idle = find_sprite_state_by_trigger(sc, &format!("idle_{last_dir}"));
                    if dir_idle >= 0 {
                        chosen = dir_idle;
                        elapsed_sec = ((time_ms - layer.start_time as f64) / 1000.0).max(0.0);
                    } else {
                        chosen = find_sprite_state_for_dir(sc, &last_dir, &mut auto_flip);
                        hold_first = true;
                    }
                }
                if chosen < 0 {
                    chosen = find_fallback_sprite_state(sc);
                    if chosen >= 0 && sc.states[chosen as usize].trigger != "idle" {
                        hold_first = true;
                    }
                    elapsed_sec = ((time_ms - layer.start_time as f64) / 1000.0).max(0.0);
                }
            }
        }
    }
    if chosen < 0 || chosen as usize >= sc.states.len() || sc.states[chosen as usize].frames.is_empty() {
        return out;
    }
    let st = &sc.states[chosen as usize];
    let count = st.frames.len() as i64;
    let mut frame_idx = 0i64;
    if !hold_first && count > 1 {
        let raw = (elapsed_sec * (st.fps.max(0.1) as f64)).floor() as i64;
        frame_idx = if st.loop_ { (raw % count + count) % count } else { raw.clamp(0, count - 1) };
    }
    let fr = &st.frames[frame_idx as usize];
    out.active = true;
    out.uri = fr.uri.clone();
    out.crop = fr.crop;
    out.has_crop = fr.has_crop;
    out.flip_x = st.flip_x != auto_flip;
    out.pixel_art = sc.pixel_art;
    out.state_index = chosen;
    out.frame_index = frame_idx as i32;
    out
}

thread_local! {
    static FRAME_SIZE: std::cell::Cell<(f32, f32)> = const { std::cell::Cell::new((0.0, 0.0)) };
    static SIGHT_VIEW: std::cell::RefCell<Option<crate::camera::View>> = const { std::cell::RefCell::new(None) };
    static TEXT_PROVIDER: std::cell::RefCell<Option<*const (dyn Fn(&SceneLayer, f32) -> Vec<crate::path::Seg> + 'static)>> = const { std::cell::RefCell::new(None) };
}

/// SeenPlacement sight view (embed children viewed through a camera).
pub fn sight_view() -> Option<crate::camera::View> {
    SIGHT_VIEW.with(|c| c.borrow().clone())
}

pub fn swap_sight_view(view: Option<crate::camera::View>) -> Option<crate::camera::View> {
    SIGHT_VIEW.with(|c| std::mem::replace(&mut *c.borrow_mut(), view))
}

/// Text glyph path provider for movealongpath text sources (mirrors the
/// C++ TextGlyphPath call in Effective; lifetime must cover the render).
pub type TextProviderPtr = *const (dyn Fn(&SceneLayer, f32) -> Vec<crate::path::Seg> + 'static);

pub fn set_text_path_provider(p: Option<&dyn Fn(&SceneLayer, f32) -> Vec<crate::path::Seg>>) -> Option<TextProviderPtr> {
    // SAFETY: caller guarantees the provider outlives its registration
    // (render_scene restores the previous value before returning).
    let ptr = p.map(|f| unsafe { std::mem::transmute::<&dyn Fn(&SceneLayer, f32) -> Vec<crate::path::Seg>, TextProviderPtr>(f) });
    TEXT_PROVIDER.with(|c| std::mem::replace(&mut *c.borrow_mut(), ptr))
}

pub fn restore_text_provider(ptr: Option<TextProviderPtr>) {
    TEXT_PROVIDER.with(|c| *c.borrow_mut() = ptr);
}

pub fn text_path_of(l: &SceneLayer, t: f32) -> Option<Vec<crate::path::Seg>> {
    TEXT_PROVIDER.with(|c| {
        let guard = c.borrow();
        guard.map(|ptr| {
            // SAFETY: provider lifetime is scoped by render_scene's swap.
            let f: &(dyn Fn(&SceneLayer, f32) -> Vec<crate::path::Seg> + 'static) = unsafe { &*ptr };
            f(l, t)
        })
    })
}

/// ProjectSize() equivalent: current render frame size.
pub fn set_frame_size(w: f32, h: f32) {
    FRAME_SIZE.with(|c| c.set((w, h)));
}
pub fn frame_size() -> (f32, f32) {
    FRAME_SIZE.with(|c| c.get())
}

pub fn parse_camera(node: &XmlNode) -> CameraAnim {
    let mut c = CameraAnim::default();
    c.orthographic = str_attr(node, "type") == "orthographic";
    c.fov = parse_anim(node.child("fov"));
    for k in &node.children {
        let on = str_attr(k, "enabled") != "false";
        match k.name.as_str() {
            "focus-blur" => {
                c.focus_blur = on;
                c.focus_strength = parse_anim(k.child("strength"));
                c.focus_depth = parse_anim(k.child("depth-of-field"));
                c.focus_distance = parse_anim(k.child("distance"));
            }
            "fog" => {
                c.fog = on;
                c.fog_color = parse_anim(k.child("color"));
                c.fog_near = parse_anim(k.child("near-z"));
                c.fog_far = parse_anim(k.child("far-z"));
            }
            _ => {}
        }
    }
    c
}

const PARSEABLE_KINDS: [&str; 8] = ["shape", "text", "embedScene", "nullobj", "drawing", "camera", "model", "light"];

pub fn parse_layer(node: &XmlNode, fps: i32, shutter_any_time: bool) -> Option<SceneLayer> {
    if !PARSEABLE_KINDS.contains(&node.name.as_str()) {
        return None;
    }
    let mut l = SceneLayer::default();
    l.kind = node.name.clone();
    if l.kind == "light" {
        l.light_type = str_attr(node, "type").to_string();
    }
    if l.kind == "embedScene" {
        let fallback_speed = strtof_or(node.attr("speed"), 1.0);
        let speed = parse_anim(node.child("speedMap")).get(0, 0.0, fallback_speed);
        if speed > 0.0 && speed.is_finite() {
            l.retime_speed = speed;
        }
        l.frame = parse_anim(node.child("frame"));
        l.retime_cut = int_attr(node, "inTime", 0);
        l.retime_clock = int_attr(node, "retimeLength", -1);
        l.retime_host_fps = fps;
        if let Some(inner) = node.child("scene") {
            // ParseGroup (scene.cpp)
            l.inner_width = int_attr(inner, "width", 1080).clamp(1, 8192);
            l.inner_height = int_attr(inner, "height", 1080).clamp(1, 8192);
            if let Some(bg) = inner.attr("bgcolor").filter(|v| v.starts_with('#')) {
                l.inner_background = u32::from_str_radix(&bg[1..], 16).unwrap_or(0);
            }
            l.retime_length = int_attr(inner, "totalTime", 0);
            l.retime_fps = inner.attr("fps").and_then(|v| v.parse::<f64>().ok()).unwrap_or(30.0);
            l.retime_method = inner.attr("retime").unwrap_or("off").to_string();
            l.retime_in = int_attr(inner, "retimeIn", 0);
            l.retime_out = int_attr(inner, "retimeOut", 0);
            thread_local! {
                static GROUP_DEPTH: std::cell::Cell<i32> = const { std::cell::Cell::new(0) };
            }
            let depth = GROUP_DEPTH.with(|d| {
                let v = d.get();
                d.set(v + 1);
                v
            });
            if depth < 64 {
                let inner_fps = l.retime_fps as i32;
                l.children = inner
                    .children
                    .iter()
                    .filter_map(|c| parse_layer(c, inner_fps, shutter_any_time))
                    .collect();
            }
            GROUP_DEPTH.with(|d| d.set(d.get() - 1));
        }
    }
    l.id = node.attr("id").and_then(strtoll10).unwrap_or(0);
    l.noise_id = node.attr("noiseId").and_then(strtoll10).unwrap_or(0);
    l.label = str_attr(node, "label").to_string();
    l.shape = str_attr(node, "s").to_string();
    l.fill_type = str_attr(node, "fillType").to_string();
    l.media_uri = str_attr(node, "fillImage").to_string();
    if l.media_uri.is_empty() {
        l.media_uri = str_attr(node, "fillVideo").to_string();
    }
    if l.kind == "model" {
        let prefix = if str_attr(node, "pose") == "skin" { "skin:" } else { "" };
        l.media_uri = format!("{prefix}{}", str_attr(node, "src"));
    }
    l.video = l.fill_type == "media" && str_attr(node, "fillImage").is_empty() && !l.media_uri.is_empty();
    l.media_fill_mode = str_attr(node, "mediaFillMode").to_string();
    {
        let crop = parse_value(node.attr("mediaCrop"));
        if crop.len() == 4 {
            let left = crop[0].clamp(0.0, 0.999);
            let top = crop[1].clamp(0.0, 0.999);
            let right = crop[2].clamp(left + 0.001, 1.0);
            let bottom = crop[3].clamp(top + 0.001, 1.0);
            if [left, top, right, bottom].iter().all(|v| v.is_finite()) {
                l.media_crop = [left, top, right, bottom];
            }
        }
    }
    l.start_time = int_attr(node, "startTime", 0);
    l.end_time = int_attr(node, "endTime", 0).max(l.start_time);
    l.hidden = str_attr(node, "hidden") == "true";
    l.projected = str_attr(node, "projected") == "true";
    l.force3d = str_attr(node, "threeD") == "true";
    l.mix_pieces = str_attr(node, "mixPieces") != "false";
    l.parent = node.attr("parent").and_then(strtoll10).unwrap_or(0);
    l.path_layer = node.attr("pathLayer").and_then(strtoll10).unwrap_or(0);
    l.blending = str_attr(node, "blending").to_string();
    l.clipping_mask = str_attr(node, "clippingMask") == "true";
    if let Some(t) = node.child("transform") {
        l.location = parse_anim(t.child("location"));
        if l.end_time > l.start_time {
            let frame = 1000.0f32 / fps as f32 / (l.end_time - l.start_time) as f32;
            let loc = &mut l.location;
            lead_in(loc, frame);
        }
        l.pivot = parse_anim(t.child("pivot"));
        l.scale = parse_anim(t.child("scale"));
        l.rotation = parse_anim(t.child("rotation"));
        l.location.extend = true;
        l.scale.extend = true;
        l.rotation.extend = true;
        l.tilt = parse_anim(t.child("tilt"));
        l.skew = parse_anim(t.child("skew"));
        l.opacity = parse_anim(t.child("opacity"));
    }
    l.outline_shape = str_attr(node, "outlineShape").to_string();
    l.premul_blend = str_attr(node, "blendSource") == "premul";
    l.gradient = crate::styles::parse_gradient(node);
    l.stroke = crate::styles::parse_stroke(node);
    let (borders, shadow) = crate::styles::parse_edges(node);
    l.borders = borders;
    l.shadow = shadow;
    if l.kind == "drawing" {
        l.strokes = crate::drawing::parse_strokes(node);
    }
    let (paint, mask) = crate::drawing::parse_paint(node);
    l.paint_strokes = paint;
    l.brush_mask = mask;
    if l.kind == "text" {
        l.text = Some(crate::textlayout::parse_text(node));
    }
    l.fill_color = parse_anim(node.child("fillColor"));
    if l.kind == "camera" {
        l.camera = parse_camera(node);
    }
    for c in &node.children {
        if c.name == "effect" {
            let mut effect = LayerEffect {
                id: str_attr(c, "id").to_string(),
                hidden: str_attr(c, "hidden") == "true",
                locally_applied: str_attr(c, "locallyApplied") == "true",
                to_children: str_attr(c, "applyToChildren") == "true",
                owner: 0,
                owner_start: 0,
                props: Vec::new(),
            };
            for p in c.children.iter().filter(|p| p.name == "property") {
                let mut text = str_attr(p, "value").to_string();
                if p.attr("value").is_none() {
                    if let Some(k) = p.children.iter().find(|k| k.name == "kf" && k.attr("v").is_some()) {
                        text = k.attr("v").unwrap_or("").to_string();
                    }
                }
                effect.props.push(Property {
                    name: str_attr(p, "name").to_string(),
                    typ: str_attr(p, "type").to_string(),
                    anim: parse_anim(Some(p)),
                    text,
                });
            }
            if effect.id == "absent.spritecontroller" && !effect.hidden && l.sprite.is_none() {
                let setting = |name: &str| effect.props.iter().find(|p| p.name == name).map(|p| p.text.clone());
                let number = |name: &str, fb: f32| -> f32 {
                    let v = setting(name).and_then(|t| t.trim().parse::<f32>().ok()).unwrap_or(fb);
                    if v.is_finite() { v } else { fb }
                };
                let directions = number("directions", 0.0).clamp(-8.0, 8.0).round() as i32;
                let mut sc = SpriteController {
                    mode: if directions == 1 { "auto2".to_string() } else if directions == 2 { "manual".to_string() } else { "auto4".to_string() },
                    idle_mode: if number("stopped", 0.0).clamp(-8.0, 8.0).round() as i32 == 1 { "idle".to_string() } else { "lastDir".to_string() },
                    threshold: number("moveFrom", 20.0).max(0.0),
                    pixel_art: setting("pixelArt").map(|t| t != "false").unwrap_or(true),
                    states: Vec::new(),
                };
                for s in &c.children {
                    if s.name != "spriteState" {
                        continue;
                    }
                    let mut st = SpriteState {
                        id: str_attr(s, "id").to_string(),
                        name: str_attr(s, "name").to_string(),
                        trigger: str_attr(s, "trigger").to_string(),
                        fps: 8.0,
                        loop_: str_attr(s, "loop") != "false",
                        flip_x: str_attr(s, "flipX") == "true",
                        frames: Vec::new(),
                    };
                    if let Some(f) = s.attr("fps").and_then(|v| v.parse::<f32>().ok()) {
                        if f.is_finite() && f > 0.0 {
                            st.fps = f.clamp(0.25, 120.0);
                        }
                    }
                    for fr in &s.children {
                        if fr.name != "spriteFrame" {
                            continue;
                        }
                        let uri = str_attr(fr, "uri").to_string();
                        if uri.is_empty() {
                            continue;
                        }
                        let mut frame = SpriteFrame { uri, crop: [0.0, 0.0, 1.0, 1.0], has_crop: false };
                        let crop = parse_value(fr.attr("crop"));
                        if crop.len() == 4 {
                            let left = crop[0].clamp(0.0, 0.999);
                            let top = crop[1].clamp(0.0, 0.999);
                            let right = crop[2].clamp(left + 0.001, 1.0);
                            let bottom = crop[3].clamp(top + 0.001, 1.0);
                            if [left, top, right, bottom].iter().all(|v| v.is_finite()) {
                                frame.crop = [left, top, right, bottom];
                                frame.has_crop = true;
                            }
                        }
                        st.frames.push(frame);
                    }
                    sc.states.push(st);
                }
                if !sc.states.is_empty() {
                    l.sprite = Some(sc);
                }
            }
            l.effects.push(effect);
        }
        if c.name == "property" {
            l.props.push(Property {
                name: str_attr(c, "name").to_string(),
                typ: str_attr(c, "type").to_string(),
                anim: parse_anim(Some(c)),
                text: String::new(),
            });
        }
    }
    // Live bone dynamics settings from model.dynamics* props (BoneDynamics.kt).
    {
        let dyn_on = l.props.iter().find(|p| p.name == "model.dynamics").map(|p| p.anim.get(0, 0.0, 0.0)).unwrap_or(0.0);
        if dyn_on > 0.5 {
            let get = |name: &str, fb: f32| l.props.iter().find(|p| p.name == name).map(|p| p.anim.get(0, 0.0, fb)).unwrap_or(fb);
            l.live_bones = Some(LiveBoneDynamics {
                stiffness: get("model.dynamics.stiffness", 80.0).clamp(5.0, 300.0),
                damping: get("model.dynamics.damping", 8.0).clamp(1.0, 40.0),
                delay_ms: get("model.dynamics.delay", 80.0).round().clamp(0.0, 500.0) as i32,
            });
        }
    }
    // ParseSteps (motion.cpp): absent.timequant fps/style props.
    for e in &l.effects {
        if e.hidden || e.id != "absent.timequant" {
            continue;
        }
        if let Some(fps_anim) = e.prop("fps") {
            if !fps_anim.anim.empty() {
                let mut steps = fps_anim.anim.clone();
                steps.shutter_any_time = shutter_any_time;
                l.steps = steps;
            } else {
                l.steps = Anim { shutter_any_time, ..Anim { value: vec![8.0], ..Default::default() } };
            }
        } else {
            l.steps = Anim { shutter_any_time, ..Anim { value: vec![8.0], ..Default::default() } };
        }
        if let Some(style) = e.prop("style") {
            l.step_middle = !style.anim.empty() && style.anim.get(0, 0.0, 0.0) > 0.5;
        }
        break;
    }
    for a in [&mut l.location, &mut l.scale, &mut l.rotation, &mut l.pivot, &mut l.tilt, &mut l.skew, &mut l.opacity] {
        a.shutter_any_time = shutter_any_time;
    }
    Some(l)
}

pub fn parse_scene_layers(root: &XmlNode, fps: i32, shutter_any_time: bool) -> Vec<SceneLayer> {
    root.children
        .iter()
        .filter(|c| c.name != "media" && c.name != "bookmark")
        .filter_map(|c| parse_layer(c, fps, shutter_any_time))
        .collect()
}

fn rot_x(degrees: f32) -> Mat44 {
    let a = degrees * (3.14159265f32 / 180.0);
    let (c, s) = (a.cos(), a.sin());
    Mat44::from_rows([1.0, 0.0, 0.0, 0.0, 0.0, c, -s, 0.0, 0.0, s, c, 0.0, 0.0, 0.0, 0.0, 1.0])
}
fn rot_y(degrees: f32) -> Mat44 {
    let a = degrees * (3.14159265f32 / 180.0);
    let (c, s) = (a.cos(), a.sin());
    Mat44::from_rows([c, 0.0, s, 0.0, 0.0, 1.0, 0.0, 0.0, -s, 0.0, c, 0.0, 0.0, 0.0, 0.0, 1.0])
}

pub fn own_placement(l: &SceneLayer, time_ms: f64) -> Placement {
    // Sight projection (SeenPlacement) is pending the camera-scene port;
    // this is the direct placement path.
    let t = l.local_time(time_ms);
    let mut p = Placement {
        location: [l.location.get(0, t, 0.0), l.location.get(1, t, 0.0)],
        pivot: [l.pivot.get(0, t, 0.0), l.pivot.get(1, t, 0.0)],
        scale: [l.scale.get(0, t, 1.0), l.scale.get(1, t, 1.0)],
        rotation: l.rotation.get(0, t, 0.0),
        z: l.location.get(2, t, 0.0),
        tilt: Mat44::identity(),
    };
    let tx = l.tilt.get(0, t, 0.0);
    let ty = l.tilt.get(1, t, 0.0);
    const RADIANS: f32 = 3.14159265 / 180.0;
    if tx != 0.0 || ty != 0.0 {
        // C++: Rotate({0,1,0}, -ty*kRadians) * Rotate({1,0,0}, -tx*kRadians),
        // kRadians = pi/180 and tilt values are in degrees.
        let _ = RADIANS;
        p.tilt = rot_y(-ty).mul(&rot_x(-tx));
    }
    crate::motion::apply_motion(l, time_ms, &mut p, 0);
    p
}

fn turn(degrees: f32) -> Mat44 {
    Mat44::rotate_z(degrees)
}

pub fn effective_placement(layers: &[SceneLayer], layer: &SceneLayer, time_ms: f64) -> Placement {
    effective(layers, layer, time_ms, 0)
}

fn effective(layers: &[SceneLayer], l: &SceneLayer, time_ms: f64, depth: i32) -> Placement {
    let mut own = own_placement(l, time_ms);
    if depth >= 16 {
        return own;
    }
    let parent = if l.parent != 0 {
        layers.iter().find(|s| s.id == l.parent && s.id != l.id)
    } else {
        None
    };
    if let Some(parent_layer) = parent {
        let p = effective(layers, parent_layer, time_ms, depth + 1);
        let offset = turn(p.rotation).mul(&p.tilt).map4(own.location[0] * p.scale[0], own.location[1] * p.scale[1], own.z, 0.0);
        own.location = [p.location[0] + offset[0], p.location[1] + offset[1]];
        let (follow_scale, follow_rotation) = crate::motion::parent_terms(l, time_ms, &p);
        own.scale = [own.scale[0] * follow_scale[0], own.scale[1] * follow_scale[1]];
        if !p.tilt.is_identity() {
            own.tilt = turn(-own.rotation).mul(&p.tilt).mul(&turn(own.rotation)).mul(&own.tilt);
        }
        own.rotation += follow_rotation;
        own.z = p.z + offset[2];
        crate::motion::parent_roll(l, time_ms, &mut own, 0.0, 0.0);
    }
    // movealongpath path following (styles.cpp Effective tail).
    if crate::motion::follows_path(l) {
        let source = path_source(layers, l);
        if let Some(src) = source {
            let t = src.local_time(time_ms);
            let path = if src.kind == "text" {
                text_path_of(src, t).unwrap_or_default()
            } else {
                crate::render::shape_path(src, t)
            };
            if !path.is_empty() {
                let legacy = crate::motion::uses_legacy_path_coordinates(l, time_ms);
                let guide = if matches!(parent, Some(p) if std::ptr::eq(p, src)) && !legacy {
                    effective(layers, src, time_ms, depth + 1)
                } else {
                    effective(layers, src, time_ms, depth + 1)
                };
                let gm = placement_to_mat33(&guide, src, t);
                let transformed: Vec<crate::path::Seg> = path
                    .iter()
                    .map(|s| match *s {
                        crate::path::Seg::MoveTo(p) => crate::path::Seg::MoveTo(gm.map_point(p[0], p[1])),
                        crate::path::Seg::LineTo(p) => crate::path::Seg::LineTo(gm.map_point(p[0], p[1])),
                        crate::path::Seg::CubicTo { c1, c2, p } => crate::path::Seg::CubicTo {
                            c1: gm.map_point(c1[0], c1[1]),
                            c2: gm.map_point(c2[0], c2[1]),
                            p: gm.map_point(p[0], p[1]),
                        },
                        crate::path::Seg::Close => crate::path::Seg::Close,
                    })
                    .collect();
                let contours = crate::path::contours_of(&transformed);
                crate::path::follow_path(l, time_ms, &contours, &mut own);
            }
        }
    }
    // SeenPlacement (non-projected): sighted layers are re-projected
    // through the sight camera (embed children viewed by parent camera).
    if l.kind != "camera" && !l.projected {
        if let Some(view) = sight_view() {
            let seen = crate::camera::look(&view, &own);
            own.location = seen.location;
            own.scale = seen.scale;
            own.rotation = seen.rotation;
            own.z = 0.0;
        }
    }
    own
}

pub fn path_source<'a>(layers: &'a [SceneLayer], l: &SceneLayer) -> Option<&'a SceneLayer> {
    if l.path_layer != 0 {
        if let Some(s) = layers.iter().find(|s| s.id == l.path_layer && s.id != l.id) {
            return Some(s);
        }
    }
    let pos = layers.iter().position(|s| std::ptr::eq(s, l))?;
    if pos > 0 {
        Some(&layers[pos - 1])
    } else {
        None
    }
}

/// styles.cpp MatrixOf as Mat33 (device = local placement space).
pub fn placement_to_mat33(p: &Placement, l: &SceneLayer, t: f32) -> Mat33 {
    let rot = Mat33 { m: [p.rotation.to_radians().cos(), -p.rotation.to_radians().sin(), 0.0, p.rotation.to_radians().sin(), p.rotation.to_radians().cos(), 0.0, 0.0, 0.0, 1.0] };
    let skew = Mat33 { m: [1.0, l.skew.get(0, t, 0.0).tan(), 0.0, l.skew.get(1, t, 0.0).tan(), 1.0, 0.0, 0.0, 0.0, 1.0] };
    Mat33::translate(p.location[0], p.location[1])
        .mul(&rot)
        .mul(&skew)
        .mul(&Mat33 { m: [p.scale[0], 0.0, 0.0, 0.0, p.scale[1], 0.0, 0.0, 0.0, 1.0] })
        .mul(&Mat33::translate(-p.pivot[0], -p.pivot[1]))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn anim_get_interpolates_and_clamps() {
        let mut a = Anim::default();
        a.keys = vec![
            AnimKeyframe { t: 0.0, v: vec![0.0], easing: crate::easing::Easing::default() },
            AnimKeyframe { t: 1.0, v: vec![10.0], easing: crate::easing::parse_easing("cubicBezier 0 0 1 1") },
        ];
        assert_eq!(a.get(0, 0.5, -1.0), 5.0);
        assert_eq!(a.get(0, -1.0, -1.0), 0.0);
        assert_eq!(a.get(0, 2.0, -1.0), 10.0);
        assert_eq!(a.get(5, 0.5, -1.0), -1.0);
    }

    #[test]
    fn parse_value_forms() {
        assert_eq!(parse_value(Some("true")), vec![1.0]);
        assert_eq!(parse_value(Some("#FF8000FF")), vec![1.0, 128.0 / 255.0, 0.0, 1.0]);
        assert_eq!(parse_value(Some("1, 2 3")), vec![1.0, 2.0, 3.0]);
        assert_eq!(parse_value(Some("-10,-20")), vec![-10.0, -20.0]);
        assert_eq!(parse_value(Some("+5,.5")), vec![5.0, 0.5]);
        assert_eq!(parse_value(Some("abc")), Vec::<f32>::new());
    }

    #[test]
    fn parse_layer_and_placement() {
        let node = crate::xml::parse_xml(
            "<shape id=\"7\" startTime=\"0\" endTime=\"1000\"><transform><location value=\"10,20,0\"/><scale value=\"2,2\"/></transform></shape>",
        )
        .unwrap();
        let layer = parse_layer(&node, 30, false).unwrap();
        assert_eq!(layer.id, 7);
        let p = effective_placement(&[layer.clone()], &layer, 0.0);
        assert_eq!(p.location, [10.0, 20.0]);
        assert_eq!(p.scale, [2.0, 2.0]);
    }
}
