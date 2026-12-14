#!/usr/bin/env python3
"""Build the pure-Rust Ruschtt APK without Gradle/Kotlin/C++.

cargo-ndk builds libruschtt_app.so per ABI, aapt2 links the manifest,
zipalign aligns, apksigner signs with signing.properties (local, gitignored).

Usage: python tools/build_apk.py [--abi arm64-v8a|armeabi-v7a|x86_64|x86|universal] [--js]

--js links the QuickJS tool host (ruschtt-core/js-bindgen) into the app,
setting up the NDK clang/bindgen environment rquickjs-sys needs.

"universal" bundles all four ABIs (arm64-v8a, armeabi-v7a, x86_64, x86) so
the single APK installs on phones, tablets and emulators alike. A minimal
stub classes.dex is generated at build time: Android's package scanner
rejects dex-free APKs with "code is missing" even for pure-native apps.
The stub carries no app code (NativeActivity is a framework class); all
logic stays in Rust.
"""
import argparse
import os
import shutil
import subprocess
import sys
import zipfile

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
APP = os.path.join(ROOT, "ruschtt-app")
DIST = os.path.join(ROOT, "dist")
STAGE = os.path.join(DIST, "stage")

ABI_TO_TRIPLE = {
    "arm64-v8a": "aarch64-linux-android",
    "armeabi-v7a": "armv7-linux-androideabi",
    "x86_64": "x86_64-linux-android",
    "x86": "i686-linux-android",
}
UNIVERSAL_ABIS = ["arm64-v8a", "armeabi-v7a", "x86_64", "x86"]
VERSION = "0.2.1"
MIN_SDK = "21"


def run(cmd, **kw):
    print("+", " ".join(cmd), flush=True)
    r = subprocess.run(cmd, **kw)
    if r.returncode != 0:
        sys.exit(f"command failed ({r.returncode}): {cmd[0]}")


def find_sdk():
    candidates = [
        os.environ.get("ANDROID_HOME"),
        os.environ.get("ANDROID_SDK_ROOT"),
        os.path.join(os.environ.get("LOCALAPPDATA", ""), "Android", "Sdk"),
    ]
    for c in candidates:
        if c and os.path.isdir(os.path.join(c, "build-tools")):
            return c
    sys.exit("Android SDK not found (set ANDROID_HOME)")


def latest_dir(base):
    entries = sorted(os.listdir(base))
    return os.path.join(base, entries[-1])


