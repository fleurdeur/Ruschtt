//! Rust port of `shared/cpp/xml.{h,cpp}`: a small XML tree parser with the
//! same shape (`XmlNode { name, text, attrs, children }`, attr/child lookup,
//! streaming `onChild` at depth 2, 512 depth cap). Error strings follow the
//! C++ `"reason at line N"` format with expat-style reasons; exact expat
//! wording for exotic malformed input is approximated (documented).
//! DTD internal subsets are skipped, not evaluated.

use std::fmt;

#[derive(Clone, Debug, Default)]
pub struct XmlNode {
    pub name: String,
    pub text: String,
    pub attrs: Vec<(String, String)>,
    pub children: Vec<XmlNode>,
}

impl XmlNode {
    pub fn new(name: &str) -> XmlNode {
        XmlNode { name: name.to_string(), text: String::new(), attrs: Vec::new(), children: Vec::new() }
    }
    pub fn attr(&self, key: &str) -> Option<&str> {
        self.attrs.iter().find(|(k, _)| k == key).map(|(_, v)| v.as_str())
    }
    pub fn child(&self, name: &str) -> Option<&XmlNode> {
        self.children.iter().find(|c| c.name == name)
    }
    /// Kotlin `XmlNode.toXml()` serialization (model/XmlNode.kt).
    pub fn to_xml(&self) -> String {
        let mut out = String::from("<?xml version='1.0' encoding='UTF-8' ?>\n");
        self.write_xml(&mut out, 0);
        out
    }
    fn write_xml(&self, out: &mut String, depth: usize) {
        for _ in 0..depth {
            out.push_str("  ");
        }
        out.push('<');
        out.push_str(&self.name);
        for (k, v) in &self.attrs {
            out.push(' ');
            out.push_str(k);
            out.push_str("=\"");
            escape_xml(out, v);
            out.push('"');
        }
        if self.children.is_empty() && self.text.is_empty() {
            out.push_str(" />\n");
            return;
        }
        out.push('>');
        if self.children.is_empty() {
            escape_xml(out, &self.text);
        } else {
            out.push('\n');
            for child in &self.children {
                child.write_xml(out, depth + 1);
            }
            for _ in 0..depth {
                out.push_str("  ");
            }
        }
        out.push_str("</");
        out.push_str(&self.name);
        out.push_str(">\n");
    }
}

fn escape_xml(out: &mut String, s: &str) {
    for c in s.chars() {
        match c {
            '&' => out.push_str("&amp;"),
            '<' => out.push_str("&lt;"),
            '>' => out.push_str("&gt;"),
            '"' => out.push_str("&quot;"),
            '\n' => out.push_str("&#10;"),
            '\r' => out.push_str("&#13;"),
            '\t' => out.push_str("&#9;"),
            c if (c as u32) < 0x20 || c == '\u{FFFE}' || c == '\u{FFFF}' => {}
            c => out.push(c),
        }
    }
}

#[derive(Clone, Debug)]
pub struct XmlError {
    pub message: String,
    pub line: usize,
}

impl fmt::Display for XmlError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        write!(f, "{} at line {}", self.message, self.line)
    }
}
impl std::error::Error for XmlError {}

type Result<T> = std::result::Result<T, XmlError>;

const MAX_DEPTH: usize = 512;

struct Parser<'a> {
    b: &'a [u8],
    pos: usize,
    line: usize,
    streaming: bool,
}

