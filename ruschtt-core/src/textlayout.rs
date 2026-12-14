//! Rust port of the layout half of `shared/cpp/text.cpp`:
//! `ParseText`, span helpers (`SpaceBefore/Broken/Unbroken/Visible`),
//! line wrapping/justification, `Stack` baselines, and `Shown` animated
//! text substitution. Skia Paragraph shaping is replaced by a `Measurer`
//! trait (the app supplies a fontdue-backed measurer); RTL detection uses
//! Unicode block ranges instead of ICU bidi classes.

use crate::scene::SceneLayer;
use crate::xml::XmlNode;

#[derive(Clone, Debug)]
pub struct TextLine {
    pub content: String,
    pub baseline: f32,
    pub word_spacing: f32,
    pub rtl: bool,
    pub split: bool,
    pub start: i64,
}

impl Default for TextLine {
    fn default() -> Self {
        TextLine { content: String::new(), baseline: 0.0, word_spacing: 0.0, rtl: false, split: false, start: -1 }
    }
}

#[derive(Clone, Debug)]
pub struct TextLayout {
    pub content: String,
    pub family: String,
    pub path: String,
    pub align: String,
    pub emoji: String,
    pub flags: String,
    pub locale: String,
    pub variation: String,
    pub size: f32,
    pub width: f32,
    pub height: f32,
    pub letter_spacing: f32,
    pub line_spacing: f32,
    pub weight: i32,
    pub index: i32,
    pub italic: bool,
    pub imported: bool,
    pub axes: bool,
    pub wrap: bool,
    pub pixel: bool,
    pub android_layout: bool,
    pub lines: Vec<TextLine>,
}

impl Default for TextLayout {
    fn default() -> Self {
        TextLayout {
            content: String::new(),
            family: "sans-serif".to_string(),
            path: String::new(),
            align: "left".to_string(),
            emoji: String::new(),
            flags: String::new(),
            locale: String::new(),
            variation: String::new(),
            size: 54.0,
            width: 512.0,
            height: 0.0,
            letter_spacing: 0.0,
            line_spacing: 1.0,
            weight: 400,
            index: 0,
            italic: false,
            imported: false,
            axes: false,
            wrap: true,
            pixel: false,
            android_layout: false,
            lines: Vec::new(),
        }
    }
}

fn attr<'a>(n: &'a XmlNode, key: &str, fallback: &'a str) -> &'a str {
    n.attr(key).unwrap_or(fallback)
}
fn number(n: &XmlNode, key: &str, fallback: f32) -> f32 {
    n.attr(key).and_then(|v| v.parse::<f32>().ok()).unwrap_or(fallback)
}

pub fn parse_text(n: &XmlNode) -> TextLayout {
    let mut text = TextLayout::default();
    if let Some(content) = n.child("content") {
        text.content = content.text.clone();
    }
    text.size = (number(n, "size", 18.0) * 3.0).max(0.03);
    text.width = number(n, "wrapWidth", 512.0).max(1.0);
    text.align = attr(n, "align", "left").to_string();
    text.path = attr(n, "_fontPath", "").to_string();
    text.family = attr(n, "_fontFamily", "sans-serif").to_string();
    text.weight = number(n, "_fontWeight", 400.0) as i32;
    text.index = number(n, "_fontIndex", 0.0) as i32;
    text.italic = attr(n, "_fontItalic", "") == "true";
    text.emoji = attr(n, "_emoji", "").to_string();
    text.flags = attr(n, "_emojiFlags", "").to_string();
    text.locale = attr(n, "_locale", "").to_string();
    text.imported = attr(n, "font", "").starts_with("imported?");
    text.axes = attr(n, "_fontAxes", "") == "true";
    text.variation = attr(n, "_fontVariation", "").to_string();
    text.pixel = attr(n, "textMetrics", "") == "pixel";
    for child in &n.children {
        if child.name == "effect" && attr(child, "id", "") == "absent.textpath" && attr(child, "hidden", "") != "true" {
            text.wrap = false;
        }
    }
    for child in &n.children {
        let id = attr(child, "id", "");
        if child.name != "effect" || (id != "absent.textspacing" && id != "com.alightcreative.effects.textspacing") || attr(child, "hidden", "") == "true" {
            continue;
        }
        for p in &child.children {
            if attr(p, "name", "") == "letterspacing" {
                text.letter_spacing = number(p, "value", 0.0);
            }
            if attr(p, "name", "") == "linespacing" {
                text.line_spacing = number(p, "value", 1.0);
            }
        }
        break;
    }
    text.letter_spacing = number(n, "_letterSpacing", text.letter_spacing);
    text.line_spacing = number(n, "_lineSpacing", text.line_spacing);
    if let Some(prepared) = n.child("_layout") {
        for line in &prepared.children {
            let mut l = TextLine::default();
            l.content = line.text.clone();
            l.rtl = attr(line, "rtl", "") == "true";
            l.word_spacing = number(line, "wordSpacing", 0.0);
            l.start = line.attr("from").and_then(|v| v.parse::<i64>().ok()).unwrap_or(-1);
            text.lines.push(l);
        }
    }
    text
}

