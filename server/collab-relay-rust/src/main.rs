//! Rust port of `server/collab-relay/worker.js`: a deliberately dumb
//! one-room WebSocket forwarder. Rooms vanish when the last socket closes;
//! all authority lives in the host phone's collab session.
//!   GET /collab?room=CODE  (WebSocket upgrade required)
//! Env: PORT (8787), HOST (0.0.0.0)

use std::collections::HashMap;
use std::io::{Read, Write};
use std::net::{TcpListener, TcpStream};
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{Duration, SystemTime, UNIX_EPOCH};

const MAX_MESSAGE_BYTES: usize = 4 * 1024 * 1024;
const MAX_PEERS: usize = 32;
const RATE_PER_MINUTE: i64 = 4000;

fn now_ms() -> i64 {
    SystemTime::now().duration_since(UNIX_EPOCH).map(|d| d.as_millis() as i64).unwrap_or(0)
}

// ---- SHA-1 (for Sec-WebSocket-Accept) --------------------------------------

fn sha1(input: &[u8]) -> [u8; 20] {
    let mut h: [u32; 5] = [0x67452301, 0xEFCDAB89, 0x98BADCFE, 0x10325476, 0xC3D2E1F0];
    let bit_len = (input.len() as u64) * 8;
    let mut data = input.to_vec();
    data.push(0x80);
    while data.len() % 64 != 56 {
        data.push(0);
    }
    data.extend_from_slice(&bit_len.to_be_bytes());
    for chunk in data.chunks(64) {
        let mut w = [0u32; 80];
        for i in 0..16 {
            w[i] = u32::from_be_bytes([chunk[i * 4], chunk[i * 4 + 1], chunk[i * 4 + 2], chunk[i * 4 + 3]]);
        }
        for i in 16..80 {
            w[i] = (w[i - 3] ^ w[i - 8] ^ w[i - 14] ^ w[i - 16]).rotate_left(1);
        }
        let (mut a, mut b, mut c, mut d, mut e) = (h[0], h[1], h[2], h[3], h[4]);
        for i in 0..80 {
            let (f, k) = match i {
                0..=19 => ((b & c) | (!b & d), 0x5A827999u32),
                20..=39 => (b ^ c ^ d, 0x6ED9EBA1),
                40..=59 => ((b & c) | (b & d) | (c & d), 0x8F1BBCDC),
                _ => (b ^ c ^ d, 0xCA62C1D6),
            };
            let tmp = a
                .rotate_left(5)
                .wrapping_add(f)
                .wrapping_add(e)
                .wrapping_add(k)
                .wrapping_add(w[i]);
            e = d;
            d = c;
            c = b.rotate_left(30);
            b = a;
            a = tmp;
        }
        h[0] = h[0].wrapping_add(a);
        h[1] = h[1].wrapping_add(b);
        h[2] = h[2].wrapping_add(c);
        h[3] = h[3].wrapping_add(d);
        h[4] = h[4].wrapping_add(e);
    }
    let mut out = [0u8; 20];
    for (i, v) in h.iter().enumerate() {
        out[i * 4..i * 4 + 4].copy_from_slice(&v.to_be_bytes());
    }
    out
}

const B64: &[u8] = b"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";

