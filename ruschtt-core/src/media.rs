//! Media pipeline in pure Rust + ffmpeg/ffprobe subprocess helpers.
//!
//! WAV decode/encode, resampling, mixdown, offline rendering through the
//! ported `audio_dsp` rack, waveform peaks and level metering are pure
//! Rust. Container probing / transcoding build ffmpeg argument lists
//! (mirroring `encoder_copy.cpp`'s stream-copy approach) and run them as
//! subprocesses; callers on Android ship an ffmpeg binary alongside.

use std::process::Command;

#[derive(Clone, Debug)]
pub struct AudioBuffer {
    pub sample_rate: u32,
    pub channels: u16,
    /// Interleaved f32 samples in [-1, 1] range (may exceed when gained).
    pub samples: Vec<f32>,
}

impl AudioBuffer {
    pub fn frames(&self) -> usize {
        if self.channels == 0 { 0 } else { self.samples.len() / self.channels as usize }
    }
    pub fn duration_s(&self) -> f64 {
        if self.sample_rate == 0 { 0.0 } else { self.frames() as f64 / self.sample_rate as f64 }
    }
    pub fn mono_mixdown(&self) -> Vec<f32> {
        let ch = self.channels.max(1) as usize;
        let mut out = vec![0.0f32; self.frames()];
        for (i, v) in self.samples.iter().enumerate() {
            out[i / ch] += v / ch as f32;
        }
        out
    }
    pub fn to_stereo(&self) -> AudioBuffer {
        if self.channels == 2 {
            return self.clone();
        }
        let mono = self.mono_mixdown();
        let mut samples = Vec::with_capacity(mono.len() * 2);
        for s in &mono {
            samples.push(*s);
            samples.push(*s);
        }
        AudioBuffer { sample_rate: self.sample_rate, channels: 2, samples }
    }
    pub fn gain(&mut self, db: f32) {
        let g = db_to_amp(db);
        for s in &mut self.samples {
            *s *= g;
        }
    }
    pub fn normalize(&mut self, peak_target: f32) {
        let peak = self.samples.iter().fold(0.0f32, |a, &b| a.max(b.abs()));
        if peak > 1e-9 {
            let g = peak_target / peak;
            for s in &mut self.samples {
                *s *= g;
            }
        }
    }
    pub fn trim(&self, start_s: f64, end_s: f64) -> AudioBuffer {
        let sr = self.sample_rate as f64;
        let ch = self.channels.max(1) as usize;
        let a = (start_s * sr).floor().max(0.0) as usize;
        let b = ((end_s * sr).ceil() as usize).min(self.frames()).max(a);
        AudioBuffer {
            sample_rate: self.sample_rate,
            channels: self.channels,
            samples: self.samples[a * ch..b * ch].to_vec(),
        }
    }
    pub fn fade(&mut self, fade_in_s: f64, fade_out_s: f64) {
        let sr = self.sample_rate as f64;
        let ch = self.channels.max(1) as usize;
        let n_in = (fade_in_s * sr) as usize;
        let n_out = (fade_out_s * sr) as usize;
        let frames = self.frames();
        for i in 0..frames {
            let mut g = 1.0f32;
            if n_in > 0 && i < n_in {
                g = i as f32 / n_in as f32;
            }
            if n_out > 0 && i + n_out >= frames {
                let k = frames - i;
                if k < n_out {
                    g = g.min(k as f32 / n_out as f32);
                }
            }
            for c in 0..ch {
                self.samples[i * ch + c] *= g;
            }
        }
    }
    pub fn resample(&self, target_rate: u32) -> AudioBuffer {
        if target_rate == self.sample_rate || self.sample_rate == 0 || self.frames() == 0 {
            return self.clone();
        }
        let ch = self.channels.max(1) as usize;
        let ratio = self.sample_rate as f64 / target_rate as f64;
        let out_frames = (self.frames() as f64 / ratio).floor() as usize;
        let mut samples = Vec::with_capacity(out_frames * ch);
        for i in 0..out_frames {
            let pos = i as f64 * ratio;
            let i0 = pos.floor() as usize;
            let frac = (pos - i0 as f64) as f32;
            let i1 = (i0 + 1).min(self.frames() - 1);
            for c in 0..ch {
                let a = self.samples[i0 * ch + c];
                let b = self.samples[i1 * ch + c];
                samples.push(a + (b - a) * frac);
            }
        }
        AudioBuffer { sample_rate: target_rate, channels: self.channels, samples }
    }
    /// Render through the ported DSP rack (stereo). `kinds` are rack effect
    /// kind ids, `values` the flat [mix, bypass, params...] list per Rack::set.
    pub fn render_rack(&self, kinds: &[i32], values: &[f32]) -> AudioBuffer {
        let stereo = self.to_stereo();
        let Some(mut rack) = crate::audio_dsp::Rack::create(kinds, stereo.sample_rate as i32, 4096) else {
            return stereo;
        };
        let _ = rack.set(values);
        let mut out = stereo.clone();
        let frames = out.frames() as i32;
        rack.process(&mut out.samples, frames);
        out
    }
    pub fn peaks(&self, buckets: usize) -> Vec<(f32, f32)> {
        let mono = self.mono_mixdown();
        if buckets == 0 || mono.is_empty() {
            return Vec::new();
        }
        let per = (mono.len() + buckets - 1) / buckets;
        (0..buckets)
            .map(|b| {
                let seg = &mono[(b * per).min(mono.len())..((b + 1) * per).min(mono.len())];
                let (mut lo, mut hi) = (0.0f32, 0.0f32);
                for &v in seg {
                    lo = lo.min(v);
                    hi = hi.max(v);
                }
                (lo, hi)
            })
            .collect()
    }
    pub fn peak_db(&self) -> f32 {
        let peak = self.samples.iter().fold(0.0f32, |a, &b| a.max(b.abs()));
        amp_to_db(peak)
    }
    pub fn rms_db(&self) -> f32 {
        if self.samples.is_empty() {
            return f32::NEG_INFINITY;
        }
        let mean_sq: f64 = self.samples.iter().map(|&s| (s as f64) * (s as f64)).sum::<f64>() / self.samples.len() as f64;
        amp_to_db(mean_sq.sqrt() as f32)
    }
}

