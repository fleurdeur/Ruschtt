//! ValueLink resolution: Rust port of `LinkedValue`/`LinkAnim` from
//! `scene.cpp` plus the Kotlin `ValueLinks.kt` node helpers.
//!
//! The C++ uses a thread-local LinkContext + placement gating driven by
//! `Anim.linkRole/linkStart/linkEnd`; here those owner parameters are passed
//! explicitly to `resolve`. Placement-gated EffectivePlacement modes are
//! approximated with the full placement (documented in MAP.md).

use crate::camera::Placement;
use crate::scene::{effective_placement, Anim, SceneLayer, ValueLink, K_EFFECT_SLOT, K_LOCATION, K_OPACITY, K_ROTATION, K_SCALE};
use crate::xml::XmlNode;
use std::collections::HashMap;

pub struct LinkContext<'a> {
    pub layers: &'a [SceneLayer],
    by_id: HashMap<i64, usize>,
}

impl<'a> LinkContext<'a> {
    pub fn new(layers: &'a [SceneLayer]) -> LinkContext<'a> {
        let mut by_id = HashMap::new();
        for (i, l) in layers.iter().enumerate() {
            by_id.insert(l.id, i);
        }
        LinkContext { layers, by_id }
    }
    pub fn layer(&self, id: i64) -> Option<&'a SceneLayer> {
        self.by_id.get(&id).map(|&i| &self.layers[i])
    }
    fn link_anim<'b>(&self, l: &'b SceneLayer, link: &ValueLink) -> Option<&'b Anim> {
        match link.slot {
            K_EFFECT_SLOT => {
                if link.effect < 0 || link.effect as usize >= l.effects.len() {
                    return None;
                }
                l.effects[link.effect as usize].prop(&link.property).map(|p| &p.anim)
            }
            K_LOCATION => Some(&l.location),
            K_SCALE => Some(&l.scale),
            K_ROTATION => Some(&l.rotation),
            K_OPACITY => Some(&l.opacity),
            crate::scene::K_PIVOT => Some(&l.pivot),
            crate::scene::K_TILT => Some(&l.tilt),
            crate::scene::K_SKEW => Some(&l.skew),
            _ => None,
        }
    }
}

struct State<'a> {
    ctx: &'a LinkContext<'a>,
    stack: Vec<(usize, i32)>,
    work: usize,
    cycle: bool,
}

/// Owner timing for an Anim: (start_ms, end_ms, role) like linkStart/End/Role.
#[derive(Clone, Copy)]
pub struct OwnerTiming {
    pub start_ms: f64,
    pub end_ms: f64,
    pub role: i32,
}

impl OwnerTiming {
    pub fn of_layer(l: &SceneLayer) -> OwnerTiming {
        OwnerTiming { start_ms: l.start_time as f64, end_ms: l.end_time as f64, role: 0 }
    }
}

pub fn resolve(ctx: &LinkContext, anim: &Anim, component: i32, t: f32, fallback: f32, owner: OwnerTiming) -> Option<f32> {
    let mut st = State { ctx, stack: Vec::new(), work: 0, cycle: false };
    linked_value(&mut st, anim, component, t, fallback, owner, 0)
}

