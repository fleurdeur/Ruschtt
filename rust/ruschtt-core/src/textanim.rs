//! Faithful Rust port of `shared/cpp/textanim.{h,cpp}`. Behaviour, bugs
//! included, is kept: same byte-wise UTF-8 decoding, same hash mixes, same
//! float operation order. The C++ original stays as fallback/reference.

pub const K_SQUARE: i32 = 0;
pub const K_RAMP_UP: i32 = 1;
pub const K_RAMP_DOWN: i32 = 2;
pub const K_TRIANGLE: i32 = 3;
pub const K_ROUND: i32 = 4;
pub const K_SMOOTH: i32 = 5;

pub const K_FROM_START: i32 = 0;
pub const K_FROM_END: i32 = 1;
pub const K_FROM_CENTRE: i32 = 2;
pub const K_RANDOM: i32 = 3;

pub const K_HMSF: i32 = 0;
pub const K_HMS: i32 = 1;
pub const K_MS: i32 = 2;
pub const K_MS_HUNDREDTHS: i32 = 3;
pub const K_S_HUNDREDTHS: i32 = 4;
pub const K_FRAMES: i32 = 5;
pub const K_MSF: i32 = 6;

#[derive(Clone, Copy, Default, Debug)]
pub struct Wiggle {
    pub x: f32,
    pub y: f32,
    pub angle: f32,
}

#[derive(Default, Debug)]
pub struct Segments {
    pub character: Vec<i32>,
    pub word: Vec<i32>,
    pub characters: i32,
    pub words: i32,
}

fn between(c: u32, a: u32, b: u32) -> bool {
    (a..=b).contains(&c)
}
fn indic(c: u32) -> bool {
    between(c, 0x0900, 0x0DFF)
}
fn virama(c: u32) -> bool {
    indic(c) && (c & 0x7F) == 0x4D
}
fn consonant(c: u32) -> bool {
    indic(c) && (between(c & 0x7F, 0x15, 0x39) || between(c & 0x7F, 0x58, 0x5F))
}
fn extends(c: u32) -> bool {
    if indic(c) {
        let b = c & 0x7F;
        return b <= 0x03
            || b == 0x3C
            || between(b, 0x3E, 0x4F)
            || between(b, 0x51, 0x57)
            || b == 0x62
            || b == 0x63
            || c == 0x093A
            || c == 0x093B;
    }
    between(c, 0x0300, 0x036F)
        || between(c, 0x0483, 0x0489)
        || between(c, 0x0591, 0x05BD)
        || c == 0x05BF
        || c == 0x05C1
        || c == 0x05C2
        || c == 0x05C4
        || c == 0x05C5
        || c == 0x05C7
        || between(c, 0x0610, 0x061A)
        || between(c, 0x064B, 0x065F)
        || c == 0x0670
        || between(c, 0x06D6, 0x06DC)
        || between(c, 0x06DF, 0x06E4)
        || c == 0x06E7
        || c == 0x06E8
        || between(c, 0x06EA, 0x06ED)
        || c == 0x0E31
        || between(c, 0x0E34, 0x0E3A)
        || between(c, 0x0E47, 0x0E4E)
        || c == 0x0EB1
        || between(c, 0x0EB4, 0x0EBC)
        || between(c, 0x0EC8, 0x0ECE)
        || between(c, 0x1160, 0x11FF)
        || between(c, 0x1AB0, 0x1AFF)
        || between(c, 0x1DC0, 0x1DFF)
        || c == 0x200C
        || c == 0x200D
        || between(c, 0x20D0, 0x20FF)
        || between(c, 0x302A, 0x302F)
        || c == 0x3099
        || c == 0x309A
        || between(c, 0xFE00, 0xFE0F)
        || between(c, 0xFE20, 0xFE2F)
        || between(c, 0x1F3FB, 0x1F3FF)
        || between(c, 0xE0020, 0xE007F)
        || between(c, 0xE0100, 0xE01EF)
}
fn regional(c: u32) -> bool {
    between(c, 0x1F1E6, 0x1F1FF)
}
fn digit(c: u8) -> bool {
    c.is_ascii_digit()
}
fn word_char(c: u8) -> bool {
    digit(c) || c.is_ascii_alphabetic() || c >= 0x80
}

