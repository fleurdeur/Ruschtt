//! Faithful Rust port of `shared/cpp/audio_dsp.{h,cpp}` plus the JNI rack
//! semantics of `shared/cpp/audio_fx_jni.cpp` (kinds 0..=16). Same constants,
//! branch structure and ramp behaviour as the original; the C++ unit stays
//! in the tree as fallback/reference until the lift for this unit.

const PI: f64 = 3.14159265358979323846;

fn bound(value: f64, low: f64, high: f64, fallback: f64) -> f64 {
    if value.is_finite() {
        value.clamp(low, high)
    } else {
        fallback
    }
}
fn rate(sample_rate: f64) -> f64 {
    bound(sample_rate, 8000.0, 192000.0, 48000.0)
}
fn clean(value: f64) -> f64 {
    if value.is_finite() && value.abs() >= 1.0e-24 {
        value
    } else {
        0.0
    }
}
fn output(value: f64) -> f32 {
    clean(value).clamp(-1.0e12, 1.0e12) as f32
}
fn db_gain(db: f64) -> f64 {
    10f64.powf(db * 0.05)
}
fn time_pole(milliseconds: f64, sample_rate: f64) -> f64 {
    (-1.0 / (milliseconds * 0.001 * sample_rate)).exp()
}
fn ramp_length(sample_rate: f64) -> i32 {
    (sample_rate * 0.015).round() as i32
}
fn time_control(control: &mut Ramp, key: &mut f64, milliseconds: f64, sample_rate: f64, samples: i32) {
    if milliseconds != *key || samples == 0 {
        *key = milliseconds;
        control.set(time_pole(milliseconds, sample_rate), samples);
    }
}

// ---- detail ---------------------------------------------------------------

#[derive(Clone, Copy, Default)]
pub struct Ramp {
    pub value: f64,
    target: f64,
    step: f64,
    remaining: i32,
}
impl Ramp {
    pub fn reset(&mut self, next: f64) {
        self.value = next;
        self.target = next;
        self.step = 0.0;
        self.remaining = 0;
    }
    pub fn set(&mut self, next: f64, samples: i32) {
        if samples <= 0 {
            self.reset(next);
        } else if next != self.target {
            self.target = next;
            self.remaining = samples;
            self.step = (self.target - self.value) / samples as f64;
        }
    }
    #[inline(always)]
    pub fn next(&mut self) -> f64 {
        if self.remaining > 0 {
            self.value += self.step;
            self.remaining -= 1;
            if self.remaining == 0 {
                self.value = self.target;
            }
        }
        self.value
    }
}

#[derive(Clone, Copy, PartialEq)]
enum Shape {
    LowShelf,
    Peak,
    HighShelf,
    LowPass,
    HighPass,
    Notch,
}

#[derive(Clone)]
struct Biquad {
    coefficients: [Ramp; 5],
    history: [[f64; 4]; 2],
    key: [f64; 5],
    configured: bool,
}
impl Default for Biquad {
    fn default() -> Self {
        Biquad {
            coefficients: [Ramp::default(); 5],
            history: [[0.0; 4]; 2],
            key: [0.0; 5],
            configured: false,
        }
    }
}
impl Biquad {
    #[expect(unused_assignments, reason = "every shape assigns all coefficients; initial values are the C++ defaults")]
    fn set(&mut self, shape: Shape, sample_rate: f64, frequency_in: f64, gain_in: f64, q_in: f64, samples: i32) {
        let frequency = bound(frequency_in, 20.0, (20000.0f64).min(sample_rate * 0.45), 1000.0);
        let gain = bound(gain_in, -24.0, 24.0, 0.0);
        let q = bound(q_in, 0.1, 20.0, 0.70710678);
        let next_key = [shape as i32 as f64, sample_rate, frequency, gain, q];
        if self.configured && self.key == next_key && samples != 0 {
            return;
        }
        self.key = next_key;
        let angle = 2.0 * PI * frequency / sample_rate;
        let cosine = angle.cos();
        let alpha = angle.sin() / (2.0 * q);
        let amplitude = 10f64.powf(gain / 40.0);
        let beta = 2.0 * amplitude.sqrt() * alpha;
        let (mut b0, mut b1, mut b2, mut a0, mut a1, mut a2) = (1.0, 0.0, 0.0, 1.0, 0.0, 0.0);
        match shape {
            Shape::Peak => {
                b0 = 1.0 + alpha * amplitude;
                b1 = -2.0 * cosine;
                b2 = 1.0 - alpha * amplitude;
                a0 = 1.0 + alpha / amplitude;
                a1 = b1;
                a2 = 1.0 - alpha / amplitude;
            }
            Shape::LowShelf => {
                b0 = amplitude * ((amplitude + 1.0) - (amplitude - 1.0) * cosine + beta);
                b1 = 2.0 * amplitude * ((amplitude - 1.0) - (amplitude + 1.0) * cosine);
                b2 = amplitude * ((amplitude + 1.0) - (amplitude - 1.0) * cosine - beta);
                a0 = (amplitude + 1.0) + (amplitude - 1.0) * cosine + beta;
                a1 = -2.0 * ((amplitude - 1.0) + (amplitude + 1.0) * cosine);
                a2 = (amplitude + 1.0) + (amplitude - 1.0) * cosine - beta;
            }
            Shape::HighShelf => {
                b0 = amplitude * ((amplitude + 1.0) + (amplitude - 1.0) * cosine + beta);
                b1 = -2.0 * amplitude * ((amplitude - 1.0) + (amplitude + 1.0) * cosine);
                b2 = amplitude * ((amplitude + 1.0) + (amplitude - 1.0) * cosine - beta);
                a0 = (amplitude + 1.0) - (amplitude - 1.0) * cosine + beta;
                a1 = 2.0 * ((amplitude - 1.0) - (amplitude + 1.0) * cosine);
                a2 = (amplitude + 1.0) - (amplitude - 1.0) * cosine - beta;
            }
            Shape::LowPass => {
                b0 = (1.0 - cosine) * 0.5;
                b2 = b0;
                b1 = 1.0 - cosine;
                a0 = 1.0 + alpha;
                a1 = -2.0 * cosine;
                a2 = 1.0 - alpha;
            }
            Shape::HighPass => {
                b0 = (1.0 + cosine) * 0.5;
                b2 = b0;
                b1 = -(1.0 + cosine);
                a0 = 1.0 + alpha;
                a1 = -2.0 * cosine;
                a2 = 1.0 - alpha;
            }
            Shape::Notch => {
                b0 = 1.0;
                b1 = -2.0 * cosine;
                b2 = 1.0;
                a0 = 1.0 + alpha;
                a1 = -2.0 * cosine;
                a2 = 1.0 - alpha;
            }
        }
        let values = [b0 / a0, b1 / a0, b2 / a0, a1 / a0, a2 / a0];
        for i in 0..5 {
            let s = if self.configured { samples } else { 0 };
            self.coefficients[i].set(values[i], s);
        }
        self.configured = true;
    }
    fn clear(&mut self) {
        self.history = [[0.0; 4]; 2];
    }
    #[inline(always)]
    fn tick(&mut self) {
        for c in &mut self.coefficients {
            c.next();
        }
    }
    #[inline(always)]
    fn run(&mut self, input: f64, channel: usize) -> f64 {
        let h = &mut self.history[channel];
        let result = clean(
            self.coefficients[0].value * input
                + self.coefficients[1].value * h[0]
                + self.coefficients[2].value * h[1]
                - self.coefficients[3].value * h[2]
                - self.coefficients[4].value * h[3],
        );
        h[1] = h[0];
        h[0] = clean(input);
        h[3] = h[2];
        h[2] = result;
        result
    }

    /// Both channels of one frame in a single pass: the two filter states are
    /// independent, so the CPU keeps two dependency chains in flight and
    /// loads the shared coefficients once. Per-channel maths is identical to
    /// two `run` calls (bit-exact).
    #[inline(always)]
    fn run_pair(&mut self, left: f64, right: f64) -> (f64, f64) {
        let c0 = self.coefficients[0].value;
        let c1 = self.coefficients[1].value;
        let c2 = self.coefficients[2].value;
        let c3 = self.coefficients[3].value;
        let c4 = self.coefficients[4].value;
        let (chan0, chan1) = self.history.split_at_mut(1);
        let l = &mut chan0[0];
        let r = &mut chan1[0];
        let out_l = clean(c0 * left + c1 * l[0] + c2 * l[1] - c3 * l[2] - c4 * l[3]);
        let out_r = clean(c0 * right + c1 * r[0] + c2 * r[1] - c3 * r[2] - c4 * r[3]);
        l[1] = l[0];
        l[0] = clean(left);
        l[3] = l[2];
        l[2] = out_l;
        r[1] = r[0];
        r[0] = clean(right);
        r[3] = r[2];
        r[2] = out_r;
        (out_l, out_r)
    }
}

#[derive(Clone, Default)]
struct StereoBuffer {
    data: Vec<[f64; 2]>,
    position: usize,
}
impl StereoBuffer {
    fn prepare(&mut self, frames: usize) {
        self.data = vec![[0.0; 2]; frames.max(2)];
        self.position = 0;
    }
    fn clear(&mut self) {
        self.data.iter_mut().for_each(|v| *v = [0.0; 2]);
        self.position = 0;
    }
    fn write(&mut self, left: f64, right: f64) {
        self.data[self.position] = [clean(left), clean(right)];
    }
    fn read(&self, delay: f64, channel: usize) -> f64 {
        let size = self.data.len() as f64;
        let mut index = self.position as f64 - delay;
        if index < 0.0 {
            index += size;
        }
        if index >= size {
            index -= size;
        }
        let first = index as usize;
        let second = if first + 1 == self.data.len() { 0 } else { first + 1 };
        let fraction = index - first as f64;
        self.data[first][channel] * (1.0 - fraction) + self.data[second][channel] * fraction
    }
    fn advance(&mut self) {
        self.position += 1;
        if self.position == self.data.len() {
            self.position = 0;
        }
    }
}