pub fn alight_text(text: &mut TextLayout, transformed: bool) {
    text.android_layout = !transformed;
}

// ---- byte-span helpers (text.cpp works on UTF-8 bytes) ------------------------

pub fn space_before(s: &[u8], from: usize, end: usize) -> Option<usize> {
    if end > from && s[end - 1] == b' ' {
        Some(end - 1)
    } else if end >= from + 3 && &s[end - 3..end] == "\u{3000}".as_bytes() {
        Some(end - 3)
    } else {
        None
    }
}

pub fn broken(s: &[u8], from: usize, to: usize) -> bool {
    to > from && s[to - 1] == b'\n'
}

pub fn unbroken(s: &[u8], from: usize, end_in: usize) -> usize {
    let mut end = end_in;
    if end > from && s[end - 1] == b'\n' {
        end -= 1;
    }
    if end > from && s[end - 1] == b'\r' {
        end -= 1;
    }
    end
}

pub fn visible(raw: &mut Vec<u8>) {
    if let Some(at) = space_before(raw, 0, raw.len()) {
        raw.truncate(at);
    } else if !raw.is_empty() && raw[raw.len() - 1].is_ascii_whitespace() {
        raw.pop();
    }
    if !raw.is_empty() && raw[raw.len() - 1] == b'\r' {
        raw.pop();
    }
}

pub fn visible_str(raw: &str) -> String {
    let mut b = raw.as_bytes().to_vec();
    visible(&mut b);
    String::from_utf8_lossy(&b).into_owned()
}

/// RTL if the first strong-directional codepoint is in a RTL block
/// (Hebrew/Arabic/Syriac/Thaana ranges stand in for ICU bidi classes).
pub fn right_to_left(s: &str) -> bool {
    for c in s.chars() {
        let cp = c as u32;
        if (0x0590..=0x05FF).contains(&cp) || (0x0600..=0x06FF).contains(&cp) || (0x0700..=0x074F).contains(&cp) || (0x0780..=0x07BF).contains(&cp) || (0xFB1D..=0xFDFF).contains(&cp) || (0xFE70..=0xFEFF).contains(&cp) {
            return true;
        }
        if c.is_alphabetic() {
            return false;
        }
    }
    false
}

// ---- measurement + layout -----------------------------------------------------

#[derive(Clone, Copy, Debug)]
pub struct FontMetrics {
    pub ascent: f32,  // negative
    pub descent: f32, // positive
    pub top: f32,
    pub bottom: f32,
    pub leading: f32,
}

pub trait Measurer {
    fn natural_width(&self, text: &TextLayout, content: &str, rtl: bool) -> f32;
    fn metrics(&self, text: &TextLayout) -> FontMetrics;
    fn line_metrics(&self, text: &TextLayout, line: &TextLine) -> Option<(f32, f32)> {
        let _ = (text, line);
        None
    }
}

impl TextLayout {
    pub fn spread<M: Measurer>(&self, m: &M, content: &str, rtl: bool) -> f32 {
        let spaces = content.bytes().filter(|&b| b == b' ').count();
        if spaces > 0 {
            (self.width - m.natural_width(self, content, rtl)) / spaces as f32
        } else {
            0.0
        }
    }
    pub fn overflows<M: Measurer>(&self, m: &M, content: &str, rtl: bool) -> bool {
        let bytes = content.as_bytes();
        let end = unbroken(bytes, 0, bytes.len());
        match space_before(bytes, 0, end) {
            Some(at) => m.natural_width(self, &content[..at], rtl) > self.width + 0.5,
            None => false,
        }
    }
}

