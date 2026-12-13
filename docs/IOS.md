# iOS build (unsigned IPA)

The app is Android-only today: Media3, Android JNI, Android Skia and Compose-Android
are used throughout. There is no Xcode project in this repository, so no IPA of
Schnitt can be produced yet.

## What exists

`.github/workflows/ios-unsigned.yml` - a macOS (macos-latest) GitHub Actions workflow
that builds an **unsigned IPA** for AltStore / SideStore / Sideloadly:

1. auto-discovers the Xcode workspace/project (outside `third_party/` and `experimental/`),
2. resolves the scheme (or takes it as an input),
3. `xcodebuild archive` with code signing fully disabled,
4. packages `Payload/*.app` into `Schnitt-unsigned.ipa` and uploads it as an artifact.

Trigger it with:

```
gh workflow run ios-unsigned.yml --repo fleurdeur/Schnitt
gh run list --repo fleurdeur/Schnitt --workflow ios-unsigned.yml
```

Until an Xcode project is added, the run stops at the discovery step with an
explicit error - there is nothing to compile.

## What the iOS port needs (before an IPA can be real)

- **UI**: Compose Multiplatform for iOS (the shared Kotlin UI) or a SwiftUI rewrite.
- **Media**: AVFoundation/VideoToolbox replacing Media3 for playback, decoding and export.
- **Platform layer**: `app.absentmotion.platform` is `expect/actual`-shaped; an iOS
  `actual` set is needed (files, URI handling, WebView, intents/share, TLS).
- **Engine**: the native C++ engine built for arm64 iOS with Metal (the Android build
  targets GLES/Vulkan). All Apple chips (A/M series) are arm64 - optimization is
  Metal shaders, `-O3`/LTO, and memory-mapped media rather than per-chip binaries.
- **Signing**: none needed for the unsigned workflow; AltStore re-signs on install.
  A Mac with Xcode is required only for local builds.

## Memory/performance notes for the port

- Hone's preview divisor strategy carries over: render preview at reduced scale,
  export at full quality.
- Use `mmap`-backed media and autorelease pools around decode loops (the native
  side already streams samples instead of loading whole files).
- Instruments (Allocations + Metal System Trace) on the oldest supported device
  (iOS 15.8.5-era hardware) is the acceptance gate, not the newest phone.
