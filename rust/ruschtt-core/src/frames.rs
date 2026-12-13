//! Faithful Rust port of `shared/cpp/frames.h`.

pub fn latest_ms(time_ms: f64) -> f64 {
    time_ms + 0.999
}

pub fn held_ms(time_ms: f64, start_ms: f64, fps: f64) -> f64 {
    start_ms + ((latest_ms(time_ms) - start_ms) * fps / 1000.0).floor() * 1000.0 / fps
}

pub fn middle_ms(time_ms: f64, start_ms: f64, fps: f64) -> f64 {
    let m = ((time_ms - start_ms) * fps / 1000.0 - 1e-6).ceil() - 1.0;
    start_ms + (m.max(0.0) + 0.5) * 1000.0 / fps
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn known_values() {
        assert_eq!(latest_ms(0.0), 0.999);
        assert_eq!(held_ms(100.0, 0.0, 30.0), 100.0);
        assert_eq!(held_ms(99.0, 0.0, 30.0), 66.66666666666667);
        assert_eq!(middle_ms(100.0, 0.0, 30.0), 83.33333333333333);
        assert_eq!(middle_ms(-50.0, 0.0, 30.0), 16.666666666666668);
    }
}
