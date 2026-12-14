<div align="center">

<br/>
<br/>

# Ruschtt

### Cut. Animate. Render.

**A focused Android video editor — rewritten completely in Rust. No Kotlin, no C++, no Gradle, no JNI.**

<br/>

[![Latest release](https://img.shields.io/github/v/release/fleurdeur/Ruschtt?style=for-the-badge&labelColor=0d1117)](https://github.com/fleurdeur/Ruschtt/releases)
[![License](https://img.shields.io/github/license/fleurdeur/Ruschtt?style=for-the-badge&labelColor=0d1117)](https://github.com/fleurdeur/Ruschtt/blob/main/LICENSE)

<br/>

[**Download**](#download) · [**Features**](#features) · [**Build**](#build) · [**Roadmap**](#roadmap) · [**Disclaimer**](#disclaimer)

<br/>

</div>

> [!IMPORTANT]
> Ruschtt is an independent editor. It is not affiliated with Adobe, Alight Motion, After Effects, YouTube, SoundCloud, Deezer, Bandcamp, Mixkit, or their parent companies. Only use media you have the right to edit. This repository is the completely-Rust rewrite; the earlier Kotlin/C++ hybrid build is preserved on the `hybrid-kotlin` branch and the `v1.0.0` tag.

---

<div align="center">

<h1><a id="features"></a>Features</h1>

<table>
  <tr>
    <td width="50%" valign="top">

#### In this Rust build
- **Native Rust Android app** — `android-activity` NativeActivity + `softbuffer` CPU rendering + `fontdue` text. The APK contains zero Java/Kotlin code (no `classes.dex`).
- **Editor shell** — top bar, preview rendered by the pure-Rust software renderer (`render.rs`), transport controls with timecode from the ported `textanim` module, timeline with selectable clips, drag-to-scrub playhead, tap-to-select layers in the preview, and an inspector line for the selected layer.
- **Touch controls** — tap Play/Pause, cycle speed (via the ported speed-curve math), tap clips or preview layers to select, drag the timeline to scrub, Export button (render + ffmpeg mux when an ffmpeg binary is present).
- **The whole ported engine core, in Rust** — scene/model/timing/XML, easing + simplex noise, audio DSP rack (17 effects), text animation + layout, background-cutout matte math, particles, shape/drawing/text/style evaluation, warp mesh math, BSP depth ordering, image/YUV conversion and frame interpolation, a CPU SkSL interpreter that executes the effect catalogue's shaders, native effects (blur/glow/outline/puppet/repeats/scatter…), embedScene retiming, projected 3D layers, skinned models, and the QuickJS + WASM tool host (feature `js`). See `MAP.md` for the unit-by-unit port map.
- **Rust servers** — community API, collab relay, TikTok profile service, and upscale service all have Rust ports under `server/`.

    </td>
    <td width="50%" valign="top">

#### Porting roadmap (next waves)
- GPU renderer (`wgpu`/WGSL) behind the same `render_scene` API — the CPU renderer is complete but CPU-bound
- Remaining native effects (puppet mesh path done; videofeedback approximation, scatterfield done)
- ML backends (ncnn/ONNX/whisper) behind the `ml.rs` inference traits
- QuickJS linked into the release APK (`--features js` + NDK bindgen env, see `MAP.md`)
- Project file compatibility with the hybrid app's `.absproj` format

    </td>
  </tr>
</table>

</div>

---

<div align="center">

<h1><a id="download"></a>Download</h1>

Grab the latest APK from the [Releases](https://github.com/fleurdeur/Ruschtt/releases) page. Sideloading requires enabling "Install unknown apps" for whichever app you download it with.

**Requirements:** Android 8.0+ (API 26), ARM64 or x86_64.

</div>

---

<div align="center">

<h1><a id="build"></a>Build</h1>

</div>

No Gradle, no JDK, no Kotlin — just Rust, cargo-ndk, and the Android SDK build-tools.

```bash
# prerequisites: rustup targets aarch64-linux-android (+ armeabi-v7a / x86_64),
# cargo-ndk (cargo install cargo-ndk), Android SDK build-tools + platform
python tools/build_apk.py --abi arm64-v8a        # or: --abi universal
```

Outputs a signed APK in `dist/` (signing via a local `signing.properties` + keystore, both gitignored — see `tools/build_apk.py`). Host tests for the core:

```bash
cargo test --manifest-path ruschtt-core/Cargo.toml
```

**Layout**

```text
ruschtt-app/    The pure-Rust Android app (NativeActivity, UI, rendering)
ruschtt-core/   Ported engine units: easing, audio_dsp, textanim, cutout,
                particles, speed_curve, frames, ffamp_clock (+ parity harnesses in examples/)
tools/          APK packaging (aapt2 + zipalign + apksigner, no Gradle)
```

---

<div align="center">

<h1><a id="roadmap"></a>Roadmap</h1>

This rewrite replaces the hybrid Kotlin/C++ app (preserved on the `hybrid-kotlin` branch) wave by wave: app shell and engine core first (this release), then the scene/timeline model, GPU preview with ported shaders, media I/O, and ML features — everything in Rust.

</div>

---

<div align="center">

<h1><a id="disclaimer"></a>Disclaimer & Legal Notice</h1>

Ruschtt is an independent, community-driven video editor. It is **not** associated with Adobe, Alight Motion, After Effects, YouTube, SoundCloud, Deezer, Bandcamp, Mixkit, or any of their parent companies.

* **Only your own media:** Only edit media you have the right to edit.
* **Copyleft:** Ruschtt is free software under the GPLv3. Any distribution must come with the Corresponding Source under the same license.

</div>

---

<div align="center">

<h1><a id="license"></a>License</h1>

This project is licensed under the **GNU General Public License v3.0 (GPLv3)**. See the [LICENSE](LICENSE) file for details.

</div>
