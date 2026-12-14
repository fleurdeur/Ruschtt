//! Rust port of `shared/cpp/tool_wasm.c`: a validating WASM compiler to a
//! flat u32 IR plus the executor, with the same limits, trap messages,
//! host imports (env/am math + am_print) and fuel accounting. The QuickJS
//! binding layer (`js_call/read/write/text`, `tool_wasm_bind`) is ported
//! as typed Rust helpers (`read_typed`/`write_typed`/`text`); engine-side
//! JS value conversion stays with the JS binding integration (tool_host).

use std::sync::Arc;

pub const WASM_I32: u8 = 0x7F;
pub const WASM_I64: u8 = 0x7E;
pub const WASM_F32: u8 = 0x7D;
pub const WASM_F64: u8 = 0x7C;

const MAX_MODULE: usize = 4 << 20;
const MAX_TYPES: u32 = 10000;
const MAX_PARAMS: u32 = 1000;
const MAX_FUNCS: u32 = 100000;
const MAX_IMPORTS: u32 = 1000;
const MAX_EXPORTS: u32 = 1000;
const MAX_GLOBALS: u32 = 100000;
const MAX_SEGMENTS: u32 = 100000;
const MAX_LOCALS: u32 = 50000;
const MAX_TABLE: u32 = 100000;
const MAX_NESTING: u32 = 65536;
const MAX_DEPTH: usize = 1000;
const MAX_STACK: u32 = 1 << 20;
const MAX_CODE: u32 = 8 << 20;
const MAX_PAGES: u32 = 65535;
const MAX_PRINT: u32 = 1000;
const MAX_JS_COUNT: u32 = 1_000_000;
const POLL: i64 = 65536;
const NONE: u32 = 0xFFFF_FFFF;

const X_JMP: u32 = 0x200;
const X_BR: u32 = 0x201;
const X_BRIF_JMP: u32 = 0x202;
const X_BRIF: u32 = 0x203;
const X_BR_TABLE: u32 = 0x204;
const X_IF: u32 = 0x205;
const X_RETURN: u32 = 0x206;
const X_CALL: u32 = 0x207;
const X_CALL_INDIRECT: u32 = 0x208;
const X_DROP: u32 = 0x209;
const X_SELECT: u32 = 0x20A;

pub const TRAPS: [&str; 14] = [
    "",
    "unreachable",
    "out of bounds memory access",
    "integer divide by zero",
    "integer overflow",
    "invalid conversion to integer",
    "call stack exhausted",
    "undefined element",
    "uninitialized element",
    "indirect call type mismatch",
    "the tool ran too long",
    "stopped",
    "the module is busy",
    "out of memory",
];
pub const T_UNREACHABLE: i32 = 1;
pub const T_MEM: i32 = 2;
pub const T_DIV0: i32 = 3;
pub const T_OVERFLOW: i32 = 4;
pub const T_CONV: i32 = 5;
pub const T_STACK: i32 = 6;
pub const T_UNDEF: i32 = 7;
pub const T_UNINIT: i32 = 8;
pub const T_SIG: i32 = 9;
pub const T_FUEL: i32 = 10;
pub const T_STOP: i32 = 11;
pub const T_BUSY: i32 = 12;
pub const T_OOM: i32 = 13;

#[derive(Clone, Copy, Debug, Default)]
pub struct Val(pub u64);
impl Val {
    pub fn i32(&self) -> i32 {
        self.0 as u32 as i32
    }
    pub fn u32(&self) -> u32 {
        self.0 as u32
    }
    pub fn i64(&self) -> i64 {
        self.0 as i64
    }
    pub fn u64(&self) -> u64 {
        self.0
    }
    pub fn f32(&self) -> f32 {
        f32::from_bits(self.0 as u32)
    }
    pub fn f64(&self) -> f64 {
        f64::from_bits(self.0)
    }
    pub fn from_i32(v: i32) -> Val {
        Val(v as u32 as u64)
    }
    pub fn from_u32(v: u32) -> Val {
        Val(v as u64)
    }
    pub fn from_i64(v: i64) -> Val {
        Val(v as u64)
    }
    pub fn from_u64(v: u64) -> Val {
        Val(v)
    }
    pub fn from_f32(v: f32) -> Val {
        Val(v.to_bits() as u64)
    }
    pub fn from_f64(v: f64) -> Val {
        Val(v.to_bits())
    }
}

#[derive(Clone, Copy, Debug)]
pub struct WasmValue {
    pub typ: u8,
    pub v: Val,
}
impl WasmValue {
    pub fn i32(v: i32) -> WasmValue {
        WasmValue { typ: WASM_I32, v: Val::from_i32(v) }
    }
    pub fn i64(v: i64) -> WasmValue {
        WasmValue { typ: WASM_I64, v: Val::from_i64(v) }
    }
    pub fn f32(v: f32) -> WasmValue {
        WasmValue { typ: WASM_F32, v: Val::from_f32(v) }
    }
    pub fn f64(v: f64) -> WasmValue {
        WasmValue { typ: WASM_F64, v: Val::from_f64(v) }
    }
}

pub trait WasmHost: Send + Sync {
    fn stopped(&self) -> bool;
    fn print(&self, text: &[u8]);
}

pub struct WasmLimits<'a> {
    pub fuel: Option<&'a mut i64>,
    pub max_memory: usize,
    pub instances_left: Option<&'a mut i32>,
    pub host: Option<Arc<dyn WasmHost>>,
}

#[derive(Clone, Copy, Default)]
struct TypeInfo {
    np: u32,
    nr: u32,
    off: u32,
    canon: u32,
    hash: u32,
}
#[derive(Clone, Copy, Default)]
struct Func {
    typ: u32,
    np: u32,
    nr: u32,
    code: u32,
    nlocals: u32,
    frame: u32,
    host: i32,
}
#[derive(Clone, Copy, Default)]
struct Global {
    typ: u8,
    mut_: u8,
    v: Val,
}
#[derive(Clone, Copy, Default)]
struct Export {
    off: u32,
    len: u32,
    kind: u8,
    index: u32,
    hash: u32,
}
#[derive(Clone, Copy, Default)]
struct Import {
    moff: u32,
    mlen: u32,
    noff: u32,
    nlen: u32,
}
#[derive(Clone, Copy, Default)]
struct DataSeg {
    off: u32,
    len: u32,
    offset: u32,
    active: bool,
    dropped: bool,
}
#[derive(Clone, Copy, Default)]
struct Elem {
    offset: u32,
    count: u32,
    first: u32,
}
#[derive(Clone, Copy, Default)]
struct Frame {
    func: u32,
    pc: u32,
    fp: u32,
}
#[derive(Clone, Copy, Default)]
struct Ctrl {
    pt_off: u32,
    rt_off: u32,
    np: u32,
    nr: u32,
    height: u32,
    start: u32,
    patch: u32,
    els: u32,
    kind: u8,
    unreachable: bool,
}

struct Rd<'a> {
    b: &'a [u8],
    pos: usize,
    end: usize,
}
impl<'a> Rd<'a> {
    fn u8(&mut self) -> Result<u8, String> {
        if self.pos >= self.end {
            return Err("unexpected end".to_string());
        }
        let v = self.b[self.pos];
        self.pos += 1;
        Ok(v)
    }
    fn remaining(&self) -> u64 {
        (self.end - self.pos) as u64
    }
    fn take(&mut self, n: u32) -> Result<&'a [u8], String> {
        if n as u64 > self.remaining() {
            return Err("unexpected end".to_string());
        }
        let s = &self.b[self.pos..self.pos + n as usize];
        self.pos += n as usize;
        Ok(s)
    }
    fn leb(&mut self, bits: u32, sgn: bool) -> Result<u64, String> {
        let mut v: u64 = 0;
        let mut shift: u32 = 0;
        loop {
            let byte = self.u8()?;
            if shift + 7 >= bits {
                let used = bits - shift;
                if byte & 0x80 != 0 {
                    return Err("integer representation too long".to_string());
                }
                if !sgn {
                    if used < 8 && (byte >> used) != 0 {
                        return Err("integer too large".to_string());
                    }
                } else {
                    let top = byte >> (used - 1);
                    let max_top: u8 = if used >= 8 { 0x7F } else { 0x7F >> (used - 1) };
                    if top != 0 && top != max_top {
                        return Err("integer too large".to_string());
                    }
                }
                v |= (byte as u64) << shift;
                break;
            }
            v |= ((byte & 0x7F) as u64) << shift;
            shift += 7;
            if byte & 0x80 == 0 {
                if sgn && (byte & 0x40) != 0 {
                    v |= !0u64 << shift;
                }
                break;
            }
        }
        if bits < 64 {
            if sgn && ((v >> (bits - 1)) & 1) == 1 {
                v |= !0u64 << bits;
            } else {
                v &= (1u64 << bits) - 1;
            }
        }
        Ok(v)
    }
    fn u32(&mut self) -> Result<u32, String> {
        Ok(self.leb(32, false)? as u32)
    }
    fn count(&mut self, max: u32, what: &str) -> Result<u32, String> {
        let n = self.u32()?;
        if n > max {
            return Err(format!("too many {what}"));
        }
        if n as u64 > self.remaining() {
            return Err("unexpected end".to_string());
        }
        Ok(n)
    }
}

type IResult<T> = Result<T, String>;

const VT: [u8; 4] = [WASM_I32, WASM_I64, WASM_F32, WASM_F64];
const HOST_FNS: [(&str, &str); 20] = [
    ("sin", "d:d"),
    ("cos", "d:d"),
    ("tan", "d:d"),
    ("asin", "d:d"),
    ("acos", "d:d"),
    ("atan", "d:d"),
    ("atan2", "dd:d"),
    ("exp", "d:d"),
    ("log", "d:d"),
    ("pow", "dd:d"),
    ("fmod", "dd:d"),
    ("sinf", "f:f"),
    ("cosf", "f:f"),
    ("tanf", "f:f"),
    ("atan2f", "ff:f"),
    ("expf", "f:f"),
    ("logf", "f:f"),
    ("powf", "ff:f"),
    ("fmodf", "ff:f"),
    ("am_print", "ii:"),
];
const H_PRINT: i32 = 19;

fn tchar(t: u8) -> char {
    match t {
        WASM_I32 => 'i',
        WASM_I64 => 'I',
        WASM_F32 => 'f',
        _ => 'd',
    }
}

fn clip_len(s: &[u8], mut n: u32) -> String {
    if n as usize > s.len() {
        n = s.len() as u32;
    }
    if n > 64 {
        n = 64;
        while n > 0 && (s[n as usize] & 0xC0) == 0x80 {
            n -= 1;
        }
    }
    String::from_utf8_lossy(&s[..n as usize]).into_owned()
}

fn utf8_ok(s: &[u8]) -> bool {
    let mut i = 0u32;
    let n = s.len() as u32;
    while i < n {
        let c = s[i as usize] as u32;
        if c < 0x80 {
            i += 1;
            continue;
        }
        let (k, mut cp, min) = if (0xC2..=0xDF).contains(&c) {
            (1u32, c & 0x1F, 0x80u32)
        } else if (0xE0..=0xEF).contains(&c) {
            (2, c & 0x0F, 0x800)
        } else if (0xF0..=0xF4).contains(&c) {
            (3, c & 0x07, 0x10000)
        } else {
            return false;
        };
        if n - i <= k {
            return false;
        }
        for j in 1..=k {
            let b = s[(i + j) as usize] as u32;
            if b & 0xC0 != 0x80 {
                return false;
            }
            cp = (cp << 6) | (b & 0x3F);
        }
        if cp < min || cp > 0x10FFFF || (0xD800..=0xDFFF).contains(&cp) {
            return false;
        }
        i += k + 1;
    }
    true
}

pub struct WasmInstance<'a> {
    err: String,
    import_err: String,
    bytes: Vec<u8>,
    types: Vec<TypeInfo>,
    tbytes: Vec<u8>,
    imports: Vec<Import>,
    nimports_all: u32,
    funcs: Vec<Func>,
    nimports: u32,
    defined: u32,
    globals: Vec<Global>,
    exports: Vec<Export>,
    data: Vec<DataSeg>,
    datacount: u32,
    has_datacount: bool,
    seen_code: bool,
    seen_data: bool,
    elems: Vec<Elem>,
    eitems: Vec<u32>,
    has_mem: bool,
    mem_has_max: bool,
    mem_exported: bool,
    mem_min: u32,
    mem_max: u32,
    has_table: bool,
    table_size: u32,
    table: Vec<u32>,
    start: u32,
    code: Vec<u32>,
    max_memory: usize,
    host: Option<Arc<dyn WasmHost>>,
    fuel: Option<&'a mut i64>,
    own_fuel: i64,
    mem: Vec<u8>,
    mem_size: u64,
    pages: u32,
    max_pages: u32,
    stack: Vec<Val>,
    frames: Vec<Frame>,
    busy: bool,
    // per-compile scratch (cleared in setup, mirroring the C++ temporaries)
    vals: Vec<u8>,
    ctrls: Vec<Ctrl>,
    ltypes: Vec<u8>,
    cur_nlocals: u32,
    compiled: u32,
    n_loop: u32,
    n_call: u32,
    n_call_indirect: u32,
    n_grow: u32,
    n_bulk: u32,
    code_bytes: u64,
    total_locals: u64,
}

type M<'a> = WasmInstance<'a>;

