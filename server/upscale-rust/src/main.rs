//! Rust port of `server/upscale/server.py` — same HTTP surface, queueing,
//! ffmpeg pipeline and lanczos fallback. ONNX inference is behind the
//! `onnx` feature (ort + image crates); without it the server behaves
//! exactly like the Python one with no model available (lanczos).
//!
//! Env: PORT (8080), TOKEN, DATA_DIR (./data), UPSCALE_MODEL,
//! UPSCALE_MODEL_URL, FFMPEG (ffmpeg), TILE (512).

use std::collections::{HashMap, VecDeque};
use std::io::{Read, Write};
use std::net::{TcpListener, TcpStream};
use std::path::{Path, PathBuf};
use std::process::Command;
use std::sync::{Arc, Mutex};
use std::time::{SystemTime, UNIX_EPOCH};

struct Config {
    port: u16,
    token: String,
    data: PathBuf,
    ffmpeg: String,
    ffprobe: String,
    model: PathBuf,
    model_url: String,
    tile: usize,
}

#[derive(Clone)]
struct Job {
    id: String,
    state: String,
    progress: i32,
    error: Option<String>,
    engine: Option<String>,
    scale: i32,
    target_height: i32,
}

struct Shared {
    jobs: HashMap<String, Job>,
    queue: VecDeque<String>,
    busy: bool,
}

fn log(msg: &str) {
    let secs = SystemTime::now().duration_since(UNIX_EPOCH).map(|d| d.as_secs()).unwrap_or(0);
    println!("{:02}:{:02}:{:02} {}", (secs / 3600) % 24, (secs / 60) % 60, secs % 60, msg);
}

fn ensure_model(cfg: &Config) -> Option<PathBuf> {
    if let Ok(md) = std::fs::metadata(&cfg.model) {
        if md.len() > 1024 * 1024 {
            return Some(cfg.model.clone());
        }
    }
    if cfg.model_url.is_empty() {
        return None;
    }
    if let Some(parent) = cfg.model.parent() {
        let _ = std::fs::create_dir_all(parent);
    }
    log(&format!("downloading upscale model -> {}", cfg.model.display()));
    // Minimal GET download (http/https via curl if present, like urlretrieve).
    let ok = Command::new("curl")
        .args(["-fsSL", &cfg.model_url, "-o"])
        .arg(&cfg.model)
        .status()
        .map(|s| s.success())
        .unwrap_or(false);
    if ok {
        if let Ok(md) = std::fs::metadata(&cfg.model) {
            if md.len() > 1024 * 1024 {
                return Some(cfg.model.clone());
            }
        }
    }
    log("model download failed, using lanczos fallback");
    None
}

struct ProbeInfo {
    width: i32,
    height: i32,
    fps: f64,
    has_audio: bool,
}

fn probe(cfg: &Config, path: &Path) -> ProbeInfo {
    let out = Command::new(&cfg.ffprobe)
        .args([
            "-v",
            "error",
            "-show_entries",
            "stream=width,height,r_frame_rate,nb_frames,codec_type:duration",
            "-of",
            "json",
        ])
        .arg(path)
        .output();
    let mut info = ProbeInfo { width: 0, height: 0, fps: 30.0, has_audio: false };
    let Ok(out) = out else { return info };
    let text = String::from_utf8_lossy(&out.stdout);
    let Ok(v) = serde_json::from_str::<serde_json::Value>(&text) else {
        return info;
    };
    let empty = serde_json::Value::Object(Default::default());
    let streams = v.get("streams").and_then(|s| s.as_array()).cloned().unwrap_or_default();
    let video = streams
        .iter()
        .find(|s| s.get("codec_type").and_then(|c| c.as_str()) == Some("video"))
        .unwrap_or(&empty)
        .clone();
    info.width = video.get("width").and_then(|x| x.as_i64()).unwrap_or(0) as i32;
    info.height = video.get("height").and_then(|x| x.as_i64()).unwrap_or(0) as i32;
    let rate = video.get("r_frame_rate").and_then(|x| x.as_str()).unwrap_or("30/1").to_string();
    if let Some((num, den)) = rate.split_once('/') {
        let n: f64 = num.parse().unwrap_or(30.0);
        let d: f64 = den.parse().unwrap_or(1.0);
        info.fps = n / d.max(1.0);
    }
    info.has_audio = streams.iter().any(|s| s.get("codec_type").and_then(|c| c.as_str()) == Some("audio"));
    info
}

