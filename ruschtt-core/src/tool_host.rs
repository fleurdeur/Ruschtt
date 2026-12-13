//! Rust port of the pure logic in `shared/cpp/tool_core.c`: the limited
//! heap accounting, tick/time interrupt state machine (`Run`), host-call
//! JSON protocol framing, wasm/function name validation, and failure
//! answer formatting. The QuickJS engine binding itself (bytecode compile,
//! intrinsic stripping, `am` object installation, freezing) sits behind
//! the `ToolHost` trait here; wiring it to an engine (rquickjs) is the
//! integration step tracked in MAP.md — the protocol/limits semantics
//! below are the part tools and the Kotlin host depend on.

pub const MAX_CALLS: usize = 64;
pub const MAX_MESSAGE: usize = 4 << 20;
pub const MAX_NAME: usize = 64;

// TOOL_LIMIT_* indices (tool_core.h)
pub const TOOL_LIMIT_MEMORY: usize = 0;
pub const TOOL_LIMIT_STACK: usize = 1;
pub const TOOL_LIMIT_TICKS_BETWEEN_CALLS: usize = 2;
pub const TOOL_LIMIT_TICKS_TOTAL: usize = 3;
pub const TOOL_LIMIT_MS_BETWEEN_CALLS: usize = 4;
pub const TOOL_LIMIT_WASM_FUEL: usize = 5;
pub const TOOL_LIMIT_WASM_MEMORY: usize = 6;
pub const TOOL_LIMIT_WASM_MODULES: usize = 7;
pub const TOOL_LIMIT_COUNT: usize = 8;

#[derive(Clone, Copy, Debug)]
pub struct ToolLimits {
    pub memory: i64,
    pub stack: i64,
    pub ticks_between_calls: i64,
    pub ticks_total: i64,
    pub ms_between_calls: i64,
    pub wasm_fuel: i64,
    pub wasm_memory: i64,
    pub wasm_modules: i64,
}

impl ToolLimits {
    pub fn from_array(limits: &[i64; TOOL_LIMIT_COUNT]) -> ToolLimits {
        ToolLimits {
            memory: limits[TOOL_LIMIT_MEMORY],
            stack: limits[TOOL_LIMIT_STACK],
            ticks_between_calls: limits[TOOL_LIMIT_TICKS_BETWEEN_CALLS],
            ticks_total: limits[TOOL_LIMIT_TICKS_TOTAL],
            ms_between_calls: limits[TOOL_LIMIT_MS_BETWEEN_CALLS],
            wasm_fuel: limits[TOOL_LIMIT_WASM_FUEL],
            wasm_memory: limits[TOOL_LIMIT_WASM_MEMORY],
            wasm_modules: limits[TOOL_LIMIT_WASM_MODULES],
        }
    }
}

#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub enum Why {
    None = 0,
    Stopped = 1,
    Ticks = 2,
    Time = 3,
    Total = 4,
}

impl Why {
    pub fn reason(&self) -> &'static str {
        match self {
            Why::None => "",
            Why::Stopped => "stopped",
            Why::Ticks | Why::Time => "the tool ran too long without doing anything",
            Why::Total => "the tool ran too long",
        }
    }
    pub fn answer_kind(&self) -> u8 {
        if *self == Why::Stopped {
            b'S'
        } else {
            b'L'
        }
    }
}

/// Custom limited heap accounting (tool_core.c Heap): allocations fail when
/// they would push usage over the limit.
#[derive(Clone, Copy, Debug)]
pub struct Heap {
    pub limit: usize,
    pub used: usize,
}

impl Heap {
    pub fn new(limit: usize) -> Heap {
        Heap { limit, used: 0 }
    }
    pub fn alloc(&mut self, size: usize) -> bool {
        if size > self.limit || self.used + size > self.limit {
            return false;
        }
        self.used += size;
        true
    }
    pub fn calloc(&mut self, count: usize, size: usize) -> Option<usize> {
        let total = count.checked_mul(size)?;
        if self.alloc(total) {
            Some(total)
        } else {
            None
        }
    }
    pub fn free(&mut self, size: usize) {
        self.used = self.used.saturating_sub(size);
    }
    /// Mirrors heap_realloc: allocate new first; on failure the old block stays.
    pub fn realloc(&mut self, old_size: usize, new_size: usize) -> bool {
        if new_size == 0 {
            self.free(old_size);
            return false;
        }
        if !self.alloc(new_size) {
            return false;
        }
        self.free(old_size);
        true
    }
    pub fn release(&mut self) {
        self.used = 0;
    }
}

