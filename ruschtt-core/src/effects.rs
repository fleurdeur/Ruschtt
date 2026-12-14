//! Rust port of the effect-definition registry
//! (`effects/EffectDefinition.kt`): EffectParam/EffectDefinition parsing
//! from the shipped JSON packs, with Kotlin `require()` failures surfaced
//! as `Err` strings carrying the same messages. Shader uniform renaming
//! and pass staging mirror the Kotlin logic.

use serde_json::{Map, Value};

use crate::timing::{format_color, format_floats, Keyframe};
use crate::xml::XmlNode;

pub const CATEGORIES: [&str; 12] = [
    "color", "drawing", "blur", "distort", "procedural", "3d", "move", "repeat", "key", "opacity",
    "text", "other",
];

pub const PARAM_KINDS: [&str; 9] = [
    "float", "angle", "point", "point3", "wheel", "color", "switch", "choice", "text",
];

pub const ADDED_EFFECT_PREFIX: &str = "user.";

type Res<T> = Result<T, String>;

fn get_str<'a>(j: &'a Value, key: &str) -> Option<&'a str> {
    j.get(key).and_then(|v| v.as_str())
}
fn opt_str(j: &Value, key: &str, default: &str) -> String {
    get_str(j, key).unwrap_or(default).to_string()
}
fn opt_bool(j: &Value, key: &str) -> bool {
    j.get(key).and_then(|v| v.as_bool()).unwrap_or(false)
}
fn opt_double(j: &Value, key: &str, default: f64) -> f64 {
    j.get(key).and_then(|v| v.as_f64()).unwrap_or(default)
}
fn arr<'a>(j: &'a Value, key: &str) -> Vec<&'a Value> {
    match j.get(key) {
        Some(Value::Array(a)) => a.iter().collect(),
        _ => Vec::new(),
    }
}

#[derive(Clone, Debug)]
pub struct EffectParam {
    pub id: String,
    pub label: String,
    pub kind: String,
    pub default: String,
    pub min: f32,
    pub max: f32,
    pub step: f32,
    pub percent: bool,
    pub pixels: bool,
    pub unit: String,
    pub layer_time: bool,
    pub after: Option<String>,
    pub legacy_default: Option<String>,
    pub show_when: Option<(String, Vec<i32>)>,
    pub palette: bool,
    pub slow: i32,
    pub options: Vec<String>,
    pub choice_values: Vec<f32>,
    pub section: Option<String>,
    pub header: bool,
    pub slider: Option<(f32, f32)>,
    pub drag: f32,
}

impl Default for EffectParam {
    fn default() -> Self {
        EffectParam {
            id: String::new(),
            label: String::new(),
            kind: "float".to_string(),
            default: String::new(),
            min: -f32::MAX,
            max: f32::MAX,
            step: 0.01,
            percent: false,
            pixels: false,
            unit: String::new(),
            layer_time: false,
            after: None,
            legacy_default: None,
            show_when: None,
            palette: false,
            slow: 1,
            options: Vec::new(),
            choice_values: Vec::new(),
            section: None,
            header: false,
            slider: None,
            drag: 0.0,
        }
    }
}

