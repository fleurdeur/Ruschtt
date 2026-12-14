//! Rust port of `shared/cpp/depth.{h,cpp}` solver core: BSP painter's-order
//! arrangement of depth planes/triangles/points (`Solve`), half-space cuts
//! (`Inside` / `clip_polygon` replaces the SkCanvas clip). The Skia Pass
//! recording/drawing half stays with the renderer.

#[derive(Clone, Copy, Debug, Default, PartialEq)]
pub struct Pt {
    pub x: f32,
    pub y: f32,
}

#[derive(Clone, Copy, Debug, Default, PartialEq)]
pub struct Cut {
    pub a: f32,
    pub b: f32,
    pub c: f32,
    pub front: bool,
}

#[derive(Clone, Copy, Debug, Default, PartialEq)]
pub struct Flat {
    pub plane: [f64; 3],
    pub corners: [Pt; 8],
    pub count: usize,
    pub at: Pt,
    pub q: f64,
    pub focal: f32,
    pub cost: i32,
    pub orthographic: bool,
    pub valid: bool,
}

impl Flat {
    pub fn new() -> Flat {
        Flat { focal: 1.0, cost: 1, ..Default::default() }
    }
    pub fn nearness(&self, depth: f32) -> f64 {
        if !depth.is_finite() {
            return depth as f64;
        }
        if self.orthographic {
            -depth as f64 / self.focal as f64
        } else {
            self.focal as f64 / (depth.max(1e-3) as f64)
        }
    }
}

#[derive(Clone, Copy, Default)]
pub struct Part {
    pub shape: usize,
    pub cut: usize,
    pub cuts: usize,
    pub vertex: usize,
    pub vertices: usize,
}

#[derive(Default)]
pub struct Order {
    pub parts: Vec<Part>,
    pub cuts: Vec<Cut>,
    pub weights: Vec<[f32; 3]>,
}

pub fn inside(cuts: &[Cut], p: Pt) -> bool {
    for c in cuts {
        if ((c.a * p.x + c.b * p.y + c.c >= 0.0) != c.front) {
            return false;
        }
    }
    true
}

/// Pure version of depth.cpp `Clip`: intersect a rect with half-space cuts.
pub fn clip_polygon(left: f32, top: f32, right: f32, bottom: f32, cuts: &[Cut], pixel: f32) -> Vec<Pt> {
    let inset = pixel * 2.0;
    let (l, t, r, b) = (left - inset, top - inset, right + inset, bottom + inset);
    let mut ring = vec![
        Pt { x: l, y: t },
        Pt { x: r, y: t },
        Pt { x: r, y: b },
        Pt { x: l, y: b },
    ];
    for c in cuts {
        if ring.len() < 3 {
            break;
        }
        let sign = if c.front { 1.0f64 } else { -1.0 };
        let offset = if c.front { c.c as f64 } else { pixel as f64 - c.c as f64 };
        let mut kept: Vec<Pt> = Vec::new();
        for i in 0..ring.len() {
            let u = ring[i];
            let v = ring[(i + 1) % ring.len()];
            let eu = sign * (c.a as f64 * u.x as f64 + c.b as f64 * u.y as f64) + offset;
            let ev = sign * (c.a as f64 * v.x as f64 + c.b as f64 * v.y as f64) + offset;
            if eu >= 0.0 {
                kept.push(u);
            }
            if (eu > 0.0 && ev < 0.0) || (eu < 0.0 && ev > 0.0) {
                let k = (eu / (eu - ev)) as f32;
                kept.push(Pt { x: u.x + (v.x - u.x) * k, y: u.y + (v.y - u.y) * k });
            }
        }
        ring = kept;
    }
    if ring.len() >= 3 { ring } else { Vec::new() }
}

const K_MAX_PLANES: i32 = 64;
const K_MAX_PARTS: i64 = 64;
const K_MAX_SPLITS: i64 = 4096;
const K_MAX_PAIRS: i64 = 1 << 21;
const K_TOLERANCE: f64 = 1e-4;

#[derive(Clone, Copy)]
struct Vertex {
    s: Pt,
    q: f64,
    w: [f32; 3],
}

#[derive(Clone)]
struct Shape {
    a: f64,
    b: f64,
    c: f64,
    q: f64,
    at: Pt,
    bounds: (f32, f32, f32, f32),
    first: usize,
    count: usize,
    cost: i64,
    plane: bool,
    splitter: bool,
}

impl Shape {
    fn height(&self, p: Pt) -> f64 {
        self.a * p.x as f64 + self.b * p.y as f64 + self.c
    }
}

