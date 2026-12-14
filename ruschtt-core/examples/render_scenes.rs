//! Smoke-render real hybrid test scenes: parse + render each XML scene at
//! low res and report layer count + non-background pixel coverage.
//! Usage: cargo run --example render_scenes -- <scenes-dir>

use ruschtt_core::render::{render_scene, RenderOptions};

fn main() {
    let args: Vec<String> = std::env::args().collect();
    let dir = args.get(1).cloned().unwrap_or_else(|| {
        r"C:\Users\Rogie\AndroidStudioProjects\RuschttHybrid\shared\testdata\scenes".to_string()
    });
    let mut files: Vec<_> = std::fs::read_dir(&dir)
        .unwrap()
        .filter_map(|e| e.ok())
        .filter(|e| e.path().extension().map(|x| x == "xml").unwrap_or(false))
        .collect();
    files.sort_by_key(|e| e.path());
    for entry in &files {
        let name = entry.file_name().to_string_lossy().into_owned();
        let text = std::fs::read_to_string(entry.path()).unwrap();
        let root = match ruschtt_core::xml::parse_xml(&text) {
            Ok(r) => r,
            Err(e) => {
                println!("{name}: PARSE ERR {e}");
                continue;
            }
        };
        let fps = root.attr("fps").and_then(|v| v.parse().ok()).unwrap_or(30);
        let layers = ruschtt_core::scene::parse_scene_layers(&root, fps, false);
        let total = root.attr("totalTime").and_then(|v| v.parse::<f64>().ok()).unwrap_or(10000.0);
        let mid = total / 2.0;
        let sw: usize = root.attr("width").and_then(|v| v.parse().ok()).unwrap_or(1080);
        let sh: usize = root.attr("height").and_then(|v| v.parse().ok()).unwrap_or(1920);
        let (sw, sh) = (sw.min(1080).max(16), sh.min(1920).max(16));
        let img = render_scene(&layers, mid, sw, sh, &RenderOptions::default());
        let non_bg = img.px.chunks(4).filter(|c| !(c[0] == 0 && c[1] == 0 && c[2] == 0)).count();
        println!("{name}: layers={} nonbg={non_bg}/{}", layers.len(), sw * sh);
    }
}