impl<'a> Parser<'a> {
    fn err(&self, msg: &str) -> XmlError {
        XmlError { message: msg.to_string(), line: self.line }
    }
    fn peek(&self) -> Option<u8> {
        self.b.get(self.pos).copied()
    }
    fn starts_with(&self, s: &[u8]) -> bool {
        self.b[self.pos..].starts_with(s)
    }
    fn bump(&mut self, n: usize) {
        for _ in 0..n {
            if self.b.get(self.pos) == Some(&b'\n') {
                self.line += 1;
            }
            self.pos += 1;
        }
    }
    fn skip_ws(&mut self) {
        while matches!(self.peek(), Some(b' ' | b'\t' | b'\n' | b'\r')) {
            self.bump(1);
        }
    }
    fn name(&mut self) -> Result<String> {
        let start = self.pos;
        match self.peek() {
            Some(c) if c.is_ascii_alphabetic() || c == b'_' || c == b':' || c >= 0x80 => {}
            _ => return Err(self.err("not well-formed (invalid token)")),
        }
        self.bump(1);
        while let Some(c) = self.peek() {
            if c.is_ascii_alphanumeric() || matches!(c, b'_' | b'-' | b'.' | b':' | b'\xc2'..=b'\xf4') || c >= 0x80 {
                self.bump(1);
            } else {
                break;
            }
        }
        Ok(String::from_utf8_lossy(&self.b[start..self.pos]).into_owned())
    }
    fn decode_entities(&self, raw: &[u8]) -> Result<Vec<u8>> {
        let mut out = Vec::with_capacity(raw.len());
        let mut i = 0;
        while i < raw.len() {
            if raw[i] == b'&' {
                let semi = raw[i..]
                    .iter()
                    .position(|&c| c == b';')
                    .map(|p| i + p)
                    .ok_or_else(|| self.err("unterminated entity reference"))?;
                let ent = &raw[i + 1..semi];
                match ent {
                    b"amp" => out.push(b'&'),
                    b"lt" => out.push(b'<'),
                    b"gt" => out.push(b'>'),
                    b"apos" => out.push(b'\''),
                    b"quot" => out.push(b'"'),
                    _ => {
                        let s = std::str::from_utf8(ent).map_err(|_| self.err("undefined entity"))?;
                        let cp = if let Some(num) = s.strip_prefix("#x").or_else(|| s.strip_prefix("#X")) {
                            u32::from_str_radix(num, 16).map_err(|_| self.err("undefined entity"))?
                        } else if let Some(num) = s.strip_prefix('#') {
                            num.parse::<u32>().map_err(|_| self.err("undefined entity"))?
                        } else {
                            return Err(self.err("undefined entity"));
                        };
                        let ch = char::from_u32(cp).ok_or_else(|| self.err("invalid character reference"))?;
                        let mut buf = [0u8; 4];
                        out.extend_from_slice(ch.encode_utf8(&mut buf).as_bytes());
                    }
                }
                i = semi + 1;
            } else {
                out.push(raw[i]);
                i += 1;
            }
        }
        Ok(out)
    }
    fn skip_misc(&mut self) -> Result<()> {
        loop {
            self.skip_ws();
            if self.starts_with(b"<?") {
                self.skip_pi()?;
            } else if self.starts_with(b"<!--") {
                self.skip_comment()?;
            } else if self.starts_with(b"<!DOCTYPE") || self.starts_with(b"<!doctype") {
                self.skip_doctype()?;
            } else {
                return Ok(());
            }
        }
    }
    fn skip_pi(&mut self) -> Result<()> {
        match self.b[self.pos..].windows(2).position(|w| w == b"?>") {
            Some(p) => {
                self.bump(p + 2);
                Ok(())
            }
            None => Err(self.err("unterminated processing instruction")),
        }
    }
    fn skip_comment(&mut self) -> Result<()> {
        match self.b[self.pos..].windows(3).position(|w| w == b"-->") {
            Some(p) => {
                self.bump(p + 3);
                Ok(())
            }
            None => Err(self.err("unterminated comment")),
        }
    }
    fn skip_doctype(&mut self) -> Result<()> {
        let mut depth = 0i32;
        while let Some(c) = self.peek() {
            match c {
                b'[' => depth += 1,
                b']' => depth -= 1,
                b'>' if depth <= 0 => {
                    self.bump(1);
                    return Ok(());
                }
                _ => {}
            }
            self.bump(1);
        }
        Err(self.err("unterminated DOCTYPE"))
    }
    fn cdata(&mut self) -> Result<Vec<u8>> {
        // assumes starts_with("<![CDATA[")
        self.bump(9);
        match self.b[self.pos..].windows(3).position(|w| w == b"]]>") {
            Some(p) => {
                let content = self.b[self.pos..self.pos + p].to_vec();
                self.bump(p + 3);
                Ok(content)
            }
            None => Err(self.err("unterminated CDATA section")),
        }
    }
    fn attr_value(&mut self) -> Result<String> {
        let quote = match self.peek() {
            Some(q @ (b'"' | b'\'')) => q,
            _ => return Err(self.err("not well-formed (invalid token)")),
        };
        self.bump(1);
        let start = self.pos;
        while let Some(c) = self.peek() {
            if c == quote {
                break;
            }
            if c == b'<' {
                return Err(self.err("not well-formed (invalid token)"));
            }
            self.bump(1);
        }
        if self.peek().is_none() {
            return Err(self.err("unterminated attribute value"));
        }
        let raw = &self.b[start..self.pos];
        self.bump(1); // closing quote
        let decoded = self.decode_entities(raw)?;
        Ok(String::from_utf8_lossy(&decoded).into_owned())
    }

    fn parse_document(&mut self, on_child: Option<&mut dyn FnMut(&XmlNode, &XmlNode)>) -> Result<Option<XmlNode>> {
        self.streaming = on_child.is_some();
        let mut cb = on_child;
        self.skip_misc()?;
        let Some(root) = self.parse_element(0, &mut cb)? else {
            return Err(self.err("no element found"));
        };
        self.skip_misc()?;
        if self.pos < self.b.len() {
            return Err(self.err("junk after document element"));
        }
        Ok(Some(root))
    }

