//! QuickJS engine binding for the tool host (feature `js`, rquickjs 0.15).
//!
//! Mirrors `tool_run` in `shared/cpp/tool_core.c`: context with sandbox
//! globals stripped, source evaluated top-level first, the `am` object
//! installed with one function per call name (dotted names become nested
//! objects), `am.wasm.load` binding modules from `wasm.rs`, deep freeze,
//! then the named global function invoked with the parsed args array plus
//! `am` appended. Limits/interrupts use `tool_host::Run`. Bytecode
//! pre-compilation and null-proto objects from the C version are
//! approximated (eval-in-context; normal objects).

use crate::tool_host::{self, ToolHost, ToolLimits, Why, GONE_GLOBALS, MAX_CALLS, MAX_MESSAGE};
use crate::wasm::{self, WasmInstance, WasmLimits, WasmValue};
use rquickjs::function::{Args, Rest};
use rquickjs::{Array, Ctx, Error as JsError, Function, Object, TypedArray, Value as JsValue};
use std::cell::RefCell;
use std::rc::Rc;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{SystemTime, UNIX_EPOCH};

fn now_ms() -> i64 {
    SystemTime::now().duration_since(UNIX_EPOCH).map(|d| d.as_millis() as i64).unwrap_or(0)
}

struct Shared {
    run: tool_host::Run,
    wasm_fuel: i64,
    wasm_modules: i32,
    stopped: bool,
}

// SAFETY: host pointer dereferenced only on the JS-running thread; the
// caller guarantees the host outlives the whole tool_run call.
struct HostPtr(*mut (dyn ToolHost + 'static));
unsafe impl Send for HostPtr {}
unsafe impl Sync for HostPtr {}

struct WasmHostShim {
    shared: Arc<Mutex<Shared>>,
    host: HostPtr,
}

impl wasm::WasmHost for WasmHostShim {
    fn stopped(&self) -> bool {
        self.shared.lock().unwrap().stopped
    }
    fn print(&self, text: &[u8]) {
        let ptr = self.host.0;
        // SAFETY: single-threaded use, see HostPtr.
        unsafe {
            (*ptr).print(&String::from_utf8_lossy(text));
        }
    }
}

pub struct ToolRequest<'a> {
    pub source: &'a str,
    pub args_json: &'a str,
    pub function: &'a str,
    pub calls: &'a [&'a str],
    pub limits: ToolLimits,
}

fn fail_js(ctx: &Ctx<'_>, msg: &str) -> JsError {
    rquickjs::Exception::throw_message(ctx, msg)
}

fn value_to_serde(v: &JsValue<'_>) -> serde_json::Value {
    use serde_json::{json, Map, Value as SJ};
    if v.is_null() || v.is_undefined() {
        return SJ::Null;
    }
    if let Some(b) = v.as_bool() {
        return json!(b);
    }
    if let Some(i) = v.as_int() {
        return json!(i);
    }
    if let Some(f) = v.as_float() {
        return if f.is_finite() { json!(f) } else { SJ::Null };
    }
    if let Some(s) = v.as_string() {
        return json!(s.to_string().unwrap_or_default());
    }
    if let Some(a) = v.as_array() {
        let items: Vec<SJ> = a
            .iter()
            .map(|el| el.map(|val| value_to_serde(&val)).unwrap_or(SJ::Null))
            .collect();
        return SJ::Array(items);
    }
    if let Some(o) = v.as_object() {
        let mut map = Map::new();
        for k in o.keys::<String>() {
            if let Ok(k) = k {
                if let Ok(el) = o.get::<_, JsValue>(k.clone()) {
                    map.insert(k, value_to_serde(&el));
                }
            }
        }
        return SJ::Object(map);
    }
    SJ::Null
}

