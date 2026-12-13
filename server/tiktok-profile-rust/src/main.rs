//! Rust port of `server/tiktok-profile/worker.js`: TikTok pipeline profile
//! aggregation + lossless patch endpoint. State lives in DATA_DIR JSON
//! files (reports.json / profile.json / override.json), mirroring the KV
//! keys of the Worker. Env: PORT (8788), ADMIN_TOKEN, DATA_DIR (./data).

mod patcher;

use serde_json::{json, Map, Value};
use std::collections::HashMap;
use std::io::{Read, Write};
use std::net::{TcpListener, TcpStream};
use std::path::PathBuf;
use std::sync::{Arc, Mutex};
use std::time::{SystemTime, UNIX_EPOCH};

const MAX_REPORTS: usize = 300;
const MAX_BODY: usize = 8192;
const MAX_PATCH: usize = 32 * 1024 * 1024;

fn now_ms() -> i64 {
    SystemTime::now().duration_since(UNIX_EPOCH).map(|d| d.as_millis() as i64).unwrap_or(0)
}

fn seed_profile() -> Value {
    json!({
        "version": 1,
        "source": "seed",
        "samples": 4,
        "updatedAt": 0,
        "patcher": {
            "method": "obx",
            "inflationRate": 10,
            "dummySizes": {"avc1": 8, "hvc1": 16, "hev1": 16, "vp09": 4, "av01": 4, "mp4v": 8},
            "trailingBytes": 184100,
            "comment": "Patched by Ruschtt",
        },
        "encoderTag": "Lavf58.76.100",
        "ftypMajor": "isom",
        "ftypCompat": ["isom", "iso2", "avc1", "mp41"],
        "moovFirst": true,
        "hasFree": true,
        "noBtrt": true,
        "originalLane": {"observed": true, "samples": 3},
        "originalAspects": ["9:16"],
        "ladderAspects": ["16:9"],
        "ladderTop": {"gear": "adapt_lower_720_1", "codec": "hevc", "width": 1280, "height": 720, "actualKbps": 461},
        "audioKbps": 65,
        "notes": [
            "Measured from delivered TikTok files: transcoded items carry Lavf58.76.100; short uploads may pass through untouched (original lane).",
            "Declared Bitrate on HEVC rungs is an encoder cap, not the average; use DataSize-derived actuals.",
        ],
    })
}

#[derive(Clone)]
struct State {
    reports: Vec<Value>,
    profile: Option<Value>,
    override_: Option<Value>,
}

struct Store {
    dir: PathBuf,
    state: Mutex<State>,
}

impl Store {
    fn load(dir: PathBuf) -> Store {
        let (reports, profile, override_) = {
            let read = |name: &str| -> Option<Value> {
                std::fs::read_to_string(dir.join(name)).ok().and_then(|t| serde_json::from_str(&t).ok())
            };
            let reports = read("reports.json").and_then(|v| v.as_array().cloned()).unwrap_or_default();
            let profile = read("profile.json");
            let override_ = read("override.json");
            (reports, profile, override_)
        };
        Store { dir, state: Mutex::new(State { reports, profile, override_ }) }
    }
    fn save(&self, name: &str, value: &Value) {
        let _ = std::fs::write(self.dir.join(name), serde_json::to_string(value).unwrap_or_default());
    }
    fn current_profile(&self) -> Value {
        let st = self.state.lock().unwrap();
        let base = st.profile.clone().unwrap_or_else(seed_profile);
        match &st.override_ {
            Some(ov) => {
                let mut out = base.as_object().cloned().unwrap_or_default();
                if let Some(ov_obj) = ov.as_object() {
                    for (k, v) in ov_obj {
                        out.insert(k.clone(), v.clone());
                    }
                }
                out.insert("source".to_string(), json!("override"));
                Value::Object(out)
            }
            None => base,
        }
    }
}