fn linked_value(st: &mut State, anim: &Anim, component: i32, t: f32, fallback: f32, owner: OwnerTiming, depth: usize) -> Option<f32> {
    if !t.is_finite() {
        return None;
    }
    let link = anim.links.iter().find(|l| l.component == component)?;
    if depth >= 64 {
        st.cycle = true;
        return None;
    }
    if depth == 0 {
        st.work = 0;
    }
    st.work += 1;
    if st.work > 16384 {
        st.cycle = true;
        return None;
    }
    let key = (anim as *const Anim as usize, component);
    if st.stack.contains(&key) {
        st.cycle = true;
        return None;
    }
    let source = st.ctx.layer(link.layer)?;
    let from = st.ctx.link_anim(source, link);
    if from.is_none() && (link.slot != K_EFFECT_SLOT || link.effect < 0 || link.effect as usize >= source.effects.len()) {
        return None;
    }
    let root = depth == 0;
    if root {
        st.cycle = false;
    }
    st.stack.push(key);
    let time = owner.start_ms + t as f64 * (owner.end_ms - owner.start_ms) - link.delay as f64 * 1000.0;
    let at = source.local_time(time);
    let slot = link.slot;
    let fb = if slot == K_SCALE || slot == K_OPACITY { 1.0 } else { link.fallback };
    let moves = slot == K_LOCATION || slot == K_SCALE || slot == K_ROTATION;
    let path = moves && crate::motion::follows_path(source);
    let placed = moves && (source.parent != 0 || path);
    let mut v = match from {
        Some(a) if !placed => {
            // C++ anim->get would itself resolve nested links; recurse.
            match linked_value(st, a, link.source_component, at, fb, OwnerTiming::of_layer(source), depth + 1) {
                Some(nested) => nested,
                None => a.get(link.source_component, at, fb),
            }
        }
        _ => fb,
    };
    let _ = fallback;
    if moves {
        let p: Placement = if placed {
            effective_placement(st.ctx.layers, source, time)
        } else {
            let mut p = Placement { scale: [1.0, 1.0], ..Placement::default() };
            if slot == K_LOCATION {
                if source.effects.iter().any(|e| !e.hidden && e.id == "absent.randomdisplace") {
                    p.location = [source.location.get(0, at, 0.0), source.location.get(1, at, 0.0)];
                    p.z = source.location.get(2, at, 0.0);
                }
                if link.source_component == 2 {
                    p.z = v;
                } else if link.source_component == 1 {
                    p.location[1] = v;
                } else {
                    p.location[0] = v;
                }
            } else if slot == K_SCALE {
                p.scale = [v, v];
            } else {
                p.rotation = v;
            }
            let mut p2 = p;
            crate::motion::apply_motion(source, time, &mut p2, 0);
            p2
        };
        if slot == K_LOCATION {
            v = if link.source_component == 2 { p.z } else if link.source_component == 1 { p.location[1] } else { p.location[0] };
        }
        if slot == K_SCALE {
            v = if link.source_component == 1 { p.scale[1] } else { p.scale[0] };
        }
        if slot == K_ROTATION {
            v = -p.rotation;
        }
    } else if slot == K_OPACITY {
        v *= crate::motion::motion_opacity(source, time);
    }
    st.stack.pop();
    let sign = if owner.role == 4 { -1.0 } else { 1.0 };
    let value = (v * link.multiply + link.add) * sign;
    if !st.cycle && value.is_finite() {
        Some(value)
    } else {
        None
    }
}

/// `Anim::get` with link resolution first (scene.cpp semantics).
pub fn get_linked(ctx: &LinkContext, anim: &Anim, component: i32, t: f32, fallback: f32, owner: OwnerTiming) -> f32 {
    if !anim.links.is_empty() {
        if let Some(v) = resolve(ctx, anim, component, t, fallback, owner) {
            return v;
        }
    }
    anim.get(component, t, fallback)
}

// ---- Kotlin ValueLinks.kt helpers on XmlNode --------------------------------

#[derive(Clone, Debug, PartialEq)]
pub enum PropKind {
    Transform,
    Effect,
}

#[derive(Clone, Debug, PartialEq)]
pub struct NumberRef {
    pub kind: PropKind,
    pub property: String,
    pub effect_index: i32,
    pub component: i32,
}

pub fn node_value_link(node: &XmlNode, component: i32) -> Option<ValueLink> {
    let n = node.children.iter().find(|c| {
        c.name == "valueLink" && c.attr("component").and_then(|v| v.parse::<i32>().ok()).unwrap_or(0) == component
    })?;
    let kind = n.attr("kind")?.to_lowercase();
    let parse_f = |key: &str, fb: f32| -> f32 {
        n.attr(key).and_then(|v| v.parse::<f32>().ok()).filter(|v| v.is_finite()).unwrap_or(fb)
    };
    Some(ValueLink {
        component,
        source_component: n.attr("sourceComponent").and_then(|v| v.parse::<i32>().ok()).unwrap_or(0),
        effect: n.attr("effect").and_then(|v| v.parse::<i32>().ok()).unwrap_or(-1),
        slot: crate::scene::slot_of(&kind, n.attr("property").unwrap_or("")),
        layer: n.attr("layer")?.parse::<i64>().ok()?,
        kind,
        property: n.attr("property")?.to_string(),
        multiply: parse_f("multiply", 1.0),
        add: parse_f("add", 0.0),
        delay: parse_f("delay", 0.0),
        fallback: parse_f("fallback", 0.0),
    })
}

