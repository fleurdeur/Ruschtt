//! Ruschtt — completely-Rust Android video editor app.
//!
//! No Kotlin, no C++, no Gradle, no JNI: a NativeActivity written in Rust
//! (android-activity), CPU-rendered with softbuffer, text via fontdue.
//! Engine logic (easing, speed curves, textanim timing, audio DSP, …)
//! comes from the `ruschtt-core` crate in this repo.

#![allow(clippy::all)]

use std::time::{Duration, Instant};

use android_activity::{AndroidApp, InputStatus, MainEvent, PollEvent};
use ruschtt_core as core;

mod model;

const FONT_BYTES: &[u8] = include_bytes!("../assets/font.ttf");
const CATALOGUE_BYTES: &[u8] = include_bytes!("../assets/catalogue.json");
const APP_VERSION: &str = env!("CARGO_PKG_VERSION");

fn load_catalogue() -> std::collections::HashMap<String, core::effects::EffectDefinition> {
    let mut map = std::collections::HashMap::new();
    if let Ok(serde_json::Value::Array(items)) = serde_json::from_slice::<serde_json::Value>(CATALOGUE_BYTES) {
        for item in items {
            if let Ok(def) = core::effects::parse_definition_file(&item.to_string()) {
                map.insert(def.id.clone(), def);
            }
        }
    }
    map
}

// Schnitt's root screens (MainActivity.setContent), ported to Rust.
#[derive(Clone, Copy, PartialEq, Eq, Debug)]
enum Screen {
    Home,
    Editor,
    Export,
    Settings,
}

#[derive(Clone, Copy, PartialEq, Eq, Debug)]
enum HomePage {
    Projects,
    Templates,
    Tools,
    Community,
}

#[derive(Clone, Copy, PartialEq, Eq, Debug)]
enum EditorPanel {
    Tools,
    Transform,
    FillColor,
    Shape,
    EditText,
    BorderShadow,
    Opacity,
    Effects,
    Camera,
    Crop,
    Speed,
}

impl EditorPanel {
    const ALL: [EditorPanel; 11] = [
        EditorPanel::Tools,
        EditorPanel::Transform,
        EditorPanel::FillColor,
        EditorPanel::Shape,
        EditorPanel::EditText,
        EditorPanel::BorderShadow,
        EditorPanel::Opacity,
        EditorPanel::Effects,
        EditorPanel::Camera,
        EditorPanel::Crop,
        EditorPanel::Speed,
    ];
    fn title(self) -> &'static str {
        match self {
            EditorPanel::Tools => "Layer tools",
            EditorPanel::Transform => "Transform",
            EditorPanel::FillColor => "Fill & Color",
            EditorPanel::Shape => "Shape Options",
            EditorPanel::EditText => "Edit Text",
            EditorPanel::BorderShadow => "Frame & Shadow",
            EditorPanel::Opacity => "Opacity",
            EditorPanel::Effects => "Effects",
            EditorPanel::Camera => "Camera Options",
            EditorPanel::Crop => "Crop",
            EditorPanel::Speed => "Time Remapping",
        }
    }
}

#[derive(Clone, Copy, PartialEq, Eq, Debug)]
enum ExportKind {
    Video,
    ImageSequence,
    Audio,
    Bundle,
}

#[derive(Debug)]
struct UiState {
    screen: Screen,
    home_page: HomePage,
    assets_tab: bool,
    settings_drawer: bool,
    add_open: bool,
    add_tab: usize,
    panel: Option<EditorPanel>,
    trim_mode: usize,
    beat_snap: bool,
    export_kind: ExportKind,
    export_quality: usize,
    export_running: bool,
    export_done: bool,
    toast: Option<(String, Instant)>,
    scroll: usize,
}

impl UiState {
    fn new() -> UiState {
        UiState {
            screen: Screen::Home,
            home_page: HomePage::Projects,
            assets_tab: false,
            settings_drawer: false,
            add_open: false,
            add_tab: 0,
            panel: None,
            trim_mode: 0,
            beat_snap: false,
            export_kind: ExportKind::Video,
            export_quality: 1,
            export_running: false,
            export_done: false,
            toast: None,
            scroll: 0,
        }
    }
    fn toast(&mut self, msg: impl Into<String>) {
        self.toast = Some((msg.into(), Instant::now()));
    }
    fn toast_expired(&self) -> bool {
        self.toast.as_ref().map(|(_, t)| t.elapsed() > Duration::from_secs(3)).unwrap_or(true)
    }
}

const TRIM_MODES: [&str; 4] = ["Standard", "Ripple", "Rolling", "Slip"];
const ADD_TABS: [&str; 6] = ["Shape", "Media", "Audio", "Object / Asset", "Template", "Tools"];
const QUICK_TILES: [&str; 5] = ["Freehand Brush", "Pen Tool", "Text", "Captions", "Adjustment"];

#[derive(Clone, Copy, PartialEq)]
struct Rgb(u8, u8, u8);

const BG: Rgb = Rgb(13, 17, 23);
const PANEL: Rgb = Rgb(22, 28, 38);
const PANEL2: Rgb = Rgb(30, 38, 52);
const INK: Rgb = Rgb(232, 238, 245);
const MUTED: Rgb = Rgb(150, 162, 178);
const GREEN: Rgb = Rgb(74, 199, 120);
const GREEN_D: Rgb = Rgb(34, 120, 70);
const NAVY: Rgb = Rgb(24, 40, 64);

const CLIP_COLORS: [Rgb; 6] = [
    Rgb(84, 160, 255),
    Rgb(176, 132, 255),
    Rgb(255, 178, 84),
    Rgb(255, 110, 150),
    Rgb(96, 205, 190),
    Rgb(250, 225, 110),
];
const CLIP_NAMES: [&str; 6] = ["Clip A", "Clip B", "Overlay", "Text", "Audio", "B-roll"];

const DEMO_SCENE_XML: &str = concat!(
    "<scene width=\"1080\" height=\"1920\" fps=\"30\" totalTime=\"30000\">",
    "<shape id=\"1\" startTime=\"0\" endTime=\"30000\">",
    "<property name=\"size\" type=\"point\" value=\"700,700\"/>",
    "<transform><location value=\"540,760,0\"/><scale value=\"1,1\"/></transform>",
    "<fillColor value=\"#FFE0524D\"/></shape>",
    "<text id=\"2\" startTime=\"4000\" endTime=\"20000\" parent=\"1\" size=\"90\">",
    "<content>Ruschtt</content>",
    "<transform><location value=\"-260,-40,0\"><kf t=\"0\" v=\"-260,-40,0\"/><kf t=\"1\" v=\"-60,-40,0\"/></location>",
    "<scale value=\"1,1\"/></transform>",
    "<fillColor value=\"#FFFFFFFF\"/></text>",
    "<audio id=\"3\" startTime=\"0\" endTime=\"30000\"/>",
    "</scene>",
);

struct App {
    playing: bool,
    time: f64,
    speed_idx: usize,
    selected: usize,
    last_frame: Instant,
    last_w: f32,
    last_h: f32,
    font: Option<fontdue::Font>,
    layers: Vec<core::scene::SceneLayer>,
    model_layers: Vec<model::Layer>,
    model_scene: Option<model::Scene>,
    scrubbing: bool,
    export_result: std::sync::Arc<std::sync::Mutex<Option<Result<(), String>>>>,
    export_msg: Option<String>,
    update_result: std::sync::Arc<std::sync::Mutex<Option<Result<Option<core::updates::ReleaseInfo>, String>>>>,
    update_msg: Option<String>,
    latest_release: Option<core::updates::ReleaseInfo>,
    effect_defs: std::collections::HashMap<String, core::effects::EffectDefinition>,
    ui: UiState,
}

fn export_rect(w: f32, h: f32, s: f32) -> Rect {
    let _ = s;
    Rect { x: w - 170.0, y: timeline_rect(w, h).y - 52.0, width: 84.0, height: 40.0 }
}

fn updates_rect(w: f32, _h: f32, s: f32) -> Rect {
    Rect { x: w - 96.0 * s - 12.0, y: 8.0 * s, width: 96.0 * s, height: 36.0 * s }
}

/// Run a JS tool through the QuickJS host (feature `js` only; the APK
/// build enables it via ruschtt-core's js-bindgen feature + NDK env).
#[cfg(feature = "js")]
pub fn run_tool(
    source: &str,
    args_json: &str,
    function: &str,
    calls: &[&str],
    limits: core::tool_host::ToolLimits,
    host: &mut dyn core::tool_host::ToolHost,
) -> Vec<u8> {
    let req = core::js_host::ToolRequest { source, args_json, function, calls, limits };
    core::js_host::tool_run(&req, host)
}

/// Load scene XML from storage when present (<dir>/scene.xml or a
/// .absproj bundle's project.xml); otherwise the built-in demo scene.
fn load_scene_xml(dir: Option<&std::path::Path>) -> String {
    if let Some(dir) = dir {
        if let Ok(bytes) = std::fs::read(dir.join("project.absproj")) {
            if let Ok(p) = core::media::read_absproj(&bytes) {
                return p.project_xml;
            }
        }
        if let Ok(xml) = std::fs::read_to_string(dir.join("scene.xml")) {
            return xml;
        }
    }
    DEMO_SCENE_XML.to_string()
}

impl App {
    fn new() -> App {
        Self::new_with_dir(None)
    }