impl<'a> WasmInstance<'a> {
    fn fuel(&mut self) -> &mut i64 {
        if self.fuel.is_some() {
            self.fuel.as_mut().unwrap()
        } else {
            &mut self.own_fuel
        }
    }
    fn fail<T>(&self, msg: impl Into<String>) -> Result<T, String> {
        Err(msg.into())
    }
    fn charge(&mut self, n: i64) -> Result<(), String> {
        if *self.fuel() <= 0 {
            return Err("the tool ran too long".to_string());
        }
        *self.fuel() -= n;
        if *self.fuel() <= 0 {
            return Err("the tool ran too long".to_string());
        }
        Ok(())
    }
    fn name(&self, r: &mut Rd) -> Result<(u32, u32), String> {
        let len = r.u32()?;
        let off = r.pos as u32;
        let p = r.take(len)?;
        if !utf8_ok(p) {
            return Err("malformed UTF-8 encoding".to_string());
        }
        Ok((off, len))
    }
    fn valtype(&self, r: &mut Rd) -> Result<u8, String> {
        let t = r.u8()?;
        if (WASM_F64..=WASM_I32).contains(&t) {
            return Ok(t);
        }
        if t == 0x7B {
            return Err("SIMD is not supported".to_string());
        }
        if matches!(t, 0x70 | 0x6F | 0x63 | 0x64) {
            return Err("reference types are not supported".to_string());
        }
        Err("invalid value type".to_string())
    }
    fn const_expr(&self, r: &mut Rd, typ: u8) -> Result<Val, String> {
        let op = r.u8()?;
        let mut v = Val(0);
        let t = match op {
            0x41 => {
                v = Val::from_i32(r.leb(32, true)? as u32 as i32);
                WASM_I32
            }
            0x42 => {
                v = Val::from_i64(r.leb(64, true)? as i64);
                WASM_I64
            }
            0x43 => {
                let b = r.take(4)?;
                v = Val::from_u32(u32::from_le_bytes([b[0], b[1], b[2], b[3]]));
                WASM_F32
            }
            0x44 => {
                let b = r.take(8)?;
                v = Val::from_u64(u64::from_le_bytes([b[0], b[1], b[2], b[3], b[4], b[5], b[6], b[7]]));
                WASM_F64
            }
            0x23 => return Err("unknown global".to_string()),
            _ => return Err("constant expression required".to_string()),
        };
        if r.u8()? != 0x0B {
            return Err("constant expression required".to_string());
        }
        if t != typ {
            return Err("type mismatch".to_string());
        }
        Ok(v)
    }
    fn limits(&self, r: &mut Rd, cap: u32, is_mem: bool) -> Result<(u32, u32, bool), String> {
        let flags = r.u8()?;
        if flags > 1 {
            if is_mem && (flags & 4) != 0 {
                return Err("memory64 is not supported".to_string());
            }
            if is_mem && (flags & 2) != 0 {
                return Err("shared memory is not supported".to_string());
            }
            return Err("invalid limits".to_string());
        }
        let min = r.u32()?;
        let has_max = flags & 1 != 0;
        let max = if has_max { r.u32()? } else { 0 };
        if min > cap {
            return Err(if is_mem { "memory size must be at most 65536 pages".to_string() } else { "table too large".to_string() });
        }
        if is_mem && has_max && max > cap {
            return Err("memory size must be at most 65536 pages".to_string());
        }
        if has_max && max < min {
            return Err("size minimum must not be greater than maximum".to_string());
        }
        Ok((min, max, has_max))
    }
    fn host_lookup(&self, im: &Import, typ: u32) -> i32 {
        let modb = &self.bytes[im.moff as usize..im.moff as usize + im.mlen as usize];
        let name = &self.bytes[im.noff as usize..im.noff as usize + im.nlen as usize];
        let t = &self.types[typ as usize];
        if !(im.mlen == 3 && modb == b"env" || im.mlen == 2 && modb == b"am") {
            return -1;
        }
        if t.np > 2 || t.nr > 1 {
            return -2;
        }
        let mut sig = String::new();
        for i in 0..t.np {
            sig.push(tchar(self.tbytes[(t.off + i) as usize]));
        }
        sig.push(':');
        for i in 0..t.nr {
            sig.push(tchar(self.tbytes[(t.off + t.np + i) as usize]));
        }
        for (i, (n, s)) in HOST_FNS.iter().enumerate() {
            if n.as_bytes() == name {
                return if *s == sig { i as i32 } else { -2 };
            }
        }
        -1
    }
    fn import_error(&mut self, im: &Import, what: &str) {
        if !self.import_err.is_empty() {
            return;
        }
        let m = clip_len(&self.bytes[im.moff as usize..], im.mlen);
        let n = clip_len(&self.bytes[im.noff as usize..], im.nlen);
        self.import_err = format!("{what}: {m}.{n}");
    }

    fn sec_type(&mut self, r: &mut Rd) -> Result<(), String> {
        let n = r.count(MAX_TYPES, "types")?;
        self.types = vec![TypeInfo::default(); n as usize];
        self.tbytes = vec![0u8; r.remaining() as usize];
        let mut used = 0u32;
        for i in 0..n {
            let form = r.u8()?;
            if matches!(form, 0x4E | 0x4F | 0x50 | 0x5E | 0x5F) {
                return Err("GC is not supported".to_string());
            }
            if form != 0x60 {
                return Err("invalid function type".to_string());
            }
            let off = used;
            let np = r.count(MAX_PARAMS, "parameters")?;
            for _ in 0..np {
                self.tbytes[used as usize] = self.valtype(r)?;
                used += 1;
            }
            let nr = r.count(MAX_PARAMS, "results")?;
            for _ in 0..nr {
                self.tbytes[used as usize] = self.valtype(r)?;
                used += 1;
            }
            let mut hash: u32 = 2166136261u32 ^ np;
            for j in 0..(np + nr) {
                hash = (hash ^ self.tbytes[(off + j) as usize] as u32).wrapping_mul(16777619);
            }
            let mut canon = i;
            for k in 0..i {
                let o = self.types[k as usize];
                if o.hash == hash
                    && o.np == np
                    && o.nr == nr
                    && (np + nr == 0
                        || self.tbytes[o.off as usize..o.off as usize + (np + nr) as usize]
                            == self.tbytes[off as usize..off as usize + (np + nr) as usize])
                {
                    canon = k;
                    break;
                }
            }
            self.types[i as usize] = TypeInfo { np, nr, off, canon, hash };
        }
        Ok(())
    }

    fn sec_import(&mut self, r: &mut Rd) -> Result<(), String> {
        let n = r.count(MAX_IMPORTS, "imports")?;
        self.imports = vec![Import::default(); n as usize];
        self.funcs = vec![Func::default(); n as usize];
        let mut bad = false;
        for i in 0..n {
            let (moff, mlen) = self.name(r)?;
            let (noff, nlen) = self.name(r)?;
            let im = Import { moff, mlen, noff, nlen };
            self.imports[i as usize] = im;
            self.nimports_all = i + 1;
            let kind = r.u8()?;
            match kind {
                0 => {
                    let ti = r.u32()?;
                    if ti as usize >= self.types.len() {
                        return Err("unknown type".to_string());
                    }
                    let h = self.host_lookup(&im, ti);
                    if h < 0 {
                        let what = if h == -1 { "unknown import" } else { "wrong import type" };
                        self.import_error(&im, what);
                    }
                    let t = self.types[ti as usize];
                    self.funcs[self.nimports as usize] = Func {
                        typ: ti,
                        np: t.np,
                        nr: t.nr,
                        code: 0,
                        nlocals: 0,
                        frame: 0,
                        host: if h < 0 { 0 } else { h },
                    };
                    self.nimports += 1;
                }
                1 => {
                    let rt = r.u8()?;
                    if rt != 0x70 && rt != 0x6F {
                        return Err("invalid reference type".to_string());
                    }
                    let _ = self.limits(r, NONE, false)?;
                    bad = true;
                    self.import_error(&im, "unknown import");
                }
                2 => {
                    let _ = self.limits(r, 65536, true)?;
                    bad = true;
                    self.import_error(&im, "unknown import");
                }
                3 => {
                    self.valtype(r)?;
                    let mutable = r.u8()?;
                    if mutable > 1 {
                        return Err("invalid mutability".to_string());
                    }
                    bad = true;
                    self.import_error(&im, "unknown import");
                }
                4 => return Err("exceptions are not supported".to_string()),
                _ => return Err("invalid import kind".to_string()),
            }
        }
        if bad {
            return Err(self.import_err.clone());
        }
        Ok(())
    }

    fn sec_func(&mut self, r: &mut Rd) -> Result<(), String> {
        let n = r.count(MAX_FUNCS, "functions")?;
        if n as u64 + self.nimports as u64 > MAX_FUNCS as u64 {
            return Err("too many functions".to_string());
        }
        self.funcs.resize((self.nimports + n + 1) as usize, Func::default());
        for _ in 0..n {
            let ty = r.u32()?;
            if ty as usize >= self.types.len() {
                return Err("unknown type".to_string());
            }
            let t = self.types[ty as usize];
            let at = self.nimports as usize + self.defined as usize;
            self.funcs[at] = Func { typ: ty, np: t.np, nr: t.nr, code: 0, nlocals: 0, frame: 0, host: -1 };
            self.defined += 1;
        }
        // nfuncs tracks imports + defined
        Ok(())
    }

    fn nfuncs_total(&self) -> u32 {
        self.nimports + self.defined
    }

    fn sec_table(&mut self, r: &mut Rd) -> Result<(), String> {
        let n = r.u32()?;
        if n > 1 {
            return Err("multiple tables are not supported".to_string());
        }
        if n == 0 {
            return Ok(());
        }
        let rt = r.u8()?;
        if rt == 0x6F {
            return Err("reference types are not supported".to_string());
        }
        if rt != 0x70 {
            return Err("invalid reference type".to_string());
        }
        let (min, _, _) = self.limits(r, MAX_TABLE, false)?;
        self.table_size = min;
        self.has_table = true;
        Ok(())
    }

    fn sec_mem(&mut self, r: &mut Rd) -> Result<(), String> {
        let n = r.u32()?;
        if n > 1 {
            return Err("multiple memories are not supported".to_string());
        }
        if n == 0 {
            return Ok(());
        }
        let (min, max, has_max) = self.limits(r, 65536, true)?;
        self.mem_min = min;
        self.mem_max = max;
        self.mem_has_max = has_max;
        self.has_mem = true;
        Ok(())
    }

    fn sec_global(&mut self, r: &mut Rd) -> Result<(), String> {
        let n = r.count(MAX_GLOBALS, "globals")?;
        self.globals = vec![Global::default(); n as usize];
        for i in 0..n {
            let typ = self.valtype(r)?;
            let mutable = r.u8()?;
            if mutable > 1 {
                return Err("invalid mutability".to_string());
            }
            let v = self.const_expr(r, typ)?;
            self.globals[i as usize] = Global { typ, mut_: mutable, v };
        }
        Ok(())
    }

    fn sec_export(&mut self, r: &mut Rd) -> Result<(), String> {
        let n = r.count(MAX_EXPORTS, "exports")?;
        self.exports = vec![Export::default(); n as usize];
        for i in 0..n {
            let (off, len) = self.name(r)?;
            let kind = r.u8()?;
            let index = r.u32()?;
            let mut hash: u32 = 2166136261;
            for &b in &self.bytes[off as usize..off as usize + len as usize] {
                hash = (hash ^ b as u32).wrapping_mul(16777619);
            }
            for j in 0..i {
                let o = &self.exports[j as usize];
                if o.hash == hash && o.len == len && (len == 0 || self.bytes[o.off as usize..o.off as usize + len as usize] == self.bytes[off as usize..off as usize + len as usize]) {
                    return Err("duplicate export name".to_string());
                }
            }
            match kind {
                0 => {
                    if index >= self.nfuncs_total() {
                        return Err("unknown function".to_string());
                    }
                }
                1 => {
                    if index >= self.has_table as u32 {
                        return Err("unknown table".to_string());
                    }
                }
                2 => {
                    if index >= self.has_mem as u32 {
                        return Err("unknown memory".to_string());
                    }
                    if len == 6 && &self.bytes[off as usize..off as usize + 6] == b"memory" {
                        self.mem_exported = true;
                    }
                }
                3 => {
                    if index as usize >= self.globals.len() {
                        return Err("unknown global".to_string());
                    }
                }
                4 => return Err("exceptions are not supported".to_string()),
                _ => return Err("invalid export kind".to_string()),
            }
            self.exports[i as usize] = Export { off, len, kind, index, hash };
        }
        Ok(())
    }

    fn sec_start(&mut self, r: &mut Rd) -> Result<(), String> {
        let f = r.u32()?;
        if f >= self.nfuncs_total() {
            return Err("unknown function".to_string());
        }
        let func = self.funcs[f as usize];
        if func.np != 0 || func.nr != 0 {
            return Err("start function must have no parameters or results".to_string());
        }
        self.start = f;
        Ok(())
    }

    fn sec_elem(&mut self, r: &mut Rd) -> Result<(), String> {
        let n = r.count(MAX_SEGMENTS, "element segments")?;
        self.elems = Vec::new();
        self.eitems = Vec::new();
        for _ in 0..n {
            let flags = r.u32()?;
            if flags > 7 {
                return Err("invalid element segment".to_string());
            }
            let active = (flags & 1) == 0;
            let exprs = (flags & 4) != 0;
            if active && (flags & 2) != 0 && r.u32()? != 0 {
                return Err("unknown table".to_string());
            }
            let mut offset = 0u32;
            if active {
                if !self.has_table {
                    return Err("unknown table".to_string());
                }
                offset = self.const_expr(r, WASM_I32)?.u32();
            }
            if flags & 3 != 0 {
                let k = r.u8()?;
                if exprs {
                    if k != 0x70 {
                        return Err("invalid element kind".to_string());
                    }
                } else if k != 0x00 {
                    return Err("invalid element kind".to_string());
                }
            }
            let cnt = r.count(NONE, "elements")?;
            let first = self.eitems.len() as u32;
            if active {
                if self.eitems.len() as u64 + cnt as u64 > MAX_CODE as u64 {
                    return Err("too many elements".to_string());
                }
                self.elems.push(Elem { offset, count: cnt, first });
            }
            for _ in 0..cnt {
                let item: u32;
                if exprs {
                    let op = r.u8()?;
                    if op == 0xD2 {
                        let it = r.u32()?;
                        if it >= self.nfuncs_total() {
                            return Err("unknown function".to_string());
                        }
                        item = it + 1;
                    } else if op == 0xD0 {
                        if r.u8()? != 0x70 {
                            return Err("type mismatch".to_string());
                        }
                        item = 0;
                    } else {
                        return Err("constant expression required".to_string());
                    }
                    if r.u8()? != 0x0B {
                        return Err("constant expression required".to_string());
                    }
                } else {
                    let it = r.u32()?;
                    if it >= self.nfuncs_total() {
                        return Err("unknown function".to_string());
                    }
                    item = it + 1;
                }
                if active {
                    self.eitems.push(item);
                }
            }
        }
        Ok(())
    }

