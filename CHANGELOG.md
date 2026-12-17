# Changelog

## [5.36.4] - 2026-12-17

### New

- Auto motion tracking: the tracker can now follow up to 24 points seeded from the strongest corners of the frame, and the group motion is fitted from every agreeing point instead of the first two. The Track tool has an Auto choice next to Position and Position, Rotation & Scale; a resizable box limits the tracked area, and the tracker itself handles up to 64 points.
- Calibration now shows the detected chip family and has memory controls: automatic cache purge (on by default) with a configurable free-memory limit (1 GB by default), plus a "Purge caches now" button. Its results are laid out as a stat grid with wrapping chips.

### Fixed

- Camera tracking no longer writes shaky poses: a frame only moves the camera when at least 80% of the tracked points agree with the group motion, the scale stays within 0.5x to 2x, and the fit is actually planar. Unstable frames are bridged by their neighbours.
- Puppet uses every pin at every preview quality, so the preview bends exactly like the export.
- Dead frame remover no longer freezes or kills the app when you tap Remove dead frames: the whole decode/encode pass runs off the main thread, and errors that are not exceptions (such as a missing native library) show as a red "Failed" row instead of crashing. Its frame comparison now samples a 30 x 30 grid over the whole frame, and its progress no longer jumps back to the middle every frame.
- What's New loads again, including notes that start with a bullet list, and a release check now fails if any version has no displayable notes.
- The community presets shelf reads both the AbsentMotion community catalogue and the Ruschtt archive, opens AbsentMotion's .absproj bundles as well as XML, and names with spaces or unicode download correctly.
- Double-tapping the transform pad switches to the Pivot tab again (the toggle had stopped updating the shown tab), and the Pivot entry in the More menu works.
- Fixed-size groups render their contents at the resolution the screen shows instead of full inner resolution, and fully off-screen groups are skipped, so previews of big groups are lighter. Exports are unchanged.
- Long tool runs and motion tracking hold a CPU wake lock, so the screen turning off cannot kill the work halfway.
- The app icon is the Ruschtt cat now (with a Material You monochrome layer), and the in-app logo follows the accent colour.

## [5.36.3] - 2026-12-16

### New

- Smoother preview for heavy videos. Clips with a high pixel rate (like 1080p60) are downscaled to the chosen proxy size for preview, and 20+ Mbps bitrate-heavy clips keep their resolution but are previewed at the capped proxy bitrate — the same treatment 4K clips already got. Exports always read the original file.

### Fixed

- What's New loads again: the 5.36.3 note had bullets before the first section heading, which the notes parser skipped, so the dialog opened empty. Notes without a section now render their bullets, and `tools/whatsnew_check.py` fails the release check when any note would show nothing.
- Dead frame remover no longer freezes or kills the app when you tap Remove dead frames: the whole decode/encode pass runs off the main thread, and errors that are not exceptions (such as a missing native library) show as a red "Failed" row instead of crashing.
- The dead frame remover passes its per-frame status (dead frames found, time left) to the tool bar, and its own progress no longer snaps the bar back to 50%.

## [5.32.2] - 2026-12-12

### New

- Eleven more effects use the Absent Motion 5.6.0 shader implementations: Noise Displace, Octahedron, Pyramid, Ripple, Spherize, Star Polyhedron, Star Prism, Torus, Twirl, Wave Warp and Zoom Streaks.
- Volume goes up to 500% with 100% centered on the slider; hold the frame arrows to keep stepping at playback speed; timeline snapping has a master switch.

### Still alpha / queued

- The Absent Motion 5.6.0 AI model tools, rebuilt beat UIs, animation and transition packs, and deeper engine optimizations.

## [5.32.1] - 2026-12-12

### Fixed

- Expressions bake from the playhead value and never extend an existing property's component count, so applying one no longer teleports the layer.
- Media pool minimize collapses the entire card (handles hidden) and restores the saved layout; the inspector is draggable and lockable.
- The main screen is a single task, so the app cannot run as two instances.
- Depth checkpoints are freed when the depth screens close, only one stays loaded, and a model too big for free memory is refused with a clear message.
- Inner Shadow loads again (its effect file was malformed).
- Imported effects carry over same-name properties with value, keyframes and easing; available targets are preferred and Replace Effects is reachable from the import dialog.

### New

- Samples popup below the deck switcher: global effect sampling presets (Full to Sixteenth) and an option to start video exports at the same scale.

### Faster

- Circular Ripple samples once, so the engine can draw it inline instead of an offscreen pass.
- Import links show real download progress and remaining time.

### Still alpha / queued

- Import remapping for greyed effects, grouped-layer and circular-ripple engine optimization, Absent Motion 5.6.0 features, and Filament as the primary compositor.

## [5.32.0] - 2026-12-11

### New

- Filament 3D preview (alpha): the model panel can render the selected model with Filament, and Advanced settings → Graphics offers Auto, OpenGL or Filament. The main editor keeps the Skia renderer.
- Depth maps reuse the previous depth result for near-duplicate video frames (32×32 luma signature), so the model runs far less often on held shots and slow motion without dropping frames or changing timestamps.