#[derive(Clone, Default)]
struct Comb {
    data: Vec<f64>,
    position: usize,
    low: f64,
}
impl Comb {
    fn clear(&mut self) {
        self.data.iter_mut().for_each(|v| *v = 0.0);
        self.position = 0;
        self.low = 0.0;
    }
    fn run(&mut self, input: f64, feedback: f64, damping: f64) -> f64 {
        let delayed = self.data[self.position];
        self.low = clean(delayed * (1.0 - damping) + self.low * damping);
        self.data[self.position] = clean(input + self.low * feedback);
        self.position += 1;
        if self.position == self.data.len() {
            self.position = 0;
        }
        delayed
    }
}

#[derive(Clone, Default)]
struct Allpass {
    data: Vec<f64>,
    position: usize,
}
impl Allpass {
    fn clear(&mut self) {
        self.data.iter_mut().for_each(|v| *v = 0.0);
        self.position = 0;
    }
    fn run(&mut self, input: f64) -> f64 {
        let delayed = self.data[self.position];
        let result = clean(delayed - input);
        self.data[self.position] = clean(input + delayed * 0.5);
        self.position += 1;
        if self.position == self.data.len() {
            self.position = 0;
        }
        result
    }
}

// ---- processors -----------------------------------------------------------

#[derive(Clone, Copy)]
pub struct Band {
    pub frequency: f32,
    pub gain_db: f32,
    pub q: f32,
}
impl Default for Band {
    fn default() -> Self {
        Band { frequency: 1000.0, gain_db: 0.0, q: 0.70710678 }
    }
}

pub struct Equalizer {
    pub low_shelf: Band,
    pub peaks: [Band; 3],
    pub high_shelf: Band,
    sample_rate: f64,
    ramp_samples: i32,
    filters: [Biquad; 5],
}
impl Default for Equalizer {
    fn default() -> Self {
        Equalizer {
            low_shelf: Band { frequency: 120.0, gain_db: 0.0, q: 0.70710678 },
            peaks: [
                Band { frequency: 400.0, gain_db: 0.0, q: 1.0 },
                Band { frequency: 1500.0, gain_db: 0.0, q: 1.0 },
                Band { frequency: 5000.0, gain_db: 0.0, q: 1.0 },
            ],
            high_shelf: Band { frequency: 10000.0, gain_db: 0.0, q: 0.70710678 },
            sample_rate: 48000.0,
            ramp_samples: 720,
            filters: Default::default(),
        }
    }
}
impl Equalizer {
    pub fn prepare(&mut self, sample_rate: f64) {
        self.sample_rate = rate(sample_rate);
        self.ramp_samples = ramp_length(self.sample_rate);
        self.reset();
    }
    fn configure(&mut self, samples: i32) {
        let ls = self.low_shelf;
        self.filters[0].set(Shape::LowShelf, self.sample_rate, bound(ls.frequency as f64, 20.0, 20000.0, 120.0), ls.gain_db as f64, ls.q as f64, samples);
        const DEFAULTS: [f64; 3] = [400.0, 1500.0, 5000.0];
        for i in 0..3 {
            let b = self.peaks[i];
            self.filters[i + 1].set(
                Shape::Peak,
                self.sample_rate,
                bound(b.frequency as f64, 20.0, 20000.0, DEFAULTS[i]),
                b.gain_db as f64,
                bound(b.q as f64, 0.1, 10.0, 1.0),
                samples,
            );
        }
        let hs = self.high_shelf;
        self.filters[4].set(Shape::HighShelf, self.sample_rate, bound(hs.frequency as f64, 20.0, 20000.0, 10000.0), hs.gain_db as f64, hs.q as f64, samples);
    }
    pub fn reset(&mut self) {
        for f in &mut self.filters {
            f.clear();
        }
        self.configure(0);
    }
    /// Coefficient values per filter (parity debugging/tests).
    pub fn debug_coefficients(&self) -> Vec<[f64; 5]> {
        self.filters
            .iter()
            .map(|f| std::array::from_fn(|i| f.coefficients[i].value))
            .collect()
    }

    pub fn process(&mut self, data: &mut [f32], frames: i32) {
        if frames <= 0 {
            return;
        }
        self.configure(self.ramp_samples);
        // Both channels per pass (run_pair): two independent biquad chains
        // in flight, shared coefficient loads. Per-channel maths unchanged.
        for stereo in data.chunks_exact_mut(2).take(frames as usize) {
            for f in &mut self.filters {
                f.tick();
            }
            let mut left = clean(stereo[0] as f64);
            let mut right = clean(stereo[1] as f64);
            for f in &mut self.filters {
                let (l, r) = f.run_pair(left, right);
                left = l;
                right = r;
            }
            stereo[0] = output(left);
            stereo[1] = output(right);
        }
    }
}

pub struct DeHum {
    pub fundamental: f32,
    pub depth: f32,
    sample_rate: f64,
    ramp_samples: i32,
    bank: [Biquad; 12],
    count: usize,
    depth_ramp: Ramp,
}
impl Default for DeHum {
    fn default() -> Self {
        DeHum {
            fundamental: 60.0,
            depth: 1.0,
            sample_rate: 48000.0,
            ramp_samples: 720,
            bank: Default::default(),
            count: 0,
            depth_ramp: Ramp::default(),
        }
    }
}
impl DeHum {
    pub fn prepare(&mut self, sample_rate: f64) {
        self.sample_rate = rate(sample_rate);
        self.ramp_samples = ramp_length(self.sample_rate);
        self.reset();
    }
    fn configure(&mut self, samples: i32) {
        let fundamental = bound(self.fundamental as f64, 40.0, 70.0, 60.0);
        self.count = 0;
        for harmonic in 1..=12 {
            let frequency = fundamental * harmonic as f64;
            if frequency >= self.sample_rate * 0.45 {
                break;
            }
            self.bank[self.count].set(Shape::Notch, self.sample_rate, frequency, 0.0, 20.0, samples);
            self.count += 1;
        }
        self.depth_ramp.set(bound(self.depth as f64, 0.0, 1.0, 1.0), samples);
    }
    pub fn reset(&mut self) {
        for f in &mut self.bank {
            f.clear();
        }
        self.depth_ramp.reset(bound(self.depth as f64, 0.0, 1.0, 1.0));
        self.configure(0);
    }
    pub fn process(&mut self, data: &mut [f32], frames: i32) {
        if frames <= 0 {
            return;
        }
        self.configure(self.ramp_samples);
        for stereo in data.chunks_exact_mut(2).take(frames as usize) {
            for f in &mut self.bank {
                f.tick();
            }
            let depth = self.depth_ramp.next();
            for (channel, sample) in stereo.iter_mut().enumerate() {
                let dry = clean(*sample as f64);
                let mut wet = dry;
                for f in self.bank.iter_mut().take(self.count) {
                    wet = f.run(wet, channel);
                }
                *sample = output(dry * (1.0 - depth) + wet * depth);
            }
        }
    }
}

pub struct Filters {
    pub low_pass: bool,
    pub high_pass: bool,
    pub low_pass_hz: f32,
    pub high_pass_hz: f32,
    pub resonance: f32,
    pub slope: i32,
    pub flat: bool,
    sample_rate: f64,
    ramp_samples: i32,
    low: [Biquad; 2],
    high: [Biquad; 2],
    low_mix: Ramp,
    high_mix: Ramp,
    second_mix: Ramp,
}
impl Default for Filters {
    fn default() -> Self {
        Filters {
            low_pass: true,
            high_pass: false,
            low_pass_hz: 18000.0,
            high_pass_hz: 20.0,
            resonance: 0.70710678,
            slope: 12,
            flat: false,
            sample_rate: 48000.0,
            ramp_samples: 720,
            low: Default::default(),
            high: Default::default(),
            low_mix: Ramp::default(),
            high_mix: Ramp::default(),
            second_mix: Ramp::default(),
        }
    }
}
impl Filters {
    pub fn prepare(&mut self, sample_rate: f64) {
        self.sample_rate = rate(sample_rate);
        self.ramp_samples = ramp_length(self.sample_rate);
        self.reset();
    }
    fn configure(&mut self, samples: i32) {
        let resonance = bound(self.resonance as f64, 0.1, 10.0, 0.70710678);
        let flat = self.flat && self.slope >= 24;
        let qs = [if flat { 0.54119610 } else { resonance }, if flat { resonance * 1.84775907 } else { resonance }];
        let low_hz = bound(self.low_pass_hz as f64, 20.0, 20000.0, 18000.0);
        let high_hz = bound(self.high_pass_hz as f64, 20.0, 20000.0, 20.0);
        for i in 0..2 {
            self.low[i].set(Shape::LowPass, self.sample_rate, low_hz, 0.0, qs[i], samples);
            self.high[i].set(Shape::HighPass, self.sample_rate, high_hz, 0.0, qs[i], samples);
        }
        self.low_mix.set(if self.low_pass { 1.0 } else { 0.0 }, samples);
        self.high_mix.set(if self.high_pass { 1.0 } else { 0.0 }, samples);
        self.second_mix.set(if self.slope >= 24 { 1.0 } else { 0.0 }, samples);
    }
    pub fn reset(&mut self) {
        for f in &mut self.low {
            f.clear();
        }
        for f in &mut self.high {
            f.clear();
        }
        self.configure(0);
    }
    pub fn process(&mut self, data: &mut [f32], frames: i32) {
        if frames <= 0 {
            return;
        }
        self.configure(self.ramp_samples);
        for frame in 0..frames as usize {
            for f in &mut self.low {
                f.tick();
            }
            for f in &mut self.high {
                f.tick();
            }
            let low_mix_v = self.low_mix.next();
            let high_mix_v = self.high_mix.next();
            let second = self.second_mix.next();
            for channel in 0..2 {
                let mut value = clean(data[2 * frame + channel] as f64);
                let high1 = self.high[0].run(value, channel);
                let high2 = self.high[1].run(high1, channel);
                value += high_mix_v * (high1 + second * (high2 - high1) - value);
                let low1 = self.low[0].run(value, channel);
                let low2 = self.low[1].run(low1, channel);
                value += low_mix_v * (low1 + second * (low2 - low1) - value);
                data[2 * frame + channel] = output(value);
            }
        }
    }
}

