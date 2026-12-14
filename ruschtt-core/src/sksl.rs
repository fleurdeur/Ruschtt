//! Minimal SkSL interpreter (CPU): executes the shader effects in
//! `shared/assets/effects/*.json` on `RgbaImage`s. Covers the SkSL subset
//! those shaders use: scalar/vector/matrix types, uniforms, global consts,
//! helper functions, if/for control flow, swizzles, `shader.eval`, and the
//! common builtins. Unsupported constructs return Err at compile time.

use crate::image::RgbaImage;
use std::collections::HashMap;
use std::rc::Rc;

// ---- values -----------------------------------------------------------------

#[derive(Clone, Debug)]
pub enum Value {
    F(f64),
    V(Vec<f32>),
    I(i64),
    B(bool),
    Mat(Vec<f32>), // column-major, n*n
    Arr(Vec<Value>),
    Img(Rc<RgbaImage>),
    Void,
}

#[derive(Clone, Debug)]
pub enum UniformVal {
    F(f64),
    V(Vec<f32>),
    I(i64),
    B(bool),
    Arr(Vec<UniformVal>),
}

impl UniformVal {
    pub fn f(x: f64) -> Self {
        UniformVal::F(x)
    }
    pub fn vec2(x: f32, y: f32) -> Self {
        UniformVal::V(vec![x, y])
    }
    pub fn vec4(x: f32, y: f32, z: f32, w: f32) -> Self {
        UniformVal::V(vec![x, y, z, w])
    }
    fn to_value(&self) -> Value {
        match self {
            UniformVal::F(x) => Value::F(*x),
            UniformVal::V(v) => Value::V(v.clone()),
            UniformVal::I(i) => Value::I(*i),
            UniformVal::B(b) => Value::B(*b),
            UniformVal::Arr(items) => Value::Arr(items.iter().map(|u| u.to_value()).collect()),
        }
    }
}

fn as_f(v: &Value) -> f64 {
    match v {
        Value::F(x) => *x,
        Value::I(i) => *i as f64,
        Value::B(b) => {
            if *b { 1.0 } else { 0.0 }
        }
        Value::V(v) => v.first().cloned().unwrap_or(0.0) as f64,
        _ => 0.0,
    }
}
fn as_vec(v: &Value) -> Option<Vec<f32>> {
    match v {
        Value::V(v) => Some(v.clone()),
        Value::F(x) => Some(vec![*x as f32]),
        Value::I(i) => Some(vec![*i as f32]),
        _ => None,
    }
}
fn truthy(v: &Value) -> bool {
    match v {
        Value::B(b) => *b,
        Value::F(x) => *x != 0.0,
        Value::I(i) => *i != 0,
        _ => false,
    }
}

// ---- lexer --------------------------------------------------------------------

#[derive(Clone, Debug, PartialEq)]
enum Tok {
    Ident(String),
    Num(f64),
    Sym(String),
}

fn lex(src: &str) -> Result<Vec<Tok>, String> {
    let b = src.as_bytes();
    let mut out = Vec::new();
    let mut i = 0;
    while i < b.len() {
        let c = b[i] as char;
        if c.is_whitespace() {
            i += 1;
            continue;
        }
        if c == '/' && i + 1 < b.len() && b[i + 1] == b'/' {
            while i < b.len() && b[i] != b'\n' {
                i += 1;
            }
            continue;
        }
        if c == '/' && i + 1 < b.len() && b[i + 1] == b'*' {
            i += 2;
            while i + 1 < b.len() && !(b[i] == b'*' && b[i + 1] == b'/') {
                i += 1;
            }
            i = (i + 2).min(b.len());
            continue;
        }
        if c.is_ascii_alphabetic() || c == '_' {
            let start = i;
            while i < b.len() && ((b[i] as char).is_ascii_alphanumeric() || b[i] == b'_') {
                i += 1;
            }
            out.push(Tok::Ident(src[start..i].to_string()));
            continue;
        }
        if c.is_ascii_digit() || (c == '.' && i + 1 < b.len() && (b[i + 1] as char).is_ascii_digit()) {
            let start = i;
            while i < b.len() {
                let ch = b[i] as char;
                if ch.is_ascii_digit() || ch == '.' || ch == 'e' || ch == 'E' || ((ch == '-' || ch == '+') && i > start && (b[i - 1] == b'e' || b[i - 1] == b'E')) {
                    i += 1;
                } else {
                    break;
                }
            }
            let text = &src[start..i];
            let v: f64 = text.parse().map_err(|_| format!("bad number {text}"))?;
            out.push(Tok::Num(v));
            continue;
        }
        let two = if i + 1 < b.len() { &src[i..i + 2] } else { "" };
        if ["<=", ">=", "==", "!=", "&&", "||", "+=", "-=", "*=", "/=", "++", "--"].contains(&two) {
            out.push(Tok::Sym(two.to_string()));
            i += 2;
            continue;
        }
        out.push(Tok::Sym(c.to_string()));
        i += 1;
    }
    Ok(out)
}

// ---- AST ------------------------------------------------------------------------

#[derive(Clone, Debug)]
enum Expr {
    Num(f64),
    Int(i64),
    Bool(bool),
    Var(String),
    Binary(String, Box<Expr>, Box<Expr>),
    Unary(String, Box<Expr>),
    Ternary(Box<Expr>, Box<Expr>, Box<Expr>),
    Call(String, Vec<Expr>),
    MemberCall(Box<Expr>, String, Vec<Expr>),
    PostInc(Box<Expr>, f64),
    Member(Box<Expr>, String),
    Index(Box<Expr>, Box<Expr>),
}

#[derive(Clone, Debug)]
enum Stmt {
    Decl(String, String, Option<Expr>),
    Expr(Expr),
    Assign(Expr, String, Expr),
    If(Expr, Box<Stmt>, Option<Box<Stmt>>),
    For(Box<Stmt>, Option<Expr>, Option<Box<Stmt>>, Box<Stmt>),
    While(Expr, Box<Stmt>),
    Return(Option<Expr>),
    Break,
    Continue,
    Block(Vec<Stmt>),
    DeclList(Vec<Stmt>),
}

#[derive(Clone, Debug)]
struct FuncDef {
    ret: String,
    params: Vec<(String, String)>,
    quals: Vec<String>,
    body: Vec<Stmt>,
}

pub struct Program {
    uniforms: Vec<(String, String, bool)>, // name, type, is_shader
    globals: Vec<(String, Value)>,
    functions: HashMap<String, FuncDef>,
}

struct Parser {
    toks: Vec<Tok>,
    pos: usize,
}

const TYPES: [&str; 23] = [
    "float", "half", "int", "bool", "void", "float2", "float3", "float4", "half2", "half3", "half4", "int2", "int3", "int4", "bool2", "bool3",
    "bool4", "float2x2", "float3x3", "float4x4", "half2x2", "half3x3", "half4x4",
];