    fn sec_datacount(&mut self, r: &mut Rd) -> Result<(), String> {
        self.datacount = r.u32()?;
        if self.datacount > MAX_SEGMENTS {
            return Err("too many data segments".to_string());
        }
        self.has_datacount = true;
        Ok(())
    }

    fn sec_data(&mut self, r: &mut Rd) -> Result<(), String> {
        let n = r.count(MAX_SEGMENTS, "data segments")?;
        if self.has_datacount && n != self.datacount {
            return Err("data count and data section have inconsistent lengths".to_string());
        }
        self.seen_data = true;
        self.data = vec![DataSeg::default(); n as usize];
        for i in 0..n as usize {
            let flags = r.u32()?;
            if flags > 2 {
                return Err("invalid data segment".to_string());
            }
            if flags == 2 && r.u32()? != 0 {
                return Err("multiple memories are not supported".to_string());
            }
            let active = flags != 1;
            let mut d = DataSeg { active, ..Default::default() };
            if active {
                if !self.has_mem {
                    return Err("unknown memory".to_string());
                }
                d.offset = self.const_expr(r, WASM_I32)?.u32();
            }
            d.len = r.u32()?;
            let data_start = r.pos as u32;
            let _p = r.take(d.len)?;
            d.off = data_start;
            self.data[i] = d;
        }
        Ok(())
    }

    fn parse(&mut self) -> Result<(), String> {
        const RANK: [i32; 13] = [0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 11, 12, 10];
        const MAGIC: [u8; 8] = [0, b'a', b's', b'm', 1, 0, 0, 0];
        if self.bytes.len() < 8 || self.bytes[..4] != MAGIC[..4] {
            return Err("not a WebAssembly module".to_string());
        }
        if self.bytes[4..8] != MAGIC[4..8] {
            return Err("unsupported WebAssembly version".to_string());
        }
        // Rd borrows a local clone so section methods can take &mut self
        // (offsets are absolute indices into the module bytes).
        let owned = self.bytes.clone();
        let mut r = Rd { b: &owned, pos: 8, end: owned.len() };
        let mut last: i32 = 0;
        while r.pos < r.end {
            let id = r.u8()?;
            let size = r.u32()?;
            let sec_start = r.pos;
            let sec_end = sec_start + size as usize;
            if sec_end > r.end {
                return Err("unexpected end".to_string());
            }
            if id == 0 {
                let mut s = Rd { b: r.b, pos: sec_start, end: sec_end };
                let _ = self.name(&mut s);
                r.pos = sec_end;
                continue;
            }
            if id == 13 {
                return Err("exceptions are not supported".to_string());
            }
            if id > 12 {
                return Err("malformed section id".to_string());
            }
            if RANK[id as usize] <= last {
                return Err("unexpected section".to_string());
            }
            last = RANK[id as usize];
            {
                let mut s = Rd { b: r.b, pos: sec_start, end: sec_end };
                match id {
                    1 => self.sec_type(&mut s)?,
                    2 => self.sec_import(&mut s)?,
                    3 => self.sec_func(&mut s)?,
                    4 => self.sec_table(&mut s)?,
                    5 => self.sec_mem(&mut s)?,
                    6 => self.sec_global(&mut s)?,
                    7 => self.sec_export(&mut s)?,
                    8 => self.sec_start(&mut s)?,
                    9 => self.sec_elem(&mut s)?,
                    10 => self.sec_code(&mut s)?,
                    11 => self.sec_data(&mut s)?,
                    _ => self.sec_datacount(&mut s)?,
                }
                if s.pos != s.end {
                    return Err("section size mismatch".to_string());
                }
            }
            r.pos = sec_end;
        }
        if !self.seen_code && self.nfuncs_total() != self.nimports {
            return Err("function and code section have inconsistent lengths".to_string());
        }
        if self.has_datacount && !self.seen_data && self.datacount != 0 {
            return Err("data count and data section have inconsistent lengths".to_string());
        }
        if !self.import_err.is_empty() {
            return Err(self.import_err.clone());
        }
        Ok(())
    }

    fn setup(&mut self) -> Result<(), String> {
        let saved_bytes_len = self.bytes.len();
        let _ = saved_bytes_len;
        self.vals.clear();
        self.ctrls.clear();
        self.ltypes.clear();
        let mut limit = (self.max_memory / 65536) as u32;
        if limit > MAX_PAGES {
            limit = MAX_PAGES;
        }
        if self.has_mem {
            let mut max = if self.mem_has_max { self.mem_max } else { MAX_PAGES };
            if max > limit {
                max = limit;
            }
            if self.mem_min > max {
                return Err("memory too large".to_string());
            }
            self.max_pages = max;
            self.pages = self.mem_min;
            self.mem_size = self.pages as u64 * 65536;
            self.mem = vec![0u8; self.mem_size as usize];
        }
        self.table = vec![0u32; self.table_size as usize];
        for e in self.elems.clone() {
            if e.offset as u64 + e.count as u64 > self.table_size as u64 {
                return Err("out of bounds table access".to_string());
            }
            if e.count > 0 {
                self.table[e.offset as usize..e.offset as usize + e.count as usize]
                    .copy_from_slice(&self.eitems[e.first as usize..e.first as usize + e.count as usize]);
            }
            self.charge(e.count as i64 + 1)?;
        }
        for i in 0..self.data.len() {
            let d = self.data[i];
            if !d.active {
                continue;
            }
            if d.offset as u64 + d.len as u64 > self.mem_size {
                return Err("out of bounds memory access".to_string());
            }
            if d.len > 0 {
                self.mem[d.offset as usize..d.offset as usize + d.len as usize]
                    .copy_from_slice(&self.bytes[d.off as usize..d.off as usize + d.len as usize]);
            }
            self.data[i].dropped = true;
            self.charge((d.len >> 6) as i64 + 1)?;
        }
        self.frames = vec![Frame::default(); MAX_DEPTH];
        self.grow_stack(1024)?;
        Ok(())
    }

    fn grow_stack(&mut self, need: u64) -> Result<(), String> {
        let mut c = if self.stack.is_empty() { 1024u64 } else { self.stack.len() as u64 };
        if need > MAX_STACK as u64 {
            return Err("out of memory".to_string());
        }
        while c < need {
            c *= 2;
        }
        if c > MAX_STACK as u64 {
            c = MAX_STACK as u64;
        }
        if (c as usize) <= self.stack.len() {
            return Ok(());
        }
        self.stack.resize(c as usize, Val(0));
        Ok(())
    }

    fn refuel(&mut self, left: &mut i64) -> i32 {
        let f = *self.fuel();
        if f <= 0 || f + *left <= 0 {
            *self.fuel() = if f <= 0 { f } else { f + *left };
            *left = 0;
            return T_FUEL;
        }
        let real = f + *left;
        *left = 0;
        if self.host.as_ref().map(|h| h.stopped()).unwrap_or(false) {
            *self.fuel() = real;
            return T_STOP;
        }
        let take = real.min(POLL);
        *self.fuel() = real - take;
        *left = take;
        0
    }

    fn host_fn(&mut self, id: i32, a: &mut [Val]) -> i32 {
        match id {
            0 => a[0] = Val::from_f64(a[0].f64().sin()),
            1 => a[0] = Val::from_f64(a[0].f64().cos()),
            2 => a[0] = Val::from_f64(a[0].f64().tan()),
            3 => a[0] = Val::from_f64(a[0].f64().asin()),
            4 => a[0] = Val::from_f64(a[0].f64().acos()),
            5 => a[0] = Val::from_f64(a[0].f64().atan()),
            6 => {
                let v = a[0].f64().atan2(a[1].f64());
                a[0] = Val::from_f64(v);
            }
            7 => a[0] = Val::from_f64(a[0].f64().exp()),
            8 => a[0] = Val::from_f64(a[0].f64().ln()),
            9 => {
                let v = a[0].f64().powf(a[1].f64());
                a[0] = Val::from_f64(v);
            }
            10 => {
                let v = a[0].f64() % a[1].f64();
                a[0] = Val::from_f64(v);
            }
            11 => a[0] = Val::from_f32(a[0].f32().sin()),
            12 => a[0] = Val::from_f32(a[0].f32().cos()),
            13 => a[0] = Val::from_f32(a[0].f32().tan()),
            14 => {
                let v = a[0].f32().atan2(a[1].f32());
                a[0] = Val::from_f32(v);
            }
            15 => a[0] = Val::from_f32(a[0].f32().exp()),
            16 => a[0] = Val::from_f32(a[0].f32().ln()),
            17 => {
                let v = a[0].f32().powf(a[1].f32());
                a[0] = Val::from_f32(v);
            }
            18 => {
                let v = a[0].f32() % a[1].f32();
                a[0] = Val::from_f32(v);
            }
            H_PRINT => {
                let p = a[0].u32() as u64;
                let mut n = a[1].u32() as u64;
                if p + n > self.mem_size {
                    return T_MEM;
                }
                if n > MAX_PRINT as u64 {
                    n = MAX_PRINT as u64;
                }
                *self.fuel() -= (n >> 4) as i64;
                if n > 0 {
                    if let Some(h) = &self.host {
                        let text = self.mem[p as usize..(p + n) as usize].to_vec();
                        h.print(&text);
                    }
                }
            }
            _ => return T_UNREACHABLE,
        }
        0
    }

    fn grow_mem(&mut self, delta: u32) -> i32 {
        let pages = self.pages as u64 + delta as u64;
        if pages > self.max_pages as u64 {
            return -1;
        }
        if delta == 0 {
            return 0;
        }
        let size = pages * 65536;
        self.mem.resize(size as usize, 0);
        self.mem_size = size;
        self.pages = pages as u32;
        0
    }
}

pub fn clz32(x: u32) -> u32 {
    x.leading_zeros()
}
pub fn ctz32(x: u32) -> u32 {
    x.trailing_zeros()
}
pub fn pop32(x: u32) -> u32 {
    x.count_ones()
}
pub fn clz64(x: u64) -> u64 {
    x.leading_zeros() as u64
}
pub fn ctz64(x: u64) -> u64 {
    x.trailing_zeros() as u64
}
pub fn pop64(x: u64) -> u64 {
    x.count_ones() as u64
}
pub fn sar32(a: i32, n: u32) -> i32 {
    a >> (n & 31)
}
pub fn sar64(a: i64, n: u64) -> i64 {
    a >> (n & 63)
}
pub fn rotl32(x: u32, n: u32) -> u32 {
    x.rotate_left(n & 31)
}
pub fn rotr32(x: u32, n: u32) -> u32 {
    x.rotate_right(n & 31)
}
pub fn rotl64(x: u64, n: u64) -> u64 {
    x.rotate_left((n & 63) as u32)
}
pub fn rotr64(x: u64, n: u64) -> u64 {
    x.rotate_right((n & 63) as u32)
}

pub fn fmin32(a: f32, b: f32) -> f32 {
    if a.is_nan() || b.is_nan() {
        return a + b;
    }
    if a == 0.0 && b == 0.0 {
        return if a.is_sign_negative() { a } else { b };
    }
    if a < b {
        a
    } else {
        b
    }
}
pub fn fmax32(a: f32, b: f32) -> f32 {
    if a.is_nan() || b.is_nan() {
        return a + b;
    }
    if a == 0.0 && b == 0.0 {
        return if a.is_sign_negative() { b } else { a };
    }
    if a > b {
        a
    } else {
        b
    }
}
pub fn fmin64(a: f64, b: f64) -> f64 {
    if a.is_nan() || b.is_nan() {
        return a + b;
    }
    if a == 0.0 && b == 0.0 {
        return if a.is_sign_negative() { a } else { b };
    }
    if a < b {
        a
    } else {
        b
    }
}
pub fn fmax64(a: f64, b: f64) -> f64 {
    if a.is_nan() || b.is_nan() {
        return a + b;
    }
    if a == 0.0 && b == 0.0 {
        return if a.is_sign_negative() { b } else { a };
    }
    if a > b {
        a
    } else {
        b
    }
}

fn trunc_check(x: f64, lo: f64, hi: f64) -> i32 {
    if x.is_nan() {
        return T_CONV;
    }
    if !(x > lo && x < hi) {
        return T_OVERFLOW;
    }
    0
}

const LO_I32: f64 = -2147483649.0;
const HI_I32: f64 = 2147483648.0;
const HI_U32: f64 = 4294967296.0;
const LO_I64: f64 = -9223372036854777856.0;
const HI_I64: f64 = 9223372036854775808.0;
const HI_U64: f64 = 18446744073709551616.0;

pub fn sat_i32(x: f64) -> i32 {
    if x.is_nan() {
        0
    } else if x <= LO_I32 {
        i32::MIN
    } else if x >= HI_I32 {
        i32::MAX
    } else {
        x as i32
    }
}
pub fn sat_u32(x: f64) -> u32 {
    if x.is_nan() || x <= -1.0 {
        0
    } else if x >= HI_U32 {
        u32::MAX
    } else {
        x as u32
    }
}
pub fn sat_i64(x: f64) -> i64 {
    if x.is_nan() {
        0
    } else if x <= LO_I64 {
        i64::MIN
    } else if x >= HI_I64 {
        i64::MAX
    } else {
        x as i64
    }
}
pub fn sat_u64(x: f64) -> u64 {
    if x.is_nan() || x <= -1.0 {
        0
    } else if x >= HI_U64 {
        u64::MAX
    } else {
        x as u64
    }
}

// ---- validating compile to IR ------------------------------------------------