pub struct Reverb {
    pub room_size: f32,
    pub damping: f32,
    pub wet: f32,
    pub dry: f32,
    pub width: f32,
    pub pre_delay_ms: f32,
    sample_rate: f64,
    ramp_samples: i32,
    prepared: bool,
    combs: [[Comb; 8]; 2],
    allpasses: [[Allpass; 4]; 2],
    pre_delay: StereoBuffer,
    controls: [Ramp; 6],
}
impl Default for Reverb {
    fn default() -> Self {
        Reverb {
            room_size: 0.5,
            damping: 0.5,
            wet: 0.3,
            dry: 1.0,
            width: 1.0,
            pre_delay_ms: 0.0,
            sample_rate: 48000.0,
            ramp_samples: 720,
            prepared: false,
            combs: Default::default(),
            allpasses: Default::default(),
            pre_delay: StereoBuffer::default(),
            controls: [Ramp::default(); 6],
        }
    }
}
impl Reverb {
    pub fn prepare(&mut self, sample_rate: f64) {
        self.sample_rate = rate(sample_rate);
        self.ramp_samples = ramp_length(self.sample_rate);
        const COMB: [i32; 8] = [1116, 1188, 1277, 1356, 1422, 1491, 1557, 1617];
        const AP: [i32; 4] = [556, 441, 341, 225];
        for channel in 0..2 {
            for i in 0..8 {
                let n = ((COMB[i] as f64 + 23.0 * channel as f64) * self.sample_rate / 44100.0).round() as usize;
                self.combs[channel][i].data = vec![0.0; n];
            }
            for i in 0..4 {
                let n = ((AP[i] as f64 + 23.0 * channel as f64) * self.sample_rate / 44100.0).round() as usize;
                self.allpasses[channel][i].data = vec![0.0; n];
            }
        }
        self.pre_delay.prepare((self.sample_rate * 0.2).ceil() as usize + 2);
        self.prepared = true;
        self.reset();
    }
    fn configure(&mut self, samples: i32) {
        self.controls[0].set(0.7 + 0.28 * bound(self.room_size as f64, 0.0, 1.0, 0.5), samples);
        self.controls[1].set(0.4 * bound(self.damping as f64, 0.0, 1.0, 0.5), samples);
        self.controls[2].set(bound(self.wet as f64, 0.0, 1.0, 0.3), samples);
        self.controls[3].set(bound(self.dry as f64, 0.0, 1.0, 1.0), samples);
        self.controls[4].set(bound(self.width as f64, 0.0, 1.0, 1.0), samples);
        self.controls[5].set(bound(self.pre_delay_ms as f64, 0.0, 200.0, 0.0) * self.sample_rate * 0.001, samples);
    }
    pub fn reset(&mut self) {
        for ch in &mut self.combs {
            for c in ch {
                c.clear();
            }
        }
        for ch in &mut self.allpasses {
            for a in ch {
                a.clear();
            }
        }
        self.pre_delay.clear();
        self.configure(0);
    }
    pub fn process(&mut self, data: &mut [f32], frames: i32) {
        if !self.prepared || frames <= 0 {
            return;
        }
        self.configure(self.ramp_samples);
        for frame in 0..frames as usize {
            for c in &mut self.controls {
                c.next();
            }
            let left = clean(data[2 * frame] as f64);
            let right = clean(data[2 * frame + 1] as f64);
            self.pre_delay.write((left + right) * 0.015, 0.0);
            let input = self.pre_delay.read(self.controls[5].value, 0);
            self.pre_delay.advance();
            let mut wet = [0.0f64; 2];
            for channel in 0..2 {
                for comb in &mut self.combs[channel] {
                    wet[channel] += comb.run(input, self.controls[0].value, self.controls[1].value);
                }
                for ap in &mut self.allpasses[channel] {
                    wet[channel] = ap.run(wet[channel]);
                }
            }
            let same = self.controls[2].value * (0.5 + 0.5 * self.controls[4].value);
            let cross = self.controls[2].value * (0.5 - 0.5 * self.controls[4].value);
            data[2 * frame] = output(left * self.controls[3].value + same * wet[0] + cross * wet[1]);
            data[2 * frame + 1] = output(right * self.controls[3].value + same * wet[1] + cross * wet[0]);
        }
    }
}

pub struct Delay {
    pub time_ms: f32,
    pub feedback: f32,
    pub mix: f32,
    pub ping_pong: bool,
    pub low_cut_hz: f32,
    sample_rate: f64,
    ramp_samples: i32,
    prepared: bool,
    buffer: StereoBuffer,
    low: [f64; 2],
    controls: [Ramp; 6],
    cutoff_key: f64,
}
impl Default for Delay {
    fn default() -> Self {
        Delay {
            time_ms: 250.0,
            feedback: 0.35,
            mix: 0.3,
            ping_pong: false,
            low_cut_hz: 80.0,
            sample_rate: 48000.0,
            ramp_samples: 720,
            prepared: false,
            buffer: StereoBuffer::default(),
            low: [0.0; 2],
            controls: [Ramp::default(); 6],
            cutoff_key: -1.0,
        }
    }
}
impl Delay {
    pub fn prepare(&mut self, sample_rate: f64) {
        self.sample_rate = rate(sample_rate);
        self.ramp_samples = ramp_length(self.sample_rate);
        self.buffer.prepare((self.sample_rate * 2.0).ceil() as usize + 2);
        self.prepared = true;
        self.reset();
    }
    fn configure(&mut self, samples: i32) {
        self.controls[0].set(bound(self.time_ms as f64, 1.0, 2000.0, 250.0) * self.sample_rate * 0.001, samples);
        self.controls[1].set(bound(self.feedback as f64, 0.0, 0.95, 0.35), samples);
        self.controls[2].set(bound(self.mix as f64, 0.0, 1.0, 0.3), samples);
        self.controls[3].set(if self.ping_pong { 1.0 } else { 0.0 }, samples);
        let cutoff = bound(self.low_cut_hz as f64, 0.0, 2000.0, 80.0);
        self.controls[5].set(if cutoff > 0.0 { 1.0 } else { 0.0 }, samples);
        if cutoff != self.cutoff_key || samples == 0 {
            self.cutoff_key = cutoff;
            self.controls[4].set(1.0 - (-2.0 * PI * cutoff / self.sample_rate).exp(), samples);
        }
    }
    pub fn reset(&mut self) {
        self.buffer.clear();
        self.low = [0.0; 2];
        self.configure(0);
    }
    pub fn process(&mut self, data: &mut [f32], frames: i32) {
        if !self.prepared || frames <= 0 {
            return;
        }
        self.configure(self.ramp_samples);
        for frame in 0..frames as usize {
            for c in &mut self.controls {
                c.next();
            }
            let left = clean(data[2 * frame] as f64);
            let right = clean(data[2 * frame + 1] as f64);
            let delayed_l = self.buffer.read(self.controls[0].value, 0);
            let delayed_r = self.buffer.read(self.controls[0].value, 1);
            self.low[0] = clean(self.low[0] + self.controls[4].value * (delayed_l - self.low[0]));
            self.low[1] = clean(self.low[1] + self.controls[4].value * (delayed_r - self.low[1]));
            let feedback_l = delayed_l - self.controls[5].value * self.low[0];
            let feedback_r = delayed_r - self.controls[5].value * self.low[1];
            let ping = self.controls[3].value;
            let feedback = self.controls[1].value;
            let mix = self.controls[2].value;
            self.buffer.write(
                left + ping * ((left + right) * 0.5 - left) + feedback * (feedback_l + ping * (feedback_r - feedback_l)),
                right * (1.0 - ping) + feedback * (feedback_r + ping * (feedback_l - feedback_r)),
            );
            self.buffer.advance();
            data[2 * frame] = output(left + mix * (delayed_l - left));
            data[2 * frame + 1] = output(right + mix * (delayed_r - right));
        }
    }
}

