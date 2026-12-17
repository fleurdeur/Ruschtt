#!/usr/bin/env python3
"""Re-apply Ruschtt-hybrid-only patches after an Elysium sync.

The sync copies Elysium files verbatim (rebranded), which overwrites the
hybrid's own wiring in shared upstream files. This script re-applies every
override idempotently and fails loudly (exit 1) when upstream text drifted
so a human re-merges by hand instead of silently losing a fix.

Usage: python tools/apply_hybrid_overrides.py
"""
import os
import re
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
failures = []
applied = []
already = []


def edit(rel, name, fn):
    path = os.path.join(ROOT, rel)
    with open(path, encoding="utf-8", errors="ignore", newline="") as fh:
        text = fh.read()
    new, state = fn(text)
    if state == "applied":
        with open(path, "w", encoding="utf-8", newline="") as fh:
            fh.write(new)
        applied.append(f"{rel}: {name}")
    elif state == "already":
        already.append(f"{rel}: {name}")
    else:
        failures.append(f"{rel}: {name} (pattern not found - upstream changed, re-merge manually)")


# 1. NativeEngine: Rust-first ease/blipTimes delegation.
def native_engine(text):
    if "RuschttRust.ease(easing, us)" in text:
        return text, "already"
    old = """        fun ease(easing: String, us: FloatArray): FloatArray = nativeEase(easing, us)

        fun blipTimes(text: String, speed: Float, pause: Float, every: Int): FloatArray = nativeBlipTimes(text.toByteArray(), speed, pause, every)

        fun ease(easing: String, u: Float): Float = if (easing.isEmpty()) u else nativeEase(easing, floatArrayOf(u))[0]"""
    new = """        // Rust core first (rust/ruschtt-core, ports of shared/cpp/easing.cpp
        // and textanim.cpp); the C++ amengine implementations remain fallback.
        fun ease(easing: String, us: FloatArray): FloatArray = RuschttRust.ease(easing, us) ?: nativeEase(easing, us)

        fun blipTimes(text: String, speed: Float, pause: Float, every: Int): FloatArray =
            RuschttRust.blipTimes(text, speed, pause, every) ?: nativeBlipTimes(text.toByteArray(), speed, pause, every)

        fun ease(easing: String, u: Float): Float {
            if (easing.isEmpty()) return u
            // Allocation-free Rust single-sample path (hot during scrubbing).
            val r = RuschttRust.easeOne(easing, u)
            return if (r.isFinite()) r else nativeEase(easing, floatArrayOf(u))[0]
        }"""
    if old not in text:
        return text, "missing"
    return text.replace(old, new), "applied"


edit("android/src/main/kotlin/app/absentmotion/engine/NativeEngine.kt", "Rust-first delegation", native_engine)


# 2. MainActivity: short fade instead of the scale-zoom editor entry.
def main_activity(text):
    old = "Box(Modifier.fillMaxSize().enterZoom().graphicsLayer { alpha = exitFade.value;"
    new = "Box(Modifier.fillMaxSize().enterFade().graphicsLayer { alpha = exitFade.value;"
    if new in text:
        return text, "already"
    if old not in text:
        return text, "missing"
    return text.replace(old, new), "applied"


edit("android/src/main/kotlin/app/absentmotion/MainActivity.kt", "editor entry fade", main_activity)


# 3. UpdateCheck: memoize outdatedNow (PackageManager query per root recomposition).
def update_check(text):
    if "remember(settings.autoUpdateCheck, settings.newestVersion" in text:
        return text, "already"
    old = """internal fun outdatedNow(settings: AppSettings): Outdated? {
    val context = LocalContext.current
    return outdatedHint(settings.autoUpdateCheck, Updates.installed(context), settings.newestVersion, settings.newestLink)
}"""
    new = """internal fun outdatedNow(settings: AppSettings): Outdated? {
    val context = LocalContext.current
    // Installed-version lookup hits PackageManager; the root composition
    // calls this often, so memoize on the inputs that can change the answer.
    return remember(settings.autoUpdateCheck, settings.newestVersion, settings.newestLink, context) {
        outdatedHint(settings.autoUpdateCheck, Updates.installed(context), settings.newestVersion, settings.newestLink)
    }
}"""
    if old not in text:
        return text, "missing"
    return text.replace(old, new), "applied"


