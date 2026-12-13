# MPEG-1 and MPEG-2 video (FFamp's own decoder)

`openMpegVideo(config, error)` in `src/mpeg12_decode.cpp` decodes MPEG-1 video (ISO/IEC 11172-2) and MPEG-2 video
(ISO/IEC 13818-2, ITU-T H.262) in the desktop decoder (Linux when VA-API cannot, Windows when Media Foundation cannot or
for 4:2:2). On the Mac it takes what VideoToolbox
refuses and the `--software` path. `name()` is `ffamp-mpeg2`. It shares the IDCT, VLC reader, half-sample motion
compensation and padded frame stores with the MPEG-4 Part 2 decoder (`src/mpv.h`, see `docs/MPEG4_VIDEO.md` for the
IDCT and its IEEE 1180 numbers).

## What it decodes

- Sequence, sequence extension, sequence display extension (colour description), quantiser matrix extension (luma and
  chroma matrices), GOP (closed GOP, broken link), picture header and picture coding extension.
- I-, P- and B-pictures, MPEG-1 full-pel vectors and constrained parameters streams, MPEG-1 oddification, MPEG-2
  mismatch control, linear and non-linear quantiser scale, intra DC precision 8 to 11 bits, intra VLC table one,
  alternate scan, concealment motion vectors.
- 4:2:0, 4:2:2 (XDCAM HD422, IMX) and 4:4:4 chroma; sizes up to 8192x8192 (larger is refused).
- Progressive and interlaced: frame pictures with frame or field prediction and frame or field DCT, field pictures (two
  fields woven into one frame; the second field of a P-frame can use the first), 16x8 prediction, dual prime.
- Skipped macroblocks (P: zero vector from the same-parity field; B: the vectors of the previous macroblock as a frame
  prediction from the motion vector predictors, which is what FFmpeg does), slices that start anywhere in a row,
  any number of slices per row, picture size changes inside the stream.

Not decoded: MPEG-1 D-pictures, scalable extensions (data partitioning, SNR/spatial/temporal scalability), MPEG-2 at more
than 8 bits.

## Output contract

One picture per frame, I420 / I422 / I444 8-bit at `horizontal_size x vertical_size`, handed out as soon as the frame is
decoded with the stamp of the sample its (first) picture came in; the caller keys pictures by stamp, so B-frame order needs
no help and `drain()` has nothing to give. `reset()` forgets the reference frames. B-pictures that lead an open GOP with no
earlier reference (a cut file, the first pictures after a jump) are handed out as the reference picture they lead to; in a
closed GOP they are decoded. A damaged slice ends where the error is found and its missing
macroblocks are copied from the previous reference picture (grey in an intra picture).

## Tables

H.262 was not available as text, so the VLC tables (macroblock address increment, macroblock types for I/P/B,
coded block pattern, motion code, DC size for luma and chroma, DCT coefficient tables zero and one) and the default intra
matrix and non-linear quantiser scale were typed from knowledge of the standard. Every one of them is exercised by the
tests below, where a wrong entry would break the parse and show as a large error.

## Tests (`tests/suites/60_videox.sh`, every system, `--software`)

FFmpeg-made streams: MPEG-1 with B-pictures, MPEG-2 progressive, open GOP with intra VLC table one and the non-linear
quantiser, interlaced top and bottom field first with field motion and alternate scan, colour description, 1080i at 15
Mbit/s, XDCAM-style 4:2:2 interlaced, IMX 4:2:2 intra with 10-bit DC, intra field pictures (top and bottom first),
a stream whose size changes, and a cut inside an open GOP.

- Against `ffmpeg`: every picture at least 50 dB (measured 62.2 to 65.7 dB; the IDCTs differ).
- With `FFAMP_EXACT_IDCT=1` against `ffmpeg -idct faani`: at least 85 dB, measured 94.9 dB and up; the only differences
  are single pixels where the two floating-point IDCTs round a tie differently. A 300-frame 1080i and a 300-frame 1080p
  stream (B-pictures, 15 Mbit/s) are bit-exact.
- Random frames equal the straight decode, damaged copies never crash. 3000 mutated elementary streams ran clean under
  AddressSanitizer and UndefinedBehaviorSanitizer.

Not verified against another decoder because no encoder at hand makes them: 4:4:4, dual prime, P- and B-field pictures
(D-pictures are refused).

## Speed

1920x1080, 300 frames, 15 Mbit/s with B-pictures, `ffamp bench --mode sync`. Apple M-series Mac against VideoToolbox, and
an x86-64 Linux PC (WSL, GCC) against the libmpeg2 0.5.1 static library (with its SSE2 IDCT and motion compensation):

| stream | Mac VideoToolbox | Mac FFamp | x86-64 libmpeg2 | x86-64 FFamp |
|---|---|---|---|---|
| 1080p MPEG-2 | 661 | 670 | 1069 | 403 |
| 1080i MPEG-2, field motion | 659 | 643 | 1002 | 402 |

FFamp's decoder is plain C++; libmpeg2's x86 assembly is about 2.6 times faster there, both far above real time.