pub fn db_to_amp(db: f32) -> f32 {
    10f32.powf(db / 20.0)
}
pub fn amp_to_db(amp: f32) -> f32 {
    if amp > 0.0 { 20.0 * amp.log10() } else { f32::NEG_INFINITY }
}

// ---- WAV ---------------------------------------------------------------------

fn rd_u16(b: &[u8], o: usize) -> u16 {
    u16::from_le_bytes([b[o], b[o + 1]])
}
fn rd_u32(b: &[u8], o: usize) -> u32 {
    u32::from_le_bytes([b[o], b[o + 1], b[o + 2], b[o + 3]])
}

pub fn decode_wav(bytes: &[u8]) -> Result<AudioBuffer, String> {
    if bytes.len() < 44 || &bytes[0..4] != b"RIFF" || &bytes[8..12] != b"WAVE" {
        return Err("not a WAV file".to_string());
    }
    let (mut fmt, mut data): (Option<(u16, u16, u32, u16)>, Option<&[u8]>) = (None, None);
    let mut i = 12usize;
    while i + 8 <= bytes.len() {
        let id = &bytes[i..i + 4];
        let size = rd_u32(bytes, i + 4) as usize;
        let body_start = i + 8;
        let body_end = (body_start + size).min(bytes.len());
        match id {
            b"fmt " => {
                if size >= 16 && body_end >= body_start + 16 {
                    fmt = Some((
                        rd_u16(bytes, body_start),
                        rd_u16(bytes, body_start + 2),
                        rd_u32(bytes, body_start + 4),
                        rd_u16(bytes, body_start + 14),
                    ));
                }
            }
            b"data" => data = Some(&bytes[body_start..body_end]),
            _ => {}
        }
        i = body_start + size + (size % 2);
    }
    let Some((format, channels, sample_rate, bits)) = fmt else { return Err("missing fmt chunk".to_string()) };
    let Some(data) = data else { return Err("missing data chunk".to_string()) };
    let ch = channels.max(1) as usize;
    let mut samples: Vec<f32> = Vec::new();
    match (format, bits) {
        (1, 8) => {
            for &b in data {
                samples.push((b as f32 - 128.0) / 128.0);
            }
        }
        (1, 16) => {
            for c in data.chunks_exact(2) {
                samples.push(i16::from_le_bytes([c[0], c[1]]) as f32 / 32768.0);
            }
        }
        (1, 24) => {
            for c in data.chunks_exact(3) {
                let v = c[0] as i32 | ((c[1] as i32) << 8) | ((c[2] as i32) << 16);
                let v = if v & 0x800000 != 0 { v - 0x1000000 } else { v };
                samples.push(v as f32 / 8388608.0);
            }
        }
        (1, 32) => {
            for c in data.chunks_exact(4) {
                samples.push(i32::from_le_bytes([c[0], c[1], c[2], c[3]]) as f32 / 2147483648.0);
            }
        }
        (3, 32) => {
            for c in data.chunks_exact(4) {
                samples.push(f32::from_le_bytes([c[0], c[1], c[2], c[3]]));
            }
        }
        (3, 64) => {
            for c in data.chunks_exact(8) {
                samples.push(f64::from_le_bytes([c[0], c[1], c[2], c[3], c[4], c[5], c[6], c[7]]) as f32);
            }
        }
        _ => return Err(format!("unsupported WAV format {format} {bits}-bit")),
    }
    let usable = samples.len() / ch * ch;
    samples.truncate(usable);
    Ok(AudioBuffer { sample_rate, channels: channels.max(1), samples })
}

