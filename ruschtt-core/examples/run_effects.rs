//! Run real effect-pack shaders through the CPU SkSL interpreter.
//! Usage: cargo run --example run_effects -- <effects-dir> [limit]

use ruschtt_core::image::RgbaImage;
use ruschtt_core::sksl::{apply_sksl, UniformVal};
use std::collections::HashMap;

fn main() {
    let args: Vec<String> = std::env::args().collect();
    let dir = args.get(1).cloned().unwrap_or_else(|| {
        r"C:\Users\Rogie\AndroidStudioProjects\RuschttHybrid\shared\assets\effects".to_string()
    });
    let limit: usize = args.get(2).and_then(|s| s.parse().ok()).unwrap_or(20);
    let mut img = RgbaImage::new(16, 16, [0, 0, 0, 255]);
    for y in 0..16 {
        for x in 0..16 {
            img.set(x, y, [(x * 16) as u8, (y * 16) as u8, 128, 255]);
        }
    }
    let mut files: Vec<_> = std::fs::read_dir(&dir)
        .unwrap()
        .filter_map(|e| e.ok())
        .filter(|e| e.path().extension().map(|x| x == "json").unwrap_or(false))
        .collect();
    files.sort_by_key(|e| e.path());
    let (mut ok, mut native, mut bad) = (0usize, 0usize, 0usize);
    for entry in files.iter().take(limit) {
        let name = entry.file_name().to_string_lossy().into_owned();
        let text = std::fs::read_to_string(entry.path()).unwrap();
        let v: serde_json::Value = match serde_json::from_str(&text) {
            Ok(v) => v,
            Err(e) => {
                println!("{name}: JSON ERR {e}");
                bad += 1;
                continue;
            }
        };
        if v.get("sksl").and_then(|s| s.as_str()).is_none() {
            native += 1;
            continue;
        }
        let sksl = v["sksl"].as_str().unwrap();
        let mut u: HashMap<String, UniformVal> = HashMap::new();
        u.insert("size".into(), UniformVal::vec2(16.0, 16.0));
        u.insert("layer".into(), UniformVal::vec2(16.0, 16.0));
        u.insert("time".into(), UniformVal::F(0.0));
        if let Some(params) = v.get("params").and_then(|p| p.as_array()) {
            for p in params {
                let pname = p.get("id").and_then(|x| x.as_str()).unwrap_or("");
                if pname.is_empty() {
                    continue;
                }
                let d = p.get("default").cloned().unwrap_or(serde_json::Value::Null);
                let val = match &d {
                    serde_json::Value::Number(n) => n.as_f64().map(UniformVal::F),
                    serde_json::Value::Array(a) if a.len() == 2 => Some(UniformVal::vec2(
                        a[0].as_f64().unwrap_or(0.0) as f32,
                        a[1].as_f64().unwrap_or(0.0) as f32,
                    )),
                    serde_json::Value::Array(a) if a.len() == 4 => Some(UniformVal::vec4(
                        a[0].as_f64().unwrap_or(0.0) as f32,
                        a[1].as_f64().unwrap_or(0.0) as f32,
                        a[2].as_f64().unwrap_or(0.0) as f32,
                        a[3].as_f64().unwrap_or(0.0) as f32,
                    )),
                    _ => None,
                };
                if let Some(val) = val {
                    u.insert(pname.to_string(), val);
                }
            }
        }
        match apply_sksl(sksl, &img, &u) {
            Ok(out) => {
                ok += 1;
                if ok <= 5 {
                    println!("{name}: OK corner={:?}", out.get(0, 0));
                }
            }
            Err(e) => {
                bad += 1;
                println!("{name}: ERR {e}");
            }
        }
    }
    println!("ok={ok} native={native} bad={bad} (first {limit})");
}
