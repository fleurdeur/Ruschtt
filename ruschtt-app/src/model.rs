//! App-layer scene model in Rust: `Scene`/`Layer` over the core XML tree,
//! mirroring the Kotlin model (`model/Scene.kt`), keyframe tracks
//! (`model/Keyframes.kt`) and frame mapping. This is the data layer the
//! Rust editor UI and renderer build on — the Kotlin/Compose model layer
//! is not involved anywhere in this app.

use ruschtt_core::timing::{self, Keyframe};
use ruschtt_core::xml::XmlNode;

pub const LAYER_TAGS: [&str; 9] = [
    "shape", "text", "drawing", "embedScene", "camera", "audio", "nullobj", "model", "light",
];

pub fn parse_kotlin_long(s: &str) -> Option<i64> {
    let t = s.trim_matches(|c: char| c <= ' ');
    t.parse::<i64>().ok()
}

pub fn parse_kotlin_int(s: &str) -> Option<i32> {
    let t = s.trim_matches(|c: char| c <= ' ');
    t.parse::<i32>().ok()
}

pub fn frame_of_ms(time_ms: i64, fps: i32) -> i64 {
    ((time_ms + 1) * fps as i64 + 999) / 1000 - 1
}

#[derive(Clone, Debug)]
pub struct Scene {
    pub node: XmlNode,
}

impl Scene {
    pub fn new(node: XmlNode) -> Scene {
        Scene { node }
    }
    pub fn parse(xml: &str) -> Result<Scene, ruschtt_core::xml::XmlError> {
        Ok(Scene { node: ruschtt_core::xml::parse_xml(xml)? })
    }
    pub fn title(&self) -> &str {
        self.node.attr("title").unwrap_or("")
    }
    pub fn width(&self) -> i32 {
        self.node.attr("width").and_then(parse_kotlin_int).unwrap_or(1080)
    }
    pub fn height(&self) -> i32 {
        self.node.attr("height").and_then(parse_kotlin_int).unwrap_or(1080)
    }
    pub fn fps(&self) -> i32 {
        self.node.attr("fps").and_then(parse_kotlin_int).filter(|v| *v > 0).unwrap_or(30)
    }
    pub fn total_time(&self) -> i32 {
        self.node.attr("totalTime").and_then(parse_kotlin_int).unwrap_or(0)
    }
    pub fn bg_color(&self) -> i32 {
        timing::parse_color(self.node.attr("bgcolor")).unwrap_or(0)
    }
    pub fn depth_order(&self) -> bool {
        self.node.attr("depthOrder") == Some("true")
    }
    pub fn layers(&self) -> Vec<Layer> {
        self.node
            .children
            .iter()
            .filter(|c| LAYER_TAGS.contains(&c.name.as_str()))
            .map(|c| Layer::new(c.clone()))
            .collect()
    }
    pub fn layer(&self, id: i64) -> Option<Layer> {
        self.layers().into_iter().find(|l| l.id() == id)
    }
    pub fn layer_at(&self, id: i64, time_ms: i32) -> Option<Layer> {
        self.layer(id).map(|l| l.at(time_ms, self.fps()))
    }
    pub fn bookmarks(&self) -> Vec<i32> {
        let mut out: Vec<i32> = self
            .node
            .children
            .iter()
            .filter(|c| c.name == "bookmark")
            .filter_map(|c| c.attr("t").and_then(parse_kotlin_int))
            .collect();
        out.sort();
        out
    }
    pub fn frame_start(&self, frame: i32) -> i32 {
        ((frame as i64 * 1000) / self.fps() as i64) as i32
    }
    pub fn frame_at(&self, time_ms: i32) -> i32 {
        frame_of_ms(time_ms as i64, self.fps()) as i32
    }
    pub fn frame_time(&self, frame: i32) -> i32 {
        ((2 * frame as i64 + 1) * 500 / self.fps() as i64) as i32
    }
    pub fn frame_end(&self, frame: i32) -> i32 {
        self.frame_start(frame + 1) - 1
    }
}

#[derive(Clone, Debug)]
pub struct Layer {
    pub node: XmlNode,
    /// Normalized local time (0..1 over the layer span), as in Kotlin `Layer.t`.
    pub t: f32,
    /// Frame snap range around `t` (Kotlin `Layer.snap`).
    pub snap: (f32, f32),
}