fn format(v_in: f64, decimals_in: i32, separator: i32) -> String {
    let decimals = decimals_in.clamp(0, 63) as usize;
    let mut v = v_in;
    if !v.is_finite() {
        v = if v.is_nan() { 0.0 } else { v.signum() * 1e15 };
    }
    let clamped = v.clamp(-1e15, 1e15);
    let mut s = format!("{clamped:.decimals$}");
    if s.starts_with('-') && !s.bytes().any(|b| (b'1'..=b'9').contains(&b)) {
        s.remove(0);
    }
    let negative = s.starts_with('-');
    if negative {
        s.remove(0);
    }
    let point = s.find('.');
    let (whole, frac) = match point {
        Some(p) => (&s[..p], Some(&s[p + 1..])),
        None => (&s[..], None),
    };
    let group: u8 = if separator == 1 {
        b','
    } else if separator == 2 {
        b'.'
    } else {
        b' '
    };
    let mut out = String::new();
    for (i, ch) in whole.bytes().enumerate() {
        if separator > 0 && i > 0 && (whole.len() - i) % 3 == 0 {
            out.push(group as char);
        }
        out.push(ch as char);
    }
    if let Some(f) = frac {
        out.push(if separator == 2 { ',' } else { '.' });
        out.push_str(f);
    }
    if negative {
        format!("-{out}")
    } else {
        out
    }
}

pub fn mix(x_in: u64) -> u64 {
    let mut x = x_in.wrapping_add(0x9e3779b97f4a7c15);
    x = (x ^ (x >> 30)).wrapping_mul(0xbf58476d1ce4e5b9);
    x = (x ^ (x >> 27)).wrapping_mul(0x94d049bb133111eb);
    x ^ (x >> 31)
}

/// Byte-wise UTF-8 decode identical to the C++: invalid sequences yield
/// U+FFFD and advance one byte.
pub fn code_points(s: &[u8]) -> (Vec<u32>, Vec<i32>) {
    // At most one entry per input byte: exact upper bound, no reallocation.
    let mut out = Vec::with_capacity(s.len());
    let mut starts = Vec::with_capacity(s.len());
    let mut i = 0usize;
    while i < s.len() {
        let b = s[i];
        let length = if b < 0x80 {
            1
        } else if (b >> 5) == 6 {
            2
        } else if (b >> 4) == 14 {
            3
        } else if (b >> 3) == 30 {
            4
        } else {
            1
        };
        let mut c: u32 = if length == 1 {
            if b < 0x80 {
                b as u32
            } else {
                0xFFFD
            }
        } else {
            (b & (0x7F >> length)) as u32
        };
        let mut valid = i + length <= s.len();
        if valid {
            for k in 1..length {
                let next = s[i + k];
                valid = (next & 0xC0) == 0x80;
                c = (c << 6) | (next & 0x3F) as u32;
            }
        }
        starts.push(i as i32);
        out.push(if valid { c } else { 0xFFFD });
        i += if valid { length } else { 1 };
    }
    (out, starts)
}

pub fn utf8(c: u32) -> Vec<u8> {
    // A code point is 1-4 UTF-8 bytes; one allocation, no growth.
    let mut s = Vec::with_capacity(4);
    if c < 0x80 {
        s.push(c as u8);
    } else if c < 0x800 {
        s.push((0xC0 | (c >> 6)) as u8);
        s.push((0x80 | (c & 0x3F)) as u8);
    } else if c < 0x10000 {
        s.push((0xE0 | (c >> 12)) as u8);
        s.push((0x80 | ((c >> 6) & 0x3F)) as u8);
        s.push((0x80 | (c & 0x3F)) as u8);
    } else {
        s.push((0xF0 | (c >> 18)) as u8);
        s.push((0x80 | ((c >> 12) & 0x3F)) as u8);
        s.push((0x80 | ((c >> 6) & 0x3F)) as u8);
        s.push((0x80 | (c & 0x3F)) as u8);
    }
    s
}