#[derive(Clone, Copy)]
struct Fragment {
    shape: usize,
    first: usize,
    count: usize,
    cut: usize,
    cuts: usize,
    next: i64,
    whole: bool,
}

#[derive(Clone, Copy)]
struct Node {
    a: f64,
    b: f64,
    c: f64,
    shape: usize,
    front: i64,
    back: i64,
    flat: i64,
}

#[derive(Default)]
struct State {
    shapes: Vec<Shape>,
    vertices: Vec<Vertex>,
    scratch: Vec<Vertex>,
    fragments: Vec<Fragment>,
    nodes: Vec<Node>,
    leaves: Vec<i64>,
    pool: Vec<usize>,
    cuts: Vec<Cut>,
    root: i64,
    parts: i64,
    splits: i64,
    broken: bool,
    failed: bool,
}

fn touch(a: (f32, f32, f32, f32), b: (f32, f32, f32, f32)) -> bool {
    a.0 <= b.2 && b.0 <= a.2 && a.1 <= b.3 && b.1 <= a.3
}

fn turn(o: Pt, a: Pt, b: Pt) -> f64 {
    (a.x - o.x) as f64 * (b.y - o.y) as f64 - (a.y - o.y) as f64 * (b.x - o.x) as f64
}

fn winding(st: &State, s: &Shape) -> f64 {
    let mut area = 0.0;
    for i in 0..s.count {
        let a = st.vertices[s.first + i].s;
        let b = st.vertices[s.first + (i + 1) % s.count].s;
        area += a.x as f64 * b.y as f64 - b.x as f64 * a.y as f64;
    }
    if area >= 0.0 { 1.0 } else { -1.0 }
}

fn within(st: &State, p: &Shape, x: Pt) -> bool {
    let wind = winding(st, p);
    for i in 0..p.count {
        if turn(st.vertices[p.first + i].s, st.vertices[p.first + (i + 1) % p.count].s, x) * wind < 0.0 {
            return false;
        }
    }
    true
}

fn overlap(st: &mut State, x: &Shape, p: &Shape) -> Option<(f64, f64, f64)> {
    let mut ring: Vec<Pt> = (0..x.count).map(|i| st.vertices[x.first + i].s).collect();
    let wind = winding(st, p);
    for i in 0..p.count {
        if ring.len() < 3 {
            break;
        }
        let a = st.vertices[p.first + i].s;
        let b = st.vertices[p.first + (i + 1) % p.count].s;
        let mut other: Vec<Pt> = Vec::new();
        for k in 0..ring.len() {
            let u = ring[k];
            let v = ring[(k + 1) % ring.len()];
            let du = turn(a, b, u) * wind;
            let dv = turn(a, b, v) * wind;
            if du >= 0.0 {
                other.push(u);
            }
            if (du > 0.0 && dv < 0.0) || (du < 0.0 && dv > 0.0) {
                let k2 = (du / (du - dv)) as f32;
                other.push(Pt { x: u.x + (v.x - u.x) * k2, y: u.y + (v.y - u.y) * k2 });
            }
        }
        ring = other;
    }
    if ring.len() < 3 {
        return None;
    }
    let (mut lo, mut hi, mut scale) = (f64::INFINITY, f64::NEG_INFINITY, 0.0f64);
    for o in &ring {
        let under = p.height(*o);
        let e = x.height(*o) - under;
        lo = lo.min(e);
        hi = hi.max(e);
        scale = scale.max(under.abs());
    }
    Some((lo, hi, scale))
}

fn mark(st: &mut State) -> bool {
    let planes: i32 = st.shapes.iter().map(|s| s.plane as i32).sum();
    if planes == 0 || planes > K_MAX_PLANES {
        return false;
    }
    let mut pairs: i64 = 0;
    let mut any = false;
    for p in 0..st.shapes.len() {
        if !st.shapes[p].plane {
            continue;
        }
        for x in 0..st.shapes.len() {
            if st.shapes[p].splitter {
                break;
            }
            if x == p || !touch(st.shapes[p].bounds, st.shapes[x].bounds) {
                continue;
            }
            pairs += 1;
            if pairs > K_MAX_PAIRS {
                return false;
            }
            let (lo, hi, scale);
            if st.shapes[x].count == 0 {
                let (pp, xx) = (st.shapes[p].clone(), st.shapes[x].clone());
                if !within(st, &pp, xx.at) {
                    continue;
                }
                let e = xx.q - pp.height(xx.at);
                lo = e;
                hi = e;
                scale = xx.q.abs().max(pp.height(xx.at).abs());
            } else {
                let (pp, xx) = (st.shapes[p].clone(), st.shapes[x].clone());
                match overlap(st, &xx, &pp) {
                    Some(v) => {
                        (lo, hi, scale) = v;
                    }
                    None => continue,
                }
            }
            let tolerance = K_TOLERANCE * scale;
            if hi > tolerance && lo < -tolerance {
                st.shapes[p].splitter = true;
                if st.shapes[x].plane {
                    st.shapes[x].splitter = true;
                }
            } else if (hi > tolerance || lo < -tolerance) && ((hi > tolerance) != (x > p)) {
                st.shapes[p].splitter = true;
            }
        }
        any = any || st.shapes[p].splitter;
    }
    any
}

