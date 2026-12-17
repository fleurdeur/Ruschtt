# iOS build (unsigned IPA)

Ruschtt's iOS app lives in `ios/` and follows the upstream AbsentMotion
approach (see `ios/SPIKE.md`): a separate Gradle project that compiles the
shared Kotlin Multiplatform UI (Compose Multiplatform) for iOS with a
stand-in platform layer (`ios/src/standins`), syncs the desktop (PC)
platform layer where portable, and bridges the shared C++ engine through
`ios/native` (Graphite/Metal). The Swift shell in `ios/App` hosts the
Compose screen.

## Building

Everything is built by GitHub Actions (`.github/workflows/release.yml`):
the `ios` job builds Skia for `iphoneos` (arm64, Metal), builds the native
bridge, links the Compose framework and archives an **unsigned** IPA for
AltStore / SideStore / Sideloadly (they re-sign on install).

Locally (Mac required):

```
AM_SKIA_LIBS=$PWD/third_party/skia/out/ios-arm64 sh ios/build.sh iphoneos Release
```

`AM_UNSIGNED=1` forces unsigned builds even if a Signing.xcconfig exists.

Manual dispatch of the older standalone workflow also works:

```
gh workflow run ios-unsigned.yml --repo fleurdeur/Ruschtt
```

## Parity status

The shared Kotlin UI is compiled for iOS through the stand-ins; remaining
gaps are the iOS platform layer pieces the upstream spike left for its
phase 2 (native engine thread surface, export pipeline, camera, some
`external fun` bridges) plus Ruschtt-specific code added after the fork
that still needs stand-ins. Android-only features (Media3, Android JNI)
stay behind the shared `expect/actual` platform layer and are not
available on iOS. See `ios/SPIKE.md` for the upstream status and gaps.