pub fn space(c: u32) -> bool {
    c == ' ' as u32
        || c == '\t' as u32
        || c == '\n' as u32
        || c == '\r' as u32
        || c == 0x0B
        || c == 0x0C
        || c == 0x85
        || c == 0xA0
        || c == 0x1680
        || between(c, 0x2000, 0x200A)
        || c == 0x2028
        || c == 0x2029
        || c == 0x202F
        || c == 0x205F
        || c == 0x3000
}

pub fn spaceless(c: u32) -> bool {
    between(c, 0x0E00, 0x0EFF)
        || between(c, 0x1000, 0x109F)
        || between(c, 0x1780, 0x17FF)
        || between(c, 0x3040, 0x30FF)
        || between(c, 0x3400, 0x4DBF)
        || between(c, 0x4E00, 0x9FFF)
        || between(c, 0xF900, 0xFAFF)
        || between(c, 0xFF66, 0xFF9F)
}

pub fn split(text: &[u8], breaks: &[i32]) -> Segments {
    let mut s = Segments {
        character: vec![-1; text.len()],
        word: vec![-1; text.len()],
        characters: 0,
        words: 0,
    };
    let (cps, starts) = code_points(text);
    let mut regional_run = 0i32;
    let mut in_word = false;
    let mut word_head = false;
    for i in 0..cps.len() {
        let c = cps[i];
        let previous = if i > 0 { cps[i - 1] } else { 0 };
        let joins = i > 0
            && (extends(c)
                || previous == 0x200D
                || (virama(previous) && consonant(c))
                || (previous == '\r' as u32 && c == '\n' as u32)
                || (regional(c) && regional_run % 2 == 1));
        regional_run = if regional(c) {
            if joins { regional_run + 1 } else { 1 }
        } else {
            0
        };
        if !joins {
            s.characters += 1;
            word_head = !space(c);
            let cut = in_word
                && word_head
                && (spaceless(c) || spaceless(previous))
                && breaks.binary_search(&starts[i]).is_ok();
            if word_head && (!in_word || cut) {
                s.words += 1;
            }
            in_word = word_head;
        }
        let end = if i + 1 < cps.len() { starts[i + 1] } else { text.len() as i32 };
        let mut b = starts[i];
        while b < end {
            s.character[b as usize] = s.characters - 1;
            s.word[b as usize] = if word_head { s.words - 1 } else { -1 };
            b += 1;
        }
    }
    s
}

pub fn ranks(count: i32, direction: i32, seed: u64) -> (Vec<i32>, i32) {
    let n = count.max(0) as usize;
    let mut ranks: Vec<i32> = (0..n as i32).collect();
    let mut steps = count;
    if count <= 0 {
        return (ranks, steps);
    }
    if direction == K_FROM_END {
        for r in &mut ranks {
            *r = count - 1 - *r;
        }
    } else if direction == K_FROM_CENTRE {
        for i in 0..count {
            ranks[i as usize] = ((i as f64 - (count - 1) as f64 * 0.5).abs()).floor() as i32;
        }
        steps = *ranks.iter().max().unwrap_or(&0) + 1;
    } else if direction == K_RANDOM {
        let mut order: Vec<i32> = (0..count).collect();
        let keys: Vec<u64> = order.iter().map(|&a| mix(seed ^ mix(a as u64 + 1))).collect();
        order.sort_by_key(|&a| keys[a as usize]);
        for (k, &idx) in order.iter().enumerate() {
            ranks[idx as usize] = k as i32;
        }
    }
    (ranks, steps)
}

pub fn shuffled_ranks(count: i32, seed: f32) -> Vec<i32> {
    const MASK: u64 = (1u64 << 48) - 1;
    const MULT: u64 = 0x5DEECE66D;
    let scaled = seed * 35432882176.0f32;
    let start = 15234322.0f32 + scaled;
    let key: i64 = if start.is_finite() {
        (start as f64).clamp(-9.2e18, 9.2e18) as i64
    } else {
        0
    };
    let mut state: u64 = ((key as u64) ^ MULT) & MASK;
    let mut next = move || {
        state = (state.wrapping_mul(MULT).wrapping_add(0xB)) & MASK;
        (state >> 17) as i64
    };
    let mut ranks: Vec<i32> = (0..count.max(0)).collect();
    let mut i = count;
    while i > 1 {
        let mut j: i64;
        if i & -i == i {
            j = (i as i64 * next()) >> 31;
        } else {
            loop {
                let bits = next();
                j = bits % i as i64;
                if bits - j + (i - 1) as i64 <= i32::MAX as i64 {
                    break;
                }
            }
        }
        ranks.swap((i - 1) as usize, j as usize);
        i -= 1;
    }
    ranks
}

