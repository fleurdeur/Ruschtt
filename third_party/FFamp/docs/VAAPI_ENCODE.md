# VA-API encoding on Linux (`src/linux/va_encode.cpp`)

Written from the libva headers (MIT) and ITU-T H.264 / H.265 only; FFmpeg's and GStreamer's VA-API code were not opened. Mesa's
VA frontend and d3d12 driver (MIT) were read to understand why the driver failed, nothing was taken from them.

## What is used when

`VideoEncoder::open` for H.264 and HEVC asks `openPlatformEncoder` first, which on Linux is `openVaapiEncoder`:

| Asked | VA-API works | VA-API refuses or fails at open |
|---|---|---|
| H.264 | `vaapi` (encoder name `h264_vaapi`) | FFamp's own encoder (`ffamp-h264`, `h264_ffamp`) |
| HEVC | `vaapi` (`hevc_vaapi`) | no HEVC encoder (x265 until the GPL removal lands) |
| `--software` / `EncodeSpec::software`, `FFAMP_NO_SYSTEM_ENCODER`, `FFAMP_NO_VAAPI` | not asked | as above |

`encoders()` lists `h264_vaapi` and `hevc_vaapi` (hardware) only when a probe encode works: once per process, at the first call, a
640x360 encoder is opened for each codec (the open runs the trial below). The first `encoders()` call costs about 0.3 s under WSL.
`encoderWorks` still makes its own trial. `ffamp encoders` prints the list; `ffamp encode` names the backend it used.

## How it works

- libva and libva-drm are loaded with `dlopen` by `src/linux/vaapi.cpp` (the decoder's loader; three more symbols:
  `vaGetConfigAttributes`, `vaPutImage`, `vaDeriveImage`). Nothing is linked.
- Profile: H.264 High, else Main, else Constrained Baseline; HEVC Main. Entrypoint `VAEntrypointEncSlice`, else `EncSliceLP`.
- Attributes read before the configuration: 4:2:0, rate control (VBR, else CBR; none = refuse), packed headers, maximum frame size,
  largest picture, and for HEVC the block sizes and coding tools the driver allows (largest CTB, smallest CB, transform sizes and
  depths; AMP, SAO, strong intra smoothing and cu_qp_delta when supported; TMVP, transform skip and sign hiding only when required).
- Coded size: width and height rounded up to 16 (H.264) or to the CTB (HEVC; the d3d12 driver writes reconstructed pictures of the
  CTB-aligned size and hangs the GPU when the surface is smaller). Odd widths or heights are refused (4:2:0 cropping is in steps of 2).
- Pictures: I420 from `VideoEncoder` is written as NV12 straight into the surface through `vaDeriveImage`; edges are repeated into
  the padding. If deriving is not possible, a `VAImage` plus `vaPutImage`. At open the upload is read back with `vaGetImage` and
  compared; the d3d12 driver's `vaPutImage` drops the luma plane (only chroma arrives), so it gets the derived image.
- Order: P pictures only, one reference (the d3d12 driver reports one L0 reference and no L1), IDR every `keyInterval` pictures,
  `pts = dts`. Two pictures are in flight (the upload and submission of picture n+1 overlap the encode of n), three reconstructed
  surfaces rotate.
- Rate control: `bits_per_second` = bitrate at 100 % (maxrate = bitrate), VBR where offered, frame skipping off, HRD buffer of 2 s
  (3/4 full at the start), frame rate from `EncodeSpec::fps` (N, N*1000/1001 or N/1000), and a largest frame of three average frames
  when the driver supports `VAConfigAttribMaxFrameSize`. Without that cap the d3d12/AMD encoder spends a whole second of bits on the
  first three pictures (+15 to +45 % over a 4 s clip).
- Headers: when the driver takes packed sequence and picture headers, FFamp sends its own SPS/PPS (H.264) or VPS/SPS/PPS (HEVC) at
  every IDR, and for HEVC its own slice headers when packed slices are offered; they carry the same values as the VA-API parameter
  buffers. Mesa parses them and the d3d12 driver writes its own parameter sets from what it parsed (seen for HEVC; it crashes in `vaEndPicture` on the first
  H.264 picture when no packed SPS gives it a level). Whatever the driver writes comes back in the first picture's coded buffer: the
  SPS is rewritten bit by bit up to the cropping (H.264) / conformance window (HEVC) and from there with FFamp's own cropping
  (from the coded size the driver chose), VUI colour (`spec.color`, limited range), timing and, for H.264, the bitstream restriction
  (no reordering); the rest of the driver's SPS is copied as it is. `avcC`/`hvcC` are built from that SPS and the driver's
  PPS (and VPS) with `buildAvcConfig`/`buildHevcConfig`. Parameter sets equal to those are dropped from the packets, so are access
  unit delimiters, SEI and filler data; anything else goes out with 4-byte lengths.
