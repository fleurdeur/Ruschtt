#!/usr/bin/env python3
"""Collect a Rust PGO profile for ruschtt-core from its parity harnesses.

Builds the dump_* examples with instrumentation (host target), runs them
(they exercise easing, speed curves, the audio rack, textanim, cutout and
particles with deterministic workloads), merges the raw profiles into
rust/pgo.profdata. The Gradle buildRuschttCore task picks the profile up
automatically via RUSTFLAGS=-C profile-use when the file exists. Profiles
are portable across architectures (Android NDK PGO guide), so a host run
optimizes the Android build too.

Usage: python tools/collect_pgo.py [--nightly]

Toolchain requirement: the host rustc must ship the profiler runtime
(linux-gnu stable/nightly, or windows-msvc with Visual Studio Build Tools
for link.exe). Verified working 2026-12-16 on this machine via nightly-msvc
with the VS2022 BuildTools link.exe directory on PATH (stable accepted the
resulting profile for the Android build). Dead ends, for the record:
stable windows-gnu and nightly windows-gnu std ship no profiler runtime,
and nightly `-Zbuild-std` fails to compile core. The Gradle build applies
rust/pgo.profdata automatically when present.
"""
import glob
import os
import shutil
import subprocess
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
CRATE = os.path.join(ROOT, "rust", "ruschtt-core")
RAW = os.path.join(ROOT, "rust", "pgo-data", "raw")
TARGET_DIR = os.path.join(ROOT, "rust", "pgo-target")
OUT = os.path.join(ROOT, "rust", "pgo.profdata")


def find_profdata():
    home = os.path.expanduser("~")
    for pat in (".rustup/toolchains/*/lib/rustlib/*/bin/llvm-profdata*",
                ".rustup/toolchains/*/lib/rustlib/*/bin/llvm-profdata.exe"):
        hits = glob.glob(os.path.join(home, pat.replace("/", os.sep)))
        if hits:
            return hits[0]
    print("llvm-profdata not found; installing llvm-tools-preview component...")
    subprocess.run(["rustup", "component", "add", "llvm-tools-preview"], check=False)
    for pat in (".rustup/toolchains/*/lib/rustlib/*/bin/llvm-profdata*",
                ".rustup/toolchains/*/lib/rustlib/*/bin/llvm-profdata.exe"):
        hits = glob.glob(os.path.join(home, pat.replace("/", os.sep)))
        if hits:
            return hits[0]
    ndk = os.path.join(os.environ.get("LOCALAPPDATA", ""), "Android", "Sdk", "ndk")
    if os.path.isdir(ndk):
        hits = sorted(glob.glob(os.path.join(ndk, "*", "toolchains", "llvm", "prebuilt",
                                             "windows-x86_64", "bin", "llvm-profdata.exe")))
        if hits:
            print("WARNING: falling back to NDK llvm-profdata (version may mismatch rustc)")
            return hits[-1]
    sys.exit("llvm-profdata unavailable (install llvm-tools-preview)")


def main():
    profdata = find_profdata()
    if os.path.isdir(RAW):
        shutil.rmtree(RAW)
    os.makedirs(RAW)
    env = dict(os.environ)
    # nightly-msvc needs link.exe: prepend VS2022 BuildTools VC bin if present.
    vs_glob = os.path.join(os.environ.get("ProgramFiles(x86)", ""), "Microsoft Visual Studio", "2022",
                           "*", "VC", "Tools", "MSVC", "*", "bin", "Hostx64", "x64")
    for hit in sorted(glob.glob(vs_glob)):
        if os.path.isfile(os.path.join(hit, "link.exe")):
            env["PATH"] = hit + os.pathsep + env.get("PATH", "")
            break
    env["CARGO_TARGET_DIR"] = TARGET_DIR
    env["RUSTFLAGS"] = f"-C profile-generate={RAW.replace(os.sep, '/')}"
    print("building instrumented examples...")
    cargo = ["cargo"] + (["+nightly"] if "--nightly" in sys.argv else [])
    subprocess.run(cargo + ["build", "--release", "--examples",
                    "--manifest-path", os.path.join(CRATE, "Cargo.toml")],
                   check=True, env=env)
    exedir = os.path.join(TARGET_DIR, "release", "examples")
    run_env = dict(env)
    run_env["LLVM_PROFILE_FILE"] = os.path.join(RAW, "default-%m.profraw")
    for exe in sorted(glob.glob(os.path.join(exedir, "dump_*"))):
        if exe.endswith((".d", ".pdb", ".rlib")):
            continue
        print("running", os.path.basename(exe))
        subprocess.run([exe], check=True, env=run_env,
                       stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    raws = sorted(glob.glob(os.path.join(RAW, "*.profraw")))
    if not raws:
        sys.exit("no .profraw files produced")
    print(f"merging {len(raws)} profiles -> {OUT}")
    subprocess.run([profdata, "merge", "-output", OUT] + raws, check=True)
    print("done:", OUT, os.path.getsize(OUT), "bytes")


if __name__ == "__main__":
    main()