pub fn reveal(progress: f32, rank: i32, steps: i32, softness: f32) -> f32 {
    if steps <= 0 {
        return 1.0;
    }
    let soft = softness.max(0.0);
    ((progress * (steps as f32 + soft) - rank as f32) / (1.0 + soft)).clamp(0.0, 1.0)
}

pub fn range_weight(shape: i32, index: i32, count: i32, start_in: f32, end_in: f32) -> f32 {
    if count <= 0 {
        return 0.0;
    }
    let (mut start, mut end) = (start_in, end_in);
    if start > end {
        std::mem::swap(&mut start, &mut end);
    }
    let a = index as f32 / count as f32;
    let b = (index + 1) as f32 / count as f32;
    let x = (a + b) / 2.0;
    if shape == K_SQUARE {
        return ((end.min(b) - start.max(a)) * count as f32).clamp(0.0, 1.0);
    }
    let width_v = end - start;
    if shape == K_RAMP_UP || shape == K_RAMP_DOWN {
        let u = if width_v > 1e-6 {
            ((x - start) / width_v).clamp(0.0, 1.0)
        } else if x >= start {
            1.0
        } else {
            0.0
        };
        return if shape == K_RAMP_UP { u } else { 1.0 - u };
    }
    if x < start || x > end || !(width_v > 1e-6) {
        return 0.0;
    }
    let u = (x - start) / width_v;
    if shape == K_TRIANGLE {
        1.0 - (2.0 * u - 1.0).abs()
    } else if shape == K_ROUND {
        (0.0f32).max(1.0 - (2.0 * u - 1.0) * (2.0 * u - 1.0)).sqrt()
    } else {
        0.5 - 0.5 * (6.2831853f32 * u).cos()
    }
}

pub fn count_numbers(text: &[u8], add: f64, multiply: f64, decimals: i32, separator: i32) -> Vec<u8> {
    let point: u8 = if separator == 2 { b',' } else { b'.' };
    let group = |c: u8| -> bool {
        if separator == 2 {
            c == b'.'
        } else {
            c == b',' || (separator == 3 && c == b' ')
        }
    };
    let mut out: Vec<u8> = Vec::new();
    let mut i = 0usize;
    while i < text.len() {
        let sign = text[i] == b'-' && i + 1 < text.len() && digit(text[i + 1]) && (i == 0 || (!word_char(text[i - 1]) && text[i - 1] != point));
        if !digit(text[i]) && !sign {
            out.push(text[i]);
            i += 1;
            continue;
        }
        let mut j = i + if sign { 1 } else { 0 };
        let mut lead = j;
        let mut digits: Vec<u8> = if sign { vec![b'-'] } else { Vec::new() };
        while j < text.len() && digit(text[j]) {
            digits.push(text[j]);
            j += 1;
        }
        while j - lead <= 3
            && j + 3 < text.len()
            && group(text[j])
            && digit(text[j + 1])
            && digit(text[j + 2])
            && digit(text[j + 3])
            && (j + 4 >= text.len() || !digit(text[j + 4]))
        {
            digits.extend_from_slice(&text[j + 1..j + 4]);
            j += 4;
            lead = j - 3;
        }
        let mut places = 0i32;
        if j + 1 < text.len() && text[j] == point && digit(text[j + 1]) {
            digits.push(b'.');
            j += 1;
            while j < text.len() && digit(text[j]) {
                digits.push(text[j]);
                j += 1;
                places += 1;
            }
        }
        let value_str = std::str::from_utf8(&digits).unwrap_or("0");
        let value = value_str.parse::<f64>().unwrap_or(0.0) * multiply + add;
        let dec = if decimals < 0 { places } else { decimals.min(6) };
        out.extend_from_slice(format(value, dec, separator).as_bytes());
        i = j;
    }
    out
}