- Trial at open: six pictures (IDR and five P) of a gradient; the encoder is kept only if every picture comes back, the parameter
  sets are there and the rewritten SPS gives exactly the asked size. The real stream starts with a new IDR in the same context.
- Failure: `openVaapiEncoder` returns nullptr and `VA-API: <reason>`. A submission the driver refuses or a picture that is not done
  after 2 s marks that codec broken for the rest of the process (later opens refuse at once) and the context is not destroyed: after
  a failed encode the d3d12 driver's `vaDestroyContext` waits forever.

## Measured (Windows PC, WSL 2, AMD Radeon 780M through Mesa 25.2.8's d3d12 VA driver, libva 2.20)

`vainfo`: H.264 Constrained Baseline, Main and High, HEVC Main and Main 10 and AV1 Profile 0 with `VAEntrypointEncSlice` (VLD for
those plus VP9 0/2). Attributes: VBR, CBR, CQP and QVBR; packed headers 0x1f; one reference; largest picture 4096x4096 (H.264),
8192x4352 (HEVC); HEVC CTB 64 only, CB 8, TB 4 to 32.

Speed, raw I420 read from the WSL disk, `ffamp encode --no-reorder --gop 30`, including the open (trial):

| Clip | `vaapi` | `ffamp-h264` (software) |
|---|---|---|
| 1280x720 perlin, 120 pictures, 4 Mbit/s | 571 fps | 54 fps |
| 1920x1080 perlin, 300 pictures, 8 Mbit/s | 404 fps | 34 fps |
| 3840x2160 bars, 90 pictures, 25 Mbit/s | 162 fps | 20 fps |

Quality and rate (`tests/vaapienc.py h264`, PSNR-Y against the source, same bitrate for the software encoder):

| Clip | bitrate error | PSNR-Y `vaapi` | PSNR-Y `ffamp-h264` |
|---|---|---|---|
| 1280x720 perlin, 10 s, 4 Mbit/s, gop 30 | -2.0 % | 37.93 dB | 37.84 dB |
| 1920x1080 noisy bars, 8 s, 8 Mbit/s, gop 60 | -3.2 % | 33.02 dB | 33.12 dB |
| 642x362 mandelbrot (cropped), 10 s, 1.5 Mbit/s, gop 25 | -1.3 % | 34.74 dB | 35.04 dB |
| 3840x2160 bars, 2 s, 25 Mbit/s, gop 30 | -0.4 % | 44.58 dB | 44.09 dB |

Hard short clips miss the rate: 4 s of mandelbrot at 1 Mbit/s 720p comes out +18 %, 4 s of heavy noise at 4 Mbit/s +6 %; long
exports land within a few percent (1080p, 10 s, 6 Mbit/s, gop 250: -0.8 %).

HEVC on this driver: the IDR and the first two P pictures encode and decode, the third P picture after an IDR fails in
`vaEndPicture` (`VA_STATUS_ERROR_OPERATION_FAILED`; the driver's encoder object is lost and its `vaDestroyContext` hangs). It does not
depend on content, bitrate, rate-control mode (CQP too), DPB size in the SPS, the number or reuse of reconstructed surfaces, packed
slice headers, coding tools or picture order counts. The trial catches it, so `hevc_vaapi` is not listed there and HEVC exports
fall back as above. Not yet run on a native Linux driver (Intel iHD, AMD radeonsi), where the same code is expected to work.

## Tests

`tests/suites/63_vaapienc.sh` (Linux only; each part is skipped when the encoder is not listed) runs `tests/vaapienc.py`:
`fallback` (`--software`, `FFAMP_NO_SYSTEM_ENCODER`, `FFAMP_NO_VAAPI` give `ffamp-h264`), `h264`/`hevc` (the four clips above:
ffmpeg decodes without a message, packet count, exact size, IDR exactly every `--gop`, bitrate within 10 %, `avcC`/`hvcC` fields, no
reordering, PSNR-Y floor) and `colour264`/`colour265` (`--primaries/--transfer/--matrix` 1, 9/16/9 and 6/6/6 reach the VUI, read
from the raw stream so the `colr` box does not hide it).