const SIG: &[(u16, u16, u8, u8, u8)] = &[
    (0x45, 0x45, WASM_I32, 0, WASM_I32),
    (0x46, 0x4F, WASM_I32, WASM_I32, WASM_I32),
    (0x50, 0x50, WASM_I64, 0, WASM_I32),
    (0x51, 0x5A, WASM_I64, WASM_I64, WASM_I32),
    (0x5B, 0x60, WASM_F32, WASM_F32, WASM_I32),
    (0x61, 0x66, WASM_F64, WASM_F64, WASM_I32),
    (0x67, 0x69, WASM_I32, 0, WASM_I32),
    (0x6A, 0x78, WASM_I32, WASM_I32, WASM_I32),
    (0x79, 0x7B, WASM_I64, 0, WASM_I64),
    (0x7C, 0x8A, WASM_I64, WASM_I64, WASM_I64),
    (0x8B, 0x91, WASM_F32, 0, WASM_F32),
    (0x92, 0x98, WASM_F32, WASM_F32, WASM_F32),
    (0x99, 0x9F, WASM_F64, 0, WASM_F64),
    (0xA0, 0xA6, WASM_F64, WASM_F64, WASM_F64),
    (0xA7, 0xA7, WASM_I64, 0, WASM_I32),
    (0xA8, 0xA9, WASM_F32, 0, WASM_I32),
    (0xAA, 0xAB, WASM_F64, 0, WASM_I32),
    (0xAC, 0xAD, WASM_I32, 0, WASM_I64),
    (0xAE, 0xAF, WASM_F32, 0, WASM_I64),
    (0xB0, 0xB1, WASM_F64, 0, WASM_I64),
    (0xB2, 0xB3, WASM_I32, 0, WASM_F32),
    (0xB4, 0xB5, WASM_I64, 0, WASM_F32),
    (0xB6, 0xB6, WASM_F64, 0, WASM_F32),
    (0xB7, 0xB8, WASM_I32, 0, WASM_F64),
    (0xB9, 0xBA, WASM_I64, 0, WASM_F64),
    (0xBB, 0xBB, WASM_F32, 0, WASM_F64),
    (0xBC, 0xBC, WASM_F32, 0, WASM_I32),
    (0xBD, 0xBD, WASM_F64, 0, WASM_I64),
    (0xBE, 0xBE, WASM_I32, 0, WASM_F32),
    (0xBF, 0xBF, WASM_I64, 0, WASM_F64),
    (0xC0, 0xC1, WASM_I32, 0, WASM_I32),
    (0xC2, 0xC4, WASM_I64, 0, WASM_I64),
    (0x100, 0x101, WASM_F32, 0, WASM_I32),
    (0x102, 0x103, WASM_F64, 0, WASM_I32),
    (0x104, 0x105, WASM_F32, 0, WASM_I64),
    (0x106, 0x107, WASM_F64, 0, WASM_I64),
];

const MEMT: [u8; 23] = [
    WASM_I32, WASM_I64, WASM_F32, WASM_F64, WASM_I32, WASM_I32, WASM_I32, WASM_I32, WASM_I64, WASM_I64, WASM_I64,
    WASM_I64, WASM_I64, WASM_I64, WASM_I32, WASM_I64, WASM_F32, WASM_F64, WASM_I32, WASM_I32, WASM_I64, WASM_I64,
    WASM_I64,
];
const MEMA: [u32; 23] = [2, 3, 2, 3, 0, 0, 1, 1, 0, 0, 1, 1, 2, 2, 2, 3, 2, 3, 0, 1, 0, 1, 2];

impl<'a> WasmInstance<'a> {
    fn emit(&mut self, w: u32) -> Result<(), String> {
        if self.code.len() as u64 + 1 > MAX_CODE as u64 {
            return Err("module too large".to_string());
        }
        self.code.push(w);
        Ok(())
    }
    fn top(&self) -> &Ctrl {
        self.ctrls.last().unwrap()
    }
    fn push_val(&mut self, t: u8) -> Result<(), String> {
        if self.vals.len() as u64 + 1 > MAX_CODE as u64 {
            return Err("function too large".to_string());
        }
        self.vals.push(t);
        Ok(())
    }
    fn pop_val(&mut self) -> Result<u8, String> {
        let height = self.top().height as usize;
        if self.vals.len() == height {
            if self.top().unreachable {
                return Ok(0);
            }
            return Err("type mismatch".to_string());
        }
        Ok(self.vals.pop().unwrap())
    }
    fn pope(&mut self, want: u8) -> Result<u8, String> {
        let t = self.pop_val()?;
        if t != 0 && want != 0 && t != want {
            return Err("type mismatch".to_string());
        }
        Ok(if t != 0 { t } else { want })
    }
    fn peek(&self, j: u32) -> Result<u8, String> {
        let c = self.top();
        if (j as u64) >= (self.vals.len() as u64).saturating_sub(c.height as u64) {
            if c.unreachable {
                return Ok(0);
            }
            return Err("type mismatch".to_string());
        }
        Ok(self.vals[self.vals.len() - 1 - j as usize])
    }
    fn mark_unreachable(&mut self) {
        let h = self.top().height as usize;
        self.vals.truncate(h);
        self.ctrls.last_mut().unwrap().unreachable = true;
    }
    fn push_ctrl(&mut self, kind: u8, pt_off: u32, np: u32, rt_off: u32, nr: u32) -> Result<(), String> {
        for i in (0..np).rev() {
            let want = self.tbytes[(pt_off + i) as usize];
            self.pope(want)?;
        }
        if self.ctrls.len() as u64 + 1 > MAX_NESTING as u64 {
            return Err("blocks nested too deeply".to_string());
        }
        let height = self.vals.len() as u32;
        let start = self.code.len() as u32;
        self.ctrls.push(Ctrl {
            pt_off,
            rt_off,
            np,
            nr,
            height,
            start,
            patch: NONE,
            els: NONE,
            kind,
            unreachable: false,
        });
        for i in 0..np {
            let t = self.tbytes[(pt_off + i) as usize];
            self.push_val(t)?;
        }
        Ok(())
    }
    fn pop_results(&mut self, c: &Ctrl) -> Result<(), String> {
        for i in (0..c.nr).rev() {
            let want = self.tbytes[(c.rt_off + i) as usize];
            self.pope(want)?;
        }
        if self.vals.len() as u32 != c.height {
            return Err("type mismatch".to_string());
        }
        Ok(())
    }
    fn label(&self, depth: u32) -> Result<(u32, u32, u32), String> {
        // returns (ctrl_index, types_off, types_count)
        if depth as usize >= self.ctrls.len() {
            return Err("unknown label".to_string());
        }
        let idx = self.ctrls.len() - 1 - depth as usize;
        let c = &self.ctrls[idx];
        if c.kind == 0x03 {
            Ok((idx as u32, c.pt_off, c.np))
        } else {
            Ok((idx as u32, c.rt_off, c.nr))
        }
    }
    fn target(&mut self, cidx: u32) -> Result<(), String> {
        let c = self.ctrls[cidx as usize].clone();
        if c.kind == 0x03 {
            self.emit(c.start)
        } else {
            self.emit(c.patch)?;
            let at = self.code.len() - 1;
            self.ctrls[cidx as usize].patch = at as u32;
            Ok(())
        }
    }
    fn emit_br(&mut self, cidx: u32, arity: u32, height: u32, jmp: u32, br: u32) -> Result<(), String> {
        let c = self.ctrls[cidx as usize].clone();
        if c.height + arity == height {
            self.emit(jmp)?;
            self.target(cidx)
        } else {
            self.emit(br)?;
            self.target(cidx)?;
            self.emit(self.cur_nlocals + c.height)?;
            self.emit(arity)
        }
    }
    fn blocktype(&mut self, r: &mut Rd) -> Result<(u32, u32, u32, u32), String> {
        // (pt_off, np, rt_off, nr)
        if r.pos >= r.end {
            return Err("unexpected end".to_string());
        }
        let b = r.b[r.pos];
        if b == 0x40 {
            r.pos += 1;
            return Ok((0, 0, 0, 0));
        }
        if (WASM_F64..=WASM_I32).contains(&b) {
            r.pos += 1;
            let idx = (WASM_I32 - b) as usize;
            let t = VT[idx];
            // C++ points rt at a static VT array; we allocate a scratch slot.
            let off = self.push_scratch_type(t);
            return Ok((0, 0, off, 1));
        }
        if b == 0x7B {
            return Err("SIMD is not supported".to_string());
        }
        // single-result shorthand needs a synthetic rt slot: use VT index encoding
        // handled by caller via rt_off pointing at a scratch area — instead
        // encode result type directly when np==0,nr==1 via rt_off=0xFFFFFF00|t.
        let x = r.leb(33, true)? as i64;
        if x < 0 {
            return Err("invalid block type".to_string());
        }
        if x as usize >= self.types.len() {
            return Err("unknown type".to_string());
        }
        let t = self.types[x as usize];
        Ok((t.off, t.np, t.off + t.np, t.nr))
    }
    fn numeric(&mut self, op: u32) -> Result<(), String> {
        for &(lo, hi, a, b, res) in SIG {
            if op >= lo as u32 && op <= hi as u32 {
                if b != 0 {
                    self.pope(b)?;
                }
                self.pope(a)?;
                self.push_val(res)?;
                self.emit(op)?;
                return Ok(());
            }
        }
        Err(format!("unknown instruction 0x{op:02x}"))
    }
    fn need_mem(&self) -> Result<(), String> {
        if !self.has_mem {
            return Err("unknown memory".to_string());
        }
        Ok(())
    }
    fn zero_byte(&self, r: &mut Rd) -> Result<(), String> {
        if r.u8()? != 0 {
            return Err("multiple memories are not supported".to_string());
        }
        Ok(())
    }
    fn need_data(&self, seg: u32) -> Result<(), String> {
        if !self.has_datacount {
            return Err("data count section required".to_string());
        }
        if seg >= self.datacount {
            return Err("unknown data segment".to_string());
        }
        Ok(())
    }
    fn op_misc(&mut self, r: &mut Rd) -> Result<(), String> {
        let sub = r.u32()?;
        if sub <= 7 {
            return self.numeric(0x100 + sub);
        }
        match sub {
            8 => {
                let seg = r.u32()?;
                self.zero_byte(r)?;
                self.need_data(seg)?;
                self.need_mem()?;
                self.pope(WASM_I32)?;
                self.pope(WASM_I32)?;
                self.pope(WASM_I32)?;
                self.emit(0x108)?;
                self.emit(seg)?;
                self.n_bulk += 1;
            }
            9 => {
                let seg = r.u32()?;
                self.need_data(seg)?;
                self.emit(0x109)?;
                self.emit(seg)?;
                self.n_bulk += 1;
            }
            10 => {
                self.zero_byte(r)?;
                self.zero_byte(r)?;
                self.need_mem()?;
                self.pope(WASM_I32)?;
                self.pope(WASM_I32)?;
                self.pope(WASM_I32)?;
                self.emit(0x10A)?;
                self.n_bulk += 1;
            }
            11 => {
                self.zero_byte(r)?;
                self.need_mem()?;
                self.pope(WASM_I32)?;
                self.pope(WASM_I32)?;
                self.pope(WASM_I32)?;
                self.emit(0x10B)?;
                self.n_bulk += 1;
            }
            12..=17 => return Err("table instructions are not supported".to_string()),
            _ => return Err(format!("unknown instruction 0xfc {sub}")),
        }
        Ok(())
    }
    fn op(&mut self, r: &mut Rd, ft: &TypeInfo) -> Result<(), String> {
        let code = r.u8()?;
        match code {
            0x00 => {
                self.emit(0x00)?;
                self.mark_unreachable();
            }
            0x01 => {}
            0x02 | 0x03 | 0x04 => {
                let (pt_off, np, rt_off, nr) = self.blocktype(r)?;
                if code == 0x04 {
                    self.pope(WASM_I32)?;
                    self.emit(X_IF)?;
                    self.emit(NONE)?;
                }
                self.push_ctrl(code, pt_off, np, rt_off, nr)?;
                if code == 0x04 {
                    let at = self.code.len() - 1;
                    self.ctrls.last_mut().unwrap().els = at as u32;
                }
                if code == 0x03 {
                    self.n_loop += 1;
                }
            }
            0x05 => {
                let cidx = self.ctrls.len() - 1;
                let c = self.ctrls[cidx].clone();
                if c.kind != 0x04 {
                    return Err("else without if".to_string());
                }
                self.pop_results(&c)?;
                self.emit(X_JMP)?;
                self.emit(c.patch)?;
                let at = self.code.len() - 1;
                self.ctrls[cidx].patch = at as u32;
                self.code[c.els as usize] = self.code.len() as u32;
                self.ctrls[cidx].els = NONE;
                self.ctrls[cidx].kind = 0x05;
                self.ctrls[cidx].unreachable = false;
                for i in 0..c.np {
                    let t = self.tbytes[(c.pt_off + i) as usize];
                    self.push_val(t)?;
                }
            }
            0x0B => {
                let cidx = self.ctrls.len() - 1;
                let c = self.ctrls[cidx].clone();
                self.pop_results(&c)?;
                self.ctrls.pop();
                if c.kind == 0x04 {
                    if c.np != c.nr || (c.np > 0 && self.tbytes[c.pt_off as usize..c.pt_off as usize + c.np as usize] != self.tbytes[c.rt_off as usize..c.rt_off as usize + c.nr as usize]) {
                        return Err("type mismatch".to_string());
                    }
                    self.code[c.els as usize] = self.code.len() as u32;
                }
                let mut x = c.patch;
                while x != NONE {
                    let y = self.code[x as usize];
                    self.code[x as usize] = self.code.len() as u32;
                    x = y;
                }
                if self.ctrls.is_empty() {
                    self.emit(X_RETURN)?;
                    return Ok(());
                }
                for i in 0..c.nr {
                    let t = self.tbytes[(c.rt_off + i) as usize];
                    self.push_val(t)?;
                }
            }
            0x0C => {
                let (cidx, lt_off, n) = self.label(r.u32()?)?;
                let h = self.vals.len() as u32;
                for i in (0..n).rev() {
                    let want = self.tbytes[(lt_off + i) as usize];
                    self.pope(want)?;
                }
                self.emit_br(cidx, n, h, X_JMP, X_BR)?;
                self.mark_unreachable();
            }
            0x0D => {
                let (cidx, lt_off, n) = self.label(r.u32()?)?;
                self.pope(WASM_I32)?;
                let h = self.vals.len() as u32;
                for i in (0..n).rev() {
                    let want = self.tbytes[(lt_off + i) as usize];
                    self.pope(want)?;
                }
                self.emit_br(cidx, n, h, X_BRIF_JMP, X_BRIF)?;
                for i in 0..n {
                    let t = self.tbytes[(lt_off + i) as usize];
                    self.push_val(t)?;
                }
            }
            0x0E => {
                let n = r.count(NONE, "branch targets")?;
                self.pope(WASM_I32)?;
                self.emit(X_BR_TABLE)?;
                self.emit(n)?;
                let mut arity = NONE;
                for _ in 0..=n {
                    let (cidx, lt_off, ln) = self.label(r.u32()?)?;
                    if arity == NONE {
                        arity = ln;
                    } else if ln != arity {
                        return Err("type mismatch".to_string());
                    }
                    for i in 0..ln {
                        let t = self.peek(i)?;
                        let want = self.tbytes[(lt_off + ln - 1 - i) as usize];
                        if t != 0 && t != want {
                            return Err("type mismatch".to_string());
                        }
                    }
                    self.target(cidx)?;
                    let c = self.ctrls[cidx as usize].clone();
                    self.emit(self.cur_nlocals + c.height)?;
                    self.emit(ln)?;
                }
                for _ in 0..arity {
                    self.pop_val()?;
                }
                self.mark_unreachable();
            }
            0x0F => {
                for i in (0..ft.nr).rev() {
                    let want = self.tbytes[(ft.off + ft.np + i) as usize];
                    self.pope(want)?;
                }
                self.emit(X_RETURN)?;
                self.mark_unreachable();
            }
            0x10 => {
                let x = r.u32()?;
                if x as usize >= self.funcs.len() || x >= self.nfuncs_total() {
                    return Err("unknown function".to_string());
                }
                let f = self.funcs[x as usize].clone();
                let pt_off = self.types[f.typ as usize].off;
                for i in (0..f.np).rev() {
                    let want = self.tbytes[(pt_off + i) as usize];
                    self.pope(want)?;
                }
                for i in 0..f.nr {
                    let t = self.tbytes[(pt_off + f.np + i) as usize];
                    self.push_val(t)?;
                }
                self.emit(X_CALL)?;
                self.emit(x)?;
                self.n_call += 1;
            }
            0x11 => {
                let x = r.u32()?;
                if x as usize >= self.types.len() {
                    return Err("unknown type".to_string());
                }
                if r.u32()? != 0 || !self.has_table {
                    return Err("unknown table".to_string());
                }
                let ty = self.types[x as usize];
                let pt_off = ty.off;
                self.pope(WASM_I32)?;
                for i in (0..ty.np).rev() {
                    let want = self.tbytes[(pt_off + i) as usize];
                    self.pope(want)?;
                }
                for i in 0..ty.nr {
                    let t = self.tbytes[(pt_off + ty.np + i) as usize];
                    self.push_val(t)?;
                }
                self.emit(X_CALL_INDIRECT)?;
                self.emit(ty.canon)?;
                self.n_call_indirect += 1;
            }
            0x1A => {
                self.pop_val()?;
                self.emit(X_DROP)?;
            }
            0x1B => {
                self.pope(WASM_I32)?;
                let t = self.pop_val()?;
                let t2 = self.pop_val()?;
                if t != 0 && t2 != 0 && t != t2 {
                    return Err("type mismatch".to_string());
                }
                self.push_val(if t != 0 { t } else { t2 })?;
                self.emit(X_SELECT)?;
            }
            0x1C => {
                if r.u32()? != 1 {
                    return Err("invalid result arity".to_string());
                }
                let t = self.valtype(r)?;
                self.pope(WASM_I32)?;
                self.pope(t)?;
                self.pope(t)?;
                self.push_val(t)?;
                self.emit(X_SELECT)?;
            }
            0x20 | 0x21 | 0x22 => {
                let x = r.u32()?;
                if x >= self.cur_nlocals {
                    return Err("unknown local".to_string());
                }
                let t = self.ltypes[x as usize];
                if code != 0x20 {
                    self.pope(t)?;
                }
                if code != 0x21 {
                    self.push_val(t)?;
                }
                self.emit(code as u32)?;
                self.emit(x)?;
            }
            0x23 | 0x24 => {
                let x = r.u32()?;
                if x as usize >= self.globals.len() {
                    return Err("unknown global".to_string());
                }
                let t = self.globals[x as usize].typ;
                if code == 0x24 {
                    if self.globals[x as usize].mut_ == 0 {
                        return Err("global is immutable".to_string());
                    }
                    self.pope(t)?;
                } else {
                    self.push_val(t)?;
                }
                self.emit(code as u32)?;
                self.emit(x)?;
            }
            0x28..=0x3E => {
                let k = (code - 0x28) as usize;
                self.need_mem()?;
                let align = r.u32()?;
                if align & 0x40 != 0 {
                    return Err("multiple memories are not supported".to_string());
                }
                if align > MEMA[k] {
                    return Err("alignment must not be larger than natural".to_string());
                }
                let offset = r.u32()?;
                if code < 0x36 {
                    self.pope(WASM_I32)?;
                    self.push_val(MEMT[k])?;
                } else {
                    self.pope(MEMT[k])?;
                    self.pope(WASM_I32)?;
                }
                self.emit(code as u32)?;
                self.emit(offset)?;
            }
            0x3F => {
                self.zero_byte(r)?;
                self.need_mem()?;
                self.push_val(WASM_I32)?;
                self.emit(code as u32)?;
            }
            0x40 => {
                self.zero_byte(r)?;
                self.need_mem()?;
                self.pope(WASM_I32)?;
                self.push_val(WASM_I32)?;
                self.emit(code as u32)?;
                self.n_grow += 1;
            }
            0x41 => {
                let v = r.leb(32, true)? as u32;
                self.emit(code as u32)?;
                self.emit(v)?;
                self.push_val(WASM_I32)?;
            }
            0x42 => {
                let v = r.leb(64, true)?;
                self.emit(code as u32)?;
                self.emit(v as u32)?;
                self.emit((v >> 32) as u32)?;
                self.push_val(WASM_I64)?;
            }
            0x43 => {
                let b = r.take(4)?;
                let v = u32::from_le_bytes([b[0], b[1], b[2], b[3]]);
                self.emit(code as u32)?;
                self.emit(v)?;
                self.push_val(WASM_F32)?;
            }
            0x44 => {
                let b = r.take(8)?;
                let v = u64::from_le_bytes([b[0], b[1], b[2], b[3], b[4], b[5], b[6], b[7]]);
                self.emit(code as u32)?;
                self.emit(v as u32)?;
                self.emit((v >> 32) as u32)?;
                self.push_val(WASM_F64)?;
            }
            0xFC => self.op_misc(r)?,
            0xFD => return Err("SIMD is not supported".to_string()),
            0xFE => return Err("threads are not supported".to_string()),
            0xFB => return Err("GC is not supported".to_string()),
            0x06 | 0x07 | 0x08 | 0x09 | 0x0A | 0x18 | 0x19 | 0x1F => {
                return Err("exceptions are not supported".to_string())
            }
            0x12 | 0x13 | 0x15 => return Err("tail calls are not supported".to_string()),
            0x14 => return Err("function references are not supported".to_string()),
            0x25 | 0x26 | 0xD0..=0xD6 => {
                return Err("reference types are not supported".to_string())
            }
            _ => {
                if (0x45..=0xC4).contains(&code) {
                    self.numeric(code as u32)?;
                } else {
                    return Err(format!("unknown instruction 0x{code:02x}"));
                }
            }
        }
        Ok(())
    }