pub fn frame_ms(ms: f64, fps: i32) -> f64 {
    if !ms.is_finite() {
        return 0.0;
    }
    let rate = fps.clamp(1, 1000) as i64;
    let whole = ms.clamp(-3.6e11, 3.6e11).round() as i64;
    let up = (whole + 1) * rate + 999;
    let q = if up >= 0 { up / 1000 } else { -((999 - up) / 1000) };
    (q - 1) as f64 * 1000.0 / rate as f64
}

pub fn format_timecode(seconds_in: f64, fps: f64, fmt: i32) -> String {
    let seconds = if seconds_in.is_finite() { seconds_in } else { 0.0 };
    let negative = seconds < 0.0;
    let s = seconds.abs().min(3.6e8);
    let rate: i64 = if fps.is_finite() {
        fps.clamp(1.0, 1000.0).round() as i64
    } else {
        30
    };
    let frames = (s * rate as f64 + 1e-6).floor() as i64;
    let whole = (s + 1e-6).floor() as i64;
    let hundredths = (s * 100.0 + 1e-6).floor() as i64;
    let body = match fmt {
        K_HMS => format!("{:02}:{:02}:{:02}", whole / 3600, whole / 60 % 60, whole % 60),
        K_MS => format!("{:02}:{:02}", whole / 60, whole % 60),
        K_MS_HUNDREDTHS => format!("{:02}:{:02}.{:02}", hundredths / 6000, hundredths / 100 % 60, hundredths % 100),
        K_S_HUNDREDTHS => format!("{}.{:02}", hundredths / 100, hundredths % 100),
        K_FRAMES => format!("{frames}"),
        K_MSF => format!("{:02}:{:02}:{:02}", frames / (60 * rate), frames / rate % 60, frames % rate),
        _ => format!(
            "{:02}:{:02}:{:02}:{:02}",
            frames / (3600 * rate),
            frames / (60 * rate) % 60,
            frames / rate % 60,
            frames % rate
        ),
    };
    let nonzero = if fmt == K_FRAMES || fmt == K_HMSF || fmt == K_MSF {
        frames > 0
    } else if fmt == K_HMS || fmt == K_MS {
        whole > 0
    } else {
        hundredths > 0
    };
    if negative && nonzero {
        format!("-{body}")
    } else {
        body
    }
}

const CHARSETS: [&str; 6] = [
    "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz",
    "ABCDEFGHIJKLMNOPQRSTUVWXYZ",
    "abcdefghijklmnopqrstuvwxyz",
    "0123456789",
    "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789",
    "!#$%&*+-=?@^~<>/|\\{}[]",
];

pub fn scramble(
    text: &[u8],
    progress: f32,
    direction: i32,
    seed: u64,
    tick: i64,
    charset: i32,
    custom: &[u8],
    keep_spaces: bool,
    amount: f32,
    start: f32,
    end: f32,
) -> Vec<u8> {
    let mut pool: Vec<u32> = Vec::new();
    if charset == 6 {
        for c in code_points(custom).0 {
            if !space(c) {
                pool.push(c);
            }
        }
    }
    if pool.is_empty() {
        pool = code_points(CHARSETS[charset.clamp(0, 5) as usize].as_bytes()).0;
    }
    let seg = split(text, &[]);
    let mut clusters: Vec<(usize, usize)> = Vec::new();
    for b in 0..text.len() {
        if b == 0 || seg.character[b] != seg.character[b - 1] {
            clusters.push((b, b));
        }
        clusters.last_mut().unwrap().1 = b + 1;
    }
    let mut eligible = vec![-1i32; clusters.len()];
    let mut count = 0i32;
    for (k, &(a, b)) in clusters.iter().enumerate() {
        let c = code_points(&text[a..b]).0[0];
        if c != '\n' as u32 && c != '\r' as u32 && !(keep_spaces && space(c)) {
            eligible[k] = count;
            count += 1;
        }
    }
    let (ranks, steps) = ranks(count, direction, seed);
    let mut out: Vec<u8> = Vec::new();
    for (k, &(a, b)) in clusters.iter().enumerate() {
        let e = eligible[k];
        let selection = (mix(seed ^ mix(k as u64 + 0xa37)) >> 40) as f32 / 16777216.0f32;
        let position = (k as f32 + 0.5) / (clusters.len() as f32).max(1.0);
        if e < 0 || reveal(progress, ranks[e as usize], steps, 0.0) >= 1.0 || amount <= selection || position < start || position >= end {
            out.extend_from_slice(&text[a..b]);
            continue;
        }
        let h = mix(seed ^ mix((k as u64).wrapping_mul(0x632be59bd9b4e019).wrapping_add(1)) ^ mix((tick as u64).wrapping_add(0x51ed27)));
        out.extend_from_slice(&utf8(pool[(h % pool.len() as u64) as usize]));
    }
    out
}

