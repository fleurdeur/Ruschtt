# Ruschtt decisions (ADRs)

## ADR-001: Rust core + Kotlin UI Android app
Status: accepted (2026-12-13, user answers)
Context: Elysium/Schnitt is an Android video editor (Kotlin/Compose +
C++/Skia). `rust-anything` whole-app supports CLIs/servers/libraries, not
Android UI apps; a pure-Rust rewrite cannot reach parity for the editor.
Decision: Ruschtt keeps Kotlin/Compose UI and Android platform code;
portable logic moves to Rust (`rust/ruschtt-core`) behind JNI, unit by unit,
each proven by tests/diff before callers prefer it. Third-party native libs
(Skia, ncnn, whisper.cpp, LAME, FFamp, rnnoise, quickjs, ONNX/LiteRT AARs)
stay dependencies, not ported units.
Consequences: full feature/assets/flavor parity is preserved; Rust coverage
grows by wave tracked in MAP.md. Per-unit end-state: `scaffold` while the
C++/Kotlin original remains as fallback/reference, `replace` at lift.

## ADR-002: Identity of the new app
Status: accepted (2026-12-13)
Decision: folder `C:\Users\Rogie\AndroidStudioProjects\Ruschtt`, app label
"Ruschtt", `applicationId = "com.fleurdeur.ruschtt"`, rootProject "Ruschtt",
versionName 1.0.0 / versionCode 1. Internal Kotlin namespace and JNI class
names stay `app.absentmotion` (applicationId-only rename) so the copied
source builds unchanged; no signing secrets copied (no
`signing.properties`, no `schnitt-release.jks`).

## ADR-003: Scope copied from Elysium
Status: accepted (2026-12-13)
Decision: `android/`, `shared/`, `third_party/`, `server/`, `worker/`,
`tools/`, `docs/`, `testdata/`, `extensions/`, `fastlane/`, `.github/`,
gradle wrapper and root build files. Excluded: build outputs, caches
(`.gradle/.kotlin/.cxx`), `dist/`, `experimental/`, `ios/`, `*.log`,
root scratch scripts, `local.properties`, signing secrets. Elysium itself
was only read, never written.
