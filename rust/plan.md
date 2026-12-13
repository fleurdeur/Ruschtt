# Rust migration plan: Ruschtt (Java)

8 packages, 43 source files (1747 lines), 4 test files, 0 UI files, grouped into 13 units.

| Ready | Caution | Blocked | Keep in source language |
| ---: | ---: | ---: | ---: |
| 10 | 3 | 0 | 0 |

## Start here

Best first ports: safe to port (readiness) and worth porting (loops and string work, tests, size).

| # | Unit | Lines | Priority | Readiness | Tests | Bridge | Main risks |
| ---: | --- | ---: | ---: | ---: | ---: | --- | --- |
| 1 | `third_party/whisper.cpp/examples/whisper.android.java/app/src/main/java/com/whispercpp/java/whisper/` | 309 | 38 | 35 | 0 | JNI | String offsets and slicing (4); Hash iteration order (2); Callback-shaped APIs (10) |

### `third_party/whisper.cpp/examples/whisper.android.java/app/src/main/java/com/whispercpp/java/whisper/`

309 lines in 5 files, wave 1, priority 38, readiness 35, bridge **JNI**.

- 4 Maven dependencies not in the crate table: check them by hand.
- Imports `third_party/whisper.cpp/examples/whisper.android.java/app/src/main/java/com/litongjava/whisper/android/java/bean/`: port it first, or port them together.
- Status caution: listed under start here only because fewer than three units are ready. Read its risks before you pick it.
- String offsets and slicing x4: `third_party/whisper.cpp/examples/whisper.android.java/app/src/main/java/com/whispercpp/java/whisper/CpuInfo.java:52`, `third_party/whisper.cpp/examples/whisper.android.java/app/src/main/java/com/whispercpp/java/whisper/CpuInfo.java:71`
- Hash iteration order x2: `third_party/whisper.cpp/examples/whisper.android.java/app/src/main/java/com/whispercpp/java/whisper/CpuInfo.java:12`, `third_party/whisper.cpp/examples/whisper.android.java/app/src/main/java/com/whispercpp/java/whisper/CpuInfo.java:59`
- Callback-shaped APIs x10: `third_party/whisper.cpp/examples/whisper.android.java/app/src/main/java/com/whispercpp/java/whisper/CpuInfo.java:37`, `third_party/whisper.cpp/examples/whisper.android.java/app/src/main/java/com/whispercpp/java/whisper/CpuInfo.java:52`, `third_party/whisper.cpp/examples/whisper.android.java/app/src/main/java/com/whispercpp/java/whisper/CpuInfo.java:74`
- Concurrency x6: `third_party/whisper.cpp/examples/whisper.android.java/app/src/main/java/com/whispercpp/java/whisper/WhisperContext.java:14`, `third_party/whisper.cpp/examples/whisper.android.java/app/src/main/java/com/whispercpp/java/whisper/WhisperContext.java:15`, `third_party/whisper.cpp/examples/whisper.android.java/app/src/main/java/com/whispercpp/java/whisper/WhisperContext.java:16`
- Null references x4: `third_party/whisper.cpp/examples/whisper.android.java/app/src/main/java/com/whispercpp/java/whisper/CpuInfo.java:104`, `third_party/whisper.cpp/examples/whisper.android.java/app/src/main/java/com/whispercpp/java/whisper/WhisperLib.java:22`, `third_party/whisper.cpp/examples/whisper.android.java/app/src/main/java/com/whispercpp/java/whisper/WhisperLib.java:31`
- Dynamic typing x2: `third_party/whisper.cpp/examples/whisper.android.java/app/src/main/java/com/whispercpp/java/whisper/CpuInfo.java:81`, `third_party/whisper.cpp/examples/whisper.android.java/app/src/main/java/com/whispercpp/java/whisper/CpuInfo.java:87`
- State outside the arguments (globals, environment) x1: `third_party/whisper.cpp/examples/whisper.android.java/app/src/main/java/com/whispercpp/java/whisper/CpuInfo.java:96`
- Exceptions x13: `third_party/whisper.cpp/examples/whisper.android.java/app/src/main/java/com/whispercpp/java/whisper/CpuInfo.java:27`, `third_party/whisper.cpp/examples/whisper.android.java/app/src/main/java/com/whispercpp/java/whisper/CpuInfo.java:29`, `third_party/whisper.cpp/examples/whisper.android.java/app/src/main/java/com/whispercpp/java/whisper/CpuInfo.java:38`