fn stop(c: u32) -> bool {
    const STOPS: [u32; 14] = [
        b'.' as u32, b',' as u32, b'!' as u32, b'?' as u32, b';' as u32, b':' as u32, 0x2026, 0x3001, 0x3002, 0xFF01,
        0xFF0C, 0xFF1A, 0xFF1B, 0xFF1F,
    ];
    STOPS.contains(&c)
}

fn silent(c: u32) -> bool {
    space(c)
        || stop(c)
        || (c < 128 && !(c as u8).is_ascii_alphanumeric())
        || between(c, 0x2010, 0x205E)
        || between(c, 0x3000, 0x303F)
        || between(c, 0xFF01, 0xFF0F)
}

fn firsts(text: &[u8]) -> Vec<u32> {
    let (cps, starts) = code_points(text);
    let s = split(text, &[]);
    let mut first = vec![0u32; s.characters.max(0) as usize];
    let mut seen = vec![false; s.characters.max(0) as usize];
    for i in 0..cps.len() {
        let c = s.character[starts[i] as usize];
        if c >= 0 && !seen[c as usize] {
            seen[c as usize] = true;
            first[c as usize] = cps[i];
        }
    }
    first
}

fn typed(first: &[u32], speed: f32, pause_in: f32) -> Vec<f32> {
    let mut at = vec![0.0f32; first.len()];
    let step = 1.0 / (if speed.is_finite() { speed } else { 30.0 }).clamp(0.1, 1000.0);
    let pause = if pause_in.is_finite() { pause_in.max(0.0) } else { 0.0 };
    let mut clock = 0.0f32;
    for k in 0..first.len() {
        at[k] = clock;
        if space(first[k]) {
            continue;
        }
        clock += step;
        if stop(first[k]) && (k + 1 == first.len() || space(first[k + 1]) || (first[k] >= 0x3000 && !stop(first[k + 1]))) {
            clock += pause;
        }
    }
    at
}

fn signed(h: u64) -> f32 {
    (h >> 40) as f32 / 8388607.5f32 - 1.0
}

pub fn space_rows(before: f32, space_v: f32, count: i32, width: f32) -> Vec<i32> {
    if count <= 0 || !(space_v > 0.0) || !space_v.is_finite() || !before.is_finite() || !width.is_finite() {
        return vec![count.max(0)];
    }
    let fit = |room: f32| ((room / space_v + 1e-3f32).floor()).clamp(0.0, count as f32) as i32;
    let mut rows = vec![fit(width - before)];
    if !(before > 0.0) {
        rows[0] = rows[0].max(1);
    }
    let full = fit(width).max(1);
    let mut left = count - rows[0];
    while left > 0 {
        let back = *rows.last().unwrap();
        rows.push(left.min(full));
        left -= back;
    }
    rows
}

pub fn type_times(text: &[u8], speed: f32, pause: f32) -> Vec<f32> {
    typed(&firsts(text), speed, pause)
}

pub fn blip_times(text: &[u8], speed: f32, pause: f32, every: i32) -> Vec<f32> {
    let first = firsts(text);
    let at = typed(&first, speed, pause);
    let mut out = Vec::new();
    let mut n = 0i32;
    for k in 0..first.len() {
        if silent(first[k]) {
            continue;
        }
        if n % every.max(1) == 0 {
            out.push(at[k]);
        }
        n += 1;
    }
    out
}