fn soft_wrap<M: Measurer>(text: &TextLayout, m: &M, src: &str, rtl: bool, out: &mut Vec<TextLine>) {
    // Greedy word wrap on spaces (and U+3000), mirroring Respace intent.
    let mut cur = String::new();
    let flush = |cur: &mut String, out: &mut Vec<TextLine>, justify: bool, text: &TextLayout, m: &M| {
        if cur.is_empty() && !out.is_empty() {
            return;
        }
        let content = visible_str(cur);
        let mut line = TextLine { content: content.clone(), rtl, split: true, ..Default::default() };
        if justify {
            line.word_spacing = text.spread(m, &content, rtl);
        }
        out.push(line);
        cur.clear();
    };
    let mut word_start: Option<usize> = None;
    for (i, ch) in src.char_indices() {
        if ch == ' ' || ch == '\u{3000}' {
            if let Some(ws) = word_start.take() {
                let word = &src[ws..i];
                let trial = if cur.is_empty() { word.to_string() } else { format!("{cur} {word}") };
                if !cur.is_empty() && m.natural_width(text, &trial, rtl) > text.width {
                    let justify = text.align == "justify";
                    flush(&mut cur, out, justify, text, m);
                    cur = word.to_string();
                } else {
                    if !cur.is_empty() {
                        cur.push(' ');
                    }
                    cur.push_str(word);
                }
            }
        } else if word_start.is_none() {
            word_start = Some(i);
        }
    }
    if let Some(ws) = word_start {
        let word = &src[ws..];
        let trial = if cur.is_empty() { word.to_string() } else { format!("{cur} {word}") };
        if !cur.is_empty() && m.natural_width(text, &trial, rtl) > text.width {
            flush(&mut cur, out, false, text, m);
            cur = word.to_string();
        } else {
            if !cur.is_empty() {
                cur.push(' ');
            }
            cur.push_str(word);
        }
    }
    flush(&mut cur, out, false, text, m);
    if out.is_empty() {
        out.push(TextLine { rtl, ..Default::default() });
    }
}

/// layout() from text.cpp with a Measurer replacing Skia Paragraph.
pub fn layout<M: Measurer>(text: &mut TextLayout, m: &M) {
    if text.lines.is_empty() {
        let mut lines: Vec<TextLine> = Vec::new();
        for hard in text.content.split('\n') {
            let hard = hard.strip_suffix('\r').unwrap_or(hard);
            let rtl = right_to_left(hard);
            if text.wrap {
                let before = lines.len();
                soft_wrap(text, m, hard, rtl, &mut lines);
                let n = lines.len();
                if text.align == "justify" {
                    for i in before..n.saturating_sub(1) {
                        if !lines[i].content.is_empty() {
                            lines[i].word_spacing = text.spread(m, &lines[i].content.clone(), rtl);
                        }
                    }
                }
            } else {
                lines.push(TextLine { content: visible_str(hard), rtl, ..Default::default() });
            }
        }
        if lines.is_empty() {
            lines.push(TextLine::default());
        }
        text.lines = lines;
    }
    stack(text, m);
}

fn rounded(v: f64) -> f32 {
    if v >= 0.0 { (v + 0.5).floor() as f32 } else { -((-v + 0.5).floor()) as f32 }
}

pub fn stack<M: Measurer>(text: &mut TextLayout, m: &M) {
    if text.lines.is_empty() {
        text.lines.push(TextLine::default());
    }
    let fm = m.metrics(text);
    let top = if text.pixel { fm.top.floor() } else { fm.top.min(fm.ascent).floor() };
    let bottom = if text.pixel { fm.bottom.ceil() } else { fm.bottom.max(fm.descent).ceil() };
    let mut v = 0.0f32;
    let n = text.lines.len();
    for i in 0..n {
        let (la, ld) = m.line_metrics(text, &text.lines[i]).unwrap_or((fm.ascent, fm.descent));
        let above = if i == 0 { top } else { fm.ascent.min(-la).floor() + 0.0 };
        let below = if i + 1 == n { bottom } else { fm.descent.max(ld).floor() + 0.0 };
        // C++: above(i>0) = floor(min(fAscent, -lineAscent)+0.5); below similar.
        let above = if i == 0 { top } else { (fm.ascent.min(-la) + 0.5).floor() };
        let below = if i + 1 == n { bottom } else { (fm.descent.max(ld) + 0.5).floor() };
        text.lines[i].baseline = v - above;
        v += below - above + if i + 1 < n { rounded(((below - above) as f64) * (text.line_spacing as f64 - 1.0)) } else { 0.0 };
    }
    text.height = v;
}

