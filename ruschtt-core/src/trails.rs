//! Rust port of the scalar budget/fit logic in `shared/cpp/trails.h`
//! (the frame-image cache policy). Image storage itself stays with the
//! renderer; here frames are tracked by dimensions only, which is all the
//! fit/size/share arithmetic needs.

use std::collections::BTreeMap;

pub const K_SLACK: f32 = 1.25;
pub const K_THIN: f32 = 0.7;
pub const K_SPARE: f64 = 2.0;

#[derive(Clone, Debug)]
pub struct LayerMeta {
    pub tags: Vec<i64>,
    pub want: BTreeMap<i64, f32>,
    pub frames: BTreeMap<i64, (i32, i32)>, // tag -> (width, height)
    pub width: i32,
    pub height: i32,
    pub gain: f32,
    pub fit: f64,
}

impl Default for LayerMeta {
    fn default() -> Self {
        LayerMeta {
            tags: Vec::new(),
            want: BTreeMap::new(),
            frames: BTreeMap::new(),
            width: 0,
            height: 0,
            gain: 1.0,
            fit: 1.0,
        }
    }
}

pub fn layer_bytes(layer: &LayerMeta) -> usize {
    layer.frames.values().map(|&(w, h)| 4usize * w.max(0) as usize * h.max(0) as usize).sum()
}

pub fn size_for(layer: &LayerMeta, tag: i64) -> (i32, i32) {
    let want = layer.want.get(&tag).copied();
    let scale = (1.0f64).min(want.map(|w| w as f64 * layer.fit).unwrap_or(1.0));
    (
        ((layer.width as f64 * scale) as i32).max(1),
        ((layer.height as f64 * scale) as i32).max(1),
    )
}

pub fn fit(layer: &mut LayerMeta, width: i32, height: i32, share: usize) {
    layer.width = width;
    layer.height = height;
    let room = share as f64 / (4.0 * width.max(1) as f64 * height.max(1) as f64);
    let cost = |fit: f64| -> f64 {
        layer
            .want
            .values()
            .map(|&want| ((want as f64 * fit).min(1.0)).powi(2))
            .sum()
    };
    let (mut low, mut high) = (0.0f64, K_SPARE);
    if cost(high) > room {
        for _ in 0..24 {
            let mid = (low + high) / 2.0;
            if cost(mid) > room {
                high = mid;
            } else {
                low = mid;
            }
        }
        high = low;
    }
    layer.fit = high;
}

pub fn thin(layer: &LayerMeta, tag: i64) -> bool {
    match layer.frames.get(&tag) {
        None => true,
        Some(&(w, _)) => (w as f32) < size_for(layer, tag).0 as f32 * K_THIN,
    }
}

pub struct Trails {
    pub layer_budget: usize,
    pub budget: usize,
    pub layers: BTreeMap<(String, i64), LayerMeta>,
}

impl Default for Trails {
    fn default() -> Self {
        Trails { layer_budget: 24 << 20, budget: 48 << 20, layers: BTreeMap::new() }
    }
}

impl Trails {
    pub fn bytes(&self) -> usize {
        self.layers.values().map(layer_bytes).sum()
    }
    pub fn share(&self) -> usize {
        self.layer_budget.min(self.budget / self.layers.len().max(1))
    }
    pub fn fit_layer(&self, layer: &mut LayerMeta, width: i32, height: i32) {
        fit(layer, width, height, self.share());
    }
    /// `plan` want-map computation (without image tidy/keep, which need a
    /// renderer): registers tags/gains and refits. Returns present tags.
    pub fn plan_wants(&mut self, key: (String, i64), shown: i64, tags: &[i64], step: f32) {
        let layer = self.layers.entry(key).or_default();
        layer.tags = tags.to_vec();
        layer.want.clear();
        let gain = layer.gain;
        let need = |copy: i32| gain * step.max(0.01).powf(copy as f32);
        for (i, &tag) in tags.iter().enumerate() {
            let v = need(i as i32 + 1);
            let e = layer.want.entry(tag).or_insert(v);
            if v > *e {
                *e = v;
            }
        }
        let v1 = need(1);
        let e = layer.want.entry(shown).or_insert(v1);
        if v1 > *e {
            *e = v1;
        }
    }
    pub fn at_tag(&mut self, uri: &str, layer_id: i64, copy: i32, gain: f32) -> Option<i64> {
        let layer = self.layers.get_mut(&(uri.to_string(), layer_id))?;
        layer.gain = gain.clamp(1.0, 8.0);
        if copy < 1 || copy > layer.tags.len() as i32 || layer.frames.is_empty() {
            return None;
        }
        let tag = layer.tags[(copy - 1) as usize];
        // nearest frame at-or-before, else first frame after (mirrors lower_bound logic)
        let before = layer.frames.keys().rev().find(|&&t| t <= tag).copied();
        let after = layer.frames.keys().find(|&&t| t > tag).copied();
        match (before, after) {
            (Some(b), Some(a)) => Some(if tag - b <= a - tag { b } else { a }),
            (Some(b), None) => Some(b),
            (None, Some(a)) => Some(a),
            (None, None) => None,
        }
    }
    pub fn drop(&mut self, key: &(String, i64)) {
        self.layers.remove(key);
    }
    pub fn drop_uri(&mut self, uri: &str) {
        self.layers.retain(|k, _| k.0 != uri);
    }
    pub fn clear(&mut self) {
        self.layers.clear();
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn fit_and_size() {
        let mut layer = LayerMeta { width: 100, height: 50, ..Default::default() };
        layer.want.insert(1, 1.0);
        fit(&mut layer, 100, 50, 4 * 100 * 50);
        assert_eq!(layer.fit, K_SPARE);
        let mut roomy = LayerMeta { width: 100, height: 50, fit: 0.5, ..Default::default() };
        roomy.want.insert(7, 1.0);
        assert_eq!(size_for(&roomy, 7), (50, 25));
        // missing tag -> scale 1 regardless of fit (C++ Size semantics)
        assert_eq!(size_for(&roomy, 99), (100, 50));
    }

    #[test]
    fn plan_and_at() {
        let mut t = Trails::default();
        t.plan_wants(("uri".into(), 1), 10, &[10, 20, 30], 0.5);
        let layer = t.layers.get(&("uri".into(), 1)).unwrap();
        assert!(layer.want[&10] >= layer.want[&20]);
        assert!(layer.want[&20] >= layer.want[&30]);
    }
}