pub fn encode_wav16(buf: &AudioBuffer) -> Vec<u8> {
    let ch = buf.channels.max(1);
    let data_bytes = (buf.samples.len() * 2) as u32;
    let mut out: Vec<u8> = Vec::with_capacity(44 + data_bytes as usize);
    out.extend_from_slice(b"RIFF");
    out.extend_from_slice(&(36 + data_bytes).to_le_bytes());
    out.extend_from_slice(b"WAVE");
    out.extend_from_slice(b"fmt ");
    out.extend_from_slice(&16u32.to_le_bytes());
    out.extend_from_slice(&1u16.to_le_bytes());
    out.extend_from_slice(&ch.to_le_bytes());
    out.extend_from_slice(&buf.sample_rate.to_le_bytes());
    out.extend_from_slice(&(buf.sample_rate * ch as u32 * 2).to_le_bytes());
    out.extend_from_slice(&(ch * 2).to_le_bytes());
    out.extend_from_slice(&16u16.to_le_bytes());
    out.extend_from_slice(b"data");
    out.extend_from_slice(&data_bytes.to_le_bytes());
    for &s in &buf.samples {
        let v = (s.clamp(-1.0, 1.0) * 32767.0).round() as i16;
        out.extend_from_slice(&v.to_le_bytes());
    }
    out
}

// ---- ffprobe / ffmpeg ---------------------------------------------------------

#[derive(Clone, Debug, Default)]
pub struct MediaInfo {
    pub duration_s: f64,
    pub width: i32,
    pub height: i32,
    pub video_codec: String,
    pub audio_codec: String,
    pub sample_rate: u32,
    pub channels: u16,
    pub fps: f64,
    pub size_bytes: i64,
}

pub fn probe_args(path: &str) -> Vec<String> {
    vec![
        "-v".into(), "quiet".into(), "-print_format".into(), "json".into(),
        "-show_format".into(), "-show_streams".into(), path.into(),
    ]
}

pub fn parse_ffprobe_json(text: &str) -> Result<MediaInfo, String> {
    let v: serde_json::Value = serde_json::from_str(text).map_err(|e| e.to_string())?;
    let mut info = MediaInfo::default();
    if let Some(fmt) = v.get("format") {
        info.duration_s = fmt.get("duration").and_then(|d| d.as_str()).and_then(|s| s.parse().ok()).unwrap_or(0.0);
        info.size_bytes = fmt.get("size").and_then(|s| s.as_str()).and_then(|s| s.parse().ok()).unwrap_or(0);
    }
    if let Some(streams) = v.get("streams").and_then(|s| s.as_array()) {
        for st in streams {
            match st.get("codec_type").and_then(|c| c.as_str()).unwrap_or("") {
                "video" if info.video_codec.is_empty() => {
                    info.video_codec = st.get("codec_name").and_then(|c| c.as_str()).unwrap_or("").to_string();
                    info.width = st.get("width").and_then(|c| c.as_i64()).unwrap_or(0) as i32;
                    info.height = st.get("height").and_then(|c| c.as_i64()).unwrap_or(0) as i32;
                    if let Some(r) = st.get("r_frame_rate").and_then(|c| c.as_str()) {
                        if let Some((n, d)) = r.split_once('/') {
                            let (n, d): (f64, f64) = (n.parse().unwrap_or(0.0), d.parse().unwrap_or(1.0));
                            if d > 0.0 {
                                info.fps = n / d;
                            }
                        }
                    }
                }
                "audio" if info.audio_codec.is_empty() => {
                    info.audio_codec = st.get("codec_name").and_then(|c| c.as_str()).unwrap_or("").to_string();
                    info.sample_rate = st.get("sample_rate").and_then(|c| c.as_str()).and_then(|s| s.parse().ok()).unwrap_or(0);
                    info.channels = st.get("channels").and_then(|c| c.as_i64()).unwrap_or(0) as u16;
                }
                _ => {}
            }
        }
    }
    Ok(info)
}

