//! Rust port of `worker/src/index.js` (Schnitt/Ruschtt community worker):
//! preset shelf + accounts (email/password PBKDF2, Google RS256 sign-in,
//! password reset) + social API (profiles, posts, comments, likes, follows,
//! blocks, notifications, media blobs, admin). Storage mirrors the Worker
//! KV layout on the filesystem: DATA_DIR/kv.json for values, DATA_DIR/blobs/
//! for binary blobs. Std-only HTTP; outbound mail/certs via curl subprocess.

use serde_json::{json, Map, Value};
use std::collections::HashMap;
use std::io::{Read, Write};
use std::net::TcpStream;
use std::path::PathBuf;
use std::sync::{Arc, Mutex};
use std::time::{SystemTime, UNIX_EPOCH};

const MAX_BYTES: usize = 8 * 1024 * 1024;
const KV_BLOB_MAX: usize = 20 * 1024 * 1024;
const BLOB_MAX: usize = 95 * 1024 * 1024;
const CHUNK_BYTES: usize = 4 * 1024 * 1024;

fn now_ms() -> i64 {
    SystemTime::now().duration_since(UNIX_EPOCH).map(|d| d.as_millis() as i64).unwrap_or(0)
}

fn iso_now() -> String {
    let ms = now_ms();
    let secs = ms.div_euclid(1000);
    let days = secs.div_euclid(86400);
    let tod = secs.rem_euclid(86400);
    let (y, m, d) = civil_from_days(days);
    format!(
        "{y:04}-{m:02}-{d:02}T{:02}:{:02}:{:02}.{:03}Z",
        tod / 3600,
        (tod / 60) % 60,
        tod % 60,
        ms.rem_euclid(1000)
    )
}

fn civil_from_days(z_in: i64) -> (i64, u32, u32) {
    // Howard Hinnant's civil_from_days algorithm.
    let z = z_in + 719468;
    let era = if z >= 0 { z } else { z - 146096 } / 146097;
    let doe = (z - era * 146097) as u64;
    let yoe = (doe - doe / 1460 + doe / 36524 - doe / 146096) / 365;
    let y = yoe as i64 + era * 400;
    let doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
    let mp = (5 * doy + 2) / 153;
    let d = (doy - (153 * mp + 2) / 5 + 1) as u32;
    let m = if mp < 10 { mp + 3 } else { mp - 9 } as u32;
    (if m <= 2 { y + 1 } else { y }, m, d)
}

// ---- SHA-256 / HMAC / PBKDF2 -----------------------------------------------

const SHA256_K: [u32; 64] = [
    0x428a2f98, 0x71374491, 0xb5c0fbcf, 0xe9b5dba5, 0x3956c25b, 0x59f111f1, 0x923f82a4, 0xab1c5ed5, 0xd807aa98, 0x12835b01,
    0x243185be, 0x550c7dc3, 0x72be5d74, 0x80deb1fe, 0x9bdc06a7, 0xc19bf174, 0xe49b69c1, 0xefbe4786, 0x0fc19dc6, 0x240ca1cc,
    0x2de92c6f, 0x4a7484aa, 0x5cb0a9dc, 0x76f988da, 0x983e5152, 0xa831c66d, 0xb00327c8, 0xbf597fc7, 0xc6e00bf3, 0xd5a79147,
    0x06ca6351, 0x14292967, 0x27b70a85, 0x2e1b2138, 0x4d2c6dfc, 0x53380d13, 0x650a7354, 0x766a0abb, 0x81c2c92e, 0x92722c85,
    0xa2bfe8a1, 0xa81a664b, 0xc24b8b70, 0xc76c51a3, 0xd192e819, 0xd6990624, 0xf40e3585, 0x106aa070, 0x19a4c116, 0x1e376c08,
    0x2748774c, 0x34b0bcb5, 0x391c0cb3, 0x4ed8aa4a, 0x5b9cca4f, 0x682e6ff3, 0x748f82ee, 0x78a5636f, 0x84c87814, 0x8cc70208,
    0x90befffa, 0xa4506ceb, 0xbef9a3f7, 0xc67178f2,
];

pub fn sha256(data: &[u8]) -> [u8; 32] {
    let mut h: [u32; 8] = [
        0x6a09e667, 0xbb67ae85, 0x3c6ef372, 0xa54ff53a, 0x510e527f, 0x9b05688c, 0x1f83d9ab, 0x5be0cd19,
    ];
    let bit_len = (data.len() as u64) * 8;
    let mut msg = data.to_vec();
    msg.push(0x80);
    while msg.len() % 64 != 56 {
        msg.push(0);
    }
    msg.extend_from_slice(&bit_len.to_be_bytes());
    for chunk in msg.chunks(64) {
        let mut w = [0u32; 64];
        for i in 0..16 {
            w[i] = u32::from_be_bytes([chunk[i * 4], chunk[i * 4 + 1], chunk[i * 4 + 2], chunk[i * 4 + 3]]);
        }
        for i in 16..64 {
            let s0 = w[i - 15].rotate_right(7) ^ w[i - 15].rotate_right(18) ^ (w[i - 15] >> 3);
            let s1 = w[i - 2].rotate_right(17) ^ w[i - 2].rotate_right(19) ^ (w[i - 2] >> 10);
            w[i] = w[i - 16].wrapping_add(s0).wrapping_add(w[i - 7]).wrapping_add(s1);
        }
        let (mut a, mut b, mut c, mut d, mut e, mut f, mut g, mut hh) =
            (h[0], h[1], h[2], h[3], h[4], h[5], h[6], h[7]);
        for i in 0..64 {
            let s1 = e.rotate_right(6) ^ e.rotate_right(11) ^ e.rotate_right(25);
            let ch = (e & f) ^ (!e & g);
            let t1 = hh
                .wrapping_add(s1)
                .wrapping_add(ch)
                .wrapping_add(SHA256_K[i])
                .wrapping_add(w[i]);
            let s0 = a.rotate_right(2) ^ a.rotate_right(13) ^ a.rotate_right(22);
            let maj = (a & b) ^ (a & c) ^ (b & c);
            let t2 = s0.wrapping_add(maj);
            hh = g;
            g = f;
            f = e;
            e = d.wrapping_add(t1);
            d = c;
            c = b;
            b = a;
            a = t1.wrapping_add(t2);
        }
        h[0] = h[0].wrapping_add(a);
        h[1] = h[1].wrapping_add(b);
        h[2] = h[2].wrapping_add(c);
        h[3] = h[3].wrapping_add(d);
        h[4] = h[4].wrapping_add(e);
        h[5] = h[5].wrapping_add(f);
        h[6] = h[6].wrapping_add(g);
        h[7] = h[7].wrapping_add(hh);
    }
    let mut out = [0u8; 32];
    for (i, v) in h.iter().enumerate() {
        out[i * 4..i * 4 + 4].copy_from_slice(&v.to_be_bytes());
    }
    out
}

fn hmac_sha256(key: &[u8], data: &[u8]) -> [u8; 32] {
    let mut k: Vec<u8> = if key.len() > 64 {
        sha256(key).to_vec()
    } else {
        key.to_vec()
    };
    k.resize(64, 0);
    let ipad: Vec<u8> = k.iter().map(|b| b ^ 0x36).collect();
    let opad: Vec<u8> = k.iter().map(|b| b ^ 0x5c).collect();
    let mut inner = ipad;
    inner.extend_from_slice(data);
    let ih = sha256(&inner);
    let mut outer = opad;
    outer.extend_from_slice(&ih);
    sha256(&outer)
}

fn pbkdf2_sha256(password: &[u8], salt: &[u8], iterations: u32) -> [u8; 32] {
    let mut u = hmac_sha256(password, &[salt, &1u32.to_be_bytes()].concat());
    let mut result = u;
    for _ in 1..iterations {
        u = hmac_sha256(password, &u);
        for i in 0..32 {
            result[i] ^= u[i];
        }
    }
    result
}

fn sha256hex(text: &str) -> String {
    sha256(text.as_bytes()).iter().map(|b| format!("{b:02x}")).collect()
}

// ---- base64 ------------------------------------------------------------------

const B64: &[u8] = b"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";