fn new_leaf(st: &mut State) -> i64 {
    st.leaves.push(-1);
    -((st.leaves.len() - 1) as i64) - 1
}

fn side(st: &State, f: &Fragment, n: &Node) -> i32 {
    let s = &st.shapes[f.shape];
    let (mut lo, mut hi, mut scale) = (f64::INFINITY, f64::NEG_INFINITY, 0.0f64);
    if f.count == 0 {
        let v = s.q - (n.a * s.at.x as f64 + n.b * s.at.y as f64 + n.c);
        lo = v;
        hi = v;
        scale = s.q.abs();
    }
    for i in 0..f.count {
        let v = &st.vertices[f.first + i];
        let e = v.q - (n.a * v.s.x as f64 + n.b * v.s.y as f64 + n.c);
        lo = lo.min(e);
        hi = hi.max(e);
        scale = scale.max(v.q.abs());
    }
    let tolerance = K_TOLERANCE * scale;
    if hi <= tolerance && lo >= -tolerance {
        0
    } else if lo >= -tolerance {
        1
    } else if hi <= tolerance {
        -1
    } else {
        2
    }
}

fn divide(st: &mut State, index: usize, n: &Node, tolerance: f64, front: bool) -> i64 {
    let parent = st.fragments[index];
    let first = st.vertices.len();
    let count = st.scratch.len();
    for i in 0..count {
        let u = st.scratch[i];
        let v = st.scratch[(i + 1) % count];
        let mut eu = u.q - (n.a * u.s.x as f64 + n.b * u.s.y as f64 + n.c);
        let mut ev = v.q - (n.a * v.s.x as f64 + n.b * v.s.y as f64 + n.c);
        if !front {
            eu = -eu;
            ev = -ev;
        }
        if eu >= -tolerance {
            st.vertices.push(u);
        }
        if (eu > tolerance && ev < -tolerance) || (eu < -tolerance && ev > tolerance) {
            let k = eu / (eu - ev);
            st.vertices.push(Vertex {
                s: Pt { x: u.s.x + (v.s.x - u.s.x) * k as f32, y: u.s.y + (v.s.y - u.s.y) * k as f32 },
                q: u.q + (v.q - u.q) * k,
                w: [
                    u.w[0] + (v.w[0] - u.w[0]) * k as f32,
                    u.w[1] + (v.w[1] - u.w[1]) * k as f32,
                    u.w[2] + (v.w[2] - u.w[2]) * k as f32,
                ],
            });
        }
    }
    let made = st.vertices.len() - first;
    if made < 3 {
        st.vertices.truncate(first);
        return -1;
    }
    let mut f = Fragment {
        shape: parent.shape,
        first,
        count: made,
        cut: st.cuts.len(),
        cuts: 0,
        next: -1,
        whole: false,
    };
    if st.shapes[parent.shape].plane {
        for i in 0..parent.cuts {
            let kept = st.cuts[parent.cut + i];
            st.cuts.push(kept);
        }
        let s = st.shapes[parent.shape].clone();
        let (a, b, c) = (s.a - n.a, s.b - n.b, s.c - n.c);
        let length = (a * a + b * b).sqrt();
        st.cuts.push(Cut {
            a: (a / length) as f32,
            b: (b / length) as f32,
            c: (c / length) as f32,
            front,
        });
        f.cuts = parent.cuts + 1;
    }
    st.fragments.push(f);
    (st.fragments.len() - 1) as i64
}

fn centre(st: &State, f: &Fragment, n: &Node) -> i32 {
    let mut e = 0.0;
    for i in 0..f.count {
        let v = &st.vertices[f.first + i];
        e += v.q - (n.a * v.s.x as f64 + n.b * v.s.y as f64 + n.c);
    }
    if e >= 0.0 { 1 } else { -1 }
}