impl Parser {
    fn peek(&self) -> Option<&Tok> {
        self.toks.get(self.pos)
    }
    fn next(&mut self) -> Option<Tok> {
        let t = self.toks.get(self.pos).cloned();
        if t.is_some() {
            self.pos += 1;
        }
        t
    }
    fn at_sym(&self, s: &str) -> bool {
        matches!(self.peek(), Some(Tok::Sym(x)) if x == s)
    }
    fn at_ident(&self, s: &str) -> bool {
        matches!(self.peek(), Some(Tok::Ident(x)) if x == s)
    }
    fn eat_sym(&mut self, s: &str) -> bool {
        if self.at_sym(s) {
            self.pos += 1;
            true
        } else {
            false
        }
    }
    fn expect_sym(&mut self, s: &str) -> Result<(), String> {
        if self.eat_sym(s) {
            Ok(())
        } else {
            Err(format!("expected '{s}' at token {}", self.pos))
        }
    }
    fn ident(&mut self) -> Result<String, String> {
        match self.next() {
            Some(Tok::Ident(s)) => Ok(s),
            other => Err(format!("expected identifier, got {other:?}")),
        }
    }
    fn ty(&mut self) -> Result<String, String> {
        let t = self.ident()?;
        if t == "shader" {
            return Ok(t);
        }
        if TYPES.contains(&t.as_str()) {
            Ok(t)
        } else {
            Err(format!("unknown type {t}"))
        }
    }

    fn program(&mut self) -> Result<Program, String> {
        let mut prog = Program { uniforms: Vec::new(), globals: Vec::new(), functions: HashMap::new() };
        while self.peek().is_some() {
            // layout(...) prefix
            if self.at_ident("layout") {
                self.pos += 1;
                self.expect_sym("(")?;
                let mut depth = 1;
                while depth > 0 {
                    match self.next() {
                        Some(Tok::Sym(s)) if s == "(" => depth += 1,
                        Some(Tok::Sym(s)) if s == ")" => depth -= 1,
                        Some(_) => {}
                        None => return Err("unterminated layout".to_string()),
                    }
                }
            }
            let is_uniform = self.at_ident("uniform");
            if is_uniform {
                self.pos += 1;
            }
            let is_const = self.at_ident("const");
            if is_const {
                self.pos += 1;
            }
            let ty = self.ty()?;
            let name = self.ident()?;
            if self.at_sym("(") {
                // function
                self.pos += 1;
                let mut params = Vec::new();
                let mut quals = Vec::new();
                if !self.at_sym(")") {
                    loop {
                        let mut qual = String::new();
                        while self.at_ident("in") || self.at_ident("out") || self.at_ident("inout") {
                            qual = self.ident()?;
                        }
                        let pty = self.ty()?;
                        let pname = self.ident()?;
                        params.push((pty, pname));
                        quals.push(qual);
                        if !self.eat_sym(",") {
                            break;
                        }
                    }
                }
                self.expect_sym(")")?;
                let body = self.block()?;
                prog.functions.insert(name, FuncDef { ret: ty, params, quals, body });
            } else {
                let mut ty_full = ty.clone();
                if self.eat_sym("[") {
                    let size = match self.next() {
                        Some(Tok::Num(v)) => v as usize,
                        _ => 0,
                    };
                    self.expect_sym("]")?;
                    ty_full = format!("{ty}[{size}]");
                }
                let init = if self.eat_sym("=") {
                    Some(self.expr()?)
                } else {
                    None
                };
                self.expect_sym(";")?;
                if is_uniform {
                    prog.uniforms.push((name, ty_full, ty == "shader"));
                } else {
                    let default = match init {
                        Some(e) => {
                            let mut env = Env::new(&prog);
                            env.eval(&e)?
                        }
                        None => default_value(&ty_full),
                    };
                    prog.globals.push((name, default));
                }
            }
        }
        Ok(prog)
    }

    fn block(&mut self) -> Result<Vec<Stmt>, String> {
        self.expect_sym("{")?;
        let mut out = Vec::new();
        while !self.at_sym("}") {
            if self.peek().is_none() {
                return Err("unterminated block".to_string());
            }
            out.push(self.stmt()?);
        }
        self.pos += 1;
        Ok(out)
    }

    fn stmt(&mut self) -> Result<Stmt, String> {
        if self.at_sym("{") {
            return Ok(Stmt::Block(self.block()?));
        }
        if self.at_ident("if") {
            self.pos += 1;
            self.expect_sym("(")?;
            let c = self.expr()?;
            self.expect_sym(")")?;
            let then = self.stmt()?;
            let els = if self.at_ident("else") {
                self.pos += 1;
                Some(Box::new(self.stmt()?))
            } else {
                None
            };
            return Ok(Stmt::If(c, Box::new(then), els));
        }
        if self.at_ident("for") {
            self.pos += 1;
            self.expect_sym("(")?;
            let init = if self.at_sym(";") {
                self.pos += 1;
                Stmt::Expr(Expr::Num(0.0))
            } else {
                let s = self.stmt()?;
                s
            };
            let cond = if self.at_sym(";") { None } else { Some(self.expr()?) };
            self.expect_sym(";")?;
            let step = if self.at_sym(")") {
                None
            } else {
                let e = self.expr()?;
                if self.at_sym("=") || self.at_sym("+=") || self.at_sym("-=") || self.at_sym("*=") || self.at_sym("/=") {
                    let op = match self.next() {
                        Some(Tok::Sym(s)) => s,
                        _ => unreachable!(),
                    };
                    let rhs = self.expr()?;
                    Some(Box::new(Stmt::Assign(e, op, rhs)))
                } else {
                    Some(Box::new(Stmt::Expr(e)))
                }
            };
            self.expect_sym(")")?;
            let body = self.stmt()?;
            return Ok(Stmt::For(Box::new(init), cond, step, Box::new(body)));
        }
        if self.at_ident("while") {
            self.pos += 1;
            self.expect_sym("(")?;
            let c = self.expr()?;
            self.expect_sym(")")?;
            let body = self.stmt()?;
            return Ok(Stmt::While(c, Box::new(body)));
        }
        if self.at_ident("return") {
            self.pos += 1;
            if self.eat_sym(";") {
                return Ok(Stmt::Return(None));
            }
            let e = self.expr()?;
            self.expect_sym(";")?;
            return Ok(Stmt::Return(Some(e)));
        }
        if self.at_ident("break") {
            self.pos += 1;
            self.expect_sym(";")?;
            return Ok(Stmt::Break);
        }
        if self.at_ident("continue") {
            self.pos += 1;
            self.expect_sym(";")?;
            return Ok(Stmt::Continue);
        }
        // declaration?
        if let Some(Tok::Ident(t)) = self.peek().cloned() {
            if TYPES.contains(&t.as_str()) {
                let save = self.pos;
                self.pos += 1;
                if let Ok(name) = self.ident() {
                    if self.at_sym(";") || self.at_sym("=") || self.at_sym(",") || self.at_sym("[") {
                        // skip array size declarator
                        if self.at_sym("[") {
                            let mut depth = 0;
                            loop {
                                match self.next() {
                                    Some(Tok::Sym(s)) if s == "[" => depth += 1,
                                    Some(Tok::Sym(s)) if s == "]" => {
                                        depth -= 1;
                                        if depth == 0 {
                                            break;
                                        }
                                    }
                                    Some(_) => {}
                                    None => break,
                                }
                            }
                        }
                        let mut decls = Vec::new();
                        let init = if self.eat_sym("=") { Some(self.expr()?) } else { None };
                        decls.push(Stmt::Decl(t.clone(), name, init));
                        while self.eat_sym(",") {
                            let n2 = self.ident()?;
                            // skip array size on declarator
                            if self.at_sym("[") {
                                let mut depth = 0;
                                loop {
                                    match self.next() {
                                        Some(Tok::Sym(s)) if s == "[" => depth += 1,
                                        Some(Tok::Sym(s)) if s == "]" => {
                                            depth -= 1;
                                            if depth == 0 {
                                                break;
                                            }
                                        }
                                        Some(_) => {}
                                        None => break,
                                    }
                                }
                            }
                            let i2 = if self.eat_sym("=") { Some(self.expr()?) } else { None };
                            decls.push(Stmt::Decl(t.clone(), n2, i2));
                        }
                        self.expect_sym(";")?;
                        return Ok(if decls.len() == 1 { decls.into_iter().next().unwrap() } else { Stmt::DeclList(decls) });
                    }
                }
                self.pos = save;
            }
        }
        let e = self.expr()?;
        if self.at_sym("=") || self.at_sym("+=") || self.at_sym("-=") || self.at_sym("*=") || self.at_sym("/=") {
            let op = match self.next() {
                Some(Tok::Sym(s)) => s,
                _ => unreachable!(),
            };
            let rhs = self.expr()?;
            self.expect_sym(";")?;
            return Ok(Stmt::Assign(e, op, rhs));
        }
        self.expect_sym(";")?;
        Ok(Stmt::Expr(e))
    }