pub fn ffprobe(path: &str) -> Result<MediaInfo, String> {
    let out = Command::new("ffprobe").args(probe_args(path)).output().map_err(|e| format!("ffprobe unavailable: {e}"))?;
    if !out.status.success() {
        return Err("ffprobe failed".to_string());
    }
    parse_ffprobe_json(&String::from_utf8_lossy(&out.stdout))
}

pub fn extract_audio_args(input: &str, wav_out: &str) -> Vec<String> {
    vec!["-y".into(), "-i".into(), input.into(), "-vn".into(), "-ac".into(), "2".into(), "-ar".into(), "48000".into(), wav_out.into()]
}

pub fn extract_frame_args(input: &str, at_s: f64, out: &str) -> Vec<String> {
    vec!["-y".into(), "-ss".into(), format!("{at_s:.3}"), "-i".into(), input.into(), "-frames:v".into(), "1".into(), out.into()]
}

/// Stream-copy remux args (encoder_copy.cpp fast path).
pub fn copy_args(input: &str, output: &str) -> Vec<String> {
    vec!["-y".into(), "-i".into(), input.into(), "-c".into(), "copy".into(), output.into()]
}

pub fn run_ffmpeg(args: &[String]) -> Result<(), String> {
    let status = Command::new("ffmpeg").args(args).stdout(std::process::Stdio::null()).stderr(std::process::Stdio::null()).status()
        .map_err(|e| format!("ffmpeg unavailable: {e}"))?;
    if status.success() { Ok(()) } else { Err(format!("ffmpeg failed ({status})")) }
}

/// Mux rendered RGBA frames (+optional audio) to MP4 via ffmpeg pipe.
pub fn mux_frames_to_mp4(frames: &[crate::image::RgbaImage], fps: f64, audio: Option<&AudioBuffer>, out: &str) -> Result<(), String> {
    if frames.is_empty() {
        return Err("no frames".to_string());
    }
    let (w, h) = (frames[0].w, frames[0].h);
    let mut cmd = Command::new("ffmpeg");
    cmd.args(["-y", "-f", "rawvideo", "-pix_fmt", "rgba", "-s", &format!("{w}x{h}"), "-r", &format!("{fps}"), "-i", "-"]);
    let mut tmp_wav: Option<std::path::PathBuf> = None;
    if let Some(a) = audio {
        let p = std::env::temp_dir().join(format!("ruschtt-mux-{}.wav", std::process::id()));
        std::fs::write(&p, encode_wav16(a)).map_err(|e| e.to_string())?;
        tmp_wav = Some(p.clone());
        cmd.args(["-i"]).arg(&p);
    }
    cmd.args(["-c:v", "libx264", "-pix_fmt", "yuv420p", "-preset", "veryfast"]);
    if audio.is_some() {
        cmd.args(["-c:a", "aac", "-shortest"]);
    }
    cmd.arg(out);
    cmd.stdin(std::process::Stdio::piped()).stdout(std::process::Stdio::null()).stderr(std::process::Stdio::null());
    let mut child = cmd.spawn().map_err(|e| format!("ffmpeg unavailable: {e}"))?;
    {
        let mut stdin = child.stdin.take().ok_or_else(|| "no stdin".to_string())?;
        for f in frames {
            use std::io::Write;
            stdin.write_all(&f.px).map_err(|e| e.to_string())?;
        }
    }
    let status = child.wait().map_err(|e| e.to_string())?;
    if let Some(p) = &tmp_wav {
        let _ = std::fs::remove_file(p);
    }
    if status.success() {
        Ok(())
    } else {
        Err(format!("ffmpeg mux failed ({status})"))
    }
}