fn clamp_num(v: Option<f64>, min: f64, max: f64, fallback: f64) -> f64 {
    let n = v.filter(|x| x.is_finite()).unwrap_or(fallback);
    n.min(max).max(min)
}
fn clean_str(v: Option<&Value>, max_len: usize) -> String {
    match v.and_then(|x| x.as_str()) {
        Some(s) => s.trim().chars().take(max_len).collect(),
        None => String::new(),
    }
}
fn num(v: &Value, key: &str) -> Option<f64> {
    v.get(key).and_then(|x| x.as_f64())
}

fn sanitize_report(r: &Value) -> Option<Value> {
    if !r.is_object() {
        return None;
    }
    let lane_raw = r.get("lane").and_then(|v| v.as_str()).unwrap_or("");
    let lane = if lane_raw == "original" || lane_raw == "ladder" { lane_raw.to_string() } else { String::new() };
    let gear = clean_str(r.get("gear"), 48);
    let codec = clean_str(r.get("codec"), 16);
    if lane.is_empty() && gear.is_empty() && codec.is_empty() {
        return None;
    }
    let mut out = Map::new();
    let put = |out: &mut Map<String, Value>, k: &str, v: Value| {
        out.insert(k.to_string(), v);
    };
    put(&mut out, "lane", json!(if !lane.is_empty() { lane.clone() } else if !gear.is_empty() { "ladder".to_string() } else { "original".to_string() }));
    put(&mut out, "definition", json!(clean_str(r.get("definition"), 16)));
    put(&mut out, "codec", json!(codec));
    put(&mut out, "gear", json!(gear));
    put(&mut out, "width", json!(clamp_num(num(r, "width"), 0.0, 16384.0, 0.0).round() as i64));
    put(&mut out, "height", json!(clamp_num(num(r, "height"), 0.0, 16384.0, 0.0).round() as i64));
    put(&mut out, "fps", json!(clamp_num(num(r, "fps"), 0.0, 240.0, 0.0)));
    put(&mut out, "kbps", json!(clamp_num(num(r, "kbps"), 0.0, 200000.0, 0.0).round() as i64));
    put(&mut out, "durationSec", json!(clamp_num(num(r, "durationSec"), 0.0, 86400.0, 0.0)));
    put(&mut out, "gopSeconds", json!(clamp_num(num(r, "gopSeconds"), 0.0, 60.0, 0.0)));
    put(&mut out, "moovFirst", json!(r.get("moovFirst").and_then(|v| v.as_bool()).unwrap_or(false)));
    put(&mut out, "fragmented", json!(r.get("fragmented").and_then(|v| v.as_bool()).unwrap_or(false)));
    put(&mut out, "hasFree", json!(r.get("hasFree").and_then(|v| v.as_bool()).unwrap_or(false)));
    put(&mut out, "hasBtrt", json!(r.get("hasBtrt").and_then(|v| v.as_bool()).unwrap_or(false)));
    put(&mut out, "ftypMajor", json!(clean_str(r.get("ftypMajor"), 8)));
    put(&mut out, "ftypCompatStr", json!(clean_str(r.get("ftypCompatStr"), 64)));
    put(&mut out, "encoderTag", json!(clean_str(r.get("encoderTag"), 64)));
    put(&mut out, "hashVerified", json!(r.get("hashVerified").and_then(|v| v.as_bool()).unwrap_or(false)));
    put(&mut out, "audioKbps", json!(clamp_num(num(r, "audioKbps"), 0.0, 512.0, 0.0).round() as i64));
    put(&mut out, "urlKey", json!(clean_str(r.get("urlKey"), 160)));
    put(&mut out, "vqScore", json!(clean_str(r.get("vqScore"), 16)));
    put(&mut out, "volumeLoudness", json!(clamp_num(num(r, "volumeLoudness"), -70.0, 10.0, 0.0)));
    let source = clean_str(r.get("source"), 16);
    put(&mut out, "source", json!(if source.is_empty() { "check".to_string() } else { source }));
    put(&mut out, "at", json!(now_ms()));
    Some(Value::Object(out))
}