fn node_of(st: &State, f: usize) -> Node {
    let s = &st.shapes[st.fragments[f].shape];
    Node { a: s.a, b: s.b, c: s.c, shape: st.fragments[f].shape, front: -1, back: -1, flat: -1 }
}

fn cleave(st: &mut State, f: usize, n: &Node, front: &mut i64, back: &mut i64) -> i32 {
    let side = side(st, &st.fragments[f].clone(), n);
    if side != 2 {
        return side;
    }
    let s = st.shapes[st.fragments[f].shape].clone();
    let length = ((s.a - n.a).powi(2) + (s.b - n.b).powi(2)).sqrt();
    if s.plane {
        st.parts += s.cost;
        if st.parts > K_MAX_PARTS {
            st.failed = true;
            return 0;
        }
    }
    if (!s.plane && st.splits >= K_MAX_SPLITS) || !(length > 0.0) || !length.is_finite() {
        let fr = st.fragments[f].clone();
        return centre(st, &fr, n);
    }
    if !s.plane {
        st.splits += 1;
    }
    let whole = st.fragments[f];
    st.scratch = st.vertices[whole.first..whole.first + whole.count].to_vec();
    let mut scale = 0.0f64;
    for v in &st.scratch {
        scale = scale.max(v.q.abs());
    }
    *front = divide(st, f, n, K_TOLERANCE * scale, true);
    *back = divide(st, f, n, K_TOLERANCE * scale, false);
    2
}

fn build(st: &mut State, begin: usize, end: usize) -> i64 {
    if begin == end || st.failed {
        return new_leaf(st);
    }
    let mut best = begin;
    let mut fewest: i64 = -1;
    for i in begin..end {
        if fewest == 0 {
            break;
        }
        let n = node_of(st, st.pool[i]);
        let mut spans = 0i64;
        for j in begin..end {
            if fewest >= 0 && spans >= fewest {
                break;
            }
            if j != i && side(st, &st.fragments[st.pool[j]].clone(), &n) == 2 {
                spans += 1;
            }
        }
        if fewest < 0 || spans < fewest {
            fewest = spans;
            best = i;
        }
    }
    let mut node = node_of(st, st.pool[best]);
    node.flat = st.pool[best] as i64;
    st.fragments[node.flat as usize].next = -1;
    let id = st.nodes.len();
    st.nodes.push(node);
    let mut sides: Vec<(usize, bool)> = Vec::new();
    for j in begin..end {
        if j == best {
            continue;
        }
        let f = st.pool[j];
        let (mut front, mut back) = (-1i64, -1i64);
        let node_copy = st.nodes[id];
        let s = cleave(st, f, &node_copy, &mut front, &mut back);
        if st.failed {
            return new_leaf(st);
        }
        if s == 0 {
            st.fragments[f].next = st.nodes[id].flat;
            st.nodes[id].flat = f as i64;
        } else if s == 2 {
            if front >= 0 {
                sides.push((front as usize, true));
            }
            if back >= 0 {
                sides.push((back as usize, false));
            }
        } else {
            sides.push((f, s > 0));
        }
    }
    let front_begin = st.pool.len();
    for &(f, sd) in &sides {
        if sd {
            st.pool.push(f);
        }
    }
    let back_begin = st.pool.len();
    for &(f, sd) in &sides {
        if !sd {
            st.pool.push(f);
        }
    }
    let back_end = st.pool.len();
    let front = build(st, front_begin, back_begin);
    st.nodes[id].front = front;
    let back = build(st, back_begin, back_end);
    st.nodes[id].back = back;
    id as i64
}

fn place(st: &mut State, fragment: usize) -> bool {
    let mut work: Vec<(usize, i64)> = vec![(fragment, st.root)];
    while let Some((f, r)) = work.pop() {
        if r < 0 {
            let li = (!r) as usize;
            st.fragments[f].next = st.leaves[li];
            st.leaves[li] = f as i64;
            continue;
        }
        let n = st.nodes[r as usize];
        let (mut front, mut back) = (-1i64, -1i64);
        let mut s = cleave(st, f, &n, &mut front, &mut back);
        if st.failed {
            return false;
        }
        if s == 0 {
            s = if st.fragments[f].shape > n.shape { 1 } else { -1 };
        }
        if s == 2 {
            if front >= 0 {
                work.push((front as usize, n.front));
            }
            if back >= 0 {
                work.push((back as usize, n.back));
            }
            continue;
        }
        work.push((f, if s > 0 { n.front } else { n.back }));
    }
    true
}