    fn new_with_dir(dir: Option<std::path::PathBuf>) -> App {
        let font = fontdue::Font::from_bytes(FONT_BYTES.to_vec(), fontdue::FontSettings::default()).ok();
        let scene_xml = load_scene_xml(dir.as_deref());
        let layers = core::xml::parse_xml(&scene_xml)
            .map(|root| core::scene::parse_scene_layers(&root, 30, false))
            .unwrap_or_default();
        let model_scene = model::Scene::parse(&scene_xml).ok();
        let model_layers = model_scene.as_ref().map(|s| s.layers()).unwrap_or_default();
        App {
            playing: true,
            time: 0.0,
            speed_idx: 3, // SpeedTicks index for 1.0x-ish
            selected: 1,
            last_frame: Instant::now(),
            last_w: 0.0,
            last_h: 0.0,
            font,
            layers,
            model_layers,
            model_scene,
            scrubbing: false,
            export_result: std::sync::Arc::new(std::sync::Mutex::new(None)),
            export_msg: None,
            update_result: std::sync::Arc::new(std::sync::Mutex::new(None)),
            update_msg: None,
            latest_release: None,
            effect_defs: load_catalogue(),
            ui: UiState::new(),
        }
    }

    fn start_export(&mut self) {
        self.export_msg = Some("Exporting…".to_string());
        *self.export_result.lock().unwrap() = None;
        let layers = self.layers.clone();
        let defs = self.effect_defs.clone();
        let slot = self.export_result.clone();
        let mut dir = std::env::temp_dir();
        // Android sandbox path is set by android_main via TMPDIR-like env in
        // practice temp_dir() resolves under the app cache; fall back to cwd.
        if let Ok(p) = std::env::var("RUSCHTT_EXPORT_DIR") {
            dir = std::path::PathBuf::from(p);
        }
        let out = dir.join("ruschtt-export.mp4").to_string_lossy().into_owned();
        std::thread::spawn(move || {
            let opts = core::render::RenderOptions { effects: Some(&defs), ..Default::default() };
            let frames: Vec<core::image::RgbaImage> = (0..30)
                .map(|i| core::render::render_scene(&layers, i as f64 * 1000.0 / 30.0, 270, 480, &opts))
                .collect();
            let r = core::media::mux_frames_to_mp4(&frames, 30.0, None, &out);
            let msg = match &r {
                Ok(()) => Ok(()),
                Err(e) => Err(format!("{e}")),
            };
            let _ = msg;
            *slot.lock().unwrap() = Some(r);
        });
    }

    fn start_update_check(&mut self) {
        if self.latest_release.is_some() {
            self.update_msg = Some(format!("Download: {}", core::updates::RELEASES_URL));
            return;
        }
        self.update_msg = Some("Checking for updates…".to_string());
        *self.update_result.lock().unwrap() = None;
        let slot = self.update_result.clone();
        std::thread::spawn(move || {
            let result = (|| -> Result<Option<core::updates::ReleaseInfo>, String> {
                let mut response = ureq::get(core::updates::LATEST_API_URL)
                    .header("User-Agent", concat!("Ruschtt/", env!("CARGO_PKG_VERSION")))
                    .call()
                    .map_err(|e| e.to_string())?;
                let body = response
                    .body_mut()
                    .read_to_string()
                    .map_err(|e| e.to_string())?;
                core::updates::check_latest(|_url| Ok(body), APP_VERSION)
            })();
            *slot.lock().unwrap() = Some(result);
        });
    }

    fn scrub_to(&mut self, x: f32, w: f32, h: f32) {
        let tl = timeline_rect(w, h);
        let frac = ((x - tl.x) / tl.width).clamp(0.0, 1.0);
        let total_s = self.model_scene.as_ref().map(|s| s.total_time()).unwrap_or(30000) as f64 / 1000.0;
        self.time = frac as f64 * total_s;
    }

    fn speed(&self) -> f32 {
        // tick_speed is 1-based in the core API.
        core::speed_curve::tick_speed(self.speed_idx as i32 + 1)
    }

    fn tick(&mut self) {
        if let Some(r) = self.export_result.lock().unwrap().take() {
            self.export_msg = Some(match r {
                Ok(()) => "Exported ruschtt-export.mp4".to_string(),
                Err(e) => format!("Export failed: {e}"),
            });
        }
        if let Some(r) = self.update_result.lock().unwrap().take() {
            match r {
                Ok(Some(info)) => {
                    self.update_msg = Some(format!("Update {} available — tap Update", info.tag));
                    self.latest_release = Some(info);
                }
                Ok(None) => {
                    self.update_msg = Some(format!("Ruschtt {APP_VERSION} is up to date"));
                }
                Err(e) => {
                    self.update_msg = Some(format!("Update check failed: {e}"));
                }
            }
        }
        let now = Instant::now();
        let dt = now.duration_since(self.last_frame).as_secs_f64();
        self.last_frame = now;
        if self.playing {
            self.time += dt * self.speed() as f64;
            if self.time > 30.0 {
                self.time = 0.0;
            }
        }
    }

    fn on_tap_editor(&mut self, x: f32, y: f32, w: f32, h: f32) {
        let s = (w / 400.0).clamp(0.7, 2.0);
        let px = |v: f32| (v * s).round();
        // EditorTopBar actions.
        if y < px(52.0) {
            if x < px(34.0) { self.ui.screen = Screen::Home; return; }
            if x >= w - px(190.0) && x < w - px(156.0) { self.ui.add_open = true; return; }
            if x >= w - px(156.0) && x < w - px(148.0) { self.ui.settings_drawer = true; return; }
            if x >= w - px(148.0) { self.ui.screen = Screen::Export; return; }
            return;
        }
        // Timeline toolbar pills.
        let tl = timeline_rect(w, h);
        if y >= tl.y - px(28.0) && y < tl.y - px(2.0) {
            if x >= w - px(170.0) && x < w - px(66.0) {
                self.ui.trim_mode = (self.ui.trim_mode + 1) % TRIM_MODES.len();
                self.ui.toast(TRIM_MODES[self.ui.trim_mode]);
                return;
            }
            if x >= w - px(60.0) {
                self.ui.beat_snap = !self.ui.beat_snap;
                self.ui.toast(if self.ui.beat_snap { "Beat snap on" } else { "Beat snap off" });
                return;
            }
        }
        // Inspector tab strip (aligned with preview).
        let pv = preview_rect(w, h);
        let panel_y = pv.y + pv.height + px(14.0);
        let tab_y = panel_y + px(28.0);
        if y >= tab_y && y < tab_y + px(30.0) {
            let tab_w = px(76.0);
            let mut tx = pv.x + px(8.0);
            for p in EditorPanel::ALL {
                if x >= tx && x <= tx + tab_w {
                    self.ui.panel = if self.ui.panel == Some(p) { None } else { Some(p) };
                    return;
                }
                tx += tab_w + px(6.0);
            }
        }
        let play = controls_rect(w, h, s);
        if rect_contains(play, x, y) {
            self.playing = !self.playing;
            return;
        }
        let speed = speed_rect(w, h, s);
        if rect_contains(speed, x, y) {
            self.speed_idx = (self.speed_idx + 1) % 8;
            return;
        }
        if rect_contains(export_rect(w, h, s), x, y) {
            self.start_export();
            return;
        }
        if rect_contains(updates_rect(w, h, s), x, y) {
            self.start_update_check();
            return;
        }
        // Tap on preview: hit-test in scene coords (preview shows the
        // 540x960 render = scene/2 blitted into the preview rect).
        let pv = preview_rect(w, h);
        if rect_contains(pv, x, y) && !self.layers.is_empty() {
            let sx = (x - pv.x) / pv.width * 1080.0;
            let sy = (y - pv.y) / pv.height * 1920.0;
            if let Some(id) = core::render::hit_test(&self.layers, sx, sy, self.time * 1000.0, &core::render::RenderOptions::default()) {
                if let Some(pos) = self.model_layers.iter().position(|l| l.id() == id) {
                    self.selected = pos;
                }
            }
            return;
        }
        let tl = timeline_rect(w, h);
        if rect_contains(tl, x, y) {
            self.scrubbing = true;
            self.scrub_to(x, w, h);
            let lane_h = tl.height / 3.0;
            let row = ((y - tl.y) / lane_h).floor() as i32;
            if (0..3).contains(&row) {
                let rel = (x - tl.x) / tl.width;
                let start = [0.02f32, 0.15, 0.05][row as usize];
                let idx = ((rel - start) * 4.0).floor() as i32;
                if (0..2).contains(&idx) {
                    self.selected = (row as usize * 2 + idx as usize).min(5);
                }
            }
        }
    }

    fn render(&self, buf: &mut [u32], width: u32, height: u32) {
        let (w, h) = (width as f32, height as f32);
        let mut fb = Framebuffer { buf, w: width as usize, h: height as usize };
        fb.fill(BG);
        match self.ui.screen {
            Screen::Home => draw_home(self, &mut fb, w, h),
            Screen::Editor => self.render_editor(&mut fb, w, h),
            Screen::Export => draw_export(self, &mut fb, w, h),
            Screen::Settings => draw_settings(self, &mut fb, w, h),
        }
        if self.ui.add_open {
            draw_add_popup(self, &mut fb, w, h);
        }
        if self.ui.settings_drawer {
            draw_settings_drawer(self, &mut fb, w, h);
        }
        if let Some((msg, _)) = &self.ui.toast {
            let r = Rect { x: w * 0.08, y: h - 116.0, width: w * 0.84, height: 40.0 };
            fb.rounded(r, 8.0, PANEL2);
            draw_text(&mut fb, self.font.as_ref(), msg, r.x + 12.0, r.y + 11.0, 14.0, INK);
        }
    }

    fn on_tap(&mut self, x: f32, y: f32, w: f32, h: f32) {
        if self.ui.add_open {
            tap_add_popup(self, x, y, w, h);
            return;
        }
        if self.ui.settings_drawer {
            tap_settings_drawer(self, x, y, w, h);
            return;
        }
        match self.ui.screen {
            Screen::Home => tap_home(self, x, y, w, h),
            Screen::Editor => self.on_tap_editor(x, y, w, h),
            Screen::Export => tap_export(self, x, y, w, h),
            Screen::Settings => tap_settings(self, x, y, w, h),
        }
    }