impl EffectParam {
    pub fn type_name(&self) -> &'static str {
        match self.kind.as_str() {
            "point" => "vec2",
            "wheel" | "point3" => "vec3",
            "color" => "color",
            "switch" => "bool",
            "text" => "string",
            _ => "float",
        }
    }
    pub fn missing_default(&self) -> &str {
        self.legacy_default.as_deref().unwrap_or(&self.default)
    }
    pub fn ruler_step(&self) -> f32 {
        if self.drag > 0.0 {
            self.drag
        } else if self.kind == "angle" {
            self.step.max(1.0)
        } else {
            self.step / self.slow as f32
        }
    }
    pub fn format_value(&self, d: &Value) -> Res<String> {
        format_param(&self.id, &self.kind, d)
    }
    pub fn parse(json: &Value) -> Res<EffectParam> {
        let id = get_str(json, "id").ok_or_else(|| "missing id".to_string())?.to_string();
        let raw_kind = get_str(json, "type").ok_or_else(|| format!("{id}: missing type"))?;
        let kind = match raw_kind {
            "vector3" | "quaternion" => "point3".to_string(),
            other => other.to_string(),
        };
        if !PARAM_KINDS.contains(&kind.as_str()) {
            return Err(format!("{id}: unknown type {kind}"));
        }
        let palette = opt_bool(json, "palette");
        if palette && kind != "text" {
            return Err(format!("{id}: palette needs type text"));
        }
        let d = json.get("default").cloned().unwrap_or(Value::Null);
        let default = format_param(&id, &kind, &d)?;
        let legacy_default = if json.get("legacyDefault").is_some() {
            Some(format_param(&id, &kind, &json.get("legacyDefault").cloned().unwrap_or(Value::Null))?)
        } else {
            None
        };
        let show_when = json.get("when").and_then(|w| w.as_object()).and_then(|o| {
            let (key, arrv) = o.iter().next()?;
            let vals: Vec<i32> = arrv.as_array().map(|a| a.iter().filter_map(|v| v.as_i64().map(|n| n as i32)).collect()).unwrap_or_default();
            Some((key.clone(), vals))
        });
        let section = {
            let s = opt_str(json, "section", "");
            if s.trim().is_empty() {
                None
            } else {
                Some(s)
            }
        };
        let header = opt_bool(json, "header") && kind == "switch" && section.is_some();
        let label = opt_str(json, "label", &id);
        if kind == "choice" {
            let options: Vec<String> = arr(json, "options")
                .iter()
                .filter_map(|v| v.as_str().map(|s| s.to_string()))
                .collect();
            if json.get("options").and_then(|v| v.as_array()).map(|a| a.len()).unwrap_or(0) != options.len() {
                return Err(format!("{id}: choice options"));
            }
            let values: Vec<f32> = (json.get("optionValues").or_else(|| json.get("values")))
                .and_then(|v| v.as_array())
                .map(|a| a.iter().filter_map(|v| v.as_f64().map(|n| n as f32)).collect())
                .unwrap_or_default();
            let values_or_default: Vec<f32> = if values.is_empty() {
                (0..options.len()).map(|i| i as f32).collect()
            } else {
                values
            };
            let default_number = d.as_f64();
            let ok_default = match default_number {
                Some(dn) => {
                    ((dn as i32) >= 0 && (dn as i32) < options.len() as i32)
                        || values_or_default.iter().any(|v| (*v as f64 - dn).abs() < 1e-6)
                }
                None => false,
            };
            if options.is_empty() || !ok_default {
                return Err(format!("{id}: choice {}", d));
            }
            if values_or_default.len() != options.len() {
                return Err(format!("{id}: choice values"));
            }
            let min = values_or_default.iter().copied().fold(f32::MAX, f32::min);
            let max = values_or_default.iter().copied().fold(f32::MIN, f32::max);
            return Ok(EffectParam {
                id,
                label,
                kind,
                default,
                min,
                max,
                step: 1.0,
                options,
                legacy_default,
                show_when,
                section,
                choice_values: values_or_default,
                ..Default::default()
            });
        }
        let min = opt_double(json, "min", -(f32::MAX as f64)) as f32;
        let max = opt_double(json, "max", f32::MAX as f64) as f32;
        let slider_raw = json.get("slider").cloned();
        let slider_pair: Option<(f32, f32)> = match &slider_raw {
            Some(Value::Array(a)) => Some((
                a.first().and_then(|v| v.as_f64()).unwrap_or(f64::NAN) as f32,
                a.get(1).and_then(|v| v.as_f64()).unwrap_or(f64::NAN) as f32,
            )),
            Some(Value::Bool(true)) => Some((min, max)),
            _ => None,
        };
        let slider = slider_pair.filter(|(lo, hi)| {
            (kind == "float" || kind == "angle")
                && *lo > -f32::MAX / 2.0
                && *hi < f32::MAX / 2.0
                && lo < hi
        });
        let drag_raw = opt_double(json, "drag", 0.0) as f32;
        Ok(EffectParam {
            id,
            label,
            kind,
            default,
            min,
            max,
            step: opt_double(json, "step", 0.01) as f32,
            percent: opt_bool(json, "percent"),
            pixels: opt_bool(json, "pixels"),
            unit: opt_str(json, "unit", ""),
            layer_time: opt_bool(json, "layerTime"),
            after: {
                let a = opt_str(json, "after", "");
                if a.is_empty() {
                    None
                } else {
                    Some(a)
                }
            },
            legacy_default,
            show_when,
            palette,
            slow: (json.get("slow").and_then(|v| v.as_i64()).unwrap_or(1) as i32).clamp(1, 20),
            section,
            header,
            slider,
            drag: if drag_raw.is_finite() && drag_raw > 0.0 { drag_raw } else { 0.0 },
            ..Default::default()
        })
    }
}

pub fn format_param(id: &str, kind: &str, d: &Value) -> Res<String> {
    let arr_f64 = |idx: usize| -> Res<f64> {
        d.as_array()
            .and_then(|a| a.get(idx))
            .and_then(|v| v.as_f64())
            .ok_or_else(|| format!("{id}: bad {kind} value"))
    };
    match kind {
        "point" => Ok(format_floats(&[arr_f64(0)? as f32, arr_f64(1)? as f32])),
        "point3" => {
            let z = if d.as_array().map(|a| a.len()).unwrap_or(0) > 2 {
                arr_f64(2)? as f32
            } else {
                0.0
            };
            Ok(format_floats(&[arr_f64(0)? as f32, arr_f64(1)? as f32, z]))
        }
        "wheel" => Ok(format_floats(&[
            (arr_f64(0)? as f32).rem_euclid(360.0),
            (arr_f64(1)? as f32).clamp(0.0, 1.0),
            (arr_f64(2)? as f32).clamp(-1.0, 1.0),
        ])),
        "color" => {
            let Some(s) = d.as_str() else {
                return Err(format!("{id}: colour {d}"));
            };
            let lowered = s.to_lowercase();
            let normalized = if lowered.len() == 7 {
                format!("#ff{}", &lowered[1..])
            } else {
                lowered
            };
            if normalized.len() == 9
                && normalized.starts_with('#')
                && normalized[1..].bytes().all(|c| c.is_ascii_hexdigit())
            {
                Ok(normalized)
            } else {
                Err(format!("{id}: colour {s}"))
            }
        }
        "switch" => {
            let truthy = d.as_bool().unwrap_or(false)
                || d.as_f64().map(|n| n as i32 == 1).unwrap_or(false);
            Ok(truthy.to_string())
        }
        "text" => d
            .as_str()
            .map(|s| s.to_string())
            .ok_or_else(|| format!("{id}: bad text value")),
        _ => {
            let Some(n) = d.as_f64() else {
                return Err(format!("{id}: bad float value"));
            };
            Ok(format_floats(&[n as f32]))
        }
    }
}

