//! ML inference glue: a backend-neutral `InferenceSession` trait plus the
//! depth-estimation and background-removal pipelines built on the ported
//! `cutout` matte refinement. Concrete backends (ncnn / ONNX Runtime /
//! wgpu) implement the trait; the originals (ai_jni.cpp, depth.cpp ncnn
//! paths, whisper_jni.cpp) plug in the same way. No backend is linked by
//! default — `NullSession` returns an error.

use crate::cutout;
use crate::image::RgbaImage;
use std::sync::atomic::AtomicBool;

#[derive(Clone, Debug)]
pub struct Tensor {
    pub shape: Vec<i64>,
    pub data: Vec<f32>,
}

impl Tensor {
    pub fn new(shape: Vec<i64>, data: Vec<f32>) -> Tensor {
        Tensor { shape, data }
    }
    pub fn elements(&self) -> usize {
        self.shape.iter().product::<i64>().max(0) as usize
    }
}

pub trait InferenceSession: Send {
    fn name(&self) -> &str;
    /// Square model input size the session expects (letterboxed).
    fn input_size(&self) -> usize {
        256
    }
    fn run(&mut self, inputs: &[Tensor]) -> Result<Vec<Tensor>, String>;
}

pub struct NullSession {
    pub label: String,
}

impl NullSession {
    pub fn new(label: &str) -> NullSession {
        NullSession { label: label.to_string() }
    }
}

impl InferenceSession for NullSession {
    fn name(&self) -> &str {
        &self.label
    }
    fn run(&mut self, _inputs: &[Tensor]) -> Result<Vec<Tensor>, String> {
        Err(format!("no inference backend linked for {}", self.label))
    }
}

/// Letterbox an RGBA image into a 3-plane NCHW tensor at `size`x`size`
/// (planes filled 0.5 outside the letterbox, matching cutout::net_input).
pub fn letterbox_tensor(image: &RgbaImage, size: usize) -> (Tensor, cutout::Letterbox) {
    let bx = cutout::letterbox(image.w as i32, image.h as i32, size as i32);
    let mut planes = vec![0.5f32; 3 * size * size];
    cutout::net_input(&image.px, image.w * 4, image.w as i32, image.h as i32, size as i32, &bx, &mut planes);
    (Tensor::new(vec![1, 3, size as i64, size as i64], planes), bx)
}

/// Sample a single-channel model output (size x size) back to image pixels.
pub fn unletterbox(data: &[f32], size: usize, bx: &cutout::Letterbox, out_w: usize, out_h: usize) -> RgbaImage {
    let mut out = RgbaImage::new(out_w, out_h, [0, 0, 0, 255]);
    let at = |u: f32, v: f32| -> f32 {
        let x = (u * (size as f32 - 1.0)).clamp(0.0, size as f32 - 1.0);
        let y = (v * (size as f32 - 1.0)).clamp(0.0, size as f32 - 1.0);
        let x0 = x.floor() as usize;
        let y0 = y.floor() as usize;
        let x1 = (x0 + 1).min(size - 1);
        let y1 = (y0 + 1).min(size - 1);
        let (fx, fy) = (x - x0 as f32, y - y0 as f32);
        let g = |xx: usize, yy: usize| data.get(yy * size + xx).cloned().unwrap_or(0.0);
        g(x0, y0) * (1.0 - fx) * (1.0 - fy) + g(x1, y0) * fx * (1.0 - fy) + g(x0, y1) * (1.0 - fx) * fy + g(x1, y1) * fx * fy
    };
    for y in 0..out_h {
        for x in 0..out_w {
            // Map image pixel -> letterbox UV.
            let u = (bx.left as f32 + (x as f32 + 0.5) * bx.width as f32 / out_w as f32) / size as f32;
            let v = (bx.top as f32 + (y as f32 + 0.5) * bx.height as f32 / out_h as f32) / size as f32;
            let val = at(u, v).clamp(0.0, 1.0);
            let g = (val * 255.0).round() as u8;
            out.set(x, y, [g, g, g, 255]);
        }
    }
    out
}

/// Depth estimation: returns per-pixel depth-ish values (0..1 grayscale image
/// at the source resolution) from the session's first output plane.
pub fn estimate_depth(session: &mut dyn InferenceSession, image: &RgbaImage) -> Result<RgbaImage, String> {
    let size = session.input_size().max(1);
    let (tensor, bx) = letterbox_tensor(image, size);
    let outputs = session.run(&[tensor])?;
    let first = outputs.into_iter().next().ok_or_else(|| "empty model output".to_string())?;
    if first.data.len() < size * size {
        return Err("unexpected depth output size".to_string());
    }
    Ok(unletterbox(&first.data, size, &bx, image.w, image.h))
}