    fn render_editor(&self, mut fb: &mut Framebuffer, w: f32, h: f32) {
        let s = (w / 400.0).clamp(0.7, 2.0);
        let px = |v: f32| (v * s).round();

        // EditorTopBar (Schnitt): back, name field, tool badges, settings,
        // add layer, Export & Share.
        fb.rect(0.0, 0.0, w, px(52.0), PANEL);
        draw_text(&mut fb, self.font.as_ref(), "<", px(14.0), px(13.0), px(22.0), MUTED);
        draw_text(&mut fb, self.font.as_ref(), "New Project 4", px(44.0), px(16.0), px(18.0), INK);
        draw_text(&mut fb, self.font.as_ref(), "+", w - px(190.0), px(15.0), px(20.0), MUTED);
        draw_text(&mut fb, self.font.as_ref(), "#", w - px(156.0), px(15.0), px(20.0), MUTED);
        let share_r = Rect { x: w - px(148.0), y: px(8.0), width: px(138.0), height: px(36.0) };
        fb.rounded(share_r, 8.0 * s, GREEN_D);
        draw_text(&mut fb, self.font.as_ref(), "Export & Share", share_r.x + px(10.0), share_r.y + px(10.0), px(13.0), INK);

        // Preview area: CPU-rendered scene (ruschtt-core render.rs) at
        // quarter resolution, blitted into the preview rect.
        let pv = preview_rect(w, h);
        fb.rect(pv.x, pv.y, pv.width, pv.height, Rgb(8, 11, 16));
        fb.border(pv.x, pv.y, pv.width, pv.height, PANEL2);
        if !self.layers.is_empty() {
            let font_ref = self.font.as_ref();
            let text_provider = |l: &core::scene::SceneLayer, t: f32| -> Vec<core::path::Seg> {
                match (font_ref, &l.text) {
                    (Some(font), Some(layout)) => text_glyph_rects(font, l, layout, t),
                    _ => Vec::new(),
                }
            };
            let opts = core::render::RenderOptions {
                background: [8, 11, 16, 255],
                text_path: Some(&text_provider),
                effects: Some(&self.effect_defs),
                ..Default::default()
            };
            let frame = core::render::render_scene(&self.layers, self.time * 1000.0, 540, 960, &opts);
            fb.blit(&frame, pv);
            // Glyph-accurate text overlay (rects from the render are under
            // it; bitmaps drawn axis-aligned at mapped glyph origins).
            if let Some(font) = self.font.as_ref() {
                let measurer = FontMeasurer { font };
                for l in &self.layers {
                    if l.kind != "text" || !l.active_at(self.time * 1000.0) {
                        continue;
                    }
                    let Some(layout_in) = &l.text else { continue };
                    let t = l.local_time(self.time * 1000.0);
                    let mut layout = layout_in.clone();
                    let (shown_text, _) = core::textlayout::shown(l, t, 30, &layout.all_lines());
                    layout.content = shown_text;
                    layout.lines.clear();
                    core::textlayout::layout(&mut layout, &measurer);
                    let m = core::render::layer_matrix(&self.layers, l, self.time * 1000.0);
                    let col_anim = styles_color_of(l, t);
                    let col = Rgb(
                        (col_anim[0].clamp(0.0, 1.0) * 255.0) as u8,
                        (col_anim[1].clamp(0.0, 1.0) * 255.0) as u8,
                        (col_anim[2].clamp(0.0, 1.0) * 255.0) as u8,
                    );
                    let scale_avg = ((m.m[0] * m.m[0] + m.m[3] * m.m[3]).sqrt() + (m.m[1] * m.m[1] + m.m[4] * m.m[4]).sqrt()) / 2.0;
                    let font_px = (layout.size * scale_avg * (pv.width / 1080.0)).clamp(4.0, 200.0);
                    for (li, line) in layout.lines.iter().enumerate() {
                        let mut lx = layout.line_x(&measurer, line);
                        let baseline = layout.baseline_offset(li);
                        for ch in line.content.chars() {
                            let (metrics, bitmap) = font.rasterize(ch, font_px);
                            let origin = m.map_point(lx, baseline);
                            let gx = pv.x + origin[0] / 540.0 * pv.width + metrics.xmin as f32;
                            let gy = pv.y + origin[1] / 960.0 * pv.height + font_px - metrics.height as f32 - metrics.ymin as f32;
                            for row in 0..metrics.height {
                                for col_i in 0..metrics.width {
                                    let a = bitmap[row * metrics.width + col_i];
                                    if a > 0 {
                                        fb.blend(gx as i32 + col_i as i32, gy as i32 + row as i32, col, a);
                                    }
                                }
                            }
                            let k = (scale_avg * (pv.width / 1080.0)).max(1e-6);
                            lx += metrics.advance_width / k + layout.letter_spacing * layout.size;
                        }
                    }
                }
            }
        }
        draw_text(&mut fb, self.font.as_ref(), "Preview", pv.x + 12.0, pv.y + 10.0, px(13.0), MUTED);
        if self.playing {
            draw_text(&mut fb, self.font.as_ref(), "PLAYING", pv.x + pv.width - px(86.0), pv.y + 10.0, px(12.0), GREEN);
        }
        // Inspector: selected model layer's evaluated transform.
        if let Some(l) = self.model_layers.get(self.selected) {
            let at = l.at((self.time * 1000.0) as i32, 30);
            let loc = at.location();
            let info = format!(
                "{} loc {:.0},{:.0} op {:.2}",
                at.label(),
                loc.first().cloned().unwrap_or(0.0),
                loc.get(1).cloned().unwrap_or(0.0),
                at.opacity()
            );
            draw_text(&mut fb, self.font.as_ref(), &info, pv.x + 12.0, pv.y + pv.height - px(26.0), px(13.0), INK);
        }

        // LowerPanels: layer list + inspector tabs (Schnitt EditorPanel).
        let play_r = controls_rect(w, h, s);
        let panel_y = pv.y + pv.height + px(14.0);
        let panel_h = play_r.y - panel_y - px(10.0);
        if panel_h > px(80.0) {
            fb.rect(pv.x, panel_y, pv.width, panel_h, PANEL);
            draw_text(&mut fb, self.font.as_ref(), "Layers", pv.x + px(10.0), panel_y + px(8.0), px(13.0), MUTED);
            let tab_y = panel_y + px(28.0);
            let tab_w = px(76.0);
            let tab_h = px(30.0);
            let mut tx = pv.x + px(8.0);
            for (i, p) in EditorPanel::ALL.iter().enumerate() {
                if tx + tab_w > pv.x + pv.width - px(8.0) { break; }
                let on = self.ui.panel == Some(*p);
                fb.rounded(Rect { x: tx, y: tab_y, width: tab_w, height: tab_h }, 6.0 * s, if on { GREEN_D } else { PANEL2 });
                let short = match p {
                    EditorPanel::Tools => "Tools",
                    EditorPanel::Transform => "Transform",
                    EditorPanel::FillColor => "Fill",
                    EditorPanel::Shape => "Shape",
                    EditorPanel::EditText => "Text",
                    EditorPanel::BorderShadow => "Frame",
                    EditorPanel::Opacity => "Opacity",
                    EditorPanel::Effects => "Effects",
                    EditorPanel::Camera => "Camera",
                    EditorPanel::Crop => "Crop",
                    EditorPanel::Speed => "Speed",
                };
                draw_text(&mut fb, self.font.as_ref(), short, tx + px(6.0), tab_y + px(8.0), px(11.0), INK);
                let _ = i;
                tx += tab_w + px(6.0);
            }
            let content_y = tab_y + tab_h + px(10.0);
            if let Some(p) = self.ui.panel {
                draw_text(&mut fb, self.font.as_ref(), p.title(), pv.x + px(12.0), content_y, px(15.0), GREEN);
                let fields: &[(&str, &str)] = match p {
                    EditorPanel::Transform => &[("Position", "0, 0"), ("Scale", "100%"), ("Rotation", "0°"), ("Anchor", "0, 0")],
                    EditorPanel::FillColor => &[("Color", "#E0524D"), ("Gradient", "Off"), ("Opacity", "100%")],
                    EditorPanel::Shape => &[("Type", "Rectangle"), ("Size", "700, 700"), ("Corners", "0")],
                    EditorPanel::EditText => &[("Content", "Ruschtt"), ("Font", "Default"), ("Size", "90")],
                    EditorPanel::BorderShadow => &[("Border", "0"), ("Shadow", "Off"), ("Blur", "0")],
                    EditorPanel::Opacity => &[("Opacity", "100%"), ("Blend", "Normal")],
                    EditorPanel::Effects => &[("Effects", "0"), ("Add effect", "+")],
                    EditorPanel::Camera => &[("View Angle", "35mm"), ("Focus", "Auto"), ("Blur", "0")],
                    EditorPanel::Crop => &[("Left", "0"), ("Top", "0"), ("Right", "1"), ("Bottom", "1")],
                    EditorPanel::Speed => &[("Speed", "1.0x"), ("Time", "0:00")],
                    EditorPanel::Tools => &[("Layer tools", "Select, Transform, Pen, Text")],
                };
                let mut fy = content_y + px(24.0);
                for (name, value) in fields {
                    draw_text(&mut fb, self.font.as_ref(), name, pv.x + px(14.0), fy, px(13.0), MUTED);
                    draw_text(&mut fb, self.font.as_ref(), value, pv.x + pv.width - px(100.0), fy, px(13.0), INK);
                    fy += px(24.0);
                }
            } else {
                let mut ly = content_y;
                for (i, l) in self.model_layers.iter().take(4).enumerate() {
                    let txt = if l.label().is_empty() { l.kind().to_string() } else { l.label() };
                    let color = if i == self.selected { GREEN } else { MUTED };
                    draw_text(&mut fb, self.font.as_ref(), &format!("{}  {}", if i == self.selected { ">" } else { " " }, txt), pv.x + px(14.0), ly, px(13.0), color);
                    ly += px(22.0);
                }
            }
        }

        // PlayBar: Undo / Redo / Skip back / Play / Skip forward /
        // Copy and paste / Preview mode.
        draw_text(&mut fb, self.font.as_ref(), "Undo", px(14.0), play_r.y + px(12.0), px(10.0), MUTED);
        draw_text(&mut fb, self.font.as_ref(), "Redo", px(50.0), play_r.y + px(12.0), px(10.0), MUTED);
        let play_color = if self.playing { GREEN_D } else { PANEL2 };
        fb.rounded(play_r, 10.0 * s, play_color);
        let glyph = if self.playing { "||" } else { ">" };
        draw_text(&mut fb, self.font.as_ref(), glyph, play_r.x + px(16.0), play_r.y + px(11.0), px(18.0), INK);

        let tc = core::textanim::format_timecode(self.time, 30.0, core::textanim::K_HMSF);
        draw_text(&mut fb, self.font.as_ref(), &tc, play_r.x + play_r.width + px(14.0), play_r.y + px(12.0), px(17.0), INK);
        draw_text(&mut fb, self.font.as_ref(), ">|", play_r.x + play_r.width + px(120.0), play_r.y + px(12.0), px(12.0), MUTED);
        draw_text(&mut fb, self.font.as_ref(), "Paste", play_r.x + play_r.width + px(160.0), play_r.y + px(12.0), px(10.0), MUTED);

        let speed_r = speed_rect(w, h, s);
        fb.rounded(speed_r, 8.0 * s, PANEL2);
        let speed_label = format!("{}x", trim_num(self.speed()));
        draw_text(&mut fb, self.font.as_ref(), &speed_label, speed_r.x + px(10.0), speed_r.y + px(10.0), px(14.0), INK);

        let exp_r = export_rect(w, h, s);
        fb.rounded(exp_r, 8.0 * s, PANEL2);
        draw_text(&mut fb, self.font.as_ref(), "Export", exp_r.x + px(12.0), exp_r.y + px(10.0), px(14.0), INK);
        if let Some(msg) = &self.export_msg {
            draw_text(&mut fb, self.font.as_ref(), msg, px(14.0), play_r.y - px(26.0), px(12.0), MUTED);
        }

        // Timeline.
        let tl = timeline_rect(w, h);
        fb.rect(tl.x, tl.y, tl.width, tl.height, PANEL);
        draw_text(&mut fb, self.font.as_ref(), "Timeline", tl.x + px(10.0), tl.y - px(24.0), px(13.0), MUTED);
        let trim_r = Rect { x: w - px(170.0), y: tl.y - px(28.0), width: px(104.0), height: px(26.0) };
        fb.rounded(trim_r, 5.0 * s, PANEL2);
        draw_text(&mut fb, self.font.as_ref(), TRIM_MODES[self.ui.trim_mode], trim_r.x + px(8.0), trim_r.y + px(5.0), px(11.0), INK);
        let snap_r = Rect { x: w - px(60.0), y: tl.y - px(28.0), width: px(52.0), height: px(26.0) };
        fb.rounded(snap_r, 5.0 * s, if self.ui.beat_snap { GREEN_D } else { PANEL2 });
        draw_text(&mut fb, self.font.as_ref(), "Beat", snap_r.x + px(8.0), snap_r.y + px(5.0), px(11.0), INK);
        let lane_h = tl.height / 3.0;
        let starts = [0.02f32, 0.15, 0.05];
        let widths = [0.38f32, 0.30, 0.5];
        for row in 0..3 {
            let y = tl.y + row as f32 * lane_h + 4.0;
            fb.rect(tl.x, y + lane_h - 8.0, tl.width, 1.0, PANEL2);
            for i in 0..2 {
                let idx = row * 2 + i;
                let (cx, cw) = match self.model_layers.get(idx) {
                    Some(layer) => {
                        let total = self.model_scene.as_ref().map(|s| s.total_time()).unwrap_or(30000).max(1) as f32;
                        let cx = tl.x + (layer.start_time() as f32 / total) * tl.width;
                        let cw = ((layer.end_time() - layer.start_time()) as f32 / total * tl.width).max(24.0);
                        (cx, cw)
                    }
                    None => (
                        tl.x + (starts[row] + widths[row] * i as f32 * 0.52) * tl.width,
                        widths[row] * tl.width * 0.46,
                    ),
                };
                let mut col = CLIP_COLORS[idx];
                if idx == self.selected {
                    col = lighten(col);
                }
                fb.rounded(Rect { x: cx, y: y + 3.0, width: cw, height: lane_h - 9.0 }, 6.0 * s, col);
                if idx == self.selected {
                    fb.border(cx, y + 3.0, cw, lane_h - 9.0, INK);
                }
                let label = self
                    .model_layers
                    .get(idx)
                    .map(|l| {
                        let t = l.label();
                        if t.is_empty() { l.kind().to_string() } else { t }
                    })
                    .unwrap_or_else(|| CLIP_NAMES[idx].to_string());
                draw_text(&mut fb, self.font.as_ref(), &label, cx + 8.0 * s, y + 8.0 * s, px(12.0), Rgb(10, 12, 16));
            }
        }
        // Playhead.
        let frac = (self.time / 30.0) as f32;
        let phx = tl.x + frac * tl.width;
        fb.rect(phx - 1.0, tl.y, 2.0, tl.height, GREEN);
        fb.circle(phx, tl.y, 5.0 * s.max(0.8), GREEN);

        // Footer hint.
        let _ = NAVY;
        draw_text(
            &mut fb,
            self.font.as_ref(),
            "Tap play, speed or a clip. 100% Rust — no Kotlin/C++.",
            px(14.0),
            h - px(26.0),
            px(12.0),
            MUTED,
        );
    }
}