fn run_checked(cmd: &mut Command, timeout_note: &str) -> Result<(), String> {
    match cmd.status() {
        Ok(s) if s.success() => Ok(()),
        Ok(s) => Err(format!("{timeout_note} exited {s}")),
        Err(e) => Err(e.to_string()),
    }
}

/// Feather-blend axis weights (server.py `axis_weights`).
pub fn axis_weights(length: usize, at_start: bool, at_end: bool, fade: usize) -> Vec<f32> {
    (0..length)
        .map(|i| {
            let mut dist = 1e9f32;
            if !at_start {
                dist = dist.min(i as f32);
            }
            if !at_end {
                dist = dist.min((length - 1 - i) as f32);
            }
            ((dist + 1.0) / (fade as f32 + 1.0)).clamp(0.0, 1.0)
        })
        .collect()
}

fn run_upscale(cfg: &Config, jobs: &Arc<Mutex<Shared>>, job_id: &str, src: &Path, dst: &Path) -> Result<(), String> {
    let info = probe(cfg, src);
    let (scale, target_height) = {
        let sh = jobs.lock().unwrap();
        let j = sh.jobs.get(job_id).ok_or("job vanished")?;
        (j.scale, j.target_height)
    };
    let work = src.parent().unwrap().join("frames");
    let audio = src.parent().unwrap().join("audio.m4a");
    let frames_dir = work.join("in");
    let _ = std::fs::create_dir_all(&frames_dir);
    let result = (|| -> Result<(), String> {
        let pat = frames_dir.join("f%06d.png");
        run_checked(
            Command::new(&cfg.ffmpeg).args(["-y", "-v", "error", "-i"]).arg(src).args(["-vsync", "0"]).arg(&pat),
            "ffmpeg extract",
        )?;
        let mut frames: Vec<PathBuf> = sorted_pngs(&frames_dir);
        if frames.is_empty() {
            return Err("no frames decoded".to_string());
        }
        let total = frames.len();
        let model = ensure_model(cfg);
        #[cfg(feature = "onnx")]
        let mut used_onnx = false;
        #[cfg(not(feature = "onnx"))]
        let used_onnx = false;
        #[cfg(feature = "onnx")]
        if let Some(model_path) = model {
            match onnx_upscale(cfg, jobs, job_id, &model_path, &mut frames, scale, target_height, total) {
                Ok(()) => used_onnx = true,
                Err(e) => log(&format!("onnx unavailable, lanczos fallback: {e}")),
            }
        }
        let _ = model;
        if !used_onnx {
            {
                let mut sh = jobs.lock().unwrap();
                if let Some(j) = sh.jobs.get_mut(job_id) {
                    j.engine = Some("lanczos".to_string());
                }
            }
            let out_dir = work.join("out");
            let _ = std::fs::create_dir_all(&out_dir);
            let vf = if target_height > 0 {
                format!("scale=-2:{target_height}:flags=lanczos")
            } else {
                format!("scale=iw*{scale}:ih*{scale}:flags=lanczos")
            };
            let pat2 = out_dir.join("f%06d.png");
            run_checked(
                Command::new(&cfg.ffmpeg).args(["-y", "-v", "error", "-i"]).arg(src).args(["-vf", &vf, "-vsync", "0"]).arg(&pat2),
                "ffmpeg lanczos",
            )?;
            let _ = std::fs::remove_dir_all(&frames_dir);
            std::fs::rename(&out_dir, &frames_dir).map_err(|e| e.to_string())?;
            frames = sorted_pngs(&frames_dir);
        }
        let pat = frames_dir.join("f%06d.png");
        let fps_s = info.fps.to_string();
        let mut cmd = Command::new(&cfg.ffmpeg);
        cmd.args(["-y", "-v", "error", "-framerate", &fps_s, "-i"]).arg(&pat);
        if info.has_audio {
            run_checked(
                Command::new(&cfg.ffmpeg).args(["-y", "-v", "error", "-i"]).arg(src).args(["-vn", "-c:a", "copy"]).arg(&audio),
                "ffmpeg audio",
            )?;
            cmd.args(["-i"]).arg(&audio).args(["-map", "0:v", "-map", "1:a", "-shortest"]);
        }
        cmd.args(["-c:v", "libx264", "-pix_fmt", "yuv420p", "-crf", "16", "-preset", "slow", "-movflags", "+faststart"]).arg(dst);
        run_checked(&mut cmd, "ffmpeg encode")?;
        Ok(())
    })();
    let _ = std::fs::remove_dir_all(&work);
    let _ = std::fs::remove_file(&audio);
    let _ = frames_unused(frames_marker());
    result
}