def make_stub_dex(build_tools, android_jar):
    """Generate a minimal classes.dex (one empty class, no app code).

    Android's package scanner rejects dex-free APKs ("code is missing")
    even for pure-native NativeActivity apps, so the APK carries this
    placeholder dex; all executable logic remains in the Rust .so.
    """
    import shutil as _sh

    javac = _sh.which("javac")
    if not javac:
        sys.exit("javac not found on PATH (needed for the stub classes.dex)")
    d8 = os.path.join(build_tools, "d8.bat")
    if not os.path.isfile(d8):
        d8 = os.path.join(build_tools, "d8")
    work = os.path.join(DIST, "stubdex")
    os.makedirs(work, exist_ok=True)
    src = os.path.join(work, "Stub.java")
    with open(src, "w", encoding="utf-8") as fh:
        fh.write("package com.fleurdeur.ruschtt;\n")
        fh.write("public final class Stub { private Stub() {} }\n")
    run([javac, "-cp", android_jar, "-d", work, src])
    cls = os.path.join(work, "com", "fleurdeur", "ruschtt", "Stub.class")
    run([d8, "--output", work, cls])
    dex = os.path.join(work, "classes.dex")
    if not os.path.isfile(dex):
        sys.exit(f"stub dex generation failed: {dex} missing")
    return dex


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--abi", default="arm64-v8a", choices=list(ABI_TO_TRIPLE) + ["universal"])
    ap.add_argument("--skip-cargo", action="store_true", help="reuse staged .so files")
    ap.add_argument("--js", action="store_true", help="link the QuickJS tool host (feature js)")
    args = ap.parse_args()

    sdk = find_sdk()
    build_tools = latest_dir(os.path.join(sdk, "build-tools"))
    aapt2 = os.path.join(build_tools, "aapt2.exe")
    zipalign = os.path.join(build_tools, "zipalign.exe")
    apksigner = os.path.join(build_tools, "apksigner.bat")
    android_jar = os.path.join(sdk, "platforms", latest_dir(os.path.join(sdk, "platforms")), "android.jar")
    ndk_home = os.environ.get("ANDROID_NDK_HOME") or latest_dir(os.path.join(sdk, "ndk"))
    env = dict(os.environ, ANDROID_NDK_HOME=ndk_home)

    abis = UNIVERSAL_ABIS if args.abi == "universal" else [args.abi]
    os.makedirs(STAGE, exist_ok=True)

    # Native deps need the NDK clang env on every build: aws-lc-sys (via
    # ureq/rustls) always, plus rquickjs-sys bindgen args with --js (MAP.md).
    llvm_bin = os.path.join(ndk_home, "toolchains", "llvm", "prebuilt", "windows-x86_64", "bin")
    sysroot = os.path.join(ndk_home, "toolchains", "llvm", "prebuilt", "windows-x86_64", "sysroot")
    clang_inc = os.path.join(ndk_home, "toolchains", "llvm", "prebuilt", "windows-x86_64", "lib", "clang", "21", "include")

    def clang(triple_prefix):
        return os.path.join(llvm_bin, triple_prefix + "-clang.cmd")

    def clangxx(triple_prefix):
        return os.path.join(llvm_bin, triple_prefix + "-clang++.cmd")

    targets = {
        "aarch64-linux-android": ("aarch64-linux-android26", "aarch64-linux-android26"),
        "armv7-linux-androideabi": ("armv7a-linux-androideabi26", "armv7a-linux-androideabi26"),
        "x86_64-linux-android": ("x86_64-linux-android26", "x86_64-linux-android26"),
        "i686-linux-android": ("i686-linux-android26", "i686-linux-android26"),
    }
    for triple, (wrap, bt_target) in targets.items():
        env[f"CC_{triple}"] = clang(wrap)
        env[f"CXX_{triple}"] = clangxx(wrap)
        env[f"AR_{triple}"] = os.path.join(llvm_bin, "llvm-ar.exe")
        if args.js:
            env[f"BINDGEN_EXTRA_CLANG_ARGS_{triple}"] = f"--target={bt_target} --sysroot={sysroot.replace(os.sep, '/')} -I{clang_inc.replace(os.sep, '/')}"
    env["LIBCLANG_PATH"] = llvm_bin

    if not args.skip_cargo:
        cmd = ["cargo", "ndk"]
        for abi in abis:
            cmd += ["-t", ABI_TO_TRIPLE[abi]]
        cmd += ["-o", STAGE, "build", "--release"]
        if args.js:
            cmd += ["--features", "js"]
        run(cmd, cwd=APP, env=env)

    unsigned = os.path.join(DIST, "ruschtt-unsigned.apk")
    compiled_res = os.path.join(DIST, "res-compiled.zip")
    run([aapt2, "compile", "--dir", os.path.join(APP, "res"), "-o", compiled_res])
    run([
        aapt2, "link", "-o", unsigned,
        "-I", android_jar,
        "--manifest", os.path.join(APP, "AndroidManifest.xml"),
        "--min-sdk-version", MIN_SDK,
        "--target-sdk-version", "35",
        compiled_res,
    ])

    stub_dex = make_stub_dex(build_tools, android_jar)

    with zipfile.ZipFile(unsigned, "a", zipfile.ZIP_DEFLATED) as z:
        z.write(stub_dex, "classes.dex")
        for abi in abis:
            so = os.path.join(STAGE, abi, "libruschtt_app.so")
            if not os.path.isfile(so):
                sys.exit(f"missing built library: {so}")
            z.write(so, f"lib/{abi}/libruschtt_app.so")

    aligned = os.path.join(DIST, "ruschtt-aligned.apk")
    run([zipalign, "-f", "-p", "4", unsigned, aligned])

    props = {}
    with open(os.path.join(ROOT, "signing.properties")) as fh:
        for line in fh:
            if "=" in line:
                k, v = line.strip().split("=", 1)
                props[k] = v
    out = os.path.join(DIST, f"Ruschtt-{VERSION}-{args.abi}.apk")
    run([
        apksigner, "sign",
        "--ks", os.path.join(ROOT, props["storeFile"]),
        "--ks-pass", f"pass:{props['storePassword']}",
        "--key-pass", f"pass:{props['keyPassword']}",
        "--ks-key-alias", props["keyAlias"],
        "--out", out, aligned,
    ])
    run([apksigner, "verify", "--print-certs", out])
    print(f"OK {out}")


if __name__ == "__main__":
    main()