// ---- Schnitt screen ports (Home / Export / Settings / panels) ----------------

fn sc() -> f32 {
    // All screens use the same scale as the original editor shell.
    1.0
}

fn ui_scale(w: f32) -> f32 {
    (w / 400.0).clamp(0.7, 2.0)
}

fn button(fb: &mut Framebuffer, font: Option<&fontdue::Font>, r: Rect, label: &str, on: bool) {
    fb.rounded(r, 8.0, if on { GREEN_D } else { PANEL2 });
    draw_text(fb, font, label, r.x + 10.0, r.y + (r.height - 16.0) * 0.5 + 2.0, 14.0, INK);
}

fn row(fb: &mut Framebuffer, app: &App, text: &str, sub: &str, y: f32, w: f32, h: f32, accent: Option<Rgb>) {
    let r = Rect { x: 10.0, y, width: w - 20.0, height: h };
    fb.rounded(r, 6.0, PANEL);
    if let Some(c) = accent {
        fb.rect(r.x, r.y, 4.0, r.height, c);
    }
    draw_text(fb, app.font.as_ref(), text, r.x + 14.0, r.y + 12.0, 16.0, INK);
    if !sub.is_empty() {
        draw_text(fb, app.font.as_ref(), sub, r.x + 14.0, r.y + 36.0, 12.0, MUTED);
    }
}