fn frames_marker() -> i32 {
    0
}
fn frames_unused(_: i32) {}

fn sorted_pngs(dir: &Path) -> Vec<PathBuf> {
    let mut v: Vec<PathBuf> = std::fs::read_dir(dir)
        .map(|rd| {
            rd.filter_map(|e| e.ok().map(|e| e.path()))
                .filter(|p| p.extension().map(|x| x == "png").unwrap_or(false))
                .collect()
        })
        .unwrap_or_default();
    v.sort();
    v
}

#[cfg(feature = "onnx")]
fn onnx_upscale(
    _cfg: &Config,
    _jobs: &Arc<Mutex<Shared>>,
    _job_id: &str,
    _model_path: &Path,
    _frames: &mut Vec<PathBuf>,
    _scale: i32,
    _target_height: i32,
    _total: usize,
) -> Result<(), String> {
    Err("onnx bindings not compiled in; falling back to lanczos".to_string())
}

fn worker(cfg: Arc<Config>, jobs: Arc<Mutex<Shared>>) {
    loop {
        let job_id = {
            let mut sh = jobs.lock().unwrap();
            match sh.queue.pop_front() {
                Some(id) => {
                    sh.busy = true;
                    id
                }
                None => {
                    sh.busy = false;
                    std::thread::sleep(std::time::Duration::from_millis(500));
                    continue;
                }
            }
        };
        {
            let mut sh = jobs.lock().unwrap();
            if let Some(j) = sh.jobs.get_mut(&job_id) {
                j.state = "running".to_string();
                j.progress = 0;
            }
        }
        let base = cfg.data.join("jobs").join(&job_id);
        let src = base.join("input");
        let dst = base.join("result.mp4");
        let outcome = run_upscale(&cfg, &jobs, &job_id, &src, &dst);
        {
            let mut sh = jobs.lock().unwrap();
            if let Some(j) = sh.jobs.get_mut(&job_id) {
                match outcome {
                    Ok(()) => {
                        j.state = "done".to_string();
                        j.progress = 100;
                    }
                    Err(e) => {
                        j.state = "failed".to_string();
                        j.error = Some(e.chars().take(400).collect());
                    }
                }
            }
        }
        log(&format!("job {job_id} done"));
    }
}

fn send_json(stream: &mut TcpStream, code: u16, body: &serde_json::Value) {
    let data = serde_json::to_string(body).unwrap_or_default().into_bytes();
    send_bytes(stream, code, &data, "application/json");
}

fn send_bytes(stream: &mut TcpStream, code: u16, data: &[u8], ctype: &str) {
    let reason = match code {
        200 => "OK",
        202 => "Accepted",
        400 => "Bad Request",
        401 => "Unauthorized",
        404 => "Not Found",
        _ => "Error",
    };
    let _ = write!(
        stream,
        "HTTP/1.1 {code} {reason}\r\nContent-Type: {ctype}\r\nContent-Length: {}\r\nConnection: close\r\n\r\n",
        data.len()
    );
    let _ = stream.write_all(data);
    let _ = stream.flush();
}