#[derive(Clone, Debug)]
pub struct EffectPass {
    pub target: String,
    pub sksl: Option<String>,
    pub blur: Option<String>,
    pub downsample: i32,
    pub condition: Option<(String, f32)>,
}

#[derive(Clone, Debug)]
pub struct EffectShortcut {
    pub key: String,
    pub name: String,
    pub description: String,
    pub since: Option<String>,
    pub also: Vec<String>,
}

#[derive(Clone, Debug)]
pub struct EffectPreset {
    pub name: String,
    pub values: Vec<(String, String)>,
    pub keys: Vec<(String, Vec<Keyframe>)>,
}

impl EffectPreset {
    pub fn slug(&self) -> String {
        slugify(&self.name)
    }
}

pub fn slugify(name: &str) -> String {
    let mut out = String::new();
    let mut last_dash = true; // trims leading dashes like trim('-')
    for c in name.to_lowercase().chars() {
        if c.is_ascii_alphanumeric() {
            out.push(c);
            last_dash = false;
        } else if !last_dash {
            out.push('-');
            last_dash = true;
        }
    }
    while out.ends_with('-') {
        out.pop();
    }
    out
}

#[derive(Clone, Debug, Default)]
pub struct EffectDefinition {
    pub id: String,
    pub key: String,
    pub name: String,
    pub category: Option<String>,
    pub description: String,
    pub params: Vec<EffectParam>,
    pub sksl: Option<String>,
    pub native: bool,
    pub status: String,
    pub since: Option<String>,
    pub presets: Vec<EffectPreset>,
    pub page: String,
    pub shortcuts: Vec<EffectShortcut>,
    pub also_in: Vec<String>,
    pub aliases: Vec<String>,
    pub added_picture: Option<String>,
    pub added_hero: Option<String>,
    pub added_author: String,
    pub added_creator: String,
    pub added_version: i64,
    pub added_pack: Option<String>,
    pub added_modified: i64,
    pub added_moves: bool,
    pub passes: Vec<EffectPass>,
    pub images: Vec<(String, String)>,
    pub repeat: Option<String>,
    pub condition: Option<(String, f32)>,
    pub resource_paths: Vec<(String, String)>,
    pub apply_to_children: bool,
    pub shortcut: Option<String>,
}