fn mode_of<'a>(values: impl Iterator<Item = &'a str>) -> Option<String> {
    let mut counts: HashMap<String, usize> = HashMap::new();
    let mut order: Vec<String> = Vec::new();
    for v in values {
        if v.is_empty() {
            continue;
        }
        let e = counts.entry(v.to_string()).or_insert(0);
        if *e == 0 {
            order.push(v.to_string());
        }
        *e += 1;
    }
    let mut best: Option<String> = None;
    let mut best_count = 0usize;
    for v in &order {
        let c = counts[v];
        if c > best_count {
            best_count = c;
            best = Some(v.clone());
        }
    }
    best
}

fn gcd(a: i64, b: i64) -> i64 {
    let (mut x, mut y) = (a.abs(), b.abs());
    while y != 0 {
        let t = x % y;
        x = y;
        y = t;
    }
    if x == 0 {
        1
    } else {
        x
    }
}

fn aspect_bucket(width: f64, height: f64) -> String {
    let (w, h) = (width.round() as i64, height.round() as i64);
    if !(w > 0) || !(h > 0) {
        return String::new();
    }
    let g = gcd(w, h);
    let (rw, rh) = (w / g, h / g);
    if rw <= 64 && rh <= 64 {
        format!("{rw}:{rh}")
    } else {
        format!("{:.2}:1", w as f64 / h as f64)
    }
}

fn aspect_modes(rows: &[Value]) -> Vec<String> {
    let mut counts: HashMap<String, usize> = HashMap::new();
    for r in rows {
        let b = aspect_bucket(num(r, "width").unwrap_or(0.0), num(r, "height").unwrap_or(0.0));
        if !b.is_empty() {
            *counts.entry(b).or_insert(0) += 1;
        }
    }
    let mut entries: Vec<(String, usize)> = counts.into_iter().collect();
    entries.sort_by(|a, b| b.1.cmp(&a.1));
    entries.into_iter().map(|(b, _)| b).collect()
}

fn median(nums: &[f64]) -> f64 {
    let mut v: Vec<f64> = nums.iter().copied().filter(|n| *n > 0.0).collect();
    if v.is_empty() {
        return 0.0;
    }
    v.sort_by(|a, b| a.partial_cmp(b).unwrap_or(std::cmp::Ordering::Equal));
    v[v.len() / 2]
}

fn field_str<'a>(r: &'a Value, key: &str) -> &'a str {
    r.get(key).and_then(|v| v.as_str()).unwrap_or("")
}