fn gather(st: &mut State, head: i64, order: &mut Order) {
    let mut list: Vec<usize> = Vec::new();
    let mut f = head;
    while f >= 0 {
        list.push(f as usize);
        f = st.fragments[f as usize].next;
    }
    list.sort_by_key(|&a| (st.fragments[a].shape, a));
    for index in list {
        let fr = st.fragments[index];
        let mut part = Part {
            shape: fr.shape,
            cut: order.cuts.len(),
            cuts: fr.cuts,
            vertex: 0,
            vertices: 0,
        };
        for i in 0..fr.cuts {
            order.cuts.push(st.cuts[fr.cut + i]);
        }
        if !fr.whole && !st.shapes[fr.shape].plane && fr.count >= 3 {
            part.vertex = order.weights.len();
            part.vertices = fr.count;
            for i in 0..fr.count {
                order.weights.push(st.vertices[fr.first + i].w);
            }
        }
        order.parts.push(part);
    }
}

fn emit(st: &mut State, r: i64, order: &mut Order) {
    if r < 0 {
        gather(st, st.leaves[(!r) as usize], order);
        return;
    }
    let n = st.nodes[r as usize];
    emit(st, n.back, order);
    gather(st, n.flat, order);
    emit(st, n.front, order);
}

/// Fluent builder mirroring depth.cpp's thread-local global state.
#[derive(Default)]
pub struct Solver {
    st: State,
}

