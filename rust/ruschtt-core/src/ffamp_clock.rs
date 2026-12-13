//! Faithful Rust port of `shared/cpp/ffamp_clock.h` (FFamp track-clock
//! arithmetic). The C++ operates on `absent::Track`/`Reader` from
//! third_party/FFamp; here the few fields used are mirrored as plain data.

#[derive(Clone, Copy, PartialEq, Eq)]
pub enum Kind {
    Audio,
    Video,
    Other,
}

#[derive(Clone, Copy, Default)]
pub struct Sample {
    pub pts: i64,
    pub duration: i64,
}

pub struct Track {
    pub media_start: i64,
    pub delay: i64,
    pub timescale: f64,
    pub kind: Kind,
    pub order: Vec<usize>,
    pub samples: Vec<Sample>,
}

pub fn on_file_clock(media_start: i64, delay: i64, timescale: f64, stamp: i64) -> f64 {
    // C++: double(int64_t(uint64_t(stamp) - uint64_t(mediaStart) + uint64_t(delay))) / timescale
    let v = (stamp as u64).wrapping_sub(media_start as u64).wrapping_add(delay as u64) as i64;
    v as f64 / timescale
}

pub fn track_start(track: &Track) -> f64 {
    if track.order.is_empty() {
        return track.delay as f64 / track.timescale;
    }
    let mut first = track.samples[track.order[0]].pts;
    if track.kind == Kind::Audio {
        for s in &track.samples {
            let end = (s.pts as u64).wrapping_add(s.duration as u64) as i64;
            if end > track.media_start {
                first = first.min(s.pts);
            }
        }
    }
    on_file_clock(track.media_start, track.delay, track.timescale, first.max(track.media_start))
}

pub fn file_start(tracks: &[Track]) -> f64 {
    let mut begin: f64 = 1e300;
    for t in tracks {
        if t.timescale != 0.0 && !t.samples.is_empty() && t.kind != Kind::Other {
            begin = begin.min(track_start(t));
        }
    }
    if begin == 1e300 {
        0.0
    } else {
        begin
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn track(kind: Kind) -> Track {
        Track {
            media_start: 100,
            delay: 10,
            timescale: 1000.0,
            kind,
            order: vec![1, 0],
            samples: vec![
                Sample { pts: 150, duration: 40 },
                Sample { pts: 120, duration: 40 },
            ],
        }
    }

    #[test]
    fn clock_math() {
        assert_eq!(on_file_clock(100, 10, 1000.0, 120), 0.03);
        // audio: min pts among samples ending after mediaStart (both do) = 120
        assert_eq!(track_start(&track(Kind::Audio)), 0.03);
        // video: first in decode order = samples[1].pts = 120
        assert_eq!(track_start(&track(Kind::Video)), 0.03);
    }

    #[test]
    fn file_start_skips_other_and_empty() {
        let mut other = track(Kind::Other);
        other.media_start = -10_000;
        assert_eq!(file_start(&[other]), 0.0);
        assert_eq!(file_start(&[]), 0.0);
    }
}
