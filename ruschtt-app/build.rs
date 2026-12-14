//! Point the linker at the NDK sysroot stub libraries for this target
//! (API 26 == minSdk), so `-laaudio` resolves regardless of how the
//! cargo-ndk clang shim sets its search paths.
fn main() {
    println!("cargo:rerun-if-env-changed=ANDROID_NDK_HOME");
    println!("cargo:rerun-if-env-changed=TARGET");
    let target = std::env::var("TARGET").unwrap_or_default();
    let triple = match target.as_str() {
        "aarch64-linux-android" => Some("aarch64-linux-android"),
        "armv7-linux-androideabi" => Some("arm-linux-androideabi"),
        "x86_64-linux-android" => Some("x86_64-linux-android"),
        "i686-linux-android" => Some("i686-linux-android"),
        _ => None,
    };
    let Some(triple) = triple else { return };
    let Ok(ndk) = std::env::var("ANDROID_NDK_HOME") else { return };
    let lib = std::path::Path::new(&ndk)
        .join("toolchains")
        .join("llvm")
        .join("prebuilt")
        .join("windows-x86_64")
        .join("sysroot")
        .join("usr")
        .join("lib")
        .join(triple)
        .join("26");
    if lib.is_dir() {
        println!("cargo:rustc-link-search=native={}", lib.display());
    }
}
