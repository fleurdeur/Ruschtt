# Glossary (original term -> Rust name)

| Original | Rust |
|---|---|
| `am::Easing` / `Easing` (Kotlin model) | `ruschtt_core::easing::Easing` |
| `am::ParseEasing` / `Easing.parse` | `easing::parse_easing` |
| `am::Ease` / `NativeEngine.ease` | `easing::ease` (+ `ease_many`) |
| `am::SimplexNoise2` | `easing::simplex_noise2` |
| `SpeedTicks`, `rulerTick`, `tickSpeed`, `steppedSpeed`, `curveHeight`, `curveSpeed`, `snappedToOne` (SpeedCurve.kt) | same names in `speed_curve` |
| `NativeEngine` (Kotlin, `app.absentmotion.engine`) | unchanged; prefers `RuschttRust` JNI, falls back to C++ `amengine` |
