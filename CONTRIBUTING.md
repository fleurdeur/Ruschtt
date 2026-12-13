# Contributing to Ruschtt

Thanks for helping improve Ruschtt! Ruschtt is a rebuild of the Schnitt/Elysium
Android video editor: Kotlin/Jetpack Compose UI, a C++ native engine, and a
Rust core (`rust/ruschtt-core`) that portable logic is being ported to, unit
by unit (see `rust/MAP.md` and `rust/DECISIONS.md`).

## Getting set up

- JDK 21+, Android SDK 37, NDK `30.0.16248370`, CMake 3.31.6 + Ninja
- Rust stable with the Android targets (`aarch64-linux-android`,
  `armv7-linux-androideabi`, `x86_64-linux-android`) and `cargo-ndk`
- A local `third_party/skia` tree (not tracked in git) for a full native build

```bash
./gradlew :app:assembleFossDebug -PamAbi=arm64-v8a
```

## Rust core

```bash
cargo test --manifest-path rust/ruschtt-core/Cargo.toml
```

Ported units keep the original implementation as fallback/reference until
their Rust port is proven (parity checks in `rust/MAP.md`). When porting a
new unit, claim it in `rust/MAP.md` first and record the decision in
`rust/DECISIONS.md`.

## Pull requests

- Keep changes focused; describe what changed and how you verified it
  (build command, tests, screenshots for UI changes).
- Kotlin compiles with warnings as errors — keep the build warning-free.
- By contributing you agree your contribution is licensed under GPLv3.