### Fix

- The TikTok tool preview uses a real TextureView instead of a SurfaceView, removing the stuck black rectangle while scrolling.

### Size

- Filament adds about 3 MB per ABI.

## [5.31.2] - 2026-12-11

### New

- Depth Map tool in Home → Tools: pick a picture or video, choose Depth Anything V2 Small, Base or Large (downloaded only when asked), and save the grayscale depth map or import it into a selected project.
- JavaScript expressions (alpha) in the expression dialog, evaluated by the QuickJS engine the custom tools already use, with time, frame, value, index, pick and pi variables.
- Master components (alpha): a group can be marked as a master, linked instances follow it, and update, detach and unmake keep ids and parent links stable. Instances stay ordinary groups for the engine, importers and export.

### Changed

- Tool screens follow the Settings design language through a shared chrome (flat cards, compact rows, section captions). Converted: Twixtor, Dead Frames, GM Anime/Soul, Compress, GIF, Trim, Extract Audio, Convert Image, Enhance Image, Merge, Image to XML and the link downloader.

### Closed

- Image to XML is greyed out with a Closed label until the tracer reliably produces good results.

### Model

- Depth Anything V2 now offers three checkpoints; editor depth map work keeps using Small by default, with NNAPI fp16, XNNPACK and CPU fallbacks unchanged.

## [5.30.0] - 2026-12-11

### Fixes

- Native preview selection dots roughly halved in radius - the large circle that hid the layer when you tapped it in landscape no longer covers it (hit areas unchanged).
- Color/Audio decks no longer appear beside the preview in landscape; they live below the timeline, whose height grows when a deck opens so every section and property has room.
- Media pool has a Windows-style minimize button (collapse to icon strip, restore saved width).
- TikTok search added Brave and DuckDuckGo Lite sources alongside DuckDuckGo HTML/Bing so one blocked mirror no longer leaves the tool empty.

## [5.29.9] - 2026-12-11

### Landscape

- Color/Audio decks are no longer docked beside the preview; they live only below the timeline, whose height grows when a deck opens so all sections and properties have room.
- Media pool has a Windows-style minimize button: collapses to an icon strip, restores to the saved width.

### Housekeeping

- Removed the experimental Compose Multiplatform scaffold.

## [5.29.8] - 2026-12-10

### Landscape

- Media pool, Color/Audio decks and inspector now span from the top bar down past the timeline (the PC-editor layout) instead of being clipped to the preview; drawn after the timeline so nothing covers them.
- Width and height are both resizable on those side panels; resizing never changes preview geometry (double-tap a handle resets).
- Editing text no longer shrinks the preview - the keyboard inset applies only to the inspector pane.
- Color/Audio decks show their full section/property layout in landscape, not just Scopes/Mixer.

## [5.29.7] - 2026-12-10

### Stability

- Leaving a heavy project no longer ANRs: preview surface detach posts the engine work instead of blocking the UI thread (the 70-layer trace waited 8 s in EngineThread.detach).
- Motion Sketch always lands on the Review result after a finger release or the duration ending, is scrollable so Apply/Discard stay reachable, and an ended take can't be extended by a still-active drag.
- Crash reports name the preview engine (Standard/FFamp/Hone) - Hone uses the FFamp readers, so it only ever showed "media reader FFamp".
- Overshoot in the easing editor is opt-in per panel; the old global flag plus a self-latching lock auto-enabled it later without consent.

### Editor

- Landscape media pool shows on every deck and ordinary phone widths, with icon-only tabs in narrow overlays so every button is fully visible.
- Media pool and inspector are resizable in width AND height (persisted, double-tap reset); they are overlays, so resizing never changes the preview's size.
- Deck switch: portrait hosts it in the preview-mode panel below zoom (tap cycles Layers → Color → Audio, layout follows); landscape shows it below the timeline again.

### TikTok tool

- Preview pages keep their video when swiped back to: the first-frame gate was reset on every re-activation although a prepared player never reports a first frame again (audio played over an invisible video).
- TikTok tag pages (server-rendered with real video links) are searched alongside the engines, so throttled mirrors or a walled search page don't mean zero results.

### TikTok upload

- Lossless remux preserves original timestamps per track (one shared origin only): no fake CFR rewrite in decode order, no audio offset by the video's first PTS. B-frame sources re-encode instead of being reordered by the muxer.
- Upload working files are cleared from the cache when the tool opens and closes.

### Community

- Announcements show when they were made (banner + popup), stamped server-side.
- People search works: the blocking network call ran on the UI thread and always failed; it now runs off the main thread.
- New-post composer gained a markdown toolbar (bold, italic, heading, list, quote, code, link) that wraps the selection and starter templates (Review, Tutorial, Showcase, Question), in the app's own chip style.

## [5.29.6] - 2026-12-10

### Editor

- Landscape media pool no longer disappears when the Color/Audio deck is open, and it shows on ordinary phone widths again; the bin tabs drop their labels in narrow overlays so every button stays fully visible.
- Deck switch moved: portrait now hosts Layers/Color/Audio inside the preview-mode panel below zoom (tap cycles the label, layout follows); the row under the timeline is gone. Landscape shows it in its own row below the timeline again.

