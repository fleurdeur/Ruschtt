# Handoff

- Ruschtt tree created 2026-12-13 at
  `C:\Users\Rogie\AndroidStudioProjects\Ruschtt` as a full read-only copy of
  Elysium (build outputs/caches/`dist`/`experimental`/`ios`/logs/signing
  secrets excluded), rebranded per ADR-002/003. Elysium was never written to.
- Wave 1 ported: `easing` (port of `shared/cpp/easing.cpp`; host parity vs
  the C++ original: worst diff 2e-9 over 14 easing types x 9 inputs) and
  the pure `speed_curve` math. `NativeEngine.ease` prefers the Rust JNI
  implementation and falls back to C++ `amengine`.
- Next: run `rust-anything analyze` on the Ruschtt repo when the CLI is
  available, claim the next units in `MAP.md` (C++ engine units first:
  numbers/interpolation/audio_dsp are small pure candidates), port one
  unit at a time behind `cargo test` + parity checks, wire, rebuild APK.
- Load next: the `rust-anything` skill (whole-app.md) — this file, MAP.md
  and DECISIONS.md are the state.