impl Layer {
    pub fn new(node: XmlNode) -> Layer {
        Layer { node, t: 0.0, snap: (0.0, 0.0) }
    }
    pub fn at(&self, time_ms: i32, fps: i32) -> Layer {
        let length = (self.end_time() - self.start_time()).max(1) as f32;
        let frame = frame_of_ms(time_ms as i64, fps);
        let edge = |f: i64| -> f32 { ((f * 1000 / fps as i64) as f32 - self.start_time() as f32 - 0.5) / length };
        Layer {
            node: self.node.clone(),
            t: (time_ms - self.start_time()) as f32 / length,
            snap: (edge(frame), edge(frame + 1)),
        }
    }
    pub fn time_of(&self, time: f32) -> i32 {
        (self.start_time() as f32 + time * (self.end_time() - self.start_time()) as f32).round_ties_even() as i32
    }
    pub fn hidden(&self) -> bool {
        self.node.attr("hidden") == Some("true")
    }
    pub fn locked(&self) -> bool {
        self.node.attr("lock") == Some("all")
    }
    pub fn timing_locked(&self) -> bool {
        matches!(self.node.attr("lock"), Some("all") | Some("timing"))
    }
    pub fn mixes_pieces(&self) -> bool {
        self.node.attr("mixPieces") != Some("false")
    }
    pub fn fill_type(&self) -> &str {
        self.node.attr("fillType").unwrap_or("none")
    }
    pub fn shape(&self) -> &str {
        self.node.attr("s").unwrap_or("")
    }
    pub fn label(&self) -> String {
        match self.node.attr("label") {
            Some(l) => l.to_string(),
            None => {
                if self.kind() == "text" {
                    self.node.text.clone()
                } else {
                    String::new()
                }
            }
        }
    }
    pub fn active_at_ms(&self, time_ms: i32) -> bool {
        !self.hidden() && time_ms >= self.start_time() && time_ms <= self.end_time()
    }
    pub fn transform(&self, name: &str, defaults: &[f32]) -> Vec<f32> {
        let node = self.node.child("transform").and_then(|t| t.child(name));
        let text = node.and_then(|n| {
            let keys = keyframes_of(n);
            timing::value_at_track(&keys, self.t, n.attr("value"), n.attr("loop"), n.attr("loopPause"))
        });
        timing::floats(text.as_deref(), defaults)
    }
    pub fn location(&self) -> Vec<f32> {
        self.transform("location", &[0.0, 0.0, 0.0])
    }
    pub fn pivot(&self) -> Vec<f32> {
        self.transform("pivot", &[0.0, 0.0, 0.0])
    }
    pub fn scale_xy(&self) -> Vec<f32> {
        self.transform("scale", &[1.0, 1.0])
    }
    pub fn opacity(&self) -> f32 {
        self.transform("opacity", &[1.0])[0]
    }
    pub fn rotation(&self) -> f32 {
        -self.transform("rotation", &[0.0])[0]
    }
    pub fn skew(&self) -> Vec<f32> {
        self.transform("skew", &[0.0, 0.0])
            .iter()
            .map(|v| v.to_degrees())
            .collect()
    }
    pub fn tilt(&self) -> Vec<f32> {
        self.transform("tilt", &[0.0, 0.0])
    }
    pub fn fill_color(&self) -> i32 {
        let text = self.node.child("fillColor").and_then(|n| {
            let keys = keyframes_of(n);
            timing::value_at_track(&keys, self.t, n.attr("value"), n.attr("loop"), n.attr("loopPause"))
        });
        timing::parse_color(text.as_deref()).unwrap_or(-1)
    }
    pub fn media_time_ms(&self, time_ms: f64) -> f64 {
        self.timing(None).media_ms(time_ms - self.start_time() as f64)
    }
    pub fn id(&self) -> i64 {
        self.node.attr("id").and_then(parse_kotlin_long).unwrap_or(0)
    }
    pub fn kind(&self) -> &str {
        &self.node.name
    }
    pub fn start_time(&self) -> i32 {
        self.node.attr("startTime").and_then(parse_kotlin_int).unwrap_or(0)
    }
    pub fn end_time(&self) -> i32 {
        (self.node.attr("endTime").and_then(parse_kotlin_int).unwrap_or(0)).max(self.start_time())
    }
    pub fn link(&self) -> Option<&str> {
        self.node.attr("link")
    }
    pub fn active_at(&self, time_ms: f64) -> bool {
        let t = time_ms;
        t >= self.start_time() as f64 && t < self.end_time() as f64
    }
    pub fn local_time(&self, time_ms: f64) -> f64 {
        time_ms - self.start_time() as f64
    }
    /// Media origin in ms: `mediaFill.inTime` else node `inTime` else 0
    /// (VideoTiming's origin), finite values only.
    pub fn media_origin_ms(&self) -> f64 {
        self.node.attr("inTime").and_then(|s| ruschtt_core::numbers::finite_double(Some(s))).unwrap_or(0.0)
    }
    pub fn keyframes(&self) -> Vec<Keyframe> {
        keyframes_of(&self.node)
    }
    pub fn value_at(&self, time: f32) -> Option<String> {
        timing::value_at_track(
            &self.keyframes(),
            time,
            self.node.attr("value"),
            self.node.attr("loop"),
            self.node.attr("loopPause"),
        )
    }
    pub fn timing(&self, remap: Option<Box<dyn Fn(f32) -> Option<f64>>>) -> timing::VideoTiming {
        let speed_keys: Vec<(f32, String, Option<String>)> = self
            .node
            .child("speedMap")
            .map(|m| {
                keyframes_of(m)
                    .into_iter()
                    .map(|k| (k.t, k.v, k.e))
                    .collect()
            })
            .unwrap_or_default();
        let constant = self
            .node
            .child("speedMap")
            .and_then(|m| m.attr("value"))
            .and_then(|s| ruschtt_core::numbers::finite_double(Some(s)))
            .or_else(|| self.node.attr("speed").and_then(|s| ruschtt_core::numbers::finite_double(Some(s))))
            .unwrap_or(1.0);
        timing::VideoTiming::new(
            self.media_origin_ms(),
            (self.end_time() - self.start_time()) as f64,
            &speed_keys,
            constant.clamp(timing::SLOWEST_SPEED, timing::FASTEST_SPEED),
            remap,
        )
    }
}