edit("shared/kotlin/app/absentmotion/ui/home/UpdateCheck.kt", "outdatedNow memoization", update_check)


# 4. EditorScreen: 200ms inspector slide-overs (was 300ms).
def editor_screen(text):
    old = """        enter = androidx.compose.animation.slideInHorizontally(tween(300, easing = Motion.EaseOut)) { it },
        exit = androidx.compose.animation.slideOutHorizontally(tween(300, easing = Motion.EaseOut)) { -it / 3 },"""
    new = """        enter = androidx.compose.animation.slideInHorizontally(tween(200, easing = Motion.EaseOut)) { it },
        exit = androidx.compose.animation.slideOutHorizontally(tween(200, easing = Motion.EaseOut)) { -it / 3 },"""
    if new in text:
        return text, "already"
    if old not in text:
        return text, "missing"
    return text.replace(old, new), "applied"


edit("shared/kotlin/app/absentmotion/ui/editor/EditorScreen.kt", "200ms slide-overs", editor_screen)


# 5. cutout.cpp: Windows dlopen shim + Rust refine with C++ fallback.
def cutout(text):
    if "ruschtt_cutout_refine" in text:
        return text, "already"
    old_inc = """#include <algorithm>
#include <cmath>
#include <cstdlib>"""
    new_inc = old_inc + """
#if defined(_WIN32)
#define WIN32_LEAN_AND_MEAN
#include <windows.h>
// windows.h defines far/near macros that break identifiers in this file.
#ifdef far
#undef far
#endif
#ifdef near
#undef near
#endif
static void *dlopen(const char *name, int) { return LoadLibraryA(name); }
static void *dlsym(void *h, const char *name) {
    return reinterpret_cast<void *>(GetProcAddress(reinterpret_cast<HMODULE>(h), name));
}
#ifndef RTLD_NOW
#define RTLD_NOW 0
#endif
#ifndef RTLD_LOCAL
#define RTLD_LOCAL 0
#endif
#else
#include <dlfcn.h>
#endif"""
    old_fn = """int refine(uint8_t *rgba, size_t stride, int width, int height, const float *alpha, int w, int h, const std::atomic<bool> &cancel) {
    const size_t low = static_cast<size_t>(w) * h;"""
    new_fn = """int refine(uint8_t *rgba, size_t stride, int width, int height, const float *alpha, int w, int h, const std::atomic<bool> &cancel) {
    // Ruschtt Rust core first (rust/ruschtt-core cutout port; byte-identical
    // output, parity-verified). Loaded lazily; C++ below is the fallback.
    using RustRefine = int (*)(uint8_t *, size_t, int, int, const float *, int, int, const std::atomic<bool> *);
    static RustRefine rustRefine = []() -> RustRefine {
#if defined(_WIN32)
        const char *names[] = {"ruschtt_core.dll", "libruschtt_core.so"};
#else
        const char *names[] = {"libruschtt_core.so", "ruschtt_core.dll"};
#endif
        for (const char *name : names) {
            void *h = dlopen(name, RTLD_NOW | RTLD_LOCAL);
            if (!h) continue;
            if (auto fn = reinterpret_cast<RustRefine>(dlsym(h, "ruschtt_cutout_refine"))) return fn;
        }
        return nullptr;
    }();
    if (rustRefine) return rustRefine(rgba, stride, width, height, alpha, w, h, &cancel);
    const size_t low = static_cast<size_t>(w) * h;"""
    if old_inc not in text or old_fn not in text:
        return text, "missing"
    return text.replace(old_inc, new_inc, 1).replace(old_fn, new_fn, 1), "applied"


edit("shared/cpp/cutout.cpp", "Rust refine FFI", cutout)