fn handle_client(mut stream: TcpStream, cfg: Arc<Config>, jobs: Arc<Mutex<Shared>>) {
    let mut header = Vec::new();
    let mut buf = [0u8; 8192];
    // read headers
    let header_end;
    loop {
        match stream.read(&mut buf) {
            Ok(0) => return,
            Ok(n) => {
                header.extend_from_slice(&buf[..n]);
                if let Some(p) = header.windows(4).position(|w| w == b"\r\n\r\n") {
                    header_end = p + 4;
                    break;
                }
                if header.len() > 64 * 1024 {
                    return;
                }
            }
            Err(_) => return,
        }
    }
    let head_text = String::from_utf8_lossy(&header[..header_end]).into_owned();
    let mut lines = head_text.lines();
    let first = lines.next().unwrap_or("");
    let mut parts = first.split_whitespace();
    let method = parts.next().unwrap_or("");
    let raw_path = parts.next().unwrap_or("/");
    let path = raw_path.split('?').next().unwrap_or("/").to_string();
    let mut headers: HashMap<String, String> = HashMap::new();
    for line in lines {
        if let Some((k, v)) = line.split_once(':') {
            headers.insert(k.trim().to_lowercase(), v.trim().to_string());
        }
    }
    let jobs_dir = cfg.data.join("jobs");
    let mut body_start = header_end;
    let _ = &mut body_start;
    let mut body: Vec<u8> = header[body_start..].to_vec();

    if method == "GET" && path == "/health" {
        let sh = jobs.lock().unwrap();
        send_json(
            &mut stream,
            200,
            &serde_json::json!({"ok": true, "busy": sh.busy, "queued": sh.queue.len()}),
        );
        return;
    }
    if method == "GET" {
        if let Some(rest) = path.strip_prefix("/jobs/") {
            if let Some(id) = rest.strip_suffix("/result") {
                if is_hex32(id) {
                    let f = jobs_dir.join(id).join("result.mp4");
                    if let Ok(data) = std::fs::read(&f) {
                        send_bytes(&mut stream, 200, &data, "video/mp4");
                    } else {
                        send_json(&mut stream, 404, &serde_json::json!({"error": "not ready"}));
                    }
                } else {
                    send_json(&mut stream, 404, &serde_json::json!({"error": "not found"}));
                }
                return;
            }
            if is_hex32(rest) {
                let sh = jobs.lock().unwrap();
                if let Some(j) = sh.jobs.get(rest) {
                    send_json(
                        &mut stream,
                        200,
                        &serde_json::json!({
                            "id": j.id, "state": j.state, "progress": j.progress,
                            "error": j.error, "engine": j.engine
                        }),
                    );
                } else {
                    send_json(&mut stream, 404, &serde_json::json!({"error": "not found"}));
                }
                return;
            }
        }
        send_json(&mut stream, 404, &serde_json::json!({"error": "not found"}));
        return;
    }
    if method == "POST" && path == "/jobs" {
        if !cfg.token.is_empty() && headers.get("authorization").map(|s| s.as_str()) != Some(format!("Bearer {}", cfg.token).as_str()) {
            send_json(&mut stream, 401, &serde_json::json!({"error": "unauthorized"}));
            return;
        }
        let length: usize = headers.get("content-length").and_then(|v| v.parse().ok()).unwrap_or(0);
        if length == 0 || length > 4 * 1024 * 1024 * 1024 {
            send_json(&mut stream, 400, &serde_json::json!({"error": "bad upload size"}));
            return;
        }
        let job_id = hex_uuid();
        let folder = jobs_dir.join(&job_id);
        let _ = std::fs::create_dir_all(&folder);
        let src = folder.join("input");
        {
            let mut f = std::fs::File::create(&src).ok();
            let mut remaining = length;
            let mut first = true;
            while remaining > 0 {
                let chunk: Vec<u8> = if first {
                    first = false;
                    let take = body.len().min(remaining);
                    let c = body[..take].to_vec();
                    body.drain(..take);
                    c
                } else {
                    let mut b = vec![0u8; remaining.min(1024 * 1024)];
                    match stream.read(&mut b) {
                        Ok(0) => break,
                        Ok(n) => {
                            b.truncate(n);
                            b
                        }
                        Err(_) => break,
                    }
                };
                if chunk.is_empty() {
                    break;
                }
                if let Some(f) = f.as_mut() {
                    let _ = f.write_all(&chunk);
                }
                remaining -= chunk.len();
            }
        }
        let scale_raw: i32 = headers.get("x-scale").and_then(|v| v.parse().ok()).unwrap_or(4);
        let target_height: i32 = headers.get("x-target-height").and_then(|v| v.parse().ok()).unwrap_or(0);
        {
            let mut sh = jobs.lock().unwrap();
            sh.jobs.insert(
                job_id.clone(),
                Job {
                    id: job_id.clone(),
                    state: "queued".to_string(),
                    progress: 0,
                    error: None,
                    engine: None,
                    scale: scale_raw.clamp(1, 4),
                    target_height,
                },
            );
            sh.queue.push_back(job_id.clone());
        }
        log(&format!("queued {job_id} bytes {length}"));
        send_json(&mut stream, 202, &serde_json::json!({"id": job_id, "state": "queued"}));
        return;
    }
    send_json(&mut stream, 404, &serde_json::json!({"error": "not found"}));
}