### TikTok upload optimizer

- Learned from a fresh pass over TikTok's upload pipeline (web bundles, live traffic, shipped code): the client only probes the file and sizes upload chunks; compression happens in TikTok's server-side transcode (Lavf58.76.100 ladder), and upload "optimizer" behavior is server-steered - Ruschtt's packaging-for-the-original-lane plus optimizer-server profile remains the right shape.
- Lossless remux now preserves original timestamps per track (one shared origin only): no fake CFR rewrite in decode order, no audio offset by the video's first PTS, so A/V sync cannot drift. B-frame sources (PTS backwards in decode order) route to the re-encode path that keeps frame order instead of being reordered by the muxer.
- Upload working files (tiktok-source/tiktok-optimized) are deleted when the tool opens and closes, so a few large uploads can't fill the cache.
- Encoder comment corrected: hardware encoders are bitrate-targeted, not CRF.

## [5.29.5] - 2026-12-09

### TikTok upload optimizer

- Screenshot fixes from the square-upload check: the original bitrate no longer displays bits/sec as kbps ("10617716 kbps" for a 10.6 Mbps file), and the Held/Compressed verdict compares matching units.
- Check-a-video download is tolerant: a served file is accepted when the HTTP transfer completes (Content-Length or TikTok's declared size), instead of being rejected on a DataSize mismatch that left fps at "—" with no player. Failures now log the exact reason (HTTP code, byte counts, error).
- The optimizer follows the original file (native size/resolution/fps/codec, packets untouched for H.264) and adapts its packaging to TikTok's current pipeline profile: muxer tag, ftyp brands, and container layout (moov-first vs moov-last, free box) all come from the server consensus, verified byte-for-byte before acceptance.
- Aspect advisory: the optimizer server aggregates which aspects TikTok passes through untouched vs ladders. All measured passthroughs are 9:16; the optimizer now warns before posting when your format (e.g. square) has never been observed passing through. The worker's layout majorities also no longer count trait-less reports.

### Check a video

- Downloads the actual served TikTok file into temporary storage, plays it in the pane (tap play/pause, real Material icons), reads real fps from its timestamps, and offers a permanent download button saving to Movies/Ruschtt. (Landed in 5.29.4, whose incomplete release was withdrawn; included here.)

### Editor

- Landscape deck dropdown (Layers/Color/Audio) now sits inside the preview-mode panel directly below the zoom-out button. (From 5.29.4, included here.)

## [5.29.3] - 2026-12-09

### Reliability

- TikTok search no longer randomly fails: one any-source deadline replaces racing caps, partial pages are never cached, late batches always merge, and failures show the real reason with in-place retry. Duplicate buttons removed across the tool; the preview pager no longer flashes a stuck black screen while swiping.
- Collab jitter fixed: host-owned revisions with guest sequence numbers, merge-apply instead of wholesale order replacement, split sync/editor bases so remote applies never echo back as local reverts, and in-progress drags rebase instead of snapping.
- Collab media transfer fixed (the `collab-stage-*.tmp: ENOENT` failure): the staged file was renamed away before being sent. Staging now lives in a verified cache dir, transfers are paced with retry and abort handling, LAN framing reassembles fragments, and received files are digest-verified into the media store with correct extensions and layer references — imported media shows real content on both devices, LAN or relay.
- yt-dlp preview is audible: stream headers reach the player, media audio attributes/focus are set, the UI only claims playing after verified start, and failures fall back to download with real error text.

### Editor

- Landscape: media pool, inspector and decks anchor into the black space beside the preview (confined above the transport bar, so play buttons are never covered), with column fallbacks when no black space exists. The Layers/Color/Audio dropdown now lives inside the preview. Media/right widths are drag-resizable and remembered.
- Decks: every gesture is exactly one Undo step (keyed edits + gesture end), a visible Material × closes decks from every host mode, squeezed text rebuilt, and all Tracks/Mixer/FX properties visible again in portrait and landscape.
- Easing: Value/Speed toggles moved into the button column (no graph overlay); Insert Midpoint Key fixed (the segment index is the END key) and works for transform and effect properties.
- Expressions never touch other properties: baking writes only the target element, preserves exact component counts and current values, so adding an expression no longer jumps the layer or bakes position/scale keys.
- Transcript editing, pick-whip property linking, and the ACEScct CST / Halation / FSR effects ship (see 5.29.2 notes for the feature list; transcript and pick-whip landed in this build).

### Imports and Discord

- Alight Motion imports now carry fonts over: missing families are fetched as TTF/OTF from Google Fonts at import time and registered, instead of showing font-not-installed fallbacks; unresolvable fonts are listed in the import report.
- Discord direct sign-in (Kizzy-style): paste your account token in Settings — no developer portal, no OAuth consent needed. The token is stored encrypted on-device, identify uses the proven desktop-client shape, presence uses afk/since semantics, and OAuth sign-in remains available as an alternative.

## [5.29.2] - 2026-12-09

### TikTok tool

- Search reliability fixed: one generous any-source deadline (30s, extended while verification is on screen) replaces racing caps that cancelled the only viable source; partial pages are no longer cached, so retries re-fetch fully instead of replaying truncated results; failures show the real reason with in-place retry.
- Duplicate buttons removed (progress/failed-state retry pills, the redundant "Show all" button, duplicate XML imports in preview, dead rail buttons).
- Preview pager black-screen glitch fixed: cover shows until first frame, only the settled page plays, neighbours pre-prepare, surfaces cannot leak as stuck black rectangles while swiping.

### Editor

- Landscape layer inspector is now an overlay card: selecting a layer never resizes the preview or timeline; dismiss via ×, canvas tap, or re-tapping the row. Media pool and right-side widths are drag-resizable and remembered.
- Trim modes (Standard/Ripple/Rolling/Slip) and a magnetic beat grid (ruler ticks + snapping) on the timeline.
- Transcript editing: recognized captions open as a segment list; cutting a segment ripple-deletes that range from the source clip before captions are added at their shifted times.
- Pick-whip linking in the expression editor: bind another layer's animated Position/Scale/Rotation/Opacity (× multiplier + offset) into any expression; values bake like ordinary expressions.
- Easing editor: insert a midpoint key exactly on the current curve to build multi-point curves.
- Color/Audio deck fixes: squeezed text rebuilt (adaptive wrapped slider rows, right-aligned readouts, centered tile labels), all Tracks/Mixer/FX properties visible again (per-effect parameter cards, pan, stereo levels/phase, voice presets, loudness always shown), decorative icon discs replaced with real Material icons, and both decks adapt to portrait and landscape host widths/heights.

### Effects and color

- New **ACEScct CST** effect: published ACEScct log curve with ACEScg primaries and Bradford D60 adaptation, to/from Rec.709.
- New **Halation** effect: warm highlight bloom with threshold/radius/strength/tint.
- New **FSR** effect: AMD FidelityFX FSR 1.0 EASU edge-adaptive spatial resampling and RCAS robust contrast-adaptive sharpening, reimplemented for Ruschtt's preview/export pipeline (research-informed Hone nourishment; Vulkan-only engines from ThiyaMediaEngine/sk_renderer were evaluated and not adopted to keep 32-bit and older-GPU compatibility).

### Media and community

- yt-dlp preview is audible again: stream headers reach the player, media audio attributes/focus are set, "playing" only shows after verified start, failures surface real errors, and a download fallback covers dead streams.
- Community search errors are no longer masked as connection failures; Search People prompts sign-in when signed out.

## [5.29.1] - 2026-12-09

### Editor

- Landscape layer-vanish bug fixed: selecting a layer no longer hides timeline rows in landscape (portrait panel-overlay math was collapsing the visible row range). The selected row re-centres on rotate/resize, and rows can never collapse to empty.
- Media Pool in landscape is now tabbed — Media / Shapes / Audio plus a Text tile — reusing the phone add actions, scrolling inside the column.
- New **Hone** preview engine beside Standard and FFamp in Settings: FFamp readers with Standard fallback, stronger preview divisor, proxies preferred for heavy timelines; exports always render full quality. Shown on every phone (32-bit falls back to Standard reading but keeps the preview optimizations).
- Timeline trim modes: Standard, Ripple, Rolling and Slip from the ruler chip; magnetic beat grid draws beat-link ticks on the ruler and snaps trims to them.
- Color and Audio decks redesigned DaVinci-style: icon section headers, grouped cards, graphical sliders with readouts/resets, framed scopes, drawn EQ curve, LUFS gauge, meter bridge, mixer faders and icon FX tiles. All previously wired actions retained.
- ACEScct-style working preset in the Color deck SPACE tab (log decode into a wide-gamut 2020 working space).

### TikTok tool

- Preview is a scrollable pager through current results (swipe/chevrons, counter, settled-page audio, grid scroll-back on close) with a full-width Import Alight preset button when an Alight link is known.
- Date filters (24h / week / month / year / All) with unknown-date counts and background date scanning; order never reshuffles.
- Live search suggestions from TikTok's suggestion service plus popular-search seeds; keyboard Search/Go now submits.
- Load more really pages: it advances mirror offsets until a page returns results (three empty pages = true end, stated explicitly in the grid). Peculiar queries auto-relax (quotes/symbols/@ stripped, platform suffix) and pasted video links open directly.
- Link scan finds Drive/Alight/XML links in descriptions and comments again: full caption candidates, deeper comment paging with partials kept, short links resolved before classification, shared classification with the importer.

### TikTok upload

- Check-a-video now answers "Survives compression?" directly: byte-for-byte passthrough (MD5-verified) counts as survived; re-encoded ladders do not.
- Optimizer source switch (On this phone / Optimizer server) with a live status line; server mode fetches consensus traits and reports anonymized readbacks, local mode uses device readbacks only, and unreachable servers fall back to built-in seed traits instead of failing.

### Audio library and community

- yt-dlp "library could not be reached" fixed: flat search no longer inherits the playlist page URL into every hit (the regression that emptied all results), errors surface their real reason with Retry/install actions, the shelf refreshes the engine from the latest yt-dlp release (2026.12.06), and preview resolves visionos-first direct AAC without a JS-solver round trip. Playback/import keep the cache-first smallest-AAC path.
- Community Search people: typed server errors are no longer masked as connection failures, and the dialog prompts sign-in when signed out.

## [5.29.0] - 2026-12-09

### Editor

- Landscape on short phones now keeps both the preview and the timeline usable: preview size is reserved first (resize handle counted), Media Pool shows from narrower widths, timeline runs full-width below (CapCut PC structure), side panels scroll internally. Non-compact landscape is unchanged.
- Timeline keyframe dragging is scoped: tapping a layer only moves its transform keyframes — or the keyframes of the effect you actually have open. Other effects' keyframes render dimmed and can no longer be grabbed by accident.
- New **Adjustment layer** button in the Media FAB tools: creates a full-frame layer that lifts the composite below it, so the effects after it grade/shake everything underneath.
- **Pre-export** next to Pre-render in the play button's long-press menu: bakes the whole timeline from frame zero following the current preview quality.
- Easing editor gains a **Value/Speed graph** toggle: the Speed view shows the derivative (velocity) of the curve, computed live from the same samples; handles hide there because they are value-space.
- **Low-RAM preview tiers**: devices with 6 GB RAM or less (Helio G85 class and below) default to lighter preview (Quarter on 2–3 GB), cheaper audio resampling, and no background preview cache. Spin Blur, Directional Blur, Fractal Warp, Circular Ripple and Polar Displacement got preview-only optimizations (stepped sampling, octave caps, early-outs) with byte-identical export output.

### Collaboration

- Joining a session now copies the host's project resolution, frame rate, background and export settings automatically.
- Layer adds/edits — including media import, effects, keyframes, trims, time remap and deck (Color/Fairlight) changes — sync to both timelines and previews. Remote layer adds no longer glitch/duplicate. Media added mid-session transfers losslessly, is cached and saved on the receiving device, and layer references now point at the received files. Deck edits apply on both sides even when the other client is on a different deck.

### Discord

- Presence gateway rebuilt on the proven Kizzy-style protocol: string app id, minimal v10 identify, session RESUME after drops (no re-login loop), stale-socket race fix, token refresh off the heartbeat thread, and an honest Settings status that only claims "Showing on your Discord profile" once the presence actually queued. Sign-in code exchange now uses the embedded app id. OAuth-only; no manual account token anywhere.

### Web tools

- **yt-dlp audio**: flat search returns the first 10 results in ~5s (no per-video extraction), Load more pages properly, playback streams/caches the smallest AAC instead of downloading everything, and import reuses the previewed file.
- **Pinterest**: images that never loaded now do — broader URL parsing, reliable 236x thumbnails with ordered fallbacks, and browser headers on grid requests.
- **TikTok tool**: streaming search paints first results inside a 9s budget, cards gain fps/duration/bitrate progressively from bounded lazy probing, Load more appends without clearing, and caption/comment link-hunting runs after the list paints.

### TikTok upload

- The optimizer now reads TikTok's own delivered file data (lane, definition, ladder gears with DataSize-measured bitrates, VQScore, loudness), inspects the served file's container (ftyp, moov position, encoder tag, GOP from sync samples), and verifies MD5 against TikTok's FileHash where size permits. Check-a-video shows all of it with progress.
- New standalone profile worker (`ruschtt-tiktok-profile.darkest.workers.dev`, separate from Community) aggregates anonymized readbacks from all installs into a consensus pipeline profile. The app fetches it in the background and applies the current encoder tag/ftyp traits, so when TikTok patches its pipeline the optimizer adapts without an app update. An admin override endpoint can force a profile instantly.
- Original resolution is followed first: HEVC up to 120 fps packages losslessly at native size; re-encodes target original dimensions (only TikTok's hard draft/8K caps trim afterwards). Fixed a latent ftyp minor-version corruption in the container writer.

### Community privacy

- Emails are never returned raw — only masked (`*******@domain`) — and email/reset index keys are hashed instead of plaintext (legacy accounts migrate on next sign-in).
- People search now requires sign-in, a 2+ character query, and is rate-limited (no username harvesting); followers/following lists are rate-limited too.
- Uploads and reports gained per-account hourly rate limits; asset uploads are whitelisted to known kinds with per-kind size caps. Admin/password comparisons are constant-time. No master secrets are embedded in the app — only public endpoints and per-user session tokens. (Hardened worker deployed live with this release.)

## [5.26.2] - 2026-12-06

### Community

- New Community social feed (next to the presets shelf): accounts by email (Google sign-in wired), profiles with avatars and verification badges, posts with photos/videos/project files/presets, likes, comments and replies, follow/block/report, and an Activity screen for replies and announcements. Runs on the free Ruschtt community worker, extended and deployed in this release.

### Announcements

- Broadcast announcements with banner + optional popup on the Community screen, plus a staff-only Ruschtt Official feed tab.

### Editor

- Drag the divider above the timeline to resize it (double-tap resets; remembered).
- Motion Sketch from the layer tools (next to Puppet, selected layer only): record a finger path on the preview into keyframes, with smoothing/intensity/detail, recorded/constant/eased speed, follow-path rotation, part re-recording, and re-editable saved sessions.
- Show Touches toggle (Settings → Editor / editor sidebar): fading dot at each fingertip, great for recordings.

### MCP

- Permission groups with toggles, always-ask confirmation for deletes (and optional ask-before-every-edit), activity log, Claude Code/Codex connection snippets for Ruschtt's own MCP address, and a preview.render tool returning frame images.

### Motion

- Aurea-style animation specs: overshoot menu easing, quicker press-and-release feel, and 300 ms parallax panel slide-overs.

## [5.26.1] - 2026-12-06

### Easing and expressions

- Add Overshoot, Back In and Back In-Out easing presets, a visible Overshoot toggle in the easing panel, and bezier handle dragging beyond 0..1.
- Expressions are now reachable from the transform tabs, Opacity and numeric effect parameters (fx buttons), with per-frame baking, correct time/frame preview, and removal support.

### Media

- Preview copies for large videos now progress (throttled) during playback instead of pausing until playback stops, so 2K/4K previews switch to the light copy sooner. Imports and exports always use the original files at full quality.

### Effects library

### Effects library

- Declutter same-effect duplicates from overlapping packs: keep the best version (native core wins), merge dropped copies' presets/shortcuts into it, and keep genuinely different effects separate.

### Fixes

- Restore Paste Layer in the phone multi-select bar and the desktop multi-selection panel (Paste Style already worked on the whole selection).
- Lens Blur and Motion Blur now follow preview quality in live preview (tap/sample counts scale with the divisor; exports unchanged).

### From AbsentMotion 5.5.1 (phone files only)

- Drag several layers at once.
- Alight presets DeepGlow Enhanced, Transform Offset, Drop Shadow+, Smooth Bevel+ and 3D Extrude PointLight open as our own effects with their settings.
- Faster preview, per-device theme sections, instant tool pages, crash reports naming a likely cause, and fixes for very big projects, Tiles on groups and Group & Mask.

## [5.26.0] - 2026-12-06

### Christmas Edition

- New built-in Christmas theme: eye-comfort pine greens with warm muted red accents, cream home header, all at the existing contrast standards.
- Animated decoration overlay on every screen: twinkling garland lights, swaying baubles and stars, home-screen snowfall (toggleable in Settings while the theme is active), a Christmas tree logo, and a gold star on the timeline playhead.
- One shared procedural clock drives the motion and speeds up while playing/scrubbing; reduced-motion settings freeze it. Draw-only layer, zero cost with other themes.

## [5.25.0] - 2026-12-06

### Fixes

- Fix the effects-library crash ("Key was already used") after adding/removing effects: overlapping bundled packs defined the same effect id twice. The catalog now keeps one definition per id (core/native wins), and the effects grid uses collision-proof keys.

## [5.24.10] - 2026-12-06

### Performance

- Open projects without waiting for the engine GPU proof, effect migration or the missing-packs check: migration runs after the editor opens and is adopted only when nothing was edited yet; the packs prompt appears over the editor.
- Remove the startup pass that compiled all ~3,800 effect shaders in the background; effects compile on demand and failures are marked in the library.
- Make the Alight pack duplicate filter linear instead of quadratic.
- Measured on a Tecno Spark Go (BG6): tap-to-editor dropped from ~48s to about 1s (scene load 63–114ms), exit similarly fast.

## [5.24.9] - 2026-12-06

### Performance

- Publish the effects catalog in stages (core + added packs first, full library behind it) so projects open without waiting for thousands of bundled definitions to parse or compile; exports and stills still wait for the complete catalog.
- Cache the parsed bundled packs on disk between cold starts and parse them in parallel on a cold cache.
- Start the engine while the project loads; construct the engine off the main thread; skip the snapshot re-hash for unchanged projects (block-wise digest); parallelize media relink checks; release audio off the main thread on exit.

### Effects library

- Fix 171 bundled effects that failed to parse (blank-target final stages, nativeEffect blur stages, choice defaults given as shader values) so they appear and render.

## [5.24.8] - 2026-12-06

### Ported from AbsentMotion 5.5.0 (phone files only)

- Custom Community tools (.amtool packs run by QuickJS/WASM in the new amtool native library) with Text Physics, Background Gradient, Build Timer and Frame Grab examples.
- Drawing top row with Eyedropper and Layers; brush library importing Photoshop, Procreate, Krita, GIMP and MyPaint brushes.
- Audio effect parameter keyframes; import by link or QR code on phones; timing strip while trimming.
- FFamp updated to the 5.5.0 pin; fixes for big SVG projects, nested exports, drawing strokes, engine crashes and large-project XML.

### Effects library

- Import other editors' packs correctly: legacy-/amz- categories, stages pass lists, vector parameters, #version shader lines, shaderId uniforms and texture path/extension spellings are mapped instead of dropped.
- Bundle the remaining amz/Gold/True/Nova effects: 1,729 True effects with thumbnails, 271 Gold XML effects, all 345 Nova effects, and their missing texture files.

### Community

- Point the in-app shelf at this repository's docs/community/data (the old Ruschtt-Community repository does not exist), accept the website shelf's legacy index format, URL-encode download names, and record bytes/SHA-256 in the index tool.

## [5.24.7] - 2026-12-06

### Performance

- Publish the effects catalog as soon as it is parsed and compile the current scene's effects on demand, so projects open without waiting for the full ~1,400-effect library to compile. The rest keeps compiling in the background; exports, stills and preview captures load only the effects they use.

### Updater

- Accept an update signed with the release key on its own merit, so devices that misreport the installed signers no longer block genuine updates with a false different-key report. Android still enforces signature continuity at install time.
- Normalize signer fingerprints and accept key rotation in either direction.
- Log the installed and update signers when an update is refused for signing.

## [5.24.6] - 2026-12-06

### Effects library

- Restore the External tab with the Alight XML library, the True effects pack, AEX effects, plug-in effects, FFX presets and extension effects, with their shaders, properties and keyframes.
- Restore the Imported tab for added effect packs, grouped by creator.
- Restore the Import effect button (.aex, .xml and .zip) in the effects library header.
- Show each effect's origin (Ruschtt, Alight Motion or Imported) on its tile and detail page.
- Map the True pack's retired category names onto the current categories so its effects load.

### Fixes

- Fix the stack-overflow crash when opening a project.
- Harden the updater signing check and add ARM64/ARMv7/Universal choices to the update dialog.

## [5.24.5] - 2026-12-06

### Fixes

- Fix a stack-overflow crash when opening a project, caused by the shared codec list calling itself.
- Harden the updater signing check: normalized fingerprints, key rotation accepted in either direction, and a release-signed update is no longer blocked when a device reports no signer for the running app.
- The update dialog now lists the ARM64, ARMv7 and Universal builds for your variant and downloads the one you pick, with your architecture preselected.
- Publish the legacy file names alongside the ABI names so older installed apps can update in place.

## [5.24.4] - 2026-12-06

### Add panel and Media

- Move the Add panel's section tabs to the bottom, with the section assets above them.
- Give From files, Image library, Drive or folder, Camera, Search and Clipboard full-size, readable tiles.

### Preview and export

- Restore 1/8 and 1/16 to the held-play preview-quality picker.
- Share the Android codec list across FFamp decoders, encoders and proxies.

### Fixes

- Report an issue opens the Ruschtt issue tracker.
- Remove duplicate Plugins and AI agent buttons; rebuild the community index.

## [5.24.3] - 2026-12-06

### Audio

- Record your own voice in the Audio tab.
- Slow playback keeps the sound in time.
- MOV exports can save uncompressed PCM sound.

### Drawing

- Draw on Layer paints onto a picture, video, shape or text layer, with the strokes moving, scaling and fading with the layer.
- New brush types with Spacing, Flow and Grain.
- Mask Brush hides and restores parts of any layer, including Cut Selection to New Layer.

### Effects

- Broken Glass gains a Shatter style.
- More Alight Motion effects and closer Tiles, warps, Copy Background and Motion Blur.
- Effect categories and pack previews.

### Editing

- Proxies for large videos, with exports always using the originals.
- Paste Style and Paste Transform carry keyframes.
- Select media swaps a clip in place.
- Multi-select in the Media tab, paste and drop media, scalable null layers and variable font weights.
- Auto Beats follow the music through quiet parts and tempo changes.
- Faster timeline, preview and exports, including Deep Glow and hardware 540p H.264.

### Ruschtt tools
- Plugins, Extensions, Presets, Image to XML, TikTok search, Image library and the GM Anime and GM Soul upscalers are back in Tools.
- MCP agent, Plugins sheet, Beat sheet, Puppet panel and the 3D panel are back in the editor.
- Camera tracking and stabilization are back in the 3D panel.
- The About page keeps the developer card, the feature overview and the project links, with Crash logs and a Telegram community button.

### Look
- The Ruschtt launcher icon, notification icon and in-app logo are back.
- The dark green Ruschtt theme, with Dark and Daylight, is the default look again.

## [5.21.0] - 2026-11-29

### Import

- Raw Alight XML and linked-project keyframes are kept in the layer-local time they were authored in. The 5.20 importer divided every key by the layer span, which moved effect keys far past 1 and left wave warp and other animated effects stuck at wrong values.
- Projects already imported with 5.20 carry the `normalized` marker and have every transform and effect key multiplied back by the same layer time scale the importer divided by, exactly once. Keys outside the visible range are preserved as intentional trim keys.
- Speed-map keyframes remain in nanoseconds and are never rescaled.

### Image to XML

- Tracing keeps up to 2048 pixels on the long edge instead of 1200.
- Filled rectangles and ellipses are written as SVG shapes, not cubic paths.
- Tiny same-colour islands share one layer, so a photo no longer produces thousands of one-speck layers; large islands remain separate editable icons.
- Contour extraction uses bounds-local masks and a sparse border graph, removing the hundreds of megabytes and quadratic grouping pass that stalled large photos on low-end phones.

### Face guides

- The deprecated Android face detector is replaced by a bundled 478-landmark LiteRT face mesh for human faces, with a dark-eye fallback for anime and illustrations. It uses the actual iris positions for eye spacing and drives hair flow from the forehead and real face width.
- The model is 1.2 MB and runs only when the guide button is pressed.

### Branding

- Remaining AbsentMotion labels in update dialogs and notifications now say Ruschtt.
- What's New notes for 5.20 and 5.21 are bundled again.

## [5.20.0] - 2026-11-28

### Export

- High-frame-rate exports now render each frame at its exact sub-millisecond scene time instead of snapping to whole milliseconds, removing repeated and skipped transforms at 120, 144, 240 and custom rates.
- Matroska and WebM exports use 10 microsecond timestamps for high frame rates, so 1/120 s and 1/240 s no longer alternate between long and short frames.
- Encoding a custom rate above the device encoder's advertised range now caps only the rate-control hint; every real frame timestamp is still written, so 9999 fps exports can start instead of failing at configure time.

### Import

- Imported projects now upload the repaired scene document to the native renderer, so normalized Alight keyframes drive the preview and export instead of raw second-based times.
- Legacy Alight lens and zoom blur instances are repaired on open to the new radial blur, with their centers, radii, strengths and keyframes preserved.
- Effect colours, switches and point parameters continue to survive Alight XML import under their migrated names.

### Image to XML

- Traced rectangles, ellipses and rounded rectangles now become editable native shapes instead of vector paths.
- Every traced colour island is emitted as its own top-level icon layer, including single-contour even-odd islands that were previously rejected as vectors.

### Blur and colour

- Zoom, lens, replace-colour, spot-colour, hue/saturation, RGB split, vignette, sharpen and displacement effects use the Alight sampling and colour maths.
- Missing parameter translations for the new radial blur and displacement controls were added in every language.

## [5.19.0] - 2026-11-27

### Editing

- Paste Layer and Paste Style now work with several selected layers at once, on phones and in the desktop multi-selection panel.
- Clipboard actions keep the selection order and apply each paste to every chosen layer.

### Updates

- The update sheet now lets you pick the APK for your device, downloads it inside the app with a progress bar, checks its signature and checksum, then turns the button into Install.
- Installing from the update sheet opens the system installer for the downloaded file and removes the temporary APK after a successful install.

### Import

- Project imports show a progress bar with an estimated time, and a normal project opens as soon as the import finishes.
- Linked imports report download and processing separately, so large packages no longer look frozen.

### Image to XML

- The bitmap tracer was rebuilt: weighted palette selection, small-region cleanup, a solid background where the image is opaque, and safer outline fitting.
- Traces are much cleaner and smaller, with 10 to 64 colours, snap-to-rectangle and ellipse, and cubic curves only where they stay faithful to the source.
- The generated SVG now opens directly as an editable project.

### Fixes

- Removed two unsafe non-null assertions in the update flow that could fail on a malformed release response.
- The release signer fingerprint used by update checks is back in sync with the published APKs.
- The engine now remembers a graphics backend that closed the app while editing and starts the other backend next time, instead of trying the crashing one again.
- HONOR phones on Android 17 start with OpenGL, avoiding a driver crash inside the Vulkan renderer.
- The Vulkan swapchain path now rejects unusable images instead of dereferencing a missing surface.

## [5.18.0] - 2026-11-27

### Export

- Export framing now matches the project timeline on every screen size and aspect ratio. The native renderer fits the scene uniformly into the target and centres it, including rotated portrait video buffers.
- Bits-per-pixel and explicit 1–200 Mbps export modes, and custom project frame rates up to 9999 fps.
- Full preview renders at display resolution, and project cards keep the last previewed frame.
- Exporting an unchanged project with the same settings opens the finished file again instead of re-encoding it. Deleted or unavailable outputs are rendered again.

### Editing

- Paste Style now also copies effects and layer animations. They are available separately on phones and in the desktop multi-selection panel, and full Paste Style includes them.
- With the playhead past a clip, the tool row now puts Extend end before Move to playhead.
- Effect search keeps working with the English name after the app is translated.

### Import and compatibility

- Alight XML imports preserve effect colours, switches, point parameters and keyframes; missing effects offer similar choices instead of silent guesses.
- Linked project imports hand the downloaded package to the importer off the UI thread and clean up the temporary file, so large links no longer leave the import dialog stuck.
- Upstream Alight Motion effect aliases were merged, including new blur, colour, outline and text-spacing mappings.
- Compatible builds use a native engine built against Android 7.0 (API 24). Hardware-buffer video paths are guarded to Android 8 and newer, with safe fallbacks on older devices.

### Fixes

- Project saves remain atomic, and export frame counts are clamped safely for very long or very high-frame-rate projects.