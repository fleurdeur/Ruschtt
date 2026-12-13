use ruschtt_core::easing::{ease, parse_easing};

fn main() {
    let es = [
        "linear",
        "cubicBezier 0.42 0 0.58 1",
        "cubicBezier 0 0 1 1",
        "reverse cubicBezier 0.42 0 0.58 1",
        "bounce 1 0.5",
        "bounce 2.5 0.8",
        "elastic 1 0.3 0.5 0.5",
        "cyclic 1 0.2 0.5 1 0.3 1",
        "cyclic 2 0 1 0.5",
        "random 2 0.4 7 0.3 0.7 0.2",
        "step 0.25 0.5",
        "elasticStep 0.2 0.6",
        "local reverse bounce 1 0.4",
        "wobble 1 2",
    ];
    let us = [-0.5f32, 0.0, 0.1, 0.25, 0.333, 0.5, 0.77, 1.0, 1.5];
    for s in es {
        let e = parse_easing(s);
        print!("{s} |");
        for &u in &us {
            print!(" {:.9}", ease(&e, u) as f64);
        }
        println!();
    }
}
