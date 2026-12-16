# Handoff

- Ruschtt tree created 2026-12-13 at
  `C:\Users\Rogie\AndroidStudioProjects\Ruschtt` as a full read-only copy of
  Elysium (build outputs/caches/`dist`/`experimental`/`ios`/logs/signing
  secrets excluded), rebranded per ADR-002/003. Elysium was never written to.
- Wave 1 ported: `easing` (port of `shared/cpp/easing.cpp`; host parity vs
  the C++ original: worst diff 2e-9 over 14 easing types x 9 inputs) and
  the pure `speed_curve` math. `NativeEngine.ease` prefers the Rust JNI
  implementation and falls back to C++ `amengine`.
- Verified 2026-12-13: `:app:assembleFossDebug -PamAbi=arm64-v8a` succeeds;
  APK badging `com.fleurdeur.ruschtt` 1.0.0/1 and contains
  `lib/arm64-v8a/libruschtt_core.so`. Source pushed to
  https://github.com/fleurdeur/Ruschtt (all commits authored by fleurdeur).
- Branding: all `Schnitt` names -> `Ruschtt` except class names and
  external URLs (details in MAP.md).
- Wave 2 ports (2026-12-14, port-only session — no APK builds run):
  `audio_dsp` (wired via NativeFx, parity 5e-7), `textanim` (blipTimes
  wired, parity exact), `cutout` + `particles` (ported + parity-verified;
  C++-internal callers, FFI wiring pending), `frames`, `ffamp_clock`.
  Kotlin cubicBezier copy deleted (delegates to Rust-first native ease);
  `curveHeight`/`curveSpeed` wired Rust-first. Host `cargo test`: 29/29.
  Next build should be `:app:assembleFossDebug` + audio unit tests to
  confirm the JNI wiring on-device.
- Next: run `rust-anything analyze` on the Ruschtt repo when the CLI is
  available, claim the next units in `MAP.md` (C++ engine units first:
  numbers/interpolation/audio_dsp are small pure candidates), port one
  unit at a time behind `cargo test` + parity checks, wire, rebuild APK.
- Load next: the `rust-anything` skill (whole-app.md) — this file, MAP.md
  and DECISIONS.md are the state.
- 2026-12-15 (v1.2.0): hybrid tree synced to Schnitt 5.35.0 (Elysium
  `acf7a1ac..92d2b53b`, 971 files, rebrand re-applied). NOTE: the sync
  initially overwrote the Rust-first `ease`/`blipTimes` delegation in
  `NativeEngine.kt` (upstream had touched the file) — restored by merging,
  keeping upstream `shutterOff`/`setMemoryTight`. Always re-check
  `git diff <prev>..HEAD -- NativeEngine.kt` after future syncs. Same
  warning for `android/build.gradle.kts`: wholesale sync copies drop the
  hybrid-only blocks (discordAppId/conf fields, buildRuschttCore cargo
  task + RUSTFLAGS/PGO wiring, packaging comment) — restore them from git
  history after every sync that touches that file, or the Rust core
  silently stops being rebuilt (stale jniLibs mask it locally).
  Optimization round: release profile `strip=true`, `incremental=false`,
  explicit fat LTO; allocation-free `RuschttRust.easeOne` on the single-sample
  easing path; `Easing` flattened-string caching; cutout wired via C ABI
  (`ruschtt_cutout_refine`, C++ dlopen with fallback) — particles FFI skipped
  (`Field` carries `std::function`, no stable ABI). Screen-switch jank:
  removed the 320ms `enterZoom` graphicsLayer animation on the editor root
  and memoized `outdatedNow` at the composition root. Host cargo test 29/29.
  On-device verification of the final APK still pending (no device attached
  during the build; arm64 emulator unsupported on this x86_64 host).
  PGO: RESOLVED 2026-12-16. Profile collected with nightly-msvc (VS2022
  BuildTools link.exe on PATH) over the five dump_* harnesses, merged to
  `rust/pgo.profdata` (68,776 bytes); stable rustc accepts it (verified:
  host release lib build clean). Gradle buildRuschttCore applies
  `-C profile-use` automatically whenever the file exists. Re-collect
  after large Rust changes: PATH += VS VC Tools bin, RUSTFLAGS=
  "-C profile-generate=<abs rust/pgo-data/raw>", cargo +nightly build
  --release --examples, run dump_* with LLVM_PROFILE_FILE, merge with
  nightly's llvm-profdata. (Failed routes, for the record: stable-gnu and
  nightly-gnu std ship no profiler runtime; nightly -Zbuild-std fails
  compiling core on this nightly.)
  Updater/brand: HOME_PAGE (AboutScreen.kt) is the single source for
  updater/model/community URLs and now points at fleurdeur/Ruschtt;
  ai-models tags do not exist in the Ruschtt repo yet, so model downloads
  use the built-in AbsentMotion fallback on 404.
