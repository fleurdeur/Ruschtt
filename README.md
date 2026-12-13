<div align="center">

<br/>
<br/>

<img src="docs/ruschtt-icon.png" alt="Ruschtt app icon" width="190" />

# Ruschtt

### Cut. Animate. Render.

**A focused Android video editor with a native GPU engine, a real timeline, and no paywalls — rebuilt from Schnitt/Elysium with a Rust core.**

<br/>

[![Latest release](https://img.shields.io/github/v/release/fleurdeur/Ruschtt?style=for-the-badge&labelColor=0d1117)](https://github.com/fleurdeur/Ruschtt/releases)
[![License](https://img.shields.io/github/license/fleurdeur/Ruschtt?style=for-the-badge&labelColor=0d1117)](https://github.com/fleurdeur/Ruschtt/blob/main/LICENSE)
[![Downloads](https://img.shields.io/github/downloads/fleurdeur/Ruschtt/total?style=for-the-badge&labelColor=0d1117)](https://github.com/fleurdeur/Ruschtt/releases)

<br/>

[**Download**](#download) · [**Features**](#features) · [**Build**](#build) · [**Contributing**](#contributing) · [**Disclaimer**](#disclaimer)

<br/>

</div>

> [!IMPORTANT]
> Ruschtt is an independent editor. It is not affiliated with Adobe, Alight Motion, After Effects, YouTube, SoundCloud, Deezer, Bandcamp, Mixkit, or their parent companies. Only use media you have the right to edit.

---

<div align="center">

<img src="docs/ruschtt-banner.png" alt="Ruschtt banner" width="100%" />

<h1><a id="features"></a>Features</h1>

<table>
  <tr>
    <td width="50%" valign="top">

#### Timeline and animation
- **Layered timeline** with groups, masks, trims, splits, snapping, and multi-select.
- **Keyframes and easing** for every transform, effect and audio property.
- **Transform recording** — press record and move the layer while playback writes keys.
- **Puppet mesh** — Pin, Mesh and Sway sections for real mesh bending, plus one-tap **Auto Sway**.
- **Speed tools** — speed curves, time remap, reverse, Twixtor-style frame interpolation, dead-frame removal, captions and motion tracking.
- **3D camera and perspective layers** with editable camera, depth and perspective controls.
- **Templates and presets** that open straight into an editable project.
- **Emoji styles** — System, Android, or Custom (install your own emoji font; a bundled complete set is the fallback).
- **Landscape editor on phones** — free rotation while editing, plus a toggle that forces the widescreen Resolve-style layout.

#### Effects and shaders
- **GPU effect browser** for colour, blur, distort, light, retro, text, 3D and beat effects.
- **600+ native and ported effect shaders**, including **202 Gold effects** with their original XML controls and fragment shaders.
- **Beat detection** with Bass/Vocal/Full bands, sensitivity, BPM range and exact beat keyframes.
- **Effect JSON import**, **XML shader pack import** (Alight-style and GLSL ES 3.00), and global shader effects shared by preview, timeline and export.
- **Eye Blink** and **Hair Flow** character effects with movable guides.
- **Color deck** — Lift/Gamma/Gain/Offset and HDR wheels, Levels, Channel Mixer, Curves, HSL Qualifier, Color Warper, Creative Looks, camera log decode, film look, a `.cube` LUT browser and CIE/parade scopes — plus a **node graph** for the color chain.
- **Native plug-in effects** — AEX, CEP, JSXBIN and `.ffx` packages expose editable properties and a real effect in the Effects library.
- **Effect quality scales in preview** while export and stills always render at full quality.

    </td>
    <td width="50%" valign="top">

#### Audio
- **Audio layers** with volume, pitch, fades, speed mapping and a live meter.
- **Full audio effect rack** — EQ, filters, reverb, echo, compressor, gate, voice and pitch — plus a **Fairlight deck**, bus/VCA gains and **MIDI/MCU** controller support.
- **Audio effect preset JSON import** and **audio extraction up to 320 kbps**.
- **Audio library** with Mixkit, custom pages, Deezer, Bandcamp and SoundCloud fallbacks.
- **yt-dlp add-on** — one-time dependency install, direct insertion into the timeline.
- **High-quality preview playback** through Media3 ExoPlayer and OkHttp.

#### AI, on-device
- **Gemini editing agent** with 29 editing tools, shared by the in-app chat and external MCP clients. The API key is AES-GCM encrypted in the Android Keystore.
- **MCP server** — HTTPS, bearer tokens, OAuth discovery, PKCE and refresh tokens.
- **Real Depth Anything V2** depth maps with on-device ONNX inference.
- **Background removal**, **GM Anime X4 / GM Soul X4** neural upscales (on-device or your own GPU server), noise reduction and frame interpolation.
- **Split into Parts** — one tap turns a photo layer into grouped Hair, Face, Neck, Hands, Accessories, Topwear and Body layers.
- **Realtime collab** over pinned-TLS LAN WebSocket or a free relay, with HMAC-signed, replay-protected messages and host Editor/Viewer roles.
- **Discord presence (optional)** via official OAuth sign-in. No bot secret required.

#### Export and more
- **Video, audio, GIF and project export** with encoder and frame-size fallbacks; reversed clips keep their exact source size when the encoder allows it.
- **Vulkan, Ganesh and OpenGL fallback** instead of device blacklists, plus an opt-in FFamp media reader on arm64.
- **AMOLED green and green Daylight themes**, high-contrast text, and theme-aware preview.
- **Screen recorder** in Settings → Advanced — resolution, frame rate, bitrate, optional microphone, system bars hidden while recording.
- **TikTok upload optimizer** and **TikTok search tool** (Home → Tools) with a 9:16 format preview.
- **Sandboxed extensions** (`.sc` bundles) and a **community feed** with accounts, presets, badges and moderation.
- **No feature paywalls.** All included presets and effects are free to use.

    </td>
  </tr>
</table>

</div>

---

<div align="center">

<h1><a id="download"></a>Download</h1>

<a href="https://github.com/fleurdeur/Ruschtt/releases" target="_blank" rel="noopener noreferrer"><img src="https://cdn.jsdelivr.net/gh/JMcrafter26/badges@main/src/assets/supported/android/cozy.svg" alt="Download for Android" height="55"/></a>

Grab the latest signed APK from the [Releases](https://github.com/fleurdeur/Ruschtt/releases) page. Sideloading requires enabling "Install unknown apps" for whichever app you download it with.

**Requirements:** Android 13 or newer (the `compat` flavor supports Android 8.0+), a 64-bit/32-bit ARM device or x86_64 emulator, and Vulkan 1.1 or OpenGL ES 3.0.

</div>

---

<div align="center">

<h1><a id="build"></a>Build</h1>

</div>

```bash
# ARM64 release
./gradlew :app:assembleFossRelease -PamAbi=arm64-v8a

# Universal release
./gradlew :app:assembleFossRelease -PamAbi=universal
```

**Toolchain**

- Android SDK 37 / build-tools 37, NDK `30.0.16248370`, JDK 21+
- CMake 3.31.6 and Ninja
- Rust (stable) with the Android targets and `cargo-ndk` on PATH for the Rust core in `rust/ruschtt-core` — verify it any time with `cargo test --manifest-path rust/ruschtt-core/Cargo.toml`
- Skia and native third-party sources for a full native build (the Skia tree under `third_party/skia` is not tracked in git; TensorFlow Lite and ONNX Runtime ship as Gradle dependencies)

**Project layout**

```text
android/            Android app, Gradle module and platform layers
shared/kotlin/      Compose UI, editor model, engine bridge
shared/cpp/         Native drawing, media and export engine
shared/res/         Translations and Android resources
shared/assets/      Effects, Gold effect packs, models, fonts, shapes
rust/ruschtt-core/  Rust core (easing engine, speed curves) — see rust/MAP.md
tools/              Build, verification and quality checks
server/upscale/     Optional self-hosted GPU upscale server
server/collab-relay/ Optional free Cloudflare Worker relay for collab rooms
testdata/           Test scenes and media samples
docs/               Repository artwork and the public site
```

---

<div align="center">

<h1><a id="contributing"></a>Contributing</h1>

We welcome contributions to Ruschtt! Please review our [Contributing Guide](CONTRIBUTING.md) before submitting a Pull Request.

[**Contributing Guide**](CONTRIBUTING.md)

### Credits

Ruschtt is built on the open-source AbsentMotion engine and UI, then extended with a new identity, theme, presets, audio library, plugin host, AEX importer, the Gold effect pack, real Depth Anything V2 inference, GM neural upscales, reverse export, Twixtor-style interpolation, dead-frame removal, transform recording and the puppet workflow.

Special thanks to the upstream projects and libraries that make this possible: **Skia** — GPU drawing and text · **ncnn / RIFE** — AI inference and frame interpolation · **whisper.cpp** — on-device captions · **RNNoise** — noise reduction · **LAME** — MP3 encoding · **ONNX Runtime** — Depth Anything V2 · **TensorFlow Lite** — GM Anime and GM Soul upscale models · **Media3 / ExoPlayer** — preview playback · **OkHttp** — streaming audio transport · **Kotlin, Jetpack Compose and AndroidX**, and the **Rust core** in `rust/`.

Third-party licences are listed in [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).

</div>

---

<div align="center">

<h1><a id="disclaimer"></a>Disclaimer & Legal Notice</h1>

Ruschtt is an independent, community-driven video editor. It is **not** associated with Adobe, Alight Motion, After Effects, YouTube, SoundCloud, Deezer, Bandcamp, Mixkit, or any of their parent companies.

* **Only your own media:** Only edit media you have the right to edit. Ruschtt does not host, upload, or store your projects or copyrighted media; they stay on your device unless you explicitly export or share them.
* **Fair Use & API Usage:** This software is created for personal and creative use. The user is entirely responsible for ensuring their usage aligns with their local copyright laws and the terms of any connected service.
* **Copyleft:** Ruschtt is free software under the GPLv3. The license does not let anyone forbid others from selling or redistributing copies, but any distribution must come with the Corresponding Source under the same license.

</div>

---

<div align="center">

<h1><a id="license"></a>License</h1>

This project is licensed under the **GNU General Public License v3.0 (GPLv3)**. See the [LICENSE](LICENSE) file for details.

</div>