## Why these picks, and what is left to decide

- `third_party/whisper.cpp/examples/whisper.android.java/app/src/main/java/com/whispercpp/java/whisper/`: Pick 1 of 1: priority 38, readiness 35, 309 lines, status caution.
  - Status caution: read its risks before you pick it.
  - No Rust crate is known for `android.content`, `android.os`, `android.util`, `androidx.annotation`: find one, or port them first.
  - 8 of 21 exports cannot cross the bridge as declared: `bridge` keeps them in the original and says why.
  - Look at `third_party/whisper.cpp/examples/whisper.android.java/app/src/main/java/com/whispercpp/java/whisper/CpuInfo.java:52`, `third_party/whisper.cpp/examples/whisper.android.java/app/src/main/java/com/whispercpp/java/whisper/CpuInfo.java:71`, `third_party/whisper.cpp/examples/whisper.android.java/app/src/main/java/com/whispercpp/java/whisper/CpuInfo.java:12`, `third_party/whisper.cpp/examples/whisper.android.java/app/src/main/java/com/whispercpp/java/whisper/CpuInfo.java:59`.

## Order by package

Packages come after the workspace packages they use. Inside a package, port by wave: a unit's imports are in earlier waves.

### 1. Ruschtt (`.`, portable, 0 test files)

| Wave | Unit | Status | Lines | Readiness | Bridge | Main risks |
| ---: | --- | --- | ---: | ---: | --- | --- |
| 0 | `tools/` | caution | 151 | 48 | JNI | Regex features the `regex` crate lacks (1); Hash iteration order (1) |

### 2. third_party/whisper.cpp/bindings/java (`third_party/whisper.cpp/bindings/java`, portable, 2 test files)

| Wave | Unit | Status | Lines | Readiness | Bridge | Main risks |
| ---: | --- | --- | ---: | ---: | --- | --- |
| 0 | `third_party/whisper.cpp/bindings/java/src/main/java/io/github/ggerganov/whispercpp/bean/` | ready | 34 | 100 | JNI | - |
| 0 | `third_party/whisper.cpp/bindings/java/src/main/java/io/github/ggerganov/whispercpp/ggml/` | ready | 20 | 100 | JNI | - |
| 1 | `third_party/whisper.cpp/bindings/java/src/main/java/io/github/ggerganov/whispercpp/model/` | ready | 72 | 95 | JNI | Class inheritance (5) |
| 2 | `third_party/whisper.cpp/bindings/java/src/main/java/io/github/ggerganov/whispercpp/` | ready | 666 | 61 | JNI | Class inheritance (22); Null references (21) |

### 3. third_party/whisper.cpp/examples/whisper.android.java/app (`third_party/whisper.cpp/examples/whisper.android.java/app`, portable, 2 test files)

| Wave | Unit | Status | Lines | Readiness | Bridge | Main risks |
| ---: | --- | --- | ---: | ---: | --- | --- |
| 0 | `third_party/whisper.cpp/examples/whisper.android.java/app/src/main/java/com/litongjava/whisper/android/java/bean/` | ready | 34 | 99 | JNI | - |
| 0 | `third_party/whisper.cpp/examples/whisper.android.java/app/src/main/java/com/litongjava/whisper/android/java/app/` | ready | 10 | 94 | JNI | Class inheritance (1) |
| 0 | `third_party/whisper.cpp/examples/whisper.android.java/app/src/main/java/com/litongjava/whisper/android/java/utils/` | caution | 164 | 65 | JNI | Dynamic typing (20); Integer width and overflow (4) |
| 1 | `third_party/whisper.cpp/examples/whisper.android.java/app/src/main/java/com/whispercpp/java/whisper/` | caution | 309 | 35 | JNI | String offsets and slicing (4); Hash iteration order (2) |
| 2 | `third_party/whisper.cpp/examples/whisper.android.java/app/src/main/java/com/litongjava/whisper/android/java/single/` | ready | 51 | 71 | JNI | Null references (4); Concurrency (2) |
| 3 | `third_party/whisper.cpp/examples/whisper.android.java/app/src/main/java/com/litongjava/whisper/android/java/services/` | ready | 81 | 61 | JNI | Null references (3); Reflection and prototypes (1) |
| 4 | `third_party/whisper.cpp/examples/whisper.android.java/app/src/main/java/com/litongjava/whisper/android/java/task/` | ready | 69 | 72 | JNI | Class inheritance (2); Null references (2) |
| 5 | `third_party/whisper.cpp/examples/whisper.android.java/app/src/main/java/com/litongjava/whisper/android/java/` | ready | 86 | 65 | JNI | Class inheritance (1); Reflection and prototypes (1) |