impl TextLayout {
    /// LineX from text.cpp.
    pub fn line_x<M: Measurer>(&self, m: &M, line: &TextLine) -> f32 {
        let w = m.natural_width(self, &line.content, line.rtl);
        match self.align.as_str() {
            "center" => (self.width - w) / 2.0,
            "right" => {
                if line.rtl {
                    0.0
                } else {
                    self.width - w
                }
            }
            _ => {
                if line.rtl {
                    self.width - w
                } else {
                    0.0
                }
            }
        }
    }
    /// Baseline offset of a laid-out line within the text block.
    pub fn baseline_offset(&self, line_idx: usize) -> f32 {
        self.lines.get(line_idx).map(|l| l.baseline - self.height / 2.0).unwrap_or(0.0)
    }
    pub fn all_lines(&self) -> String {
        self.lines.iter().enumerate().map(|(i, l)| if i == 0 { l.content.clone() } else { format!("\n{}", l.content) }).collect()
    }
}

/// WordBreaks: ICU Thai word positions in C++; here, break opportunities
/// at every spaceless-script codepoint boundary (byte offsets).
pub fn word_breaks(text: &str) -> Vec<i32> {
    let points: Vec<u32> = text.chars().map(|c| c as u32).collect();
    if !points.iter().any(|&c| crate::textanim::spaceless(c)) {
        return Vec::new();
    }
    let mut out = Vec::new();
    let mut byte = 0usize;
    for c in text.chars() {
        byte += c.len_utf8();
        if crate::textanim::spaceless(c as u32) {
            out.push(byte as i32);
        }
    }
    out
}

// ---- Shown(): animated text substitution (text.cpp) ---------------------------

fn choice(e: &crate::scene::LayerEffect, name: &str, t: f32, fallback: i32, last: i32) -> i32 {
    (e.value(name, t, fallback as f32).round() as i32).clamp(0, last)
}

/// Shown from text.cpp. Returns (text, tabular).
pub fn shown(l: &SceneLayer, t: f32, fps: i32, text: &str) -> (String, bool) {
    let begin = crate::textanim::frame_ms(l.start_time as f64, fps);
    let now = crate::textanim::frame_ms(l.start_time as f64 + t as f64 * ((l.end_time - l.start_time).max(0) as f64), fps);
    let local = (now - if begin.floor() == l.start_time as f64 { begin } else { l.start_time as f64 }) / 1000.0;
    let mut tabular = false;
    let mut text = text.as_bytes().to_vec();
    for e in &l.effects {
        if e.hidden {
            continue;
        }
        match e.id.as_str() {
            "absent.countupdown" => {
                text = crate::textanim::count_numbers(
                    &text,
                    e.value("add", t, 0.0) as f64,
                    e.value("multiply", t, 1.0) as f64,
                    choice(e, "decimals", t, 0, 4) - 1,
                    choice(e, "separator", t, 0, 3),
                );
                tabular = true;
            }
            "absent.timecode" => {
                let clock = if choice(e, "source", t, 0, 1) == 1 { now / 1000.0 } else { local };
                let s = crate::textanim::format_timecode(
                    clock * e.value("speed", t, 1.0) as f64 + e.value("offset", t, 0.0) as f64,
                    fps as f64,
                    choice(e, "format", t, 0, 6),
                );
                text = s.into_bytes();
                tabular = true;
            }
            "absent.textprogress" if e.value("style", t, 0.0) >= 0.5 => {
                let breaks = word_breaks(&String::from_utf8_lossy(&text));
                let parts = crate::textanim::split(&text, &breaks);
                let n = parts.characters;
                let from = ((e.value("start", t, 0.0) * n as f32).round() as i32).clamp(0, n);
                let to = ((e.value("progress", t, 1.0) * n as f32).round() as i32).clamp(from, n);
                let mut kept: Vec<u8> = Vec::new();
                for b in 0..text.len() {
                    let c = parts.character[b];
                    if (c >= from && c < to) || (c < from && text[b] == b'\n') {
                        kept.push(text[b]);
                    }
                }
                text = kept;
            }
            "absent.textrandomizer" => {
                let custom = e.props.iter().find(|p| p.name == "characters").map(|p| p.text.clone()).unwrap_or_default();
                let tick = (local * (e.value("speed", t, 12.0).max(0.0) as f64) + 1e-6).floor() as i64;
                let evolution = e.value("evolution", t, 0.0);
                let seed = seed_of(l, e, t) ^ if evolution == 0.0 { 0 } else { crate::textanim::mix(evolution.to_bits() as u64) };
                text = crate::textanim::scramble(
                    &text,
                    e.value("progress", t, 0.0).clamp(0.0, 1.0),
                    choice(e, "direction", t, 0, 3),
                    seed,
                    tick,
                    choice(e, "charset", t, 0, 6),
                    custom.as_bytes(),
                    e.value("keepSpaces", t, 1.0) >= 0.5,
                    e.value("amount", t, 1.0).clamp(0.0, 1.0),
                    e.value("start", t, 0.0),
                    e.value("end", t, 1.0),
                );
            }
            _ => {}
        }
    }
    (String::from_utf8_lossy(&text).into_owned(), tabular)
}

