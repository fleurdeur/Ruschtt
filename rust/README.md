# Ruschtt Rust core

`ruschtt-core` is the Rust core of Ruschtt (see `DECISIONS.md` ADR-001 and
`MAP.md`). It builds to `libruschtt_core.so` for Android via cargo-ndk as
part of the Gradle build (`:app:buildRuschttCore`), and is callable from
Kotlin through `app.absentmotion.engine.RuschttRust`.

Requirements to build: stable Rust with the Android targets
(`aarch64-linux-android`, `armv7-linux-androideabi`, `x86_64-linux-android`),
the Android NDK, and `cargo-ndk` on PATH. Skip the Rust build with
`-PruschttCoreOff=true`; Kotlin then uses the C++ fallbacks.

Host tests (no Android needed):

```powershell
cargo test --manifest-path rust/ruschtt-core/Cargo.toml
cargo run --manifest-path rust/ruschtt-core/Cargo.toml --example dump_easing
```