## Maven dependencies

| Package | Units | Rust | Fit | Note |
| --- | ---: | --- | --- | --- |
| `android.os` | 6 | ? | unknown |  |
| `android.content` | 5 | ? | unknown |  |
| `com.blankj` | 5 | ? | unknown |  |
| `androidx.annotation` | 4 | ? | unknown |  |
| `com.litongjava` | 4 | ? | unknown |  |
| `android.widget` | 3 | ? | unknown |  |
| `android.app` | 2 | ? | unknown |  |
| `android.view` | 2 | ? | unknown |  |
| `android.util` | 1 | ? | unknown |  |
| `androidx.appcompat` | 1 | ? | unknown |  |
| `io.github` | 1 | ? | unknown |  |
| `org.slf4j` | 3 | tracing | good |  |

## Risk guide

- **String offsets and slicing** (High): Rust slices strings at UTF-8 byte offsets that fall on character boundaries. Convert offsets from the source's indexing units as needed and test with non-ASCII text.
- **Regex features the `regex` crate lacks** (High): Lookaround, backreferences and the `y` flag are not in the `regex` crate. Use `fancy-regex` for those patterns, or rewrite them, and test them on non-ASCII text: `\w`, `\b` and case-insensitive matching differ between engines even where a pattern compiles. JS `/i` without `u` never matches a non-ASCII letter to an ASCII one, Rust `(?i)` does (`ſ` matches `s`, the Kelvin sign `K` matches `k`): write `(?i-u)` or compare with `eq_ignore_ascii_case`.
- **Dynamic typing** (Medium): Values whose shape is checked at runtime need an explicit Rust enum or `serde_json::Value`.
- **Exceptions** (Low): Represent source exceptions with `Result`. Preserve the original exception type and message when errors cross the bridge.
- **Class inheritance** (Medium): Class hierarchies become traits plus composition; `instanceof` checks become enums.
- **Reflection and prototypes** (Medium): Proxy, Reflect, Symbol and prototype tricks need a redesign, not a translation.
- **Callback-shaped APIs** (Medium): Function-typed parameters and methods cross the bridge on every call. Keep boundaries coarse: pass data in, get data out.
- **Integer width and overflow** (Medium): Python ints never overflow; C, Go and Java ints wrap or are undefined on overflow. Pick i64, i128 or a bignum crate deliberately, and use wrapping_* where the source wraps.
- **Division and modulo** (Medium): Java integer `/` and `%` truncate toward zero and the remainder takes the sign of the dividend, like Rust: do not add a floor correction or switch to `div_euclid`, each changes some results when an operand is negative. An integer zero divisor throws ArithmeticException: return `Err`, since `wrapping_div` panics on it too. `MIN_VALUE / -1` wraps to `MIN_VALUE` and `MIN_VALUE % -1` is 0, where Rust panics: use `wrapping_div` and `wrapping_rem` at the source's width (`i32` for an int, short or byte, since Java and Kotlin divide those as int, and `i64` for a long). Float division by zero gives an infinity or NaN, as in Rust.
- **Hash iteration order** (High): Set and map iteration order comes from the source language's hash function. A port cannot reproduce it: sort before output, or make the order part of the contract.
- **Concurrency** (Medium): Threads, goroutines and locks need a design in Rust (channels, Send/Sync), not a line-by-line translation; keep concurrency in the caller where possible.
- **Null references** (Medium): Any reference may be null in the source: decide per parameter whether it is `Option` and what null means, instead of mapping every value to `Option`.
- **Clock and random numbers** (Low): Results that depend on the time or on random numbers differ on every run, so a recording cannot pin them down, and `record` cannot fix the clock or the seed of a Java original. `bridge` keeps a function that takes nothing and reads the clock or randomness in Java, since its one recorded case is one moment. For the others, pass the time and the seed in as parameters, so the same arguments give the same result in the original and in the port.
- **State outside the arguments (globals, environment)** (Medium): A function that reads or changes a module, package or global variable, or reads the environment, does not depend on its arguments alone: a port owns a second copy of the variable (other code of the source module no longer sees its changes) and a recording holds this machine's value. `bridge` keeps such an export in the source language; port it together with the state, or pass the state in as a parameter.
- **Global and app state** (Medium): The result depends on state the running app owns: a singleton reached through a static accessor (`LocaleManager.instance()`, `getInstance()`) or a static field that changes. A port has no such state to read, so `bridge` keeps a function that reads it, directly or through the unit's other functions, in the original. Port the pure part with that state as parameters (the locale, the visitor id) and leave the read in the caller.