    fn push_scratch_type(&mut self, t: u8) -> u32 {
        // Reserve a scratch slot at the end of tbytes for single-result blocktypes.
        self.tbytes.push(t);
        (self.tbytes.len() - 1) as u32
    }

    fn compile_func(&mut self, fi: u32, r: &mut Rd) -> Result<(), String> {
        let f = self.funcs[fi as usize].clone();
        let t = self.types[f.typ as usize].clone();
        if self.ltypes.is_empty() {
            self.ltypes = vec![0u8; (MAX_LOCALS + MAX_PARAMS) as usize];
        }
        for i in 0..t.np as usize {
            self.ltypes[i] = self.tbytes[(t.off as usize) + i];
        }
        let mut nl = t.np;
        let groups = r.count(MAX_LOCALS, "locals")?;
        for _ in 0..groups {
            let c = r.u32()?;
            let vt = self.valtype(r)?;
            if nl as u64 + c as u64 > MAX_LOCALS as u64 || {
                self.total_locals += c as u64;
                self.total_locals > MAX_CODE as u64
            } {
                return Err("too many locals".to_string());
            }
            for j in 0..c as usize {
                self.ltypes[(nl as usize) + j] = vt;
            }
            nl += c;
        }
        self.cur_nlocals = nl;
        self.funcs[fi as usize].nlocals = nl;
        self.funcs[fi as usize].code = self.code.len() as u32;
        self.vals.clear();
        self.ctrls.clear();
        let mut maxh = 0u32;
        self.push_ctrl(0x02, 0, 0, t.off + t.np, t.nr)?;
        while !self.ctrls.is_empty() {
            self.op(r, &t)?;
            if self.vals.len() as u32 > maxh {
                maxh = self.vals.len() as u32;
            }
        }
        if nl as u64 + maxh as u64 > MAX_STACK as u64 {
            return Err("function too large".to_string());
        }
        self.funcs[fi as usize].frame = nl + maxh;
        Ok(())
    }

    fn sec_code(&mut self, r: &mut Rd) -> Result<(), String> {
        let n = r.u32()?;
        if n != self.nfuncs_total() - self.nimports {
            return Err("function and code section have inconsistent lengths".to_string());
        }
        self.seen_code = true;
        for i in 0..n {
            let size = r.u32()?;
            let start = r.pos;
            let end = start + size as usize;
            if end > r.end {
                return Err("unexpected end".to_string());
            }
            self.code_bytes += size as u64;
            {
                let mut b = Rd { b: r.b, pos: start, end };
                self.compile_func(self.nimports + i, &mut b)?;
                if b.pos != b.end {
                    return Err("section size mismatch".to_string());
                }
            }
            r.pos = end;
            self.compiled += 1;
        }
        Ok(())
    }