pub struct Compressor {
    pub threshold_db: f32,
    pub ratio: f32,
    pub attack_ms: f32,
    pub release_ms: f32,
    pub knee_db: f32,
    pub makeup_db: f32,
    sample_rate: f64,
    ramp_samples: i32,
    envelope: f64,
    controls: [Ramp; 6],
    time_keys: [f64; 2],
}
impl Default for Compressor {
    fn default() -> Self {
        Compressor {
            threshold_db: -18.0,
            ratio: 4.0,
            attack_ms: 10.0,
            release_ms: 100.0,
            knee_db: 6.0,
            makeup_db: 0.0,
            sample_rate: 48000.0,
            ramp_samples: 720,
            envelope: 0.0,
            controls: [Ramp::default(); 6],
            time_keys: [-1.0, -1.0],
        }
    }
}
impl Compressor {
    pub fn prepare(&mut self, sample_rate: f64) {
        self.sample_rate = rate(sample_rate);
        self.ramp_samples = ramp_length(self.sample_rate);
        self.reset();
    }
    fn configure(&mut self, samples: i32) {
        self.controls[0].set(bound(self.threshold_db as f64, -80.0, 0.0, -18.0), samples);
        self.controls[1].set(bound(self.ratio as f64, 1.0, 20.0, 4.0), samples);
        let a = bound(self.attack_ms as f64, 0.1, 200.0, 10.0);
        let r = bound(self.release_ms as f64, 5.0, 2000.0, 100.0);
        time_control(&mut self.controls[2], &mut self.time_keys[0], a, self.sample_rate, samples);
        time_control(&mut self.controls[3], &mut self.time_keys[1], r, self.sample_rate, samples);
        self.controls[4].set(bound(self.knee_db as f64, 0.0, 24.0, 6.0), samples);
        self.controls[5].set(bound(self.makeup_db as f64, -24.0, 24.0, 0.0), samples);
    }
    pub fn reset(&mut self) {
        self.envelope = 0.0;
        self.configure(0);
    }
    pub fn process(&mut self, data: &mut [f32], frames: i32) {
        if frames <= 0 {
            return;
        }
        self.configure(self.ramp_samples);
        for frame in 0..frames as usize {
            for c in &mut self.controls {
                c.next();
            }
            let left = clean(data[2 * frame] as f64);
            let right = clean(data[2 * frame + 1] as f64);
            let peak = left.abs().max(right.abs());
            let pole = if peak > self.envelope { self.controls[2].value } else { self.controls[3].value };
            self.envelope = clean(peak + pole * (self.envelope - peak));
            let level = 20.0 * self.envelope.max(1.0e-20).log10();
            let over = level - self.controls[0].value;
            let knee = self.controls[4].value;
            let slope = 1.0 / self.controls[1].value - 1.0;
            let mut reduction = 0.0;
            if over >= knee * 0.5 {
                reduction = slope * over;
            } else if knee > 0.0 && over > -knee * 0.5 {
                reduction = slope * (over + knee * 0.5) * (over + knee * 0.5) / (2.0 * knee);
            }
            let gain = db_gain(reduction + self.controls[5].value);
            data[2 * frame] = output(left * gain);
            data[2 * frame + 1] = output(right * gain);
        }
    }
}

pub struct NoiseGate {
    pub threshold_db: f32,
    pub attack_ms: f32,
    pub hold_ms: f32,
    pub release_ms: f32,
    pub range_db: f32,
    sample_rate: f64,
    ramp_samples: i32,
    gain: f64,
    hold_remaining: i32,
    controls: [Ramp; 5],
    time_keys: [f64; 2],
}
impl Default for NoiseGate {
    fn default() -> Self {
        NoiseGate {
            threshold_db: -50.0,
            attack_ms: 5.0,
            hold_ms: 50.0,
            release_ms: 100.0,
            range_db: 80.0,
            sample_rate: 48000.0,
            ramp_samples: 720,
            gain: 0.0,
            hold_remaining: 0,
            controls: [Ramp::default(); 5],
            time_keys: [-1.0, -1.0],
        }
    }
}
impl NoiseGate {
    pub fn prepare(&mut self, sample_rate: f64) {
        self.sample_rate = rate(sample_rate);
        self.ramp_samples = ramp_length(self.sample_rate);
        self.reset();
    }
    fn configure(&mut self, samples: i32) {
        self.controls[0].set(db_gain(bound(self.threshold_db as f64, -100.0, 0.0, -50.0)), samples);
        let a = bound(self.attack_ms as f64, 0.1, 200.0, 5.0);
        time_control(&mut self.controls[1], &mut self.time_keys[0], a, self.sample_rate, samples);
        self.controls[2].set(bound(self.hold_ms as f64, 0.0, 1000.0, 50.0) * self.sample_rate * 0.001, samples);
        let r = bound(self.release_ms as f64, 5.0, 2000.0, 100.0);
        time_control(&mut self.controls[3], &mut self.time_keys[1], r, self.sample_rate, samples);
        self.controls[4].set(db_gain(-bound(self.range_db as f64, 0.0, 100.0, 80.0)), samples);
    }
    pub fn reset(&mut self) {
        self.hold_remaining = 0;
        self.configure(0);
        self.gain = self.controls[4].value;
    }
    pub fn process(&mut self, data: &mut [f32], frames: i32) {
        if frames <= 0 {
            return;
        }
        self.configure(self.ramp_samples);
        for frame in 0..frames as usize {
            for c in &mut self.controls {
                c.next();
            }
            let left = clean(data[2 * frame] as f64);
            let right = clean(data[2 * frame + 1] as f64);
            let above = left.abs().max(right.abs()) >= self.controls[0].value;
            if above {
                self.hold_remaining = self.controls[2].value.ceil() as i32;
            }
            let open = above || self.hold_remaining > 0;
            if !above && self.hold_remaining > 0 {
                self.hold_remaining -= 1;
            }
            let target = if open { 1.0 } else { self.controls[4].value };
            let pole = if open { self.controls[1].value } else { self.controls[3].value };
            self.gain = clean(target + pole * (self.gain - target));
            data[2 * frame] = output(left * self.gain);
            data[2 * frame + 1] = output(right * self.gain);
        }
    }
}

#[derive(Clone, Copy, Default)]
struct Head {
    position: f64,
    phase: i32,
}

pub struct PitchShifter {
    pub semitones: f32,
    sample_rate: f64,
    ramp_samples: i32,
    prepared: bool,
    grain: i32,
    search: i32,
    window: i32,
    mask: usize,
    written: i64,
    ring: Vec<[f32; 2]>,
    mono: Vec<f32>,
    shape: Vec<f32>,
    heads: [Head; 2],
    ratio: Ramp,
}
impl Default for PitchShifter {
    fn default() -> Self {
        PitchShifter {
            semitones: 0.0,
            sample_rate: 48000.0,
            ramp_samples: 720,
            prepared: false,
            grain: 0,
            search: 0,
            window: 0,
            mask: 0,
            written: 0,
            ring: Vec::new(),
            mono: Vec::new(),
            shape: Vec::new(),
            heads: [Head::default(); 2],
            ratio: Ramp::default(),
        }
    }
}
impl PitchShifter {
    pub fn prepare(&mut self, sample_rate: f64) {
        self.sample_rate = rate(sample_rate);
        self.ramp_samples = ramp_length(self.sample_rate);
        self.grain = (2 * (self.sample_rate * 0.0175).round() as i32).max(64);
        self.search = ((self.sample_rate * 0.006).round() as i32).max(8);
        self.window = ((self.sample_rate * 0.008).round() as i32).max(16);
        let mut size = 1usize;
        while size < (self.grain + 2 * self.search + self.window + 32) as usize {
            size <<= 1;
        }
        self.mask = size - 1;
        self.ring = vec![[0.0f32; 2]; size];
        self.mono = vec![0.0f32; size];
        self.shape.resize(self.grain as usize, 0.0);
        for i in 0..self.grain {
            self.shape[i as usize] = (0.5 - 0.5 * (2.0 * PI * i as f64 / self.grain as f64).cos()) as f32;
        }
        self.prepared = true;
        self.reset();
    }
    fn configure(&mut self, samples: i32) {
        self.ratio.set((bound(self.semitones as f64, -12.0, 12.0, 0.0) / 12.0).exp2(), samples);
    }
    pub fn reset(&mut self) {
        self.ring.iter_mut().for_each(|v| *v = [0.0f32; 2]);
        self.mono.iter_mut().for_each(|v| *v = 0.0);
        self.written = 0;
        self.heads[0] = Head { position: 0.0, phase: 0 };
        self.heads[1] = Head { position: -1.0e9, phase: self.grain / 2 };
        self.configure(0);
    }
    fn read(&self, position: f64, channel: usize) -> f64 {
        let base = position.floor() as i64;
        let t = position - base as f64;
        let at = |index: i64| -> f64 { self.ring[(index as usize) & self.mask][channel] as f64 };
        let (y0, y1, y2, y3) = (at(base - 1), at(base), at(base + 1), at(base + 2));
        y1 + 0.5 * t * (y2 - y0 + t * (2.0 * y0 - 5.0 * y1 + 4.0 * y2 - y3 + t * (3.0 * (y1 - y2) + y3 - y0)))
    }
    fn restart(&mut self, idx: usize) {
        let other = self.heads[1 - idx];
        let ratio = self.ratio.value;
        let nominal = self.written - 4 - self.search as i64 - ((0.0f64).max(ratio - 1.0) * self.grain as f64).ceil() as i64;
        let end = other.position.floor() as i64;
        let score = |shift: i32, stride: i32, this: &PitchShifter| -> f64 {
            let mut cross = 0.0;
            let mut power = 0.0;
            let a = end - this.window as i64;
            let b = nominal + shift as i64 - this.window as i64;
            let mut j = 0;
            while j < this.window {
                let x = this.mono[((a + j as i64) as usize) & this.mask] as f64;
                let y = this.mono[((b + j as i64) as usize) & this.mask] as f64;
                cross += x * y;
                power += y * y;
                j += stride;
            }
            cross / (power + 1.0e-9).sqrt()
        };
        let mut best = 0;
        let mut top = score(0, 2, self);
        let mut shift = -self.search;
        while shift <= self.search {
            let value = score(shift, 2, self);
            if value > top + 1.0e-12 {
                top = value;
                best = shift;
            }
            shift += 4;
        }
        let centre = best;
        top = score(centre, 1, self);
        let mut shift = centre - 3;
        while shift <= centre + 3 {
            if shift != centre && shift >= -self.search && shift <= self.search {
                let value = score(shift, 1, self);
                if value > top + 1.0e-12 {
                    top = value;
                    best = shift;
                }
            }
            shift += 1;
        }
        self.heads[idx].position = (nominal + best as i64) as f64;
    }
    pub fn process(&mut self, data: &mut [f32], frames: i32) {
        if !self.prepared || frames <= 0 {
            return;
        }
        self.configure(self.ramp_samples);
        let lowest = 4.0 - self.mask as f64;
        for frame in 0..frames as usize {
            self.ratio.next();
            let left = clean(data[2 * frame] as f64);
            let right = clean(data[2 * frame + 1] as f64);
            let slot = (self.written as usize) & self.mask;
            self.ring[slot] = [left as f32, right as f32];
            self.mono[slot] = (0.5 * (left + right)) as f32;
            self.written += 1;
            let newest = self.written as f64 - 3.0;
            let mut sum = [0.0f64; 2];
            for i in 0..2 {
                if self.heads[i].phase == 0 {
                    self.restart(i);
                }
                let lo = self.written as f64 + lowest;
                self.heads[i].position = self.heads[i].position.clamp(lo, newest);
                let weight = self.shape[self.heads[i].phase as usize] as f64;
                sum[0] += weight * self.read(self.heads[i].position, 0);
                sum[1] += weight * self.read(self.heads[i].position, 1);
                self.heads[i].position += self.ratio.value;
                self.heads[i].phase += 1;
                if self.heads[i].phase == self.grain {
                    self.heads[i].phase = 0;
                }
            }
            data[2 * frame] = output(sum[0]);
            data[2 * frame + 1] = output(sum[1]);
        }
    }
}