## Whole app

Shape: **cli**.

| Entry point | Kind | Found from |
| --- | --- | --- |
| `tools/Touch.java` | cli | `public static void main(` at tools/Touch.java:7 |
| `tools/UpdateSign.java` | cli | `public static void main(` at tools/UpdateSign.java:31 |

### Every dependency

| Dependency | Declared | Used by | Rust | Fit | Note |
| --- | --- | --- | --- | --- | --- |
| `android.os` | no | 6 | ? | unknown |  |
| `android.content` | no | 5 | ? | unknown |  |
| `com.blankj` | no | 5 | ? | unknown |  |
| `androidx.annotation` | no | 4 | ? | unknown |  |
| `com.litongjava` | no | 4 | ? | unknown |  |
| `android.widget` | no | 3 | ? | unknown |  |
| `android.app` | no | 2 | ? | unknown |  |
| `android.view` | no | 2 | ? | unknown |  |
| `android.util` | no | 1 | ? | unknown |  |
| `androidx.appcompat` | no | 1 | ? | unknown |  |
| `io.github` | no | 1 | ? | unknown |  |
| `androidx.activity:activity-compose` | yes | 0 | ? | unknown |  |
| `androidx.appcompat:appcompat` | yes | 0 | ? | unknown |  |
| `androidx.camera:camera-camera2` | yes | 0 | ? | unknown |  |
| `androidx.camera:camera-view` | yes | 0 | ? | unknown |  |
| `androidx.compose.foundation:foundation` | yes | 0 | ? | unknown |  |
| `androidx.compose.material3:material3` | yes | 0 | ? | unknown |  |
| `androidx.compose.material:material-icons-core` | yes | 0 | ? | unknown |  |
| `androidx.compose.ui:ui` | yes | 0 | ? | unknown |  |
| `androidx.compose.ui:ui-tooling-preview` | yes | 0 | ? | unknown |  |
| `androidx.constraintlayout:constraintlayout` | yes | 0 | ? | unknown |  |
| `androidx.core:core-ktx` | yes | 0 | ? | unknown |  |
| `androidx.credentials:credentials` | yes | 0 | ? | unknown |  |
| `androidx.credentials:credentials-play-services-auth` | yes | 0 | ? | unknown |  |
| `androidx.exifinterface:exifinterface` | yes | 0 | ? | unknown |  |
| `androidx.lifecycle:lifecycle-viewmodel-compose` | yes | 0 | ? | unknown |  |
| `androidx.media3:media3-common` | yes | 0 | ? | unknown |  |
| `androidx.media3:media3-datasource-okhttp` | yes | 0 | ? | unknown |  |
| `androidx.media3:media3-effect` | yes | 0 | ? | unknown |  |
| `androidx.media3:media3-exoplayer` | yes | 0 | ? | unknown |  |
| `androidx.media3:media3-transformer` | yes | 0 | ? | unknown |  |
| `androidx.media3:media3-ui` | yes | 0 | ? | unknown |  |
| `androidx.work:work-runtime-ktx` | yes | 0 | ? | unknown |  |
| `com.google.accompanist:accompanist-permissions` | yes | 0 | ? | unknown |  |
| `com.google.ai.edge.litert:litert` | yes | 0 | ? | unknown |  |
| `com.google.android.filament:filament-android` | yes | 0 | ? | unknown |  |
| `com.google.android.filament:filament-utils-android` | yes | 0 | ? | unknown |  |
| `com.google.android.filament:gltfio-android` | yes | 0 | ? | unknown |  |
| `com.google.android.libraries.identity.googleid:googleid` | yes | 0 | ? | unknown |  |
| `com.google.android.material:material` | yes | 0 | ? | unknown |  |
| `com.google.zxing:core` | yes | 0 | ? | unknown |  |
| `com.litongjava:android-view-inject` | yes | 0 | ? | unknown |  |
| `com.litongjava:jfinal-aop` | yes | 0 | ? | unknown |  |
| `com.litongjava:litongjava-android-utils` | yes | 0 | ? | unknown |  |
| `com.microsoft.onnxruntime:onnxruntime-android` | yes | 0 | ? | unknown |  |
| `io.coil-kt.coil3:coil-compose` | yes | 0 | ? | unknown |  |
| `io.coil-kt.coil3:coil-network-okhttp` | yes | 0 | ? | unknown |  |
| `net.java.dev.jna:jna` | yes | 0 | ? | unknown |  |
| `org.brotli:dec` | yes | 0 | ? | unknown |  |
| `org.jetbrains.kotlinx:kotlinx-coroutines-android` | yes | 0 | ? | unknown |  |
| `org.jetbrains.kotlinx:kotlinx-coroutines-core` | yes | 0 | ? | unknown |  |
| `org.mozilla:rhino` | yes | 0 | ? | unknown |  |
| `org.tukaani:xz` | yes | 0 | ? | unknown |  |
| `org.apache.commons:commons-compress` | yes | 0 | std, itertools | partial |  |
| `org.slf4j` | no | 3 | tracing | good |  |
| `com.squareup.okhttp3:okhttp` | yes | 0 | reqwest | good |  |