#[derive(Clone, Debug)]
pub struct Run {
    pub ticks_left: i64,
    pub ticks_total: i64,
    pub ticks_between: i64,
    pub ms_between: i64,
    pub deadline_ms: i64,
    pub wasm_fuel: i64,
    pub why: Why,
}

impl Run {
    pub fn new(limits: &ToolLimits, now_ms: i64) -> Run {
        let mut run = Run {
            ticks_left: 0,
            ticks_total: limits.ticks_total,
            ticks_between: limits.ticks_between_calls,
            ms_between: limits.ms_between_calls,
            deadline_ms: 0,
            wasm_fuel: limits.wasm_fuel,
            why: Why::None,
        };
        run.restart_clock(now_ms);
        run
    }
    pub fn restart_clock(&mut self, now_ms: i64) {
        self.ticks_left = self.ticks_between;
        self.deadline_ms = now_ms + self.ms_between;
    }
    /// JS interrupt handler decision (tool_core.c `interrupt`).
    pub fn interrupt(&mut self, host_stopped: bool, now_ms: i64) -> bool {
        if self.why != Why::None {
            return true;
        }
        self.ticks_total -= 1;
        if self.ticks_total <= 0 || self.wasm_fuel <= 0 {
            self.why = Why::Total;
        } else {
            self.ticks_left -= 1;
            if self.ticks_left <= 0 {
                self.why = Why::Ticks;
            } else if host_stopped {
                self.why = Why::Stopped;
            } else if now_ms > self.deadline_ms {
                self.why = Why::Time;
            }
        }
        self.why != Why::None
    }
    /// Host-call entry tick (call_host): returns true if the call may proceed.
    pub fn before_host_call(&mut self) -> bool {
        if self.why == Why::None {
            self.ticks_total -= 1;
            if self.ticks_total <= 0 {
                self.why = Why::Total;
            }
        }
        self.why == Why::None
    }
}

pub fn wasm_name_ok(name: &str) -> bool {
    let b = name.as_bytes();
    if b.len() < 6 || b.len() > MAX_NAME || &name[name.len() - 5..] != ".wasm" || b[0] == b'.' {
        return false;
    }
    b.iter().all(|&c| c.is_ascii_alphanumeric() || c == b'.' || c == b'_' || c == b'-')
}

pub fn function_name_ok(name: &str) -> bool {
    let b = name.as_bytes();
    if b.is_empty() || b.len() >= MAX_NAME {
        return false;
    }
    b.iter().enumerate().all(|(i, &c)| c.is_ascii_alphabetic() || (i > 0 && c.is_ascii_digit()))
}

pub fn validate_call_names(names: &[&str]) -> bool {
    names.iter().all(|n| !n.is_empty() && n.len() < MAX_NAME && !n.contains('\0'))
}

/// Splits a dotted call name into (namespace, leaf) like install_calls;
/// None namespace when the name has no dot. Err on empty/oversized space.
pub fn namespace_of(name: &str) -> Result<Option<String>, ()> {
    match name.find('.') {
        None => Ok(None),
        Some(dot) => {
            if dot == 0 || dot >= MAX_NAME {
                return Err(());
            }
            Ok(Some(name[..dot].to_string()))
        }
    }
}

pub fn answer_of(kind: u8, text: &[u8]) -> Vec<u8> {
    let len = text.len().min(MAX_MESSAGE);
    let mut out = Vec::with_capacity(len + 1);
    out.push(kind);
    out.extend_from_slice(&text[..len]);
    out
}

pub fn failure_answer(why: Why, wasm_fuel: i64, host_stopped: bool, js_error: Option<&str>) -> Vec<u8> {
    let mut why = why;
    if why == Why::None && wasm_fuel <= 0 {
        why = Why::Total;
    }
    if why == Why::None && host_stopped {
        why = Why::Stopped;
    }
    if why != Why::None {
        return answer_of(why.answer_kind(), why.reason().as_bytes());
    }
    match js_error {
        None => answer_of(b'E', b"the tool could not start"),
        Some(msg) => answer_of(b'E', msg.as_bytes()),
    }
}

pub const GONE_GLOBALS: [&str; 8] = [
    "eval",
    "queueMicrotask",
    "escape",
    "unescape",
    "SharedArrayBuffer",
    "Atomics",
    "WeakRef",
    "FinalizationRegistry",
];

pub trait ToolHost {
    fn call(&mut self, index: usize, args_json: &str) -> Option<Vec<u8>>;
    fn stopped(&self) -> bool;
    fn file(&self, name: &str) -> Option<Vec<u8>>;
    fn print(&self, _text: &str) {}
}

