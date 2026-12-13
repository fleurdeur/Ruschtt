//! Port of Kotlin `String.finiteFloat()` / `finiteDouble()`
//! (`model/Numbers.kt`), which delegate to Java `Float.parseFloat` /
//! `Double.parseDouble`. The scanner below implements the Java grammar
//! (decimal + hex floats, `NaN`/`Infinity`, `f`/`d` suffixes, leading and
//! trailing whitespace as in `String.trim()`); conversion of validated
//! decimal text uses Rust's correctly-rounded parser. Hex mantissas longer
//! than 53 bits accumulate in f64 (documented approximation — scene XML
//! values are decimal in practice).

fn trim_java(s: &str) -> &str {
    s.trim_matches(|c: char| c <= ' ')
}

#[derive(Clone, Copy, PartialEq)]
enum Parsed {
    Decimal,
    Hex,
}

fn scan(s: &str) -> Option<(Parsed, bool, String)> {
    // Returns (kind, negative, cleaned-body-without-sign-or-suffix).
    let t = trim_java(s);
    if t.is_empty() {
        return None;
    }
    let (negative, rest) = match t.strip_prefix('-') {
        Some(r) => (true, r),
        None => match t.strip_prefix('+') {
            Some(r) => (false, r),
            None => (false, t),
        },
    };
    if rest == "NaN" || rest == "Infinity" {
        // Handled by callers via the sentinel body.
        return Some((Parsed::Decimal, negative, rest.to_string()));
    }
    if let Some(hex) = rest.strip_prefix("0x").or_else(|| rest.strip_prefix("0X")) {
        return scan_hex(hex).map(|body| (Parsed::Hex, negative, body));
    }
    scan_decimal(rest).map(|body| (Parsed::Decimal, negative, body))
}

fn scan_decimal(rest: &str) -> Option<String> {
    let b = rest.as_bytes();
    let mut i = 0;
    let int_digits = i;
    while i < b.len() && b[i].is_ascii_digit() {
        i += 1;
    }
    let int_part = &rest[int_digits..i];
    let mut frac_part = "";
    if i < b.len() && b[i] == b'.' {
        i += 1;
        let fs = i;
        while i < b.len() && b[i].is_ascii_digit() {
            i += 1;
        }
        frac_part = &rest[fs..i];
    }
    if int_part.is_empty() && frac_part.is_empty() {
        return None;
    }
    let mut exp_part = String::new();
    if i < b.len() && (b[i] == b'e' || b[i] == b'E') {
        exp_part.push('e');
        i += 1;
        if i < b.len() && (b[i] == b'+' || b[i] == b'-') {
            exp_part.push(b[i] as char);
            i += 1;
        }
        let es = i;
        while i < b.len() && b[i].is_ascii_digit() {
            exp_part.push(b[i] as char);
            i += 1;
        }
        if i == es {
            return None;
        }
    }
    if i < b.len() && matches!(b[i], b'f' | b'F' | b'd' | b'D') {
        i += 1;
    }
    if i != b.len() {
        return None;
    }
    let int_norm = if int_part.is_empty() { "0" } else { int_part };
    let frac_norm = if frac_part.is_empty() { "0" } else { frac_part };
    Some(format!("{int_norm}.{frac_norm}{exp_part}"))
}