fn draw_home(app: &App, fb: &mut Framebuffer, w: f32, h: f32) {
    let s = ui_scale(w);
    let top = 52.0 * s;
    // TopBar: menu, title, search, settings gear.
    fb.rect(0.0, 0.0, w, top, PANEL);
    draw_text(fb, app.font.as_ref(), "=", 14.0 * s, 14.0 * s, 22.0 * s, MUTED);
    draw_text(fb, app.font.as_ref(), "Ruschtt", 46.0 * s, 14.0 * s, 21.0 * s, GREEN);
    draw_text(fb, app.font.as_ref(), "Search projects and assets", 150.0 * s, 18.0 * s, 12.0 * s, MUTED);
    draw_text(fb, app.font.as_ref(), "#", w - 30.0 * s, 14.0 * s, 20.0 * s, MUTED);

    // Chips: Projects / Assets (only on the Projects page).
    let chips_y = top + 6.0 * s;
    let chip_h = 34.0 * s;
    if app.ui.home_page == HomePage::Projects {
        button(fb, app.font.as_ref(), Rect { x: 10.0 * s, y: chips_y, width: 92.0 * s, height: chip_h }, "Projects", !app.ui.assets_tab);
        button(fb, app.font.as_ref(), Rect { x: 108.0 * s, y: chips_y, width: 80.0 * s, height: chip_h }, "Assets", app.ui.assets_tab);
    } else {
        let label = match app.ui.home_page {
            HomePage::Templates => "Templates",
            HomePage::Tools => "Tools",
            HomePage::Community => "Community",
            HomePage::Projects => "Projects",
        };
        draw_text(fb, app.font.as_ref(), label, 14.0 * s, chips_y + 10.0 * s, 20.0 * s, INK);
    }

    let nav_h = 64.0 * s;
    let body_y = chips_y + chip_h + 8.0 * s;
    let body_h = h - body_y - nav_h;

    if app.ui.home_page == HomePage::Projects && !app.ui.assets_tab {
        // ProjectsPane: project cards.
        let projects = [
            ("New Project 4", "1080x1920 · 30 fps · 00:30", Rgb(84, 160, 255)),
            ("My Video", "1080x1920 · 30 fps · 01:12", Rgb(176, 132, 255)),
            ("Summer Edit", "1920x1080 · 60 fps · 02:45", Rgb(255, 178, 84)),
            ("Untitled", "720x1280 · 30 fps · 00:15", Rgb(96, 205, 190)),
        ];
        draw_text(fb, app.font.as_ref(), "Your projects", 14.0 * s, body_y + 4.0 * s, 14.0 * s, MUTED);
        let mut y = body_y + 26.0 * s;
        for (i, (name, info, color)) in projects.iter().enumerate() {
            if y + 76.0 * s > body_y + body_h {
                break;
            }
            let r = Rect { x: 10.0 * s, y, width: w - 20.0 * s, height: 72.0 * s };
            fb.rounded(r, 8.0, PANEL);
            fb.rounded(Rect { x: r.x + 8.0 * s, y: y + 8.0 * s, width: 56.0 * s, height: 56.0 * s }, 4.0, *color);
            draw_text(fb, app.font.as_ref(), name, r.x + 74.0 * s, y + 18.0 * s, 18.0 * s, INK);
            draw_text(fb, app.font.as_ref(), info, r.x + 74.0 * s, y + 42.0 * s, 12.0 * s, MUTED);
            draw_text(fb, app.font.as_ref(), if i == 0 { ">" } else { "..." }, r.x + r.width - 26.0 * s, y + 26.0 * s, 18.0 * s, MUTED);
            y += 80.0 * s;
        }
    } else if app.ui.home_page == HomePage::Projects {
        let items = [
            ("Effects Library", "Effects, presets and looks"),
            ("Brushes", "Freehand and shape brushes"),
            ("Sounds", "Audio library"),
            ("Fonts", "Installed and custom fonts"),
            ("Templates", "Ready-made project templates"),
        ];
        draw_text(fb, app.font.as_ref(), "Assets", 14.0 * s, body_y + 4.0 * s, 14.0 * s, MUTED);
        let mut y = body_y + 26.0 * s;
        for (name, sub) in items {
            if y + 60.0 * s > body_y + body_h { break; }
            row(fb, app, name, sub, y, w, 54.0 * s, Some(GREEN));
            y += 60.0 * s;
        }
    } else if app.ui.home_page == HomePage::Tools {
        let tools = [
            ("Enhance image", "Upscale and sharpen stills"),
            ("Compress video", "Reduce file size"),
            ("Extract audio", "Pull audio from video"),
            ("Merge videos", "Join clips together"),
            ("Split layers", "Split selected layers"),
            ("Trim video", "Trim a clip"),
            ("GIF maker", "Video to GIF"),
            ("Depth map", "Generate a depth map"),
        ];
        let mut y = body_y + 6.0 * s;
        for (name, sub) in tools {
            if y + 58.0 * s > body_y + body_h { break; }
            row(fb, app, name, sub, y, w, 52.0 * s, None);
            y += 58.0 * s;
        }
    } else if app.ui.home_page == HomePage::Templates {
        let items = [
            ("Basic cuts", "Simple video template"),
            ("Text intro", "Animated title"),
            ("Slideshow", "Photo slideshow"),
            ("Caption pack", "Captions and subtitles"),
        ];
        let mut y = body_y + 6.0 * s;
        for (name, sub) in items {
            if y + 58.0 * s > body_y + body_h { break; }
            row(fb, app, name, sub, y, w, 52.0 * s, Some(Rgb(176, 132, 255)));
            y += 58.0 * s;
        }
    } else {
        row(fb, app, "Schnitt Community", "Presets, templates and plugins", body_y + 6.0 * s, w, 54.0 * s, Some(GREEN));
        row(fb, app, "Community Presets", "Browse shared presets", body_y + 66.0 * s, w, 54.0 * s, None);
        row(fb, app, "Plugins", "Extend the editor", body_y + 126.0 * s, w, 54.0 * s, None);
        row(fb, app, "Community Guidelines", "Be kind and constructive", body_y + 186.0 * s, w, 54.0 * s, None);
    }

    // BottomBar: Projects, Community, [+], Templates, Tools.
    let by = h - nav_h;
    fb.rect(0.0, by, w, nav_h, PANEL);
    let items = [HomePage::Projects, HomePage::Community, HomePage::Projects, HomePage::Templates, HomePage::Tools];
    let labels = ["Projects", "Community", "+", "Templates", "Tools"];
    let slot = w / 5.0;
    for (i, (page, label)) in items.iter().zip(labels.iter()).enumerate() {
        let cx = slot * (i as f32 + 0.5);
        let active = i != 2 && *page == app.ui.home_page;
        if i == 2 {
            fb.circle(cx, by + 26.0 * s, 20.0 * s, GREEN);
            draw_text(fb, app.font.as_ref(), "+", cx - 7.0 * s, by + 14.0 * s, 26.0 * s, Rgb(10, 12, 16));
        } else {
            let color = if active { GREEN } else { MUTED };
            draw_text(fb, app.font.as_ref(), label, cx - 30.0 * s, by + 24.0 * s, 12.0 * s, color);
        }
    }
}

fn export_card(app: &App, fb: &mut Framebuffer, y: f32, w: f32, label: &str, value: &str) {
    let s = ui_scale(w);
    let r = Rect { x: 12.0 * s, y, width: w - 24.0 * s, height: 56.0 * s };
    fb.rounded(r, 8.0, PANEL);
    draw_text(fb, app.font.as_ref(), label, r.x + 14.0 * s, r.y + 10.0 * s, 16.0 * s, MUTED);
    draw_text(fb, app.font.as_ref(), value, r.x + 14.0 * s, r.y + 32.0 * s, 14.0 * s, INK);
    draw_text(fb, app.font.as_ref(), ">", r.x + r.width - 26.0 * s, r.y + 18.0 * s, 18.0 * s, MUTED);
}

fn draw_export(app: &App, fb: &mut Framebuffer, w: f32, h: f32) {
    let s = ui_scale(w);
    let top = 52.0 * s;
    fb.rect(0.0, 0.0, w, top, PANEL);
    draw_text(fb, app.font.as_ref(), "<", 14.0 * s, 13.0 * s, 22.0 * s, MUTED);
    draw_text(fb, app.font.as_ref(), "Export Project", 48.0 * s, 15.0 * s, 20.0 * s, INK);
    if app.ui.export_done {
        draw_text(fb, app.font.as_ref(), "Done", w - 70.0 * s, 16.0 * s, 16.0 * s, GREEN);
    }
    let mut y = top + 16.0 * s;
    draw_text(fb, app.font.as_ref(), "Info", 14.0 * s, y, 16.0 * s, GREEN);
    y += 24.0 * s;
    draw_text(fb, app.font.as_ref(), "Available space: 1.2 GB", 14.0 * s, y, 13.0 * s, MUTED);
    y += 18.0 * s;
    draw_text(fb, app.font.as_ref(), "Estimated file size: 4.8 MB", 14.0 * s, y, 13.0 * s, MUTED);
    y += 28.0 * s;

    let kinds = [ExportKind::Video, ExportKind::ImageSequence, ExportKind::Audio, ExportKind::Bundle];
    let names = ["Video", "Image Sequence", "Audio", "Project Bundle"];
    for (kind, name) in kinds.iter().zip(names.iter()) {
        button(fb, app.font.as_ref(), Rect { x: 12.0 * s, y, width: 84.0 * s, height: 34.0 * s }, name, *kind == app.ui.export_kind);
        y += 42.0 * s;
    }
    y += 8.0 * s;

    if app.ui.export_done {
        draw_text(fb, app.font.as_ref(), "Export complete", 14.0 * s, y, 20.0 * s, GREEN);
        y += 30.0 * s;
        for name in ["Share Video", "Share Project XML", "Done"] {
            button(fb, app.font.as_ref(), Rect { x: 12.0 * s, y, width: w - 24.0 * s, height: 46.0 * s }, name, false);
            y += 52.0 * s;
        }
    } else if app.ui.export_running {
        draw_text(fb, app.font.as_ref(), "Exporting…", 14.0 * s, y, 18.0 * s, INK);
        y += 24.0 * s;
        let r = Rect { x: 12.0 * s, y, width: w - 24.0 * s, height: 12.0 * s };
        fb.rounded(r, 6.0, PANEL2);
        fb.rounded(Rect { x: r.x, y: r.y, width: r.width * 0.42, height: r.height }, 6.0, GREEN);
        y += 32.0 * s;
        button(fb, app.font.as_ref(), Rect { x: 12.0 * s, y, width: 120.0 * s, height: 44.0 * s }, "Pause", false);
    } else {
        export_card(app, fb, y, w, "Export Resolution", "1080x1920");
        y += 62.0 * s;
        export_card(app, fb, y, w, "Codec", "H.264");
        y += 62.0 * s;
        export_card(app, fb, y, w, "Frame Rate", "30 fps");
        y += 62.0 * s;
        export_card(app, fb, y, w, "Frame Interpolation", "Off");
        y += 62.0 * s;
        export_card(app, fb, y, w, "Motion Blur", "Off");
        y += 62.0 * s;
        export_card(app, fb, y, w, "Quality", if app.ui.export_quality == 0 { "Low" } else { "High" });
        y += 62.0 * s;
        export_card(app, fb, y, w, "Format", "MP4");
        y += 70.0 * s;
        button(fb, app.font.as_ref(), Rect { x: 12.0 * s, y, width: w - 24.0 * s, height: 50.0 * s }, "Export", true);
    }
}

const SETTINGS_ITEMS: [&str; 12] = [
    "Check for Update",
    "What's new",
    "Auto-check",
    "Advanced settings",
    "Select your theme",
    "Language",
    "Extras",
    "Help",
    "Start the tutorial",
    "About",
    "Report issue · Suggest a feature",
    "Crash logs",
];

fn settings_list(app: &App, fb: &mut Framebuffer, w: f32, h: f32, start_y: f32, item_h: f32, drawer: bool) {
    let x = if drawer { 0.0 } else { 12.0 };
    let width = if drawer { w } else { w - 24.0 };
    let mut y = start_y;
    for (i, label) in SETTINGS_ITEMS.iter().enumerate() {
        if y + item_h > h - 10.0 { break; }
        let r = Rect { x, y, width, height: item_h };
        fb.rect(r.x, r.y, r.width, r.height - 1.0, PANEL);
        let color = if i == 0 || i == 3 || i == 8 { GREEN } else { INK };
        draw_text(fb, app.font.as_ref(), label, r.x + 14.0, y + (item_h - 18.0) * 0.5, 16.0, color);
        y += item_h;
    }
}