fn serde_to_value<'js>(ctx: Ctx<'js>, v: &serde_json::Value) -> Result<JsValue<'js>, JsError> {
    use serde_json::Value as SJ;
    Ok(match v {
        SJ::Null => JsValue::new_null(ctx),
        SJ::Bool(b) => JsValue::new_bool(ctx, *b),
        SJ::Number(n) => {
            if let Some(i) = n.as_i64() {
                if i >= i32::MIN as i64 && i <= i32::MAX as i64 {
                    JsValue::new_int(ctx, i as i32)
                } else {
                    JsValue::new_float(ctx, i as f64)
                }
            } else if let Some(u) = n.as_u64() {
                JsValue::new_float(ctx, u as f64)
            } else {
                JsValue::new_float(ctx, n.as_f64().unwrap_or(0.0))
            }
        }
        SJ::String(s) => {
            let lit = serde_json::to_string(s).map_err(|_| fail_js(&ctx, "bad string"))?;
            let js_str: rquickjs::String = ctx.eval(lit.as_str())?;
            js_str.into()
        }
        SJ::Array(items) => {
            let arr = Array::new(ctx.clone())?;
            for (i, el) in items.iter().enumerate() {
                arr.set(i, serde_to_value(ctx.clone(), el)?)?;
            }
            arr.into()
        }
        SJ::Object(map) => {
            let obj = Object::new(ctx.clone())?;
            for (k, el) in map {
                obj.set(k.as_str(), serde_to_value(ctx.clone(), el)?)?;
            }
            obj.into()
        }
    })
}

fn freeze<'js>(ctx: &Ctx<'js>, obj: &Object<'js>) {
    let g = ctx.globals();
    if g.set("__am_target__", obj.clone()).is_ok() {
        let _: Result<(), JsError> = ctx.eval("Object.freeze(globalThis.__am_target__); delete globalThis.__am_target__;");
    }
}

fn js_num(v: &JsValue<'_>) -> Option<f64> {
    if let Some(i) = v.as_int() {
        Some(i as f64)
    } else {
        v.as_float()
    }
}

struct Engine {
    shared: Arc<Mutex<Shared>>,
    host: HostPtr,
    wasm_memory: usize,
    call_count: usize,
    stopped_flag: Arc<AtomicBool>,
}

impl Engine {
    fn call_host<'js>(&self, ctx: Ctx<'js>, index: usize, args: Vec<JsValue<'js>>) -> Result<JsValue<'js>, JsError> {
        if index >= self.call_count {
            return Err(fail_js(&ctx, "unknown call"));
        }
        let arr = Array::new(ctx.clone())?;
        for (i, a) in args.iter().enumerate() {
            arr.set(i, a.clone())?;
        }
        let json = serde_json::to_string(&value_to_serde(&arr.into())).map_err(|_| fail_js(&ctx, "bad arguments"))?;
        if json.len() > MAX_MESSAGE {
            return Err(fail_js(&ctx, "arguments too large"));
        }
        let result = {
            let mut sh = self.shared.lock().unwrap();
            if !sh.run.before_host_call() {
                return Err(fail_js(&ctx, "interrupted"));
            }
            let answer = {
                // SAFETY: single-threaded, see HostPtr.
                unsafe { (*self.host.0).call(index, &json) }
            };
            let Some(answer) = answer else {
                return Err(fail_js(&ctx, "the app could not answer"));
            };
            if answer.is_empty() || answer.len() > MAX_MESSAGE {
                return Err(fail_js(&ctx, "bad answer"));
            }
            sh.run.restart_clock(now_ms());
            let stopped = {
                // SAFETY: single-threaded, see HostPtr.
                unsafe { (*self.host.0).stopped() }
            };
            if stopped {
                sh.run.why = Why::Stopped;
                sh.stopped = true;
                self.stopped_flag.store(true, Ordering::SeqCst);
                return Err(fail_js(&ctx, "stopped"));
            }
            answer
        };
        if result[0] == b'R' {
            let parsed: serde_json::Value = serde_json::from_slice(&result[1..]).unwrap_or(serde_json::Value::Null);
            serde_to_value(ctx, &parsed)
        } else {
            Err(fail_js(&ctx, &String::from_utf8_lossy(&result[1..])))
        }
    }