pub fn without_value_links(node: &XmlNode, ids: &[i64]) -> XmlNode {
    if node.name == "scene" {
        return node.clone();
    }
    let mut out = node.clone();
    out.children = node
        .children
        .iter()
        .filter(|c| !(c.name == "valueLink" && c.attr("layer").and_then(|v| v.parse::<i64>().ok()).map(|id| ids.contains(&id)).unwrap_or(false)))
        .map(|c| without_value_links(c, ids))
        .collect();
    out
}

pub fn without_any_value_links(node: &XmlNode) -> XmlNode {
    let mut out = node.clone();
    out.children = node.children.iter().filter(|c| c.name != "valueLink").map(without_any_value_links).collect();
    out
}

/// canLink validation (ValueLinks.kt), simplified: transform component
/// ranges + effect-prop presence + finite scalars + cycle check via graph walk.
pub fn can_link(layers: &[SceneLayer], layer_id: i64, target: &NumberRef, link: &ValueLink) -> bool {
    let ctx_layers = layers;
    let target_layer = layers.iter().find(|l| l.id == layer_id);
    let source_layer = layers.iter().find(|l| l.id == link.layer);
    let (Some(_), Some(source)) = (target_layer, source_layer) else { return false };
    let valid = |l: &SceneLayer, kind: &PropKind, property: &str, effect: i32, component: i32| -> bool {
        match kind {
            PropKind::Transform => {
                let max = match property {
                    "location" | "pivot" => 3,
                    "scale" | "skew" | "tilt" => 2,
                    "rotation" | "opacity" => 1,
                    _ => 0,
                };
                component >= 0 && component < max
            }
            PropKind::Effect => {
                if effect < 0 || effect as usize >= l.effects.len() {
                    return false;
                }
                let e = &l.effects[effect as usize];
                match e.props.iter().find(|p| p.name == property) {
                    Some(p) => !matches!(p.typ.as_str(), "color" | "bool" | "string"),
                    None => false,
                }
            }
        }
    };
    if !valid(source, &if link.kind == "effect" { PropKind::Effect } else { PropKind::Transform }, &link.property, link.effect, link.source_component) {
        return false;
    }
    if !(0..=2).contains(&target.component) || !(0..=2).contains(&link.source_component) {
        return false;
    }
    if !link.multiply.is_finite() || !link.add.is_finite() || !link.delay.is_finite() || !link.fallback.is_finite() {
        return false;
    }
    // Cycle check: follow link chains from the source; reaching the target
    // (layer + ref) rejects the link. Depth-capped at 64 like the Kotlin.
    fn follows(
        layers: &[SceneLayer],
        id: i64,
        kind: &str,
        property: &str,
        effect: i32,
        component: i32,
        target_layer: i64,
        target: &NumberRef,
        depth: usize,
        visited: &mut Vec<(i64, String, i32, i32)>,
    ) -> bool {
        if id == target_layer && kind == target_kind_name(target) && property == target.property.as_str() && effect == target.effect_index && component == target.component {
            return true;
        }
        if depth >= 64 {
            return true;
        }
        let key = (id, format!("{kind}:{property}:{effect}"), effect, component);
        if visited.contains(&key) {
            return false;
        }
        visited.push(key);
        let Some(layer) = layers.iter().find(|l| l.id == id) else { return false };
        let anim = anim_for(layer, kind, property, effect);
        if let Some(a) = anim {
            if let Some(next) = a.links.iter().find(|l| l.component == component) {
                if follows(layers, next.layer, &next.kind.clone(), &next.property.clone(), next.effect, next.source_component, target_layer, target, depth + 1, visited) {
                    return true;
                }
            }
        }
        if kind == "transform" && property == "location" {
            for c in 0..=2usize {
                if c as i32 != component {
                    let _ = c;
                }
            }
            if layer.parent != 0 || layer.effects.iter().any(|e| !e.hidden && e.id == "absent.randomdisplace") {
                for c in 0..=2i32 {
                    if c != component && follows(layers, id, "transform", "location", -1, c, target_layer, target, depth + 1, visited) {
                        return true;
                    }
                }
            }
        }
        if kind == "transform" && layer.parent != 0 && matches!(property, "location" | "scale" | "rotation") {
            let refs: &[&str] = if property == "location" { &["location", "scale", "pivot", "rotation", "tilt"] } else { &[property] };
            for r in refs {
                let maxc = if *r == "location" { 2 } else if *r == "rotation" { 0 } else { 1 };
                for c in 0..=maxc {
                    if follows(layers, layer.parent, "transform", r, -1, c, target_layer, target, depth + 1, visited) {
                        return true;
                    }
                }
            }
        }
        false
    }
    fn target_kind_name(t: &NumberRef) -> &'static str {
        match t.kind {
            PropKind::Transform => "transform",
            PropKind::Effect => "effect",
        }
    }
    fn anim_for<'a>(l: &'a SceneLayer, kind: &str, property: &str, effect: i32) -> Option<&'a Anim> {
        match crate::scene::slot_of(kind, property) {
            K_LOCATION => Some(&l.location),
            K_SCALE => Some(&l.scale),
            K_ROTATION => Some(&l.rotation),
            K_OPACITY => Some(&l.opacity),
            crate::scene::K_PIVOT => Some(&l.pivot),
            crate::scene::K_TILT => Some(&l.tilt),
            crate::scene::K_SKEW => Some(&l.skew),
            K_EFFECT_SLOT => {
                if effect < 0 || effect as usize >= l.effects.len() {
                    None
                } else {
                    l.effects[effect as usize].prop(property).map(|p| &p.anim)
                }
            }
            _ => None,
        }
    }
    let _ = ctx_layers;
    !follows(layers, link.layer, &link.kind.clone(), &link.property.clone(), link.effect, link.source_component, layer_id, target, 0, &mut Vec::new())
}