/// Background removal: matte from session -> cutout::clean + refine against
/// the source. Returns a premultiplied RGBA image with refined alpha.
pub fn remove_background(session: &mut dyn InferenceSession, image: &RgbaImage, cancel: &AtomicBool) -> Result<RgbaImage, String> {
    let size = session.input_size().max(1);
    let (tensor, bx) = letterbox_tensor(image, size);
    let outputs = session.run(&[tensor])?;
    let first = outputs.into_iter().next().ok_or_else(|| "empty model output".to_string())?;
    if first.data.len() < size * size {
        return Err("unexpected matte output size".to_string());
    }
    // Un-letterbox matte to source resolution as f32 alpha.
    let mut alpha_full = vec![0.0f32; image.w * image.h];
    let matte_img = unletterbox(&first.data, size, &bx, image.w, image.h);
    for (i, px) in matte_img.px.chunks(4).enumerate() {
        alpha_full[i] = px[0] as f32 / 255.0;
    }
    cutout::clean(&mut alpha_full, image.w as i32, image.h as i32);
    let mut rgba = image.px.clone();
    let code = cutout::refine(&mut rgba, image.w * 4, image.w as i32, image.h as i32, &alpha_full, image.w as i32, image.h as i32, cancel);
    if code < 0 {
        return Err(format!("matte refine failed ({code})"));
    }
    Ok(RgbaImage { w: image.w, h: image.h, px: rgba })
}

#[derive(Clone, Copy, Debug)]
pub struct FaceBox {
    pub x: f32,
    pub y: f32,
    pub w: f32,
    pub h: f32,
    pub confidence: f32,
}

pub trait FaceDetector: Send {
    fn detect(&mut self, image: &RgbaImage) -> Result<Vec<FaceBox>, String>;
}

impl FaceDetector for NullSession {
    fn detect(&mut self, _image: &RgbaImage) -> Result<Vec<FaceBox>, String> {
        Err(format!("no face detector linked for {}", self.label))
    }
}

/// Speech-to-text session placeholder mirroring whisper_jni.cpp's shape:
/// audio samples in, timed segments out.
#[derive(Clone, Debug)]
pub struct TranscriptSegment {
    pub start_s: f64,
    pub end_s: f64,
    pub text: String,
}

pub trait SpeechRecognizer: Send {
    fn transcribe(&mut self, samples: &[f32], sample_rate: u32) -> Result<Vec<TranscriptSegment>, String>;
}

impl SpeechRecognizer for NullSession {
    fn transcribe(&mut self, _samples: &[f32], _sample_rate: u32) -> Result<Vec<TranscriptSegment>, String> {
        Err(format!("no speech recognizer linked for {}", self.label))
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    struct FakeMatte;
    impl InferenceSession for FakeMatte {
        fn name(&self) -> &str {
            "fake-matte"
        }
        fn input_size(&self) -> usize {
            16
        }
        fn run(&mut self, inputs: &[Tensor]) -> Result<Vec<Tensor>, String> {
            let size = 16usize;
            let inp = &inputs[0].data;
            assert_eq!(inp.len(), 3 * size * size);
            // Matte: bright center square.
            let mut data = vec![0.0f32; size * size];
            for y in 4..12 {
                for x in 4..12 {
                    data[y * size + x] = 1.0;
                }
            }
            Ok(vec![Tensor::new(vec![1, 1, size as i64, size as i64], data)])
        }
    }

    struct FakeDepth;
    impl InferenceSession for FakeDepth {
        fn name(&self) -> &str {
            "fake-depth"
        }
        fn input_size(&self) -> usize {
            16
        }
        fn run(&mut self, _inputs: &[Tensor]) -> Result<Vec<Tensor>, String> {
            let size = 16usize;
            let data: Vec<f32> = (0..size * size).map(|i| (i % size) as f32 / size as f32).collect();
            Ok(vec![Tensor::new(vec![1, 1, size as i64, size as i64], data)])
        }
    }

    #[test]
    fn null_session_errors() {
        let mut s = NullSession::new("depth");
        assert!(s.run(&[]).is_err());
        let img = RgbaImage::new(4, 4, [0, 0, 0, 255]);
        assert!(estimate_depth(&mut s, &img).is_err());
    }

    #[test]
    fn depth_unletterboxes() {
        let img = RgbaImage::new(32, 16, [128, 128, 128, 255]);
        let mut s = FakeDepth;
        let depth = estimate_depth(&mut s, &img).unwrap();
        assert_eq!((depth.w, depth.h), (32, 16));
        // Left side darker than right side (x-gradient output).
        assert!(depth.get(2, 8)[0] < depth.get(29, 8)[0]);
    }

    #[test]
    fn matte_refine_runs() {
        let mut img = RgbaImage::new(32, 32, [200, 50, 50, 255]);
        for y in 8..24 {
            for x in 8..24 {
                img.set(x, y, [50, 200, 50, 255]);
            }
        }
        let mut s = FakeMatte;
        let cancel = AtomicBool::new(false);
        let cut = remove_background(&mut s, &img, &cancel).unwrap();
        assert_eq!((cut.w, cut.h), (32, 32));
        // Center should stay mostly opaque; corners should fade.
        assert!(cut.get(16, 16)[3] > 200, "{:?}", cut.get(16, 16));
        assert!(cut.get(1, 1)[3] < 128, "{:?}", cut.get(1, 1));
    }
}