# 6. android/build.gradle.kts: discord fields + Rust core cargo task (PGO, packed relocs, ICF).
def gradle(text):
    if "buildRuschttCore" in text:
        return text, "already"
    old_head = """val appVersion = Properties().apply { rootProject.file("version.properties").inputStream().use { load(it) } }
val appAbi = providers.gradleProperty("amAbi").getOrElse("universal")"""
    new_head = """val appVersion = Properties().apply { rootProject.file("version.properties").inputStream().use { load(it) } }
// Ruschtt's own Discord application (public client ID, no secret).
val discordProps = Properties().apply {
    val f = rootProject.file("discord.properties")
    if (f.isFile) f.inputStream().use { load(it) }
}
val discordAppId = (
    providers.gradleProperty("discordApplicationId").orNull
        ?: providers.environmentVariable("DISCORD_APPLICATION_ID").orNull
        ?: discordProps.getProperty("applicationId").orEmpty()
    ).trim()
val appAbi = providers.gradleProperty("amAbi").getOrElse("universal")"""
    old_cfg = """        buildConfigField("boolean", "TOOL_VERIFY_OFF", "false")
        externalNativeBuild {"""
    new_cfg = """        buildConfigField("boolean", "TOOL_VERIFY_OFF", "false")
        buildConfigField("String", "DISCORD_APPLICATION_ID", "\\"$discordAppId\\"")
        manifestPlaceholders["discordRedirectScheme"] = if (discordAppId.isNotBlank()) "discord-$discordAppId" else "discord-ruschtt"
        externalNativeBuild {"""
    rust_block = """// Ruschtt Rust core (rust/ruschtt-core): built with cargo-ndk into a
// generated jniLibs dir. Skip with -PruschttCoreOff=true (Kotlin falls
// back to the C++ amengine implementations; see engine/RuschttRust.kt).
val ruschttCoreOff = providers.gradleProperty("ruschttCoreOff").orNull == "true"
val ruschttCoreJniLibs = layout.buildDirectory.dir("ruschttCore/jniLibs")
val buildRuschttCore = if (ruschttCoreOff) {
    tasks.register("buildRuschttCore") { onlyIf { false } }
} else {
    val cargoTargets = appAbis.map { abi ->
        when (abi) {
            "arm64-v8a" -> "aarch64-linux-android"
            "armeabi-v7a" -> "armv7-linux-androideabi"
            else -> "x86_64-linux-android"
        }
    }
    tasks.register<Exec>("buildRuschttCore") {
        val crate = rootProject.file("rust/ruschtt-core/Cargo.toml")
        inputs.file(crate)
        inputs.dir(rootProject.file("rust/ruschtt-core/src"))
        outputs.dir(ruschttCoreJniLibs)
        workingDir(rootProject.file("rust/ruschtt-core"))
        // Packed Android relocations + identical-code folding; PGO when a
        // collected rust/pgo.profdata exists (tools/collect_pgo.py).
        val rustflags = mutableListOf(
            "-C", "link-arg=-Wl,--pack-dyn-relocs=android",
            "-C", "link-arg=-Wl,--icf=all",
        )
        val pgoData = rootProject.file("rust/pgo.profdata")
        if (pgoData.isFile) {
            inputs.file(pgoData)
            rustflags += listOf("-C", "profile-use=${pgoData.absolutePath.replace('\\\\', '/')}")
        }
        environment("RUSTFLAGS", rustflags.joinToString(" "))
        val out = ruschttCoreJniLibs.get().asFile.absolutePath
        commandLine(
            listOf("cargo", "ndk") +
                cargoTargets.flatMap { listOf("-t", it) } +
                listOf("-o", out, "build", "--release", "--manifest-path", crate.absolutePath)
        )
    }
}
android.sourceSets.named("main") { jniLibs.srcDir(ruschttCoreJniLibs.get().asFile) }
tasks.matching {
    it.name.startsWith("merge") && (it.name.contains("NativeLibs") || it.name.contains("JniLibFolders"))
}
    .configureEach { dependsOn(buildRuschttCore) }

androidComponents {"""
    if old_head not in text or old_cfg not in text or "\nandroidComponents {" not in text:
        return text, "missing"
    text = text.replace(old_head, new_head, 1)
    text = text.replace(old_cfg, new_cfg, 1)
    text = text.replace("\nandroidComponents {", "\n" + rust_block, 1)
    return text, "applied"


edit("android/build.gradle.kts", "Rust core task + discord fields", gradle)

for line in already:
    print("already:", line)
for line in applied:
    print("applied:", line)
for line in failures:
    print("FAILED:", line)
sys.exit(1 if failures else 0)