fn aggregate(reports: &[Value]) -> Value {
    let seed = seed_profile();
    let originals: Vec<Value> = reports.iter().filter(|r| field_str(r, "lane") == "original").cloned().collect();
    let ladder: Vec<Value> = reports.iter().filter(|r| field_str(r, "lane") == "ladder").cloned().collect();
    let lavf: Vec<&str> = reports.iter().map(|r| field_str(r, "encoderTag")).filter(|t| t.starts_with("Lavf")).collect();
    let ftyp_majors: Vec<&str> = reports.iter().map(|r| field_str(r, "ftypMajor")).collect();
    let compat_str = mode_of(reports.iter().map(|r| field_str(r, "ftypCompatStr")));
    let trait_rows: Vec<&Value> = reports.iter().filter(|r| !field_str(r, "ftypMajor").is_empty()).collect();
    let moov_count = trait_rows.iter().filter(|r| r.get("moovFirst").and_then(|v| v.as_bool()) == Some(true)).count();
    let free_count = trait_rows.iter().filter(|r| r.get("hasFree").and_then(|v| v.as_bool()) == Some(true)).count();
    let btrt_count = trait_rows.iter().filter(|r| r.get("hasBtrt").and_then(|v| v.as_bool()) == Some(true)).count();
    let top_gear = mode_of(ladder.iter().map(|r| field_str(r, "gear")));
    let top_rows: Vec<Value> = match &top_gear {
        Some(g) => ladder.iter().filter(|r| field_str(r, "gear") == g.as_str()).cloned().collect(),
        None => Vec::new(),
    };
    let seed_get = |k: &str| seed.get(k).cloned().unwrap_or(Value::Null);
    let encoder_tag = mode_of(lavf.into_iter()).unwrap_or_else(|| seed_get("encoderTag").as_str().unwrap_or("").to_string());
    let ftyp_major = mode_of(ftyp_majors.into_iter()).unwrap_or_else(|| seed_get("ftypMajor").as_str().unwrap_or("").to_string());
    let ftyp_compat = match &compat_str {
        Some(s) => Value::Array(s.split_whitespace().filter(|x| !x.is_empty()).take(6).map(|x| json!(x)).collect()),
        None => seed_get("ftypCompat"),
    };
    let moov_first = if !trait_rows.is_empty() {
        moov_count * 2 >= trait_rows.len()
    } else {
        seed_get("moovFirst").as_bool().unwrap_or(true)
    };
    let has_free = if !trait_rows.is_empty() {
        free_count * 2 >= trait_rows.len()
    } else {
        seed_get("hasFree").as_bool().unwrap_or(true)
    };
    let no_btrt = if !trait_rows.is_empty() {
        btrt_count * 2 < trait_rows.len()
    } else {
        seed_get("noBtrt").as_bool().unwrap_or(true)
    };
    let orig_aspects = {
        let m = aspect_modes(&originals);
        if m.is_empty() {
            seed_get("originalAspects")
        } else {
            json!(m)
        }
    };
    let ladder_aspects = {
        let m = aspect_modes(&ladder);
        if m.is_empty() {
            seed_get("ladderAspects")
        } else {
            json!(m)
        }
    };
    let ladder_top = match top_rows.first() {
        Some(top) => {
            let m = median(&top_rows.iter().map(|r| num(r, "kbps").unwrap_or(0.0)).collect::<Vec<_>>());
            let v = if m != 0.0 { m } else { num(top, "kbps").unwrap_or(0.0) };
            json!({
                "gear": field_str(top, "gear"),
                "codec": field_str(top, "codec"),
                "width": num(top, "width").unwrap_or(0.0) as i64,
                "height": num(top, "height").unwrap_or(0.0) as i64,
                "actualKbps": v.round() as i64,
            })
        }
        None => seed_get("ladderTop"),
    };
    let audio_kbps = {
        let m = median(&ladder.iter().map(|r| num(r, "audioKbps").unwrap_or(0.0)).collect::<Vec<_>>());
        let v = if m != 0.0 { m } else { seed_get("audioKbps").as_f64().unwrap_or(0.0) };
        v.round() as i64
    };
    json!({
        "version": 1,
        "source": "community",
        "samples": reports.len(),
        "updatedAt": now_ms(),
        "encoderTag": encoder_tag,
        "ftypMajor": ftyp_major,
        "ftypCompat": ftyp_compat,
        "moovFirst": moov_first,
        "hasFree": has_free,
        "noBtrt": no_btrt,
        "originalLane": {"observed": !originals.is_empty(), "samples": originals.len()},
        "originalAspects": orig_aspects,
        "ladderAspects": ladder_aspects,
        "ladderTop": ladder_top,
        "audioKbps": audio_kbps,
        "patcher": seed_get("patcher"),
        "notes": seed_get("notes"),
    })
}

fn send_json(stream: &mut TcpStream, code: u16, body: &Value, extra: &[(&str, &str)]) {
    let text = serde_json::to_string(body).unwrap_or_default();
    let reason = match code {
        200 => "OK",
        400 => "Bad Request",
        401 => "Unauthorized",
        404 => "Not Found",
        413 => "Payload Too Large",
        422 => "Unprocessable Entity",
        501 => "Not Implemented",
        _ => "Error",
    };
    let mut head = format!(
        "HTTP/1.1 {code} {reason}\r\nContent-Type: application/json\r\nCache-Control: no-store\r\nContent-Length: {}\r\n",
        text.len()
    );
    for (k, v) in extra {
        head.push_str(&format!("{k}: {v}\r\n"));
    }
    head.push_str("Connection: close\r\n\r\n");
    let _ = stream.write_all(head.as_bytes());
    let _ = stream.write_all(text.as_bytes());
    let _ = stream.flush();
}

