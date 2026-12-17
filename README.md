<div align="center">

<br/>
<br/>

<img src="docs/ruschtt-icon.png" alt="Ruschtt app icon" width="190" />

# Ruschtt

### Cut. Animate. Render.

**A focused Android video editor with a native GPU engine, a real timeline, and no paywalls.**

<br/>

[![Latest release](https://img.shields.io/github/v/release/fleurdeur/Ruschtt?style=for-the-badge&labelColor=0d1117)](https://github.com/fleurdeur/Ruschtt/releases)
[![License](https://img.shields.io/github/license/fleurdeur/Ruschtt?style=for-the-badge&labelColor=0d1117)](https://github.com/fleurdeur/Ruschtt/blob/main/LICENSE)
[![Downloads](https://img.shields.io/github/downloads/fleurdeur/Ruschtt/total?style=for-the-badge&labelColor=0d1117)](https://github.com/fleurdeur/Ruschtt/releases)
[![Android](https://img.shields.io/badge/Android-13%2B-7ED9A0?style=for-the-badge&labelColor=0d1117)](https://github.com/fleurdeur/Ruschtt/releases)

<br/>

[**Download**](#download) · [**Features**](#features) · [**Screenshots**](#screenshots) · [**AI**](#ai) · [**Performance**](#performance) · [**Presets**](#presets) · [**Community**](#community) · [**Plugins**](#plugins) · [**Extensions**](#extensions) · [**Build**](#build) · [**Credits**](#credits)

<br/>

<img src="docs/ruschtt-banner.png" alt="Ruschtt banner" width="100%" />

</div>

> [!IMPORTANT]
> Ruschtt is an independent editor. It is not affiliated with Adobe, Alight Motion, After Effects, YouTube, SoundCloud, Deezer, Bandcamp, Mixkit, or their parent companies. Only use media you have the right to edit.

---

<div align="center">

<h1><a id="features"></a>Features</h1>

<table>
  <tr>
    <td width="50%" valign="top">

#### Timeline and animation
- **Layered timeline** with groups, masks, trims, splits, snapping, and multi-select.
- **Keyframes and easing** for every transform, effect and audio property.
- **Transform recording** — press record and move the layer while playback writes keys.
- **Puppet mesh** — Pin, Mesh and Sway sections for real mesh bending.
- **Auto Sway** — one tap adds procedural sway to puppet pins without keyframes.
- **Speed, time remap, reverse, Twixtor-style frame interpolation, dead-frame removal, captions and motion tracking.**
- **Multi-point motion tracking** - Position (1 point), Position, Rotation & Scale (2 points) or **Auto**: up to 24 corners seeded inside a resizable box on the frame, followed together, with the motion fitted from every agreeing point. Camera tracking is gated on point agreement, so shaky frames are skipped instead of written.
- **Reverse export** that preserves the source frame size or scales the whole picture uniformly when the encoder cannot.
- **3D camera and perspective layers** with editable camera, depth and perspective controls.
- **Templates and presets** that open straight into an editable project.
- **Emoji styles** — System, Android, or Custom: install your own emoji font file and text layers use it everywhere (a bundled complete set is the fallback).
- **Landscape editor on phones** — rotation is free while editing, and the editor top bar has a landscape toggle that forces the Resolve-style widescreen layout (media pool, viewer, timeline/deck, scopes and mixer) even in portrait.

#### Effects and shaders
- **GPU effect browser** for colour, blur, distort, light, retro, text, 3D and beat effects.
- **Beat detection** with Bass/Vocal/Full bands, sensitivity, BPM range and exact beat keyframes.
- **Real Depth Anything V2** depth maps for video layers with on-device ONNX inference.
- **Effect JSON import** and an AEX metadata/porting path.
- **XML shader pack import** — Alight-style and GLSL ES 3.00 effect packs (selector/point dialects, `texture()`/`fragColor` shaders) convert to Ruschtt shaders automatically, de-duplicated by effect id so re-importing a pack updates in place.
- **Global shader effects** shared by preview, timeline and export.
- **600+ native and ported effect shaders**, including lens blur, zoom blur, motion blur, particles, 3D shapes, text effects, RGB split, glow and hundreds of Alight-compatible effects.
- **202 Gold effects** ported with their original XML controls and fragment shaders, including GM Beauty, GM Color Link, GM Circle Mosaic and the GM 3D packs.
- **Eye Blink** and **Hair Flow** character effects with movable eye or hair guides, blink and sway animation, strand, curl and lid controls.
- **Effect quality scales in preview** while export and stills always render at full quality.
- **Native plug-in effects** — AEX, CEP, JSXBIN and .ffx packages expose editable properties and a real effect in the normal Effects library.
- **Plugin controls** — every imported plug-in has its own property panel with sliders, switches, choices and colours.
- **Color deck** — the editor deck switcher (Layers / Color / Audio) with a filmstrip of every layer and a serial node strip. Tools stay pinned on a left rail at full size, and in landscape the whole deck can dock full-height into the right panel (timeline stays visible) or sit in the bottom strip — the layout choice is remembered: Wheels (Lift/Gamma/Gain/Offset), Levels, Channel Mixer, HDR exposure, Curves (luma/R/G/B and hue curves on a monotone-cubic through 5 points), 7-zone HDR Wheels, HSL Qualifier with a tap-to-pick eyedropper, Color Warper with a protected pin hue, Master Wheels, Creative Looks, Color Manage (Rec.709 / Display P3 / Rec.2020), Camera Log Decode (S-Log3, LogC3, RED Log3G10, V-Log, D-Log, Apple Log), Film Look (grain, halation, bleach bypass, vignette), Motion FX (noise reduction + directional blur), a `.cube` LUT browser with true trilinear preview, and CIE xy / parade scopes with HDR nit analysis. All of it runs in Ruschtt's own engine at preview and export — the algorithms are the published ones behind grading tools, implemented natively.
- **Node graph** — a canvas of the color chain inside the Color deck: tap a node to edit it, move it or delete it, and add parallel branches, a layer-mixer blend, an outside composite and red/green/blue channel splitters. Branches evaluate in the same engine, so what you see is what exports.

    </td>
    <td width="50%" valign="top">

#### Audio
- **Audio layers** with volume, pitch, fades, speed mapping and a live meter.
- **Full audio effect rack** — EQ, filters, reverb, echo, compressor, gate, voice and pitch.
- **Audio effect preset JSON import.**
- **Fairlight deck** — the Audio deck lists every track with gain and mute, plus per-track FX chips (EQ, high-pass, compressor, gate, reverb, echo) and one-tap Dialogue Leveler and Vocal Chain presets.
- **Buses / VCA** — Main, Dialogue, Music and M&E bus gains, applied to routed tracks in one tap.
- **MIDI / MCU** — connect a USB MIDI controller: CC 1/7/11 drive the selected track's fader and note C4 toggles playback.
- **Audio extraction up to 320 kbps.**
- **Audio library** with Mixkit, custom pages, Deezer, Bandcamp and SoundCloud fallbacks.
- **yt-dlp add-on** with a one-time dependency install and direct insertion into the timeline.
- **High-quality preview playback** through Media3 ExoPlayer and OkHttp.

#### Export and compatibility
- **Video, audio, GIF and project export** with encoder and frame-size fallbacks.
- **Reversed clips keep their exact source size** when any H.264 encoder supports it; otherwise the full frame is scaled instead of cropped.
- **Universal APK** for ARMv7, ARM64 and x86_64.
- **Vulkan, Ganesh and OpenGL fallback** instead of device blacklists.
- **Opt-in FFamp media reader** on arm64 for extra containers and codecs, with automatic fallback to the platform reader.
- **AMOLED green and green Daylight themes**, high-contrast text, and theme-aware preview.
- **Screen recorder** in Settings → Advanced — resolution, frame rate and bitrate controls, optional microphone, a touch-through 5-second countdown (the editor stays clickable; Back cancels), and system bars hidden while recording so neither the status bar nor navigation buttons enter the video.
- **TikTok upload** tool (Home → Tools) — a full optimizer (direct container patching of your original file when in spec, lossless remux, or re-encode to spec only when needed) with measured progress and ETA, a 9:16 TikTok-format preview with caption and privacy controls, and three post modes through Zernio with your own API key: Direct, Private (Only me), and Inbox draft. Accounts connected for public-only API posting automatically use the draft route for private posts.
- **TikTok tool** (Home → Tools) — search TikTok's own results into a 9:16 preview grid with video thumbnails and a progress bar with live ETA, then import XML or audio from any result. Preview falls back to the downloaded file if streaming stalls, and TikTok verification walls are detected and handled in-app instead of spinning forever. Descriptions and comments are scanned for project links: Drive links get a Drive button and Alight links an Alight button, de-duplicated.
- **Check a video** (inside TikTok upload) — paste any TikTok link to see the resolution, frame rate and bitrate TikTok actually serves versus your file, with a live console log. If TikTok demands verification, the in-app browser overlay lets you solve it and the details load automatically.
- **No feature paywalls.** All included presets and effects are free to use.
- **Updates on open** - check the latest GitHub release on launch, from the Home sidebar, and choose whether to skip a version.
- **Automatic memory purge** - when free RAM drops below a configurable limit (1 GB by default), thumbnails, preview frames and model copies are dropped instead of the app being killed. Calibration has the switch, the limit and a "Purge caches now" button.
- **Long jobs hold a CPU wake lock** - tool runs, installed tools and motion tracking keep the CPU awake, so the screen turning off cannot stop a conversion halfway.

    </td>
  </tr>
</table>

</div>

---

<div align="center">

<h1><a id="screenshots"></a>Screenshots</h1>

<table>
  <tr>
    <td align="center"><img src="docs/screenshots/home.png" width="260" alt="Ruschtt home screen with projects" /><br /><b>Home</b></td>
    <td align="center"><img src="docs/screenshots/community.png" width="260" alt="Ruschtt community feed" /><br /><b>Community</b></td>
  </tr>
  <tr>
    <td align="center"><img src="docs/screenshots/settings.png" width="260" alt="Ruschtt settings" /><br /><b>Settings</b></td>
    <td align="center"><img src="docs/screenshots/home-wide.png" width="520" alt="Ruschtt home on large screens" /><br /><b>Large screens</b></td>
  </tr>
  <tr>
    <td align="center"><img src="docs/screenshots/color-deck.png" width="260" alt="Ruschtt Color deck with wheels and the serial node strip" /><br /><b>Color deck</b></td>
    <td align="center"><img src="docs/screenshots/audio-deck.png" width="260" alt="Ruschtt Audio deck with track gains and Fairlight FX" /><br /><b>Audio deck</b></td>
  </tr>
  <tr>
    <td align="center"><img src="docs/screenshots/tiktok-tool.png" width="260" alt="Ruschtt TikTok tool search" /><br /><b>TikTok tool</b></td>
  </tr>
</table>

Screens rendered off-device from the real app UI — no device or emulator involved.

</div>

---

<div align="center">

<h1><a id="ai"></a>AI</h1>

</div>

Ruschtt runs its editing AI on the phone. A project, its media and its keyframes never need to leave the device.

<table>
  <tr>
    <td width="50%" valign="top">

#### On-device editing agent

- **Gemini agent** with a tool surface shared by the in-app chat and external MCP clients.
- **29 editing tools** for projects, layers, keyframes, effects, media and export.
- **MCP server** with HTTPS, bearer tokens, OAuth protected-resource discovery, dynamic client registration, PKCE and refresh tokens.
- **Approval page** for client authorization and clear 401 recovery hints.
- **Cloud backup excluded** — the Gemini key is AES-GCM encrypted in the Android Keystore and is never written to projects, logs or MCP responses.

    </td>
    <td width="50%" valign="top">

#### Media and computer vision

- **Direct media import** from a content picker, a file URI or an HTTPS file link. HTML sharing pages are rejected with a clear message.
- **Audio-only import** from a video with `kind=audio`.
- **Real Depth Anything V2** depth maps with on-device ONNX inference.
- **Background removal**, noise reduction, face-aware sharpening, reverse and frame interpolation.
- **GM Anime X4** and **GM Soul X4** neural upscales using the bundled GM models.
- **Dead-frame removal** that keeps timing and sound while skipping repeated frames.
- **Home → Tools → AI video** puts Twixtor, Dead frame remover, GM Anime and GM Soul on their own cards with a full picker, options, progress, cancel, preview, save and share screen.
- **Cloud upscale (optional)** — GM Anime and GM Soul can run on your own GPU server instead of the phone (Local/Cloud choice with server URL and token). A ready-to-deploy server with tiled neural inference lives in [`server/upscale`](server/upscale); on-device upscale stays the default.
- **Split into Parts** — one tap turns a photo layer into grouped Hair, Face, Neck, Hands, Accessories, Topwear and Body layers (original kept underneath), using the cutout matte plus real/anime face guides. Hair Flow and Eye Blink also auto-aim at the detected face.
- **Realtime collab** — host a room over pinned-TLS LAN WebSocket or a free relay ([`server/collab-relay`](server/collab-relay)); media, effects, keyframes and easing sync as layer patches, files transfer by content hash, the host enforces Editor/Viewer roles, and every message is HMAC-signed with replay protection. Every host session mints a fresh unique room link — links are never reused, and relay room codes are replaced with a new unique code each time.

    </td>
  </tr>
</table>

The agent is optional. Ruschtt works fully offline with no account; the agent only calls the Gemini API when you add a key and send a message.

---

<div align="center">

<h1><a id="performance"></a>Performance</h1>

</div>

- **Vulkan / Graphite by default** with automatic Ganesh and OpenGL fallback instead of device blacklists.
- **Adaptive preview** builds a genuinely smaller offscreen surface and upscales once, instead of drawing the full scene and shrinking it.
- **One preview divisor per playback run** so the picture never changes resolution or jumps mid-play.
- **Paused preview and stills stay at full resolution.**
- **Motion blur, lens blur and zoom blur reduce sample counts only during playback**; export and stills keep the full sample count.
- **Blur, warp and displace effects follow preview quality** — Spin Blur, Spin Streaks, Directional/Mask/Vortex/Chromatic/Warp/Beat blurs, Wave Warp and Turbulent Displace scale their taps (and noise octaves) with the preview divisor and use rotation recurrences instead of per-tap trig, while exports render every sample exactly as before.
- **Frame pacing** drops display frames only when measured draw time cannot keep up.
- **Smoothed render timing** and nested-group cost accounting drive preview quality without guessing from layer count.
- **Group layers follow what the screen shows** - a fixed-size group's offscreen renders at the actual canvas scale instead of full inner resolution, and a group completely outside the viewport is skipped before any surface is allocated. Exports are unchanged.
- **Calibration** reports memory, storage, CPU/ABI, GPU, display, engine and the detected chip family (Snapdragon, Dimensity, Helio, Kirin, Exynos, Tensor, Unisoc), then tunes Samples, Preview Quality, motion blur and the memory purge from that report.
- **Fast project open** through a cheap migration check, so native projects skip effect migration entirely.
- **Picture disk cache** for thumbnails and still frames.
- **Effect packs load once, then stay cached** for the rest of the session.

---

<div align="center">

<h1><a id="download"></a>Download</h1>

<a href="https://github.com/fleurdeur/Ruschtt/releases" target="_blank" rel="noopener noreferrer"><img src="https://cdn.jsdelivr.net/gh/JMcrafter26/badges@main/src/assets/supported/android/cozy.svg" alt="Download for Android" height="55"/></a>

Grab the latest signed APK from **[Releases](https://github.com/fleurdeur/Ruschtt/releases)**.

| Package | Best for | Size |
| :--- | :--- | ---: |
| **Ruschtt Universal** | Any supported phone, one APK | ~171 MB |
| **Ruschtt ARM64** | Modern 64-bit phones | ~151 MB |
| **Ruschtt ARMv7** | Older 32-bit phones | ~146 MB |

**Requirements:** Android 13 or newer, a 64-bit or 32-bit ARM device / x86_64 emulator, and Vulkan 1.1 or OpenGL ES 3.0.

</div>

---

<div align="center">

<h1><a id="presets"></a>Presets</h1>

A free preset library lives in **Home → Community → Presets**. Pick a recipe, open it as a project, then edit every layer, keyframe and shader normally. The same shelf lists the AbsentMotion community catalogue and this app's own archive: plain XML presets apply straight to the timeline, and `.absproj` bundles open as editable projects.

- **Colour** — Warm Clean, Cold Cinema, Film Fade, Amber Night
- **Shake** — Micro Shake, Beat Shake, Camera Glitch, Handheld
- **Light** — Soft Glow, Neon Edge
- **Retro** — VHS 1987, Pixel Fade
- **Motion** — Dream Blur, Speed Smear

The presets are built from Ruschtt's own free effect shaders. They are not copied paid presets, and nothing is locked behind an account or a purchase.

</div>

---

<div align="center">

<h1><a id="community"></a>Community</h1>

Ruschtt has a built-in community in **Home → Community**: share what you make, follow creators, and pick up projects and presets from people who use the app.

<table>
  <tr>
    <td width="50%" valign="top">

#### Social feed
- **Posts** — photos, videos, project files and presets with a description and tags.
- **Likes and comments** — heart any post, comment or reply; the original post stays pinned at the top of its comments.
- **Profiles** — username, display name, bio, avatar and a verification badge, with follower and following lists.
- **Follow people**, search creators, and switch between the For You, Following and Official tabs.
- **Review before publish** — new posts are checked by moderators before they appear publicly, and authors get a notification when theirs goes live.
- **Badges and pins** — staff carry a checkmark, admins can award Donator, Content Creator and Partner icon badges (or a custom transparent PNG), and staff can pin posts to the top of the feed.
- **Report and block** tools, plus an activity feed for replies and mentions.

    </td>
    <td width="50%" valign="top">

#### Accounts and presets
- **Free accounts** with email and password or Continue with Google — everything runs on free Cloudflare services.
- **Announcements** from the Ruschtt team appear at the top of Community.
- **Presets tab** - approved community presets and XML live in **Community → Presets**, together with the AbsentMotion community catalogue; one tap opens them as editable projects, `.absproj` bundles included.

    </td>
  </tr>
</table>

Community files also live on the **[Ruschtt Community page](https://fleurdeur.github.io/Ruschtt/community/)**. Chat and support happen on **[Telegram](https://t.me/schnitts)**.

</div>

---

<div align="center">

<h1><a id="plugins"></a>Plugins</h1>

Ruschtt has a sandboxed plugin host for Adobe-style panels and effect packages.

- **ZXP** — CEP extension bundles with a floating, resizable HTML panel.
- **JSX / JSXBIN** — ExtendScript panels hosted in the sandbox.
- **AEX** — PE/PiPL metadata is read and the effect is ported to a compatible global shader with editable properties.
- **Floating windows** — minimize, restore, move, resize, reset and persist position.
- **Target layer picker** — apply a plugin effect to any layer on the timeline.
- **Undo-friendly** — plugin effects use the app's normal effect history.

Native Windows Adobe binaries cannot execute on Android. Where a binary cannot run, Ruschtt ports its effect contract and exposes the compatible shader properties rather than pretending to execute the DLL.

</div>

---

<div align="center">

<h1><a id="extensions"></a>Extensions</h1>

Ruschtt extensions are portable **`.sc`** bundles that customize the app without executing code. Install them from **Home → Tools → Extensions**, choose a category, change the properties the author declared, then restart Ruschtt once to apply them.

| Category | What it can change |
| :--- | :--- |
| **Behavior** | Safe timeline behavior, including Auto Scroll and playback follow. |
| **Theme** | Palette colours through a small, sandboxed `theme.css` file. |
| **Icons** | A specific set of Home and Tools vector icons. |
| **Effects** | New effect definitions and their editable, keyframeable properties. |
| **Automation** | Safe playback automation such as looping at the scene end. |
| **Layout** | Supported layout choices, including the Tools column count. |

### Auto Scroll

The first extension is bundled and enabled by default. While the timeline plays, it eases the vertical scroll to the layer under the playhead. **Scroll through layers** starts at the bottom row and gradually rises to the top, so a full-length layer at the top no longer hides the rows below it. It never changes the playhead, the clock or playback speed. Its properties control the follow mode, start row, top-layer skipping, hidden rows, snap-to-centre, speed and smoothing time. Bundled Auto Scroll is upgraded in place to 1.1.0 while keeping matching property values.

### Make an extension

A `.sc` file is a ZIP with `manifest.json` at its **root** (no parent folder). The manifest declares a schema, a stable id, a category, the capabilities the app may read, and the properties the extension exposes.

```json
{
  "schema": 1,
  "id": "my-extension",
  "name": "My Extension",
  "version": "1.0.0",
  "author": "your-name",
  "description": "What this bundle changes.",
  "category": "theme",
  "capabilities": ["theme.css"],
  "properties": [
    {"id": "enabled", "label": "Enabled", "type": "toggle", "default": true}
  ]
}
```

Package it from inside the folder:

```bash
zip -r ../my-extension.sc manifest.json README.md theme.css
```

### How extension data maps into Ruschtt

| Extension data | Target |
| :--- | :--- |
| `manifest.category` | The Extensions screen filter and required file set. |
| `capabilities[]` | The closed allowlist of readers: `timeline.follow`, `theme.css`, `icons.home`, `effects.custom`, `layout.tools`, `automation.safe`. |
| `properties[]` | Native controls in the extension card; values are stored by extension id and property id. |
| `theme.css` | Receives only `--palette-name: #hex`; maps to the 61 `Palette` fields used by `Am.*`. |
| `icons/icons.json` | Maps `home.projects`, `home.plugins`, `home.templates`, `home.tools` and `tools.extensions` to vector path data. |
| `effects/*.json` | Parsed as normal `EffectDefinition` objects and listed under **Imported** as `ext.<extension-id>.<effect-id>`. |
| `layout/*.json` | Reads `toolsColumns` (1–3) for the Tools grid. |
| `automation.safe` + `loopPlayback` | Uses the existing playback loop branch at the scene end. |
| `timeline.follow` + Auto Scroll properties | Drives only the timeline's vertical scroll; it never edits the frame, clock or scene. |

### Safe reader and limits

The extension reader only accepts `manifest.json`, `README.md`, `LICENSE`, `LICENSE.txt`, `theme.css`, `icons/icons.json`, `effects/*.json` and `layout/*.json`. It rejects path traversal, duplicates, executables, native libraries, images, HTML, scripts and oversized archives. Themes can only set palette colours, icons only receive vector path data, and effects are shader JSON. Extensions cannot read Ruschtt's internal files, execute code or bypass app permissions.

Hard caps: 64 entries, 2 MiB per file, 8 MiB total, 64 KiB manifest/theme/icons, 24 properties, 32 icons, 24 effects and 4 layout files. Bundles are not signed; install from authors you trust.

The complete reference — every manifest field, property type, category mapping, the full 61-colour palette, effect JSON and shader contract, packaging commands, testing checklist, error table and versioning rules — is at **[fleurdeur.github.io/Ruschtt/extensions.html](https://fleurdeur.github.io/Ruschtt/extensions.html)**. The working **`auto-scroll.sc`** bundle is linked there and its source is in [`extensions/auto-scroll`](extensions/auto-scroll).

</div>

---

<div align="center">

<h1><a id="build"></a>Build</h1>

```bash
# ARM64 release
./gradlew :app:assembleFossRelease -PamAbi=arm64-v8a

# Universal release
./gradlew :app:assembleFossRelease -PamAbi=universal
```

**Toolchain**

- Android SDK 37 / build-tools 37
- NDK `30.0.16248370`
- JDK 21+
- CMake 3.31.6 and Ninja
- Skia and native third-party sources for a full native build
- TensorFlow Lite for the bundled GM Anime and GM Soul upscale models
- ONNX Runtime for Depth Anything V2

</div>

---

<div align="center">

<h1>Project layout</h1>

</div>

```text
android/            Android app, Gradle module and platform layers
shared/kotlin/      Compose UI, editor model, engine bridge
shared/cpp/         Native drawing, media and export engine
shared/res/         Translations and Android resources
shared/assets/      Effects, Gold effect packs, GM models, shapes, preset metadata, fonts
tools/              Build, verification and quality checks
server/upscale/     Optional self-hosted GPU upscale server for cloud AI upscale
server/collab-relay/ Optional free Cloudflare Worker relay for internet collab rooms
experimental/       Opt-in experiments kept out of the main build
testdata/           Test scenes and media samples
docs/               Repository artwork and the public site
```

The repository intentionally excludes generated native libraries, downloaded AI models, keystores, local SDK paths and APKs. Native binaries and signed APKs are attached to releases, and the Depth Anything V2 model downloads on demand inside the app.

---

<div align="center">

<h1><a id="credits"></a>Credits</h1>

**Ruschtt** is built on the open-source AbsentMotion engine and UI, then extended with a new identity, theme, presets, audio library, plugin host, AEX importer, the Gold effect pack, real Depth Anything V2 inference, GM neural upscales, reverse export, Twixtor-style interpolation, dead-frame removal, transform recording and puppet workflow.

Special thanks to the upstream projects and libraries that make this possible:

- **Skia** — GPU drawing and text
- **ncnn / RIFE** — AI inference and frame interpolation
- **whisper.cpp** — on-device captions
- **RNNoise** — noise reduction
- **LAME** — MP3 encoding
- **ONNX Runtime** — Depth Anything V2
- **TensorFlow Lite** — GM Anime and GM Soul upscale models
- **Media3 / ExoPlayer** — preview playback
- **OkHttp** — streaming audio transport
- **Kotlin, Jetpack Compose and AndroidX**

Third-party licences are listed in [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).

</div>

---

<div align="center">

<h1>Free and open</h1>

Ruschtt has **no paywall, no account requirement, and no locked presets**. If you edit with it, keep the credits and share what you make.

</div>

---

<div align="center">

<h1>License</h1>

This project is licensed under the **GNU General Public License v3.0 (GPLv3)**. See the [LICENSE](LICENSE) file for details.

</div>