pub fn picked(index: i32, seed: u64, seconds: f32, fraction: f32, every: f32) -> bool {
    if !(fraction < 1.0) {
        return true;
    }
    if !(fraction > 0.0) {
        return false;
    }
    let round: i64 = if every > 0.0 && seconds.is_finite() {
        ((seconds as f64) / every as f64).floor() as i64
    } else {
        0
    };
    (signed(mix(seed ^ 0x5DEECE66D ^ mix((index as u64).wrapping_mul(0x9E3779B97F4A7C15) ^ mix(round as u64)))) + 1.0) * 0.5 < fraction
}

pub fn shake(
    style: i32,
    index: i32,
    seed: u64,
    seconds: f32,
    speed: f32,
    cycles: f32,
    spread: f32,
    amount: f32,
    turn: f32,
) -> Wiggle {
    let mut w = Wiggle::default();
    if !seconds.is_finite() {
        return w;
    }
    let random = |step: i64, axis: u64| -> f32 {
        signed(mix(
            seed ^ mix((index as u64).wrapping_mul(0x9E3779B97F4A7C15) ^ mix((step as u64) ^ (axis << 56))),
        ))
    };
    if style <= 1 {
        let clock = seconds as f64 * (speed.max(0.0) as f64);
        let step = clock.floor() as i64;
        let f: f32 = if style == 0 { (clock - step as f64) as f32 } else { 0.0 };
        let s = f * f * (3.0 - 2.0 * f);
        let at = |axis: u64| random(step, axis) + (random(step + 1, axis) - random(step, axis)) * s;
        w.x = amount * at(1);
        w.y = amount * at(2);
        w.angle = turn * at(3);
        return w;
    }
    let phase = 6.2831853f32 * ((seconds as f64 * cycles as f64) % 1.0) as f32 - index as f32 * spread * 0.017453293f32;
    if style == 2 {
        w.y = amount * phase.sin();
    } else if style == 3 {
        w.x = amount * phase.cos();
        w.y = amount * phase.sin();
    } else {
        w.angle = turn * phase.sin();
    }
    w
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn code_points_round_trip_and_invalid() {
        let (cps, _) = code_points("héllo→".as_bytes());
        assert_eq!(cps, vec!['h' as u32, 'é' as u32, 'l' as u32, 'l' as u32, 'o' as u32, '→' as u32]);
        let (bad, _) = code_points(&[0xFF, 0x41]);
        assert_eq!(bad, vec![0xFFFD, 'A' as u32]);
    }

    #[test]
    fn split_counts_words() {
        let s = split("hello world".as_bytes(), &[]);
        assert_eq!(s.characters, 11);
        assert_eq!(s.words, 2);
    }

    #[test]
    fn ranks_deterministic() {
        let (a, _) = ranks(5, K_RANDOM, 42);
        let (b, _) = ranks(5, K_RANDOM, 42);
        assert_eq!(a, b);
        let mut sorted = a.clone();
        sorted.sort();
        assert_eq!(sorted, vec![0, 1, 2, 3, 4]);
    }

    #[test]
    fn timecode_and_frame_ms() {
        assert_eq!(format_timecode(3723.5, 30.0, K_HMS), "01:02:03");
        assert_eq!(format_timecode(-1.5, 30.0, K_MS), "-00:01");
        assert_eq!(frame_ms(0.0, 30), 0.0);
        assert_eq!(frame_ms(16.7, 60), 16.666666666666668);
    }

    #[test]
    fn count_numbers_formats() {
        assert_eq!(count_numbers(b"pi=3.14159", 0.0, 1.0, 2, 0), b"pi=3.14".to_vec());
        assert_eq!(count_numbers(b"1,234", 0.0, 1.0, -1, 1), b"1,234".to_vec());
    }

    #[test]
    fn blip_and_type_times_run() {
        let t = blip_times("Hello, world! Again.".as_bytes(), 30.0, 0.5, 3);
        assert!(!t.is_empty());
        assert_eq!(t[0], 0.0);
    }
}