    fn bind_wasm<'js>(&self, ctx: Ctx<'js>, bytes: &[u8]) -> Result<JsValue<'js>, JsError> {
        let (fuel_init, modules_left) = {
            let sh = self.shared.lock().unwrap();
            (sh.wasm_fuel, sh.wasm_modules)
        };
        if modules_left <= 0 {
            return Err(fail_js(&ctx, "too many WebAssembly modules"));
        }
        // Leaked fuel/left cells; bounded by TOOL_LIMIT_WASM_MODULES.
        let fuel_cell: &'static mut i64 = Box::leak(Box::new(fuel_init));
        let left_cell: &'static mut i32 = Box::leak(Box::new(modules_left));
        let fuel_ptr = fuel_cell as *mut i64;
        let left_ptr = left_cell as *mut i32;
        let host_shim: Option<Arc<dyn wasm::WasmHost>> = Some(Arc::new(WasmHostShim {
            shared: self.shared.clone(),
            host: HostPtr(self.host.0),
        }));
        let limits = WasmLimits {
            fuel: Some(fuel_cell),
            max_memory: self.wasm_memory,
            instances_left: Some(left_cell),
            host: host_shim,
        };
        let inst = match WasmInstance::instantiate(bytes, limits) {
            Ok(i) => i,
            Err(e) => return Err(fail_js(&ctx, &e)),
        };
        {
            let mut sh = self.shared.lock().unwrap();
            // SAFETY: leaked cells owned by this instance.
            sh.wasm_modules = unsafe { *left_ptr };
            sh.wasm_fuel = unsafe { *fuel_ptr };
        }
        let exports = inst.export_names();
        let inst_rc: Rc<RefCell<WasmInstance<'static>>> = Rc::new(RefCell::new(inst));
        let shared = self.shared.clone();

        let obj = Object::new(ctx.clone())?;
        let names = Array::new(ctx.clone())?;
        for (i, name) in exports.iter().enumerate() {
            names.set(i, name.as_str())?;
        }
        obj.set("exports", names)?;

        {
            let inst_c = inst_rc.clone();
            let shared_c = shared.clone();
            let call_fn = Function::new(ctx.clone(), move |ctx2: Ctx<'js>, args: Rest<JsValue<'js>>| -> Result<JsValue<'js>, JsError> {
                let mut all = args.0;
                if all.is_empty() {
                    return Err(fail_js(&ctx2, "bad module call"));
                }
                let name_v = all.remove(0);
                let name = match name_v.as_string() {
                    Some(s) => s.to_string().map_err(JsError::from)?,
                    None => return Err(fail_js(&ctx2, "bad export name")),
                };
                {
                    let sh = shared_c.lock().unwrap();
                    // SAFETY: leaked cell owned by this instance.
                    unsafe { *fuel_ptr = sh.wasm_fuel };
                }
                let mut inst = inst_c.borrow_mut();
                let out = wasm_call_values(&mut inst, &name, &all, &ctx2);
                drop(inst);
                {
                    let mut sh = shared_c.lock().unwrap();
                    // SAFETY: leaked cell owned by this instance.
                    sh.wasm_fuel = unsafe { *fuel_ptr };
                }
                out
            })?;
            obj.set("call", call_fn)?;
        }
        {
            let inst_c = inst_rc.clone();
            let read_fn = Function::new(ctx.clone(), move |ctx2: Ctx<'js>, args: Rest<JsValue<'js>>| -> Result<JsValue<'js>, JsError> {
                let g = &args.0;
                let ty = match g.first().and_then(|v| v.as_string()) {
                    Some(s) => s.to_string().map_err(JsError::from)?,
                    None => return Err(fail_js(&ctx2, "bad memory type")),
                };
                let ptr_v = g.get(1).and_then(js_num).ok_or_else(|| fail_js(&ctx2, "bad pointer"))?;
                let count_v = g.get(2).and_then(js_num).ok_or_else(|| fail_js(&ctx2, "bad count"))?;
                let ptr = wasm::js_index(ptr_v, 4294967295.0, "pointer").map_err(|e| fail_js(&ctx2, &e))?;
                let count = wasm::js_index(count_v, 1_000_000.0, "count").map_err(|e| fail_js(&ctx2, &e))?;
                let inst = inst_c.borrow();
                let vals = inst.read_typed(&ty, ptr, count).map_err(|e| fail_js(&ctx2, &e))?;
                let arr = Array::new(ctx2.clone())?;
                for (i, v) in vals.iter().enumerate() {
                    let val = match v {
                        wasm::JsNum::I32(n) => JsValue::new_int(ctx2.clone(), *n),
                        wasm::JsNum::I64(n) => JsValue::new_float(ctx2.clone(), *n as f64),
                        wasm::JsNum::F64(f) => JsValue::new_float(ctx2.clone(), *f),
                    };
                    arr.set(i, val)?;
                }
                Ok(arr.into())
            })?;
            obj.set("read", read_fn)?;
        }
        {
            let inst_c = inst_rc.clone();
            let write_fn = Function::new(ctx.clone(), move |ctx2: Ctx<'js>, args: Rest<JsValue<'js>>| -> Result<JsValue<'js>, JsError> {
                let g = &args.0;
                let ty = match g.first().and_then(|v| v.as_string()) {
                    Some(s) => s.to_string().map_err(JsError::from)?,
                    None => return Err(fail_js(&ctx2, "bad memory type")),
                };
                let pf = g.get(1).and_then(js_num).ok_or_else(|| fail_js(&ctx2, "bad pointer"))?;
                let ptr = wasm::js_index(pf, 4294967295.0, "pointer").map_err(|e| fail_js(&ctx2, &e))?;
                let mut values: Vec<f64> = Vec::new();
                match g.get(2) {
                    Some(v) if v.is_array() => {
                        let a = v.as_array().unwrap();
                        for el in a.iter() {
                            values.push(el.ok().and_then(|val| js_num(&val)).unwrap_or(0.0));
                        }
                    }
                    Some(v) => match TypedArray::<f64>::from_value(v.clone()) {
                        Ok(ta) => {
                            let obj = ta.as_object();
                            for i in 0..ta.len() {
                                values.push(obj.get::<_, f64>(i.to_string()).unwrap_or(0.0));
                            }
                        }
                        Err(_) => return Err(fail_js(&ctx2, "values must be an array or a typed array")),
                    },
                    None => return Err(fail_js(&ctx2, "values must be an array or a typed array")),
                }
                let mut inst = inst_c.borrow_mut();
                inst.write_typed(&ty, ptr, &values).map_err(|e| fail_js(&ctx2, &e))?;
                Ok(JsValue::new_undefined(ctx2))
            })?;
            obj.set("write", write_fn)?;
        }
        {
            let inst_c = inst_rc.clone();
            let text_fn = Function::new(ctx.clone(), move |ctx2: Ctx<'js>, args: Rest<JsValue<'js>>| -> Result<JsValue<'js>, JsError> {
                let g = &args.0;
                let pv = g.first().and_then(js_num).ok_or_else(|| fail_js(&ctx2, "bad pointer"))?;
                let lv = g.get(1).and_then(js_num).ok_or_else(|| fail_js(&ctx2, "bad length"))?;
                let ptr = wasm::js_index(pv, 4294967295.0, "pointer").map_err(|e| fail_js(&ctx2, &e))?;
                let len = wasm::js_index(lv, 1_000_000.0, "length").map_err(|e| fail_js(&ctx2, &e))?;
                let inst = inst_c.borrow();
                let s = inst.text(ptr, len).map_err(|e| fail_js(&ctx2, &e))?;
                let lit = serde_json::to_string(&s).map_err(|_| fail_js(&ctx2, "bad string"))?;
                let js_str: rquickjs::String = ctx2.eval(lit.as_str())?;
                Ok(js_str.into())
            })?;
            obj.set("text", text_fn)?;
        }
        freeze(&ctx, &obj);
        Ok(obj.into())
    }
}