fn send_bytes(stream: &mut TcpStream, code: u16, data: &[u8], ctype: &str, extra: &[(&str, &str)]) {
    let reason = if code == 200 { "OK" } else { "Error" };
    let mut head = format!(
        "HTTP/1.1 {code} {reason}\r\nContent-Type: {ctype}\r\nContent-Length: {}\r\nConnection: close\r\n",
        data.len()
    );
    for (k, v) in extra {
        head.push_str(&format!("{k}: {v}\r\n"));
    }
    head.push_str("\r\n");
    let _ = stream.write_all(head.as_bytes());
    let _ = stream.write_all(data);
    let _ = stream.flush();
}

fn read_head(stream: &mut TcpStream) -> Option<(String, HashMap<String, String>, Vec<u8>)> {
    let mut header = Vec::new();
    let mut buf = [0u8; 8192];
    let header_end = loop {
        match stream.read(&mut buf) {
            Ok(0) => return None,
            Ok(n) => {
                header.extend_from_slice(&buf[..n]);
                if let Some(p) = header.windows(4).position(|w| w == b"\r\n\r\n") {
                    break p + 4;
                }
                if header.len() > 16 * 1024 {
                    return None;
                }
            }
            Err(_) => return None,
        }
    };
    let text = String::from_utf8_lossy(&header[..header_end]).into_owned();
    let mut lines = text.lines();
    let first = lines.next()?.to_string();
    let mut headers = HashMap::new();
    for line in lines {
        if let Some((k, v)) = line.split_once(':') {
            headers.insert(k.trim().to_lowercase(), v.trim().to_string());
        }
    }
    Some((first, headers, header[header_end..].to_vec()))
}

fn read_body(stream: &mut TcpStream, headers: &HashMap<String, String>, mut body: Vec<u8>) -> Vec<u8> {
    let len: usize = headers.get("content-length").and_then(|v| v.parse().ok()).unwrap_or(0);
    while body.len() < len {
        let mut buf = vec![0u8; (len - body.len()).min(1 << 20)];
        match stream.read(&mut buf) {
            Ok(0) => break,
            Ok(n) => {
                buf.truncate(n);
                body.extend_from_slice(&buf);
            }
            Err(_) => break,
        }
    }
    body.truncate(len);
    body
}