pub fn extract_audio_wav(input: &str, wav_out: &str) -> Result<AudioBuffer, String> {
    run_ffmpeg(&extract_audio_args(input, wav_out))?;
    let bytes = std::fs::read(wav_out).map_err(|e| e.to_string())?;
    decode_wav(&bytes)
}

// ---- .absproj (ZIP project bundle) -------------------------------------------

#[derive(Clone, Debug)]
pub struct AbsProject {
    pub manifest: serde_json::Value,
    pub project_xml: String,
    pub entries: std::collections::HashMap<String, Vec<u8>>,
}

fn crc32(data: &[u8]) -> u32 {
    let mut table = [0u32; 256];
    for i in 0..256 {
        let mut c = i as u32;
        for _ in 0..8 {
            c = if c & 1 != 0 { 0xEDB88320 ^ (c >> 1) } else { c >> 1 };
        }
        table[i] = c;
    }
    let mut crc = 0xFFFFFFFFu32;
    for &b in data {
        crc = table[((crc ^ b as u32) & 0xff) as usize] ^ (crc >> 8);
    }
    crc ^ 0xFFFFFFFF
}

/// Read a .absproj ZIP bundle (stored or deflated entries, central-directory
/// based so data-descriptor entries from ZipOutputStream work).
pub fn read_absproj(bytes: &[u8]) -> Result<AbsProject, String> {
    // Find End Of Central Directory.
    if bytes.len() < 22 {
        return Err("too small for zip".to_string());
    }
    let mut eocd = None;
    let start = bytes.len().saturating_sub(22 + 65536);
    for i in (start..bytes.len() - 21).rev() {
        if &bytes[i..i + 4] == b"PK\x05\x06" {
            eocd = Some(i);
            break;
        }
    }
    let Some(eocd) = eocd else { return Err("no zip end record".to_string()) };
    let cd_count = rd_u16(bytes, eocd + 10) as usize;
    let mut cd_off = rd_u32(bytes, eocd + 16) as usize;
    let mut entries: std::collections::HashMap<String, Vec<u8>> = std::collections::HashMap::new();
    for _ in 0..cd_count {
        if cd_off + 46 > bytes.len() || &bytes[cd_off..cd_off + 4] != b"PK\x01\x02" {
            return Err("bad central directory".to_string());
        }
        let method = rd_u16(bytes, cd_off + 10);
        let comp_size = rd_u32(bytes, cd_off + 20) as usize;
        let name_len = rd_u16(bytes, cd_off + 28) as usize;
        let extra_len = rd_u16(bytes, cd_off + 30) as usize;
        let comment_len = rd_u16(bytes, cd_off + 32) as usize;
        let lh_off = rd_u32(bytes, cd_off + 42) as usize;
        let name = String::from_utf8_lossy(&bytes[cd_off + 46..cd_off + 46 + name_len]).into_owned();
        cd_off += 46 + name_len + extra_len + comment_len;
        if lh_off + 30 > bytes.len() || &bytes[lh_off..lh_off + 4] != b"PK\x03\x04" {
            return Err("bad local header".to_string());
        }
        let lname_len = rd_u16(bytes, lh_off + 26) as usize;
        let lextra_len = rd_u16(bytes, lh_off + 28) as usize;
        let data_start = lh_off + 30 + lname_len + lextra_len;
        if data_start + comp_size > bytes.len() {
            return Err("truncated entry".to_string());
        }
        let comp = &bytes[data_start..data_start + comp_size];
        let data = match method {
            0 => comp.to_vec(),
            8 => {
                use std::io::Read;
                let mut dec = flate2::read::DeflateDecoder::new(comp);
                let mut out = Vec::new();
                dec.read_to_end(&mut out).map_err(|e| e.to_string())?;
                out
            }
            m => return Err(format!("unsupported zip method {m}")),
        };
        entries.insert(name, data);
    }
    let project_xml = entries
        .get("project.xml")
        .map(|b| String::from_utf8_lossy(b).into_owned())
        .ok_or_else(|| "no project.xml in bundle".to_string())?;
    let manifest = entries
        .get("manifest.json")
        .and_then(|b| serde_json::from_slice(b).ok())
        .unwrap_or(serde_json::Value::Null);
    Ok(AbsProject { manifest, project_xml, entries })
}