#[cfg(test)]
mod tests {
    use super::*;

    fn scene() -> Vec<SceneLayer> {
        let xml = "<scene width=\"1080\" height=\"1920\" fps=\"30\" totalTime=\"30000\">\
            <shape id=\"1\" startTime=\"0\" endTime=\"30000\"><transform><location value=\"100,0,0\"/></transform></shape>\
            <shape id=\"2\" startTime=\"0\" endTime=\"30000\"><transform><location value=\"0,0,0\">\
            <valueLink component=\"0\" layer=\"1\" kind=\"transform\" property=\"location\" sourceComponent=\"0\" multiply=\"2\" add=\"5\"/>\
            </location></transform></shape></scene>";
        let root = crate::xml::parse_xml(xml).unwrap();
        crate::scene::parse_scene_layers(&root, 30, false)
    }

    #[test]
    fn resolves_location_x_link() {
        let layers = scene();
        let ctx = LinkContext::new(&layers);
        let target = layers.iter().find(|l| l.id == 2).unwrap();
        let v = get_linked(&ctx, &target.location, 0, 0.5, 0.0, OwnerTiming::of_layer(target));
        // source x=100 (unparented, no motion) -> 100*2+5
        assert!((v - 205.0).abs() < 1e-4, "{v}");
    }

    #[test]
    fn cycle_falls_back() {
        let xml = "<scene fps=\"30\"><shape id=\"1\" startTime=\"0\" endTime=\"10000\"><transform><location value=\"7,0,0\">\
            <valueLink component=\"0\" layer=\"1\" kind=\"transform\" property=\"location\" sourceComponent=\"0\"/>\
            </location></transform></shape></scene>";
        let root = crate::xml::parse_xml(xml).unwrap();
        let layers = crate::scene::parse_scene_layers(&root, 30, false);
        let ctx = LinkContext::new(&layers);
        let l = &layers[0];
        let v = get_linked(&ctx, &l.location, 0, 0.0, 42.0, OwnerTiming::of_layer(l));
        assert_eq!(v, 7.0);
    }

    #[test]
    fn strip_links() {
        let root = crate::xml::parse_xml("<scene><shape id=\"2\"><transform><location value=\"0,0,0\"><valueLink layer=\"1\"/></location></transform></shape></scene>").unwrap();
        // Kotlin: withoutValueLinks is a no-op on the scene node itself.
        assert_eq!(without_value_links(&root, &[1]).children[0].children[0].children[0].children.len(), 1);
        let shape = &root.children[0];
        let stripped = without_value_links(shape, &[1]);
        assert_eq!(stripped.children[0].children[0].children.len(), 0);
        let any = without_any_value_links(&root);
        assert_eq!(any.children[0].children[0].children[0].children.len(), 0);
    }
}