    fn exec(&mut self, entry: u32) -> i32 {
        let f0 = self.funcs[entry as usize].clone();
        if f0.frame as usize > self.stack.len() {
            if self.grow_stack(f0.frame as u64).is_err() {
                return T_STACK;
            }
        }
        let mut fp: usize = 0;
        if f0.nlocals > f0.np {
            for i in f0.np as usize..f0.nlocals as usize {
                self.stack[i] = Val(0);
            }
        }
        let mut sp: usize = f0.nlocals as usize;
        let mut pc: usize = f0.code as usize;
        let mut depth: usize = 0;
        let mut cur: u32 = entry;
        let mut f = f0;
        let mut left: i64 = 0;
        let mut trap: i32 = 0;
        'exec: loop {
            left -= 1;
            if left < 0 {
                trap = self.refuel(&mut left);
                if trap != 0 {
                    break;
                }
            }
            let op = self.code[pc];
            pc += 1;
            match op {
                0x00 => {
                    trap = T_UNREACHABLE;
                    break;
                }
                x if x == X_JMP => {
                    pc = self.code[pc] as usize;
                }
                x if x == X_BR => {
                    let (tgt, off, arity) = (self.code[pc] as usize, self.code[pc + 1] as usize, self.code[pc + 2] as usize);
                    pc = tgt;
                    let d = fp + off;
                    if arity > 0 && d != sp - arity {
                        self.stack.copy_within(sp - arity..sp, d);
                    }
                    left -= (arity >> 3) as i64;
                    sp = d + arity;
                }
                x if x == X_BRIF_JMP => {
                    sp -= 1;
                    if self.stack[sp].u32() != 0 {
                        pc = self.code[pc] as usize;
                    } else {
                        pc += 1;
                    }
                }
                x if x == X_BRIF => {
                    sp -= 1;
                    if self.stack[sp].u32() != 0 {
                        let (tgt, off, arity) = (self.code[pc] as usize, self.code[pc + 1] as usize, self.code[pc + 2] as usize);
                        let d = fp + off;
                        if arity > 0 && d != sp - arity {
                            self.stack.copy_within(sp - arity..sp, d);
                        }
                        left -= (arity >> 3) as i64;
                        sp = d + arity;
                        pc = tgt;
                    } else {
                        pc += 3;
                    }
                }
                x if x == X_BR_TABLE => {
                    let n = self.code[pc] as usize;
                    sp -= 1;
                    let mut i = self.stack[sp].u32() as usize;
                    if i > n {
                        i = n;
                    }
                    let base = pc + 1 + 3 * i;
                    let (tgt, off, arity) = (self.code[base] as usize, self.code[base + 1] as usize, self.code[base + 2] as usize);
                    let d = fp + off;
                    if arity > 0 && d != sp - arity {
                        self.stack.copy_within(sp - arity..sp, d);
                    }
                    left -= (arity >> 3) as i64;
                    sp = d + arity;
                    pc = tgt;
                }
                x if x == X_IF => {
                    sp -= 1;
                    if self.stack[sp].u32() != 0 {
                        pc += 1;
                    } else {
                        pc = self.code[pc] as usize;
                    }
                }
                x if x == X_RETURN => {
                    let nr = f.nr as usize;
                    if nr > 0 && fp != sp - nr {
                        self.stack.copy_within(sp - nr..sp, fp);
                    }
                    left -= (nr >> 3) as i64;
                    sp = fp + nr;
                    if depth == 0 {
                        break;
                    }
                    depth -= 1;
                    let fr = self.frames[depth];
                    cur = fr.func;
                    f = self.funcs[cur as usize].clone();
                    pc = fr.pc as usize;
                    fp = fr.fp as usize;
                }
                x if x == X_CALL || x == X_CALL_INDIRECT => {
                    let callee: u32;
                    if x == X_CALL {
                        callee = self.code[pc];
                        pc += 1;
                    } else {
                        let want = self.code[pc];
                        pc += 1;
                        sp -= 1;
                        let i = self.stack[sp].u32() as usize;
                        if i >= self.table_size as usize {
                            trap = T_UNDEF;
                            break;
                        }
                        let e = self.table[i];
                        if e == 0 {
                            trap = T_UNINIT;
                            break;
                        }
                        callee = e - 1;
                        if self.types[self.funcs[callee as usize].typ as usize].canon != want {
                            trap = T_SIG;
                            break;
                        }
                    }
                    let g = self.funcs[callee as usize].clone();
                    let nfp = sp - g.np as usize;
                    if g.host >= 0 {
                        let mut args: Vec<Val> = self.stack[nfp..nfp + g.np as usize].to_vec();
                        trap = self.host_fn(g.host, &mut args);
                        if trap != 0 {
                            break;
                        }
                        sp = nfp;
                        for j in 0..g.nr as usize {
                            self.stack[sp] = args[j];
                            sp += 1;
                        }
                        continue 'exec;
                    }
                    if depth + 1 >= MAX_DEPTH {
                        trap = T_STACK;
                        break;
                    }
                    let need = (nfp as u64) + g.frame as u64;
                    if need as usize > self.stack.len() {
                        if self.grow_stack(need).is_err() {
                            trap = T_STACK;
                            break;
                        }
                    }
                    self.frames[depth] = Frame { func: cur, pc: pc as u32, fp: fp as u32 };
                    depth += 1;
                    if g.nlocals > g.np {
                        for i in g.np as usize..g.nlocals as usize {
                            self.stack[nfp + i] = Val(0);
                        }
                        left -= ((g.nlocals - g.np) >> 3) as i64;
                    }
                    fp = nfp;
                    sp = nfp + g.nlocals as usize;
                    f = g;
                    cur = callee;
                    pc = f.code as usize;
                }
                x if x == X_DROP => {
                    sp -= 1;
                }
                x if x == X_SELECT => {
                    let _ = x;
                    sp -= 2;
                    // stacked [v1, v2, cond] -> sp points at v2; cond false picks v2.
                    if self.stack[sp + 1].u32() == 0 {
                        let v2 = self.stack[sp];
                        self.stack[sp - 1] = v2;
                    }
                }
                0x20 => {
                    let idx = self.code[pc] as usize;
                    pc += 1;
                    let v = self.stack[fp + idx];
                    self.stack[sp] = v;
                    sp += 1;
                }
                0x21 => {
                    let idx = self.code[pc] as usize;
                    pc += 1;
                    sp -= 1;
                    self.stack[fp + idx] = self.stack[sp];
                }
                0x22 => {
                    let idx = self.code[pc] as usize;
                    pc += 1;
                    self.stack[fp + idx] = self.stack[sp - 1];
                }
                0x23 => {
                    let idx = self.code[pc] as usize;
                    pc += 1;
                    let v = self.globals[idx].v;
                    self.stack[sp] = v;
                    sp += 1;
                }
                0x24 => {
                    let idx = self.code[pc] as usize;
                    pc += 1;
                    sp -= 1;
                    self.globals[idx].v = self.stack[sp];
                }
                0x28..=0x3E => {
                    if op < 0x36 {
                        // loads
                        let ea = self.stack[sp - 1].u32() as u64 + self.code[pc] as u64;
                        pc += 1;
                        let n = mem_size_of(op);
                        if ea + n > self.mem_size {
                            trap = T_MEM;
                            break;
                        }
                        let v = load_mem(&self.mem, ea as usize, op);
                        self.stack[sp - 1] = v;
                    } else {
                        let ea = self.stack[sp - 2].u32() as u64 + self.code[pc] as u64;
                        pc += 1;
                        let n = mem_size_of(op);
                        if ea + n > self.mem_size {
                            trap = T_MEM;
                            break;
                        }
                        let val = self.stack[sp - 1];
                        store_mem(&mut self.mem, ea as usize, op, val);
                        sp -= 2;
                    }
                }
                0x3F => {
                    self.stack[sp] = Val::from_u32(self.pages);
                    sp += 1;
                }
                0x40 => {
                    let d = self.stack[sp - 1].u32();
                    let old = self.pages;
                    if self.grow_mem(d) == 0 {
                        self.stack[sp - 1] = Val::from_u32(old);
                        left -= (d as i64) << 10;
                    } else {
                        self.stack[sp - 1] = Val::from_i32(-1);
                    }
                }
                0x41 => {
                    self.stack[sp] = Val::from_u32(self.code[pc]);
                    pc += 1;
                    sp += 1;
                }
                0x42 => {
                    let v = (self.code[pc] as u64) | ((self.code[pc + 1] as u64) << 32);
                    pc += 2;
                    self.stack[sp] = Val(v);
                    sp += 1;
                }
                0x43 => {
                    self.stack[sp] = Val::from_u32(self.code[pc]);
                    pc += 1;
                    sp += 1;
                }
                0x44 => {
                    let v = (self.code[pc] as u64) | ((self.code[pc + 1] as u64) << 32);
                    pc += 2;
                    self.stack[sp] = Val(v);
                    sp += 1;
                }
                0x108 => {
                    let seg = self.code[pc] as usize;
                    pc += 1;
                    let n = self.stack[sp - 1].u32() as u64;
                    let s = self.stack[sp - 2].u32() as u64;
                    let t = self.stack[sp - 3].u32() as u64;
                    sp -= 3;
                    let dlen = if self.data[seg].dropped { 0 } else { self.data[seg].len as u64 };
                    if s + n > dlen || t + n > self.mem_size {
                        trap = T_MEM;
                        break;
                    }
                    if n > 0 {
                        let off = self.data[seg].off as usize;
                        let src: Vec<u8> = self.bytes[off + s as usize..off + (s + n) as usize].to_vec();
                        self.mem[t as usize..(t + n) as usize].copy_from_slice(&src);
                    }
                    left -= (n >> 6) as i64;
                }
                0x109 => {
                    let seg = self.code[pc] as usize;
                    pc += 1;
                    self.data[seg].dropped = true;
                }
                0x10A => {
                    let n = self.stack[sp - 1].u32() as u64;
                    let s = self.stack[sp - 2].u32() as u64;
                    let t = self.stack[sp - 3].u32() as u64;
                    sp -= 3;
                    if s + n > self.mem_size || t + n > self.mem_size {
                        trap = T_MEM;
                        break;
                    }
                    if n > 0 {
                        self.mem.copy_within(s as usize..(s + n) as usize, t as usize);
                    }
                    left -= (n >> 6) as i64;
                }
                0x10B => {
                    let n = self.stack[sp - 1].u32() as u64;
                    let v = self.stack[sp - 2].u32() as u8;
                    let t = self.stack[sp - 3].u32() as u64;
                    sp -= 3;
                    if t + n > self.mem_size {
                        trap = T_MEM;
                        break;
                    }
                    if n > 0 {
                        self.mem[t as usize..(t + n) as usize].fill(v);
                    }
                    left -= (n >> 6) as i64;
                }
                _ => match self.exec_numeric(op, &mut sp) {
                    Ok(()) => {}
                    Err(t) => {
                        trap = t;
                        break;
                    }
                },
            }
        }
        *self.fuel() += left;
        trap
    }

    fn exec_numeric(&mut self, op: u32, sp: &mut usize) -> Result<(), i32> {
        macro_rules! un {
            ($f:expr) => {{
                let v = $f;
                self.stack[*sp - 1] = v;
                return Ok(());
            }};
        }
        macro_rules! bin {
            ($f:expr) => {{
                *sp -= 1;
                let b = self.stack[*sp];
                let a = self.stack[*sp - 1];
                self.stack[*sp - 1] = $f(a, b);
                return Ok(());
            }};
        }
        match op {
            0x45 => un!(Val::from_u32((self.stack[*sp - 1].u32() == 0) as u32)),
            0x46..=0x4F => {
                let (a, b) = (self.stack[*sp - 2], self.stack[*sp - 1]);
                *sp -= 1;
                let r = match op {
                    0x46 => a.u32() == b.u32(),
                    0x47 => a.u32() != b.u32(),
                    0x48 => a.i32() < b.i32(),
                    0x49 => a.u32() < b.u32(),
                    0x4A => a.i32() > b.i32(),
                    0x4B => a.u32() > b.u32(),
                    0x4C => a.i32() <= b.i32(),
                    0x4D => a.u32() <= b.u32(),
                    0x4E => a.i32() >= b.i32(),
                    _ => a.u32() >= b.u32(),
                };
                self.stack[*sp - 1] = Val::from_u32(r as u32);
            }
            0x50 => un!(Val::from_u32((self.stack[*sp - 1].u64() == 0) as u32)),
            0x51..=0x5A => {
                let (a, b) = (self.stack[*sp - 2], self.stack[*sp - 1]);
                *sp -= 1;
                let r = match op {
                    0x51 => a.u64() == b.u64(),
                    0x52 => a.u64() != b.u64(),
                    0x53 => a.i64() < b.i64(),
                    0x54 => a.u64() < b.u64(),
                    0x55 => a.i64() > b.i64(),
                    0x56 => a.u64() > b.u64(),
                    0x57 => a.i64() <= b.i64(),
                    0x58 => a.u64() <= b.u64(),
                    0x59 => a.i64() >= b.i64(),
                    _ => a.u64() >= b.u64(),
                };
                self.stack[*sp - 1] = Val::from_u32(r as u32);
            }
            0x5B..=0x60 => {
                let (a, b) = (self.stack[*sp - 2].f32(), self.stack[*sp - 1].f32());
                *sp -= 1;
                let r = match op {
                    0x5B => a == b,
                    0x5C => a != b,
                    0x5D => a < b,
                    0x5E => a > b,
                    0x5F => a <= b,
                    _ => a >= b,
                };
                self.stack[*sp - 1] = Val::from_u32(r as u32);
            }
            0x61..=0x66 => {
                let (a, b) = (self.stack[*sp - 2].f64(), self.stack[*sp - 1].f64());
                *sp -= 1;
                let r = match op {
                    0x61 => a == b,
                    0x62 => a != b,
                    0x63 => a < b,
                    0x64 => a > b,
                    0x65 => a <= b,
                    _ => a >= b,
                };
                self.stack[*sp - 1] = Val::from_u32(r as u32);
            }
            0x67 => un!(Val::from_u32(clz32(self.stack[*sp - 1].u32()))),
            0x68 => un!(Val::from_u32(ctz32(self.stack[*sp - 1].u32()))),
            0x69 => un!(Val::from_u32(pop32(self.stack[*sp - 1].u32()))),
            0x6A => bin!(|a: Val, b: Val| Val::from_i32(a.i32().wrapping_add(b.i32()))),
            0x6B => bin!(|a: Val, b: Val| Val::from_i32(a.i32().wrapping_sub(b.i32()))),
            0x6C => bin!(|a: Val, b: Val| Val::from_i32(a.i32().wrapping_mul(b.i32()))),
            0x6D => {
                *sp -= 1;
                let b = self.stack[*sp].i32();
                if b == 0 {
                    return Err(T_DIV0);
                }
                let a = self.stack[*sp - 1].i32();
                if b == -1 && a == i32::MIN {
                    return Err(T_OVERFLOW);
                }
                self.stack[*sp - 1] = Val::from_i32(a / b);
            }
            0x6E => {
                *sp -= 1;
                let b = self.stack[*sp].u32();
                if b == 0 {
                    return Err(T_DIV0);
                }
                let a = self.stack[*sp - 1].u32();
                self.stack[*sp - 1] = Val::from_u32(a / b);
            }
            0x6F => {
                *sp -= 1;
                let b = self.stack[*sp].i32();
                if b == 0 {
                    return Err(T_DIV0);
                }
                let a = self.stack[*sp - 1].i32();
                self.stack[*sp - 1] = Val::from_i32(if b == -1 { 0 } else { a % b });
            }
            0x70 => {
                *sp -= 1;
                let b = self.stack[*sp].u32();
                if b == 0 {
                    return Err(T_DIV0);
                }
                let a = self.stack[*sp - 1].u32();
                self.stack[*sp - 1] = Val::from_u32(a % b);
            }
            0x71 => bin!(|a: Val, b: Val| Val::from_u32(a.u32() & b.u32())),
            0x72 => bin!(|a: Val, b: Val| Val::from_u32(a.u32() | b.u32())),
            0x73 => bin!(|a: Val, b: Val| Val::from_u32(a.u32() ^ b.u32())),
            0x74 => {
                *sp -= 1;
                let n = self.stack[*sp].u32() & 31;
                self.stack[*sp - 1] = Val::from_u32(self.stack[*sp - 1].u32() << n);
            }
            0x75 => {
                *sp -= 1;
                let n = self.stack[*sp].u32() & 31;
                self.stack[*sp - 1] = Val::from_i32(sar32(self.stack[*sp - 1].i32(), n));
            }
            0x76 => {
                *sp -= 1;
                let n = self.stack[*sp].u32() & 31;
                self.stack[*sp - 1] = Val::from_u32(self.stack[*sp - 1].u32() >> n);
            }
            0x77 => bin!(|a: Val, b: Val| Val::from_u32(rotl32(a.u32(), b.u32()))),
            0x78 => bin!(|a: Val, b: Val| Val::from_u32(rotr32(a.u32(), b.u32()))),
            0x79 => un!(Val::from_u64(clz64(self.stack[*sp - 1].u64()))),
            0x7A => un!(Val::from_u64(ctz64(self.stack[*sp - 1].u64()))),
            0x7B => un!(Val::from_u64(pop64(self.stack[*sp - 1].u64()))),
            0x7C => bin!(|a: Val, b: Val| Val::from_i64(a.i64().wrapping_add(b.i64()))),
            0x7D => bin!(|a: Val, b: Val| Val::from_i64(a.i64().wrapping_sub(b.i64()))),
            0x7E => bin!(|a: Val, b: Val| Val::from_i64(a.i64().wrapping_mul(b.i64()))),
            0x7F => {
                *sp -= 1;
                let b = self.stack[*sp].i64();
                if b == 0 {
                    return Err(T_DIV0);
                }
                let a = self.stack[*sp - 1].i64();
                if b == -1 && a == i64::MIN {
                    return Err(T_OVERFLOW);
                }
                self.stack[*sp - 1] = Val::from_i64(a / b);
            }
            0x80 => {
                *sp -= 1;
                let b = self.stack[*sp].u64();
                if b == 0 {
                    return Err(T_DIV0);
                }
                let a = self.stack[*sp - 1].u64();
                self.stack[*sp - 1] = Val::from_u64(a / b);
            }
            0x81 => {
                *sp -= 1;
                let b = self.stack[*sp].i64();
                if b == 0 {
                    return Err(T_DIV0);
                }
                let a = self.stack[*sp - 1].i64();
                self.stack[*sp - 1] = Val::from_i64(if b == -1 { 0 } else { a % b });
            }
            0x82 => {
                *sp -= 1;
                let b = self.stack[*sp].u64();
                if b == 0 {
                    return Err(T_DIV0);
                }
                let a = self.stack[*sp - 1].u64();
                self.stack[*sp - 1] = Val::from_u64(a % b);
            }
            0x83 => bin!(|a: Val, b: Val| Val::from_u64(a.u64() & b.u64())),
            0x84 => bin!(|a: Val, b: Val| Val::from_u64(a.u64() | b.u64())),
            0x85 => bin!(|a: Val, b: Val| Val::from_u64(a.u64() ^ b.u64())),
            0x86 => {
                *sp -= 1;
                let n = self.stack[*sp].u64() & 63;
                self.stack[*sp - 1] = Val::from_u64(self.stack[*sp - 1].u64() << n);
            }
            0x87 => {
                *sp -= 1;
                let n = self.stack[*sp].u64() & 63;
                self.stack[*sp - 1] = Val::from_i64(sar64(self.stack[*sp - 1].i64(), n));
            }
            0x88 => {
                *sp -= 1;
                let n = self.stack[*sp].u64() & 63;
                self.stack[*sp - 1] = Val::from_u64(self.stack[*sp - 1].u64() >> n);
            }
            0x89 => bin!(|a: Val, b: Val| Val::from_u64(rotl64(a.u64(), b.u64()))),
            0x8A => bin!(|a: Val, b: Val| Val::from_u64(rotr64(a.u64(), b.u64()))),
            0x8B => un!(Val::from_u32(self.stack[*sp - 1].u32() & 0x7FFF_FFFF)),
            0x8C => un!(Val::from_u32(self.stack[*sp - 1].u32() ^ 0x8000_0000)),
            0x8D => un!(Val::from_f32(self.stack[*sp - 1].f32().ceil())),
            0x8E => un!(Val::from_f32(self.stack[*sp - 1].f32().floor())),
            0x8F => un!(Val::from_f32(self.stack[*sp - 1].f32().trunc())),
            0x90 => un!(Val::from_f32(self.stack[*sp - 1].f32().round_ties_even())),
            0x91 => un!(Val::from_f32(self.stack[*sp - 1].f32().sqrt())),
            0x92 => bin!(|a: Val, b: Val| Val::from_f32(a.f32() + b.f32())),
            0x93 => bin!(|a: Val, b: Val| Val::from_f32(a.f32() - b.f32())),
            0x94 => bin!(|a: Val, b: Val| Val::from_f32(a.f32() * b.f32())),
            0x95 => bin!(|a: Val, b: Val| Val::from_f32(a.f32() / b.f32())),
            0x96 => bin!(|a: Val, b: Val| Val::from_f32(fmin32(a.f32(), b.f32()))),
            0x97 => bin!(|a: Val, b: Val| Val::from_f32(fmax32(a.f32(), b.f32()))),
            0x98 => bin!(|a: Val, b: Val| {
                Val::from_u32((a.u32() & 0x7FFF_FFFF) | (b.u32() & 0x8000_0000))
            }),
            0x99 => un!(Val::from_u64(self.stack[*sp - 1].u64() & 0x7FFF_FFFF_FFFF_FFFF)),
            0x9A => un!(Val::from_u64(self.stack[*sp - 1].u64() ^ 0x8000_0000_0000_0000)),
            0x9B => un!(Val::from_f64(self.stack[*sp - 1].f64().ceil())),
            0x9C => un!(Val::from_f64(self.stack[*sp - 1].f64().floor())),
            0x9D => un!(Val::from_f64(self.stack[*sp - 1].f64().trunc())),
            0x9E => un!(Val::from_f64(self.stack[*sp - 1].f64().round_ties_even())),
            0x9F => un!(Val::from_f64(self.stack[*sp - 1].f64().sqrt())),
            0xA0 => bin!(|a: Val, b: Val| Val::from_f64(a.f64() + b.f64())),
            0xA1 => bin!(|a: Val, b: Val| Val::from_f64(a.f64() - b.f64())),
            0xA2 => bin!(|a: Val, b: Val| Val::from_f64(a.f64() * b.f64())),
            0xA3 => bin!(|a: Val, b: Val| Val::from_f64(a.f64() / b.f64())),
            0xA4 => bin!(|a: Val, b: Val| Val::from_f64(fmin64(a.f64(), b.f64()))),
            0xA5 => bin!(|a: Val, b: Val| Val::from_f64(fmax64(a.f64(), b.f64()))),
            0xA6 => bin!(|a: Val, b: Val| {
                Val::from_u64((a.u64() & 0x7FFF_FFFF_FFFF_FFFF) | (b.u64() & 0x8000_0000_0000_0000))
            }),
            0xA7 => un!(Val::from_u32(self.stack[*sp - 1].u64() as u32)),
            0xA8 => trunc_op(self, sp, TruncKind::F32I32)?,
            0xA9 => trunc_op(self, sp, TruncKind::F32U32)?,
            0xAA => trunc_op(self, sp, TruncKind::F64I32)?,
            0xAB => trunc_op(self, sp, TruncKind::F64U32)?,
            0xAC => un!(Val::from_i64(self.stack[*sp - 1].i32() as i64)),
            0xAD => un!(Val::from_u64(self.stack[*sp - 1].u32() as u64)),
            0xAE => trunc_op(self, sp, TruncKind::F32I64)?,
            0xAF => trunc_op(self, sp, TruncKind::F32U64)?,
            0xB0 => trunc_op(self, sp, TruncKind::F64I64)?,
            0xB1 => trunc_op(self, sp, TruncKind::F64U64)?,
            0xB2 => un!(Val::from_f32(self.stack[*sp - 1].i32() as f32)),
            0xB3 => un!(Val::from_f32(self.stack[*sp - 1].u32() as f32)),
            0xB4 => un!(Val::from_f32(self.stack[*sp - 1].i64() as f32)),
            0xB5 => un!(Val::from_f32(self.stack[*sp - 1].u64() as f32)),
            0xB6 => un!(Val::from_f32(self.stack[*sp - 1].f64() as f32)),
            0xB7 => un!(Val::from_f64(self.stack[*sp - 1].i32() as f64)),
            0xB8 => un!(Val::from_f64(self.stack[*sp - 1].u32() as f64)),
            0xB9 => un!(Val::from_f64(self.stack[*sp - 1].i64() as f64)),
            0xBA => un!(Val::from_f64(self.stack[*sp - 1].u64() as f64)),
            0xBB => un!(Val::from_f64(self.stack[*sp - 1].f32() as f64)),
            0xBC..=0xBF => {}
            0xC0 => un!(Val::from_i32(self.stack[*sp - 1].u32() as u8 as i8 as i32)),
            0xC1 => un!(Val::from_i32(self.stack[*sp - 1].u32() as u16 as i16 as i32)),
            0xC2 => un!(Val::from_i64(self.stack[*sp - 1].u64() as u8 as i8 as i64)),
            0xC3 => un!(Val::from_i64(self.stack[*sp - 1].u64() as u16 as i16 as i64)),
            0xC4 => un!(Val::from_i64(self.stack[*sp - 1].u64() as u32 as i32 as i64)),
            0x100 => un!(Val::from_i32(sat_i32(self.stack[*sp - 1].f32() as f64))),
            0x101 => un!(Val::from_u32(sat_u32(self.stack[*sp - 1].f32() as f64))),
            0x102 => un!(Val::from_i32(sat_i32(self.stack[*sp - 1].f64()))),
            0x103 => un!(Val::from_u32(sat_u32(self.stack[*sp - 1].f64()))),
            0x104 => un!(Val::from_i64(sat_i64(self.stack[*sp - 1].f32() as f64))),
            0x105 => un!(Val::from_u64(sat_u64(self.stack[*sp - 1].f32() as f64))),
            0x106 => un!(Val::from_i64(sat_i64(self.stack[*sp - 1].f64()))),
            0x107 => un!(Val::from_u64(sat_u64(self.stack[*sp - 1].f64()))),
            _ => return Err(T_UNREACHABLE),
        }
        Ok(())
    }

    fn invoke(&mut self, fidx: u32, io: &mut [Val]) -> i32 {
        let f = self.funcs[fidx as usize].clone();
        if self.busy {
            return T_BUSY;
        }
        if (self.stack.len() as u32) < f.np + 1 {
            if self.grow_stack((f.np + 1) as u64).is_err() {
                return T_OOM;
            }
        }
        if f.np > 0 {
            self.stack[..f.np as usize].copy_from_slice(&io[..f.np as usize]);
        }
        self.busy = true;
        let trap = if f.host >= 0 {
            if *self.fuel() <= 0 {
                T_FUEL
            } else {
                *self.fuel() -= 1;
                let mut args: Vec<Val> = self.stack[..f.np as usize].to_vec();
                let t = self.host_fn(f.host, &mut args);
                for j in 0..f.np as usize {
                    self.stack[j] = args[j];
                }
                t
            }
        } else {
            self.exec(fidx)
        };
        self.busy = false;
        if trap == 0 && f.nr > 0 {
            io[..f.nr as usize].copy_from_slice(&self.stack[..f.nr as usize]);
        }
        trap
    }
}

