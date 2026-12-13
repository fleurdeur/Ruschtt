//! Parity harness for textanim vs the C++ original. Mirror of the C++ main.

use ruschtt_core::textanim::*;

fn print_vec_f(name: &str, v: &[f32]) {
    print!("{name}");
    for x in v {
        print!(" {x:.9}");
    }
    println!();
}
fn print_vec_i(name: &str, v: &[i32]) {
    print!("{name}");
    for x in v {
        print!(" {x}");
    }
    println!();
}
fn print_bytes(name: &str, s: &[u8]) {
    print!("{name} hex=");
    for b in s {
        print!("{b:02x}");
    }
    println!();
}

fn main() {
    let texts: Vec<&[u8]> = vec![
        b"Hello, world! 123 ticks.",
        b"h\xc3\xa9llo \xf0\x9f\x98\x80 emoji test",
        b"\xe0\xa4\xb9\xe0\xa4\xbf\xe0\xa4\xa8\xe0\xa5\x8d\xe0\xa4\xa6\xe0\xa5\x80 \xe0\xa4\xb5\xe0\xa4\xbe\xe0\xa4\x97",
        b"a1,234.50 and -42 more (3.7)",
        b"invalid \xff\xfe bytes here",
        b"one",
        b"",
    ];
    for t in &texts {
        let s: &[u8] = t;
        let (cps, starts) = code_points(s);
        print!("cps");
        for c in &cps {
            print!(" {c}");
        }
        println!();
        print_vec_i("starts", &starts);
        let seg = split(s, &[]);
        println!("seg {} {}", seg.characters, seg.words);
        print_vec_i("segc", &seg.character);
        print_vec_i("segw", &seg.word);
        print_vec_f("type", &type_times(s, 12.5, 0.4));
        print_vec_f("blip2", &blip_times(s, 12.5, 0.4, 2));
        print_vec_f("blip3", &blip_times(s, 30.0, 0.0, 3));
        print_bytes("scramble", &scramble(s, 0.35, 3, 12345, 7, 0, b"", true, 1.0, 0.0, 1.0));
        print_bytes(
            "scramble2",
            &scramble(s, 0.8, 1, 999, 42, 6, b"xy\xe2\x98\x85z", false, 0.5, 0.25, 0.75),
        );
        print_bytes("counts", &count_numbers(s, 1.5, 2.0, 2, 1));
        print_bytes("counts2", &count_numbers(s, 0.0, 1.0, -1, 2));
    }
    for dir in 0..=3 {
        let (r, steps) = ranks(9, dir, 777);
        print_vec_i("ranks", &r);
        println!("steps {steps}");
    }
    print_vec_i("shuf", &shuffled_ranks(12, 3.25));
    print_vec_i("shuf2", &shuffled_ranks(7, -1.5));
    for shape in 0..=5 {
        for i in 0..5 {
            println!("rw {shape} {i} {:.9}", range_weight(shape, i, 5, 0.2, 0.8));
        }
    }
    for p in [0.0f32, 0.25, 0.5, 0.77, 1.0] {
        println!("reveal {p:.9} {:.9}", reveal(p, 3, 9, 0.5));
    }
    for fmt in 0..=6 {
        for sec in [0.0, 61.25, 3723.5, -1.5, 359999.9] {
            print_bytes("tc", format_timecode(sec, 29.97, fmt).as_bytes());
        }
    }
    for ms in [0.0, 16.7, 33.333, 1000.0, -5.0] {
        println!("framems {:.9}", frame_ms(ms, 60));
    }
    for c in [0, 1, 4, 9] {
        print_vec_i("rows", &space_rows(30.0, 12.0, c, 200.0));
    }
    print_vec_i("rows2", &space_rows(0.0, 12.0, 9, 200.0));
    for i in 0..6 {
        println!("picked {}", if picked(i, 4242, 12.34, 0.35, 2.5) { 1 } else { 0 });
    }
    for style in 0..=4 {
        let w = shake(style, 2, 99, 1.37, 2.0, 3.0, 15.0, 4.5, 20.0);
        println!("shake {style} {:.9} {:.9} {:.9}", w.x, w.y, w.angle);
    }
    println!("mix {}", mix(12345));
    print_bytes("utf8", &utf8(0x1F600));
}