fn base64_encode(data: &[u8]) -> String {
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

// ---- room state -------------------------------------------------------------

struct Peer {
    id: u64,
    stream: Arc<Mutex<TcpStream>>,
    tokens: i64,
    bucket_at: i64,
}

struct Room {
    peers: Vec<Peer>,
}

impl Room {
    fn allow(&mut self, peer_id: u64) -> bool {
        let now = now_ms();
        let Some(p) = self.peers.iter_mut().find(|p| p.id == peer_id) else {
            return false;
        };
        if now - p.bucket_at > 60_000 {
            p.tokens = RATE_PER_MINUTE;
            p.bucket_at = now;
        }
        if p.tokens <= 0 {
            return false;
        }
        p.tokens -= 1;
        true
    }
}

type Rooms = Arc<Mutex<HashMap<String, Arc<Mutex<Room>>>>>;
static NEXT_ID: AtomicU64 = AtomicU64::new(1);

fn send_frame(stream: &Arc<Mutex<TcpStream>>, opcode: u8, payload: &[u8]) -> bool {
    let mut frame = vec![0x80u8 | opcode];
    let len = payload.len();
    if len < 126 {
        frame.push(len as u8);
    } else if len <= 0xFFFF {
        frame.push(126);
        frame.extend_from_slice(&(len as u16).to_be_bytes());
    } else {
        frame.push(127);
        frame.extend_from_slice(&(len as u64).to_be_bytes());
    }
    frame.extend_from_slice(payload);
    match stream.lock() {
        Ok(mut s) => {
            let _ = s.set_write_timeout(Some(Duration::from_secs(5)));
            s.write_all(&frame).is_ok() && s.flush().is_ok()
        }
        Err(_) => false,
    }
}

fn broadcast(room: &Arc<Mutex<Room>>, from_id: u64, payload: &[u8]) {
    let peers: Vec<Arc<Mutex<TcpStream>>> = {
        let r = room.lock().unwrap();
        r.peers.iter().filter(|p| p.id != from_id).map(|p| p.stream.clone()).collect()
    };
    for peer in peers {
        let _ = send_frame(&peer, 1, payload);
    }
}

struct Frame {
    fin: bool,
    opcode: u8,
    payload: Vec<u8>,
}

fn read_frame(stream: &mut TcpStream) -> Option<Frame> {
    let mut head = [0u8; 2];
    stream.read_exact(&mut head).ok()?;
    let fin = head[0] & 0x80 != 0;
    let opcode = head[0] & 0x0F;
    let masked = head[1] & 0x80 != 0;
    let mut len = (head[1] & 0x7F) as u64;
    if len == 126 {
        let mut b = [0u8; 2];
        stream.read_exact(&mut b).ok()?;
        len = u16::from_be_bytes(b) as u64;
    } else if len == 127 {
        let mut b = [0u8; 8];
        stream.read_exact(&mut b).ok()?;
        len = u64::from_be_bytes(b);
    }
    if len > (MAX_MESSAGE_BYTES as u64) + 1024 {
        return None;
    }
    let mask_key: Option<[u8; 4]> = if masked {
        let mut k = [0u8; 4];
        stream.read_exact(&mut k).ok()?;
        Some(k)
    } else {
        None
    };
    let mut payload = vec![0u8; len as usize];
    stream.read_exact(&mut payload).ok()?;
    if let Some(k) = mask_key {
        for (i, b) in payload.iter_mut().enumerate() {
            *b ^= k[i % 4];
        }
    }
    Some(Frame { fin, opcode, payload })
}

fn respond(stream: &mut TcpStream, code: u16, body: &str, ctype: &str) {
    let reason = match code {
        200 => "OK",
        400 => "Bad Request",
        426 => "Upgrade Required",
        503 => "Service Unavailable",
        _ => "Error",
    };
    let _ = write!(
        stream,
        "HTTP/1.1 {code} {reason}\r\nContent-Type: {ctype}\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{body}",
        body.len()
    );
    let _ = stream.flush();
}

fn handle_http(mut stream: TcpStream, rooms: Rooms) {
    let mut header = Vec::new();
    let mut buf = [0u8; 4096];
    let header_end = loop {
        match stream.read(&mut buf) {
            Ok(0) => return,
            Ok(n) => {
                header.extend_from_slice(&buf[..n]);
                if let Some(p) = header.windows(4).position(|w| w == b"\r\n\r\n") {
                    break p + 4;
                }
                if header.len() > 16 * 1024 {
                    return;
                }
            }
            Err(_) => return,
        }
    };
    let head_text = String::from_utf8_lossy(&header[..header_end]).into_owned();
    let mut lines = head_text.lines();
    let first = lines.next().unwrap_or("");
    let mut parts = first.split_whitespace();
    let _method = parts.next().unwrap_or("");
    let raw_path = parts.next().unwrap_or("/");
    let (path, query) = match raw_path.split_once('?') {
        Some((p, q)) => (p.to_string(), q.to_string()),
        None => (raw_path.to_string(), String::new()),
    };
    let mut headers: HashMap<String, String> = HashMap::new();
    for line in lines {
        if let Some((k, v)) = line.split_once(':') {
            headers.insert(k.trim().to_lowercase(), v.trim().to_string());
        }
    }
    if path != "/collab" {
        respond(
            &mut stream,
            200,
            "Ruschtt Collab Relay\nUse /collab?room=YOURCODE with a WebSocket client.\n",
            "text/plain",
        );
        return;
    }
    let upgrade = headers.get("upgrade").map(|v| v.to_lowercase()).unwrap_or_default();
    if !upgrade.contains("websocket") {
        respond(&mut stream, 426, "WebSocket upgrade required", "text/plain");
        return;
    }
    let room_code = query
        .split('&')
        .filter_map(|kv| kv.split_once('='))
        .find(|(k, _)| *k == "room")
        .map(|(_, v)| percent_decode(v).trim().to_string())
        .unwrap_or_default();
    if room_code.is_empty() {
        respond(&mut stream, 400, "Missing ?room=CODE", "text/plain");
        return;
    }
    let room = {
        let mut map = rooms.lock().unwrap();
        map.entry(room_code.clone())
            .or_insert_with(|| Arc::new(Mutex::new(Room { peers: Vec::new() })))
            .clone()
    };
    let peer_id = NEXT_ID.fetch_add(1, Ordering::SeqCst);
    {
        let mut r = room.lock().unwrap();
        if r.peers.len() >= MAX_PEERS {
            respond(&mut stream, 503, "Room full", "text/plain");
            return;
        }
    }
    let Some(key) = headers.get("sec-websocket-key") else {
        respond(&mut stream, 400, "Missing Sec-WebSocket-Key", "text/plain");
        return;
    };
    let accept = base64_encode(&sha1(format!("{key}258EAFA5-E914-47DA-95CA-C5AB0DC85B11").as_bytes()));
    if write!(
        stream,
        "HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: {accept}\r\n\r\n"
    )
    .is_err()
    {
        return;
    }
    let _ = stream.flush();

    let write_half = match stream.try_clone() {
        Ok(s) => Arc::new(Mutex::new(s)),
        Err(_) => return,
    };
    {
        let mut r = room.lock().unwrap();
        r.peers.push(Peer { id: peer_id, stream: write_half.clone(), tokens: RATE_PER_MINUTE, bucket_at: now_ms() });
    }

    let mut fragments: Vec<u8> = Vec::new();
    loop {
        let Some(frame) = read_frame(&mut stream) else { break };
        match frame.opcode {
            1 | 2 => {
                fragments.extend_from_slice(&frame.payload);
                if !frame.fin {
                    continue;
                }
                let message = std::mem::take(&mut fragments);
                if frame.opcode == 2 {
                    continue; // binary: JS worker drops non-string messages
                }
                if message.len() > MAX_MESSAGE_BYTES {
                    continue;
                }
                if !room.lock().unwrap().allow(peer_id) {
                    continue;
                }
                broadcast(&room, peer_id, &message);
            }
            0 => {
                fragments.extend_from_slice(&frame.payload);
                if frame.fin {
                    if fragments.len() <= MAX_MESSAGE_BYTES && room.lock().unwrap().allow(peer_id) {
                        broadcast(&room, peer_id, &fragments.clone());
                    }
                    fragments.clear();
                }
            }
            9 => {
                let _ = send_frame(&write_half, 10, &frame.payload);
            }
            8 => {
                let _ = send_frame(&write_half, 8, &frame.payload);
                break;
            }
            _ => {}
        }
    }

    {
        let room_clone = rooms.lock().unwrap().get(&room_code).cloned();
        if let Some(r) = room_clone {
            let empty = {
                let mut room_lock = r.lock().unwrap();
                room_lock.peers.retain(|p| p.id != peer_id);
                room_lock.peers.is_empty()
            };
            if empty {
                let mut map = rooms.lock().unwrap();
                if map.get(&room_code).map(|x| Arc::ptr_eq(x, &r)).unwrap_or(false) {
                    map.remove(&room_code);
                }
            }
        }
    }
}

fn percent_decode(s: &str) -> String {
    let b = s.as_bytes();
    let mut out = Vec::new();
    let mut i = 0;
    while i < b.len() {
        if b[i] == b'%' && i + 2 < b.len() {
            if let Ok(v) = u8::from_str_radix(&s[i + 1..i + 3], 16) {
                out.push(v);
                i += 3;
                continue;
            }
        }
        out.push(if b[i] == b'+' { b' ' } else { b[i] });
        i += 1;
    }
    String::from_utf8_lossy(&out).into_owned()
}

fn main() {
    let port: u16 = std::env::var("PORT").ok().and_then(|v| v.parse().ok()).unwrap_or(8787);
    let host = std::env::var("HOST").unwrap_or_else(|_| "0.0.0.0".to_string());
    let listener = TcpListener::bind((host.as_str(), port)).expect("bind collab relay");
    eprintln!("ruschtt-collab-relay listening on {host}:{port} (ws://.../collab?room=CODE)");
    let rooms: Rooms = Arc::new(Mutex::new(HashMap::new()));
    for stream in listener.incoming() {
        match stream {
            Ok(s) => {
                let r = rooms.clone();
                std::thread::spawn(move || handle_http(s, r));
            }
            Err(_) => continue,
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn sha1_known_vector() {
        let digest = sha1(b"abc");
        let hex: String = digest.iter().map(|b| format!("{b:02x}")).collect();
        assert_eq!(hex, "a9993e364706816aba3e25717850c26c9cd0d89d");
        assert_eq!(base64_encode(&sha1(b"abc")), "qZk+NkcGgWq6PiVxeFDCbJzQ2J0=");
    }

    #[test]
    fn websocket_accept_vector() {
        // RFC 6455 example
        let accept = base64_encode(&sha1(b"dGhlIHNhbXBsZSBub25jZQ==258EAFA5-E914-47DA-95CA-C5AB0DC85B11"));
        assert_eq!(accept, "s3pPLMBiTxaQ9kYGzzhZRbK+xOo=");
    }
}