fn handle(mut stream: TcpStream, store: Arc<Store>, admin_token: String) {
    let Some((first, headers, rest)) = read_head(&mut stream) else { return };
    let mut parts = first.split_whitespace();
    let method = parts.next().unwrap_or("").to_string();
    let raw_path = parts.next().unwrap_or("/").to_string();
    let path = raw_path.split('?').next().unwrap_or("/").trim_end_matches('/').to_string();
    let path = if path.is_empty() { "/".to_string() } else { path };
    let err = |stream: &mut TcpStream, code: u16, msg: &str| {
        send_json(stream, code, &json!({"error": msg}), &[]);
    };

    if path == "/health" && method == "GET" {
        let n = store.state.lock().unwrap().reports.len();
        send_json(&mut stream, 200, &json!({"ok": true, "samples": n}), &[]);
        return;
    }
    if path == "/profile" && method == "GET" {
        let p = store.current_profile();
        send_json(&mut stream, 200, &p, &[("Cache-Control", "public, max-age=300")]);
        return;
    }
    if path == "/patch" && method == "POST" {
        let length: usize = headers.get("content-length").and_then(|v| v.parse().ok()).unwrap_or(0);
        if length > MAX_PATCH {
            send_json(&mut stream, 413, &json!({"error": "too_large", "limit": MAX_PATCH}), &[]);
            return;
        }
        let body = read_body(&mut stream, &headers, rest);
        if body.len() > MAX_PATCH {
            send_json(&mut stream, 413, &json!({"error": "too_large", "limit": MAX_PATCH}), &[]);
            return;
        }
        let profile = store.current_profile();
        let comment = profile
            .get("patcher")
            .and_then(|p| p.get("comment"))
            .and_then(|c| c.as_str())
            .filter(|s| !s.is_empty())
            .unwrap_or(patcher::DEFAULT_COMMENT);
        match patcher::patch_mp4(&body, comment) {
            Ok(patched) => send_bytes(
                &mut stream,
                200,
                &patched,
                "video/mp4",
                &[("Content-Disposition", "attachment; filename=\"patched.mp4\""), ("Cache-Control", "no-store")],
            ),
            Err(e) => send_json(&mut stream, 422, &json!({"error": "patch_failed", "message": e}), &[]),
        }
        return;
    }
    if path == "/report" && method == "POST" {
        let length: usize = headers.get("content-length").and_then(|v| v.parse().ok()).unwrap_or(0);
        if length > MAX_BODY {
            err(&mut stream, 413, "too_large");
            return;
        }
        let body = read_body(&mut stream, &headers, rest);
        let Ok(value) = serde_json::from_slice::<Value>(&body) else {
            err(&mut stream, 400, "invalid_json");
            return;
        };
        let Some(report) = sanitize_report(&value) else {
            err(&mut stream, 400, "invalid_report");
            return;
        };
        let (count, profile_json) = {
            let mut st = store.state.lock().unwrap();
            st.reports.push(report);
            while st.reports.len() > MAX_REPORTS {
                st.reports.remove(0);
            }
            let profile = aggregate(&st.reports);
            st.profile = Some(profile.clone());
            (st.reports.len(), profile)
        };
        store.save("reports.json", &json!(store.state.lock().unwrap().reports));
        store.save("profile.json", &profile_json);
        send_json(&mut stream, 200, &json!({"ok": true, "samples": count}), &[]);
        return;
    }
    if path == "/admin/profile" && (method == "POST" || method == "DELETE") {
        if admin_token.is_empty() {
            err(&mut stream, 501, "admin_not_configured");
            return;
        }
        if headers.get("x-admin-token").map(|s| s.as_str()) != Some(admin_token.as_str()) {
            err(&mut stream, 401, "unauthorized");
            return;
        }
        if method == "DELETE" {
            store.state.lock().unwrap().override_ = None;
            let _ = std::fs::remove_file(store.dir.join("override.json"));
            send_json(&mut stream, 200, &json!({"ok": true, "cleared": true}), &[]);
            return;
        }
        let body = read_body(&mut stream, &headers, rest);
        let Ok(value) = serde_json::from_slice::<Value>(&body) else {
            err(&mut stream, 400, "invalid_json");
            return;
        };
        if !value.is_object() {
            err(&mut stream, 400, "invalid_profile");
            return;
        }
        let seed = seed_profile();
        let mut ov = Map::new();
        let slice_str = |v: &Value, n: usize| -> String { v.as_str().unwrap_or("").chars().take(n).collect() };
        if let Some(v) = value.get("encoderTag").filter(|v| v.is_string()) {
            ov.insert("encoderTag".into(), json!(slice_str(v, 64)));
        }
        if let Some(v) = value.get("ftypMajor").filter(|v| v.is_string()) {
            ov.insert("ftypMajor".into(), json!(slice_str(v, 8)));
        }
        if let Some(a) = value.get("ftypCompat").and_then(|v| v.as_array()) {
            ov.insert(
                "ftypCompat".into(),
                Value::Array(a.iter().take(6).map(|s| json!(s.to_string().chars().take(4).collect::<String>())).collect()),
            );
        }
        for k in ["moovFirst", "hasFree", "noBtrt"] {
            if let Some(b) = value.get(k).and_then(|v| v.as_bool()) {
                ov.insert(k.into(), json!(b));
            }
        }
        if let Some(lt) = value.get("ladderTop").filter(|v| v.is_object()) {
            ov.insert("ladderTop".into(), lt.clone());
        }
        if let Some(n) = value.get("audioKbps").and_then(|v| v.as_f64()) {
            ov.insert("audioKbps".into(), json!(clamp_num(Some(n), 0.0, 512.0, 0.0).round() as i64));
        }
        if let Some(p) = value.get("patcher").filter(|v| v.is_object()) {
            let mut merged = seed.get("patcher").and_then(|v| v.as_object()).cloned().unwrap_or_default();
            if let Some(m) = p.get("method").and_then(|v| v.as_str()) {
                merged.insert("method".into(), json!(m.chars().take(8).collect::<String>()));
            }
            if let Some(c) = p.get("comment").and_then(|v| v.as_str()) {
                merged.insert("comment".into(), json!(c.chars().take(120).collect::<String>()));
            }
            if let Some(n) = p.get("inflationRate").and_then(|v| v.as_f64()) {
                merged.insert("inflationRate".into(), json!(clamp_num(Some(n), 1.0, 100.0, 10.0).round() as i64));
            }
            if let Some(n) = p.get("trailingBytes").and_then(|v| v.as_f64()) {
                merged.insert("trailingBytes".into(), json!(clamp_num(Some(n), 0.0, 1000000.0, 184100.0).round() as i64));
            }
            if let Some(ds) = p.get("dummySizes").and_then(|v| v.as_object()) {
                let mut m2 = Map::new();
                for (k, v) in ds.iter().take(32) {
                    m2.insert(
                        k.chars().take(4).collect::<String>(),
                        json!(clamp_num(v.as_f64(), 0.0, 4096.0, 8.0).round() as i64),
                    );
                }
                merged.insert("dummySizes".into(), Value::Object(m2));
            }
            ov.insert("patcher".into(), Value::Object(merged));
        }
        for k in ["originalAspects", "ladderAspects"] {
            if let Some(a) = value.get(k).and_then(|v| v.as_array()) {
                ov.insert(
                    k.into(),
                    Value::Array(a.iter().take(6).map(|s| json!(s.to_string().chars().take(16).collect::<String>())).collect()),
                );
            }
        }
        if let Some(a) = value.get("notes").and_then(|v| v.as_array()) {
            ov.insert(
                "notes".into(),
                Value::Array(a.iter().take(8).map(|s| json!(s.to_string().chars().take(200).collect::<String>())).collect()),
            );
        }
        ov.insert("updatedAt".into(), json!(now_ms()));
        let ov_value = Value::Object(ov.clone());
        store.state.lock().unwrap().override_ = Some(ov_value.clone());
        store.save("override.json", &ov_value);
        send_json(&mut stream, 200, &json!({"ok": true, "override": ov_value}), &[]);
        return;
    }
    err(&mut stream, 404, "not_found");
}