impl EffectDefinition {
    pub fn available(&self) -> bool {
        true
    }
    pub fn external(&self) -> bool {
        self.id.starts_with("com.alightcreative.")
    }
    pub fn origin(&self) -> &'static str {
        if self.id.starts_with("com.alightcreative.") {
            "Alight Motion"
        } else if self.id.starts_with("absent.") {
            "Ruschtt"
        } else {
            "Imported"
        }
    }
    pub fn is_added(&self) -> bool {
        self.id.starts_with(ADDED_EFFECT_PREFIX)
    }
    pub fn thumbnail(&self) -> String {
        if self.is_added() {
            self.added_picture.clone().unwrap_or_else(|| format!("added/{}.webp", self.key))
        } else {
            format!("thumb/{}.webp", self.shortcut.as_deref().unwrap_or(&self.key))
        }
    }
    pub fn hero(&self) -> String {
        if self.is_added() {
            self.added_hero.clone().unwrap_or_else(|| self.thumbnail())
        } else {
            format!("thumb/{}.hero.avif", self.shortcut.as_deref().unwrap_or(&self.key))
        }
    }
    pub fn preset_thumbnail(&self, preset: &EffectPreset) -> String {
        format!("thumb/{}.{}.webp", self.key, preset.slug())
    }
    pub fn shortcut_tiles(&self) -> Vec<EffectDefinition> {
        self.shortcuts
            .iter()
            .map(|s| {
                let mut c = self.clone();
                c.name = s.name.clone();
                c.description = s.description.clone();
                if s.since.is_some() {
                    c.since = s.since.clone();
                }
                c.shortcut = Some(s.key.clone());
                c.shortcuts = Vec::new();
                c.also_in = s.also.clone();
                c.aliases = Vec::new();
                c
            })
            .collect()
    }
    pub fn instance(&self) -> XmlNode {
        let mut attrs = vec![
            ("id".to_string(), self.id.clone()),
            ("hidden".to_string(), "false".to_string()),
        ];
        if self.is_added() {
            attrs.push(("name".to_string(), self.name.clone()));
            attrs.push(("version".to_string(), self.added_version.to_string()));
            if let Some(pack) = &self.added_pack {
                attrs.push(("pack".to_string(), pack.clone()));
            }
        }
        XmlNode {
            name: "effect".to_string(),
            text: String::new(),
            attrs,
            children: self
                .params
                .iter()
                .map(|p| XmlNode {
                    name: "property".to_string(),
                    text: String::new(),
                    attrs: vec![
                        ("name".to_string(), p.id.clone()),
                        ("type".to_string(), p.type_name().to_string()),
                        ("value".to_string(), p.default.clone()),
                    ],
                    children: Vec::new(),
                })
                .collect(),
        }
    }
    pub fn instance_with_preset(&self, preset: Option<&EffectPreset>, length_ms: i32) -> XmlNode {
        let plain = self.instance();
        let Some(preset) = preset else { return plain };
        let seconds = (length_ms.max(1)) as f32 / 1000.0;
        let children = plain
            .children
            .iter()
            .map(|node| {
                let pname = node.attr("name").unwrap_or("").to_string();
                let keys_hit = preset.keys.iter().find(|(k, _)| *k == pname);
                let val_hit = preset.values.iter().find(|(k, _)| *k == pname);
                let mut n = node.clone();
                if let Some((_, keys)) = keys_hit {
                    let max_t = keys.iter().map(|k| k.t).fold(0.0f32, f32::max).max(1e-3);
                    let fit = (seconds / max_t).min(1.0);
                    let mut new_keys: Vec<Keyframe> = keys
                        .iter()
                        .map(|k| Keyframe {
                            t: (k.t * fit / seconds).clamp(0.0, 1.0),
                            v: k.v.clone(),
                            e: k.e.clone(),
                            gen: k.gen.clone(),
                            extra: k.extra.clone(),
                        })
                        .collect();
                    new_keys.sort_by(|a, b| a.t.partial_cmp(&b.t).unwrap_or(std::cmp::Ordering::Equal));
                    n.children = new_keys
                        .iter()
                        .map(|k| {
                            let mut attrs = vec![
                                ("t".to_string(), format!("{:.6}", k.t)),
                                ("v".to_string(), k.v.clone()),
                            ];
                            if let Some(e) = &k.e {
                                attrs.push(("e".to_string(), e.clone()));
                            }
                            if let Some(g) = &k.gen {
                                attrs.push(("gen".to_string(), g.clone()));
                            }
                            attrs.extend(k.extra.iter().cloned());
                            XmlNode { name: "kf".to_string(), text: String::new(), attrs, children: Vec::new() }
                        })
                        .collect();
                    n.attrs.retain(|(k, _)| k != "value");
                } else if let Some((_, value)) = val_hit {
                    set_attr(&mut n, "value", value);
                }
                n
            })
            .collect();
        XmlNode { children, ..plain }
    }
    pub fn bounded<F: Fn(&EffectParam) -> f32>(&self, param: &EffectParam, seconds: f32, value: &F) -> EffectParam {
        if !param.layer_time && param.after.is_none() {
            return param.clone();
        }
        let floor = param.after.as_ref().and_then(|after| {
            self.params.iter().find(|p| &p.id == after).map(|p| {
                let b = self.bounded(p, seconds, value);
                value(p).clamp(b.min, b.max)
            })
        });
        let lo = param.min.max(floor.unwrap_or(param.min));
        let mut out = param.clone();
        out.min = lo;
        out.max = lo.max(if param.layer_time { param.max.min(seconds) } else { param.max });
        out
    }
    pub fn shown(&self, param: &EffectParam, instance: &XmlNode, t: f32) -> bool {
        let Some((id, values)) = &param.show_when else { return true };
        let prop_node = instance.children.iter().find(|c| c.name == "property" && c.attr("name") == Some(id.as_str()));
        let raw: Option<String> = match prop_node {
            Some(pn) => {
                let keys = crate::timing::keys_of_node(pn);
                crate::timing::value_at_track(&keys, t, pn.attr("value"), pn.attr("loop"), pn.attr("loopPause"))
            }
            None => self.params.iter().find(|p| &p.id == id).map(|p| p.missing_default().to_string()),
        };
        let number: Option<f32> = match raw.as_deref() {
            Some("true") => Some(1.0),
            Some("false") => Some(0.0),
            Some(s) => crate::numbers::java_parse_f32(s),
            None => None,
        };
        match number {
            Some(n) => values.contains(&(n.round_ties_even() as i32)),
            None => false,
        }
    }
    pub fn runtime_xml(&self) -> String {
        let mut attrs: Vec<(String, String)> = vec![("id".to_string(), self.id.clone())];
        if let Some(s) = &self.sksl {
            attrs.push(("sksl".to_string(), s.clone()));
        }
        if let Some(r) = &self.repeat {
            attrs.push(("repeat".to_string(), r.clone()));
        }
        if let Some((k, v)) = &self.condition {
            attrs.push(("when".to_string(), k.clone()));
            attrs.push(("above".to_string(), java_f32_str(*v)));
        }
        if self.apply_to_children {
            attrs.push(("applyToChildren".to_string(), "true".to_string()));
        }
        let mut children: Vec<XmlNode> = Vec::new();
        for p in &self.params {
            children.push(XmlNode {
                name: "param".to_string(),
                text: String::new(),
                attrs: vec![
                    ("name".to_string(), p.id.clone()),
                    ("value".to_string(), p.missing_default().to_string()),
                ],
                children: Vec::new(),
            });
        }
        for p in &self.passes {
            let mut pa = vec![("target".to_string(), p.target.clone())];
            if let Some(s) = &p.sksl {
                pa.push(("sksl".to_string(), s.clone()));
            }
            if let Some(b) = &p.blur {
                pa.push(("blur".to_string(), b.clone()));
            }
            pa.push(("downsample".to_string(), p.downsample.to_string()));
            if let Some((k, v)) = &p.condition {
                pa.push(("when".to_string(), k.clone()));
                pa.push(("above".to_string(), java_f32_str(*v)));
            }
            children.push(XmlNode { name: "pass".to_string(), text: String::new(), attrs: pa, children: Vec::new() });
        }
        for (name, png) in &self.images {
            children.push(XmlNode {
                name: "image".to_string(),
                text: String::new(),
                attrs: vec![("name".to_string(), name.clone()), ("png".to_string(), png.clone())],
                children: Vec::new(),
            });
        }
        XmlNode { name: "effect".to_string(), text: String::new(), attrs, children }.to_xml()
    }
}