pub struct Vibrato {
    pub rate_hz: f32,
    pub depth: f32,
    sample_rate: f64,
    ramp_samples: i32,
    prepared: bool,
    phase: f64,
    buffer: StereoBuffer,
    controls: [Ramp; 2],
}
impl Default for Vibrato {
    fn default() -> Self {
        Vibrato {
            rate_hz: 5.0,
            depth: 0.3,
            sample_rate: 48000.0,
            ramp_samples: 720,
            prepared: false,
            phase: 0.0,
            buffer: StereoBuffer::default(),
            controls: [Ramp::default(); 2],
        }
    }
}
impl Vibrato {
    pub fn prepare(&mut self, sample_rate: f64) {
        self.sample_rate = rate(sample_rate);
        self.ramp_samples = ramp_length(self.sample_rate);
        self.buffer.prepare((self.sample_rate * 0.1).ceil() as usize + 4);
        self.prepared = true;
        self.reset();
    }
    fn configure(&mut self, samples: i32) {
        let hz = bound(self.rate_hz as f64, 0.5, 12.0, 5.0);
        let semitones = 2.0 * bound(self.depth as f64, 0.0, 1.0, 0.3);
        let step = 2.0 * PI * hz / self.sample_rate;
        self.controls[0].set(step, samples);
        self.controls[1].set((2f64.powf(semitones / 12.0) - 1.0) / step, samples);
    }
    pub fn reset(&mut self) {
        self.buffer.clear();
        self.phase = 0.0;
        self.configure(0);
    }
    pub fn process(&mut self, data: &mut [f32], frames: i32) {
        if !self.prepared || frames <= 0 {
            return;
        }
        self.configure(self.ramp_samples);
        for frame in 0..frames as usize {
            for c in &mut self.controls {
                c.next();
            }
            let delay = 1.0 + self.controls[1].value * (1.0 - self.phase.cos());
            let left = self.buffer.read(delay, 0);
            let right = self.buffer.read(delay, 1);
            self.buffer.write(data[2 * frame] as f64, data[2 * frame + 1] as f64);
            self.buffer.advance();
            self.phase += self.controls[0].value;
            if self.phase >= 2.0 * PI {
                self.phase -= 2.0 * PI;
            }
            data[2 * frame] = output(left);
            data[2 * frame + 1] = output(right);
        }
    }
}

pub struct RingModulator {
    pub frequency_hz: f32,
    sample_rate: f64,
    ramp_samples: i32,
    prepared: bool,
    phase: f64,
    step: Ramp,
}
impl Default for RingModulator {
    fn default() -> Self {
        RingModulator {
            frequency_hz: 100.0,
            sample_rate: 48000.0,
            ramp_samples: 720,
            prepared: false,
            phase: 0.0,
            step: Ramp::default(),
        }
    }
}
impl RingModulator {
    pub fn prepare(&mut self, sample_rate: f64) {
        self.sample_rate = rate(sample_rate);
        self.ramp_samples = ramp_length(self.sample_rate);
        self.prepared = true;
        self.reset();
    }
    fn configure(&mut self, samples: i32) {
        self.step.set(2.0 * PI * bound(self.frequency_hz as f64, 5.0, 5000.0, 100.0) / self.sample_rate, samples);
    }
    pub fn reset(&mut self) {
        self.phase = 0.0;
        self.configure(0);
    }
    pub fn process(&mut self, data: &mut [f32], frames: i32) {
        if !self.prepared || frames <= 0 {
            return;
        }
        self.configure(self.ramp_samples);
        for frame in 0..frames as usize {
            let carrier = self.phase.sin();
            self.phase += self.step.next();
            if self.phase >= 2.0 * PI {
                self.phase -= 2.0 * PI;
            }
            data[2 * frame] = output(clean(data[2 * frame] as f64) * carrier);
            data[2 * frame + 1] = output(clean(data[2 * frame + 1] as f64) * carrier);
        }
    }
}

pub struct Limiter {
    pub lookahead_ms: f32,
    pub ceiling_db: f32,
    pub release_ms: f32,
    sample_rate: f64,
    ramp_samples: i32,
    prepared: bool,
    gain: f64,
    hold_remaining: i32,
    buffer: StereoBuffer,
    gains: Vec<f64>,
    gain_position: usize,
    gain_sum: f64,
    box_width: i32,
    since_exact: i32,
    history: [[f64; 4]; 2],
    controls: [Ramp; 3],
    release_key: f64,
}
impl Default for Limiter {
    fn default() -> Self {
        Limiter {
            lookahead_ms: 3.0,
            ceiling_db: -1.0,
            release_ms: 100.0,
            sample_rate: 48000.0,
            ramp_samples: 720,
            prepared: false,
            gain: 1.0,
            hold_remaining: 0,
            buffer: StereoBuffer::default(),
            gains: Vec::new(),
            gain_position: 0,
            gain_sum: 0.0,
            box_width: 0,
            since_exact: 0,
            history: [[0.0; 4]; 2],
            controls: [Ramp::default(); 3],
            release_key: -1.0,
        }
    }
}
impl Limiter {
    pub fn prepare(&mut self, sample_rate: f64) {
        self.sample_rate = rate(sample_rate);
        self.ramp_samples = ramp_length(self.sample_rate);
        self.buffer.prepare((self.sample_rate * 0.005).ceil() as usize + 3);
        self.gains = vec![1.0; (self.sample_rate * 0.005).ceil() as usize + 3];
        self.prepared = true;
        self.reset();
    }
    pub fn latency_frames(&self) -> i32 {
        (bound(self.lookahead_ms as f64, 1.0, 5.0, 3.0) * self.sample_rate * 0.001).round() as i32
    }
    fn configure(&mut self, samples: i32) {
        let latency = self.latency_frames() as f64;
        self.controls[0].set(latency, samples);
        self.controls[1].set(db_gain(bound(self.ceiling_db as f64, -24.0, 0.0, -1.0)), samples);
        let r = bound(self.release_ms as f64, 5.0, 2000.0, 100.0);
        time_control(&mut self.controls[2], &mut self.release_key, r, self.sample_rate, samples);
    }
    pub fn reset(&mut self) {
        self.buffer.clear();
        self.history = [[0.0; 4]; 2];
        self.gain = 1.0;
        self.hold_remaining = 0;
        self.gains.iter_mut().for_each(|g| *g = 1.0);
        self.gain_position = 0;
        self.configure(0);
        self.box_width = self.controls[0].value as i32 + 1;
        self.gain_sum = self.box_width as f64;
        self.since_exact = 0;
    }
    pub fn process(&mut self, data: &mut [f32], frames: i32) {
        if !self.prepared || frames <= 0 {
            return;
        }
        self.configure(self.ramp_samples);
        for frame in 0..frames as usize {
            for c in &mut self.controls {
                c.next();
            }
            let left = clean(data[2 * frame] as f64);
            let right = clean(data[2 * frame + 1] as f64);
            let mut peak = left.abs().max(right.abs());
            for channel in 0..2 {
                let h = &mut self.history[channel];
                h[0] = h[1];
                h[1] = h[2];
                h[2] = h[3];
                h[3] = if channel == 0 { left } else { right };
                for phase in 1..4 {
                    let t = phase as f64 * 0.25;
                    let interpolated = h[1] + 0.5 * t * (h[2] - h[0] + t * (2.0 * h[0] - 5.0 * h[1] + 4.0 * h[2] - h[3] + t * (3.0 * (h[1] - h[2]) + h[3] - h[0])));
                    peak = peak.max(interpolated.abs());
                }
            }
            let ceiling = self.controls[1].value;
            let desired = if peak > ceiling { ceiling / peak } else { 1.0 };
            if desired <= self.gain {
                self.gain = desired;
                self.hold_remaining = (self.sample_rate * 0.005).ceil() as i32 + 3;
            } else if self.hold_remaining > 0 {
                self.hold_remaining -= 1;
            } else {
                self.gain = desired + self.controls[2].value * (self.gain - desired);
            }
            let size = self.gains.len();
            self.gains[self.gain_position] = self.gain;
            let width = (self.controls[0].value as i32).min(size as i32 - 2) + 1;
            if width != self.box_width || {
                self.since_exact += 1;
                self.since_exact >= width
            } {
                self.box_width = width;
                self.since_exact = 0;
                self.gain_sum = 0.0;
                for i in 0..width as usize {
                    self.gain_sum += self.gains[(self.gain_position + size - i) % size];
                }
            } else {
                self.gain_sum += self.gain - self.gains[(self.gain_position + size - width as usize) % size];
            }
            self.gain_position += 1;
            if self.gain_position == size {
                self.gain_position = 0;
            }
            let smoothed = (self.gain_sum / width as f64).min(1.0);
            self.buffer.write(left, right);
            let delayed_l = self.buffer.read(self.controls[0].value, 0);
            let delayed_r = self.buffer.read(self.controls[0].value, 1);
            self.buffer.advance();
            let ceiling32 = ceiling as f32;
            let safe_ceiling = f32::from_bits(ceiling32.to_bits().saturating_sub(1)) as f64;
            data[2 * frame] = output((delayed_l * smoothed).clamp(-safe_ceiling, safe_ceiling));
            data[2 * frame + 1] = output((delayed_r * smoothed).clamp(-safe_ceiling, safe_ceiling));
        }
    }
}