fn scan_hex(rest: &str) -> Option<String> {
    // rest is after 0x. Grammar: HexDigits [. HexDigits] p[+-]Digits [suffix]
    // or . HexDigits p...
    let b = rest.as_bytes();
    let mut i = 0;
    let is_hex = |c: u8| c.is_ascii_hexdigit();
    let int_start = i;
    while i < b.len() && is_hex(b[i]) {
        i += 1;
    }
    let int_part = &rest[int_start..i];
    let mut frac_part = "";
    if i < b.len() && b[i] == b'.' {
        i += 1;
        let fs = i;
        while i < b.len() && is_hex(b[i]) {
            i += 1;
        }
        frac_part = &rest[fs..i];
        if int_part.is_empty() && frac_part.is_empty() {
            return None;
        }
    }
    if int_part.is_empty() && frac_part.is_empty() {
        return None;
    }
    if i >= b.len() || (b[i] != b'p' && b[i] != b'P') {
        return None; // binary exponent required for hex floats in Java
    }
    i += 1;
    let mut exp_sign = 1i32;
    if i < b.len() && (b[i] == b'+' || b[i] == b'-') {
        if b[i] == b'-' {
            exp_sign = -1;
        }
        i += 1;
    }
    let es = i;
    let mut exp: i32 = 0;
    while i < b.len() && b[i].is_ascii_digit() {
        exp = exp.saturating_mul(10).saturating_add((b[i] - b'0') as i32);
        i += 1;
    }
    if i == es {
        return None;
    }
    if i < b.len() && matches!(b[i], b'f' | b'F' | b'd' | b'D') {
        i += 1;
    }
    if i != b.len() {
        return None;
    }
    // Encode mantissa digits + effective binary exponent for conversion.
    let mut digits = String::with_capacity(int_part.len() + frac_part.len());
    digits.push_str(int_part);
    digits.push_str(frac_part);
    let eff_exp = exp_sign * exp - 4 * frac_part.len() as i32;
    Some(format!("{digits}:{eff_exp}"))
}

pub fn java_parse_f64(s: &str) -> Option<f64> {
    let (kind, negative, body) = scan(s)?;
    if body == "NaN" {
        return Some(f64::NAN);
    }
    if body == "Infinity" {
        return Some(if negative { f64::NEG_INFINITY } else { f64::INFINITY });
    }
    let value = match kind {
        Parsed::Decimal => body.parse::<f64>().ok()?,
        Parsed::Hex => hex_to_f64(&body)?,
    };
    Some(if negative { -value } else { value })
}

pub fn java_parse_f32(s: &str) -> Option<f32> {
    let (kind, negative, body) = scan(s)?;
    if body == "NaN" {
        return Some(f32::NAN);
    }
    if body == "Infinity" {
        return Some(if negative { f32::NEG_INFINITY } else { f32::INFINITY });
    }
    let value = match kind {
        Parsed::Decimal => body.parse::<f32>().ok()?,
        Parsed::Hex => hex_to_f64(&body)? as f32,
    };
    Some(if negative { -value } else { value })
}

fn hex_to_f64(body: &str) -> Option<f64> {
    let (digits, exp_str) = body.split_once(':')?;
    let exp: i32 = exp_str.parse().ok()?;
    let mut m: f64 = 0.0;
    for c in digits.bytes() {
        let d = (c as char).to_digit(16)? as f64;
        m = m * 16.0 + d;
    }
    Some(m * (exp as f64).exp2())
}

pub fn finite_float(s: Option<&str>) -> Option<f32> {
    s.and_then(java_parse_f32).filter(|v| v.is_finite())
}

pub fn finite_double(s: Option<&str>) -> Option<f64> {
    s.and_then(java_parse_f64).filter(|v| v.is_finite())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn java_grammar_cases() {
        assert_eq!(java_parse_f64("1.5"), Some(1.5));
        assert_eq!(java_parse_f64("  -2.5e3 "), Some(-2500.0));
        assert_eq!(java_parse_f64(".5"), Some(0.5));
        assert_eq!(java_parse_f64("5."), Some(5.0));
        assert_eq!(java_parse_f64("3f"), Some(3.0));
        assert_eq!(java_parse_f64("3d"), Some(3.0));
        assert_eq!(java_parse_f64("0x1.8p1"), Some(3.0));
        assert_eq!(java_parse_f64("0x10p-2"), Some(4.0));
        assert_eq!(java_parse_f64("+Infinity"), Some(f64::INFINITY));
        assert!(java_parse_f64("NaN").unwrap().is_nan());
        assert_eq!(java_parse_f64("abc"), None);
        assert_eq!(java_parse_f64("1.2.3"), None);
        assert_eq!(java_parse_f64("0x1.8"), None); // hex needs p exponent
        assert_eq!(java_parse_f64("1e"), None);
        assert_eq!(java_parse_f64(""), None);
        assert_eq!(java_parse_f32("2.5"), Some(2.5f32));
    }

    #[test]
    fn finite_filters_non_finite() {
        assert_eq!(finite_float(Some("1e999")), None);
        assert_eq!(finite_float(Some("NaN")), None);
        assert_eq!(finite_float(None), None);
        assert_eq!(finite_double(Some("-0.25")), Some(-0.25));
    }
}
