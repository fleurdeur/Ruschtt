//! Pure speed-curve math ported from `shared/kotlin/.../model/SpeedCurve.kt`
//! (the scalar functions only; `Layer`/XmlNode-touching code stays in Kotlin).

pub const CURVE_SLOWEST: f32 = 0.1;
pub const CURVE_FASTEST: f32 = 10.0;
pub const SLOWEST_SPEED: f32 = 0.05;
pub const FASTEST_SPEED: f32 = 100.0;

/// `SpeedTicks`, built with the same fold as the Kotlin original.
pub fn speed_ticks() -> Vec<f32> {
    let mut ticks: Vec<i32> = Vec::new();
    for (end, step) in [(200i32, 5i32), (500, 10), (1000, 20), (2000, 50), (5000, 100), (10000, 200)] {
        let mut next = ticks.last().copied().unwrap_or(0) + step;
        while next <= end {
            ticks.push(next);
            next += step;
        }
    }
    ticks.iter().map(|&it| it as f32 / 100.0).collect()
}

/// Kotlin `minBy` returns the first minimal element on ties.
pub fn ruler_tick(speed: f32) -> i32 {
    let ticks = speed_ticks();
    let mut best = 0usize;
    let mut best_diff = (ticks[0] - speed).abs();
    for (i, t) in ticks.iter().enumerate().skip(1) {
        let d = (t - speed).abs();
        if d < best_diff {
            best = i;
            best_diff = d;
        }
    }
    best as i32 + 1
}

pub fn tick_speed(tick: i32) -> f32 {
    let ticks = speed_ticks();
    let idx = (tick - 1).clamp(0, ticks.len() as i32 - 1) as usize;
    ticks[idx]
}

/// Kotlin `Float.roundToInt()` rounds half to even on ties? No: it rounds
/// half up (toward +infinity for .5). `f32::round` also rounds half away
/// from zero; for the non-negative speeds this is called with they agree.
pub fn stepped_speed(value: f32) -> f32 {
    ((value * 20.0).round() / 20.0).clamp(SLOWEST_SPEED, FASTEST_SPEED)
}

#[inline(always)]
pub fn curve_height(speed: f32) -> f32 {
    let s = speed.clamp(CURVE_SLOWEST, CURVE_FASTEST);
    (s / CURVE_SLOWEST).ln() / (CURVE_FASTEST / CURVE_SLOWEST).ln()
}

#[inline(always)]
pub fn curve_speed(height: f32) -> f32 {
    CURVE_SLOWEST * (CURVE_FASTEST / CURVE_SLOWEST).powf(height.clamp(0.0, 1.0))
}

pub fn snapped_to_one(speed: f32, reach: f32) -> f32 {
    if speed.ln().abs() <= reach {
        1.0
    } else {
        speed
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn ticks_match_kotlin_shape() {
        let t = speed_ticks();
        assert_eq!(t.first(), Some(&0.05));
        assert!(t.contains(&1.0));
        assert_eq!(t.last(), Some(&100.0));
        assert_eq!(tick_speed(1), 0.05);
        assert_eq!(ruler_tick(0.05), 1);
    }

    #[test]
    fn height_speed_round_trip() {
        for s in [0.1f32, 0.5, 1.0, 3.3, 10.0] {
            let back = curve_speed(curve_height(s));
            assert!((back - s).abs() / s < 1e-5, "{s} -> {back}");
        }
        assert_eq!(curve_height(1.0), (10.0f32).ln() / (100.0f32).ln());
    }

    #[test]
    fn stepped_and_snap() {
        assert_eq!(stepped_speed(1.03), 1.05);
        assert_eq!(stepped_speed(0.001), SLOWEST_SPEED);
        assert_eq!(stepped_speed(1000.0), FASTEST_SPEED);
        assert_eq!(snapped_to_one(1.05, 0.1), 1.0);
        assert_eq!(snapped_to_one(2.0, 0.1), 2.0);
    }
}