pub struct Expander {
    pub threshold_db: f32,
    pub ratio: f32,
    pub attack_ms: f32,
    pub release_ms: f32,
    sample_rate: f64,
    ramp_samples: i32,
    prepared: bool,
    envelope: f64,
    gain: f64,
    controls: [Ramp; 4],
}
impl Default for Expander {
    fn default() -> Self {
        Expander {
            threshold_db: -24.0,
            ratio: 2.0,
            attack_ms: 5.0,
            release_ms: 100.0,
            sample_rate: 48000.0,
            ramp_samples: 720,
            prepared: false,
            envelope: 0.0,
            gain: 1.0,
            controls: [Ramp::default(); 4],
        }
    }
}
impl Expander {
    pub fn prepare(&mut self, sample_rate: f64) {
        self.sample_rate = rate(sample_rate);
        self.ramp_samples = ramp_length(self.sample_rate);
        self.prepared = true;
        self.reset();
    }
    fn configure(&mut self, samples: i32) {
        self.controls[0].set(bound(self.threshold_db as f64, -80.0, 0.0, -24.0), samples);
        self.controls[1].set(bound(self.ratio as f64, 1.0, 10.0, 2.0), samples);
        self.controls[2].set(time_pole(bound(self.attack_ms as f64, 0.1, 200.0, 5.0), self.sample_rate), samples);
        self.controls[3].set(time_pole(bound(self.release_ms as f64, 5.0, 2000.0, 100.0), self.sample_rate), samples);
    }
    pub fn reset(&mut self) {
        self.envelope = 0.0;
        self.gain = 1.0;
        self.configure(0);
    }
    pub fn process(&mut self, data: &mut [f32], frames: i32) {
        if !self.prepared || frames <= 0 {
            return;
        }
        self.configure(self.ramp_samples);
        for frame in 0..frames as usize {
            for c in &mut self.controls {
                c.next();
            }
            let left = clean(data[2 * frame] as f64);
            let right = clean(data[2 * frame + 1] as f64);
            let level = left.abs().max(right.abs());
            let pole = if level > self.envelope { self.controls[2].value } else { self.controls[3].value };
            self.envelope = level + pole * (self.envelope - level);
            let level_db = if self.envelope > 1.0e-12 { 20.0 * self.envelope.log10() } else { -240.0 };
            let under = self.controls[0].value - level_db;
            let mut reduction_db = 0.0;
            if under > 0.0 && self.controls[1].value > 1.0 {
                reduction_db = -(under * (1.0 - 1.0 / self.controls[1].value)).min(60.0);
            }
            let target = db_gain(reduction_db);
            self.gain = if target < self.gain {
                target
            } else {
                target + self.controls[3].value * (self.gain - target)
            };
            data[2 * frame] = output(left * self.gain);
            data[2 * frame + 1] = output(right * self.gain);
        }
    }
}

pub struct Clipper {
    pub ceiling_db: f32,
    pub drive_db: f32,
    sample_rate: f64,
    ramp_samples: i32,
    prepared: bool,
    controls: [Ramp; 2],
}
impl Default for Clipper {
    fn default() -> Self {
        Clipper {
            ceiling_db: -1.0,
            drive_db: 0.0,
            sample_rate: 48000.0,
            ramp_samples: 720,
            prepared: false,
            controls: [Ramp::default(); 2],
        }
    }
}
impl Clipper {
    pub fn prepare(&mut self, sample_rate: f64) {
        self.sample_rate = rate(sample_rate);
        self.ramp_samples = ramp_length(self.sample_rate);
        self.prepared = true;
        self.reset();
    }
    fn configure(&mut self, samples: i32) {
        self.controls[0].set(db_gain(bound(self.ceiling_db as f64, -24.0, 0.0, -1.0)), samples);
        self.controls[1].set(db_gain(bound(self.drive_db as f64, 0.0, 24.0, 0.0)), samples);
    }
    pub fn reset(&mut self) {
        self.configure(0);
    }
    pub fn process(&mut self, data: &mut [f32], frames: i32) {
        if !self.prepared || frames <= 0 {
            return;
        }
        self.configure(self.ramp_samples);
        for frame in 0..frames as usize {
            let ceiling = self.controls[0].next();
            let drive = self.controls[1].next();
            data[2 * frame] = output((clean(data[2 * frame] as f64) * drive).clamp(-ceiling, ceiling));
            data[2 * frame + 1] = output((clean(data[2 * frame + 1] as f64) * drive).clamp(-ceiling, ceiling));
        }
    }
}

pub struct Chorus {
    pub rate_hz: f32,
    pub depth: f32,
    pub mix: f32,
    sample_rate: f64,
    ramp_samples: i32,
    prepared: bool,
    phase: f64,
    buffer: StereoBuffer,
    controls: [Ramp; 3],
}
impl Default for Chorus {
    fn default() -> Self {
        Chorus {
            rate_hz: 0.8,
            depth: 0.5,
            mix: 0.5,
            sample_rate: 48000.0,
            ramp_samples: 720,
            prepared: false,
            phase: 0.0,
            buffer: StereoBuffer::default(),
            controls: [Ramp::default(); 3],
        }
    }
}
impl Chorus {
    pub fn prepare(&mut self, sample_rate: f64) {
        self.sample_rate = rate(sample_rate);
        self.ramp_samples = ramp_length(self.sample_rate);
        self.buffer.prepare((self.sample_rate * 0.05).ceil() as usize + 4);
        self.prepared = true;
        self.reset();
    }
    fn configure(&mut self, samples: i32) {
        self.controls[0].set(2.0 * PI * bound(self.rate_hz as f64, 0.05, 8.0, 0.8) / self.sample_rate, samples);
        self.controls[1].set(bound(self.depth as f64, 0.0, 1.0, 0.5), samples);
        self.controls[2].set(bound(self.mix as f64, 0.0, 1.0, 0.5), samples);
    }
    pub fn reset(&mut self) {
        self.buffer.clear();
        self.phase = 0.0;
        self.configure(0);
    }
    pub fn process(&mut self, data: &mut [f32], frames: i32) {
        if !self.prepared || frames <= 0 {
            return;
        }
        self.configure(self.ramp_samples);
        for frame in 0..frames as usize {
            for c in &mut self.controls {
                c.next();
            }
            let dry_l = clean(data[2 * frame] as f64);
            let dry_r = clean(data[2 * frame + 1] as f64);
            let mod_ms = self.controls[1].value * 10.0;
            let delay_l = (12.0 + mod_ms * self.phase.sin()) * self.sample_rate * 0.001;
            let delay_l = delay_l.max(1.0);
            let delay_r = ((12.0 + mod_ms * (self.phase + PI).sin()) * self.sample_rate * 0.001).max(1.0);
            let wet_l = self.buffer.read(delay_l, 0);
            let wet_r = self.buffer.read(delay_r, 1);
            self.buffer.write(dry_l, dry_r);
            self.buffer.advance();
            self.phase += self.controls[0].value;
            if self.phase >= 2.0 * PI {
                self.phase -= 2.0 * PI;
            }
            let wet = self.controls[2].value;
            data[2 * frame] = output(dry_l * (1.0 - wet) + wet_l * wet);
            data[2 * frame + 1] = output(dry_r * (1.0 - wet) + wet_r * wet);
        }
    }
}