### Pieces, in port order

- wave 0: `third_party/whisper.cpp/bindings/java/src/main/java/io/github/ggerganov/whispercpp/bean/` (34 lines)
- wave 0: `third_party/whisper.cpp/bindings/java/src/main/java/io/github/ggerganov/whispercpp/ggml/` (20 lines)
- wave 0: `third_party/whisper.cpp/examples/whisper.android.java/app/src/main/java/com/litongjava/whisper/android/java/app/` (10 lines)
- wave 0: `third_party/whisper.cpp/examples/whisper.android.java/app/src/main/java/com/litongjava/whisper/android/java/bean/` (34 lines)
- wave 0: `third_party/whisper.cpp/examples/whisper.android.java/app/src/main/java/com/litongjava/whisper/android/java/utils/` (164 lines)
- wave 0: `tools/` (151 lines)
- wave 1: `third_party/whisper.cpp/bindings/java/src/main/java/io/github/ggerganov/whispercpp/model/` (72 lines)
- wave 1: `third_party/whisper.cpp/examples/whisper.android.java/app/src/main/java/com/whispercpp/java/whisper/` (309 lines)
- wave 2: `third_party/whisper.cpp/bindings/java/src/main/java/io/github/ggerganov/whispercpp/`, `third_party/whisper.cpp/bindings/java/src/main/java/io/github/ggerganov/whispercpp/callbacks/`, `third_party/whisper.cpp/bindings/java/src/main/java/io/github/ggerganov/whispercpp/params/`, tangled: one piece (666 lines)
- wave 2: `third_party/whisper.cpp/examples/whisper.android.java/app/src/main/java/com/litongjava/whisper/android/java/single/` (51 lines)
- wave 3: `third_party/whisper.cpp/examples/whisper.android.java/app/src/main/java/com/litongjava/whisper/android/java/services/` (81 lines)
- wave 4: `third_party/whisper.cpp/examples/whisper.android.java/app/src/main/java/com/litongjava/whisper/android/java/task/` (69 lines)
- wave 5: `third_party/whisper.cpp/examples/whisper.android.java/app/src/main/java/com/litongjava/whisper/android/java/` (86 lines)

### Decisions for the user

**D1** (shape): The app is a cli, entered through tools/Touch.java, tools/UpdateSign.java. Port every entry point, in that shape?

> Yes: a clap front door (`app front-door`) takes every command over first

**D2** (error text): `app replay` compares the original's error messages (standard error) byte for byte. Is their exact wording part of the contract (scripts or users match on it)?

> Keep it exact (the default) when anything reads the messages; otherwise record with `--stderr status-only`, so a case that fails with the original's exit code or status passes on other wording