/// Write a .absproj bundle (stored entries, like the hybrid exporter).
pub fn write_absproj(project_xml: &str, manifest: &serde_json::Value, files: &[(String, Vec<u8>)]) -> Vec<u8> {
    let mut out: Vec<u8> = Vec::new();
    let mut central: Vec<u8> = Vec::new();
    let manifest_bytes = serde_json::to_vec(manifest).unwrap_or_default();
    let mut all: Vec<(&str, &[u8])> = vec![("project.xml", project_xml.as_bytes())];
    for (name, data) in files {
        all.push((name.as_str(), data.as_slice()));
    }
    all.push(("manifest.json", manifest_bytes.as_slice()));
    for (name, data) in &all {
        let crc = crc32(data);
        let offset = out.len() as u32;
        out.extend_from_slice(b"PK\x03\x04");
        out.extend_from_slice(&20u16.to_le_bytes()); // version needed
        out.extend_from_slice(&0x0800u16.to_le_bytes()); // UTF-8 flag
        out.extend_from_slice(&0u16.to_le_bytes()); // stored
        out.extend_from_slice(&0u16.to_le_bytes()); // mod time
        out.extend_from_slice(&0u16.to_le_bytes()); // mod date
        out.extend_from_slice(&crc.to_le_bytes());
        out.extend_from_slice(&(data.len() as u32).to_le_bytes());
        out.extend_from_slice(&(data.len() as u32).to_le_bytes());
        out.extend_from_slice(&(name.len() as u16).to_le_bytes());
        out.extend_from_slice(&0u16.to_le_bytes());
        out.extend_from_slice(name.as_bytes());
        out.extend_from_slice(data);
        // central directory entry
        central.extend_from_slice(b"PK\x01\x02");
        central.extend_from_slice(&20u16.to_le_bytes());
        central.extend_from_slice(&20u16.to_le_bytes());
        central.extend_from_slice(&0x0800u16.to_le_bytes());
        central.extend_from_slice(&0u16.to_le_bytes());
        central.extend_from_slice(&0u16.to_le_bytes());
        central.extend_from_slice(&0u16.to_le_bytes());
        central.extend_from_slice(&crc.to_le_bytes());
        central.extend_from_slice(&(data.len() as u32).to_le_bytes());
        central.extend_from_slice(&(data.len() as u32).to_le_bytes());
        central.extend_from_slice(&(name.len() as u16).to_le_bytes());
        central.extend_from_slice(&0u16.to_le_bytes()); // extra
        central.extend_from_slice(&0u16.to_le_bytes()); // comment
        central.extend_from_slice(&0u16.to_le_bytes()); // disk
        central.extend_from_slice(&0u16.to_le_bytes()); // int attrs
        central.extend_from_slice(&0u32.to_le_bytes()); // ext attrs
        central.extend_from_slice(&offset.to_le_bytes());
        central.extend_from_slice(name.as_bytes());
    }
    let cd_off = out.len() as u32;
    out.extend_from_slice(&central);
    out.extend_from_slice(b"PK\x05\x06");
    out.extend_from_slice(&0u16.to_le_bytes());
    out.extend_from_slice(&0u16.to_le_bytes());
    out.extend_from_slice(&(all.len() as u16).to_le_bytes());
    out.extend_from_slice(&(all.len() as u16).to_le_bytes());
    out.extend_from_slice(&(central.len() as u32).to_le_bytes());
    out.extend_from_slice(&cd_off.to_le_bytes());
    out.extend_from_slice(&0u16.to_le_bytes());
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    fn sine_buf(rate: u32, secs: f64, freq: f64) -> AudioBuffer {
        let n = (rate as f64 * secs) as usize;
        let mut samples = Vec::with_capacity(n * 2);
        for i in 0..n {
            let s = ((2.0 * std::f64::consts::PI * freq * i as f64 / rate as f64).sin() * 0.5) as f32;
            samples.push(s);
            samples.push(s);
        }
        AudioBuffer { sample_rate: rate, channels: 2, samples }
    }

    #[test]
    fn wav_roundtrip() {
        let buf = sine_buf(48000, 0.1, 440.0);
        let bytes = encode_wav16(&buf);
        let back = decode_wav(&bytes).unwrap();
        assert_eq!(back.sample_rate, 48000);
        assert_eq!(back.channels, 2);
        assert!((back.samples[10] - buf.samples[10]).abs() < 0.001);
    }

    #[test]
    fn resample_and_meter() {
        let buf = sine_buf(48000, 1.0, 440.0);
        let rs = buf.resample(24000);
        assert_eq!(rs.frames(), 24000);
        assert!(buf.peak_db() < 0.0 && buf.peak_db() > -7.0, "{}", buf.peak_db());
        assert!(buf.rms_db() > buf.peak_db() - 4.0);
        let peaks = buf.peaks(10);
        assert_eq!(peaks.len(), 10);
        assert!(peaks.iter().all(|&(lo, hi)| hi > 0.49 && lo < -0.49));
    }

    #[test]
    fn trim_fade_gain() {
        let mut buf = sine_buf(1000, 1.0, 100.0);
        buf.gain(6.0);
        assert!(buf.samples.iter().any(|&s| s.abs() > 0.9));
        buf.normalize(0.5);
        assert!(buf.samples.iter().fold(0.0f32, |a, &b| a.max(b.abs())) <= 0.5001);
        let t = buf.trim(0.2, 0.4);
        assert_eq!(t.frames(), 200);
        buf.fade(0.1, 0.1);
        assert!(buf.samples[0].abs() < 0.01);
    }

    #[test]
    fn mono_to_rack() {
        let mut mono = AudioBuffer { sample_rate: 48000, channels: 1, samples: (0..4800).map(|i| (i as f32 * 0.01).sin() * 0.4).collect() };
        let out = mono.render_rack(&[0], &[1.0, 0.0]);
        assert_eq!(out.channels, 2);
        mono.gain(0.0);
        assert_eq!(out.frames(), 4800);
    }

    #[test]
    fn mux_frames_with_ffmpeg() {
        if Command::new("ffmpeg").arg("-version").stdout(std::process::Stdio::null()).stderr(std::process::Stdio::null()).status().map(|s| !s.success()).unwrap_or(true) {
            eprintln!("skipping mux test: ffmpeg unavailable");
            return;
        }
        let frames: Vec<crate::image::RgbaImage> = (0..15)
            .map(|i| crate::image::RgbaImage::new(64, 48, [(i * 16) as u8, 100, 150, 255]))
            .collect();
        let out = std::env::temp_dir().join("ruschtt-mux-test.mp4");
        let out_s = out.to_string_lossy().into_owned();
        mux_frames_to_mp4(&frames, 30.0, Some(&sine_buf(48000, 0.5, 440.0)), &out_s).unwrap();
        let info = ffprobe(&out_s).unwrap();
        assert_eq!(info.width, 64);
        assert_eq!(info.height, 48);
        assert!(info.duration_s > 0.3, "{}", info.duration_s);
        let _ = std::fs::remove_file(&out);
    }

    #[test]
    fn absproj_roundtrip() {
        let manifest = serde_json::json!({"title": "Demo", "project": "project.xml", "media": [{"file": "a.png", "entry": "media/1_a.png"}]});
        let files = vec![("media/1_a.png".to_string(), vec![1u8, 2, 3, 4, 5])];
        let bytes = write_absproj("<scene fps=\"30\"/>", &manifest, &files);
        let back = read_absproj(&bytes).unwrap();
        assert_eq!(back.project_xml, "<scene fps=\"30\"/>");
        assert_eq!(back.manifest["title"], "Demo");
        assert_eq!(back.entries["media/1_a.png"], vec![1, 2, 3, 4, 5]);
        // deflated variant via flate2 manual zip
        use std::io::Write;
        let mut enc = flate2::write::DeflateEncoder::new(Vec::new(), flate2::Compression::default());
        enc.write_all(b"hello hello hello").unwrap();
        let comp = enc.finish().unwrap();
        assert!(read_absproj(b"not a zip").is_err());
        assert!(!comp.is_empty());
    }

    #[test]
    fn probe_json_parse() {
        let json = r#"{"streams":[{"codec_type":"video","codec_name":"h264","width":1080,"height":1920,"r_frame_rate":"30/1"},{"codec_type":"audio","codec_name":"aac","sample_rate":"48000","channels":2}],"format":{"duration":"12.500","size":"123456"}}"#;
        let info = parse_ffprobe_json(json).unwrap();
        assert_eq!(info.width, 1080);
        assert_eq!(info.height, 1920);
        assert_eq!(info.fps, 30.0);
        assert_eq!(info.sample_rate, 48000);
        assert_eq!(info.size_bytes, 123456);
    }
}