pub fn keyframes_of(node: &XmlNode) -> Vec<Keyframe> {
    let mut out: Vec<Keyframe> = Vec::new();
    for n in node.children.iter().filter(|c| c.name == "kf") {
        // Kotlin keyTime: missing/unparseable t -> 0 (kept); parsed but
        // non-finite -> the keyframe is dropped.
        let t = match n.attr("t") {
            Some(s) => match ruschtt_core::numbers::java_parse_f32(s) {
                Some(v) if v.is_finite() => v,
                Some(_) => continue,
                None => 0.0,
            },
            None => 0.0,
        };
        let extra: Vec<(String, String)> = n
            .attrs
            .iter()
            .filter(|(k, _)| !matches!(k.as_str(), "t" | "v" | "e" | "gen"))
            .cloned()
            .collect();
        out.push(Keyframe {
            t,
            v: n.attr("v").unwrap_or("").to_string(),
            e: n.attr("e").map(|s| s.to_string()),
            gen: n.attr("gen").map(|s| s.to_string()),
            extra,
        });
    }
    out.sort_by(|a, b| a.t.partial_cmp(&b.t).unwrap_or(std::cmp::Ordering::Equal));
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn scene_and_layer_basics() {
        let scene = Scene::parse(
            "<scene width=\"1920\" height=\"1080\" fps=\"60\"><text id=\"5\" startTime=\"100\" endTime=\"900\" value=\"hi\"/></scene>",
        )
        .unwrap();
        assert_eq!(scene.width(), 1920);
        assert_eq!(scene.fps(), 60);
        let layers = scene.layers();
        assert_eq!(layers.len(), 1);
        assert_eq!(layers[0].id(), 5);
        assert_eq!(layers[0].kind(), "text");
        assert_eq!(scene.frame_at(1000), 60);
        assert_eq!(scene.frame_start(60), 1000);
    }

    #[test]
    fn keyframe_value_at_interpolates() {
        let layer = Layer::new(
            ruschtt_core::xml::parse_xml(
                "<text value=\"0\"><kf t=\"0\" v=\"0\"/><kf t=\"1\" v=\"10\"/></text>",
            )
            .unwrap(),
        );
        assert_eq!(layer.value_at(0.5).as_deref(), Some("5.000000"));
    }
}