**D3** (dependency android.os): Which crate replaces android.os (used by 6 units)?

> Research it against primary sources into rust/research/android.os.md before porting what uses it

**D4** (dependency android.content): Which crate replaces android.content (used by 5 units)?

> Research it against primary sources into rust/research/android.content.md before porting what uses it

**D5** (dependency com.blankj): Which crate replaces com.blankj (used by 5 units)?

> Research it against primary sources into rust/research/com.blankj.md before porting what uses it

**D6** (dependency androidx.annotation): Which crate replaces androidx.annotation (used by 4 units)?

> Research it against primary sources into rust/research/androidx.annotation.md before porting what uses it

**D7** (dependency com.litongjava): Which crate replaces com.litongjava (used by 4 units)?

> Research it against primary sources into rust/research/com.litongjava.md before porting what uses it

**D8** (dependency android.widget): Which crate replaces android.widget (used by 3 units)?

> Research it against primary sources into rust/research/android.widget.md before porting what uses it

**D9** (dependency android.app): Which crate replaces android.app (used by 2 units)?

> Research it against primary sources into rust/research/android.app.md before porting what uses it

**D10** (dependency android.view): Which crate replaces android.view (used by 2 units)?

> Research it against primary sources into rust/research/android.view.md before porting what uses it

**D11** (dependency android.util): Which crate replaces android.util (used by 1 unit)?

> Research it against primary sources into rust/research/android.util.md before porting what uses it

**D12** (dependency androidx.appcompat): Which crate replaces androidx.appcompat (used by 1 unit)?

> Research it against primary sources into rust/research/androidx.appcompat.md before porting what uses it

**D13** (dependency io.github): Which crate replaces io.github (used by 1 unit)?

> Research it against primary sources into rust/research/io.github.md before porting what uses it

**D14** (dependency androidx.activity:activity-compose): Which crate replaces androidx.activity:activity-compose (declared, no unit imports it)?

> Research it against primary sources into rust/research/androidx.activity-activity-compose.md before porting what uses it

**D15** (dependency androidx.appcompat:appcompat): Which crate replaces androidx.appcompat:appcompat (declared, no unit imports it)?

> Research it against primary sources into rust/research/androidx.appcompat-appcompat.md before porting what uses it

**D16** (dependency androidx.camera:camera-camera2): Which crate replaces androidx.camera:camera-camera2 (declared, no unit imports it)?

> Research it against primary sources into rust/research/androidx.camera-camera-camera2.md before porting what uses it

**D17** (dependency androidx.camera:camera-view): Which crate replaces androidx.camera:camera-view (declared, no unit imports it)?

> Research it against primary sources into rust/research/androidx.camera-camera-view.md before porting what uses it

**D18** (dependency androidx.compose.foundation:foundation): Which crate replaces androidx.compose.foundation:foundation (declared, no unit imports it)?

> Research it against primary sources into rust/research/androidx.compose.foundation-foundation.md before porting what uses it

**D19** (dependency androidx.compose.material3:material3): Which crate replaces androidx.compose.material3:material3 (declared, no unit imports it)?

> Research it against primary sources into rust/research/androidx.compose.material3-material3.md before porting what uses it

**D20** (dependency androidx.compose.material:material-icons-core): Which crate replaces androidx.compose.material:material-icons-core (declared, no unit imports it)?

> Research it against primary sources into rust/research/androidx.compose.material-material-icons-core.md before porting what uses it

**D21** (dependency androidx.compose.ui:ui): Which crate replaces androidx.compose.ui:ui (declared, no unit imports it)?

> Research it against primary sources into rust/research/androidx.compose.ui-ui.md before porting what uses it

**D22** (dependency androidx.compose.ui:ui-tooling-preview): Which crate replaces androidx.compose.ui:ui-tooling-preview (declared, no unit imports it)?

> Research it against primary sources into rust/research/androidx.compose.ui-ui-tooling-preview.md before porting what uses it

**D23** (dependency androidx.constraintlayout:constraintlayout): Which crate replaces androidx.constraintlayout:constraintlayout (declared, no unit imports it)?

> Research it against primary sources into rust/research/androidx.constraintlayout-constraintlayout.md before porting what uses it

**D24** (dependency androidx.core:core-ktx): Which crate replaces androidx.core:core-ktx (declared, no unit imports it)?