pub fn seed_of(l: &SceneLayer, e: &crate::scene::LayerEffect, t: f32) -> u64 {
    crate::textanim::mix((l.id as u64) ^ crate::textanim::mix((e.value("seed", t, 1.0) as f64 * 1000.0).round() as u64))
}

pub fn text_animated(l: &SceneLayer) -> bool {
    l.effects.iter().any(|e| !e.hidden && text_effect(&e.id))
}

pub fn text_effect(id: &str) -> bool {
    matches!(
        id,
        "absent.countupdown" | "absent.timecode" | "absent.textprogress" | "absent.textrandomizer" | "absent.textpath" | "absent.textspacing" | "com.alightcreative.effects.textspacing"
    ) || id.starts_with("absent.text")
}

#[cfg(test)]
mod tests {
    use super::*;

    struct Mono;
    impl Measurer for Mono {
        fn natural_width(&self, text: &TextLayout, content: &str, _rtl: bool) -> f32 {
            content.chars().count() as f32 * text.size * 0.6
        }
        fn metrics(&self, text: &TextLayout) -> FontMetrics {
            FontMetrics { ascent: -0.8 * text.size, descent: 0.2 * text.size, top: -0.9 * text.size, bottom: 0.3 * text.size, leading: 0.0 }
        }
    }

    #[test]
    fn parse_defaults() {
        let n = crate::xml::parse_xml("<text size=\"20\" wrapWidth=\"600\" align=\"center\"><content>Hello</content></text>").unwrap();
        let t = parse_text(&n);
        assert_eq!(t.content, "Hello");
        assert_eq!(t.size, 60.0);
        assert_eq!(t.width, 600.0);
        assert_eq!(t.align, "center");
    }

    #[test]
    fn wrap_and_stack() {
        let n = crate::xml::parse_xml("<text size=\"10\" wrapWidth=\"60\"><content>aaaa bbbb cccc dddd</content></text>").unwrap();
        let mut t = parse_text(&n);
        // size=30, mono char=18px, width 60 -> "aaaa" (72>60!) each word own line
        layout(&mut t, &Mono);
        assert!(t.lines.len() >= 3, "{}", t.lines.len());
        assert!(t.height > 0.0);
        assert!(t.lines.windows(2).all(|w| w[1].baseline >= w[0].baseline));
    }

    #[test]
    fn hard_breaks_and_visible() {
        assert_eq!(unbroken(b"ab\n", 0, 3), 2);
        let mut v = b"hi \n".to_vec();
        visible(&mut v);
        assert_eq!(v, b"hi ".to_vec());
        assert!(right_to_left("שלום"));
        assert!(!right_to_left("hello"));
    }

    #[test]
    fn word_breaks_spaceless() {
        assert!(word_breaks("日本語test").len() >= 2);
        assert!(word_breaks("plain words").is_empty());
    }
}