    fn expr(&mut self) -> Result<Expr, String> {
        self.ternary()
    }
    fn ternary(&mut self) -> Result<Expr, String> {
        let c = self.binary(1)?;
        if self.eat_sym("?") {
            let a = self.expr()?;
            self.expect_sym(":")?;
            let b = self.ternary()?;
            return Ok(Expr::Ternary(Box::new(c), Box::new(a), Box::new(b)));
        }
        Ok(c)
    }
    fn binary(&mut self, min_prec: i32) -> Result<Expr, String> {
        let mut lhs = self.unary()?;
        loop {
            let op = match self.peek() {
                Some(Tok::Sym(s)) => s.clone(),
                _ => break,
            };
            let prec = match op.as_str() {
                "||" => 1,
                "&&" => 2,
                "==" | "!=" => 3,
                "<" | ">" | "<=" | ">=" => 4,
                "+" | "-" => 5,
                "*" | "/" | "%" => 6,
                _ => break,
            };
            if prec < min_prec {
                break;
            }
            self.pos += 1;
            let rhs = self.binary(prec + 1)?;
            lhs = Expr::Binary(op, Box::new(lhs), Box::new(rhs));
        }
        Ok(lhs)
    }
    fn unary(&mut self) -> Result<Expr, String> {
        if self.at_sym("-") {
            self.pos += 1;
            return Ok(Expr::Unary("-".to_string(), Box::new(self.unary()?)));
        }
        if self.at_sym("!") {
            self.pos += 1;
            return Ok(Expr::Unary("!".to_string(), Box::new(self.unary()?)));
        }
        if self.at_sym("+") {
            self.pos += 1;
            return self.unary();
        }
        if self.at_sym("++") {
            self.pos += 1;
            let e = self.unary()?;
            return Ok(Expr::Binary("+".to_string(), Box::new(Expr::PostInc(Box::new(e), 1.0)), Box::new(Expr::Num(1.0))));
        }
        if self.at_sym("--") {
            self.pos += 1;
            let e = self.unary()?;
            return Ok(Expr::Binary("-".to_string(), Box::new(Expr::PostInc(Box::new(e), -1.0)), Box::new(Expr::Num(1.0))));
        }
        self.postfix()
    }
    fn postfix(&mut self) -> Result<Expr, String> {
        let mut e = self.primary()?;
        loop {
            if self.at_sym(".") {
                self.pos += 1;
                let m = self.ident()?;
                if self.at_sym("(") {
                    self.pos += 1;
                    let mut args = Vec::new();
                    if !self.at_sym(")") {
                        loop {
                            args.push(self.expr()?);
                            if !self.eat_sym(",") {
                                break;
                            }
                        }
                    }
                    self.expect_sym(")")?;
                    e = Expr::MemberCall(Box::new(e), m, args);
                } else {
                    e = Expr::Member(Box::new(e), m);
                }
                continue;
            }
            if self.at_sym("[") {
                self.pos += 1;
                let idx = self.expr()?;
                self.expect_sym("]")?;
                e = Expr::Index(Box::new(e), Box::new(idx));
                continue;
            }
            if self.at_sym("++") || self.at_sym("--") {
                let op = match self.next() {
                    Some(Tok::Sym(s)) => s,
                    _ => unreachable!(),
                };
                e = Expr::PostInc(Box::new(e), if op == "++" { 1.0 } else { -1.0 });
                continue;
            }
            break;
        }
        Ok(e)
    }
    fn primary(&mut self) -> Result<Expr, String> {
        match self.next() {
            Some(Tok::Num(v)) => {
                // integer literal if no dot/exp and fits (heuristic: token text lost; treat whole-valued small as float, loops coerce)
                Ok(Expr::Num(v))
            }
            Some(Tok::Ident(name)) => {
                if name == "true" {
                    return Ok(Expr::Bool(true));
                }
                if name == "false" {
                    return Ok(Expr::Bool(false));
                }
                if self.at_sym("(") {
                    self.pos += 1;
                    let mut args = Vec::new();
                    if !self.at_sym(")") {
                        loop {
                            args.push(self.expr()?);
                            if !self.eat_sym(",") {
                                break;
                            }
                        }
                    }
                    self.expect_sym(")")?;
                    return Ok(Expr::Call(name, args));
                }
                Ok(Expr::Var(name))
            }
            Some(Tok::Sym(s)) if s == "(" => {
                let e = self.expr()?;
                self.expect_sym(")")?;
                Ok(e)
            }
            other => Err(format!("unexpected token {other:?}")),
        }
    }
}

fn default_value(ty: &str) -> Value {
    if let Some((elem, size)) = ty.split_once('[') {
        let n: usize = size.trim_end_matches(']').parse().unwrap_or(0);
        return Value::Arr(vec![default_value(elem); n]);
    }
    match ty {
        "int" => Value::I(0),
        "bool" => Value::B(false),
        "float2x2" | "half2x2" => Value::Mat(vec![0.0; 4]),
        "float4x4" | "half4x4" => Value::Mat(vec![0.0; 16]),
        "float3x3" | "half3x3" => Value::Mat(vec![0.0; 9]),
        "float2" | "half2" | "int2" => Value::V(vec![0.0, 0.0]),
        "float3" | "half3" | "int3" => Value::V(vec![0.0; 3]),
        "float4" | "half4" | "int4" => Value::V(vec![0.0; 4]),
        _ => Value::F(0.0),
    }
}

// ---- evaluator ------------------------------------------------------------------

enum Flow {
    Normal,
    Break,
    Continue,
    Return(Value),
}

struct Env<'p> {
    prog: &'p Program,
    scopes: Vec<HashMap<String, Value>>,
    steps: u64,
    depth: usize,
}