pub struct DeEsser {
    pub frequency_hz: f32,
    pub threshold_db: f32,
    pub amount: f32,
    sample_rate: f64,
    ramp_samples: i32,
    prepared: bool,
    low_state: [f64; 2],
    envelope: f64,
    gain: f64,
    controls: [Ramp; 3],
}
impl Default for DeEsser {
    fn default() -> Self {
        DeEsser {
            frequency_hz: 6500.0,
            threshold_db: -24.0,
            amount: 0.7,
            sample_rate: 48000.0,
            ramp_samples: 720,
            prepared: false,
            low_state: [0.0; 2],
            envelope: 0.0,
            gain: 1.0,
            controls: [Ramp::default(); 3],
        }
    }
}
impl DeEsser {
    pub fn prepare(&mut self, sample_rate: f64) {
        self.sample_rate = rate(sample_rate);
        self.ramp_samples = ramp_length(self.sample_rate);
        self.prepared = true;
        self.reset();
    }
    fn configure(&mut self, samples: i32) {
        let freq = bound(self.frequency_hz as f64, 2000.0, 12000.0, 6500.0);
        let alpha = 1.0 - (-2.0 * PI * freq / self.sample_rate).exp();
        self.controls[0].set(alpha, samples);
        self.controls[1].set(bound(self.threshold_db as f64, -60.0, 0.0, -24.0), samples);
        self.controls[2].set(bound(self.amount as f64, 0.0, 1.0, 0.7), samples);
    }
    pub fn reset(&mut self) {
        self.low_state = [0.0; 2];
        self.envelope = 0.0;
        self.gain = 1.0;
        self.configure(0);
    }
    pub fn process(&mut self, data: &mut [f32], frames: i32) {
        if !self.prepared || frames <= 0 {
            return;
        }
        self.configure(self.ramp_samples);
        for frame in 0..frames as usize {
            for c in &mut self.controls {
                c.next();
            }
            let alpha = self.controls[0].value.clamp(0.0, 1.0);
            let mut highs = [0.0f64; 2];
            for ch in 0..2 {
                let input = clean(data[2 * frame + ch] as f64);
                self.low_state[ch] += alpha * (input - self.low_state[ch]);
                highs[ch] = input - self.low_state[ch];
            }
            let hf = highs[0].abs().max(highs[1].abs());
            let pole = if hf > self.envelope { 0.35 } else { 0.0015 };
            self.envelope = hf + pole * (self.envelope - hf);
            let level_db = if self.envelope > 1.0e-12 { 20.0 * self.envelope.log10() } else { -240.0 };
            let mut target = 1.0;
            if level_db > self.controls[1].value && self.controls[2].value > 0.0 {
                let cut_db = ((level_db - self.controls[1].value) * 1.5).min(18.0) * self.controls[2].value;
                target = db_gain(-cut_db);
            }
            self.gain = if target < self.gain {
                target
            } else {
                target + 0.002 * (self.gain - target)
            };
            for ch in 0..2 {
                let input = clean(data[2 * frame + ch] as f64);
                data[2 * frame + ch] = output(input - highs[ch] + highs[ch] * self.gain);
            }
        }
    }
}

pub struct EightD {
    pub speed_hz: f32,
    pub depth: f32,
    sample_rate: f64,
    ramp_samples: i32,
    prepared: bool,
    phase: f64,
    controls: [Ramp; 2],
}
impl Default for EightD {
    fn default() -> Self {
        EightD {
            speed_hz: 0.15,
            depth: 1.0,
            sample_rate: 48000.0,
            ramp_samples: 720,
            prepared: false,
            phase: 0.0,
            controls: [Ramp::default(); 2],
        }
    }
}
impl EightD {
    pub fn prepare(&mut self, sample_rate: f64) {
        self.sample_rate = rate(sample_rate);
        self.ramp_samples = ramp_length(self.sample_rate);
        self.prepared = true;
        self.reset();
    }
    fn configure(&mut self, samples: i32) {
        self.controls[0].set(2.0 * PI * bound(self.speed_hz as f64, 0.02, 2.0, 0.15) / self.sample_rate, samples);
        self.controls[1].set(bound(self.depth as f64, 0.0, 1.0, 1.0), samples);
    }
    pub fn reset(&mut self) {
        self.phase = 0.0;
        self.configure(0);
    }
    pub fn process(&mut self, data: &mut [f32], frames: i32) {
        if !self.prepared || frames <= 0 {
            return;
        }
        self.configure(self.ramp_samples);
        for frame in 0..frames as usize {
            let step = self.controls[0].next();
            let depth = self.controls[1].next();
            let pan = self.phase.sin() * depth;
            let angle = (pan + 1.0) * PI * 0.25;
            let left_gain = angle.cos();
            let right_gain = angle.sin();
            data[2 * frame] = output(clean(data[2 * frame] as f64) * left_gain);
            data[2 * frame + 1] = output(clean(data[2 * frame + 1] as f64) * right_gain);
            self.phase += step;
            if self.phase >= 2.0 * PI {
                self.phase -= 2.0 * PI;
            }
        }
    }
}

// ---- rack (audio_fx_jni semantics) ----------------------------------------

pub const KIND_EQ: i32 = 0;
pub const KIND_LOW_PASS: i32 = 1;
pub const KIND_HIGH_PASS: i32 = 2;
pub const KIND_REVERB: i32 = 3;
pub const KIND_ECHO: i32 = 4;
pub const KIND_COMPRESSOR: i32 = 5;
pub const KIND_GATE: i32 = 6;
pub const KIND_LIMITER: i32 = 7;
pub const KIND_PITCH: i32 = 8;
pub const KIND_VIBRATO: i32 = 9;
pub const KIND_RING_MODULATOR: i32 = 10;
pub const KIND_DE_HUM: i32 = 11;
pub const KIND_EXPANDER: i32 = 12;
pub const KIND_CLIPPER: i32 = 13;
pub const KIND_CHORUS: i32 = 14;
pub const KIND_DE_ESSER: i32 = 15;
pub const KIND_EIGHT_D: i32 = 16;

pub fn param_count(kind: i32) -> Option<usize> {
    Some(match kind {
        KIND_EQ => 13,
        KIND_LOW_PASS | KIND_HIGH_PASS => 4,
        KIND_REVERB => 6,
        KIND_ECHO => 5,
        KIND_COMPRESSOR => 6,
        KIND_GATE => 5,
        KIND_LIMITER => 3,
        KIND_PITCH => 1,
        KIND_VIBRATO => 2,
        KIND_RING_MODULATOR => 1,
        KIND_DE_HUM => 2,
        KIND_EXPANDER => 4,
        KIND_CLIPPER => 2,
        KIND_CHORUS => 3,
        KIND_DE_ESSER => 3,
        KIND_EIGHT_D => 2,
        _ => return None,
    })
}

pub enum Effect {
    Eq(Equalizer),
    Filters(Filters),
    Reverb(Reverb),
    Delay(Delay),
    Compressor(Compressor),
    Gate(NoiseGate),
    Limiter(Limiter),
    Pitch(PitchShifter),
    Vibrato(Vibrato),
    Ring(RingModulator),
    DeHum(DeHum),
    Expander(Expander),
    Clipper(Clipper),
    Chorus(Chorus),
    DeEsser(DeEsser),
    EightD(EightD),
}
impl Effect {
    fn prepare(&mut self, sample_rate: f64) {
        match self {
            Effect::Eq(e) => e.prepare(sample_rate),
            Effect::Filters(e) => e.prepare(sample_rate),
            Effect::Reverb(e) => e.prepare(sample_rate),
            Effect::Delay(e) => e.prepare(sample_rate),
            Effect::Compressor(e) => e.prepare(sample_rate),
            Effect::Gate(e) => e.prepare(sample_rate),
            Effect::Limiter(e) => e.prepare(sample_rate),
            Effect::Pitch(e) => e.prepare(sample_rate),
            Effect::Vibrato(e) => e.prepare(sample_rate),
            Effect::Ring(e) => e.prepare(sample_rate),
            Effect::DeHum(e) => e.prepare(sample_rate),
            Effect::Expander(e) => e.prepare(sample_rate),
            Effect::Clipper(e) => e.prepare(sample_rate),
            Effect::Chorus(e) => e.prepare(sample_rate),
            Effect::DeEsser(e) => e.prepare(sample_rate),
            Effect::EightD(e) => e.prepare(sample_rate),
        }
    }
    fn reset(&mut self) {
        match self {
            Effect::Eq(e) => e.reset(),
            Effect::Filters(e) => e.reset(),
            Effect::Reverb(e) => e.reset(),
            Effect::Delay(e) => e.reset(),
            Effect::Compressor(e) => e.reset(),
            Effect::Gate(e) => e.reset(),
            Effect::Limiter(e) => e.reset(),
            Effect::Pitch(e) => e.reset(),
            Effect::Vibrato(e) => e.reset(),
            Effect::Ring(e) => e.reset(),
            Effect::DeHum(e) => e.reset(),
            Effect::Expander(e) => e.reset(),
            Effect::Clipper(e) => e.reset(),
            Effect::Chorus(e) => e.reset(),
            Effect::DeEsser(e) => e.reset(),
            Effect::EightD(e) => e.reset(),
        }
    }
    fn process(&mut self, data: &mut [f32], frames: i32) {
        match self {
            Effect::Eq(e) => e.process(data, frames),
            Effect::Filters(e) => e.process(data, frames),
            Effect::Reverb(e) => e.process(data, frames),
            Effect::Delay(e) => e.process(data, frames),
            Effect::Compressor(e) => e.process(data, frames),
            Effect::Gate(e) => e.process(data, frames),
            Effect::Limiter(e) => e.process(data, frames),
            Effect::Pitch(e) => e.process(data, frames),
            Effect::Vibrato(e) => e.process(data, frames),
            Effect::Ring(e) => e.process(data, frames),
            Effect::DeHum(e) => e.process(data, frames),
            Effect::Expander(e) => e.process(data, frames),
            Effect::Clipper(e) => e.process(data, frames),
            Effect::Chorus(e) => e.process(data, frames),
            Effect::DeEsser(e) => e.process(data, frames),
            Effect::EightD(e) => e.process(data, frames),
        }
    }
    fn latency(&self) -> i32 {
        match self {
            Effect::Limiter(e) => e.latency_frames(),
            _ => 0,
        }
    }
}