> Research it against primary sources into rust/research/androidx.core-core-ktx.md before porting what uses it

**D25** (dependency androidx.credentials:credentials): Which crate replaces androidx.credentials:credentials (declared, no unit imports it)?

> Research it against primary sources into rust/research/androidx.credentials-credentials.md before porting what uses it

**D26** (dependency androidx.credentials:credentials-play-services-auth): Which crate replaces androidx.credentials:credentials-play-services-auth (declared, no unit imports it)?

> Research it against primary sources into rust/research/androidx.credentials-credentials-play-services-auth.md before porting what uses it

**D27** (dependency androidx.exifinterface:exifinterface): Which crate replaces androidx.exifinterface:exifinterface (declared, no unit imports it)?

> Research it against primary sources into rust/research/androidx.exifinterface-exifinterface.md before porting what uses it

**D28** (dependency androidx.lifecycle:lifecycle-viewmodel-compose): Which crate replaces androidx.lifecycle:lifecycle-viewmodel-compose (declared, no unit imports it)?

> Research it against primary sources into rust/research/androidx.lifecycle-lifecycle-viewmodel-compose.md before porting what uses it

**D29** (dependency androidx.media3:media3-common): Which crate replaces androidx.media3:media3-common (declared, no unit imports it)?

> Research it against primary sources into rust/research/androidx.media3-media3-common.md before porting what uses it

**D30** (dependency androidx.media3:media3-datasource-okhttp): Which crate replaces androidx.media3:media3-datasource-okhttp (declared, no unit imports it)?

> Research it against primary sources into rust/research/androidx.media3-media3-datasource-okhttp.md before porting what uses it

**D31** (dependency androidx.media3:media3-effect): Which crate replaces androidx.media3:media3-effect (declared, no unit imports it)?

> Research it against primary sources into rust/research/androidx.media3-media3-effect.md before porting what uses it

**D32** (dependency androidx.media3:media3-exoplayer): Which crate replaces androidx.media3:media3-exoplayer (declared, no unit imports it)?

> Research it against primary sources into rust/research/androidx.media3-media3-exoplayer.md before porting what uses it

**D33** (dependency androidx.media3:media3-transformer): Which crate replaces androidx.media3:media3-transformer (declared, no unit imports it)?

> Research it against primary sources into rust/research/androidx.media3-media3-transformer.md before porting what uses it

**D34** (dependency androidx.media3:media3-ui): Which crate replaces androidx.media3:media3-ui (declared, no unit imports it)?

> Research it against primary sources into rust/research/androidx.media3-media3-ui.md before porting what uses it

**D35** (dependency androidx.work:work-runtime-ktx): Which crate replaces androidx.work:work-runtime-ktx (declared, no unit imports it)?

> Research it against primary sources into rust/research/androidx.work-work-runtime-ktx.md before porting what uses it

**D36** (dependency com.google.accompanist:accompanist-permissions): Which crate replaces com.google.accompanist:accompanist-permissions (declared, no unit imports it)?

> Research it against primary sources into rust/research/com.google.accompanist-accompanist-permissions.md before porting what uses it

**D37** (dependency com.google.ai.edge.litert:litert): Which crate replaces com.google.ai.edge.litert:litert (declared, no unit imports it)?

> Research it against primary sources into rust/research/com.google.ai.edge.litert-litert.md before porting what uses it

**D38** (dependency com.google.android.filament:filament-android): Which crate replaces com.google.android.filament:filament-android (declared, no unit imports it)?

> Research it against primary sources into rust/research/com.google.android.filament-filament-android.md before porting what uses it

**D39** (dependency com.google.android.filament:filament-utils-android): Which crate replaces com.google.android.filament:filament-utils-android (declared, no unit imports it)?

> Research it against primary sources into rust/research/com.google.android.filament-filament-utils-android.md before porting what uses it

**D40** (dependency com.google.android.filament:gltfio-android): Which crate replaces com.google.android.filament:gltfio-android (declared, no unit imports it)?

> Research it against primary sources into rust/research/com.google.android.filament-gltfio-android.md before porting what uses it

**D41** (dependency com.google.android.libraries.identity.googleid:googleid): Which crate replaces com.google.android.libraries.identity.googleid:googleid (declared, no unit imports it)?