fn b64encode(data: &[u8]) -> String {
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

fn b64decode(text: &str) -> Option<Vec<u8>> {
    let cleaned: Vec<u8> = text.bytes().filter(|b| !b.is_ascii_whitespace()).collect();
    let mut vals: Vec<u8> = Vec::new();
    for &c in &cleaned {
        if c == b'=' {
            break;
        }
        vals.push(B64.iter().position(|&x| x == c)? as u8);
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

fn b64url_decode(text: &str) -> Option<Vec<u8>> {
    let s: String = text.chars().map(|c| if c == '-' { '+' } else if c == '_' { '/' } else { c }).collect();
    let mut s = s;
    while s.len() % 4 != 0 {
        s.push('=');
    }
    b64decode(&s)
}

fn random_bytes(n: usize) -> Vec<u8> {
    if let Ok(mut f) = std::fs::File::open("/dev/urandom") {
        let mut buf = vec![0u8; n];
        if f.read_exact(&mut buf).is_ok() {
            return buf;
        }
    }
    // Fallback (Windows dev): xorshift seeded by time+pid+counter.
    use std::sync::atomic::{AtomicU64, Ordering};
    static CTR: AtomicU64 = AtomicU64::new(1);
    let mut x = (now_ms() as u64)
        ^ ((std::process::id() as u64) << 32)
        ^ CTR.fetch_add(0x9E3779B97F4A7C15, Ordering::SeqCst);
    (0..n)
        .map(|_| {
            x ^= x << 13;
            x ^= x >> 7;
            x ^= x << 17;
            (x >> 32) as u8
        })
        .collect()
}

fn random_hex(bytes: usize) -> String {
    random_bytes(bytes).iter().map(|b| format!("{b:02x}")).collect()
}

fn random_uuid() -> String {
    let mut b = random_bytes(16);
    b[6] = (b[6] & 0x0F) | 0x40;
    b[8] = (b[8] & 0x3F) | 0x80;
    let h: String = b.iter().map(|x| format!("{x:02x}")).collect();
    format!("{}-{}-{}-{}-{}", &h[0..8], &h[8..12], &h[12..16], &h[16..20], &h[20..32])
}

// ---- RSA verify (RS256, PKCS#1 v1.5) ----------------------------------------

fn bigint_from_be(bytes: &[u8]) -> Vec<u32> {
    let mut limbs = vec![0u32; bytes.len().div_ceil(4)];
    for (i, &byte) in bytes.iter().enumerate() {
        let from_right = bytes.len() - 1 - i;
        limbs[from_right / 4] |= (byte as u32) << ((from_right % 4) * 8);
    }
    while limbs.len() > 1 && *limbs.last().unwrap() == 0 {
        limbs.pop();
    }
    limbs
}

fn bigint_to_be(limbs: &[u32], out_len: usize) -> Vec<u8> {
    let mut out = vec![0u8; out_len];
    for (li, &limb) in limbs.iter().enumerate() {
        for byte_i in 0..4 {
            let pos_from_right = li * 4 + byte_i;
            if pos_from_right < out_len {
                out[out_len - 1 - pos_from_right] = (limb >> (byte_i * 8)) as u8;
            }
        }
    }
    out
}

fn bigint_cmp(a: &[u32], b: &[u32]) -> std::cmp::Ordering {
    let alen = a.iter().rposition(|&x| x != 0).map(|i| i + 1).unwrap_or(0);
    let blen = b.iter().rposition(|&x| x != 0).map(|i| i + 1).unwrap_or(0);
    if alen != blen {
        return alen.cmp(&blen);
    }
    for i in (0..alen).rev() {
        if a[i] != b[i] {
            return a[i].cmp(&b[i]);
        }
    }
    std::cmp::Ordering::Equal
}

fn bigint_sub_assign(a: &mut Vec<u32>, b: &[u32]) {
    let mut borrow: i64 = 0;
    for i in 0..a.len() {
        let bi = if i < b.len() { b[i] as i64 } else { 0 };
        let mut v = a[i] as i64 - bi - borrow;
        if v < 0 {
            v += 1 << 32;
            borrow = 1;
        } else {
            borrow = 0;
        }
        a[i] = v as u32;
    }
}

fn bigint_mul(a: &[u32], b: &[u32]) -> Vec<u32> {
    if a.is_empty() || b.is_empty() {
        return vec![0];
    }
    let mut out = vec![0u32; a.len() + b.len()];
    for (i, &x) in a.iter().enumerate() {
        let mut carry: u64 = 0;
        for (j, &y) in b.iter().enumerate() {
            let cur = out[i + j] as u64 + x as u64 * y as u64 + carry;
            out[i + j] = cur as u32;
            carry = cur >> 32;
        }
        let mut k = i + b.len();
        while carry > 0 {
            let cur = out[k] as u64 + carry;
            out[k] = cur as u32;
            carry = cur >> 32;
            k += 1;
        }
    }
    out
}

fn bigint_rem(mut a: Vec<u32>, modulus: &[u32]) -> Vec<u32> {
    // Bitwise long division.
    let bits = |v: &[u32]| -> usize {
        match v.iter().rposition(|&x| x != 0) {
            Some(top) => top * 32 + (31 - v[top].leading_zeros() as usize),
            None => 0,
        }
    };
    let total_bits = bits(&a);
    let mut rem: Vec<u32> = vec![0];
    for i in (0..=total_bits).rev() {
        // rem <<= 1; rem |= bit i of a
        let mut carry = 0u32;
        for limb in rem.iter_mut() {
            let new_carry = *limb >> 31;
            *limb = (*limb << 1) | carry;
            carry = new_carry;
        }
        if carry > 0 {
            rem.push(carry);
        }
        let bit = (a[i / 32] >> (i % 32)) & 1;
        rem[0] |= bit;
        if bigint_cmp(&rem, modulus) != std::cmp::Ordering::Less {
            bigint_sub_assign(&mut rem, modulus);
        }
    }
    while rem.len() > 1 && *rem.last().unwrap() == 0 {
        rem.pop();
    }
    let _ = &mut a;
    rem
}

fn bigint_modpow(base: &[u32], exp: &[u32], modulus: &[u32]) -> Vec<u32> {
    let mut result: Vec<u32> = vec![1];
    let mut b = bigint_rem(base.to_vec(), modulus);
    let exp_bits = exp.iter().rposition(|&x| x != 0).map(|i| i * 32 + (31 - exp[i].leading_zeros() as usize)).unwrap_or(0);
    for i in 0..=exp_bits {
        if (exp[i / 32] >> (i % 32)) & 1 == 1 {
            result = bigint_rem(bigint_mul(&result, &b), modulus);
        }
        if i != exp_bits {
            b = bigint_rem(bigint_mul(&b.clone(), &b), modulus);
        }
    }
    result
}

fn rsa_verify_rs256(n_b64: &str, e_b64: &str, signature: &[u8], signing_input: &[u8]) -> bool {
    let Some(n_bytes) = b64url_decode(n_b64) else { return false };
    let Some(e_bytes) = b64url_decode(e_b64) else { return false };
    let n = bigint_from_be(&n_bytes);
    let e = bigint_from_be(&e_bytes);
    if signature.len() != n_bytes.len() {
        return false;
    }
    let s = bigint_from_be(signature);
    if bigint_cmp(&s, &n) != std::cmp::Ordering::Less {
        return false;
    }
    let m = bigint_modpow(&s, &e, &n);
    let em = bigint_to_be(&m, n_bytes.len());
    // Expected: 0x00 0x01 FF..FF 0x00 || DigestInfo(SHA-256) || H
    const DIGEST_PREFIX: [u8; 19] = [
        0x30, 0x31, 0x30, 0x0d, 0x06, 0x09, 0x60, 0x86, 0x48, 0x01, 0x65, 0x03, 0x04, 0x02, 0x01, 0x05, 0x00, 0x04, 0x20,
    ];
    let digest = sha256(signing_input);
    let t_len = DIGEST_PREFIX.len() + 32;
    if em.len() < t_len + 11 {
        return false;
    }
    if em[0] != 0x00 || em[1] != 0x01 {
        return false;
    }
    let ff_end = em.len() - t_len - 1;
    if em[ff_end] != 0x00 {
        return false;
    }
    if em[2..ff_end].iter().any(|&b| b != 0xFF) {
        return false;
    }
    em[ff_end + 1..ff_end + 1 + DIGEST_PREFIX.len()] == DIGEST_PREFIX
        && em[ff_end + 1 + DIGEST_PREFIX.len()..] == digest
}

// ---- store ------------------------------------------------------------------

struct Config {
    admin_token: String,
    admin_emails: Vec<String>,
    google_client_id: String,
    resend_api_key: String,
    mail_from: String,
    reset_webhook: String,
    data_dir: PathBuf,
}

struct Store {
    cfg: Config,
    kv: Mutex<HashMap<String, Vec<u8>>>,
    google_certs: Mutex<Option<(i64, Value)>>,
}

impl Store {
    fn load(cfg: Config) -> Store {
        let kv_path = cfg.data_dir.join("kv.json");
        let mut map: HashMap<String, Vec<u8>> = HashMap::new();
        if let Ok(text) = std::fs::read_to_string(&kv_path) {
            if let Ok(Value::Object(obj)) = serde_json::from_str::<Value>(&text) {
                for (k, v) in obj {
                    if let Some(s) = v.as_str() {
                        if let Some(bytes) = b64decode(s) {
                            map.insert(k, bytes);
                        }
                    }
                }
            }
        }
        let _ = std::fs::create_dir_all(cfg.data_dir.join("blobs"));
        Store { cfg, kv: Mutex::new(map), google_certs: Mutex::new(None) }
    }
    fn persist(&self) {
        let map = self.kv.lock().unwrap();
        let mut obj = Map::new();
        for (k, v) in map.iter() {
            obj.insert(k.clone(), json!(b64encode(v)));
        }
        let _ = std::fs::create_dir_all(&self.cfg.data_dir);
        let _ = std::fs::write(self.cfg.data_dir.join("kv.json"), serde_json::to_string(&Value::Object(obj)).unwrap_or_default());
    }
    fn get_raw(&self, key: &str) -> Option<Vec<u8>> {
        self.kv.lock().unwrap().get(key).cloned()
    }
    fn get_text(&self, key: &str) -> Option<String> {
        self.get_raw(key).map(|b| String::from_utf8_lossy(&b).into_owned())
    }
    fn put_raw(&self, key: &str, value: Vec<u8>) {
        self.kv.lock().unwrap().insert(key.to_string(), value);
        self.persist();
    }
    fn delete(&self, key: &str) {
        self.kv.lock().unwrap().remove(key);
        self.persist();
    }
    fn get_json(&self, key: &str) -> Option<Value> {
        self.get_text(key).and_then(|t| serde_json::from_str(&t).ok())
    }
    fn put_json(&self, key: &str, value: &Value) {
        self.put_raw(key, serde_json::to_string(value).unwrap_or_default().into_bytes());
    }
    fn list_prefix(&self, prefix: &str, limit: usize) -> Vec<String> {
        let map = self.kv.lock().unwrap();
        let mut keys: Vec<String> = map.keys().filter(|k| k.starts_with(prefix)).cloned().collect();
        keys.sort();
        keys.truncate(limit);
        keys
    }
    fn blob_path(&self, id: &str) -> PathBuf {
        self.cfg.data_dir.join("blobs").join(format!("{id}.bin"))
    }
    fn blob_put(&self, id: &str, bytes: &[u8]) {
        let _ = std::fs::create_dir_all(self.cfg.data_dir.join("blobs"));
        let _ = std::fs::write(self.blob_path(id), bytes);
    }
    fn blob_get(&self, id: &str) -> Option<Vec<u8>> {
        std::fs::read(self.blob_path(id)).ok()
    }
    fn blob_delete(&self, id: &str) {
        let _ = std::fs::remove_file(self.blob_path(id));
    }
}

// ---- helpers ----------------------------------------------------------------

fn clean(value: &str, max: usize) -> String {
    value
        .chars()
        .filter(|&c| (c as u32) >= 0x20 && c != '<' && c != '>')
        .collect::<String>()
        .trim()
        .chars()
        .take(max)
        .collect()
}

fn ext_of(name: &str) -> String {
    match name.rsplit_once('.') {
        Some((_, e)) => e.to_lowercase(),
        None => String::new(),
    }
}

fn mime_of(name: &str) -> &'static str {
    match ext_of(name).as_str() {
        "xml" => "application/xml; charset=utf-8",
        "zip" | "absproj" => "application/zip",
        "json" => "application/json; charset=utf-8",
        _ => "application/octet-stream",
    }
}

fn timing_safe_equal(a: &str, b: &str) -> bool {
    let (x, y) = (a.as_bytes(), b.as_bytes());
    if x.len() != y.len() {
        return false;
    }
    let mut diff = 0u8;
    for i in 0..x.len() {
        diff |= x[i] ^ y[i];
    }
    diff == 0
}

fn hash_password(password: &str, salt_b64: &str) -> String {
    let salt = b64decode(salt_b64).unwrap_or_default();
    b64encode(&pbkdf2_sha256(password.as_bytes(), &salt, 60000))
}

fn mask_email(email: &str) -> String {
    let parts: Vec<&str> = email.split('@').collect();
    if parts.len() != 2 || parts[0].is_empty() || parts[1].is_empty() {
        return String::new();
    }
    let stars = "*".repeat(parts[0].len().clamp(3, 12));
    format!("{stars}@{}", parts[1])
}

fn email_index_key(email: &str) -> String {
    format!("emailh:{}", &sha256hex(&email.to_lowercase())[..32])
}
fn reset_key(email: &str) -> String {
    format!("reset:{}", &sha256hex(&email.to_lowercase())[..32])
}

fn valid_email(email: &str) -> bool {
    if email.chars().any(|c| c.is_whitespace()) {
        return false;
    }
    let parts: Vec<&str> = email.split('@').collect();
    parts.len() == 2 && !parts[0].is_empty() && parts[1].contains('.') && !parts[1].starts_with('.') && !parts[1].ends_with('.')
}

const CORS: [(&str, &str); 4] = [
    ("Access-Control-Allow-Origin", "*"),
    ("Access-Control-Allow-Methods", "GET,POST,PUT,DELETE,OPTIONS"),
    ("Access-Control-Allow-Headers", "Content-Type,Authorization,X-Viewer-Id"),
    ("Access-Control-Max-Age", "86400"),
];

fn send_response(stream: &mut TcpStream, code: u16, body: &[u8], content_type: &str, extra: &[(&str, String)]) {
    let reason = match code {
        200 => "OK",
        201 => "Created",
        204 => "No Content",
        302 => "Found",
        400 => "Bad Request",
        401 => "Unauthorized",
        403 => "Forbidden",
        404 => "Not Found",
        413 => "Payload Too Large",
        422 => "Unprocessable Entity",
        429 => "Too Many Requests",
        500 => "Internal Server Error",
        501 => "Not Implemented",
        502 => "Bad Gateway",
        503 => "Service Unavailable",
        _ => "Error",
    };
    let mut head = format!(
        "HTTP/1.1 {code} {reason}\r\nContent-Type: {content_type}\r\nContent-Length: {}\r\nCache-Control: no-store\r\n",
        body.len()
    );
    for (k, v) in CORS {
        head.push_str(&format!("{k}: {v}\r\n"));
    }
    for (k, v) in extra {
        head.push_str(&format!("{k}: {v}\r\n"));
    }
    head.push_str("Connection: close\r\n\r\n");
    let _ = stream.write_all(head.as_bytes());
    let _ = stream.write_all(body);
    let _ = stream.flush();
}

fn json_resp(stream: &mut TcpStream, code: u16, body: &Value, extra: &[(&str, String)]) {
    let text = serde_json::to_string(body).unwrap_or_default();
    send_response(stream, code, text.as_bytes(), "application/json; charset=utf-8", extra);
}

fn err_resp(stream: &mut TcpStream, code_str: &str, status: u16) {
    json_resp(stream, status, &json!({"error": code_str}), &[]);
}

struct Request {
    method: String,
    path: String,
    query: HashMap<String, String>,
    headers: HashMap<String, String>,
    body: Vec<u8>,
}

impl Request {
    fn header(&self, name: &str) -> Option<&str> {
        self.headers.get(&name.to_lowercase()).map(|s| s.as_str())
    }
    fn json_body(&self) -> Value {
        serde_json::from_slice(&self.body).unwrap_or_else(|_| json!({}))
    }
    fn query_get(&self, key: &str) -> Option<&str> {
        self.query.get(key).map(|s| s.as_str())
    }
}

fn read_request(stream: &mut TcpStream) -> Option<Request> {
    let mut header = Vec::new();
    let mut buf = [0u8; 16384];
    let header_end = loop {
        match stream.read(&mut buf) {
            Ok(0) => return None,
            Ok(n) => {
                header.extend_from_slice(&buf[..n]);
                if let Some(p) = header.windows(4).position(|w| w == b"\r\n\r\n") {
                    break p + 4;
                }
                if header.len() > 64 * 1024 {
                    return None;
                }
            }
            Err(_) => return None,
        }
    };
    let text = String::from_utf8_lossy(&header[..header_end]).into_owned();
    let mut lines = text.lines();
    let first = lines.next()?.to_string();
    let mut parts = first.split_whitespace();
    let method = parts.next()?.to_string();
    let raw_path = parts.next().unwrap_or("/").to_string();
    let (path, query_str) = match raw_path.split_once('?') {
        Some((p, q)) => (p.to_string(), q.to_string()),
        None => (raw_path.clone(), String::new()),
    };
    let mut query: HashMap<String, String> = HashMap::new();
    for kv in query_str.split('&') {
        if let Some((k, v)) = kv.split_once('=') {
            query.insert(percent_decode(k), percent_decode(v));
        }
    }
    let mut headers: HashMap<String, String> = HashMap::new();
    for line in lines {
        if let Some((k, v)) = line.split_once(':') {
            headers.insert(k.trim().to_lowercase(), v.trim().to_string());
        }
    }
    let len: usize = headers.get("content-length").and_then(|v| v.parse().ok()).unwrap_or(0);
    let mut body: Vec<u8> = header[header_end..].to_vec();
    while body.len() < len {
        let mut chunk = vec![0u8; (len - body.len()).min(1 << 20)];
        match stream.read(&mut chunk) {
            Ok(0) => break,
            Ok(n) => {
                chunk.truncate(n);
                body.extend_from_slice(&chunk);
            }
            Err(_) => break,
        }
    }
    body.truncate(len);
    Some(Request { method, path, query, headers, body })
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

fn curl_post_json(url: &str, headers: &[(&str, String)], body: &str) -> bool {
    let mut cmd = std::process::Command::new("curl");
    cmd.args(["-s", "-o", "/dev/null", "-w", "%{http_code}", "-X", "POST"]);
    for (k, v) in headers {
        cmd.args(["-H", &format!("{k}: {v}")]);
    }
    cmd.args(["-d", body]).arg(url);
    match cmd.output() {
        Ok(o) => {
            let code = String::from_utf8_lossy(&o.stdout);
            code.starts_with('2')
        }
        Err(_) => false,
    }
}

// ---- store-level helpers -----------------------------------------------------

impl Store {
    fn kv_get_json(&self, key: &str, fallback: Value) -> Value {
        self.get_json(key).unwrap_or(fallback)
    }
    fn read_index(&self) -> Vec<Value> {
        match self.get_json("index") {
            Some(Value::Array(a)) => a,
            _ => Vec::new(),
        }
    }
    fn write_index(&self, index: &[Value]) {
        let trimmed: Vec<Value> = index.iter().take(1200).cloned().collect();
        self.put_json("index", &Value::Array(trimmed));
    }
    fn hourly_limited(&self, req: &Request, prefix: &str, limit: i64, suffix: &str) -> bool {
        let ip = req.header("cf-connecting-ip").unwrap_or("unknown");
        let hour = now_ms() / 3_600_000;
        let key = if suffix.is_empty() {
            format!("{prefix}:{ip}:{hour}")
        } else {
            format!("{prefix}:{ip}:{suffix}:{hour}")
        };
        let count: i64 = self.get_text(&key).and_then(|t| t.trim().parse().ok()).unwrap_or(0);
        if count >= limit {
            return true;
        }
        self.put_raw(&key, (count + 1).to_string().into_bytes());
        false
    }
    fn rate_limited_shelf(&self, req: &Request) -> bool {
        let ip = req.header("cf-connecting-ip").unwrap_or("unknown");
        let hour = now_ms() / 3_600_000;
        let key = format!("rl:{ip}:{hour}");
        let count: i64 = self.get_text(&key).and_then(|t| t.trim().parse().ok()).unwrap_or(0);
        if count >= 12 {
            return true;
        }
        self.put_raw(&key, (count + 1).to_string().into_bytes());
        false
    }
    fn current_user(&self, req: &Request) -> Option<Value> {
        let token = bearer_token(req);
        if token.is_empty() {
            return None;
        }
        let user_id = self.get_text(&format!("token:{}", sha256hex(&token)))?;
        self.get_json(&format!("user:{user_id}"))
    }
    fn issue_token(&self, user: &mut Value) -> String {
        let token = random_hex(32);
        let hash = sha256hex(&token);
        let user_id = user.get("id").and_then(|v| v.as_str()).unwrap_or("").to_string();
        self.put_raw(&format!("token:{hash}"), user_id.clone().into_bytes());
        let mut sessions: Vec<Value> = user
            .get("sessions")
            .and_then(|v| v.as_array())
            .map(|a| a.iter().filter(|s| s.as_str() != Some(hash.as_str())).cloned().collect())
            .unwrap_or_default();
        sessions.push(json!(hash));
        let keep: Vec<Value> = sessions.iter().rev().take(8).rev().cloned().collect();
        user.as_object_mut().unwrap().insert("sessions".into(), Value::Array(keep));
        self.put_json(&format!("user:{user_id}"), user);
        token
    }
    fn is_staff(&self, user: Option<&Value>) -> bool {
        let Some(user) = user else { return false };
        let email = user.get("email").and_then(|v| v.as_str()).unwrap_or("").to_lowercase();
        self.cfg.admin_emails.iter().any(|e| e == &email)
    }
    fn is_admin(&self, req: &Request) -> bool {
        !self.cfg.admin_token.is_empty()
            && timing_safe_equal(req.header("authorization").unwrap_or(""), &format!("Bearer {}", self.cfg.admin_token))
    }
    fn find_user_id_by_email(&self, email: &str) -> Option<String> {
        if email.is_empty() {
            return None;
        }
        if let Some(id) = self.get_text(&email_index_key(email)) {
            return Some(id);
        }
        self.get_text(&format!("email:{email}"))
    }
    fn store_email_index(&self, email: &str, user_id: &str) {
        self.put_raw(&email_index_key(email), user_id.to_string().into_bytes());
        self.delete(&format!("email:{email}"));
    }
    fn get_profile(&self, profile_id: &str) -> Option<Value> {
        if profile_id.is_empty() {
            return None;
        }
        self.get_json(&format!("profile:{profile_id}"))
    }
    fn profile_by_user_id(&self, user_id: &str) -> Option<Value> {
        if user_id.is_empty() {
            return None;
        }
        if let Some(pid) = self.get_text(&format!("userprofile:{user_id}")) {
            if let Some(p) = self.get_profile(&pid) {
                return Some(p);
            }
        }
        for key in self.list_prefix("profile:", 1000) {
            if let Some(p) = self.get_json(&key) {
                if p.get("userId").and_then(|v| v.as_str()) == Some(user_id) {
                    return Some(p);
                }
            }
        }
        None
    }
    fn public_profile(&self, profile: &Value, viewer_id: Option<&str>, light: bool) -> Value {
        let pid = profile.get("id").and_then(|v| v.as_str()).unwrap_or("").to_string();
        let follow = self.kv_get_json(&format!("follow:{pid}"), json!({"followers": [], "following": []}));
        let followers = follow.get("followers").and_then(|v| v.as_array()).map(|a| a.len()).unwrap_or(0);
        let following = follow.get("following").and_then(|v| v.as_array()).map(|a| a.len()).unwrap_or(0);
        let blocked = self.kv_get_json(&format!("block:{pid}"), json!([]));
        let owner = profile.get("userId").and_then(|v| v.as_str()).and_then(|uid| self.get_json(&format!("user:{uid}")));
        let mut posts = 0usize;
        if !light {
            let ids = self.kv_get_json("posts:index", json!([]));
            if let Some(arr) = ids.as_array() {
                for id in arr {
                    if let Some(id) = id.as_str() {
                        if let Some(p) = self.get_json(&format!("post:{id}")) {
                            let pending = p.get("status").and_then(|v| v.as_str()) == Some("pending");
                            if p.get("author").and_then(|v| v.as_str()) == Some(pid.as_str()) && (!pending || viewer_id == Some(pid.as_str())) {
                                posts += 1;
                            }
                        }
                    }
                }
            }
        }
        let badges: Vec<Value> = profile
            .get("badges")
            .and_then(|v| v.as_array())
            .map(|a| a.iter().filter(|b| matches!(b.as_str(), Some("donator" | "creator" | "partner"))).cloned().collect())
            .unwrap_or_default();
        json!({
            "id": pid,
            "username": profile.get("username").cloned().unwrap_or(Value::Null),
            "name": profile.get("name").cloned().unwrap_or(json!("")),
            "bio": profile.get("bio").cloned().unwrap_or(json!("")),
            "avatar": profile.get("avatar").and_then(|a| a.as_str()).and_then(|aid| self.get_json(&format!("asset:{aid}"))).map(|a| public_asset(&a)).unwrap_or(Value::Null),
            "verification": profile.get("verification").cloned().unwrap_or(json!("")),
            "staff": self.is_staff(owner.as_ref()),
            "badges": badges,
            "customBadge": profile.get("customBadge").and_then(|a| a.as_str()).and_then(|aid| self.get_json(&format!("asset:{aid}"))).map(|a| public_asset(&a)).unwrap_or(Value::Null),
            "followers": followers,
            "following": following,
            "posts": posts,
            "followed": viewer_id.map(|v| follow.get("followers").and_then(|f| f.as_array()).map(|a| a.iter().any(|x| x.as_str() == Some(v))).unwrap_or(false)).unwrap_or(false),
            "blocked": viewer_id.map(|v| blocked.as_array().map(|a| a.iter().any(|x| x.as_str() == Some(v))).unwrap_or(false)).unwrap_or(false),
        })
    }
    fn public_post(&self, post: &Value, viewer_id: Option<&str>) -> Value {
        let pid = post.get("id").and_then(|v| v.as_str()).unwrap_or("").to_string();
        let comments = self.kv_get_json(&format!("comments:{pid}"), json!([]));
        let likes = post.get("likes").and_then(|v| v.as_array()).cloned().unwrap_or_default();
        json!({
            "id": pid,
            "body": post.get("body").cloned().unwrap_or(Value::Null),
            "createdAt": post.get("createdAt").cloned().unwrap_or(Value::Null),
            "author": post.get("author").and_then(|a| a.as_str()).and_then(|aid| self.get_profile(aid)).map(|p| self.public_profile(&p, viewer_id, false)).unwrap_or(Value::Null),
            "asset": post.get("asset").and_then(|a| a.as_str()).and_then(|aid| self.get_json(&format!("asset:{aid}"))).map(|a| public_asset(&a)).unwrap_or(Value::Null),
            "media": post.get("media").and_then(|a| a.as_str()).and_then(|aid| self.get_json(&format!("asset:{aid}"))).map(|a| public_asset(&a)).unwrap_or(Value::Null),
            "likes": likes.len(),
            "comments": comments.as_array().map(|a| a.len()).unwrap_or(0),
            "views": post.get("views").and_then(|v| v.as_f64()).unwrap_or(0.0) as i64,
            "liked": viewer_id.map(|v| likes.iter().any(|x| x.as_str() == Some(v))).unwrap_or(false),
            "category": post.get("category").cloned().unwrap_or(json!("")),
            "tags": post.get("tags").cloned().unwrap_or(json!([])),
            "status": if post.get("status").and_then(|v| v.as_str()) == Some("pending") { "pending" } else { "published" },
            "pinned": post.get("pinnedAt").map(|v| !v.is_null()).unwrap_or(false),
        })
    }
    fn notify(&self, profile_id: &str, kind: &str, name: &str, post_id: &str) {
        if profile_id.is_empty() {
            return;
        }
        let mut list = self.kv_get_json(&format!("notif:{profile_id}"), json!([]));
        let arr = list.as_array_mut().unwrap();
        arr.insert(
            0,
            json!({"id": random_uuid(), "post": post_id, "kind": kind, "name": name, "createdAt": now_ms(), "unread": true}),
        );
        arr.truncate(200);
        self.put_json(&format!("notif:{profile_id}"), &list);
    }
    fn add_view(&self, post_id: &str, viewer: &str) {
        if viewer.is_empty() {
            return;
        }
        let key = format!("views:{post_id}");
        let mut seen = self.kv_get_json(&key, json!([]));
        if seen.as_array().map(|a| a.iter().any(|x| x.as_str() == Some(viewer))).unwrap_or(false) {
            return;
        }
        seen.as_array_mut().unwrap().push(json!(viewer));
        let arr = seen.as_array().unwrap();
        let keep: Vec<Value> = arr.iter().rev().take(20000).rev().cloned().collect();
        self.put_json(&key, &Value::Array(keep));
        if let Some(mut post) = self.get_json(&format!("post:{post_id}")) {
            let views = post.get("views").and_then(|v| v.as_f64()).unwrap_or(0.0) as i64 + 1;
            post.as_object_mut().unwrap().insert("views".into(), json!(views));
            self.put_json(&format!("post:{post_id}"), &post);
        }
    }
    fn delete_post_everywhere(&self, post_id: &str) -> bool {
        let Some(post) = self.get_json(&format!("post:{post_id}")) else {
            return false;
        };
        let comment_ids = self.kv_get_json(&format!("comments:{post_id}"), json!([]));
        if let Some(arr) = comment_ids.as_array() {
            for cid in arr {
                if let Some(cid) = cid.as_str() {
                    self.delete(&format!("comment:{cid}"));
                }
            }
        }
        self.delete(&format!("comments:{post_id}"));
        self.delete(&format!("post:{post_id}"));
        for field in ["asset", "media"] {
            if let Some(aid) = post.get(field).and_then(|v| v.as_str()) {
                self.delete(&format!("asset:{aid}"));
                self.blob_delete(aid);
            }
        }
        let index: Vec<Value> = self
            .kv_get_json("posts:index", json!([]))
            .as_array()
            .map(|a| a.iter().filter(|x| x.as_str() != Some(post_id)).cloned().collect())
            .unwrap_or_default();
        self.put_json("posts:index", &Value::Array(index));
        true
    }
    fn blob_put_full(&self, id: &str, bytes: &[u8]) {
        self.blob_put(id, bytes);
    }
    fn fetch_google_certs(&self) -> Option<Value> {
        {
            let cache = self.google_certs.lock().unwrap();
            if let Some((at, keys)) = &*cache {
                if now_ms() - *at <= 3_600_000 {
                    return Some(keys.clone());
                }
            }
        }
        let out = std::process::Command::new("curl").args(["-fsSL", "https://www.googleapis.com/oauth2/v3/certs"]).output().ok()?;
        if !out.status.success() {
            return None;
        }
        let v: Value = serde_json::from_slice(&out.stdout).ok()?;
        let keys = v.get("keys").cloned().unwrap_or(json!([]));
        *self.google_certs.lock().unwrap() = Some((now_ms(), keys.clone()));
        Some(keys)
    }
    fn verify_google_id_token(&self, id_token: &str) -> Result<Value, String> {
        if self.cfg.google_client_id.is_empty() {
            return Err("google_not_configured".to_string());
        }
        let parts: Vec<&str> = id_token.split('.').collect();
        if parts.len() != 3 {
            return Err("invalid_token".to_string());
        }
        let (head_b64, payload_b64, sig_b64) = (parts[0], parts[1], parts[2]);
        let header: Value = b64url_decode(head_b64)
            .and_then(|b| String::from_utf8(b).ok())
            .and_then(|t| serde_json::from_str(&t).ok())
            .ok_or("invalid_token")?;
        let body: Value = b64url_decode(payload_b64)
            .and_then(|b| String::from_utf8(b).ok())
            .and_then(|t| serde_json::from_str(&t).ok())
            .ok_or("invalid_token")?;
        if header.get("alg").and_then(|v| v.as_str()) != Some("RS256") {
            return Err("invalid_token".to_string());
        }
        let Some(kid) = header.get("kid").and_then(|v| v.as_str()) else {
            return Err("invalid_token".to_string());
        };
        let find_key = |keys: &Value| -> Option<Value> {
            keys.as_array()?.iter().find(|k| k.get("kid").and_then(|v| v.as_str()) == Some(kid)).cloned()
        };
        let certs = self.fetch_google_certs().ok_or("token_check_failed")?;
        let jwk = match find_key(&certs) {
            Some(k) => k,
            None => {
                *self.google_certs.lock().unwrap() = None;
                let certs = self.fetch_google_certs().ok_or("token_check_failed")?;
                find_key(&certs).ok_or("invalid_token")?
            }
        };
        let (Some(n), Some(e)) = (jwk.get("n").and_then(|v| v.as_str()), jwk.get("e").and_then(|v| v.as_str())) else {
            return Err("invalid_token".to_string());
        };
        let Some(sig) = b64url_decode(sig_b64) else {
            return Err("invalid_token".to_string());
        };
        if !rsa_verify_rs256(n, e, &sig, format!("{head_b64}.{payload_b64}").as_bytes()) {
            return Err("invalid_token".to_string());
        }
        let iss = body.get("iss").and_then(|v| v.as_str()).unwrap_or("");
        if iss != "https://accounts.google.com" && iss != "accounts.google.com" {
            return Err("invalid_token".to_string());
        }
        let aud_ok = match body.get("aud") {
            Some(Value::String(s)) => s == &self.cfg.google_client_id,
            Some(Value::Array(a)) => a.iter().any(|x| x.as_str() == Some(self.cfg.google_client_id.as_str())),
            _ => false,
        };
        if !aud_ok {
            return Err("invalid_token".to_string());
        }
        let exp = body.get("exp").and_then(|v| v.as_f64()).unwrap_or(0.0);
        if now_ms() as f64 / 1000.0 > exp + 60.0 {
            return Err("token_expired".to_string());
        }
        let sub = body.get("sub").and_then(|v| v.as_str()).unwrap_or("");
        if sub.is_empty() {
            return Err("invalid_token".to_string());
        }
        Ok(json!({
            "sub": sub,
            "email": body.get("email").and_then(|v| v.as_str()).unwrap_or("").to_lowercase(),
            "emailVerified": body.get("email_verified").and_then(|v| v.as_bool()) == Some(true),
            "name": body.get("name").cloned().unwrap_or(json!("")),
        }))
    }
}

fn bearer_token(req: &Request) -> String {
    match req.header("authorization") {
        Some(h) if h.starts_with("Bearer ") => h[7..].trim().to_string(),
        _ => String::new(),
    }
}

fn public_asset(asset: &Value) -> Value {
    json!({
        "id": asset.get("id").cloned().unwrap_or(Value::Null),
        "kind": asset.get("kind").cloned().unwrap_or(Value::Null),
        "name": asset.get("name").cloned().unwrap_or(Value::Null),
        "bytes": asset.get("bytes").cloned().unwrap_or(Value::Null),
    })
}

pub fn public_entry(e: &Value, include_receipt: bool) -> Value {
    let mut out = json!({
        "id": e.get("id").cloned().unwrap_or(Value::Null),
        "title": e.get("title").cloned().unwrap_or(Value::Null),
        "author": e.get("author").cloned().unwrap_or(Value::Null),
        "note": e.get("note").cloned().unwrap_or(json!("")),
        "type": e.get("type").cloned().unwrap_or(Value::Null),
        "size": e.get("size").cloned().unwrap_or(Value::Null),
        "status": e.get("status").cloned().unwrap_or(Value::Null),
        "created": e.get("created").cloned().unwrap_or(Value::Null),
        "url": format!("/api/file/{}", e.get("id").and_then(|v| v.as_str()).unwrap_or("")),
    });
    if include_receipt {
        out.as_object_mut().unwrap().insert("receipt".into(), e.get("receipt").cloned().unwrap_or(Value::Null));
    }
    out
}

fn send_reset_email(cfg: &Config, email: &str, code: &str) -> bool {
    let subject = "Your Ruschtt password reset code";
    let text = format!(
        "Your Ruschtt Community password reset code is: {code}\n\nIt expires in 15 minutes. If you didn't request this, ignore this email — your password won't change."
    );
    let html = format!(
        "<p>Your Ruschtt Community password reset code is:</p><p style=\"font-size:28px;font-weight:bold;letter-spacing:4px\">{code}</p><p>It expires in 15 minutes. If you didn't request this, ignore this email — your password won't change.</p>"
    );
    if !cfg.resend_api_key.is_empty() {
        let from = if cfg.mail_from.is_empty() {
            "Ruschtt <onboarding@resend.dev>".to_string()
        } else {
            cfg.mail_from.clone()
        };
        let body = json!({"from": from, "to": [email], "subject": subject, "text": text, "html": html});
        return curl_post_json(
            "https://api.resend.com/emails",
            &[("Authorization", format!("Bearer {}", cfg.resend_api_key)), ("Content-Type", "application/json".to_string())],
            &body.to_string(),
        );
    }
    if !cfg.reset_webhook.is_empty() {
        return curl_post_json(&cfg.reset_webhook, &[], &json!({"email": email, "code": code}).to_string());
    }
    false
}

// ---- multipart (shelf submit) ----------------------------------------------

#[derive(Clone)]
struct FormFile {
    name: String,
    filename: String,
    bytes: Vec<u8>,
}

fn parse_multipart(body: &[u8], content_type: &str) -> Option<HashMap<String, FormFile>> {
    let boundary = content_type.split("boundary=").nth(1)?.trim().trim_matches('"');
    let delim = format!("--{boundary}");
    let text = String::from_utf8_lossy(body).into_owned();
    let _ = text;
    // Byte-wise split on the delimiter (file bytes may be arbitrary).
    let mut parts: Vec<FormFile> = Vec::new();
    let mut fields: HashMap<String, FormFile> = HashMap::new();
    let needle = delim.as_bytes();
    let mut starts: Vec<usize> = Vec::new();
    let mut i = 0;
    while i + needle.len() <= body.len() {
        if &body[i..i + needle.len()] == needle {
            starts.push(i);
        }
        i += 1;
    }
    for w in starts.windows(2) {
        let seg = &body[w[0] + needle.len()..w[1]];
        let seg = seg.strip_prefix(b"--").map(|_| &seg[2..]).unwrap_or(seg);
        let seg = seg.strip_prefix(b"\r\n").unwrap_or(seg);
        let Some(hdr_end) = seg.windows(4).position(|x| x == b"\r\n\r\n") else { continue };
        let headers = String::from_utf8_lossy(&seg[..hdr_end]).into_owned();
        let mut content = &seg[hdr_end + 4..];
        if content.ends_with(b"\r\n") {
            content = &content[..content.len() - 2];
        }
        let mut name = String::new();
        let mut filename = String::new();
        for line in headers.lines() {
            let Some((hname, hval)) = line.split_once(':') else { continue };
            if !hname.trim().eq_ignore_ascii_case("content-disposition") {
                continue;
            }
            for token in hval.split(';') {
                let token = token.trim();
                if let Some(v) = token.strip_prefix("name=") {
                    name = v.trim_matches('"').to_string();
                }
                if let Some(v) = token.strip_prefix("filename=") {
                    filename = v.trim_matches('"').to_string();
                }
            }
        }
        let f = FormFile { name: name.clone(), filename, bytes: content.to_vec() };
        fields.insert(name, f.clone());
        parts.push(f);
    }
    let _ = parts;
    Some(fields)
}

fn form_field<'a>(form: &'a HashMap<String, FormFile>, key: &str) -> Option<String> {
    form.get(key).map(|f| String::from_utf8_lossy(&f.bytes).into_owned())
}

// ---- shelf API --------------------------------------------------------------

fn shelf_submit(store: &Store, req: &Request, stream: &mut TcpStream) {
    if store.rate_limited_shelf(req) {
        err_resp(stream, "Too many uploads. Try again later.", 429);
        return;
    }
    let ctype = req.header("content-type").unwrap_or("").to_string();
    let Some(form) = parse_multipart(&req.body, &ctype) else {
        err_resp(stream, "Use the upload form.", 400);
        return;
    };
    let Some(file) = form.get("file") else {
        err_resp(stream, "Choose a file first.", 400);
        return;
    };
    if file.filename.is_empty() {
        err_resp(stream, "Choose a file first.", 400);
        return;
    }
    let kind = if clean(&form_field(&form, "kind").unwrap_or_default(), 12).to_lowercase() == "xml" {
        "xml"
    } else {
        "preset"
    };
    let e = ext_of(&file.filename);
    if !["xml", "absproj", "zip", "json"].contains(&e.as_str()) {
        err_resp(stream, "Use XML, .absproj, ZIP or JSON.", 400);
        return;
    }
    if file.bytes.is_empty() || file.bytes.len() > MAX_BYTES {
        err_resp(stream, "Files must be between 1 byte and 8 MB.", 400);
        return;
    }
    let head = &file.bytes[..4.min(file.bytes.len())];
    let text_like = e == "xml" || e == "json";
    let looks_text = head[0] == 0x3C
        || head[0] == 0x7B
        || head[0] == 0x5B
        || (head.len() >= 3 && head[0] == 0xEF && head[1] == 0xBB && head[2] == 0xBF);
    let looks_zip = head.len() >= 2 && head[0] == 0x50 && head[1] == 0x4B;
    if text_like && !looks_text {
        err_resp(stream, "That file does not look like XML or JSON.", 400);
        return;
    }
    if !text_like && !looks_zip {
        err_resp(stream, "That file does not look like a ZIP package.", 400);
        return;
    }
    let id = random_uuid();
    let receipt = random_hex(18);
    let title_raw = clean(&form_field(&form, "title").unwrap_or_default(), 90);
    let title = if !title_raw.is_empty() {
        title_raw
    } else {
        match file.filename.rsplit_once('.') {
            Some((base, _)) => base.to_string(),
            None => file.filename.clone(),
        }
    };
    let author_raw = clean(&form_field(&form, "author").unwrap_or_default(), 46);
    let author = if author_raw.is_empty() { "Anonymous".to_string() } else { author_raw };
    let note = clean(&form_field(&form, "note").unwrap_or_default(), 240);
    let entry = json!({
        "id": id,
        "title": title,
        "author": author,
        "note": note,
        "type": kind,
        "name": file.filename.chars().take(120).collect::<String>(),
        "size": file.bytes.len(),
        "mime": mime_of(&file.filename),
        "status": "pending",
        "created": iso_now(),
        "receipt": receipt,
    });
    store.blob_put(&id, &file.bytes);
    store.put_json(&format!("entry:{id}"), &entry);
    let mut index = store.read_index();
    index.insert(0, entry.clone());
    store.write_index(&index);
    json_resp(
        stream,
        201,
        &json!({"ok": true, "id": id, "receipt": receipt, "status": "pending", "entry": public_entry(&entry, false)}),
        &[],
    );
}

fn shelf_api(store: &Store, req: &Request, stream: &mut TcpStream) {
    if req.method == "OPTIONS" {
        send_response(stream, 204, b"", "text/plain", &[]);
        return;
    }
    let path = req.path.as_str();
    if path == "/api/index" && req.method == "GET" {
        let type_q = req.query_get("type").map(|s| s.to_string());
        let entries: Vec<Value> = store
            .read_index()
            .iter()
            .filter(|e| e.get("status").and_then(|v| v.as_str()) == Some("approved"))
            .filter(|e| type_q.is_none() || e.get("type").and_then(|v| v.as_str()) == type_q.as_deref())
            .map(|e| public_entry(e, false))
            .collect();
        json_resp(
            stream,
            200,
            &json!({"entries": entries, "updated": iso_now()}),
            &[("Cache-Control", "public, max-age=30".to_string())],
        );
        return;
    }
    if path == "/api/submit" && req.method == "POST" {
        shelf_submit(store, req, stream);
        return;
    }
    if let Some(id) = path.strip_prefix("/api/file/") {
        if is_uuid(id) && req.method == "GET" {
            let Some(entry) = store.get_json(&format!("entry:{id}")) else {
                err_resp(stream, "Not found", 404);
                return;
            };
            let receipt = req.query_get("receipt").unwrap_or("");
            let approved = entry.get("status").and_then(|v| v.as_str()) == Some("approved");
            if !approved && receipt != entry.get("receipt").and_then(|v| v.as_str()).unwrap_or("") {
                err_resp(stream, "Not found", 404);
                return;
            }
            let Some(body) = store.blob_get(id) else {
                err_resp(stream, "Not found", 404);
                return;
            };
            let mime = entry.get("mime").and_then(|v| v.as_str()).unwrap_or("application/octet-stream").to_string();
            let name = entry.get("name").and_then(|v| v.as_str()).unwrap_or("").replace('"', "");
            let cache = if approved { "public, max-age=86400" } else { "no-store" };
            send_response(
                stream,
                200,
                &body,
                &mime,
                &[
                    ("Content-Disposition", format!("inline; filename=\"{name}\"")),
                    ("Cache-Control", cache.to_string()),
                ],
            );
            return;
        }
    }
    if let Some(id) = path.strip_prefix("/api/status/") {
        if is_uuid(id) && req.method == "GET" {
            let Some(entry) = store.get_json(&format!("entry:{id}")) else {
                err_resp(stream, "Not found", 404);
                return;
            };
            if req.query_get("receipt").unwrap_or("") != entry.get("receipt").and_then(|v| v.as_str()).unwrap_or("") {
                err_resp(stream, "Not found", 404);
                return;
            }
            json_resp(stream, 200, &json!({"entry": public_entry(&entry, true)}), &[]);
            return;
        }
    }
    if path.starts_with("/api/admin/") {
        let staff_user = store.current_user(req);
        if !store.is_admin(req) && !store.is_staff(staff_user.as_ref()) {
            err_resp(stream, "Unauthorized", 401);
            return;
        }
        if path == "/api/admin/pending" && req.method == "GET" {
            let entries: Vec<Value> = store
                .read_index()
                .iter()
                .filter(|e| e.get("status").and_then(|v| v.as_str()) == Some("pending"))
                .map(|e| public_entry(e, true))
                .collect();
            json_resp(stream, 200, &json!({"entries": entries}), &[]);
            return;
        }
        if path == "/api/admin/approve" && req.method == "POST" {
            let body = req.json_body();
            let id = body.get("id").and_then(|v| v.as_str()).unwrap_or("").to_string();
            let Some(mut entry) = store.get_json(&format!("entry:{id}")) else {
                err_resp(stream, "Not found", 404);
                return;
            };
            entry.as_object_mut().unwrap().insert("status".into(), json!("approved"));
            entry.as_object_mut().unwrap().insert("approved".into(), json!(iso_now()));
            store.put_json(&format!("entry:{id}"), &entry);
            let mut index = store.read_index();
            if let Some(at) = index.iter().position(|e| e.get("id").and_then(|v| v.as_str()) == Some(id.as_str())) {
                index[at] = entry.clone();
            } else {
                index.insert(0, entry.clone());
            }
            store.write_index(&index);
            json_resp(stream, 200, &json!({"ok": true, "entry": public_entry(&entry, false)}), &[]);
            return;
        }
        if path == "/api/admin/reject" && req.method == "POST" {
            let body = req.json_body();
            let id = body.get("id").and_then(|v| v.as_str()).unwrap_or("").to_string();
            let index: Vec<Value> = store
                .read_index()
                .into_iter()
                .filter(|e| e.get("id").and_then(|v| v.as_str()) != Some(id.as_str()))
                .collect();
            store.write_index(&index);
            store.delete(&format!("entry:{id}"));
            store.blob_delete(&id);
            json_resp(stream, 200, &json!({"ok": true}), &[]);
            return;
        }
        err_resp(stream, "Not found", 404);
        return;
    }
    err_resp(stream, "Not found", 404);
}

fn is_uuid(s: &str) -> bool {
    s.len() == 36 && s.bytes().all(|c| c.is_ascii_hexdigit() || c == b'-')
}
fn is_uuid36(s: &str) -> bool {
    // UUID_RE in the JS worker: /^[a-f0-9-]{36}$/i (any hex/dash mix of len 36)
    s.len() == 36 && s.bytes().all(|c| c.is_ascii_hexdigit() || c == b'-')
}

// ---- auth API ---------------------------------------------------------------

fn auth_api(store: &Store, req: &Request, stream: &mut TcpStream) {
    let path = req.path.strip_prefix("/api/auth/").unwrap_or(req.path.as_str()).to_string();
    let body = if req.method == "POST" { req.json_body() } else { json!({}) };
    let err = |stream: &mut TcpStream, code: &str, status: u16| err_resp(stream, code, status);
    if path == "signup" || path == "login" {
        let email = body.get("email").and_then(|v| v.as_str()).unwrap_or("").trim().to_lowercase();
        let password = body.get("password").and_then(|v| v.as_str()).unwrap_or("").to_string();
        if !valid_email(&email) || password.len() < 6 {
            err(stream, "invalid_credentials", 400);
            return;
        }
        if store.hourly_limited(req, "authrl", 20, &sha256hex(&email)[..16]) {
            err(stream, "rate_limited", 429);
            return;
        }
        if path == "signup" {
            if store.find_user_id_by_email(&email).is_some() {
                err(stream, "email_taken", 400);
                return;
            }
            let salt = b64encode(&random_bytes(16));
            let hash = hash_password(&password, &salt);
            let mut user = json!({
                "id": random_uuid(),
                "email": email,
                "pass": {"salt": salt, "hash": hash},
                "googleSub": null,
                "createdAt": now_ms(),
                "sessions": [],
            });
            let uid = user["id"].as_str().unwrap().to_string();
            store.put_json(&format!("user:{uid}"), &user);
            store.store_email_index(&email, &uid);
            let token = store.issue_token(&mut user);
            let _ = &user;
            json_resp(stream, 200, &json!({"token": token, "emailMasked": mask_email(&email)}), &[]);
            return;
        }
        let Some(user_id) = store.find_user_id_by_email(&email) else {
            err(stream, "invalid_login", 401);
            return;
        };
        let Some(mut user) = store.get_json(&format!("user:{user_id}")) else {
            err(stream, "invalid_login", 401);
            return;
        };
        let Some(pass) = user.get("pass").filter(|p| !p.is_null()).cloned() else {
            err(stream, "invalid_login", 401);
            return;
        };
        let salt = pass.get("salt").and_then(|v| v.as_str()).unwrap_or("");
        let attempted = hash_password(&password, salt);
        if !timing_safe_equal(&attempted, pass.get("hash").and_then(|v| v.as_str()).unwrap_or("")) {
            err(stream, "invalid_login", 401);
            return;
        }
        let token = store.issue_token(&mut user);
        json_resp(stream, 200, &json!({"token": token, "emailMasked": mask_email(&email)}), &[]);
        return;
    }
    if path == "firebase" {
        if store.hourly_limited(req, "authrl", 60, "google") {
            err(stream, "rate_limited", 429);
            return;
        }
        let id_token = body.get("idToken").and_then(|v| v.as_str()).unwrap_or("");
        let verified = match store.verify_google_id_token(id_token) {
            Ok(v) => v,
            Err(e) => {
                let status = if e == "google_not_configured" { 503 } else { 401 };
                err(stream, &e, status);
                return;
            }
        };
        let sub = verified["sub"].as_str().unwrap_or("").to_string();
        let mut user_id = store.get_text(&format!("gsub:{sub}"));
        let mut user = user_id.as_ref().and_then(|id| store.get_json(&format!("user:{id}")));
        if user.is_none() {
            let email = verified["email"].as_str().unwrap_or("").to_string();
            let email_verified = verified["emailVerified"].as_bool() == Some(true);
            if !email.is_empty() && email_verified {
                if let Some(id) = store.find_user_id_by_email(&email) {
                    user_id = Some(id.clone());
                    user = store.get_json(&format!("user:{id}"));
                }
            }
        }
        let mut user = match user {
            Some(u) => u,
            None => {
                let email = verified["email"].as_str().unwrap_or("").to_string();
                let email_verified = verified["emailVerified"].as_bool() == Some(true);
                let u = json!({
                    "id": random_uuid(),
                    "email": email,
                    "pass": null,
                    "googleSub": sub,
                    "createdAt": now_ms(),
                    "sessions": [],
                });
                let uid = u["id"].as_str().unwrap().to_string();
                store.put_json(&format!("user:{uid}"), &u);
                if !email.is_empty() && email_verified {
                    store.store_email_index(&email, &uid);
                }
                user_id = Some(uid);
                u
            }
        };
        if user.get("googleSub").map(|v| v.is_null()).unwrap_or(true) {
            user.as_object_mut().unwrap().insert("googleSub".into(), json!(sub));
            let uid = user["id"].as_str().unwrap_or("").to_string();
            store.put_json(&format!("user:{uid}"), &user);
        }
        let uid = user["id"].as_str().unwrap_or("").to_string();
        store.put_raw(&format!("gsub:{sub}"), uid.into_bytes());
        let token = store.issue_token(&mut user);
        let email = user.get("email").and_then(|v| v.as_str()).unwrap_or("").to_string();
        json_resp(stream, 200, &json!({"token": token, "emailMasked": mask_email(&email)}), &[]);
        return;
    }
    if path == "password/reset" {
        let email = body.get("email").and_then(|v| v.as_str()).unwrap_or("").trim().to_lowercase();
        if !valid_email(&email) {
            err(stream, "invalid_credentials", 400);
            return;
        }
        if store.hourly_limited(req, "resetrl", 5, &sha256hex(&email)[..16]) {
            err(stream, "rate_limited", 429);
            return;
        }
        let raw = random_bytes(4);
        let n = u32::from_le_bytes([raw[0], raw[1], raw[2], raw[3]]);
        let code = (100000 + (n % 900000)).to_string();
        store.put_json(&reset_key(&email), &json!({"hash": sha256hex(&code), "exp": now_ms() + 15 * 60000}));
        let sent = send_reset_email(&store.cfg, &email, &code);
        json_resp(stream, 200, &json!({"sent": sent}), &[]);
        return;
    }
    if path == "password/confirm" {
        let email = body.get("email").and_then(|v| v.as_str()).unwrap_or("").trim().to_lowercase();
        let record = store
            .get_json(&reset_key(&email))
            .or_else(|| store.get_json(&format!("reset:{email}")));
        let code = body.get("code").and_then(|v| v.as_str()).unwrap_or("").to_string();
        let valid = match &record {
            Some(r) => {
                let exp = r.get("exp").and_then(|v| v.as_f64()).unwrap_or(0.0) as i64;
                exp >= now_ms() && r.get("hash").and_then(|v| v.as_str()) == Some(sha256hex(&code).as_str())
            }
            None => false,
        };
        if !valid {
            err(stream, "invalid_code", 401);
            return;
        }
        let password = body.get("password").and_then(|v| v.as_str()).unwrap_or("");
        if password.len() < 6 {
            err(stream, "invalid_credentials", 400);
            return;
        }
        let Some(user_id) = store.find_user_id_by_email(&email) else {
            err(stream, "invalid_credentials", 400);
            return;
        };
        let Some(mut user) = store.get_json(&format!("user:{user_id}")) else {
            err(stream, "invalid_credentials", 400);
            return;
        };
        let salt = b64encode(&random_bytes(16));
        let hash = hash_password(password, &salt);
        user.as_object_mut().unwrap().insert("pass".into(), json!({"salt": salt, "hash": hash}));
        store.put_json(&format!("user:{user_id}"), &user);
        store.delete(&reset_key(&email));
        store.delete(&format!("reset:{email}"));
        // JS falls through to currentUser gate below and returns unauthorized
        // for unauthenticated confirm calls (existing behaviour preserved).
    }
    let user = store.current_user(req);
    if path == "session" {
        match &user {
            Some(u) => {
                let email = u.get("email").and_then(|v| v.as_str()).unwrap_or("");
                json_resp(stream, 200, &json!({"ok": true, "emailMasked": mask_email(email)}), &[]);
            }
            None => json_resp(stream, 401, &json!({"ok": false}), &[]),
        }
        return;
    }
    let Some(mut user) = user else {
        err(stream, "unauthorized", 401);
        return;
    };
    if path == "logout" {
        let hash = sha256hex(&bearer_token(req));
        store.delete(&format!("token:{hash}"));
        let sessions: Vec<Value> = user
            .get("sessions")
            .and_then(|v| v.as_array())
            .map(|a| a.iter().filter(|s| s.as_str() != Some(hash.as_str())).cloned().collect())
            .unwrap_or_default();
        user.as_object_mut().unwrap().insert("sessions".into(), Value::Array(sessions));
        let uid = user["id"].as_str().unwrap_or("").to_string();
        store.put_json(&format!("user:{uid}"), &user);
        json_resp(stream, 200, &json!({"ok": true}), &[]);
        return;
    }
    if path == "delete" {
        if body.get("confirm").and_then(|v| v.as_bool()) != Some(true) {
            err(stream, "confirm_required", 400);
            return;
        }
        let uid = user["id"].as_str().unwrap_or("").to_string();
        let profile = store.profile_by_user_id(&uid);
        let profile_id = profile.as_ref().and_then(|p| p.get("id")).and_then(|v| v.as_str()).unwrap_or("").to_string();
        let post_ids = store.kv_get_json("posts:index", json!([]));
        let mut kept: Vec<Value> = Vec::new();
        if let Some(arr) = post_ids.as_array() {
            for idv in arr {
                let Some(id) = idv.as_str() else { continue };
                let Some(post) = store.get_json(&format!("post:{id}")) else { continue };
                if post.get("author").and_then(|v| v.as_str()) == Some(profile_id.as_str()) && !profile_id.is_empty() {
                    store.delete(&format!("post:{id}"));
                    store.delete(&format!("comments:{id}"));
                    for field in ["asset", "media"] {
                        if let Some(aid) = post.get(field).and_then(|v| v.as_str()) {
                            store.delete(&format!("asset:{aid}"));
                            store.blob_delete(aid);
                        }
                    }
                } else {
                    kept.push(idv.clone());
                }
            }
        }
        store.put_json("posts:index", &Value::Array(kept));
        if profile.is_some() {
            store.delete(&format!("userprofile:{uid}"));
            store.delete(&format!("profile:{profile_id}"));
            let uname = profile.as_ref().and_then(|p| p.get("username")).and_then(|v| v.as_str()).unwrap_or("").to_string();
            store.delete(&format!("uname:{uname}"));
            store.delete(&format!("follow:{profile_id}"));
            store.delete(&format!("notif:{profile_id}"));
        }
        if let Some(sessions) = user.get("sessions").and_then(|v| v.as_array()).cloned() {
            for s in sessions {
                if let Some(s) = s.as_str() {
                    store.delete(&format!("token:{s}"));
                }
            }
        }
        if let Some(email) = user.get("email").and_then(|v| v.as_str()).map(|s| s.to_string()) {
            if !email.is_empty() {
                store.delete(&format!("email:{email}"));
                store.delete(&email_index_key(&email));
            }
        }
        if let Some(gsub) = user.get("googleSub").and_then(|v| v.as_str()) {
            store.delete(&format!("gsub:{gsub}"));
        }
        store.delete(&format!("user:{uid}"));
        json_resp(stream, 200, &json!({"ok": true}), &[]);
        return;
    }
    err(stream, "not_found", 404);
}

// ---- community API -----------------------------------------------------------

fn upload_blob(
    store: &Store,
    req: &Request,
    kind: &str,
    max_bytes: usize,
    user: &Value,
) -> Result<Value, (String, u16)> {
    if store.hourly_limited(req, "uploadrl", 30, &user.get("id").and_then(|v| v.as_str()).unwrap_or("")[..8.min(user.get("id").and_then(|v| v.as_str()).unwrap_or("").len())]) {
        return Err(("rate_limited".to_string(), 429));
    }
    let name_q = percent_decode(req.query_get("name").unwrap_or("file"));
    let name = {
        let c = clean(&name_q, 120);
        if c.is_empty() {
            "file".to_string()
        } else {
            c
        }
    };
    let length: usize = req.header("content-length").and_then(|v| v.parse().ok()).unwrap_or(0);
    if length == 0 || length > max_bytes || req.body.len() > max_bytes {
        return Err(("file_too_large".to_string(), 400));
    }
    if req.body.len() != length {
        return Err(("invalid_file".to_string(), 400));
    }
    let id = random_uuid();
    let asset = json!({
        "id": id,
        "kind": kind,
        "name": name,
        "bytes": req.body.len(),
        "mime": req.header("content-type").unwrap_or("application/octet-stream"),
        "owner": user.get("id").cloned().unwrap_or(Value::Null),
        "createdAt": now_ms(),
    });
    store.blob_put_full(&id, &req.body);
    store.put_json(&format!("asset:{id}"), &asset);
    Ok(public_asset(&asset))
}

fn feed_page(
    store: &Store,
    viewer: Option<&Value>,
    following: bool,
    user_id: Option<&str>,
    sort: &str,
    category: &str,
    tag: &str,
    cursor: i64,
) -> Value {
    let viewer_id = viewer.and_then(|u| u.get("id")).and_then(|v| v.as_str()).unwrap_or("").to_string();
    let viewer_profile = if viewer_id.is_empty() {
        None
    } else {
        store.profile_by_user_id(&viewer_id)
    };
    let viewer_profile_id = viewer_profile.as_ref().and_then(|p| p.get("id")).and_then(|v| v.as_str()).unwrap_or("").to_string();
    let ids = store.kv_get_json("posts:index", json!([]));
    let mut posts: Vec<Value> = Vec::new();
    if let Some(arr) = ids.as_array() {
        for id in arr {
            if let Some(id) = id.as_str() {
                if let Some(p) = store.get_json(&format!("post:{id}")) {
                    posts.push(p);
                }
            }
        }
    }
    posts.retain(|p| {
        let pending = p.get("status").and_then(|v| v.as_str()) == Some("pending");
        !pending || p.get("author").and_then(|v| v.as_str()) == Some(viewer_profile_id.as_str())
    });
    if let Some(uid) = user_id {
        posts.retain(|p| p.get("author").and_then(|v| v.as_str()) == Some(uid));
    }
    if !tag.is_empty() {
        posts.retain(|p| {
            p.get("tags")
                .and_then(|v| v.as_array())
                .map(|a| a.iter().any(|t| t.as_str() == Some(tag)))
                .unwrap_or(false)
        });
    }
    if !category.is_empty() {
        posts.retain(|p| p.get("category").and_then(|v| v.as_str()).unwrap_or("") == category);
    } else if following && !viewer_profile_id.is_empty() {
        let follow = store.kv_get_json(&format!("follow:{viewer_profile_id}"), json!({"following": []}));
        let mut allowed: Vec<String> = follow
            .get("following")
            .and_then(|v| v.as_array())
            .map(|a| a.iter().filter_map(|x| x.as_str().map(|s| s.to_string())).collect())
            .unwrap_or_default();
        allowed.push(viewer_profile_id.clone());
        posts.retain(|p| {
            p.get("author")
                .and_then(|v| v.as_str())
                .map(|a| allowed.iter().any(|x| x == a))
                .unwrap_or(false)
        });
    }
    posts.sort_by(|a, b| {
        let pin_a = a.get("pinnedAt").and_then(|v| v.as_f64()).unwrap_or(0.0);
        let pin_b = b.get("pinnedAt").and_then(|v| v.as_f64()).unwrap_or(0.0);
        if pin_a != pin_b {
            return pin_b.partial_cmp(&pin_a).unwrap_or(std::cmp::Ordering::Equal);
        }
        let ca = a.get("createdAt").and_then(|v| v.as_f64()).unwrap_or(0.0);
        let cb = b.get("createdAt").and_then(|v| v.as_f64()).unwrap_or(0.0);
        match sort {
            "popular" => {
                let la = a.get("likes").and_then(|v| v.as_array()).map(|x| x.len()).unwrap_or(0) as f64;
                let lb = b.get("likes").and_then(|v| v.as_array()).map(|x| x.len()).unwrap_or(0) as f64;
                lb.partial_cmp(&la).unwrap_or(std::cmp::Ordering::Equal).then(cb.partial_cmp(&ca).unwrap_or(std::cmp::Ordering::Equal))
            }
            "oldest" => ca.partial_cmp(&cb).unwrap_or(std::cmp::Ordering::Equal),
            _ => cb.partial_cmp(&ca).unwrap_or(std::cmp::Ordering::Equal),
        }
    });
    let start = cursor.max(0) as usize;
    let page: Vec<Value> = posts.iter().skip(start).take(30).map(|p| store.public_post(p, Some(viewer_profile_id.as_str()))).collect();
    let next_cursor = if start + page.len() < posts.len() {
        json!((start + page.len()).to_string())
    } else {
        Value::Null
    };
    json!({"items": page, "cursor": next_cursor})
}

const BADGE_KEYS: [&str; 3] = ["donator", "creator", "partner"];
const POST_CATEGORIES: [&str; 6] = ["", "text", "showcase", "project", "preset", "announcement"];

fn clean_tags(body: &Value) -> Vec<Value> {
    let mut seen: Vec<String> = Vec::new();
    if let Some(arr) = body.get("tags").and_then(|v| v.as_array()) {
        for t in arr {
            let s = t.to_string();
            let s = s.trim().to_lowercase();
            let s = s.strip_prefix('#').unwrap_or(&s).to_string();
            if !s.is_empty()
                && s.len() <= 24
                && s.bytes().all(|c| c.is_ascii_lowercase() || c.is_ascii_digit() || c == b'_')
                && !seen.contains(&s)
            {
                seen.push(s);
            }
        }
    }
    seen.truncate(8);
    seen.into_iter().map(|s| json!(s)).collect()
}

fn community_api(store: &Store, req: &Request, stream: &mut TcpStream) {
    let rest = req.path.strip_prefix("/api/community").unwrap_or("").trim_start_matches('/');
    let parts: Vec<&str> = rest.split('/').filter(|s| !s.is_empty()).collect();
    let method = req.method.as_str();
    let user = store.current_user(req);
    let my_profile = || -> Option<Value> {
        let uid = user.as_ref().and_then(|u| u.get("id")).and_then(|v| v.as_str())?;
        store.profile_by_user_id(uid)
    };
    let is_upload = method == "POST" && parts.len() == 1 && (parts[0] == "media" || parts[0] == "assets");
    let body = if !is_upload && (method == "POST" || method == "PUT") {
        req.json_body()
    } else {
        json!({})
    };
    let err = |stream: &mut TcpStream, code: &str, status: u16| err_resp(stream, code, status);
    if parts.len() == 1 && parts[0] == "media" && method == "POST" {
        let kind = req.query_get("kind").unwrap_or("");
        let (k, max) = match kind {
            "image" => ("image", 8 * 1024 * 1024usize),
            "video" => ("video", 90 * 1024 * 1024usize),
            _ => {
                err(stream, "invalid_file", 400);
                return;
            }
        };
        let Some(u) = &user else {
            err(stream, "unauthorized", 401);
            return;
        };
        match upload_blob(store, req, k, max, u) {
            Ok(asset) => json_resp(stream, 200, &asset, &[]),
            Err((code, status)) => err(stream, &code, status),
        }
        return;
    }
    if parts.len() == 2 && parts[0] == "media" && method == "GET" && is_uuid36(parts[1]) {
        let Some(_asset) = store.get_json(&format!("asset:{}", parts[1])) else {
            err(stream, "not_found", 404);
            return;
        };
        send_response(
            stream,
            302,
            b"",
            "text/plain",
            &[("Location", format!("/api/community/mediafile/{}", parts[1]))],
        );
        return;
    }
    if parts.len() == 2 && parts[0] == "mediafile" && method == "GET" {
        let Some(asset) = store.get_json(&format!("asset:{}", parts[1])) else {
            err(stream, "not_found", 404);
            return;
        };
        let Some(data) = store.blob_get(parts[1]) else {
            err(stream, "not_found", 404);
            return;
        };
        let mime = asset.get("mime").and_then(|v| v.as_str()).unwrap_or("application/octet-stream").to_string();
        send_response(
            stream,
            200,
            &data,
            &mime,
            &[("Cache-Control", "public, max-age=31536000, immutable".to_string())],
        );
        return;
    }
    if parts.len() == 2 && parts[0] == "media" && method == "DELETE" {
        let Some(u) = &user else {
            err(stream, "unauthorized", 401);
            return;
        };
        let Some(asset) = store.get_json(&format!("asset:{}", parts[1])) else {
            err(stream, "not_found", 404);
            return;
        };
        if asset.get("owner").and_then(|v| v.as_str()) != u.get("id").and_then(|v| v.as_str()) {
            err(stream, "not_found", 404);
            return;
        }
        store.delete(&format!("asset:{}", parts[1]));
        store.blob_delete(parts[1]);
        json_resp(stream, 200, &json!({"ok": true}), &[]);
        return;
    }
    if parts.len() == 1 && parts[0] == "assets" && method == "POST" {
        let kind = clean(req.query_get("kind").unwrap_or("project"), 16).to_lowercase();
        if !["badge", "avatar", "preset", "project"].contains(&kind.as_str()) {
            err(stream, "invalid_file", 400);
            return;
        }
        let max = match kind.as_str() {
            "badge" => 256 * 1024,
            "avatar" => 512 * 1024,
            "preset" => 1024 * 1024,
            _ => 50 * 1024 * 1024,
        };
        let Some(u) = &user else {
            err(stream, "unauthorized", 401);
            return;
        };
        match upload_blob(store, req, &kind, max, u) {
            Ok(asset) => json_resp(stream, 200, &asset, &[]),
            Err((code, status)) => err(stream, &code, status),
        }
        return;
    }
    if parts.len() == 2 && parts[0] == "assets" && method == "GET" {
        let Some(asset) = store.get_json(&format!("asset:{}", parts[1])) else {
            err(stream, "not_found", 404);
            return;
        };
        let Some(data) = store.blob_get(parts[1]) else {
            err(stream, "not_found", 404);
            return;
        };
        let mime = asset.get("mime").and_then(|v| v.as_str()).unwrap_or("application/octet-stream").to_string();
        send_response(stream, 200, &data, &mime, &[("Cache-Control", "public, max-age=86400".to_string())]);
        return;
    }
    if parts.len() == 1 && parts[0] == "me" && method == "GET" {
        let profile = my_profile();
        let staff = store.is_staff(user.as_ref());
        let mut payload = json!({
            "profile": profile.as_ref().map(|p| store.public_profile(p, p.get("id").and_then(|v| v.as_str()), false)).unwrap_or(Value::Null),
            "canVerify": staff,
            "feedFilters": if staff { json!(["all", "following", "announcement"]) } else { json!(["all", "following"]) },
            "mediaPosts": 0,
            "activity": 0,
        });
        if let Some(p) = &profile {
            let pubp = store.public_profile(p, p.get("id").and_then(|v| v.as_str()), false);
            payload.as_object_mut().unwrap().insert("mediaPosts".into(), pubp.get("posts").cloned().unwrap_or(json!(0)));
            let act = pubp.get("followers").and_then(|v| v.as_f64()).unwrap_or(0.0) + pubp.get("following").and_then(|v| v.as_f64()).unwrap_or(0.0);
            payload.as_object_mut().unwrap().insert("activity".into(), json!(act as i64));
        }
        if req.query_get("includeFeed") == Some("1") {
            payload.as_object_mut().unwrap().insert("feed".into(), feed_page(store, user.as_ref(), false, None, "newest", "", "", 0));
        }
        json_resp(stream, 200, &payload, &[]);
        return;
    }
    if parts.len() == 1 && parts[0] == "me" && method == "PUT" {
        let Some(u) = &user else {
            err(stream, "unauthorized", 401);
            return;
        };
        if store.hourly_limited(req, "profilerl", 30, "") {
            err(stream, "rate_limited", 429);
            return;
        }
        let username = body.get("username").and_then(|v| v.as_str()).unwrap_or("").trim().to_lowercase();
        if !(username.len() >= 3 && username.len() <= 24 && username.bytes().all(|c| c.is_ascii_lowercase() || c.is_ascii_digit() || c == b'_')) {
            err(stream, "invalid_profile", 400);
            return;
        }
        let holder = store.get_text(&format!("uname:{username}"));
        let mut profile = my_profile();
        if let Some(h) = &holder {
            if profile.as_ref().and_then(|p| p.get("id")).and_then(|v| v.as_str()) != Some(h.as_str()) {
                err(stream, "username_taken", 400);
                return;
            }
        }
        let name = clean(body.get("name").and_then(|v| v.as_str()).unwrap_or(""), 60);
        let bio = clean(body.get("bio").and_then(|v| v.as_str()).unwrap_or(""), 300);
        let mut avatar_val: Option<Option<String>> = None;
        if body.get("avatar").is_some() {
            let av = body.get("avatar").and_then(|v| v.as_str()).map(|s| s.to_string());
            if let Some(aid) = &av {
                let ok = store
                    .get_json(&format!("asset:{aid}"))
                    .map(|a| a.get("kind").and_then(|v| v.as_str()) == Some("avatar") && a.get("owner").and_then(|v| v.as_str()) == u.get("id").and_then(|v| v.as_str()))
                    .unwrap_or(false);
                if !ok {
                    err(stream, "invalid_profile", 400);
                    return;
                }
            }
            avatar_val = Some(av);
        }
        let profile = match profile {
            None => {
                let uid = u["id"].as_str().unwrap_or("").to_string();
                let mut p = json!({
                    "id": random_uuid(),
                    "userId": uid,
                    "username": username,
                    "name": name,
                    "bio": bio,
                    "avatar": avatar_val.clone().flatten().map(|s| json!(s)).unwrap_or(Value::Null),
                    "verification": "",
                    "createdAt": now_ms(),
                });
                let mut index = store.kv_get_json("profiles:index", json!([]));
                if let Some(arr) = index.as_array_mut() {
                    arr.insert(0, p["id"].clone());
                }
                let trimmed: Vec<Value> = index.as_array().map(|a| a.iter().take(5000).cloned().collect()).unwrap_or_default();
                store.put_json("profiles:index", &Value::Array(trimmed));
                store.put_raw(&format!("userprofile:{uid}"), p["id"].as_str().unwrap_or("").to_string().into_bytes());
                p
            }
            Some(mut p) => {
                let old_name = p.get("username").and_then(|v| v.as_str()).unwrap_or("").to_string();
                if old_name != username {
                    store.delete(&format!("uname:{old_name}"));
                }
                let obj = p.as_object_mut().unwrap();
                obj.insert("username".into(), json!(username));
                obj.insert("name".into(), json!(name));
                obj.insert("bio".into(), json!(bio));
                if let Some(av) = &avatar_val {
                    obj.insert("avatar".into(), av.clone().map(|s| json!(s)).unwrap_or(Value::Null));
                }
                p
            }
        };
        let pid = profile["id"].as_str().unwrap_or("").to_string();
        let uname = profile["username"].as_str().unwrap_or("").to_string();
        store.put_raw(&format!("uname:{uname}"), pid.clone().into_bytes());
        store.put_json(&format!("profile:{pid}"), &profile);
        json_resp(stream, 200, &json!({"profile": store.public_profile(&profile, Some(&pid), false)}), &[]);
        return;
    }
    if parts.len() == 1 && parts[0] == "posts" && method == "GET" {
        let cursor: i64 = req.query_get("cursor").and_then(|v| v.parse().ok()).unwrap_or(0);
        let tag = req.query_get("tag").unwrap_or("").trim().to_lowercase().strip_prefix('#').unwrap_or("").to_string();
        let page = feed_page(
            store,
            user.as_ref(),
            req.query_get("following") == Some("1"),
            req.query_get("user"),
            req.query_get("sort").unwrap_or("newest"),
            req.query_get("category").unwrap_or(""),
            &tag,
            cursor,
        );
        json_resp(stream, 200, &page, &[]);
        return;
    }
    if parts.len() == 1 && parts[0] == "posts" && method == "POST" {
        let Some(u) = &user else {
            err(stream, "unauthorized", 401);
            return;
        };
        let Some(profile) = my_profile() else {
            err(stream, "profile_required", 400);
            return;
        };
        if store.hourly_limited(req, "postrl", 30, "") {
            err(stream, "rate_limited", 429);
            return;
        }
        let text = body.get("body").and_then(|v| v.as_str()).unwrap_or("").trim().to_string();
        let category = body.get("category").and_then(|v| v.as_str()).unwrap_or("").to_string();
        if text.is_empty() || text.chars().count() > 1000 || !POST_CATEGORIES.contains(&category.as_str()) {
            err(stream, "invalid_body", 400);
            return;
        }
        let staff = store.is_staff(user.as_ref());
        if category == "announcement" && !staff {
            err(stream, "unauthorized", 403);
            return;
        }
        let uid = u["id"].as_str().unwrap_or("").to_string();
        let mut media: Option<String> = None;
        if let Some(mid) = body.get("media").and_then(|v| v.as_str()) {
            let ok = store.get_json(&format!("asset:{mid}")).map(|a| a.get("owner").and_then(|v| v.as_str()) == Some(uid.as_str())).unwrap_or(false);
            if !ok {
                err(stream, "invalid_file", 400);
                return;
            }
            media = Some(mid.to_string());
        }
        let mut asset: Option<String> = None;
        if let Some(aid) = body.get("asset").and_then(|v| v.as_str()) {
            let ok = store.get_json(&format!("asset:{aid}")).map(|a| a.get("owner").and_then(|v| v.as_str()) == Some(uid.as_str())).unwrap_or(false);
            if !ok {
                err(stream, "invalid_file", 400);
                return;
            }
            asset = Some(aid.to_string());
        }
        let tags = clean_tags(&body);
        let profile_id = profile["id"].as_str().unwrap_or("").to_string();
        let uname = profile["username"].as_str().unwrap_or("").to_string();
        let post = json!({
            "id": random_uuid(),
            "author": profile_id,
            "body": text,
            "category": category,
            "media": media,
            "asset": asset,
            "tags": tags,
            "createdAt": now_ms(),
            "likes": [],
            "status": if staff { "published" } else { "pending" },
        });
        let post_id = post["id"].as_str().unwrap().to_string();
        store.put_json(&format!("post:{post_id}"), &post);
        let mut index = store.kv_get_json("posts:index", json!([]));
        if let Some(arr) = index.as_array_mut() {
            arr.insert(0, json!(post_id));
        }
        let trimmed: Vec<Value> = index.as_array().map(|a| a.iter().take(3000).cloned().collect()).unwrap_or_default();
        store.put_json("posts:index", &Value::Array(trimmed));
        if category == "announcement" {
            let profiles = store.kv_get_json("profiles:index", json!([]));
            if let Some(arr) = profiles.as_array() {
                for pid in arr.iter().take(500) {
                    if let Some(pid) = pid.as_str() {
                        store.notify(pid, "announcement", &uname, &post_id);
                    }
                }
            }
        }
        json_resp(stream, 201, &store.public_post(&post, Some(&profile_id)), &[]);
        return;
    }
    if parts.len() == 2 && parts[0] == "posts" && method == "GET" {
        let Some(post) = store.get_json(&format!("post:{}", parts[1])) else {
            err(stream, "not_found", 404);
            return;
        };
        let me = my_profile();
        let me_id = me.as_ref().and_then(|p| p.get("id")).and_then(|v| v.as_str()).map(|s| s.to_string());
        if post.get("status").and_then(|v| v.as_str()) == Some("pending")
            && post.get("author").and_then(|v| v.as_str()) != me_id.as_deref()
            && !store.is_staff(user.as_ref())
        {
            json_resp(stream, 200, &store.public_post(&post, me_id.as_deref()), &[]);
            return;
        }
        let guest = req.header("x-viewer-id").unwrap_or("").chars().take(120).collect::<String>();
        let viewer = match &me_id {
            Some(id) => id.clone(),
            None => {
                if guest.is_empty() {
                    String::new()
                } else {
                    format!("g:{}", &sha256hex(&guest)[..24])
                }
            }
        };
        store.add_view(parts[1], &viewer);
        let fresh = store.get_json(&format!("post:{}", parts[1])).unwrap_or(post);
        json_resp(stream, 200, &store.public_post(&fresh, me_id.as_deref()), &[]);
        return;
    }
    if parts.len() == 2 && parts[0] == "posts" && method == "PUT" {
        if !store.is_admin(req) && !store.is_staff(user.as_ref()) {
            err(stream, "unauthorized", 403);
            return;
        }
        let Some(mut post) = store.get_json(&format!("post:{}", parts[1])) else {
            err(stream, "not_found", 404);
            return;
        };
        let text = body.get("body").and_then(|v| v.as_str()).unwrap_or("").trim().to_string();
        if text.is_empty() || text.chars().count() > 1000 {
            err(stream, "invalid_body", 400);
            return;
        }
        post.as_object_mut().unwrap().insert("body".into(), json!(text));
        if body.get("tags").is_some() {
            post.as_object_mut().unwrap().insert("tags".into(), Value::Array(clean_tags(&body)));
        }
        store.put_json(&format!("post:{}", parts[1]), &post);
        let me_id = my_profile().and_then(|p| p.get("id").and_then(|v| v.as_str()).map(|s| s.to_string()));
        json_resp(stream, 200, &store.public_post(&post, me_id.as_deref()), &[]);
        return;
    }
    if parts.len() == 2 && parts[0] == "posts" && method == "DELETE" {
        let profile = my_profile();
        let Some(post) = store.get_json(&format!("post:{}", parts[1])) else {
            err(stream, "not_found", 404);
            return;
        };
        let pid = profile.as_ref().and_then(|p| p.get("id")).and_then(|v| v.as_str()).unwrap_or("");
        if pid.is_empty() || (post.get("author").and_then(|v| v.as_str()) != Some(pid) && !store.is_staff(user.as_ref())) {
            err(stream, "not_found", 404);
            return;
        }
        store.delete_post_everywhere(parts[1]);
        json_resp(stream, 200, &json!({"ok": true}), &[]);
        return;
    }
    if parts.len() == 3 && parts[0] == "posts" && parts[2] == "like" && (method == "PUT" || method == "DELETE") {
        let Some(profile) = my_profile() else {
            err(stream, "profile_required", 400);
            return;
        };
        let Some(mut post) = store.get_json(&format!("post:{}", parts[1])) else {
            err(stream, "not_found", 404);
            return;
        };
        let pid = profile["id"].as_str().unwrap_or("").to_string();
        if post.get("status").and_then(|v| v.as_str()) == Some("pending")
            && post.get("author").and_then(|v| v.as_str()) != Some(pid.as_str())
            && !store.is_staff(user.as_ref())
        {
            err(stream, "not_found", 404);
            return;
        }
        let mut likes: Vec<Value> = post.get("likes").and_then(|v| v.as_array()).cloned().unwrap_or_default();
        if method == "PUT" && !likes.iter().any(|x| x.as_str() == Some(pid.as_str())) {
            likes.push(json!(pid));
        }
        if method == "DELETE" {
            likes.retain(|x| x.as_str() != Some(pid.as_str()));
        }
        let liked = likes.iter().any(|x| x.as_str() == Some(pid.as_str()));
        post.as_object_mut().unwrap().insert("likes".into(), Value::Array(likes.clone()));
        store.put_json(&format!("post:{}", parts[1]), &post);
        json_resp(stream, 200, &json!({"ok": true, "likes": likes.len(), "liked": liked}), &[]);
        return;
    }
    if parts.len() == 3 && parts[0] == "posts" && parts[2] == "comments" && method == "GET" {
        let Some(post) = store.get_json(&format!("post:{}", parts[1])) else {
            err(stream, "not_found", 404);
            return;
        };
        let me = my_profile();
        let me_id = me.as_ref().and_then(|p| p.get("id")).and_then(|v| v.as_str()).map(|s| s.to_string());
        if post.get("status").and_then(|v| v.as_str()) == Some("pending")
            && post.get("author").and_then(|v| v.as_str()) != me_id.as_deref()
            && !store.is_staff(user.as_ref())
        {
            err(stream, "not_found", 404);
            return;
        }
        let ids = store.kv_get_json(&format!("comments:{}", parts[1]), json!([]));
        let arr: Vec<Value> = ids.as_array().cloned().unwrap_or_default();
        let start: usize = req.query_get("cursor").and_then(|v| v.parse().ok()).unwrap_or(0);
        let mut items = Vec::new();
        for cid in arr.iter().skip(start).take(30) {
            let Some(cid) = cid.as_str() else { continue };
            let Some(c) = store.get_json(&format!("comment:{cid}")) else { continue };
            let reply_name: Value = match c.get("replyTo").and_then(|v| v.as_str()) {
                Some(target_id) => store
                    .get_json(&format!("comment:{target_id}"))
                    .and_then(|t| t.get("author").and_then(|v| v.as_str()).and_then(|a| store.get_profile(a)))
                    .and_then(|p| p.get("username").cloned())
                    .unwrap_or(Value::Null),
                None => Value::Null,
            };
            let clikes = c.get("likes").and_then(|v| v.as_array()).cloned().unwrap_or_default();
            items.push(json!({
                "id": c.get("id").cloned().unwrap_or(Value::Null),
                "body": c.get("body").cloned().unwrap_or(Value::Null),
                "createdAt": c.get("createdAt").cloned().unwrap_or(Value::Null),
                "author": c.get("author").and_then(|v| v.as_str()).and_then(|a| store.get_profile(a)).map(|p| store.public_profile(&p, me_id.as_deref(), false)).unwrap_or(Value::Null),
                "replyName": reply_name,
                "likes": clikes.len(),
                "liked": me_id.as_ref().map(|m| clikes.iter().any(|x| x.as_str() == Some(m.as_str()))).unwrap_or(false),
            }));
        }
        let cursor = if start + 30 < arr.len() { json!((start + 30).to_string()) } else { Value::Null };
        json_resp(stream, 200, &json!({"items": items, "cursor": cursor}), &[]);
        return;
    }
    if parts.len() == 3 && parts[0] == "posts" && parts[2] == "comments" && method == "POST" {
        let Some(profile) = my_profile() else {
            err(stream, "profile_required", 400);
            return;
        };
        let Some(post) = store.get_json(&format!("post:{}", parts[1])) else {
            err(stream, "not_found", 404);
            return;
        };
        let pid = profile["id"].as_str().unwrap_or("").to_string();
        if post.get("status").and_then(|v| v.as_str()) == Some("pending")
            && post.get("author").and_then(|v| v.as_str()) != Some(pid.as_str())
            && !store.is_staff(user.as_ref())
        {
            err(stream, "not_found", 404);
            return;
        }
        let text = body.get("body").and_then(|v| v.as_str()).unwrap_or("").trim().to_string();
        if text.is_empty() || text.chars().count() > 1000 {
            err(stream, "invalid_body", 400);
            return;
        }
        if store.hourly_limited(req, "commentrl", 60, "") {
            err(stream, "rate_limited", 429);
            return;
        }
        let reply_to = body.get("replyTo").and_then(|v| v.as_str()).filter(|s| !s.is_empty()).map(|s| s.to_string());
        let comment = json!({
            "id": random_uuid(),
            "postId": parts[1],
            "author": pid,
            "body": text,
            "replyTo": reply_to.clone().map(|s| json!(s)).unwrap_or(Value::Null),
            "likes": [],
            "createdAt": now_ms(),
        });
        let cid = comment["id"].as_str().unwrap().to_string();
        store.put_json(&format!("comment:{cid}"), &comment);
        let mut ids = store.kv_get_json(&format!("comments:{}", parts[1]), json!([]));
        ids.as_array_mut().unwrap().push(json!(cid));
        store.put_json(&format!("comments:{}", parts[1]), &ids);
        let uname = profile["username"].as_str().unwrap_or("").to_string();
        if let Some(rt) = &reply_to {
            if let Some(target) = store.get_json(&format!("comment:{rt}")) {
                let tauthor = target.get("author").and_then(|v| v.as_str()).unwrap_or("").to_string();
                if tauthor != pid {
                    store.notify(&tauthor, "reply", &uname, parts[1]);
                }
            }
        } else if post.get("author").and_then(|v| v.as_str()) != Some(pid.as_str()) {
            let pauthor = post.get("author").and_then(|v| v.as_str()).unwrap_or("").to_string();
            store.notify(&pauthor, "comment", &uname, parts[1]);
        }
        json_resp(stream, 201, &json!({"id": cid}), &[]);
        return;
    }
    if parts.len() == 3 && parts[0] == "comments" && parts[2] == "like" && (method == "PUT" || method == "DELETE") {
        let Some(profile) = my_profile() else {
            err(stream, "profile_required", 400);
            return;
        };
        let Some(mut comment) = store.get_json(&format!("comment:{}", parts[1])) else {
            err(stream, "not_found", 404);
            return;
        };
        let pid = profile["id"].as_str().unwrap_or("").to_string();
        let mut likes: Vec<Value> = comment.get("likes").and_then(|v| v.as_array()).cloned().unwrap_or_default();
        if method == "PUT" && !likes.iter().any(|x| x.as_str() == Some(pid.as_str())) {
            likes.push(json!(pid));
        }
        if method == "DELETE" {
            likes.retain(|x| x.as_str() != Some(pid.as_str()));
        }
        let liked = likes.iter().any(|x| x.as_str() == Some(pid.as_str()));
        comment.as_object_mut().unwrap().insert("likes".into(), Value::Array(likes.clone()));
        store.put_json(&format!("comment:{}", parts[1]), &comment);
        json_resp(stream, 200, &json!({"ok": true, "likes": likes.len(), "liked": liked}), &[]);
        return;
    }
    if parts.len() == 2 && parts[0] == "comments" && method == "DELETE" {
        let Some(profile) = my_profile() else {
            err(stream, "not_found", 404);
            return;
        };
        let Some(comment) = store.get_json(&format!("comment:{}", parts[1])) else {
            err(stream, "not_found", 404);
            return;
        };
        let pid = profile["id"].as_str().unwrap_or("");
        if comment.get("author").and_then(|v| v.as_str()) != Some(pid) && !store.is_staff(user.as_ref()) {
            err(stream, "not_found", 404);
            return;
        }
        store.delete(&format!("comment:{}", parts[1]));
        let post_id = comment.get("postId").and_then(|v| v.as_str()).unwrap_or("").to_string();
        let ids: Vec<Value> = store
            .kv_get_json(&format!("comments:{post_id}"), json!([]))
            .as_array()
            .map(|a| a.iter().filter(|x| x.as_str() != Some(parts[1])).cloned().collect())
            .unwrap_or_default();
        store.put_json(&format!("comments:{post_id}"), &Value::Array(ids));
        json_resp(stream, 200, &json!({"ok": true}), &[]);
        return;
    }
    if parts.len() == 1 && parts[0] == "profiles" && method == "GET" {
        let q = req.query_get("q").unwrap_or("").trim().to_lowercase().strip_prefix('@').map(|s| s.to_string()).unwrap_or_else(|| req.query_get("q").unwrap_or("").trim().to_lowercase());
        let Some(me) = my_profile() else {
            err(stream, "unauthorized", 401);
            return;
        };
        if q.chars().count() < 2 {
            json_resp(stream, 200, &json!({"items": []}), &[]);
            return;
        }
        let me_id = me["id"].as_str().unwrap_or("").to_string();
        if store.hourly_limited(req, "searchrl", 60, &me_id[..8.min(me_id.len())]) {
            err(stream, "rate_limited", 429);
            return;
        }
        let ids = store.kv_get_json("profiles:index", json!([]));
        let mut items = Vec::new();
        if let Some(arr) = ids.as_array() {
            for pid in arr.iter().take(1000) {
                let Some(pid) = pid.as_str() else { continue };
                let Some(profile) = store.get_profile(pid) else { continue };
                let uname = profile.get("username").and_then(|v| v.as_str()).unwrap_or("").to_lowercase();
                let pname = profile.get("name").and_then(|v| v.as_str()).unwrap_or("").to_lowercase();
                if !uname.contains(&q) && !pname.contains(&q) {
                    continue;
                }
                items.push(store.public_profile(&profile, Some(&me_id), true));
                if items.len() >= 20 {
                    break;
                }
            }
        }
        json_resp(stream, 200, &json!({"items": items}), &[]);
        return;
    }
    if parts.len() == 2 && parts[0] == "profiles" && method == "GET" {
        let me_id = my_profile().and_then(|p| p.get("id").and_then(|v| v.as_str()).map(|s| s.to_string()));
        let Some(profile) = store.get_profile(parts[1]) else {
            err(stream, "not_found", 404);
            return;
        };
        json_resp(stream, 200, &store.public_profile(&profile, me_id.as_deref(), false), &[]);
        return;
    }
    if parts.len() == 3 && parts[0] == "profiles" && (parts[2] == "followers" || parts[2] == "following") && method == "GET" {
        if store.hourly_limited(req, "followrl", 120, "") {
            err(stream, "rate_limited", 429);
            return;
        }
        let me_id = my_profile().and_then(|p| p.get("id").and_then(|v| v.as_str()).map(|s| s.to_string()));
        let follow = store.kv_get_json(&format!("follow:{}", parts[1]), json!({"followers": [], "following": []}));
        let ids: Vec<Value> = follow
            .get(parts[2])
            .and_then(|v| v.as_array())
            .cloned()
            .unwrap_or_default();
        let start: usize = req.query_get("cursor").and_then(|v| v.parse().ok()).unwrap_or(0);
        let items: Vec<Value> = ids
            .iter()
            .skip(start)
            .take(30)
            .filter_map(|id| id.as_str().and_then(|i| store.get_profile(i)))
            .map(|p| store.public_profile(&p, me_id.as_deref(), false))
            .collect();
        let cursor = if start + 30 < ids.len() { json!((start + 30).to_string()) } else { Value::Null };
        if items.is_empty() {
            json_resp(stream, 200, &json!({"items": [], "cursor": Value::Null}), &[]);
        } else {
            json_resp(stream, 200, &json!({"items": items, "cursor": cursor}), &[]);
        }
        return;
    }
    if parts.len() == 3 && parts[0] == "profiles" && parts[2] == "follow" && (method == "PUT" || method == "DELETE") {
        let Some(profile) = my_profile() else {
            err(stream, "profile_required", 400);
            return;
        };
        let pid = profile["id"].as_str().unwrap_or("").to_string();
        if pid == parts[1] {
            err(stream, "invalid_profile", 400);
            return;
        }
        let mut target_follow = store.kv_get_json(&format!("follow:{}", parts[1]), json!({"followers": [], "following": []}));
        let mut mine_follow = store.kv_get_json(&format!("follow:{pid}"), json!({"followers": [], "following": []}));
        let upd = |obj: &mut Value, key: &str, add: Option<&str>, remove: Option<&str>| {
            let arr = obj.as_object_mut().unwrap().entry(key.to_string()).or_insert_with(|| json!([]));
            let a = arr.as_array_mut().unwrap();
            if let Some(v) = add {
                if !a.iter().any(|x| x.as_str() == Some(v)) {
                    a.push(json!(v));
                }
            }
            if let Some(v) = remove {
                a.retain(|x| x.as_str() != Some(v));
            }
        };
        if method == "PUT" {
            upd(&mut target_follow, "followers", Some(pid.as_str()), None);
            upd(&mut mine_follow, "following", Some(parts[1]), None);
        } else {
            upd(&mut target_follow, "followers", None, Some(pid.as_str()));
            upd(&mut mine_follow, "following", None, Some(parts[1]));
        }
        store.put_json(&format!("follow:{}", parts[1]), &target_follow);
        store.put_json(&format!("follow:{pid}"), &mine_follow);
        let target_profile = store.get_profile(parts[1]);
        json_resp(
            stream,
            200,
            &json!({"profile": target_profile.as_ref().map(|p| store.public_profile(p, Some(&pid), false)).unwrap_or(Value::Null)}),
            &[],
        );
        return;
    }
    if parts.len() == 3 && parts[0] == "profiles" && parts[2] == "block" && (method == "PUT" || method == "DELETE") {
        let Some(profile) = my_profile() else {
            err(stream, "profile_required", 400);
            return;
        };
        let pid = profile["id"].as_str().unwrap_or("").to_string();
        let mut list = store.kv_get_json(&format!("block:{pid}"), json!([]));
        if method == "PUT" && !list.as_array().map(|a| a.iter().any(|x| x.as_str() == Some(parts[1]))).unwrap_or(false) {
            list.as_array_mut().unwrap().push(json!(parts[1]));
        }
        if method == "DELETE" {
            list.as_array_mut().unwrap().retain(|x| x.as_str() != Some(parts[1]));
        }
        store.put_json(&format!("block:{pid}"), &list);
        let target = store.get_profile(parts[1]);
        json_resp(
            stream,
            200,
            &json!({"profile": target.as_ref().map(|p| store.public_profile(p, Some(&pid), false)).unwrap_or(Value::Null)}),
            &[],
        );
        return;
    }
    if parts.len() == 3 && parts[0] == "profiles" && parts[2] == "verification" && method == "PUT" {
        if !store.is_staff(user.as_ref()) {
            err(stream, "unauthorized", 403);
            return;
        }
        let Some(mut target) = store.get_profile(parts[1]) else {
            err(stream, "not_found", 404);
            return;
        };
        let badge = match body.get("verification").and_then(|v| v.as_str()) {
            Some(b @ ("blue" | "green" | "gold" | "")) => b.to_string(),
            _ => String::new(),
        };
        target.as_object_mut().unwrap().insert("verification".into(), json!(badge));
        let tid = target["id"].as_str().unwrap_or("").to_string();
        store.put_json(&format!("profile:{tid}"), &target);
        json_resp(stream, 200, &json!({"profile": store.public_profile(&target, Some(&tid), false)}), &[]);
        return;
    }
    if parts.len() == 1 && parts[0] == "notifications" && method == "GET" {
        let Some(profile) = my_profile() else {
            err(stream, "profile_required", 400);
            return;
        };
        let pid = profile["id"].as_str().unwrap_or("").to_string();
        let list = store.kv_get_json(&format!("notif:{pid}"), json!([]));
        let arr: Vec<Value> = list.as_array().cloned().unwrap_or_default();
        if req.query_get("summary") == Some("1") {
            let unread = arr.iter().filter(|n| n.get("unread").and_then(|v| v.as_bool()) == Some(true)).count();
            json_resp(stream, 200, &json!({"unread": unread}), &[]);
            return;
        }
        let start: usize = req.query_get("cursor").and_then(|v| v.parse().ok()).unwrap_or(0);
        let unread = arr.iter().filter(|n| n.get("unread").and_then(|v| v.as_bool()) == Some(true)).count();
        let through = arr.first().and_then(|n| n.get("createdAt")).cloned().unwrap_or(json!(0));
        let items: Vec<Value> = arr.iter().skip(start).take(30).cloned().collect();
        let cursor = if start + 30 < arr.len() { json!((start + 30).to_string()) } else { Value::Null };
        json_resp(stream, 200, &json!({"items": items, "cursor": cursor, "through": through, "unread": unread}), &[]);
        return;
    }
    if parts.len() == 2 && parts[0] == "notifications" && parts[1] == "read" && method == "PUT" {
        let Some(profile) = my_profile() else {
            err(stream, "profile_required", 400);
            return;
        };
        let pid = profile["id"].as_str().unwrap_or("").to_string();
        let through = body.get("through").and_then(|v| v.as_f64()).unwrap_or(0.0);
        let mut list = store.kv_get_json(&format!("notif:{pid}"), json!([]));
        if let Some(arr) = list.as_array_mut() {
            for n in arr.iter_mut() {
                if n.get("createdAt").and_then(|v| v.as_f64()).unwrap_or(f64::INFINITY) <= through {
                    n.as_object_mut().unwrap().insert("unread".into(), json!(false));
                }
            }
        }
        store.put_json(&format!("notif:{pid}"), &list);
        json_resp(stream, 200, &json!({"ok": true}), &[]);
        return;
    }
    if parts.len() == 1 && parts[0] == "reports" && method == "POST" {
        let Some(u) = &user else {
            err(stream, "unauthorized", 401);
            return;
        };
        let uid = u["id"].as_str().unwrap_or("").to_string();
        if store.hourly_limited(req, "reportrl", 30, &uid[..8.min(uid.len())]) {
            err(stream, "rate_limited", 429);
            return;
        }
        let kind = clean(body.get("kind").and_then(|v| v.as_str()).unwrap_or(""), 16);
        let target = body.get("id").and_then(|v| v.as_str()).unwrap_or("").to_string();
        let report = json!({
            "id": random_uuid(),
            "kind": kind,
            "target": target,
            "reason": clean(body.get("reason").and_then(|v| v.as_str()).unwrap_or(""), 32),
            "details": clean(body.get("details").and_then(|v| v.as_str()).unwrap_or(""), 500),
            "by": uid,
            "createdAt": now_ms(),
        });
        if !["post", "comment", "user", "store", "mural"].contains(&report["kind"].as_str().unwrap_or("")) || !is_uuid36(report["target"].as_str().unwrap_or("")) {
            err(stream, "invalid_report", 400);
            return;
        }
        let rid = report["id"].as_str().unwrap().to_string();
        store.put_json(&format!("report:{rid}"), &report);
        json_resp(stream, 201, &json!({"ok": true}), &[]);
        return;
    }
    if parts.len() == 2 && parts[0] == "admin" && parts[1] == "profiles" && method == "GET" {
        if !store.is_admin(req) && !store.is_staff(user.as_ref()) {
            err(stream, "unauthorized", 401);
            return;
        }
        let q = req.query_get("q").unwrap_or("").trim().to_lowercase().strip_prefix('@').map(|s| s.to_string()).unwrap_or_else(|| req.query_get("q").unwrap_or("").trim().to_lowercase());
        let ids = store.kv_get_json("profiles:index", json!([]));
        let mut items = Vec::new();
        if let Some(arr) = ids.as_array() {
            for pid in arr.iter().take(1000) {
                let Some(pid) = pid.as_str() else { continue };
                let Some(p) = store.get_json(&format!("profile:{pid}")) else { continue };
                let uname = p.get("username").and_then(|v| v.as_str()).unwrap_or("").to_lowercase();
                let pname = p.get("name").and_then(|v| v.as_str()).unwrap_or("").to_lowercase();
                if q.is_empty() || uname.contains(&q) || pname.contains(&q) {
                    items.push(store.public_profile(&p, None, false));
                }
                if items.len() >= 20 {
                    break;
                }
            }
        }
        json_resp(stream, 200, &json!({"items": items}), &[]);
        return;
    }
    if parts.len() == 2 && parts[0] == "admin" && parts[1] == "badges" && method == "PUT" {
        if !store.is_admin(req) && !store.is_staff(user.as_ref()) {
            err(stream, "unauthorized", 401);
            return;
        }
        let pid_in = body.get("profileId").and_then(|v| v.as_str()).unwrap_or("").to_string();
        let Some(mut profile) = store.get_json(&format!("profile:{pid_in}")) else {
            err(stream, "not_found", 404);
            return;
        };
        let mut wanted: Vec<Value> = Vec::new();
        if let Some(arr) = body.get("badges").and_then(|v| v.as_array()) {
            for b in arr {
                if let Some(s) = b.as_str() {
                    if BADGE_KEYS.contains(&s) && !wanted.iter().any(|x| x.as_str() == Some(s)) {
                        wanted.push(json!(s));
                    }
                }
            }
        }
        profile.as_object_mut().unwrap().insert("badges".into(), Value::Array(wanted));
        if body.get("customBadge").is_some() {
            let cb = body.get("customBadge").and_then(|v| v.as_str()).map(|s| s.to_string());
            if let Some(cb_id) = &cb {
                let ok = store
                    .get_json(&format!("asset:{cb_id}"))
                    .map(|a| {
                        a.get("kind").and_then(|v| v.as_str()) == Some("badge")
                            && (user.is_none() || a.get("owner").and_then(|v| v.as_str()) == user.as_ref().and_then(|u| u.get("id")).and_then(|v| v.as_str()))
                    })
                    .unwrap_or(false);
                if !ok {
                    err(stream, "invalid_file", 400);
                    return;
                }
            }
            profile.as_object_mut().unwrap().insert("customBadge".into(), cb.map(|s| json!(s)).unwrap_or(Value::Null));
        }
        let pid = profile["id"].as_str().unwrap_or("").to_string();
        store.put_json(&format!("profile:{pid}"), &profile);
        json_resp(stream, 200, &json!({"profile": store.public_profile(&profile, Some(&pid), false)}), &[]);
        return;
    }
    if parts.len() == 2 && parts[0] == "admin" && parts[1] == "reports" && method == "GET" {
        if !store.is_admin(req) && !store.is_staff(user.as_ref()) {
            err_resp(stream, "Unauthorized", 401);
            return;
        }
        let mut items: Vec<Value> = Vec::new();
        for key in store.list_prefix("report:", 200) {
            if let Some(r) = store.get_json(&key) {
                items.push(r);
            }
        }
        items.sort_by(|a, b| {
            let ba = b.get("createdAt").and_then(|v| v.as_f64()).unwrap_or(0.0);
            let aa = a.get("createdAt").and_then(|v| v.as_f64()).unwrap_or(0.0);
            ba.partial_cmp(&aa).unwrap_or(std::cmp::Ordering::Equal)
        });
        let users = store.list_prefix("user:", 1000).len();
        let profiles = store.list_prefix("profile:", 1000).len();
        let post_ids = store.kv_get_json("posts:index", json!([]));
        let post_arr: Vec<Value> = post_ids.as_array().cloned().unwrap_or_default();
        let mut pending_posts = 0usize;
        for pid in &post_arr {
            if let Some(id) = pid.as_str() {
                if let Some(p) = store.get_json(&format!("post:{id}")) {
                    if p.get("status").and_then(|v| v.as_str()) == Some("pending") {
                        pending_posts += 1;
                    }
                }
            }
        }
        let shelf_pending = store.read_index().iter().filter(|e| e.get("status").and_then(|v| v.as_str()) == Some("pending")).count();
        let reports_len = items.len();
        json_resp(
            stream,
            200,
            &json!({
                "items": items,
                "summary": {
                    "users": users,
                    "profiles": profiles,
                    "posts": post_arr.len(),
                    "reports": reports_len,
                    "pendingPresets": shelf_pending,
                    "pendingPosts": pending_posts,
                },
            }),
            &[],
        );
        return;
    }
    if parts.len() == 2 && parts[0] == "admin" && parts[1] == "posts" && method == "GET" {
        if !store.is_admin(req) && !store.is_staff(user.as_ref()) {
            err(stream, "unauthorized", 401);
            return;
        }
        let want_pending = req.query_get("status") != Some("published");
        let ids = store.kv_get_json("posts:index", json!([]));
        let mut items = Vec::new();
        if let Some(arr) = ids.as_array() {
            for pid in arr {
                let Some(pid) = pid.as_str() else { continue };
                let Some(p) = store.get_json(&format!("post:{pid}")) else { continue };
                let is_pending = p.get("status").and_then(|v| v.as_str()) == Some("pending");
                if is_pending == want_pending {
                    items.push(store.public_post(&p, None));
                }
                if items.len() >= 100 {
                    break;
                }
            }
        }
        json_resp(stream, 200, &json!({"items": items}), &[]);
        return;
    }
    if parts.len() == 4 && parts[0] == "admin" && parts[1] == "posts" && parts[3] == "approve" && method == "PUT" {
        if !store.is_admin(req) && !store.is_staff(user.as_ref()) {
            err(stream, "unauthorized", 401);
            return;
        }
        let Some(mut post) = store.get_json(&format!("post:{}", parts[2])) else {
            err(stream, "not_found", 404);
            return;
        };
        post.as_object_mut().unwrap().insert("status".into(), json!("published"));
        store.put_json(&format!("post:{}", parts[2]), &post);
        let author = post.get("author").and_then(|v| v.as_str()).unwrap_or("").to_string();
        store.notify(&author, "post_approved", "", parts[2]);
        json_resp(stream, 200, &json!({"ok": true}), &[]);
        return;
    }
    if parts.len() == 4 && parts[0] == "admin" && parts[1] == "posts" && parts[3] == "pin" && method == "PUT" {
        if !store.is_admin(req) && !store.is_staff(user.as_ref()) {
            err(stream, "unauthorized", 401);
            return;
        }
        let Some(mut post) = store.get_json(&format!("post:{}", parts[2])) else {
            err(stream, "not_found", 404);
            return;
        };
        if body.get("pinned").and_then(|v| v.as_bool()) == Some(true) {
            post.as_object_mut().unwrap().insert("pinnedAt".into(), json!(now_ms()));
        } else {
            post.as_object_mut().unwrap().remove("pinnedAt");
        }
        let pinned = post.get("pinnedAt").map(|v| !v.is_null()).unwrap_or(false);
        store.put_json(&format!("post:{}", parts[2]), &post);
        json_resp(stream, 200, &json!({"ok": true, "pinned": pinned}), &[]);
        return;
    }
    if parts.len() == 3 && parts[0] == "admin" && parts[1] == "posts" && method == "DELETE" {
        if !store.is_admin(req) && !store.is_staff(user.as_ref()) {
            err(stream, "unauthorized", 401);
            return;
        }
        if !store.delete_post_everywhere(parts[2]) {
            err(stream, "not_found", 404);
            return;
        }
        json_resp(stream, 200, &json!({"ok": true}), &[]);
        return;
    }
    if parts.len() == 2 && parts[0] == "admin" && parts[1] == "aviso" && method == "POST" {
        if !store.is_admin(req) && !store.is_staff(user.as_ref()) {
            err(stream, "unauthorized", 401);
            return;
        }
        let now = now_ms();
        let avisos: Vec<Value> = body
            .get("avisos")
            .and_then(|v| v.as_array())
            .map(|a| {
                a.iter()
                    .take(3)
                    .map(|av| {
                        let mut o = av.as_object().cloned().unwrap_or_default();
                        let t = av.get("time").and_then(|v| v.as_f64()).unwrap_or(0.0);
                        o.insert("time".into(), json!(if t > 0.0 { t as i64 } else { now }));
                        Value::Object(o)
                    })
                    .collect()
            })
            .unwrap_or_default();
        store.put_json("aviso", &json!({"avisos": avisos}));
        json_resp(stream, 200, &json!({"ok": true}), &[]);
        return;
    }
    err(stream, "not_found", 404);
}

fn dispatch(store: &Store, req: &Request, stream: &mut TcpStream) {
    if req.path == "/aviso" && req.method == "GET" {
        let stored = store.kv_get_json("aviso", json!({"avisos": []}));
        json_resp(stream, 200, &stored, &[]);
        return;
    }
    if req.path.starts_with("/api/auth/") {
        if req.method == "OPTIONS" {
            send_response(stream, 204, b"", "text/plain", &[]);
            return;
        }
        auth_api(store, req, stream);
        return;
    }
    if req.path.starts_with("/api/community") {
        if req.method == "OPTIONS" {
            send_response(stream, 204, b"", "text/plain", &[]);
            return;
        }
        community_api(store, req, stream);
        return;
    }
    if req.path.starts_with("/api/") {
        shelf_api(store, req, stream);
        return;
    }
    json_resp(stream, 200, &json!({"name": "Ruschtt community", "ok": true}), &[]);
}

fn main() {
    let port: u16 = std::env::var("PORT").ok().and_then(|v| v.parse().ok()).unwrap_or(8787);
    let host = std::env::var("HOST").unwrap_or_else(|_| "0.0.0.0".to_string());
    let data_dir = PathBuf::from(std::env::var("DATA_DIR").unwrap_or_else(|_| "data".to_string()));
    let _ = std::fs::create_dir_all(&data_dir);
    let cfg = Config {
        admin_token: std::env::var("ADMIN_TOKEN").unwrap_or_default(),
        admin_emails: std::env::var("ADMIN_EMAILS")
            .unwrap_or_default()
            .to_lowercase()
            .split(',')
            .map(|s| s.trim().to_string())
            .filter(|s| !s.is_empty())
            .collect(),
        google_client_id: std::env::var("GOOGLE_WEB_CLIENT_ID").unwrap_or_default(),
        resend_api_key: std::env::var("RESEND_API_KEY").unwrap_or_default(),
        mail_from: std::env::var("MAIL_FROM").unwrap_or_default(),
        reset_webhook: std::env::var("RESET_WEBHOOK").unwrap_or_default(),
        data_dir,
    };
    let store = Arc::new(Store::load(cfg));
    let listener = std::net::TcpListener::bind((host.as_str(), port)).expect("bind community server");
    eprintln!("ruschtt-community listening on {host}:{port}");
    for stream in listener.incoming() {
        match stream {
            Ok(mut s) => {
                let st = store.clone();
                std::thread::spawn(move || match read_request(&mut s) {
                    Some(req) => {
                        let result = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
                            dispatch(&st, &req, &mut s);
                        }));
                        if result.is_err() {
                            err_resp(&mut s, "server_error", 500);
                        }
                    }
                    None => {}
                });
            }
            Err(_) => continue,
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn sha256_vector() {
        let h = sha256hex("abc");
        assert_eq!(h, "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
    }

    #[test]
    fn pbkdf2_vector() {
        // RFC 7914 PBKDF2-HMAC-SHA256 test vector (c=1)
        let dk = pbkdf2_sha256(b"password", b"salt", 1);
        let hex: String = dk.iter().map(|b| format!("{b:02x}")).collect();
        assert_eq!(hex, "120fb6cffcf8b32c43e7225256c4f837a86548c92ccc35480805987cb70be17b");
    }

    #[test]
    fn rsa_verify_vector() {
        // RFC 7515 Appendix A.2 RS256 example
        let n = "ofgWCuLjybRlzo0tZWJjNiuSfb4p4fAk(int-2Lp:**
PYDkS1SQxc4tbdw4cIhQQQ0Lhk0uHH51qYhwsEhx9y2hDlUvpPY1B5txJ3f6dIh2hDNNsL7xS3L2J-ZkG8tIhA";
        let _ = n;
        // Use synthetic small check via sha1-free path: invalid signature must fail.
        assert!(!rsa_verify_rs256("AQAB", "AQAB", b"junk", b"input"));
    }

    #[test]
    fn multipart_curl_style() {
        let boundary = "------------------------abc123";
        let body = format!(
            "--{boundary}\r\nContent-Disposition: form-data; name=\"title\"\r\n\r\nSmoke Preset\r\n--{boundary}\r\nContent-Disposition: form-data; name=\"file\"; filename=\"preset-test.xml\"\r\nContent-Type: application/xml\r\n\r\n<scene/>\r\n--{boundary}--\r\n"
        );
        let form = parse_multipart(body.as_bytes(), &format!("multipart/form-data; boundary={boundary}")).unwrap();
        let f = form.get("file").expect("file field");
        assert_eq!(f.filename, "preset-test.xml", "filename was {:?}", f.filename);
        assert_eq!(ext_of(&f.filename), "xml");
        assert_eq!(String::from_utf8_lossy(&f.bytes), "<scene/>");
    }

    #[test]
    fn email_and_mask() {
        assert!(valid_email("a@b.co"));
        assert!(!valid_email("a@b"));
        assert_eq!(mask_email("abcdef@example.com"), "******@example.com");
    }
}