fn java_f32_str(v: f32) -> String {
    if v == v.trunc() && v.is_finite() && v.abs() < 1e15 {
        format!("{}.0", v as i64)
    } else {
        format!("{v}")
    }
}

fn set_attr(node: &mut XmlNode, key: &str, value: &str) {
    if let Some(slot) = node.attrs.iter_mut().find(|(k, _)| k == key) {
        slot.1 = value.to_string();
    } else {
        node.attrs.push((key.to_string(), value.to_string()));
    }
}

fn without_version(shader: &str) -> String {
    let trimmed = shader.trim_start();
    if let Some(rest) = trimmed.strip_prefix("#version") {
        match rest.find('\n') {
            Some(nl) => rest[nl + 1..].to_string(),
            None => String::new(),
        }
    } else {
        shader.to_string()
    }
}

pub fn decode_foreign_id(raw: &str) -> String {
    if raw.len() < 16 || raw.len() % 2 != 0 || !raw.bytes().all(|c| (c as char).is_ascii_hexdigit()) {
        return raw.to_string();
    }
    let bytes: Option<Vec<u8>> = (0..raw.len() / 2)
        .map(|i| u8::from_str_radix(&raw[i * 2..i * 2 + 2], 16).ok())
        .collect();
    let Some(bytes) = bytes else { return raw.to_string() };
    let Ok(text) = String::from_utf8(bytes) else { return raw.to_string() };
    if text.starts_with("com.") || text.starts_with("absent.") || text.starts_with("nova.") {
        text
    } else {
        raw.to_string()
    }
}

fn bind_uniforms(shader: &str, shader_ids: &[(String, String)]) -> String {
    let mut out = shader.to_string();
    for (uniform, param_id) in shader_ids {
        out = replace_word(&out, uniform, param_id);
    }
    out
}

fn replace_word(s: &str, word: &str, replacement: &str) -> String {
    let is_word = |c: u8| c.is_ascii_alphanumeric() || c == b'_';
    let bytes = s.as_bytes();
    let mut out = String::with_capacity(s.len());
    let mut i = 0;
    let w = word.as_bytes();
    while i < bytes.len() {
        if s[i..].starts_with(word)
            && (i == 0 || !is_word(bytes[i - 1]))
            && (i + w.len() >= bytes.len() || !is_word(bytes[i + w.len()]))
        {
            out.push_str(replacement);
            i += w.len();
        } else {
            let ch_len = utf8_len(bytes[i]);
            out.push_str(&s[i..i + ch_len]);
            i += ch_len;
        }
    }
    out
}

fn utf8_len(b: u8) -> usize {
    if b < 0x80 {
        1
    } else if b >> 5 == 6 {
        2
    } else if b >> 4 == 14 {
        3
    } else {
        4
    }
}

const B64: &[u8] = b"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";

pub fn base64_encode(data: &[u8]) -> String {
    let mut out = String::new();
    for chunk in data.chunks(3) {
        let b = [chunk[0], *chunk.get(1).unwrap_or(&0), *chunk.get(2).unwrap_or(&0)];
        out.push(B64[(b[0] >> 2) as usize] as char);
        out.push(B64[(((b[0] & 3) << 4) | (b[1] >> 4)) as usize] as char);
        out.push(if chunk.len() > 1 { B64[(((b[1] & 15) << 2) | (b[2] >> 6)) as usize] as char } else { '=' });
        out.push(if chunk.len() > 2 { B64[(b[2] & 63) as usize] as char } else { '=' });
    }
    out
}

pub fn base64_decode(s: &str) -> Option<Vec<u8>> {
    let mut vals: Vec<u8> = Vec::new();
    for c in s.bytes() {
        if c == b'=' {
            break;
        }
        if c.is_ascii_whitespace() {
            continue;
        }
        let v = B64.iter().position(|&x| x == c)? as u8;
        vals.push(v);
    }
    let mut out = Vec::new();
    for chunk in vals.chunks(4) {
        if chunk.len() < 2 {
            return None;
        }
        out.push((chunk[0] << 2) | (chunk[1] >> 4));
        if chunk.len() > 2 {
            out.push(((chunk[1] & 15) << 4) | (chunk[2] >> 2));
        }
        if chunk.len() > 3 {
            out.push(((chunk[2] & 3) << 6) | chunk[3]);
        }
    }
    Some(out)
}