fn draw_settings(app: &App, fb: &mut Framebuffer, w: f32, h: f32) {
    fb.rect(0.0, 0.0, w, 60.0, PANEL);
    draw_text(fb, app.font.as_ref(), "<", 14.0, 18.0, 22.0, MUTED);
    draw_text(fb, app.font.as_ref(), "Settings", 48.0, 18.0, 20.0, INK);
    settings_list(app, fb, w, h, 72.0, 54.0, false);
    let _ = sc();
}

fn draw_settings_drawer(app: &App, fb: &mut Framebuffer, w: f32, h: f32) {
    let dw = (w * 0.82).min(420.0);
    fb.rect(0.0, 0.0, w, h, Rgb(6, 8, 12));
    fb.rect(0.0, 0.0, dw, h, PANEL);
    draw_text(fb, app.font.as_ref(), "Settings", 20.0, 22.0, 26.0, GREEN);
    settings_list(app, fb, dw, h, 80.0, 58.0, true);
}

fn draw_add_popup(app: &App, fb: &mut Framebuffer, w: f32, h: f32) {
    let s = ui_scale(w);
    let ph = h * 0.62;
    let py = h - ph;
    fb.rect(0.0, py, w, ph, PANEL);
    draw_text(fb, app.font.as_ref(), "Add layer", 16.0 * s, py + 14.0 * s, 20.0 * s, INK);
    draw_text(fb, app.font.as_ref(), "x", w - 28.0 * s, py + 14.0 * s, 20.0 * s, MUTED);
    let mut x = 12.0 * s;
    for (i, tab) in ADD_TABS.iter().enumerate() {
        let tw = (tab.len() as f32 * 7.0 + 16.0) * s;
        if x + tw > w - 12.0 * s { break; }
        button(fb, app.font.as_ref(), Rect { x, y: py + 46.0 * s, width: tw, height: 32.0 * s }, tab, i == app.ui.add_tab);
        x += tw + 8.0 * s;
    }
    let mut y = py + 92.0 * s;
    for tile in QUICK_TILES {
        button(fb, app.font.as_ref(), Rect { x: 12.0 * s, y, width: w - 24.0 * s, height: 48.0 * s }, tile, false);
        y += 54.0 * s;
    }
}

// ---- Tap dispatchers for the ported screens ---------------------------------

fn home_nav_slot(x: f32, w: f32) -> usize {
    ((x / (w / 5.0)).floor() as usize).min(4)
}

fn tap_home(app: &mut App, x: f32, y: f32, w: f32, h: f32) {
    let s = ui_scale(w);
    let nav_h = 64.0 * s;
    if y >= h - nav_h {
        match home_nav_slot(x, w) {
            0 => { app.ui.home_page = HomePage::Projects; app.ui.assets_tab = false; }
            1 => app.ui.home_page = HomePage::Community,
            2 => { app.ui.screen = Screen::Editor; app.ui.toast("New Project 4"); }
            3 => app.ui.home_page = HomePage::Templates,
            4 => app.ui.home_page = HomePage::Tools,
            _ => {}
        }
        return;
    }
    if y < 52.0 * s {
        if x >= w - 40.0 * s { app.ui.settings_drawer = true; }
        return;
    }
    let chips_y = 58.0 * s;
    if app.ui.home_page == HomePage::Projects && y < chips_y + 34.0 * s {
        if x < 106.0 * s { app.ui.assets_tab = false; } else { app.ui.assets_tab = true; }
        return;
    }
    if app.ui.home_page == HomePage::Projects && !app.ui.assets_tab && y > chips_y + 50.0 * s {
        app.ui.screen = Screen::Editor;
    }
}

fn tap_export(app: &mut App, x: f32, y: f32, w: f32, h: f32) {
    let s = ui_scale(w);
    if y < 52.0 * s {
        if x < 40.0 * s { app.ui.screen = Screen::Home; }
        return;
    }
    if app.ui.export_done {
        app.ui.screen = Screen::Home;
        app.ui.export_done = false;
        return;
    }
    if app.ui.export_running {
        app.ui.export_running = false;
        app.ui.toast("Export paused");
        return;
    }
    let mut yy = 68.0 * s + 70.0 * s;
    let kinds = [ExportKind::Video, ExportKind::ImageSequence, ExportKind::Audio, ExportKind::Bundle];
    for kind in kinds {
        if y >= yy && y < yy + 34.0 * s {
            app.ui.export_kind = kind;
            return;
        }
        yy += 42.0 * s;
    }
    // Card rows: resolution/codec/fps/interpolation/blur/quality/format.
    let card_y0 = yy + 8.0 * s;
    let idx = ((y - card_y0) / (62.0 * s)).floor() as i32;
    if idx >= 0 && idx < 7 {
        if idx == 5 {
            app.ui.export_quality = 1 - app.ui.export_quality;
        } else {
            app.ui.toast("Export option");
        }
        return;
    }
    if y > h - 110.0 * s {
        app.start_export();
        app.ui.export_running = true;
        app.ui.toast("Exporting…");
    }
}

fn settings_index(y: f32, h: f32, drawer: bool) -> Option<usize> {
    let start = if drawer { 80.0 } else { 72.0 };
    let item_h = if drawer { 58.0 } else { 54.0 };
    if y < start || y > h - 10.0 { return None; }
    Some(((y - start) / item_h) as usize)
}

fn tap_settings(app: &mut App, x: f32, y: f32, w: f32, h: f32) {
    if y < 60.0 {
        if x < 40.0 { app.ui.screen = Screen::Home; }
        return;
    }
    if let Some(i) = settings_index(y, h, false) {
        if i < SETTINGS_ITEMS.len() {
            if i == 0 { app.start_update_check(); }
            else { app.ui.toast(SETTINGS_ITEMS[i]); }
        }
    }
}

fn tap_settings_drawer(app: &mut App, x: f32, y: f32, w: f32, h: f32) {
    let dw = (w * 0.82).min(420.0);
    if x > dw {
        app.ui.settings_drawer = false;
        return;
    }
    if let Some(i) = settings_index(y, h, true) {
        if i < SETTINGS_ITEMS.len() {
            if i == 0 { app.start_update_check(); app.ui.settings_drawer = false; }
            else { app.ui.toast(SETTINGS_ITEMS[i]); }
        }
    }
}

fn tap_add_popup(app: &mut App, x: f32, y: f32, w: f32, h: f32) {
    let s = ui_scale(w);
    let ph = h * 0.62;
    let py = h - ph;
    if y < py {
        app.ui.add_open = false;
        return;
    }
    if y >= py + 40.0 * s && y < py + 82.0 * s {
        let mut tx = 12.0 * s;
        for i in 0..ADD_TABS.len() {
            let tw = (ADD_TABS[i].len() as f32 * 7.0 + 16.0) * s;
            if x >= tx && x <= tx + tw { app.ui.add_tab = i; return; }
            tx += tw + 8.0 * s;
        }
    }
    let tile_idx = ((y - (py + 92.0 * s)) / (54.0 * s)).floor() as i32;
    if tile_idx >= 0 && (tile_idx as usize) < QUICK_TILES.len() {
        app.ui.toast(format!("Added {}", QUICK_TILES[tile_idx as usize]));
        app.ui.add_open = false;
    }
}

fn styles_color_of(l: &core::scene::SceneLayer, t: f32) -> [f32; 3] {
    let c = core::styles::color_at(&l.fill_color, t, [1.0, 1.0, 1.0, 1.0], 1.0);
    [c[0], c[1], c[2]]
}

/// fontdue-backed measurer for textlayout (advances at the layout size).
struct FontMeasurer<'a> {
    font: &'a fontdue::Font,
}

impl core::textlayout::Measurer for FontMeasurer<'_> {
    fn natural_width(&self, text: &core::textlayout::TextLayout, content: &str, _rtl: bool) -> f32 {
        let mut w = 0.0f32;
        for ch in content.chars() {
            let (m, _) = self.font.rasterize(ch, text.size);
            w += m.advance_width;
        }
        w + text.letter_spacing * text.size * content.chars().count() as f32
    }
    fn metrics(&self, text: &core::textlayout::TextLayout) -> core::textlayout::FontMetrics {
        match self.font.horizontal_line_metrics(text.size) {
            Some(m) => core::textlayout::FontMetrics {
                ascent: -m.ascent,
                descent: -m.descent,
                top: -m.ascent,
                bottom: -m.descent,
                leading: m.line_gap,
            },
            None => core::textlayout::FontMetrics {
                ascent: -0.8 * text.size,
                descent: 0.2 * text.size,
                top: -0.9 * text.size,
                bottom: 0.3 * text.size,
                leading: 0.0,
            },
        }
    }
}

/// TextPath provider: laid-out glyphs as per-character rects (the CPU
/// preview approximation of glyph outlines).
fn text_glyph_rects(
    font: &fontdue::Font,
    layer: &core::scene::SceneLayer,
    layout_in: &core::textlayout::TextLayout,
    t: f32,
) -> Vec<core::path::Seg> {
    let mut layout = layout_in.clone();
    let (shown_text, _) = core::textlayout::shown(layer, t, 30, &layout.all_lines());
    layout.content = shown_text;
    layout.lines.clear();
    let measurer = FontMeasurer { font };
    core::textlayout::layout(&mut layout, &measurer);
    let mut out = Vec::new();
    for (i, line) in layout.lines.iter().enumerate() {
        let mut x = layout.line_x(&measurer, line);
        let baseline = layout.baseline_offset(i);
        let top = baseline - layout.size * 0.8;
        for ch in line.content.chars() {
            let (m, _) = font.rasterize(ch, layout.size);
            let adv = m.advance_width + layout.letter_spacing * layout.size;
            if ch != ' ' {
                out.extend(core::shapes::rect_path(x, top, x + adv, baseline + layout.size * 0.2));
            }
            x += adv;
        }
    }
    out
}