fn wasm_call_values<'js>(inst: &mut WasmInstance<'static>, name: &str, args: &[JsValue<'js>], ctx: &Ctx<'js>) -> Result<JsValue<'js>, JsError> {
    let Some((params, results)) = inst.export_signature(name) else {
        return Err(fail_js(ctx, &format!("WebAssembly: unknown export: {}", &name[..name.len().min(64)])));
    };
    if args.len() != params.len() {
        return Err(fail_js(ctx, "wrong number of arguments"));
    }
    let mut wargs: Vec<WasmValue> = Vec::new();
    for (i, a) in args.iter().enumerate() {
        let f = js_num(a).unwrap_or(0.0);
        let wv = match params[i] {
            wasm::WASM_I32 => WasmValue::i32(wasm::js_to_int32(f)),
            wasm::WASM_I64 => {
                if !(f >= -9007199254740991.0 && f <= 9007199254740991.0) || f != f.floor() {
                    return Err(fail_js(ctx, "i64 arguments must be safe integers or BigInts"));
                }
                WasmValue::i64(f as i64)
            }
            wasm::WASM_F32 => WasmValue::f32(f as f32),
            _ => WasmValue::f64(f),
        };
        wargs.push(wv);
    }
    let mut out = vec![WasmValue::f64(0.0); results.len().max(1)];
    let n = inst.call(name, &wargs, &mut out).map_err(|e| fail_js(ctx, &e))?;
    if n == 0 {
        return Ok(JsValue::new_undefined(ctx.clone()));
    }
    let conv = |r: &WasmValue| -> JsValue<'js> {
        match r.typ {
            wasm::WASM_I32 => JsValue::new_int(ctx.clone(), r.v.i32()),
            wasm::WASM_I64 => JsValue::new_float(ctx.clone(), r.v.i64() as f64),
            wasm::WASM_F32 => JsValue::new_float(ctx.clone(), r.v.f32() as f64),
            _ => JsValue::new_float(ctx.clone(), r.v.f64()),
        }
    };
    if n == 1 {
        Ok(conv(&out[0]))
    } else {
        let arr = Array::new(ctx.clone())?;
        for (i, r) in out.iter().take(n).enumerate() {
            arr.set(i, conv(r))?;
        }
        Ok(arr.into())
    }
}