#[derive(Clone, Copy)]
enum TruncKind {
    F32I32,
    F32U32,
    F64I32,
    F64U32,
    F32I64,
    F32U64,
    F64I64,
    F64U64,
}

fn trunc_op(m: &mut WasmInstance, sp: &mut usize, kind: TruncKind) -> Result<(), i32> {
    let top = m.stack[*sp - 1];
    let (x, lo, hi) = match kind {
        TruncKind::F32I32 => (top.f32() as f64, LO_I32, HI_I32),
        TruncKind::F32U32 => (top.f32() as f64, -1.0, HI_U32),
        TruncKind::F64I32 => (top.f64(), LO_I32, HI_I32),
        TruncKind::F64U32 => (top.f64(), -1.0, HI_U32),
        TruncKind::F32I64 => (top.f32() as f64, LO_I64, HI_I64),
        TruncKind::F32U64 => (top.f32() as f64, -1.0, HI_U64),
        TruncKind::F64I64 => (top.f64(), LO_I64, HI_I64),
        TruncKind::F64U64 => (top.f64(), -1.0, HI_U64),
    };
    let t = trunc_check(x, lo, hi);
    if t != 0 {
        return Err(t);
    }
    m.stack[*sp - 1] = match kind {
        TruncKind::F32I32 | TruncKind::F64I32 => Val::from_i32(x as i32),
        TruncKind::F32U32 | TruncKind::F64U32 => Val::from_u32(x as u32),
        TruncKind::F32I64 | TruncKind::F64I64 => Val::from_i64(x as i64),
        TruncKind::F32U64 | TruncKind::F64U64 => Val::from_u64(x as u64),
    };
    Ok(())
}

fn mem_size_of(op: u32) -> u64 {
    match op {
        0x28 | 0x2A | 0x34 | 0x35 | 0x36 | 0x38 | 0x3E => 4,
        0x29 | 0x2B | 0x37 | 0x39 => 8,
        0x2C | 0x2D | 0x30 | 0x31 | 0x3A | 0x3C => 1,
        0x2E | 0x2F | 0x32 | 0x33 | 0x3B | 0x3D => 2,
        _ => 0,
    }
}

fn load_mem(mem: &[u8], ea: usize, op: u32) -> Val {
    match op {
        0x28 => Val::from_u32(u32::from_le_bytes(mem[ea..ea + 4].try_into().unwrap())),
        0x29 => Val::from_u64(u64::from_le_bytes(mem[ea..ea + 8].try_into().unwrap())),
        0x2A => Val::from_f32(f32::from_le_bytes(mem[ea..ea + 4].try_into().unwrap())),
        0x2B => Val::from_f64(f64::from_le_bytes(mem[ea..ea + 8].try_into().unwrap())),
        0x2C => Val::from_i32(mem[ea] as i8 as i32),
        0x2D => Val::from_u32(mem[ea] as u32),
        0x2E => Val::from_i32(i16::from_le_bytes(mem[ea..ea + 2].try_into().unwrap()) as i32),
        0x2F => Val::from_u32(u16::from_le_bytes(mem[ea..ea + 2].try_into().unwrap()) as u32),
        0x30 => Val::from_i64(mem[ea] as i8 as i64),
        0x31 => Val::from_u64(mem[ea] as u64),
        0x32 => Val::from_i64(i16::from_le_bytes(mem[ea..ea + 2].try_into().unwrap()) as i64),
        0x33 => Val::from_u64(u16::from_le_bytes(mem[ea..ea + 2].try_into().unwrap()) as u64),
        0x34 => Val::from_i64(i32::from_le_bytes(mem[ea..ea + 4].try_into().unwrap()) as i64),
        0x35 => Val::from_u64(u32::from_le_bytes(mem[ea..ea + 4].try_into().unwrap()) as u64),
        _ => Val(0),
    }
}

fn store_mem(mem: &mut [u8], ea: usize, op: u32, val: Val) {
    match op {
        0x36 => mem[ea..ea + 4].copy_from_slice(&val.u32().to_le_bytes()),
        0x37 => mem[ea..ea + 8].copy_from_slice(&val.u64().to_le_bytes()),
        0x38 => mem[ea..ea + 4].copy_from_slice(&val.f32().to_le_bytes()),
        0x39 => mem[ea..ea + 8].copy_from_slice(&val.f64().to_le_bytes()),
        0x3A => mem[ea] = val.u32() as u8,
        0x3B => mem[ea..ea + 2].copy_from_slice(&(val.u32() as u16).to_le_bytes()),
        0x3C => mem[ea] = val.u64() as u8,
        0x3D => mem[ea..ea + 2].copy_from_slice(&(val.u64() as u16).to_le_bytes()),
        0x3E => mem[ea..ea + 4].copy_from_slice(&(val.u64() as u32).to_le_bytes()),
        _ => {}
    }
}