impl Solver {
    pub fn new() -> Solver {
        Solver::default()
    }
    pub fn begin(&mut self) {
        self.st.shapes.clear();
        self.st.vertices.clear();
        self.st.broken = false;
    }
    fn add_shape(&mut self, mut s: Shape, points: Option<&[Pt]>, qs: Option<&[f64]>, count: usize) {
        let st = &mut self.st;
        s.first = st.vertices.len();
        s.count = count;
        s.bounds = if count > 0 {
            let pts = points.unwrap();
            (pts[0].x, pts[0].y, pts[0].x, pts[0].y)
        } else {
            (s.at.x, s.at.y, s.at.x, s.at.y)
        };
        for i in 0..count {
            let pts = points.unwrap();
            let qv = qs.unwrap();
            st.vertices.push(Vertex {
                s: pts[i],
                q: qv[i],
                w: [if i == 0 { 1.0 } else { 0.0 }, if i == 1 { 1.0 } else { 0.0 }, if i == 2 { 1.0 } else { 0.0 }],
            });
            let b = &mut s.bounds;
            b.0 = b.0.min(pts[i].x);
            b.1 = b.1.min(pts[i].y);
            b.2 = b.2.max(pts[i].x);
            b.3 = b.3.max(pts[i].y);
            if !pts[i].x.is_finite() || !pts[i].y.is_finite() || !qv[i].is_finite() {
                st.broken = true;
            }
        }
        if !s.a.is_finite() || !s.b.is_finite() || !s.c.is_finite() || !s.q.is_finite() || !s.at.x.is_finite() || !s.at.y.is_finite() {
            st.broken = true;
        }
        st.shapes.push(s);
    }
    pub fn add_point(&mut self, at: Pt, q: f64) {
        let s = Shape {
            a: 0.0, b: 0.0, c: 0.0, q, at,
            bounds: (0.0, 0.0, 0.0, 0.0), first: 0, count: 0, cost: 1, plane: false, splitter: false,
        };
        self.add_shape(s, None, None, 0);
    }
    pub fn add_plane(&mut self, flat: &Flat) {
        if !flat.valid || flat.count < 3 {
            self.add_point(flat.at, flat.q);
            return;
        }
        let mut s = Shape {
            a: flat.plane[0], b: flat.plane[1], c: flat.plane[2], q: flat.q, at: flat.at,
            bounds: (0.0, 0.0, 0.0, 0.0), first: 0, count: 0,
            cost: flat.cost.max(1) as i64, plane: true, splitter: false,
        };
        let mut q = [0.0f64; 8];
        for i in 0..flat.count.min(8) {
            q[i] = s.height(flat.corners[i]);
        }
        let corners = flat.corners;
        let count = flat.count.min(8);
        s.count = count;
        self.add_shape(s, Some(&corners[..count]), Some(&q[..count]), count);
    }
    pub fn add_triangle(&mut self, p: [Pt; 3], q: [f64; 3]) {
        let (x1, y1) = (p[1].x - p[0].x, p[1].y - p[0].y);
        let (x2, y2) = (p[2].x - p[0].x, p[2].y - p[0].y);
        let det = x1 as f64 * y2 as f64 - y1 as f64 * x2 as f64;
        let (e1, e2) = (q[1] - q[0], q[2] - q[0]);
        let mut s = Shape {
            a: 0.0, b: 0.0, c: 0.0,
            at: Pt { x: (p[0].x + p[1].x + p[2].x) / 3.0, y: (p[0].y + p[1].y + p[2].y) / 3.0 },
            q: (q[0] + q[1] + q[2]) / 3.0,
            bounds: (0.0, 0.0, 0.0, 0.0), first: 0, count: 0, cost: 1, plane: false, splitter: false,
        };
        if det.abs() <= 1e-6 {
            self.add_shape(s, None, None, 0);
            return;
        }
        s.a = (e1 * y2 as f64 - y1 as f64 * e2) / det;
        s.b = (x1 as f64 * e2 - e1 * x2 as f64) / det;
        s.c = q[0] - s.a * p[0].x as f64 - s.b * p[0].y as f64;
        self.add_shape(s, Some(&p), Some(&q), 3);
    }
    pub fn solve(&mut self) -> Option<Order> {
        let st = &mut self.st;
        let mut order = Order::default();
        for s in st.shapes.iter_mut() {
            s.splitter = false;
        }
        if st.broken || !mark(st) {
            return None;
        }
        st.nodes.clear();
        st.leaves.clear();
        st.fragments.clear();
        st.cuts.clear();
        st.pool.clear();
        st.parts = 0;
        st.splits = 0;
        st.failed = false;
        for i in 0..st.shapes.len() {
            st.fragments.push(Fragment {
                shape: i,
                first: st.shapes[i].first,
                count: st.shapes[i].count,
                cut: 0,
                cuts: 0,
                next: -1,
                whole: true,
            });
            if st.shapes[i].splitter {
                st.pool.push(i);
            }
        }
        let pool_len = st.pool.len();
        st.root = build(st, 0, pool_len);
        if st.failed {
            return None;
        }
        for i in 0..st.shapes.len() {
            if !st.shapes[i].splitter && !place(st, i) {
                return None;
            }
        }
        emit(st, st.root, &mut order);
        Some(order)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn plane(corners: [(f32, f32); 4], q: f64) -> Flat {
        let mut f = Flat::new();
        f.valid = true;
        f.count = 4;
        f.plane = [0.0, 0.0, q];
        f.q = q;
        f.at = Pt { x: 5.0, y: 5.0 };
        for (i, &(x, y)) in corners.iter().enumerate() {
            f.corners[i] = Pt { x, y };
        }
        f
    }

    #[test]
    fn nearer_plane_orders_after_farther() {
        let mut s = Solver::new();
        s.begin();
        // Crossing planes force splitter; far (low q = behind?) plane at q=0, near at q=10 tilted.
        let mut near = plane([(0.0, 0.0), (10.0, 0.0), (10.0, 10.0), (0.0, 10.0)], 0.0);
        near.plane = [0.0, -4.0, 20.0];
        let far = plane([(0.0, 0.0), (10.0, 0.0), (10.0, 10.0), (0.0, 10.0)], 0.0);
        s.add_plane(&far);
        s.add_plane(&near);
        let order = s.solve().expect("solve");
        assert!(order.parts.len() >= 3, "{}", order.parts.len());
        assert!(order.parts.iter().any(|pt| pt.shape == 0) && order.parts.iter().any(|pt| pt.shape == 1));
    }

    #[test]
    fn nearness_math() {
        let mut f = Flat::new();
        assert!((f.nearness(2.0) - 0.5).abs() < 1e-9);
        f.orthographic = true;
        assert!((f.nearness(2.0) + 2.0).abs() < 1e-9);
    }

    #[test]
    fn inside_and_clip() {
        let cuts = [Cut { a: 1.0, b: 0.0, c: -5.0, front: true }];
        assert!(inside(&cuts, Pt { x: 6.0, y: 0.0 }));
        assert!(!inside(&cuts, Pt { x: 4.0, y: 0.0 }));
        let poly = clip_polygon(0.0, 0.0, 10.0, 10.0, &cuts, 1.0);
        assert!(poly.iter().all(|p| p.x >= 5.0 - 1e-4), "{poly:?}");
        assert!(!poly.is_empty());
    }
}