struct Stages {
    passes: Vec<EffectPass>,
    images: Vec<(String, String)>,
    repeat: Option<String>,
    condition: Option<(String, f32)>,
}

fn name_matches(s: &str) -> bool {
    // Regex [A-Za-z][A-Za-z0-9_]{0,31} full match
    let b = s.as_bytes();
    !b.is_empty()
        && b.len() <= 32
        && b[0].is_ascii_alphabetic()
        && b.iter().all(|c| c.is_ascii_alphanumeric() || *c == b'_')
}

fn png_file_matches(s: &str) -> bool {
    s.len() > 4
        && s.ends_with(".png")
        && s[..s.len() - 4].bytes().all(|c| c.is_ascii_lowercase() || c.is_ascii_digit() || c == b'_' || c == b'-')
        && !s[..s.len() - 4].is_empty()
}

fn stages(
    key: &str,
    json: &Value,
    params: &[EffectParam],
    open_image: Option<&dyn Fn(&str) -> Option<Vec<u8>>>,
) -> Res<Stages> {
    let numbers: Vec<&str> = params
        .iter()
        .filter(|p| matches!(p.kind.as_str(), "float" | "angle" | "choice" | "switch"))
        .map(|p| p.id.as_str())
        .collect();
    let number = |id: &str| -> Res<String> {
        if numbers.contains(&id) {
            Ok(id.to_string())
        } else {
            Err(format!("{key}: {id} is not a number setting"))
        }
    };
    let condition_of = |o: Option<&Value>| -> Res<Option<(String, f32)>> {
        match o {
            None => Ok(None),
            Some(o) => {
                let param_id = get_str(o, "param").ok_or_else(|| format!("{key}: condition param"))?.to_string();
                let above = o.get("above").and_then(|v| v.as_f64()).ok_or_else(|| format!("{key}: condition above"))? as f32;
                Ok(Some((number(&param_id)?, above)))
            }
        }
    };
    let mut taken: Vec<String> = vec!["image".to_string(), "backdrop".to_string()];
    let mut pictures: Vec<(String, String)> = Vec::new();
    if let Some(images) = json.get("images").and_then(|v| v.as_object()) {
        for (n, src_val) in images {
            if !name_matches(n) || taken.contains(n) {
                return Err(format!("{key}: image name {n}"));
            }
            taken.push(n.clone());
            let source = src_val.as_str().unwrap_or("");
            let encoded = if let Some(open) = open_image {
                if png_file_matches(source) {
                    let bytes = open(source).ok_or_else(|| format!("{key}: image {n}"))?;
                    let enc = base64_encode(&bytes);
                    if enc.is_empty() {
                        return Err(format!("{key}: image {n}"));
                    }
                    enc
                } else {
                    source.to_string()
                }
            } else {
                source.to_string()
            };
            if open_image.is_none() {
                match base64_decode(&encoded) {
                    Some(d) if !d.is_empty() => {}
                    _ => return Err(format!("{key}: image {n}")),
                }
            }
            pictures.push((n.clone(), encoded));
        }
    }
    if pictures.len() > 8 {
        return Err(format!("{key}: too many images"));
    }
    let list = json
        .get("passes")
        .or_else(|| json.get("stages"))
        .and_then(|v| v.as_array())
        .cloned()
        .unwrap_or_default();
    if list.len() > 16 {
        return Err(format!("{key}: too many passes"));
    }
    let mut order: Vec<String> = Vec::new();
    let mut by_target: Vec<(String, Value)> = Vec::new();
    for p in list.iter().filter(|p| p.is_object()) {
        let t = opt_str(p, "target", "");
        if t.trim().is_empty() || !name_matches(&t) {
            continue;
        }
        if let Some(slot) = by_target.iter_mut().find(|(k, _)| *k == t) {
            slot.1 = p.clone();
        } else {
            order.push(t.clone());
            by_target.push((t, p.clone()));
        }
    }
    if by_target.len() > 8 {
        return Err(format!("{key}: too many passes"));
    }
    let mut passes: Vec<EffectPass> = Vec::new();
    for target in &order {
        if taken.contains(target) {
            continue;
        }
        let p = by_target.iter().find(|(k, _)| k == target).unwrap().1.clone();
        taken.push(target.clone());
        let sksl = {
            let s = opt_str(&p, "sksl", "");
            if s.trim().is_empty() {
                None
            } else {
                Some(s)
            }
        };
        let raw_blur = p.get("blur").cloned();
        let mut blur: Option<String> = match &raw_blur {
            Some(Value::Number(n)) => {
                let v = n.as_f64().unwrap_or(f64::NAN);
                if !v.is_finite() {
                    return Err(format!("{key}: pass {target} blur"));
                }
                Some(java_num_to_string(v))
            }
            Some(Value::String(s)) => Some(number(s)?),
            _ => None,
        };
        if sksl.is_none() && blur.is_none() {
            let helper = {
                let a = opt_str(&p, "nativeEffect", "");
                let b = opt_str(&p, "effect", "");
                if !a.trim().is_empty() {
                    Some(a)
                } else if !b.trim().is_empty() {
                    Some(b)
                } else {
                    None
                }
            };
            let Some(helper) = helper else { continue };
            if !decode_foreign_id(&helper).to_lowercase().contains("blur") {
                continue;
            }
            let Some(bp) = params
                .iter()
                .find(|it| (it.kind == "float" || it.kind == "angle") && (it.id.to_lowercase().contains("blur") || it.id.to_lowercase().contains("radius")))
                .or_else(|| params.iter().find(|it| it.kind == "float" || it.kind == "angle"))
            else {
                continue;
            };
            blur = Some(bp.id.clone());
        }
        let sksl_bytes = sksl.as_ref().map(|s| s.len()).unwrap_or(0);
        if !((sksl.is_none()) != (blur.is_none()) && sksl_bytes <= 64 * 1024) {
            return Err(format!("{key}: pass {target} needs one shader or blur"));
        }
        passes.push(EffectPass {
            target: target.clone(),
            sksl,
            blur,
            downsample: (p.get("downsample").and_then(|v| v.as_i64()).unwrap_or(1) as i32).clamp(1, 8),
            condition: condition_of(p.get("when"))?,
        });
    }
    let repeat = {
        let r = opt_str(json, "repeat", "");
        if r.trim().is_empty() {
            None
        } else {
            Some(number(&r)?)
        }
    };
    Ok(Stages { passes, images: pictures, repeat, condition: condition_of(json.get("when"))? })
}