fn trim_num(v: f32) -> String {
    let s = format!("{v:.2}");
    let s = s.trim_end_matches('0').trim_end_matches('.');
    if s.is_empty() || s == "-" {
        "0".to_string()
    } else {
        s.to_string()
    }
}

#[derive(Clone, Copy)]
struct Rect {
    x: f32,
    y: f32,
    width: f32,
    height: f32,
}

fn rect_contains(r: Rect, x: f32, y: f32) -> bool {
    x >= r.x && x <= r.x + r.width && y >= r.y && y <= r.y + r.height
}

fn preview_rect(w: f32, h: f32) -> Rect {
    let top = 66.0 * (w / 400.0).clamp(0.7, 2.0);
    let height = w * 9.0 / 16.0;
    let _ = h;
    Rect { x: 12.0, y: top, width: w - 24.0, height }
}

fn controls_rect(w: f32, h: f32, _s: f32) -> Rect {
    let tl = timeline_rect(w, h);
    Rect { x: 12.0, y: tl.y - 52.0, width: 52.0, height: 40.0 }
}

fn speed_rect(w: f32, h: f32, _s: f32) -> Rect {
    let tl = timeline_rect(w, h);
    Rect { x: w - 76.0, y: tl.y - 52.0, width: 64.0, height: 40.0 }
}

fn timeline_rect(w: f32, h: f32) -> Rect {
    let height = (h * 0.26).clamp(120.0, 260.0);
    Rect { x: 12.0, y: h - height - 44.0, width: w - 24.0, height }
}

fn lighten(c: Rgb) -> Rgb {
    let f = |v: u8| v.saturating_add(((255 - v as u16) / 3) as u8);
    Rgb(f(c.0), f(c.1), f(c.2))
}

struct Framebuffer<'a> {
    buf: &'a mut [u32],
    w: usize,
    h: usize,
}

impl Framebuffer<'_> {
    fn px(&self, c: Rgb) -> u32 {
        0xFF00_0000 | ((c.0 as u32) << 16) | ((c.1 as u32) << 8) | (c.2 as u32)
    }
    fn fill(&mut self, c: Rgb) {
        let v = self.px(c);
        self.buf.iter_mut().for_each(|p| *p = v);
    }
    fn set(&mut self, x: f32, y: f32, c: Rgb) {
        let (x, y) = (x.round() as i32, y.round() as i32);
        if x >= 0 && y >= 0 && (x as usize) < self.w && (y as usize) < self.h {
            self.buf[y as usize * self.w + x as usize] = self.px(c);
        }
    }
    fn rect(&mut self, x: f32, y: f32, w: f32, h: f32, c: Rgb) {
        let x0 = x.round().max(0.0) as i32;
        let y0 = y.round().max(0.0) as i32;
        let x1 = ((x + w).round() as i32).min(self.w as i32);
        let y1 = ((y + h).round() as i32).min(self.h as i32);
        let v = self.px(c);
        for yy in y0..y1 {
            let row = yy as usize * self.w;
            for xx in x0..x1 {
                self.buf[row + xx as usize] = v;
            }
        }
    }
    fn border(&mut self, x: f32, y: f32, w: f32, h: f32, c: Rgb) {
        self.rect(x, y, w, 1.5, c);
        self.rect(x, y + h - 1.5, w, 1.5, c);
        self.rect(x, y, 1.5, h, c);
        self.rect(x + w - 1.5, y, 1.5, h, c);
    }
    fn rounded(&mut self, r: Rect, radius: f32, c: Rgb) {
        self.rect(r.x + radius, r.y, r.width - 2.0 * radius, r.height, c);
        self.rect(r.x, r.y + radius, r.width, r.height - 2.0 * radius, c);
    }
    /// Nearest-neighbour blit of an RGBA image into dst rect.
    fn blit(&mut self, img: &core::image::RgbaImage, dst: Rect) {
        if img.w == 0 || img.h == 0 || dst.width <= 0.0 || dst.height <= 0.0 {
            return;
        }
        let x0 = (dst.x.max(0.0)) as i32;
        let y0 = (dst.y.max(0.0)) as i32;
        let x1 = ((dst.x + dst.width).ceil() as i32).min(self.w as i32);
        let y1 = ((dst.y + dst.height).ceil() as i32).min(self.h as i32);
        for y in y0..y1 {
            let v = ((y as f32 - dst.y) / dst.height).clamp(0.0, 0.9999);
            let sy = (v * img.h as f32) as usize;
            for x in x0..x1 {
                let u = ((x as f32 - dst.x) / dst.width).clamp(0.0, 0.9999);
                let sx = (u * img.w as f32) as usize;
                let c = img.get(sx.min(img.w - 1), sy.min(img.h - 1));
                let idx = y as usize * self.w + x as usize;
                self.buf[idx] = 0xFF00_0000 | ((c[0] as u32) << 16) | ((c[1] as u32) << 8) | (c[2] as u32);
            }
        }
    }
    fn circle(&mut self, cx: f32, cy: f32, rad: f32, c: Rgb) {
        let (x0, y0) = ((cx - rad).floor() as i32, (cy - rad).floor() as i32);
        let (x1, y1) = ((cx + rad).ceil() as i32, (cy + rad).ceil() as i32);
        for yy in y0..=y1 {
            for xx in x0..=x1 {
                let dx = xx as f32 + 0.5 - cx;
                let dy = yy as f32 + 0.5 - cy;
                if dx * dx + dy * dy <= rad * rad {
                    self.set(xx as f32, yy as f32, c);
                }
            }
        }
    }
    fn blend(&mut self, x: i32, y: i32, color: Rgb, alpha: u8) {
        if x < 0 || y < 0 || x as usize >= self.w || y as usize >= self.h || alpha == 0 {
            return;
        }
        let idx = y as usize * self.w + x as usize;
        let cur = self.buf[idx];
        let a = alpha as u32;
        let inv = 255 - a;
        let r = ((color.0 as u32 * a + ((cur >> 16) & 0xFF) * inv) / 255) as u8;
        let g = ((color.1 as u32 * a + ((cur >> 8) & 0xFF) * inv) / 255) as u8;
        let b = ((color.2 as u32 * a + (cur & 0xFF) * inv) / 255) as u8;
        self.buf[idx] = 0xFF00_0000 | ((r as u32) << 16) | ((g as u32) << 8) | (b as u32);
    }
}

fn draw_text(fb: &mut Framebuffer, font: Option<&fontdue::Font>, text: &str, x: f32, y: f32, px: f32, color: Rgb) {
    let Some(font) = font else { return };
    let mut cursor = x;
    for ch in text.chars() {
        if ch == ' ' {
            cursor += px * 0.3;
            continue;
        }
        let (metrics, bitmap) = font.rasterize(ch, px);
        let gx = (cursor + metrics.xmin as f32).round() as i32;
        let gy = (y + px - metrics.height as f32 - metrics.ymin as f32).round() as i32;
        for row in 0..metrics.height {
            for col in 0..metrics.width {
                let a = bitmap[row * metrics.width + col];
                if a > 0 {
                    fb.blend(gx + col as i32, gy + row as i32, color, a);
                }
            }
        }
        cursor += metrics.advance_width;
    }
}

#[derive(Clone, Copy)]
struct WinHandle(*mut std::ffi::c_void);
impl raw_window_handle::HasWindowHandle for WinHandle {
    fn window_handle(&self) -> Result<raw_window_handle::WindowHandle<'_>, raw_window_handle::HandleError> {
        let nn = std::ptr::NonNull::new(self.0).ok_or(raw_window_handle::HandleError::Unavailable)?;
        // SAFETY: the ANativeWindow pointer comes from AndroidApp::native_window()
        // and is only used while the window is alive (InitWindow..TerminateWindow).
        Ok(unsafe {
            raw_window_handle::WindowHandle::borrow_raw(
                raw_window_handle::AndroidNdkWindowHandle::new(nn).into(),
            )
        })
    }
}

impl raw_window_handle::HasDisplayHandle for WinHandle {
    fn display_handle(&self) -> Result<raw_window_handle::DisplayHandle<'_>, raw_window_handle::HandleError> {
        Ok(raw_window_handle::DisplayHandle::android())
    }
}

/// AAudio playback of a generated tone through the ported DSP rack
/// (offline render, then streamed). Silent when AAudio is unavailable.
#[cfg(target_os = "android")]
mod audio {
    use std::ffi::c_void;
    use std::sync::atomic::{AtomicBool, Ordering};
    use std::sync::Arc;

    #[repr(C)]
    struct Stream(c_void);
    #[repr(C)]
    struct Builder(c_void);

    // AAudio is loaded dynamically: no DT_NEEDED on libaaudio, so the app
    // loads on every Android version and simply stays silent where AAudio
    // (or a symbol) is unavailable.
    extern "C" {
        fn dlopen(filename: *const std::ffi::c_char, flags: i32) -> *mut c_void;
        fn dlsym(handle: *mut c_void, symbol: *const std::ffi::c_char) -> *mut c_void;
    }

    type DataCallback = extern "C" fn(*mut Stream, *mut c_void, *mut c_void, i32) -> i32;

    #[derive(Clone, Copy)]
    struct Api {
        create_stream_builder: unsafe extern "C" fn(*mut *mut Builder) -> i32,
        delete_builder: unsafe extern "C" fn(*mut Builder) -> i32,
        set_direction: unsafe extern "C" fn(*mut Builder, i32),
        set_sample_rate: unsafe extern "C" fn(*mut Builder, i32),
        set_channel_count: unsafe extern "C" fn(*mut Builder, i32),
        set_format: unsafe extern "C" fn(*mut Builder, i32),
        set_data_callback: unsafe extern "C" fn(*mut Builder, DataCallback, *mut c_void),
        open_stream: unsafe extern "C" fn(*mut Builder, *mut *mut Stream) -> i32,
        start_stream: unsafe extern "C" fn(*mut Stream) -> i32,
        stop_stream: unsafe extern "C" fn(*mut Stream) -> i32,
        close_stream: unsafe extern "C" fn(*mut Stream) -> i32,
    }

