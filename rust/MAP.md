# Ruschtt — Rust port map

Goal (user-confirmed 2026-12-13): Ruschtt is a rebuild of Elysium/Schnitt
5.33.7 as an Android app (`com.fleurdeur.ruschtt`) with Kotlin/Compose UI and
platform code, and a Rust core replacing portable logic unit by unit.
Elysium (`C:\Users\Rogie\AndroidStudioProjects\Elysium`) is read-only
reference; nothing there is modified. All port work lives in this `Ruschtt`
tree under `rust/`.

## Units

| Unit | Original | Rust | State |
|---|---|---|---|
| easing | `shared/cpp/easing.cpp` (`am::Ease`, `ParseEasing`, `SimplexNoise2`) via `NativeEngine.ease` | `rust/ruschtt-core/src/easing.rs`, JNI `RuschttRust.nativeEase` preferred by `NativeEngine.ease`, C++ fallback | claimed this session; gate = `cargo test` + Android build |
| speed_curve (pure math) | `SpeedCurve.kt` scalar fns | `rust/ruschtt-core/src/speed_curve.rs` | claimed this session (host tests; not yet called from UI paths) |
| cubic-bezier Kotlin copy | `Keyframes.kt:160-~200` | same easing.rs `cubic_bezier` | done in Rust; Kotlin copy still used by `Easing.at` until wired |
| C++ engine (scene/drawing/effects/text/motion/interpolation/particles/…) | `shared/cpp/*.cpp` (~25k lines) + Skia | — | open, later waves |
| Kotlin editor model/UI/platform | `shared/kotlin`, `android/src` (~950 files) | stays Kotlin by ADR-001 | keep (not ported) |
| server/upscale (Python), server/collab-relay + worker (JS) | `server/`, `worker/` | — | open, later waves |
| tools (Python/shell checks) | `tools/` | — | open |

## Branding rename (2026-12-13, user instruction)

All display/brand names `Schnitt` -> `Ruschtt` in app code, resources (all
27 locales), native strings and in-app assets/help (10,126 asset hits),
including storage folder (`AppFolder`), JS bridge names, User-Agent
headers, MCP snippets (`RUSCHTT_MCP_TOKEN`), mDNS type
(`_ruschttcollab._tcp`) and the about icon asset (`ruschtt-icon.png`).
Exceptions, deliberately kept: class/object names (`Schnitt*` classes),
external URLs (upstream GitHub repo/site, `*.workers.dev` services,
t.me/schnitts), and German common nouns (*Schnittmaske*, and 6 hand-fixed
"cut point" idioms in de help/strings).

`rust-anything analyze --whole-app` was run (see `rust/plan.md`): it
mis-detects this repo as a 43-file Java project in `third_party/` because
it does not follow the Gradle `android/`+`shared/` source-set layout, so
this MAP (from reading the source) is the plan of record.

## Open questions

- End-state per unit is recorded in DECISIONS.md as units land.
- `rust-anything obligations --check` blockers are waived/attested only by
  the user (skill rule); none have been waived by the agent.