impl<'a> WasmInstance<'a> {
    fn bare(bytes: Vec<u8>, max_memory: usize) -> WasmInstance<'a> {
        WasmInstance {
            err: String::new(),
            import_err: String::new(),
            bytes,
            types: Vec::new(),
            tbytes: Vec::new(),
            imports: Vec::new(),
            nimports_all: 0,
            funcs: Vec::new(),
            nimports: 0,
            defined: 0,
            globals: Vec::new(),
            exports: Vec::new(),
            data: Vec::new(),
            datacount: 0,
            has_datacount: false,
            seen_code: false,
            seen_data: false,
            elems: Vec::new(),
            eitems: Vec::new(),
            has_mem: false,
            mem_has_max: false,
            mem_exported: false,
            mem_min: 0,
            mem_max: 0,
            has_table: false,
            table_size: 0,
            table: Vec::new(),
            start: NONE,
            code: Vec::new(),
            max_memory,
            host: None,
            fuel: None,
            own_fuel: i64::MAX,
            mem: Vec::new(),
            mem_size: 0,
            pages: 0,
            max_pages: 0,
            stack: Vec::new(),
            frames: Vec::new(),
            busy: false,
            vals: Vec::new(),
            ctrls: Vec::new(),
            ltypes: Vec::new(),
            cur_nlocals: 0,
            n_loop: 0,
            n_call: 0,
            n_call_indirect: 0,
            n_grow: 0,
            n_bulk: 0,
            code_bytes: 0,
            total_locals: 0,
            compiled: 0,
        }
    }

    fn load_parse(&mut self) -> Result<(), String> {
        if self.bytes.len() > MAX_MODULE {
            return Err("module too large".to_string());
        }
        self.parse()
    }

    pub fn instantiate(bytes: &[u8], mut limits: WasmLimits<'a>) -> Result<WasmInstance<'a>, String> {
        if let Some(left) = limits.instances_left.as_deref_mut() {
            if *left <= 0 {
                return Err("too many WebAssembly modules".to_string());
            }
            *left -= 1;
        }
        let mut m = WasmInstance::<'a>::bare(bytes.to_vec(), limits.max_memory);
        m.host = limits.host;
        if let Some(f) = limits.fuel {
            m.fuel = Some(f);
        }
        m.load_parse().map_err(|e| e)?;
        m.setup().map_err(|e| e)?;
        if m.start != NONE {
            let mut io = [Val(0); 1];
            let trap = m.invoke(m.start, &mut io);
            if trap != 0 {
                return Err(TRAPS[trap as usize].to_string());
            }
        }
        Ok(m)
    }

    /// Exported function names (kind 0), for the JS binding's `exports`.
    pub fn export_names(&self) -> Vec<String> {
        self.exports
            .iter()
            .filter(|e| e.kind == 0)
            .map(|e| String::from_utf8_lossy(&self.bytes[e.off as usize..e.off as usize + e.len as usize]).into_owned())
            .collect()
    }

    /// (param types, result types) of an exported function, if present.
    pub fn export_signature(&self, name: &str) -> Option<(Vec<u8>, Vec<u8>)> {
        let fi = self.find_export(name)? as usize;
        let f = &self.funcs[fi];
        let t_off = self.types[f.typ as usize].off as usize;
        let params = self.tbytes[t_off..t_off + f.np as usize].to_vec();
        let results = self.tbytes[t_off + f.np as usize..t_off + (f.np + f.nr) as usize].to_vec();
        Some((params, results))
    }

    fn find_export(&self, name: &str) -> Option<u32> {
        for e in &self.exports {
            if e.kind == 0
                && e.len as usize == name.len()
                && &self.bytes[e.off as usize..e.off as usize + e.len as usize] == name.as_bytes()
            {
                return Some(e.index);
            }
        }
        None
    }

    pub fn call(&mut self, name: &str, args: &[WasmValue], results: &mut [WasmValue]) -> Result<usize, String> {
        let Some(fi) = self.find_export(name) else {
            return Err(format!("unknown export: {}", &name[..name.len().min(64)]));
        };
        let f = self.funcs[fi as usize].clone();
        if args.len() as u32 != f.np {
            return Err("wrong number of arguments".to_string());
        }
        if f.nr as usize > results.len() {
            return Err("too many results".to_string());
        }
        let t_off = self.types[f.typ as usize].off;
        let n = (f.np.max(f.nr) as usize) + 1;
        let mut io = vec![Val(0); n];
        for i in 0..f.np as usize {
            let want = self.tbytes[(t_off as usize) + i];
            if args[i].typ != want {
                return Err("wrong argument type".to_string());
            }
            io[i] = match want {
                WASM_I32 => Val::from_i32(args[i].v.i32()),
                WASM_I64 => Val::from_i64(args[i].v.i64()),
                WASM_F32 => Val::from_f32(args[i].v.f32()),
                _ => Val::from_f64(args[i].v.f64()),
            };
        }
        let trap = self.invoke(fi, &mut io);
        if trap != 0 {
            return Err(TRAPS[trap as usize].to_string());
        }
        for i in 0..f.nr as usize {
            let t = self.tbytes[(t_off + f.np) as usize + i];
            results[i] = WasmValue {
                typ: t,
                v: match t {
                    WASM_I32 => Val::from_i32(io[i].i32()),
                    WASM_I64 => Val::from_i64(io[i].i64()),
                    WASM_F32 => Val::from_f32(io[i].f32()),
                    _ => Val::from_f64(io[i].f64()),
                },
            };
        }
        Ok(f.nr as usize)
    }

    pub fn memory(&self) -> Option<&[u8]> {
        if self.mem_exported {
            Some(&self.mem)
        } else {
            None
        }
    }
    pub fn memory_mut(&mut self) -> Option<&mut [u8]> {
        if self.mem_exported {
            Some(&mut self.mem)
        } else {
            None
        }
    }

    pub fn read_typed(&self, ty: &str, ptr: u32, count: u32) -> Result<Vec<JsNum>, String> {
        let (idx, size) = mtype(ty)?;
        if count > MAX_JS_COUNT {
            return Err("WebAssembly: bad count".to_string());
        }
        if !self.mem_exported {
            return Err("WebAssembly: the module has no exported memory".to_string());
        }
        if ptr as u64 + count as u64 * size as u64 > self.mem_size {
            return Err(format!("WebAssembly: {}", TRAPS[T_MEM as usize]));
        }
        let mut out = Vec::with_capacity(count as usize);
        for i in 0..count {
            let ea = ptr as usize + i as usize * size as usize;
            let p = &self.mem[ea..ea + size];
            out.push(match idx {
                0 => JsNum::I32(p[0] as i32),
                1 => JsNum::I32(p[0] as i8 as i32),
                2 => JsNum::I32(u16::from_le_bytes([p[0], p[1]]) as i32),
                3 => JsNum::I32(i16::from_le_bytes([p[0], p[1]]) as i32),
                4 => JsNum::I64(u32::from_le_bytes([p[0], p[1], p[2], p[3]]) as i64),
                5 => JsNum::I32(i32::from_le_bytes([p[0], p[1], p[2], p[3]])),
                6 => JsNum::F64(f32::from_le_bytes([p[0], p[1], p[2], p[3]]) as f64),
                _ => JsNum::F64(f64::from_le_bytes(p.try_into().unwrap())),
            });
        }
        Ok(out)
    }

    pub fn write_typed(&mut self, ty: &str, ptr: u32, values: &[f64]) -> Result<(), String> {
        let (idx, _size) = mtype(ty)?;
        if values.len() as u32 > MAX_JS_COUNT {
            return Err("WebAssembly: bad count".to_string());
        }
        if !self.mem_exported {
            return Err("WebAssembly: the module has no exported memory".to_string());
        }
        let size = MT_SIZES[idx] as u64;
        if ptr as u64 + values.len() as u64 * size > self.mem_size {
            return Err(format!("WebAssembly: {}", TRAPS[T_MEM as usize]));
        }
        for (i, &d) in values.iter().enumerate() {
            if idx < 6 {
                let n = js_to_int32(d);
                let ea = ptr as usize + i * MT_SIZES[idx] as usize;
                match idx {
                    0 | 1 => self.mem[ea] = n as u8,
                    2 | 3 => self.mem[ea..ea + 2].copy_from_slice(&(n as u16).to_le_bytes()),
                    _ => self.mem[ea..ea + 4].copy_from_slice(&n.to_le_bytes()),
                }
            } else {
                let ea = ptr as usize + i * MT_SIZES[idx] as usize;
                if idx == 6 {
                    self.mem[ea..ea + 4].copy_from_slice(&(d as f32).to_le_bytes());
                } else {
                    self.mem[ea..ea + 8].copy_from_slice(&d.to_le_bytes());
                }
            }
        }
        Ok(())
    }

    pub fn text(&self, ptr: u32, len: u32) -> Result<String, String> {
        if len > MAX_JS_COUNT {
            return Err("WebAssembly: bad length".to_string());
        }
        if !self.mem_exported {
            return Err("WebAssembly: the module has no exported memory".to_string());
        }
        if ptr as u64 + len as u64 > self.mem_size {
            return Err(format!("WebAssembly: {}", TRAPS[T_MEM as usize]));
        }
        if len == 0 {
            return Ok(String::new());
        }
        Ok(String::from_utf8_lossy(&self.mem[ptr as usize..(ptr + len) as usize]).into_owned())
    }
}

#[derive(Clone, Copy, Debug)]
pub enum JsNum {
    I32(i32),
    I64(i64),
    F64(f64),
}

const MTYPES: [&str; 8] = ["u8", "i8", "u16", "i16", "u32", "i32", "f32", "f64"];
const MT_SIZES: [u8; 8] = [1, 1, 2, 2, 4, 4, 4, 8];

fn mtype(ty: &str) -> Result<(usize, usize), String> {
    MTYPES
        .iter()
        .position(|&t| t == ty)
        .map(|i| (i, MT_SIZES[i] as usize))
        .ok_or_else(|| "WebAssembly: unknown memory type".to_string())
}

pub fn js_index(v: f64, max: f64, what: &str) -> Result<u32, String> {
    if !(v >= 0.0 && v <= max) || v != v.floor() {
        return Err(format!("WebAssembly: bad {what}"));
    }
    Ok(v as u32)
}

pub fn js_to_int32(x: f64) -> i32 {
    if !x.is_finite() {
        return 0;
    }
    let m = x % 4294967296.0;
    let m = if m < 0.0 { m + 4294967296.0 } else { m };
    let t = m.trunc();
    if t >= 2147483648.0 {
        (t - 4294967296.0) as i32
    } else {
        t as i32
    }
}

fn put_json_string(out: &mut String, t: &[u8]) {
    out.push('"');
    for &c in t {
        match c {
            b'"' => out.push_str("\\\""),
            b'\\' => out.push_str("\\\\"),
            0x00..=0x1F => out.push_str(&format!("\\u{c:04x}")),
            _ => out.push(c as char),
        }
    }
    out.push('"');
}

pub fn wasm_inventory(bytes: &[u8]) -> String {
    let mut m = WasmInstance::<'static>::bare(bytes.to_vec(), 0);
    // SAFETY of lifetimes: bare() has no borrowed fuel (None), host None.
    let err = m.load_parse().err();
    let mut s = String::from("{\"imports\":[");
    for (i, im) in m.imports.iter().enumerate() {
        if i > 0 {
            s.push(',');
        }
        let mut joined: Vec<u8> = Vec::new();
        joined.extend_from_slice(&m.bytes[im.moff as usize..im.moff as usize + im.mlen as usize]);
        joined.push(b'.');
        joined.extend_from_slice(&m.bytes[im.noff as usize..im.noff as usize + im.nlen as usize]);
        put_json_string(&mut s, &joined);
    }
    s.push_str("],\"exports\":[");
    let mut first = true;
    for e in m.exports.iter().filter(|e| e.kind == 0) {
        if !first {
            s.push(',');
        }
        first = false;
        put_json_string(&mut s, &m.bytes[e.off as usize..e.off as usize + e.len as usize]);
    }
    s.push_str("],\"memory\":");
    if m.has_mem {
        s.push_str(&format!(
            "{{\"min\":{},\"max\":{}}}",
            m.mem_min,
            if m.mem_has_max { m.mem_max.to_string() } else { "null".to_string() }
        ));
    } else {
        s.push_str("null");
    }
    s.push_str(&format!(
        ",\"functions\":{},\"codeBytes\":{},\"ops\":{{\"loop\":{},\"call\":{},\"call_indirect\":{},\"memory.grow\":{},\"bulk\":{}}},\"error\":",
        m.compiled, m.code_bytes, m.n_loop, m.n_call, m.n_call_indirect, m.n_grow, m.n_bulk
    ));
    match &err {
        Some(e) => put_json_string(&mut s, e.as_bytes()),
        None => s.push_str("null"),
    }
    s.push('}');
    s
}

#[cfg(test)]
mod tests {
    use super::*;

    // (module) (func (export "add") (param i32 i32) (result i32) local.get 0 local.get 1 i32.add)
    const ADD_MODULE: &[u8] = &[
        0x00, 0x61, 0x73, 0x6D, 0x01, 0x00, 0x00, 0x00, // magic+version
        0x01, 0x07, 0x01, 0x60, 0x02, 0x7F, 0x7F, 0x01, 0x7F, // type section
        0x03, 0x02, 0x01, 0x00, // function section
        0x07, 0x07, 0x01, 0x03, 0x61, 0x64, 0x64, 0x00, 0x00, // export "add"
        0x0A, 0x09, 0x01, 0x07, 0x00, 0x20, 0x00, 0x20, 0x01, 0x6A, 0x0B, // code
    ];

    #[test]
    fn add_module_runs() {
        let mut fuel: i64 = 1_000_000;
        let limits = WasmLimits { fuel: Some(&mut fuel), max_memory: 1 << 20, instances_left: None, host: None };
        let mut inst = WasmInstance::instantiate(ADD_MODULE, limits).unwrap();
        let mut out = [WasmValue::i32(0)];
        let n = inst.call("add", &[WasmValue::i32(19), WasmValue::i32(23)], &mut out).unwrap();
        assert_eq!(n, 1);
        assert_eq!(out[0].v.i32(), 42);
    }

    #[test]
    fn inventory_of_add() {
        let inv = wasm_inventory(ADD_MODULE);
        assert!(inv.contains("\"add\""), "{inv}");
        assert!(inv.contains("\"error\":null"), "{inv}");
        assert!(inv.contains("\"functions\":1"), "{inv}");
    }

    #[test]
    fn bad_module_rejected() {
        let limits = WasmLimits { fuel: None, max_memory: 1 << 20, instances_left: None, host: None };
        assert!(WasmInstance::instantiate(b"not wasm", limits).is_err());
    }

    #[test]
    fn inventory_error_shape() {
        let inv = wasm_inventory(b"junk");
        assert!(inv.contains("\"imports\":[]"));
        assert!(inv.contains("\"error\":\"not a WebAssembly module\""), "{inv}");
    }
}