fn main() {
    let port: u16 = std::env::var("PORT").ok().and_then(|v| v.parse().ok()).unwrap_or(8788);
    let host = std::env::var("HOST").unwrap_or_else(|_| "0.0.0.0".to_string());
    let dir = PathBuf::from(std::env::var("DATA_DIR").unwrap_or_else(|_| "data".to_string()));
    let _ = std::fs::create_dir_all(&dir);
    let admin_token = std::env::var("ADMIN_TOKEN").unwrap_or_default();
    let store = Arc::new(Store::load(dir));
    let listener = TcpListener::bind((host.as_str(), port)).expect("bind tiktok-profile");
    eprintln!("ruschtt-tiktok-profile listening on {host}:{port}");
    for stream in listener.incoming() {
        match stream {
            Ok(s) => {
                let st = store.clone();
                let tok = admin_token.clone();
                std::thread::spawn(move || handle(s, st, tok));
            }
            Err(_) => continue,
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn sanitize_and_aggregate() {
        let r = sanitize_report(&json!({"lane":"ladder","gear":"adapt_lower_720_1","codec":"hevc","width":1280,"height":720,"kbps":460,"encoderTag":"Lavf58.76.100","ftypMajor":"isom","audioKbps":64})).unwrap();
        assert_eq!(r["lane"], json!("ladder"));
        let agg = aggregate(&[r]);
        assert_eq!(agg["samples"], json!(1));
        assert_eq!(agg["ladderTop"]["gear"], json!("adapt_lower_720_1"));
        assert_eq!(agg["encoderTag"], json!("Lavf58.76.100"));
    }

    #[test]
    fn aspect_buckets() {
        assert_eq!(aspect_bucket(1080.0, 1920.0), "9:16");
        assert_eq!(aspect_bucket(1000.0, 1000.0), "1:1");
        assert_eq!(aspect_bucket(0.0, 10.0), "");
    }
}