fn make_effect(kind: i32) -> Option<Effect> {
    Some(match kind {
        KIND_EQ => Effect::Eq(Equalizer::default()),
        KIND_LOW_PASS => {
            let mut f = Filters::default();
            f.low_pass = true;
            Effect::Filters(f)
        }
        KIND_HIGH_PASS => {
            let mut f = Filters::default();
            f.low_pass = false;
            f.high_pass = true;
            Effect::Filters(f)
        }
        KIND_REVERB => Effect::Reverb(Reverb::default()),
        KIND_ECHO => Effect::Delay(Delay::default()),
        KIND_COMPRESSOR => Effect::Compressor(Compressor::default()),
        KIND_GATE => Effect::Gate(NoiseGate::default()),
        KIND_LIMITER => Effect::Limiter(Limiter::default()),
        KIND_PITCH => Effect::Pitch(PitchShifter::default()),
        KIND_VIBRATO => Effect::Vibrato(Vibrato::default()),
        KIND_RING_MODULATOR => Effect::Ring(RingModulator::default()),
        KIND_DE_HUM => Effect::DeHum(DeHum::default()),
        KIND_EXPANDER => Effect::Expander(Expander::default()),
        KIND_CLIPPER => Effect::Clipper(Clipper::default()),
        KIND_CHORUS => Effect::Chorus(Chorus::default()),
        KIND_DE_ESSER => Effect::DeEsser(DeEsser::default()),
        KIND_EIGHT_D => Effect::EightD(EightD::default()),
        _ => return None,
    })
}

fn apply_params(kind: i32, effect: &mut Effect, p: &[f32]) {
    match effect {
        Effect::Eq(e) => {
            e.low_shelf.frequency = p[0];
            e.low_shelf.gain_db = p[1];
            for i in 0..3 {
                e.peaks[i].frequency = p[2 + 3 * i];
                e.peaks[i].gain_db = p[3 + 3 * i];
                e.peaks[i].q = p[4 + 3 * i];
            }
            e.high_shelf.frequency = p[11];
            e.high_shelf.gain_db = p[12];
        }
        Effect::Filters(f) => {
            if kind == KIND_LOW_PASS {
                f.low_pass_hz = p[0];
            } else {
                f.high_pass_hz = p[0];
            }
            f.resonance = p[1];
            f.slope = if p[2] >= 18.0 { 24 } else { 12 };
            f.flat = p[3] >= 0.5;
        }
        Effect::Reverb(e) => {
            e.room_size = p[0];
            e.damping = p[1];
            e.wet = p[2];
            e.dry = p[3];
            e.width = p[4];
            e.pre_delay_ms = p[5];
        }
        Effect::Delay(e) => {
            e.time_ms = p[0];
            e.feedback = p[1];
            e.mix = p[2];
            e.ping_pong = p[3] >= 0.5;
            e.low_cut_hz = p[4];
        }
        Effect::Compressor(e) => {
            e.threshold_db = p[0];
            e.ratio = p[1];
            e.attack_ms = p[2];
            e.release_ms = p[3];
            e.knee_db = p[4];
            e.makeup_db = p[5];
        }
        Effect::Gate(e) => {
            e.threshold_db = p[0];
            e.attack_ms = p[1];
            e.hold_ms = p[2];
            e.release_ms = p[3];
            e.range_db = p[4];
        }
        Effect::Limiter(e) => {
            e.lookahead_ms = p[0];
            e.ceiling_db = p[1];
            e.release_ms = p[2];
        }
        Effect::Pitch(e) => e.semitones = p[0],
        Effect::Vibrato(e) => {
            e.rate_hz = p[0];
            e.depth = p[1];
        }
        Effect::Ring(e) => e.frequency_hz = p[0],
        Effect::DeHum(e) => {
            e.fundamental = p[0];
            e.depth = p[1];
        }
        Effect::Expander(e) => {
            e.threshold_db = p[0];
            e.ratio = p[1];
            e.attack_ms = p[2];
            e.release_ms = p[3];
        }
        Effect::Clipper(e) => {
            e.ceiling_db = p[0];
            e.drive_db = p[1];
        }
        Effect::Chorus(e) => {
            e.rate_hz = p[0];
            e.depth = p[1];
            e.mix = p[2];
        }
        Effect::DeEsser(e) => {
            e.frequency_hz = p[0];
            e.threshold_db = p[1];
            e.amount = p[2];
        }
        Effect::EightD(e) => {
            e.speed_hz = p[0];
            e.depth = p[1];
        }
    }
}

struct Unit {
    kind: i32,
    effect: Effect,
    mix: f32,
    bypass: bool,
    amount: Ramp,
}

pub struct Rack {
    units: Vec<Unit>,
    values: usize,
    fresh: bool,
    prepared: bool,
    max_block: i32,
    ramp_samples: i32,
    dry: Vec<f32>,
}

impl Rack {
    pub fn create(kinds: &[i32], sample_rate: i32, max_block: i32) -> Option<Rack> {
        if kinds.is_empty() || kinds.len() > 16 {
            return None;
        }
        let mut units = Vec::new();
        let mut values = 0usize;
        for &kind in kinds {
            let params = param_count(kind)?;
            let effect = make_effect(kind)?;
            values += 2 + params;
            units.push(Unit { kind, effect, mix: 1.0, bypass: false, amount: Ramp::default() });
        }
        let mut rack = Rack {
            units,
            values,
            fresh: true,
            prepared: false,
            max_block: 4096,
            ramp_samples: 720,
            dry: Vec::new(),
        };
        rack.prepare_chain(sample_rate as f64, max_block);
        Some(rack)
    }

    fn prepare_chain(&mut self, sample_rate: f64, max_block: i32) {
        let sr = rate(sample_rate);
        self.ramp_samples = ramp_length(sr);
        self.max_block = max_block.clamp(1, 4096);
        self.dry = vec![0.0; 2 * self.max_block.max(0) as usize];
        for u in &mut self.units {
            u.effect.prepare(sr);
        }
        self.prepared = true;
        self.reset_chain();
    }

    fn reset_chain(&mut self) {
        for u in &mut self.units {
            u.effect.reset();
            let target = if u.bypass { 0.0 } else { bound(u.mix as f64, 0.0, 1.0, 1.0) };
            u.amount.reset(target);
        }
    }

    pub fn set(&mut self, values: &[f32]) -> bool {
        if values.len() != self.values {
            return false;
        }
        let mut p = values;
        for u in &mut self.units {
            let (head, rest) = p.split_at(2);
            u.mix = head[0];
            u.bypass = head[1] >= 0.5;
            let n = param_count(u.kind).unwrap_or(0);
            let (params, tail) = rest.split_at(n);
            apply_params(u.kind, &mut u.effect, params);
            p = tail;
        }
        if self.fresh {
            self.reset_chain();
        }
        true
    }

    pub fn process(&mut self, data: &mut [f32], frames: i32) {
        if !self.prepared || frames <= 0 {
            return;
        }
        let count = (frames as usize).min(data.len() / 2);
        for u in &mut self.units {
            let target = if u.bypass { 0.0 } else { bound(u.mix as f64, 0.0, 1.0, 1.0) };
            u.amount.set(target, self.ramp_samples);
            let mut offset = 0usize;
            while offset < count {
                let block = (self.max_block as usize).min(count - offset);
                let (segment, _) = data.split_at_mut(2 * (offset + block));
                let current = &mut segment[2 * offset..];
                self.dry[..2 * block].copy_from_slice(&current[..2 * block]);
                u.effect.process(current, block as i32);
                // Interleaved stereo as exact pairs: one bounds check per
                // frame instead of four indexed accesses.
                for (cur, dry) in current[..2 * block]
                    .chunks_exact_mut(2)
                    .zip(self.dry[..2 * block].chunks_exact(2))
                {
                    let amount = u.amount.next();
                    cur[0] = output(dry[0] as f64 + amount * (cur[0] as f64 - dry[0] as f64));
                    cur[1] = output(dry[1] as f64 + amount * (cur[1] as f64 - dry[1] as f64));
                }
                offset += block;
            }
        }
        self.fresh = false;
    }

    pub fn reset(&mut self) {
        self.reset_chain();
        self.fresh = true;
    }

    pub fn latency(&self) -> i32 {
        self.units.iter().map(|u| u.effect.latency()).sum()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn sine(frames: usize) -> Vec<f32> {
        let mut v = Vec::with_capacity(frames * 2);
        for i in 0..frames {
            let s = (i as f64 * 0.05).sin() as f32 * 0.8;
            v.push(s);
            v.push(s * 0.5);
        }
        v
    }

    #[test]
    fn ramp_settles_on_target() {
        let mut r = Ramp::default();
        r.reset(1.0);
        r.set(3.0, 2);
        assert_eq!(r.next(), 2.0);
        assert_eq!(r.next(), 3.0);
        assert_eq!(r.next(), 3.0);
    }

    #[test]
    fn equalizer_runs_and_bounds_output() {
        let mut eq = Equalizer::default();
        eq.prepare(48000.0);
        let mut data = sine(512);
        eq.process(&mut data, 512);
        assert!(data.iter().all(|v| v.is_finite() && v.abs() <= 1.0e12));
    }

    #[test]
    fn each_kind_processes_without_panicking() {
        for kind in 0..=16 {
            let n = param_count(kind).unwrap();
            let mut rack = Rack::create(&[kind], 48000, 1024).unwrap();
            let mut values = vec![1.0f32, 0.0];
            values.extend((0..n).map(|i| 0.5 + i as f32 * 0.1));
            assert!(rack.set(&values), "kind {kind}");
            let mut data = sine(256);
            rack.process(&mut data, 256);
            assert!(data.iter().all(|v| v.is_finite()), "kind {kind}");
        }
    }

    #[test]
    fn bad_kind_and_bad_values_rejected() {
        assert!(Rack::create(&[99], 48000, 1024).is_none());
        let mut rack = Rack::create(&[KIND_CLIPPER], 48000, 1024).unwrap();
        assert!(!rack.set(&[1.0, 0.0]));
        assert!(rack.set(&[1.0, 0.0, -1.0, 6.0]));
    }

    #[test]
    fn limiter_reports_latency() {
        let rack = Rack::create(&[KIND_LIMITER], 48000, 1024).unwrap();
        assert_eq!(rack.latency(), 144);
    }
}