/// call_host protocol (tool_core.c): returns the result JSON text on an
/// 'R' answer, or the thrown error message otherwise.
pub fn host_call(
    run: &mut Run,
    host: &mut dyn ToolHost,
    count: usize,
    index: usize,
    args_json: &str,
    now_ms: i64,
) -> Result<String, String> {
    if index >= count {
        return Err("unknown call".to_string());
    }
    if !run.before_host_call() {
        return Err("interrupted".to_string());
    }
    if args_json.len() > MAX_MESSAGE {
        return Err("arguments too large".to_string());
    }
    let Some(answer) = host.call(index, args_json) else {
        return Err("the app could not answer".to_string());
    };
    if answer.is_empty() || answer.len() > MAX_MESSAGE {
        return Err("bad answer".to_string());
    }
    run.restart_clock(now_ms);
    if host.stopped() {
        run.why = Why::Stopped;
        return Err("stopped".to_string());
    }
    let payload = String::from_utf8_lossy(&answer[1..]).into_owned();
    if answer[0] == b'R' {
        Ok(payload)
    } else {
        Err(payload)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn limits() -> ToolLimits {
        ToolLimits::from_array(&[1 << 20, 1 << 20, 100, 10_000, 1000, 1_000_000, 1 << 20, 4])
    }

    #[test]
    fn heap_limits() {
        let mut h = Heap::new(100);
        assert!(h.alloc(60));
        assert!(!h.alloc(41));
        assert!(h.alloc(40));
        h.free(60);
        assert_eq!(h.used, 40);
        assert!(!h.realloc(40, 200));
        assert_eq!(h.used, 40);
        assert!(h.realloc(40, 50));
        assert_eq!(h.used, 50);
    }

    #[test]
    fn interrupt_order() {
        let mut run = Run::new(&limits(), 0);
        // ticks_between = 100: many interrupts fine, total decreases each time
        for _ in 0..50 {
            assert!(!run.interrupt(false, 10));
        }
        let mut run2 = Run::new(&ToolLimits { ticks_between_calls: 2, ..limits() }, 0);
        assert!(!run2.interrupt(false, 10));
        assert!(run2.interrupt(false, 10)); // ticks_left exhausted
        assert_eq!(run2.why, Why::Ticks);
        let mut run3 = Run::new(&limits(), 0);
        assert!(run3.interrupt(true, 10));
        assert_eq!(run3.why, Why::Stopped);
        let mut run4 = Run::new(&limits(), 0);
        assert!(run4.interrupt(false, 2000)); // past deadline (1000ms)
        assert_eq!(run4.why, Why::Time);
    }

    #[test]
    fn names_and_answers() {
        assert!(wasm_name_ok("tool-1.wasm"));
        assert!(!wasm_name_ok(".hidden.wasm"));
        assert!(!wasm_name_ok("noext"));
        assert!(function_name_ok("doThing2"));
        assert!(!function_name_ok("2bad"));
        assert_eq!(answer_of(b'R', b"{}"), b"R{}".to_vec());
        let big = vec![b'x'; MAX_MESSAGE + 10];
        assert_eq!(answer_of(b'E', &big).len(), MAX_MESSAGE + 1);
        assert_eq!(namespace_of("a.b"), Ok(Some("a".to_string())));
        assert_eq!(namespace_of("plain"), Ok(None));
        assert!(namespace_of(".x").is_err());
    }

    struct FakeHost;
    impl ToolHost for FakeHost {
        fn call(&mut self, index: usize, json: &str) -> Option<Vec<u8>> {
            match index {
                0 => Some(format!("R{{\"echo\":{json}}}").into_bytes()),
                _ => Some(b"Eboom".to_vec()),
            }
        }
        fn stopped(&self) -> bool {
            false
        }
        fn file(&self, _name: &str) -> Option<Vec<u8>> {
            None
        }
    }

    #[test]
    fn host_call_protocol() {
        let mut run = Run::new(&limits(), 0);
        let mut host = FakeHost;
        assert_eq!(host_call(&mut run, &mut host, 2, 0, "[1,2]", 5).unwrap(), "{\"echo\":[1,2]}");
        assert_eq!(host_call(&mut run, &mut host, 2, 1, "[]", 6).unwrap_err(), "boom");
        assert_eq!(host_call(&mut run, &mut host, 2, 9, "[]", 7).unwrap_err(), "unknown call");
    }
}