    impl Api {
        unsafe fn load() -> Option<Api> {
            const RTLD_NOW: i32 = 2;
            let name = std::ffi::CString::new("libaaudio.so").ok()?;
            let handle = dlopen(name.as_ptr(), RTLD_NOW);
            if handle.is_null() {
                return None;
            }
            macro_rules! sym {
                ($n:literal, $t:ty) => {{
                    let sname = std::ffi::CString::new($n).ok()?;
                    let p = dlsym(handle, sname.as_ptr());
                    if p.is_null() {
                        return None;
                    }
                    std::mem::transmute_copy::<*mut c_void, $t>(&p)
                }};
            }
            Some(Api {
                create_stream_builder: sym!("AAudio_createStreamBuilder", unsafe extern "C" fn(*mut *mut Builder) -> i32),
                delete_builder: sym!("AAudioStreamBuilder_delete", unsafe extern "C" fn(*mut Builder) -> i32),
                set_direction: sym!("AAudioStreamBuilder_setDirection", unsafe extern "C" fn(*mut Builder, i32)),
                set_sample_rate: sym!("AAudioStreamBuilder_setSampleRate", unsafe extern "C" fn(*mut Builder, i32)),
                set_channel_count: sym!("AAudioStreamBuilder_setChannelCount", unsafe extern "C" fn(*mut Builder, i32)),
                set_format: sym!("AAudioStreamBuilder_setFormat", unsafe extern "C" fn(*mut Builder, i32)),
                set_data_callback: sym!("AAudioStreamBuilder_setDataCallback", unsafe extern "C" fn(*mut Builder, DataCallback, *mut c_void)),
                open_stream: sym!("AAudioStreamBuilder_openStream", unsafe extern "C" fn(*mut Builder, *mut *mut Stream) -> i32),
                start_stream: sym!("AAudioStream_start", unsafe extern "C" fn(*mut Stream) -> i32),
                stop_stream: sym!("AAudioStream_stop", unsafe extern "C" fn(*mut Stream) -> i32),
                close_stream: sym!("AAudioStream_close", unsafe extern "C" fn(*mut Stream) -> i32),
            })
        }
    }

    pub struct Engine {
        stream: *mut Stream,
        api: Api,
        pos: Arc<std::sync::Mutex<usize>>,
        buffer: std::sync::Arc<Vec<f32>>,
        pub playing: Arc<AtomicBool>,
        user: *mut c_void,
    }

    extern "C" fn callback(_stream: *mut Stream, user: *mut c_void, audio: *mut c_void, num_frames: i32) -> i32 {
        // SAFETY: user is the boxed Engine registered by start().
        let eng = unsafe { &*(user as *const Engine) };
        let n = num_frames.max(0) as usize;
        let out = unsafe { std::slice::from_raw_parts_mut(audio as *mut f32, n * 2) };
        let playing = eng.playing.load(Ordering::Relaxed);
        let mut pos = eng.pos.lock().unwrap();
        for i in 0..n * 2 {
            let v = if playing { eng.buffer[*pos % eng.buffer.len()] } else { 0.0 };
            out[i] = v;
            *pos += 1;
        }
        0 // AAUDIO_CALLBACK_RESULT_CONTINUE
    }

    impl Engine {
        pub fn start() -> Option<Box<Engine>> {
            // Demo tone rendered offline through a one-band EQ rack pass at mix 1 bypassed→identity:
            // keep the graph honest by running the rack with a wide-open EQ.
            let frames = 48000 * 3;
            let mut samples = Vec::with_capacity(frames * 2);
            for i in 0..frames {
                let s = ((2.0 * std::f64::consts::PI * 440.0 * i as f64 / 48000.0).sin() * 0.25) as f32;
                samples.push(s);
                samples.push(s * 0.8);
            }
            let buf = ruschtt_core::media::AudioBuffer { sample_rate: 48000, channels: 2, samples };
            let rendered = buf.render_rack(&[0], &[]);
            let buffer = Arc::new(rendered.samples);
            let playing = Arc::new(AtomicBool::new(true));
            let api = unsafe { Api::load()? };
            unsafe {
                let mut builder: *mut Builder = std::ptr::null_mut();
                if (api.create_stream_builder)(&mut builder) != 0 || builder.is_null() {
                    return None;
                }
                (api.set_direction)(builder, 0);
                (api.set_sample_rate)(builder, 48000);
                (api.set_channel_count)(builder, 2);
                (api.set_format)(builder, 10); // PCM_FLOAT
                let mut eng = Box::new(Engine {
                    stream: std::ptr::null_mut(),
                    api,
                    pos: Arc::new(std::sync::Mutex::new(0)),
                    buffer: buffer.clone(),
                    playing: playing.clone(),
                    user: std::ptr::null_mut(),
                });
                eng.user = &*eng as *const Engine as *mut c_void;
                (api.set_data_callback)(builder, callback, eng.user);
                let mut stream: *mut Stream = std::ptr::null_mut();
                let opened = (api.open_stream)(builder, &mut stream);
                (api.delete_builder)(builder);
                if opened != 0 || stream.is_null() {
                    return None;
                }
                eng.stream = stream;
                if (api.start_stream)(stream) != 0 {
                    (api.close_stream)(stream);
                    return None;
                }
                Some(eng)
            }
        }
        pub fn set_playing(&self, on: bool) {
            self.playing.store(on, Ordering::Relaxed);
        }
    }

    impl Drop for Engine {
        fn drop(&mut self) {
            unsafe {
                if !self.stream.is_null() {
                    (self.api.stop_stream)(self.stream);
                    (self.api.close_stream)(self.stream);
                }
            }
        }
    }
}

#[no_mangle]
fn android_main(app: AndroidApp) {
    let mut state = App::new_with_dir(app.internal_data_path());
    #[cfg(target_os = "android")]
    let mut audio_engine = audio::Engine::start();
    let mut surface: Option<softbuffer::Surface<WinHandle, WinHandle>> = None;
    let mut context: Option<softbuffer::Context<WinHandle>> = None;

    loop {
        let mut destroyed = false;
        app.poll_events(Some(Duration::from_millis(16)), |event| match event {
            PollEvent::Main(MainEvent::InitWindow { .. }) => {
                if let Some(window) = app.native_window() {
                    // Rebuild surface for the (possibly new) window.
                    let handle = WinHandle(window.ptr().as_ptr().cast());
                    if context.is_none() {
                        context = softbuffer::Context::new(handle).ok();
                    }
                    if let Some(ctx) = &context {
                        surface = softbuffer::Surface::new(ctx, handle).ok();
                    }
                }
            }
            PollEvent::Main(MainEvent::TerminateWindow { .. }) => {
                surface = None;
            }
            PollEvent::Main(MainEvent::InputAvailable) => {
                if let Ok(mut iter) = app.input_events_iter() {
                    while iter.next(|input| {
                        match input {
                            android_activity::input::InputEvent::MotionEvent(ev) => {
                                use android_activity::input::MotionAction;
                                match ev.action() {
                                    MotionAction::Move => {
                                        if state.scrubbing {
                                            if let Some(p) = ev.pointers().next() {
                                                state.scrub_to(p.x(), state.last_w, state.last_h);
                                            }
                                        }
                                    }
                                    MotionAction::Up | MotionAction::PointerUp | MotionAction::Cancel => {
                                        state.scrubbing = false;
                                    }
                                    MotionAction::Down | MotionAction::PointerDown => {
                                        if let Some(p) = ev.pointers().next() {
                                            if let Some(w) = app.native_window() {
                                                let _ = w;
                                            }
                                            // Coordinates are in window pixels; thread through
                                            // the current size via the surface if present.
                                            let (mut sw, mut sh) = (0f32, 0f32);
                                            if let Some(surf) = &surface {
                                                let _ = surf;
                                            }
                                            let _ = (&mut sw, &mut sh);
                                            // Size is resolved at render time; approximate with
                                            // the pointer position only for hit tests that
                                            // need w/h by using the last known size below.
                                            state.on_tap(p.x(), p.y(), state.last_w, state.last_h);
                                        }
                                    }
                                    _ => {}
                                }
                                InputStatus::Handled
                            }
                            _ => InputStatus::Unhandled,
                        }
                    }) {}
                }
            }
            PollEvent::Main(MainEvent::Destroy { .. }) => {
                destroyed = true;
            }
            _ => {}
        });
        if destroyed {
            break;
        }
        #[cfg(target_os = "android")]
        if let Some(eng) = &audio_engine {
            eng.set_playing(state.playing);
        }
        state.tick();
        if let Some(surf) = surface.as_mut() {
            // softbuffer requires resize() once to select its RGBx8888 buffer
            // format; without it buffer_mut() rejects the window's R5G6B5.
            if let Some(window) = app.native_window() {
                let bw = (window.width().max(1)) as u32;
                let bh = (window.height().max(1)) as u32;
                if let (Some(w), Some(h)) = (std::num::NonZeroU32::new(bw), std::num::NonZeroU32::new(bh)) {
                    let _ = surf.resize(w, h);
                }
            }
            if let Ok(mut buffer) = surf.buffer_mut() {
                let (bw, bh) = (buffer.width(), buffer.height());
                state.last_w = bw.get() as f32;
                state.last_h = bh.get() as f32;
                state.render(&mut buffer, bw.get(), bh.get());
                let _ = buffer.present();
            }
        }
    }
}