impl<'p> Env<'p> {
    fn new(prog: &'p Program) -> Env<'p> {
        let mut scopes = vec![HashMap::new()];
        for (name, v) in &prog.globals {
            scopes[0].insert(name.clone(), v.clone());
        }
        Env { prog, scopes, steps: 0, depth: 0 }
    }
    fn tick(&mut self) -> Result<(), String> {
        self.steps += 1;
        if self.steps > 20_000_000 {
            return Err("shader step budget exceeded".to_string());
        }
        Ok(())
    }
    fn get(&self, name: &str) -> Result<Value, String> {
        for sc in self.scopes.iter().rev() {
            if let Some(v) = sc.get(name) {
                return Ok(v.clone());
            }
        }
        Err(format!("undefined variable {name}"))
    }
    fn set_existing(&mut self, name: &str, v: Value) -> Result<(), String> {
        for sc in self.scopes.iter_mut().rev() {
            if sc.contains_key(name) {
                sc.insert(name.to_string(), v);
                return Ok(());
            }
        }
        Err(format!("assignment to undefined {name}"))
    }
    fn declare(&mut self, name: &str, v: Value) {
        self.scopes.last_mut().unwrap().insert(name.to_string(), v);
    }

    fn eval(&mut self, e: &Expr) -> Result<Value, String> {
        self.tick()?;
        match e {
            Expr::Num(v) => Ok(Value::F(*v)),
            Expr::Int(i) => Ok(Value::I(*i)),
            Expr::Bool(b) => Ok(Value::B(*b)),
            Expr::Var(name) => self.get(name),
            Expr::Unary(op, x) => {
                let v = self.eval(x)?;
                Ok(match (op.as_str(), &v) {
                    ("-", Value::F(f)) => Value::F(-f),
                    ("-", Value::I(i)) => Value::I(-i),
                    ("-", Value::V(vs)) => Value::V(vs.iter().map(|c| -c).collect()),
                    ("!", other) => Value::B(!truthy(other)),
                    _ => v,
                })
            }
            Expr::Ternary(c, a, b) => {
                let cv = self.eval(c)?;
                if truthy(&cv) {
                    self.eval(a)
                } else {
                    self.eval(b)
                }
            }
            Expr::Binary(op, l, r) => {
                if op == "&&" {
                    let lv = self.eval(l)?;
                    if !truthy(&lv) {
                        return Ok(Value::B(false));
                    }
                    return Ok(Value::B(truthy(&self.eval(r)?)));
                }
                if op == "||" {
                    let lv = self.eval(l)?;
                    if truthy(&lv) {
                        return Ok(Value::B(true));
                    }
                    return Ok(Value::B(truthy(&self.eval(r)?)));
                }
                let lv = self.eval(l)?;
                let rv = self.eval(r)?;
                binary_op(op, lv, rv)
            }
            Expr::Member(base, swz) => {
                // shader.eval handled in Call; here plain swizzle reads.
                let v = self.eval(base)?;
                swizzle_read(&v, swz)
            }
            Expr::Index(base, idx) => {
                let v = self.eval(base)?;
                let i = self.eval(idx)?;
                let n = as_f(&i) as usize;
                match &v {
                    Value::Arr(items) => Ok(items.get(n).cloned().unwrap_or(Value::F(0.0))),
                    Value::V(vs) => Ok(Value::F(vs.get(n).cloned().unwrap_or(0.0) as f64)),
                    Value::Mat(m) => {
                        let dim = (m.len() as f32).sqrt() as usize;
                        Ok(Value::V((0..dim).map(|r| m.get(n * dim + r).cloned().unwrap_or(0.0)).collect()))
                    }
                    _ => Ok(Value::F(0.0)),
                }
            }
            Expr::Call(name, args) => self.call(name, args),
            Expr::MemberCall(base, member, args) => self.call_member(base, member, args),
            Expr::PostInc(base, delta) => {
                let cur = self.eval(base)?;
                let next = match &cur {
                    Value::I(i) => Value::I(i + *delta as i64),
                    _ => Value::F(as_f(&cur) + delta),
                };
                self.assign(base, next)?;
                Ok(cur)
            }
        }
    }

    fn call(&mut self, name: &str, args: &[Expr]) -> Result<Value, String> {
        // shader.eval(coord)
        if name == "eval" {
            return Err("eval without shader base".to_string());
        }
        if let Some(f) = self.prog.functions.get(name) {
            if self.depth > 64 {
                return Err("call depth exceeded".to_string());
            }
            let mut vals = Vec::new();
            for a in args {
                vals.push(self.eval(a)?);
            }
            self.depth += 1;
            self.scopes.push(HashMap::new());
            for ((_, pname), v) in f.params.iter().zip(vals) {
                self.declare(pname, v);
            }
            let body = f.body.clone();
            let quals = f.quals.clone();
            let mut flow = Flow::Normal;
            for s in &body {
                flow = self.exec(s)?;
                if !matches!(flow, Flow::Normal) {
                    break;
                }
            }
            // out/inout params: copy back into caller variables.
            let mut copy_back: Vec<(String, String)> = Vec::new();
            for (i, q) in quals.iter().enumerate() {
                if (q == "out" || q == "inout") && i < args.len() {
                    if let Expr::Var(caller) = &args[i] {
                        copy_back.push((f.params[i].1.clone(), caller.clone()));
                    }
                }
            }
            let mut out_vals: Vec<(String, Value)> = Vec::new();
            for (pname, caller) in &copy_back {
                if let Ok(v) = self.get(pname) {
                    out_vals.push((caller.clone(), v));
                }
            }
            self.scopes.pop();
            self.depth -= 1;
            for (caller, v) in out_vals {
                let _ = self.set_existing(&caller, v);
            }
            return Ok(match flow {
                Flow::Return(v) => v,
                _ => Value::Void,
            });
        }
        // constructors
        if is_type_name(name) {
            let mut vals = Vec::new();
            for a in args {
                vals.push(self.eval(a)?);
            }
            return construct(name, vals);
        }
        // builtins
        let mut vals = Vec::new();
        for a in args {
            vals.push(self.eval(a)?);
        }
        builtin(name, vals)
    }

    fn call_member(&mut self, base: &Expr, member: &str, args: &[Expr]) -> Result<Value, String> {
        if member == "eval" {
            let bv = self.eval(base)?;
            let coordv = if args.is_empty() { Value::Void } else { self.eval(&args[0])? };
            if let Value::Img(img) = &bv {
                let cv = as_vec(&coordv).unwrap_or_default();
                let (x, y) = (cv.first().cloned().unwrap_or(0.0), cv.get(1).cloned().unwrap_or(0.0));
                let c = img.sample_f(x - 0.5, y - 0.5);
                return Ok(Value::V(vec![c[0] / 255.0, c[1] / 255.0, c[2] / 255.0, c[3] / 255.0]));
            }
            return Err("eval on non-shader".to_string());
        }
        Err(format!("unsupported member call .{member}"))
    }

    fn exec(&mut self, s: &Stmt) -> Result<Flow, String> {
        self.tick()?;
        match s {
            Stmt::Decl(ty, name, init) => {
                let v = match init {
                    Some(e) => {
                        let v = self.eval(e)?;
                        coerce(v, ty)
                    }
                    None => default_value(ty),
                };
                self.declare(name, v);
                Ok(Flow::Normal)
            }
            Stmt::Expr(e) => {
                self.eval(e)?;
                Ok(Flow::Normal)
            }
            Stmt::Assign(lhs, op, rhs) => {
                let rv = self.eval(rhs)?;
                let rv = if op == "=" {
                    rv
                } else {
                    let cur = self.eval(lhs)?;
                    let bop = match op.as_str() {
                        "+=" => "+",
                        "-=" => "-",
                        "*=" => "*",
                        "/=" => "/",
                        _ => "=",
                    };
                    binary_op(bop, cur, rv)?
                };
                self.assign(lhs, rv)?;
                Ok(Flow::Normal)
            }
            Stmt::If(c, then, els) => {
                let cv = self.eval(c)?;
                if truthy(&cv) {
                    self.exec(then)
                } else if let Some(e) = els {
                    self.exec(e)
                } else {
                    Ok(Flow::Normal)
                }
            }
            Stmt::For(init, cond, step, body) => {
                self.scopes.push(HashMap::new());
                let mut flow = Flow::Normal;
                if let Err(e) = self.exec(init) {
                    self.scopes.pop();
                    return Err(e);
                }
                loop {
                    self.tick()?;
                    let go = match cond {
                        Some(c) => truthy(&self.eval(c)?),
                        None => true,
                    };
                    if !go {
                        break;
                    }
                    flow = self.exec(body)?;
                    match flow {
                        Flow::Break => {
                            flow = Flow::Normal;
                            break;
                        }
                        Flow::Return(_) => break,
                        _ => {}
                    }
                    if let Some(st) = step {
                        self.scopes.push(HashMap::new());
                        let r = self.exec(st);
                        self.scopes.pop();
                        if let Err(e) = r {
                            self.scopes.pop();
                            return Err(e);
                        }
                    }
                }
                self.scopes.pop();
                Ok(flow)
            }
            Stmt::While(c, body) => {
                let mut flow = Flow::Normal;
                loop {
                    self.tick()?;
                    if !truthy(&self.eval(c)?) {
                        break;
                    }
                    flow = self.exec(body)?;
                    match flow {
                        Flow::Break => {
                            flow = Flow::Normal;
                            break;
                        }
                        Flow::Return(_) => break,
                        _ => {}
                    }
                }
                Ok(flow)
            }
            Stmt::Return(e) => {
                let v = match e {
                    Some(x) => self.eval(x)?,
                    None => Value::Void,
                };
                Ok(Flow::Return(v))
            }
            Stmt::Break => Ok(Flow::Break),
            Stmt::Continue => Ok(Flow::Continue),
            Stmt::DeclList(stmts) => {
                let mut flow = Flow::Normal;
                for st in stmts {
                    flow = self.exec(st)?;
                    if !matches!(flow, Flow::Normal) {
                        break;
                    }
                }
                Ok(flow)
            }
            Stmt::Block(stmts) => {
                self.scopes.push(HashMap::new());
                let mut flow = Flow::Normal;
                for st in stmts {
                    flow = self.exec(st)?;
                    if !matches!(flow, Flow::Normal) {
                        break;
                    }
                }
                self.scopes.pop();
                Ok(flow)
            }
        }
    }

    fn assign(&mut self, lhs: &Expr, v: Value) -> Result<(), String> {
        match lhs {
            Expr::Var(name) => self.set_existing(name, v),
            Expr::Member(base, swz) => {
                // read-modify-write through swizzle
                if let Expr::Var(name) = &**base {
                    let cur = self.get(name)?;
                    let updated = swizzle_write(&cur, swz, &v);
                    return self.set_existing(name, updated);
                }
                Err("complex lvalue".to_string())
            }
            Expr::Index(base, idx) => {
                if let Expr::Var(name) = &**base {
                    let iv = self.eval(idx)?;
                    let n = as_f(&iv) as usize;
                    let cur = self.get(name)?;
                    if let Value::Arr(mut items) = cur.clone() {
                        while items.len() <= n {
                            items.push(Value::F(0.0));
                        }
                        items[n] = v;
                        return self.set_existing(name, Value::Arr(items));
                    }
                    let mut comps = as_vec(&cur).unwrap_or_default();
                    while comps.len() <= n {
                        comps.push(0.0);
                    }
                    comps[n] = as_f(&v) as f32;
                    return self.set_existing(name, Value::V(comps));
                }
                Err("complex index lvalue".to_string())
            }
            _ => Err("bad lvalue".to_string()),
        }
    }
}

fn is_type_name(name: &str) -> bool {
    TYPES.contains(&name) && name != "void"
}

fn coerce(v: Value, ty: &str) -> Value {
    match ty {
        "int" => Value::I(as_f(&v) as i64),
        "bool" => Value::B(truthy(&v)),
        "float" | "half" => Value::F(as_f(&v)),
        _ => {
            if let Value::F(f) = v {
                // scalar to vec broadcast for vec types
                if ty.ends_with('2') {
                    Value::V(vec![f as f32, f as f32])
                } else if ty.ends_with('3') && !ty.contains('x') {
                    Value::V(vec![f as f32; 3])
                } else if ty.ends_with('4') {
                    Value::V(vec![f as f32; 4])
                } else {
                    Value::F(f)
                }
            } else {
                v
            }
        }
    }
}

fn swizzle_index(c: char) -> Option<usize> {
    match c {
        'x' | 'r' | 's' => Some(0),
        'y' | 'g' | 't' => Some(1),
        'z' | 'b' | 'p' => Some(2),
        'w' | 'a' | 'q' => Some(3),
        _ => None,
    }
}

fn swizzle_read(v: &Value, swz: &str) -> Result<Value, String> {
    let comps = as_vec(v).ok_or_else(|| "swizzle on non-vector".to_string())?;
    let mut out: Vec<f32> = Vec::new();
    for c in swz.chars() {
        let i = swizzle_index(c).ok_or_else(|| format!("bad swizzle {swz}"))?;
        out.push(comps.get(i).cloned().unwrap_or(0.0));
    }
    if out.len() == 1 {
        Ok(Value::F(out[0] as f64))
    } else {
        Ok(Value::V(out))
    }
}

fn swizzle_write(v: &Value, swz: &str, val: &Value) -> Value {
    let mut comps = as_vec(v).unwrap_or_default();
    let vals = as_vec(val).unwrap_or_default();
    for (k, c) in swz.chars().enumerate() {
        if let Some(i) = swizzle_index(c) {
            while comps.len() <= i {
                comps.push(0.0);
            }
            comps[i] = vals.get(k).cloned().or_else(|| vals.first().cloned()).unwrap_or(0.0);
        }
    }
    Value::V(comps)
}

fn construct(ty: &str, args: Vec<Value>) -> Result<Value, String> {
    if ty.ends_with("x2") || ty.ends_with("x3") || ty.ends_with("x4") {
        let dim: usize = ty[ty.len() - 1..].parse().unwrap_or(3);
        let mut flat: Vec<f32> = Vec::new();
        for a in &args {
            match a {
                Value::Mat(m) => flat.extend_from_slice(m),
                _ => {
                    if let Some(vs) = as_vec(a) {
                        flat.extend(vs);
                    }
                }
            }
        }
        if flat.len() >= dim * dim {
            return Ok(Value::Mat(flat[..dim * dim].to_vec()));
        }
        if flat.len() == 1 {
            let d = flat[0];
            let mut m = vec![0.0f32; dim * dim];
            for i in 0..dim {
                m[i * dim + i] = d;
            }
            return Ok(Value::Mat(m));
        }
        return Err(format!("bad mat constructor for {ty}"));
    }
    if ty == "int" || ty == "bool" {
        return Ok(coerce(args.into_iter().next().unwrap_or(Value::F(0.0)), ty));
    }
    let mut flat: Vec<f32> = Vec::new();
    for a in &args {
        match a {
            Value::Mat(m) => flat.extend_from_slice(m),
            Value::Img(_) => return Err("shader in constructor".to_string()),
            _ => {
                if let Some(vs) = as_vec(a) {
                    flat.extend(vs);
                }
            }
        }
    }
    let want = match ty {
        "float2" | "half2" | "int2" | "bool2" => 2,
        "float3" | "half3" | "int3" | "bool3" => 3,
        "float4" | "half4" | "int4" | "bool4" => 4,
        _ => 1,
    };
    if want == 1 {
        return Ok(Value::F(flat.first().cloned().unwrap_or(0.0) as f64));
    }
    while flat.len() < want {
        flat.push(flat.last().cloned().unwrap_or(0.0));
    }
    Ok(Value::V(flat[..want].to_vec()))
}

fn binary_op(op: &str, l: Value, r: Value) -> Result<Value, String> {
    match op {
        "==" | "!=" | "<" | ">" | "<=" | ">=" => {
            let (a, b) = (as_f(&l), as_f(&r));
            let res = match op {
                "==" => a == b,
                "!=" => a != b,
                "<" => a < b,
                ">" => a > b,
                "<=" => a <= b,
                _ => a >= b,
            };
            if matches!(l, Value::V(_)) || matches!(r, Value::V(_)) {
                // componentwise compare -> bool vec as floats 0/1 (rare in practice)
                let (va, vb) = (as_vec(&l).unwrap_or_default(), as_vec(&r).unwrap_or_default());
                let n = va.len().max(vb.len());
                let mut out = Vec::new();
                for i in 0..n {
                    let (x, y) = (
                        va.get(i).cloned().unwrap_or(*va.first().unwrap_or(&0.0)),
                        vb.get(i).cloned().unwrap_or(*vb.first().unwrap_or(&0.0)),
                    );
                    let rr = match op {
                        "==" => x == y,
                        "!=" => x != y,
                        "<" => x < y,
                        ">" => x > y,
                        "<=" => x <= y,
                        _ => x >= y,
                    };
                    out.push(if rr { 1.0 } else { 0.0 });
                }
                return Ok(Value::V(out));
            }
            return Ok(Value::B(res));
        }
        _ => {}
    }
    // matrix ops (column-major storage, dim = sqrt(len))
    if let Value::Mat(m) = &l {
        let dim = (m.len() as f32).sqrt() as usize;
        if let Value::V(v) = &r {
            let mut out = vec![0.0f32; dim];
            for row in 0..dim {
                for col in 0..dim {
                    out[row] += m[col * dim + row] * v.get(col).cloned().unwrap_or(0.0);
                }
            }
            return Ok(Value::V(out));
        }
        if let Value::Mat(m2) = &r {
            if m2.len() == m.len() {
                let mut out = vec![0.0f32; dim * dim];
                for col in 0..dim {
                    for row in 0..dim {
                        let mut s = 0.0;
                        for k in 0..dim {
                            s += m[k * dim + row] * m2[col * dim + k];
                        }
                        out[col * dim + row] = s;
                    }
                }
                return Ok(Value::Mat(out));
            }
        }
        if let Value::F(s) = &r {
            return Ok(Value::Mat(m.iter().map(|x| (*x as f64 * s) as f32).collect()));
        }
    }
    if let Value::V(v) = &l {
        if let Value::Mat(m) = &r {
            let dim = (m.len() as f32).sqrt() as usize;
            let mut out = vec![0.0f32; dim];
            for col in 0..dim {
                for row in 0..dim {
                    out[col] += v.get(row).cloned().unwrap_or(0.0) * m[col * dim + row];
                }
            }
            return Ok(Value::V(out));
        }
    }
    let both_int = matches!(l, Value::I(_)) && matches!(r, Value::I(_));
    let arith = |a: f64, b: f64| -> f64 {
        match op {
            "+" => a + b,
            "-" => a - b,
            "*" => a * b,
            "/" => a / b,
            "%" => a % b,
            _ => 0.0,
        }
    };
    if let (Some(va), Some(vb)) = (as_vec(&l), as_vec(&r)) {
        if va.len() == 1 && vb.len() == 1 {
            let v = arith(va[0] as f64, vb[0] as f64);
            return Ok(if both_int { Value::I(v as i64) } else { Value::F(v) });
        }
        let n = va.len().max(vb.len());
        let mut out = Vec::with_capacity(n);
        for i in 0..n {
            let a = va.get(i).cloned().unwrap_or(*va.last().unwrap_or(&0.0)) as f64;
            let b = vb.get(i).cloned().unwrap_or(*vb.last().unwrap_or(&0.0)) as f64;
            out.push(arith(a, b) as f32);
        }
        return Ok(Value::V(out));
    }
    Err(format!("bad operands for {op}"))
}

fn builtin(name: &str, args: Vec<Value>) -> Result<Value, String> {
    let a = |i: usize| args.get(i).cloned().unwrap_or(Value::F(0.0));
    let f1 = |i: usize| as_f(&a(i));
    let vec_map = |i: usize, f: &dyn Fn(f64) -> f64| -> Value {
        match as_vec(&a(i)) {
            Some(vs) if vs.len() > 1 => Value::V(vs.iter().map(|x| f(*x as f64) as f32).collect()),
            _ => Value::F(f(f1(i))),
        }
    };
    let two = |f: &dyn Fn(f64, f64) -> f64| -> Value {
        match (as_vec(&a(0)), as_vec(&a(1))) {
            (Some(va), Some(vb)) if va.len() > 1 || vb.len() > 1 => {
                let n = va.len().max(vb.len());
                Value::V((0..n)
                    .map(|i| {
                        f(
                            va.get(i).cloned().unwrap_or(*va.last().unwrap_or(&0.0)) as f64,
                            vb.get(i).cloned().unwrap_or(*vb.last().unwrap_or(&0.0)) as f64,
                        ) as f32
                    })
                    .collect())
            }
            _ => Value::F(f(f1(0), f1(1))),
        }
    };
    Ok(match name {
        "clamp" => {
            let lo = f1(1);
            let hi = f1(2);
            let cl = |x: f64| x.max(lo.min(hi)).min(lo.max(hi));
            // vec-valued bounds: componentwise
            match (as_vec(&a(0)), as_vec(&a(1)), as_vec(&a(2))) {
                (Some(vs), Some(los), Some(his)) if vs.len() > 1 || los.len() > 1 || his.len() > 1 => {
                    let n = vs.len().max(los.len()).max(his.len());
                    Value::V((0..n)
                        .map(|i| {
                            let x = vs.get(i).cloned().unwrap_or(*vs.last().unwrap_or(&0.0)) as f64;
                            let l = los.get(i).cloned().unwrap_or(*los.last().unwrap_or(&0.0)) as f64;
                            let h = his.get(i).cloned().unwrap_or(*his.last().unwrap_or(&0.0)) as f64;
                            x.max(l.min(h)).min(l.max(h)) as f32
                        })
                        .collect())
                }
                _ => Value::F(cl(f1(0))),
            }
        }
        "premul" => {
            let vs = as_vec(&a(0)).unwrap_or_default();
            let alpha = vs.get(3).cloned().unwrap_or(1.0);
            Value::V(vec![
                vs.first().cloned().unwrap_or(0.0) * alpha,
                vs.get(1).cloned().unwrap_or(0.0) * alpha,
                vs.get(2).cloned().unwrap_or(0.0) * alpha,
                alpha,
            ])
        }
        "unpremul" => {
            let vs = as_vec(&a(0)).unwrap_or_default();
            let alpha = vs.get(3).cloned().unwrap_or(1.0);
            if alpha == 0.0 {
                Value::V(vec![0.0, 0.0, 0.0, 0.0])
            } else {
                Value::V(vec![
                    vs.first().cloned().unwrap_or(0.0) / alpha,
                    vs.get(1).cloned().unwrap_or(0.0) / alpha,
                    vs.get(2).cloned().unwrap_or(0.0) / alpha,
                    alpha,
                ])
            }
        }
        "mix" => {
            let t = f1(2);
            match (as_vec(&a(0)), as_vec(&a(1))) {
                (Some(va), Some(vb)) if va.len() > 1 || vb.len() > 1 => {
                    let n = va.len().max(vb.len());
                    Value::V((0..n)
                        .map(|i| {
                            let x = va.get(i).cloned().unwrap_or(*va.last().unwrap_or(&0.0)) as f64;
                            let y = vb.get(i).cloned().unwrap_or(*vb.last().unwrap_or(&0.0)) as f64;
                            (x + (y - x) * t) as f32
                        })
                        .collect())
                }
                _ => Value::F(f1(0) + (f1(1) - f1(0)) * t),
            }
        }
        "pow" => two(&|x, y| x.powf(y)),
        "min" => two(&f64::min),
        "max" => two(&f64::max),
        "mod" => two(&|x, y| x - y * (x / y).floor()),
        "step" => two(&|edge, x| if x < edge { 0.0 } else { 1.0 }),
        "atan2" => two(&f64::atan2),
        "log" => vec_map(0, &|x| x.ln()),
        "log2" => vec_map(0, &|x| x.log2()),
        "exp" => vec_map(0, &|x| x.exp()),
        "exp2" => vec_map(0, &|x| x.exp2()),
        "sqrt" => vec_map(0, &|x| x.sqrt()),
        "inversesqrt" => vec_map(0, &|x| 1.0 / x.sqrt()),
        "sin" => vec_map(0, &f64::sin),
        "cos" => vec_map(0, &f64::cos),
        "tan" => vec_map(0, &f64::tan),
        "asin" => vec_map(0, &f64::asin),
        "acos" => vec_map(0, &f64::acos),
        "atan" => vec_map(0, &f64::atan),
        "floor" => vec_map(0, &|x| x.floor()),
        "ceil" => vec_map(0, &|x| x.ceil()),
        "round" => vec_map(0, &|x| x.round()),
        "trunc" => vec_map(0, &|x| x.trunc()),
        "abs" => vec_map(0, &|x| x.abs()),
        "sign" => vec_map(0, &|x| x.signum()),
        "fract" => vec_map(0, &|x| x - x.floor()),
        "radians" => vec_map(0, &|x| x * std::f64::consts::PI / 180.0),
        "degrees" => vec_map(0, &|x| x * 180.0 / std::f64::consts::PI),
        "smoothstep" => {
            let (e0, e1) = (f1(0), f1(1));
            match as_vec(&a(2)) {
                Some(vs) if vs.len() > 1 => Value::V(vs
                    .iter()
                    .map(|x| {
                        let t = ((*x as f64 - e0) / (e1 - e0)).clamp(0.0, 1.0);
                        (t * t * (3.0 - 2.0 * t)) as f32
                    })
                    .collect()),
                _ => {
                    let t = ((f1(2) - e0) / (e1 - e0)).clamp(0.0, 1.0);
                    Value::F(t * t * (3.0 - 2.0 * t))
                }
            }
        }
        "length" => {
            let vs = as_vec(&a(0)).unwrap_or_default();
            Value::F(vs.iter().map(|x| (*x as f64).powi(2)).sum::<f64>().sqrt())
        }
        "distance" => {
            let (va, vb) = (as_vec(&a(0)).unwrap_or_default(), as_vec(&a(1)).unwrap_or_default());
            let s: f64 = va.iter().zip(&vb).map(|(x, y)| ((*x - *y) as f64).powi(2)).sum();
            Value::F(s.sqrt())
        }
        "dot" => {
            let (va, vb) = (as_vec(&a(0)).unwrap_or_default(), as_vec(&a(1)).unwrap_or_default());
            Value::F(va.iter().zip(&vb).map(|(x, y)| *x as f64 * *y as f64).sum())
        }
        "cross" => {
            let va = as_vec(&a(0)).unwrap_or_default();
            let vb = as_vec(&a(1)).unwrap_or_default();
            Value::V(vec![
                va.get(1).cloned().unwrap_or(0.0) * vb.get(2).cloned().unwrap_or(0.0) - va.get(2).cloned().unwrap_or(0.0) * vb.get(1).cloned().unwrap_or(0.0),
                va.get(2).cloned().unwrap_or(0.0) * vb.get(0).cloned().unwrap_or(0.0) - va.get(0).cloned().unwrap_or(0.0) * vb.get(2).cloned().unwrap_or(0.0),
                va.get(0).cloned().unwrap_or(0.0) * vb.get(1).cloned().unwrap_or(0.0) - va.get(1).cloned().unwrap_or(0.0) * vb.get(0).cloned().unwrap_or(0.0),
            ])
        }
        "normalize" => {
            let vs = as_vec(&a(0)).unwrap_or_default();
            let len = vs.iter().map(|x| (*x as f64).powi(2)).sum::<f64>().sqrt();
            if len > 0.0 {
                Value::V(vs.iter().map(|x| *x / len as f32).collect())
            } else {
                Value::V(vs)
            }
        }
        "reflect" => {
            let i = as_vec(&a(0)).unwrap_or_default();
            let n = as_vec(&a(1)).unwrap_or_default();
            let d: f64 = i.iter().zip(&n).map(|(x, y)| *x as f64 * *y as f64).sum();
            Value::V(i.iter().zip(&n).map(|(x, y)| (*x as f64 - 2.0 * d * *y as f64) as f32).collect())
        }
        "transpose" => match &a(0) {
            Value::Mat(m) => {
                let dim = (m.len() as f32).sqrt() as usize;
                let mut out = vec![0.0f32; dim * dim];
                for r in 0..dim {
                    for c in 0..dim {
                        out[c * dim + r] = m[r * dim + c];
                    }
                }
                Value::Mat(out)
            }
            _ => Value::Void,
        },
        "saturate" => match as_vec(&a(0)) {
            Some(vs) if vs.len() > 1 => Value::V(vs.iter().map(|x| (*x as f64).clamp(0.0, 1.0) as f32).collect()),
            _ => Value::F(f1(0).clamp(0.0, 1.0)),
        },
        "greaterThan" | "greaterThanEqual" | "lessThan" | "lessThanEqual" | "equal" | "notEqual" => {
            let (va, vb) = (as_vec(&a(0)).unwrap_or_default(), as_vec(&a(1)).unwrap_or_default());
            let n = va.len().max(vb.len()).max(1);
            let mut out = Vec::new();
            for i in 0..n {
                let x = va.get(i).cloned().unwrap_or(*va.last().unwrap_or(&0.0));
                let y = vb.get(i).cloned().unwrap_or(*vb.last().unwrap_or(&0.0));
                let r = match name {
                    "greaterThan" => x > y,
                    "greaterThanEqual" => x >= y,
                    "lessThan" => x < y,
                    "lessThanEqual" => x <= y,
                    "equal" => x == y,
                    _ => x != y,
                };
                out.push(if r { 1.0 } else { 0.0 });
            }
            if out.len() == 1 {
                Value::F(out[0] as f64)
            } else {
                Value::V(out)
            }
        }
        "all" => Value::B(as_vec(&a(0)).map(|vs| vs.iter().all(|x| *x != 0.0)).unwrap_or(false)),
        "any" => Value::B(as_vec(&a(0)).map(|vs| vs.iter().any(|x| *x != 0.0)).unwrap_or(false)),
        "isnan" => vec_map(0, &|x| if x.is_nan() { 1.0 } else { 0.0 }),
        "isinf" => vec_map(0, &|x| if x.is_infinite() { 1.0 } else { 0.0 }),
        _ => return Err(format!("unsupported builtin {name}")),
    })
}

// ---- public API -------------------------------------------------------------------

pub fn compile(source: &str) -> Result<Program, String> {
    let toks = lex(source)?;
    let mut p = Parser { toks, pos: 0 };
    p.program()
}

impl Program {
    pub fn uniforms(&self) -> &[(String, String, bool)] {
        &self.uniforms
    }
    pub fn has_main(&self) -> bool {
        self.functions.contains_key("main")
    }
}

/// Run a pointwise shader over an image: uniforms by name (missing -> 0),
/// `image` bound to the first shader uniform if present (name "image" or
/// the first declared shader uniform; extra shader uniforms sample the same
/// image unless overridden via `shaders`).
pub fn run_pointwise(
    prog: &Program,
    image: &RgbaImage,
    uniforms: &HashMap<String, UniformVal>,
    shaders: &HashMap<String, RgbaImage>,
) -> Result<RgbaImage, String> {
    let mut env = Env::new(prog);
    let mut shader_names: Vec<String> = Vec::new();
    for (name, ty, is_shader) in &prog.uniforms {
        if *is_shader {
            shader_names.push(name.clone());
            let img = shaders.get(name).unwrap_or(image);
            env.scopes[0].insert(name.clone(), Value::Img(Rc::new(img.clone())));
        } else {
            let v = uniforms.get(name).map(|u| coerce(u.to_value(), ty)).unwrap_or_else(|| default_value(ty));
            env.scopes[0].insert(name.clone(), v);
        }
    }
    let _ = shader_names;
    let main_def = prog.functions.get("main").ok_or_else(|| "no main function".to_string())?.clone();
    let mut out = RgbaImage::new(image.w, image.h, [0, 0, 0, 0]);
    for y in 0..image.h {
        for x in 0..image.w {
            env.scopes.push(HashMap::new());
            let coord_name = main_def.params.first().map(|p| p.1.clone()).unwrap_or_else(|| "coord".to_string());
            env.declare(&coord_name, Value::V(vec![x as f32 + 0.5, y as f32 + 0.5]));
            let mut flow = Flow::Normal;
            for s in &main_def.body {
                flow = env.exec(s)?;
                if !matches!(flow, Flow::Normal) {
                    break;
                }
            }
            env.scopes.pop();
            let v = match flow {
                Flow::Return(v) => v,
                _ => Value::F(0.0),
            };
            let comps = as_vec(&v).unwrap_or_default();
            let mut px = [0u8; 4];
            for i in 0..4 {
                let c = comps.get(i).cloned().unwrap_or(if i == 3 { 1.0 } else { 0.0 });
                px[i] = (c.clamp(0.0, 1.0) * 255.0).round() as u8;
            }
            out.set(x, y, px);
        }
    }
    Ok(out)
}

/// Convenience: compile + run in one call.
pub fn apply_sksl(
    source: &str,
    image: &RgbaImage,
    uniforms: &HashMap<String, UniformVal>,
) -> Result<RgbaImage, String> {
    let prog = compile(source)?;
    run_pointwise(&prog, image, uniforms, &HashMap::new())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn invert_shader() {
        let src = "uniform shader image; half4 main(float2 coord) { half4 c = image.eval(coord); return half4(1.0 - c.rgb, c.a); }";
        let img = RgbaImage::new(2, 1, [10, 20, 30, 255]);
        let out = apply_sksl(src, &img, &HashMap::new()).unwrap();
        // 1 - 10/255 = 245
        assert_eq!(out.get(0, 0), [245, 235, 225, 255]);
    }

    #[test]
    fn gain_and_helpers() {
        let src = "uniform shader image; uniform float gain; float sq(float x) { return x * x; } half4 main(float2 coord) { half4 c = image.eval(coord); return half4(clamp(c.rgb * gain, 0.0, 1.0), c.a); }";
        let img = RgbaImage::new(1, 1, [100, 100, 100, 255]);
        let mut u = HashMap::new();
        u.insert("gain".to_string(), UniformVal::F(2.0));
        let out = apply_sksl(src, &img, &u).unwrap();
        assert_eq!(out.get(0, 0)[0], 200);
    }

    #[test]
    fn loops_and_ternary() {
        let src = "uniform shader image; half4 main(float2 coord) { half4 c = image.eval(coord); float s = 0.0; for (int i = 0; i < 4; i++) { s += 0.25; } return s > 0.5 ? half4(c.rgb * s, c.a) : c; }";
        let img = RgbaImage::new(1, 1, [200, 100, 50, 255]);
        let out = apply_sksl(src, &img, &HashMap::new()).unwrap();
        assert_eq!(out.get(0, 0), [200, 100, 50, 255]);
    }

    #[test]
    fn member_eval_forms() {
        // image.eval with modified coord (blur tap)
        let src = "uniform shader image; half4 main(float2 coord) { half4 a = image.eval(coord + float2(1.0, 0.0)); half4 b = image.eval(coord); return mix(a, b, 0.5); }";
        let mut img = RgbaImage::new(2, 1, [0, 0, 0, 255]);
        img.set(1, 0, [255, 255, 255, 255]);
        let out = apply_sksl(src, &img, &HashMap::new()).unwrap();
        assert!(out.get(0, 0)[0] > 100, "{:?}", out.get(0, 0));
    }
}