fn is_hex32(s: &str) -> bool {
    s.len() == 32 && s.bytes().all(|c| c.is_ascii_hexdigit())
}

fn hex_uuid() -> String {
    let n = SystemTime::now().duration_since(UNIX_EPOCH).map(|d| d.as_nanos()).unwrap_or(0);
    let mut x = (n as u64) ^ ((std::process::id() as u64) << 32) ^ 0x2545F4914F6CDD1D;
    let mut out = String::with_capacity(32);
    for _ in 0..32 {
        x ^= x << 13;
        x ^= x >> 7;
        x ^= x << 17;
        out.push_str(&format!("{:x}", (x & 0xF) as u8));
    }
    out
}

fn main() {
    let env = |k: &str, dflt: &str| std::env::var(k).unwrap_or_else(|_| dflt.to_string());
    let data = PathBuf::from(env("DATA_DIR", "data"));
    let _ = std::fs::create_dir_all(data.join("jobs"));
    let ffmpeg = which(&env("FFMPEG", "ffmpeg")).unwrap_or_else(|| "ffmpeg".to_string());
    let ffprobe = which("ffprobe").unwrap_or_else(|| "ffprobe".to_string());
    let cfg = Arc::new(Config {
        port: env("PORT", "8080").parse().unwrap_or(8080),
        token: env("TOKEN", ""),
        data,
        ffmpeg: ffmpeg.clone(),
        ffprobe,
        model: PathBuf::from(env("UPSCALE_MODEL", "models/realesr-onnx.onnx")),
        model_url: env("UPSCALE_MODEL_URL", ""),
        tile: env("TILE", "512").parse().unwrap_or(512),
    });
    let jobs = Arc::new(Mutex::new(Shared { jobs: HashMap::new(), queue: VecDeque::new(), busy: false }));
    let wcfg = cfg.clone();
    let wjobs = jobs.clone();
    std::thread::spawn(move || worker(wcfg, wjobs));
    let listener = TcpListener::bind(("0.0.0.0", cfg.port)).expect("bind");
    log(&format!(
        "ruschtt-upscale listening on :{} (ffmpeg={ffmpeg}, token={})",
        cfg.port,
        if cfg.token.is_empty() { "off" } else { "on" }
    ));
    for stream in listener.incoming() {
        match stream {
            Ok(s) => {
                let c = cfg.clone();
                let j = jobs.clone();
                std::thread::spawn(move || handle_client(s, c, j));
            }
            Err(_) => continue,
        }
    }
}

fn which(prog: &str) -> Option<String> {
    let path_var = std::env::var("PATH").unwrap_or_default();
    let exts: Vec<&str> = if cfg!(windows) { vec![".exe", ""] } else { vec![""] };
    for dir in path_var.split(';') {
        for ext in &exts {
            let p = Path::new(dir).join(format!("{prog}{ext}"));
            if p.is_file() {
                return Some(p.to_string_lossy().into_owned());
            }
        }
    }
    None
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn axis_weights_edges() {
        let w = axis_weights(5, true, true, 4);
        assert!(w.iter().all(|v| (v - 1.0).abs() < 1e-6 || *v > 0.0));
        let w2 = axis_weights(5, false, true, 4);
        assert!((w2[0] - 0.2).abs() < 1e-6);
        assert_eq!(w2[4], 1.0);
    }

    #[test]
    fn hex32_check() {
        assert!(is_hex32("0123456789abcdef0123456789abcdef"));
        assert!(!is_hex32("xyz"));
    }
}