    fn parse_element(
        &mut self,
        depth: usize,
        cb: &mut Option<&mut dyn FnMut(&XmlNode, &XmlNode)>,
    ) -> Result<Option<XmlNode>> {
        if self.peek() != Some(b'<') {
            return Err(self.err("not well-formed (invalid token)"));
        }
        self.bump(1);
        let name = self.name()?;
        let mut node = XmlNode::new(&name);
        loop {
            self.skip_ws();
            match self.peek() {
                Some(b'>') => {
                    self.bump(1);
                    break;
                }
                Some(b'/') => {
                    self.bump(1);
                    if self.peek() != Some(b'>') {
                        return Err(self.err("not well-formed (invalid token)"));
                    }
                    self.bump(1);
                    return Ok(Some(node));
                }
                Some(_) => {
                    let key = self.name()?;
                    self.skip_ws();
                    if self.peek() != Some(b'=') {
                        return Err(self.err("not well-formed (invalid token)"));
                    }
                    self.bump(1);
                    self.skip_ws();
                    let value = self.attr_value()?;
                    if node.attrs.iter().any(|(k, _)| *k == key) {
                        return Err(self.err("duplicate attribute"));
                    }
                    node.attrs.push((key, value));
                }
                None => return Err(self.err("unexpected end of input")),
            }
        }
        if depth >= MAX_DEPTH {
            return Err(self.err("maximum depth exceeded"));
        }
        loop {
            if self.pos >= self.b.len() {
                return Err(self.err("unexpected end of input"));
            }
            if self.starts_with(b"</") {
                self.bump(2);
                let end_name = self.name()?;
                self.skip_ws();
                if self.peek() != Some(b'>') {
                    return Err(self.err("not well-formed (invalid token)"));
                }
                self.bump(1);
                if end_name != name {
                    // Error line in expat points at the end tag; ours is close enough.
                    return Err(self.err("mismatched tag"));
                }
                return Ok(Some(node));
            }
            if self.starts_with(b"<![CDATA[") {
                let content = self.cdata()?;
                if !self.streaming || depth > 0 {
                    node.text.push_str(&String::from_utf8_lossy(&content));
                }
                continue;
            }
            if self.starts_with(b"<!--") {
                self.skip_comment()?;
                continue;
            }
            if self.starts_with(b"<?") {
                self.skip_pi()?;
                continue;
            }
            if self.peek() == Some(b'<') {
                let child = self.parse_element(depth + 1, cb)?;
                if let Some(child) = child {
                    if depth == 0 {
                        if let Some(f) = cb.as_deref_mut() {
                            f(&node, &child);
                            // streaming: streamed child is consumed (C++ pops it)
                            continue;
                        }
                    }
                    node.children.push(child);
                }
                continue;
            }
            // text run
            let start = self.pos;
            while let Some(c) = self.peek() {
                if c == b'<' {
                    break;
                }
                self.bump(1);
            }
            let raw = &self.b[start..self.pos];
            let decoded = self.decode_entities(raw)?;
            if !self.streaming || depth > 0 {
                node.text.push_str(&String::from_utf8_lossy(&decoded));
            }
        }
    }
}

pub fn parse_xml(text: &str) -> Result<XmlNode> {
    parse_xml_bytes(text.as_bytes())
}

pub fn parse_xml_bytes(bytes: &[u8]) -> Result<XmlNode> {
    let mut p = Parser { b: bytes, pos: 0, line: 1, streaming: false };
    match p.parse_document(None)? {
        Some(node) => Ok(node),
        None => Err(XmlError { message: "no element found".to_string(), line: p.line }),
    }
}

/// Streaming variant mirroring `ParseXml(istream, error, onChild)`: children
/// of the root are delivered to `on_child` at their end tag and removed.
pub fn parse_xml_on_child(
    text: &str,
    on_child: &mut dyn FnMut(&XmlNode, &XmlNode),
) -> Result<Option<XmlNode>> {
    let mut p = Parser { b: text.as_bytes(), pos: 0, line: 1, streaming: true };
    p.parse_document(Some(on_child))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_tree_attrs_and_text() {
        let root = parse_xml("<scene width=\"1080\" fps=\"30\">hi<layer id=\"1\">text</layer><empty/></scene>").unwrap();
        assert_eq!(root.name, "scene");
        assert_eq!(root.attr("width"), Some("1080"));
        assert_eq!(root.text, "hi");
        assert_eq!(root.children.len(), 2);
        assert_eq!(root.child("layer").unwrap().text, "text");
        assert_eq!(root.children[1].name, "empty");
    }

    #[test]
    fn entities_and_cdata() {
        let root = parse_xml("<a x=\"&lt;&amp;&#65;&#x42;\"><![CDATA[<raw>]]></a>").unwrap();
        assert_eq!(root.attr("x"), Some("<&AB"));
        assert_eq!(root.text, "<raw>");
    }

    #[test]
    fn mismatched_tag_errors_with_line() {
        let e = parse_xml("<a>\n<b></a>").unwrap_err();
        assert!(e.message.contains("mismatched"), "{e}");
        assert_eq!(e.line, 2);
    }

    #[test]
    fn streaming_child_consumed() {
        let mut seen = Vec::new();
        let root = parse_xml_on_child("<root><item>1</item><item>2</item></root>", &mut |_r, c| {
            seen.push(c.text.clone());
        })
        .unwrap()
        .unwrap();
        assert_eq!(seen, vec!["1", "2"]);
        assert!(root.children.is_empty());
    }
}