fn java_num_to_string(v: f64) -> String {
    if v == v.trunc() && v.abs() < 1e15 {
        format!("{}.0", v as i64)
    } else {
        format!("{v}")
    }
}

fn preset(key: &str, params: &[EffectParam], json: &Value) -> Res<EffectPreset> {
    let name = get_str(json, "name").ok_or_else(|| format!("{key} preset: missing name"))?.to_string();
    let settings = json
        .get("params")
        .and_then(|v| v.as_object())
        .ok_or_else(|| format!("{key} preset {name}: missing params"))?;
    let mut values: Vec<(String, String)> = Vec::new();
    let mut keys: Vec<(String, Vec<Keyframe>)> = Vec::new();
    for (id, v) in settings {
        let param = params
            .iter()
            .find(|p| &p.id == id)
            .ok_or_else(|| format!("{key} preset {name}: no parameter {id}"))?;
        let frames = v.as_array().filter(|a| a.first().map(|x| x.is_array()).unwrap_or(false));
        match frames {
            None => values.push((id.clone(), param.format_value(v)?)),
            Some(frames) => {
                let mut list = Vec::new();
                for fr in frames {
                    let Some(fa) = fr.as_array() else { continue };
                    let tt = fa.first().and_then(|x| x.as_f64()).unwrap_or(0.0) as f32;
                    let vv = fa.get(1).cloned().unwrap_or(Value::Null);
                    let ee = fa.get(2).and_then(|x| x.as_str()).filter(|s| !s.trim().is_empty()).map(|s| s.to_string());
                    list.push(Keyframe {
                        t: tt,
                        v: param.format_value(&vv)?,
                        e: ee,
                        gen: None,
                        extra: Vec::new(),
                    });
                }
                keys.push((id.clone(), list));
            }
        }
    }
    Ok(EffectPreset { name, values, keys })
}

pub fn parse_definition_category(json: &Value) -> Res<EffectDefinition> {
    let category = get_str(json, "category").ok_or_else(|| "missing category".to_string())?.to_string();
    let id = get_str(json, "id").unwrap_or("");
    if !CATEGORIES.contains(&category.as_str()) {
        return Err(format!("{id}: unknown category {category}"));
    }
    parse_definition(json, Some(category), None)
}