> Research it against primary sources into rust/research/com.google.android.libraries.identity.googleid-googleid.md before porting what uses it

**D42** (dependency com.google.android.material:material): Which crate replaces com.google.android.material:material (declared, no unit imports it)?

> Research it against primary sources into rust/research/com.google.android.material-material.md before porting what uses it

**D43** (dependency com.google.zxing:core): Which crate replaces com.google.zxing:core (declared, no unit imports it)?

> Research it against primary sources into rust/research/com.google.zxing-core.md before porting what uses it

**D44** (dependency com.litongjava:android-view-inject): Which crate replaces com.litongjava:android-view-inject (declared, no unit imports it)?

> Research it against primary sources into rust/research/com.litongjava-android-view-inject.md before porting what uses it

**D45** (dependency com.litongjava:jfinal-aop): Which crate replaces com.litongjava:jfinal-aop (declared, no unit imports it)?

> Research it against primary sources into rust/research/com.litongjava-jfinal-aop.md before porting what uses it

**D46** (dependency com.litongjava:litongjava-android-utils): Which crate replaces com.litongjava:litongjava-android-utils (declared, no unit imports it)?

> Research it against primary sources into rust/research/com.litongjava-litongjava-android-utils.md before porting what uses it

**D47** (dependency com.microsoft.onnxruntime:onnxruntime-android): Which crate replaces com.microsoft.onnxruntime:onnxruntime-android (declared, no unit imports it)?

> Research it against primary sources into rust/research/com.microsoft.onnxruntime-onnxruntime-android.md before porting what uses it

**D48** (dependency io.coil-kt.coil3:coil-compose): Which crate replaces io.coil-kt.coil3:coil-compose (declared, no unit imports it)?

> Research it against primary sources into rust/research/io.coil-kt.coil3-coil-compose.md before porting what uses it

**D49** (dependency io.coil-kt.coil3:coil-network-okhttp): Which crate replaces io.coil-kt.coil3:coil-network-okhttp (declared, no unit imports it)?

> Research it against primary sources into rust/research/io.coil-kt.coil3-coil-network-okhttp.md before porting what uses it

**D50** (dependency net.java.dev.jna:jna): Which crate replaces net.java.dev.jna:jna (declared, no unit imports it)?

> Research it against primary sources into rust/research/net.java.dev.jna-jna.md before porting what uses it

**D51** (dependency org.brotli:dec): Which crate replaces org.brotli:dec (declared, no unit imports it)?

> Research it against primary sources into rust/research/org.brotli-dec.md before porting what uses it

**D52** (dependency org.jetbrains.kotlinx:kotlinx-coroutines-android): Which crate replaces org.jetbrains.kotlinx:kotlinx-coroutines-android (declared, no unit imports it)?

> Research it against primary sources into rust/research/org.jetbrains.kotlinx-kotlinx-coroutines-android.md before porting what uses it

**D53** (dependency org.jetbrains.kotlinx:kotlinx-coroutines-core): Which crate replaces org.jetbrains.kotlinx:kotlinx-coroutines-core (declared, no unit imports it)?

> Research it against primary sources into rust/research/org.jetbrains.kotlinx-kotlinx-coroutines-core.md before porting what uses it

**D54** (dependency org.mozilla:rhino): Which crate replaces org.mozilla:rhino (declared, no unit imports it)?

> Research it against primary sources into rust/research/org.mozilla-rhino.md before porting what uses it

**D55** (dependency org.tukaani:xz): Which crate replaces org.tukaani:xz (declared, no unit imports it)?

> Research it against primary sources into rust/research/org.tukaani-xz.md before porting what uses it

**D56** (dependency org.apache.commons:commons-compress): org.apache.commons:commons-compress maps to std, itertools only in part (declared, no unit imports it). Use it?

> Use std, itertools, and record cases for the behavior it does not cover

**D57** (tangled units): third_party/whisper.cpp/bindings/java/src/main/java/io/github/ggerganov/whispercpp/, third_party/whisper.cpp/bindings/java/src/main/java/io/github/ggerganov/whispercpp/callbacks/, third_party/whisper.cpp/bindings/java/src/main/java/io/github/ggerganov/whispercpp/params/ import each other (666 lines). Port them as one piece?

> Yes: one piece in wave 2, no glue between its parts