fn make_host_fn<'js>(ctx: Ctx<'js>, eng: Rc<Engine>, idx: usize) -> Result<Function<'js>, JsError> {
    Function::new(ctx, move |ctx2: Ctx<'js>, args: Rest<JsValue<'js>>| eng.call_host(ctx2, idx, args.0))
}

fn make_load_fn<'js>(ctx: Ctx<'js>, eng: Rc<Engine>) -> Result<Function<'js>, JsError> {
    Function::new(ctx, move |ctx2: Ctx<'js>, args: Rest<JsValue<'js>>| {
        let name = match args.0.first().and_then(|v| v.as_string()) {
            Some(s) => s.to_string().map_err(JsError::from)?,
            None => return Err(fail_js(&ctx2, "am.wasm.load needs a file name")),
        };
        if !tool_host::wasm_name_ok(&name) {
            return Err(fail_js(&ctx2, "not a .wasm file of this tool"));
        }
        let data = {
            // SAFETY: single-threaded host pointer.
            unsafe { (*eng.host.0).file(&name) }
        };
        let Some(data) = data else {
            return Err(fail_js(&ctx2, "not a .wasm file of this tool"));
        };
        eng.bind_wasm(ctx2, &data)
    })
}

/// tool_run equivalent. Returns the answer bytes (kind byte + payload).
pub fn tool_run(req: &ToolRequest, host: &mut dyn ToolHost) -> Vec<u8> {
    if req.calls.len() > MAX_CALLS || !tool_host::function_name_ok(req.function) {
        return tool_host::answer_of(b'E', b"bad request");
    }
    for name in req.calls {
        if name.len() >= tool_host::MAX_NAME {
            return tool_host::answer_of(b'E', b"bad request");
        }
    }
    let limits = req.limits;
    let shared = Arc::new(Mutex::new(Shared {
        run: tool_host::Run::new(&limits, now_ms()),
        wasm_fuel: limits.wasm_fuel,
        wasm_modules: limits.wasm_modules as i32,
        stopped: false,
    }));
    let stopped_flag = Arc::new(AtomicBool::new(false));
    let engine = Rc::new(Engine {
        shared: shared.clone(),
        // SAFETY: host outlives this tool_run call (single-threaded use).
        host: HostPtr(unsafe { std::mem::transmute::<*mut dyn ToolHost, *mut (dyn ToolHost + 'static)>(host as *mut dyn ToolHost) }),
        wasm_memory: limits.wasm_memory.max(0) as usize,
        call_count: req.calls.len(),
        stopped_flag: stopped_flag.clone(),
    });
    let rt = match rquickjs::Runtime::new() {
        Ok(rt) => rt,
        Err(_) => return tool_host::answer_of(b'E', b"out of memory"),
    };
    if limits.memory > 0 {
        rt.set_memory_limit(limits.memory as usize);
    }
    if limits.stack > 0 {
        rt.set_max_stack_size(limits.stack as usize);
    }
    {
        let sh2 = shared.clone();
        let sf = stopped_flag.clone();
        rt.set_interrupt_handler(Some(Box::new(move || {
            let mut guard = sh2.lock().unwrap();
            guard.run.interrupt(sf.load(Ordering::SeqCst), now_ms())
        })));
    }
    let ctx = match rquickjs::Context::full(&rt) {
        Ok(c) => c,
        Err(_) => return tool_host::answer_of(b'E', b"out of memory"),
    };

    ctx.with(|cx| {
        let globals = cx.globals();
        // Evaluate top-level first (the C++ compile context still has eval);
        // sandbox globals are stripped afterwards, before main runs.
        let src_lit = serde_json::to_string(req.source).unwrap_or_else(|_| "\"\"".to_string());
        let src_err: String = cx
            .eval(format!(
                "(function(){{ try {{ (0,eval)({src_lit}); return ''; }} catch (e) {{ return String(e && e.message || e); }} }})()"
            ))
            .unwrap_or_else(|_| "out of memory".to_string());
        if !src_err.is_empty() {
            return failure_message(&shared, &src_err, "");
        }
        for g in GONE_GLOBALS {
            let _: Result<(), JsError> = cx.eval(format!("try {{ delete globalThis[{g:?}]; }} catch (e) {{}}"));
        }
        let main_fn: JsValue = match globals.get(req.function) {
            Ok(v) => v,
            Err(_) => return tool_host::answer_of(b'E', format!("main.js has no function {}", req.function).as_bytes()),
        };
        if !main_fn.is_function() {
            return tool_host::answer_of(b'E', format!("main.js has no function {}", req.function).as_bytes());
        }
        let args_parsed: serde_json::Value = match serde_json::from_str(req.args_json) {
            Ok(v) => v,
            Err(_) => return tool_host::answer_of(b'E', b"bad arguments"),
        };
        let args_arr = match &args_parsed {
            serde_json::Value::Array(items) if items.len() <= 8 => items.clone(),
            _ => return tool_host::answer_of(b'E', b"bad arguments"),
        };
        let am = match Object::new(cx.clone()) {
            Ok(o) => o,
            Err(_) => return tool_host::answer_of(b'E', b"out of memory"),
        };
        for (i, raw_name) in req.calls.iter().enumerate() {
            let mut target = am.clone();
            let leaf: &str = match raw_name.find('.') {
                Some(dot) => {
                    let space = &raw_name[..dot];
                    if space.is_empty() {
                        return tool_host::answer_of(b'E', b"bad request");
                    }
                    let inner: JsValue = match am.get::<_, JsValue>(space) {
                        Ok(v) if v.as_object().is_some() => v,
                        _ => match Object::new(cx.clone()) {
                            Ok(o) => {
                                let _ = am.set(space, o.clone());
                                o.into()
                            }
                            Err(_) => return tool_host::answer_of(b'E', b"out of memory"),
                        },
                    };
                    target = inner.as_object().unwrap().clone();
                    &raw_name[dot + 1..]
                }
                None => *raw_name,
            };
            let call_fn = match make_host_fn(cx.clone(), engine.clone(), i) {
                Ok(f) => f,
                Err(_) => return tool_host::answer_of(b'E', b"out of memory"),
            };
            if target.set(leaf, call_fn).is_err() {
                return tool_host::answer_of(b'E', b"bad request");
            }
        }
        {
            let wasm_obj = match Object::new(cx.clone()) {
                Ok(o) => o,
                Err(_) => return tool_host::answer_of(b'E', b"out of memory"),
            };
            let load_fn = match make_load_fn(cx.clone(), engine.clone()) {
                Ok(f) => f,
                Err(_) => return tool_host::answer_of(b'E', b"out of memory"),
            };
            let _ = wasm_obj.set("load", load_fn);
            let _ = am.set("wasm", wasm_obj);
        }
        freeze(&cx, &am);
        let mut call_args: Vec<JsValue> = Vec::new();
        for a in &args_arr {
            match serde_to_value(cx.clone(), a) {
                Ok(v) => call_args.push(v),
                Err(_) => return tool_host::answer_of(b'E', b"bad arguments"),
            }
        }
        call_args.push(am.into());
        let main_typed: Function = main_fn.as_function().unwrap().clone();
        // Call through a JS try/catch harness so Rust-thrown host errors
        // surface with their message/stack (rquickjs Error::Exception is
        // opaque, mirroring tool_core.c failure()'s JS_GetException).
        enum CallOutcome<'j> {
            Value(JsValue<'j>),
            Thrown(String, String),
            Infra(JsError),
        }
        let outcome: CallOutcome = (|| {
            let g = cx.globals();
            if let Err(e) = g.set("__am_main__", main_typed) {
                return CallOutcome::Infra(e);
            }
            let arr = match Array::new(cx.clone()) {
                Ok(a) => a,
                Err(e) => return CallOutcome::Infra(e),
            };
            for (i, a) in call_args.iter().enumerate() {
                if let Err(e) = arr.set(i, a.clone()) {
                    return CallOutcome::Infra(e);
                }
            }
            if let Err(e) = g.set("__am_args__", arr) {
                return CallOutcome::Infra(e);
            }
            let r: Result<Object, JsError> = cx.eval(
                "(function(){ try { return {v: globalThis.__am_main__(...globalThis.__am_args__)}; } catch (e) { return {e: String(e && e.message || e), s: String(e && e.stack || '')}; } })()",
            );
            let _ = cx.eval::<(), _>("delete globalThis.__am_main__; delete globalThis.__am_args__;");
            match r {
                Err(e) => CallOutcome::Infra(e),
                Ok(obj) => match obj.get::<_, String>("e") {
                    Ok(msg) => {
                        let stack = obj.get::<_, String>("s").unwrap_or_default();
                        CallOutcome::Thrown(msg, stack)
                    }
                    Err(_) => match obj.get::<_, JsValue>("v") {
                        Ok(v) => CallOutcome::Value(v),
                        Err(e) => CallOutcome::Infra(e),
                    },
                },
            }
        })();
        {
            let sh = shared.lock().unwrap();
            if sh.run.why != Why::None {
                return tool_host::answer_of(sh.run.why.answer_kind(), sh.run.why.reason().as_bytes());
            }
        }
        match outcome {
            CallOutcome::Infra(e) => failure_answer(&shared, &e, cx),
            CallOutcome::Thrown(msg, stack) => failure_message(&shared, &msg, &stack),
            CallOutcome::Value(value) => {
                if value.is_undefined() {
                    tool_host::answer_of(b'R', b"null")
                } else {
                    let s = value_to_serde(&value);
                    let text = serde_json::to_string(&s).unwrap_or_else(|_| "null".to_string());
                    if text.len() > MAX_MESSAGE {
                        tool_host::answer_of(b'E', b"the result is too large")
                    } else {
                        tool_host::answer_of(b'R', text.as_bytes())
                    }
                }
            }
        }
    })
}

fn failure_message(shared: &Arc<Mutex<Shared>>, msg: &str, stack: &str) -> Vec<u8> {
    let (why, fuel, stopped) = {
        let sh = shared.lock().unwrap();
        (sh.run.why, sh.wasm_fuel, sh.stopped)
    };
    let mut why = why;
    if why == Why::None && fuel <= 0 {
        why = Why::Total;
    }
    if why == Why::None && stopped {
        why = Why::Stopped;
    }
    if why != Why::None {
        return tool_host::answer_of(why.answer_kind(), why.reason().as_bytes());
    }
    let mut text = if msg.is_empty() { "out of memory".to_string() } else { msg.to_string() };
    if !stack.is_empty() {
        text.push('\n');
        text.push_str(stack);
    }
    tool_host::answer_of(b'E', text.as_bytes())
}

fn failure_answer(shared: &Arc<Mutex<Shared>>, err: &JsError, cx: Ctx<'_>) -> Vec<u8> {
    // rquickjs Error::Exception carries no value; re-run a probe eval is not
    // possible for the original failure, so fall back to its Display text
    // unless it is the generic exception marker.
    let msg = format!("{err}");
    if msg.contains("Exception generated by QuickJS") {
        let (why, fuel, stopped) = {
            let sh = shared.lock().unwrap();
            (sh.run.why, sh.wasm_fuel, sh.stopped)
        };
        let mut why = why;
        if why == Why::None && fuel <= 0 {
            why = Why::Total;
        }
        if why == Why::None && stopped {
            why = Why::Stopped;
        }
        if why != Why::None {
            return tool_host::answer_of(why.answer_kind(), why.reason().as_bytes());
        }
        let _ = cx;
        return tool_host::answer_of(b'E', b"out of memory");
    }
    failure_message(shared, &msg, "")
}

#[cfg(test)]
mod tests {
    use super::*;

    struct EchoHost {
        files: std::collections::HashMap<String, Vec<u8>>,
    }

    impl ToolHost for EchoHost {
        fn call(&mut self, index: usize, json: &str) -> Option<Vec<u8>> {
            match index {
                0 => Some(format!("R{{\"echo\":{json}}}").into_bytes()),
                _ => Some(b"Eboom".to_vec()),
            }
        }
        fn stopped(&self) -> bool {
            false
        }
        fn file(&self, name: &str) -> Option<Vec<u8>> {
            self.files.get(name).cloned()
        }
    }

    fn limits() -> ToolLimits {
        ToolLimits::from_array(&[1 << 20, 1 << 20, 100_000, 1_000_000, 60_000, 1_000_000, 1 << 20, 4])
    }

    #[test]
    fn runs_tool_with_host_call() {
        let mut host = EchoHost { files: Default::default() };
        let req = ToolRequest {
            source: "function main(x, am) { return {v: am.echo(x), dbl: x*2}; }",
            args_json: "[21]",
            function: "main",
            calls: &["echo"],
            limits: limits(),
        };
        let out = tool_run(&req, &mut host);
        assert_eq!(out[0], b'R', "{}", String::from_utf8_lossy(&out));
        let v: serde_json::Value = serde_json::from_slice(&out[1..]).unwrap();
        assert_eq!(v["dbl"], 42);
        assert_eq!(v["v"]["echo"][0], 21);
    }

    #[test]
    fn missing_function_and_loops() {
        let mut host = EchoHost { files: Default::default() };
        let req = ToolRequest {
            source: "function other() { return 1; }",
            args_json: "[]",
            function: "main",
            calls: &[],
            limits: limits(),
        };
        let out = tool_run(&req, &mut host);
        assert_eq!(out[0], b'E');
        assert!(String::from_utf8_lossy(&out).contains("no function"));

        let tight = ToolLimits { ticks_total: 20, ..limits() };
        let req2 = ToolRequest {
            source: "function main(am) { let s=0; for(;;) s++; return s; }",
            args_json: "[]",
            function: "main",
            calls: &[],
            limits: tight,
        };
        let out2 = tool_run(&req2, &mut host);
        assert_eq!(out2[0], b'L', "{}", String::from_utf8_lossy(&out2));
    }

    #[test]
    fn wasm_load_missing_file() {
        let mut host = EchoHost { files: Default::default() };
        let req = ToolRequest {
            source: "function main(am) { return am.wasm.load('nope.wasm'); }",
            args_json: "[]",
            function: "main",
            calls: &[],
            limits: limits(),
        };
        let out = tool_run(&req, &mut host);
        assert_eq!(out[0], b'E');
        assert!(String::from_utf8_lossy(&out).contains("not a .wasm file"), "{}", String::from_utf8_lossy(&out));
    }

    // (module) (func (export "add") (param i32 i32) (result i32) local.get 0 local.get 1 i32.add)
    const ADD_MODULE: &[u8] = &[
        0x00, 0x61, 0x73, 0x6D, 0x01, 0x00, 0x00, 0x00, 0x01, 0x07, 0x01, 0x60, 0x02, 0x7F, 0x7F, 0x01, 0x7F, 0x03, 0x02, 0x01, 0x00, 0x07, 0x07, 0x01, 0x03, 0x61, 0x64, 0x64, 0x00,
        0x00, 0x0A, 0x09, 0x01, 0x07, 0x00, 0x20, 0x00, 0x20, 0x01, 0x6A, 0x0B,
    ];

    #[test]
    fn wasm_load_and_call() {
        let mut files = std::collections::HashMap::new();
        files.insert("math.wasm".to_string(), ADD_MODULE.to_vec());
        let mut host = EchoHost { files };
        let req = ToolRequest {
            source: "function main(am) { const m = am.wasm.load('math.wasm'); return {sum: m.call('add', 19, 23), names: m.exports}; }",
            args_json: "[]",
            function: "main",
            calls: &[],
            limits: limits(),
        };
        let out = tool_run(&req, &mut host);
        assert_eq!(out[0], b'R', "{}", String::from_utf8_lossy(&out));
        let v: serde_json::Value = serde_json::from_slice(&out[1..]).unwrap();
        assert_eq!(v["sum"], 42);
        assert_eq!(v["names"][0], "add");
    }

    #[test]
    fn dotted_namespace_call() {
        let mut host = EchoHost { files: Default::default() };
        let req = ToolRequest {
            source: "function main(am) { return am.deep.echo(7); }",
            args_json: "[]",
            function: "main",
            calls: &["deep.echo"],
            limits: limits(),
        };
        let out = tool_run(&req, &mut host);
        assert_eq!(out[0], b'R', "{}", String::from_utf8_lossy(&out));
    }
}