pub fn parse_definition(
    json: &Value,
    category: Option<String>,
    open_image: Option<&dyn Fn(&str) -> Option<Vec<u8>>>,
) -> Res<EffectDefinition> {
    let key = get_str(json, "id").ok_or_else(|| "missing id".to_string())?.to_string();
    let params_json = arr(json, "params");
    let native = opt_bool(json, "native");
    let sksl = {
        let s = opt_str(json, "sksl", "");
        if s.trim().is_empty() {
            None
        } else {
            Some(s)
        }
    };
    if !native && sksl.is_none() {
        return Err(format!("{key}: no shader"));
    }
    let mut parsed: Vec<EffectParam> = Vec::new();
    for p in &params_json {
        parsed.push(EffectParam::parse(p)?);
    }
    for (i, p) in parsed.iter().enumerate() {
        if let Some(after) = &p.after {
            if !parsed[..i].iter().any(|q| &q.id == after) {
                return Err(format!("{key}.{}: after {after} is not an earlier parameter", p.id));
            }
        }
    }
    let mut shader_ids: Vec<(String, String)> = Vec::new();
    for p in &params_json {
        let uniform = opt_str(p, "shaderId", "");
        let param_id = opt_str(p, "id", "");
        if !uniform.trim().is_empty() && !param_id.trim().is_empty() && uniform != param_id {
            shader_ids.push((uniform, param_id));
        }
    }
    let bound_sksl = sksl.as_ref().map(|s| bind_uniforms(&without_version(s), &shader_ids));
    let st = stages(&key, json, &parsed, open_image)?;
    let bound_passes: Vec<EffectPass> = st
        .passes
        .iter()
        .map(|p| EffectPass {
            sksl: p.sksl.as_ref().map(|s| bind_uniforms(&without_version(s), &shader_ids)),
            ..p.clone()
        })
        .collect();
    let presets_json = arr(json, "presets");
    let mut presets = Vec::new();
    for pj in &presets_json {
        presets.push(preset(&key, &parsed, pj)?);
    }
    let aliases: Vec<String> = arr(json, "aliases")
        .iter()
        .filter_map(|v| v.as_str().map(|s| s.to_string()))
        .filter(|s| !s.trim().is_empty())
        .collect();
    let mut also_in: Vec<String> = Vec::new();
    for v in arr(json, "also") {
        if let Some(s) = v.as_str() {
            if !CATEGORIES.contains(&s) || Some(s.to_string()) == category {
                return Err(format!("{key}: unknown also category {s}"));
            }
            also_in.push(s.to_string());
        }
    }
    let mut shortcuts: Vec<EffectShortcut> = Vec::new();
    for sj in arr(json, "shortcuts") {
        let mut also: Vec<String> = Vec::new();
        for v in arr(sj, "also") {
            if let Some(s) = v.as_str() {
                if !CATEGORIES.contains(&s) {
                    return Err(format!("{key} shortcut: unknown category {s}"));
                }
                also.push(s.to_string());
            }
        }
        shortcuts.push(EffectShortcut {
            key: get_str(sj, "key").unwrap_or("").to_string(),
            name: get_str(sj, "name").unwrap_or("").to_string(),
            description: opt_str(sj, "description", ""),
            since: {
                let s = opt_str(sj, "since", "");
                if s.trim().is_empty() {
                    None
                } else {
                    Some(s)
                }
            },
            also,
        });
    }
    let page_name = opt_str(json, "name", &key);
    let page: String = page_name.to_lowercase().chars().filter(|c| c.is_ascii_alphanumeric()).collect();
    Ok(EffectDefinition {
        id: format!("absent.{key}"),
        key,
        name: page_name,
        category,
        description: opt_str(json, "description", ""),
        params: parsed,
        sksl: if native { None } else { bound_sksl },
        native,
        status: "ok".to_string(),
        since: {
            let s = opt_str(json, "since", "");
            if s.trim().is_empty() {
                None
            } else {
                Some(s)
            }
        },
        presets,
        page,
        shortcuts,
        also_in,
        aliases,
        added_picture: None,
        added_hero: None,
        added_author: String::new(),
        added_creator: String::new(),
        added_version: 1,
        added_pack: None,
        added_modified: 0,
        added_moves: false,
        passes: bound_passes,
        images: st.images,
        repeat: st.repeat,
        condition: st.condition,
        resource_paths: Vec::new(),
        apply_to_children: opt_bool(json, "applyToChildren"),
        shortcut: None,
    })
}

pub fn parse_definition_file(json_text: &str) -> Res<EffectDefinition> {
    let v: Value = serde_json::from_str(json_text).map_err(|e| e.to_string())?;
    parse_definition_category(&v)
}

#[cfg(test)]
mod tests {
    use super::*;

    const SAMPLE: &str = r#"{"id":"ascii","name":"ASCII","category":"drawing","since":"5.0.0","description":"demo",
    "params":[
      {"id":"cell","label":"Size","type":"float","default":12,"min":4,"max":200,"step":0.5,"pixels":true},
      {"id":"charset","label":"Characters","type":"choice","default":0,"options":["Detailed","Simple"]},
      {"id":"characters","label":"Custom","type":"text","default":" .:-=+*#%@","when":{"charset":[4]}},
      {"id":"invert","label":"Invert","type":"switch","default":false}
    ],
    "presets":[{"name":"Terminal","params":{"charset":1}}],
    "sksl":"uniform float cell; half4 main(){ return half4(cell); }"}"#;

    #[test]
    fn parses_sample_pack() {
        let d = parse_definition_file(SAMPLE).unwrap();
        assert_eq!(d.id, "absent.ascii");
        assert_eq!(d.params.len(), 4);
        assert_eq!(d.params[0].default, "12.000000");
        assert_eq!(d.params[1].kind, "choice");
        assert_eq!(d.params[2].show_when, Some(("charset".to_string(), vec![4])));
        assert_eq!(d.presets[0].values[0].1, "1.000000");
        assert_eq!(d.origin(), "Ruschtt");
        assert!(d.runtime_xml().contains("absent.ascii"));
    }

    #[test]
    fn rejects_unknown_category_and_missing_shader() {
        assert!(parse_definition_file(r#"{"id":"x","category":"nope","sksl":"x"}"#).is_err());
        assert!(parse_definition_file(r#"{"id":"x","category":"color"}"#).unwrap_err().contains("no shader"));
    }
}
