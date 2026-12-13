# MPEG-4 Part 2 video (FFamp's own decoder)

`openMpeg4Video(esds, width, height)` in `src/mpeg4v_decode.cpp` decodes MPEG-4 Part 2 (ISO/IEC 14496-2) Simple and
Advanced Simple Profile, the "DivX 4/5/6 and Xvid" format, on every platform: the desktop decoder
(`src/desktop/video_decode.cpp`), the Mac decoder (`src/mac/vt_decode.cpp`, ahead of VideoToolbox) and the Android software
path (`src/android/media_codec.cpp`). `name()` is `ffamp-mpeg4`.
It is plain C++20 with no system calls, so it builds for Android arm64 as is.

The shared core in `src/mpv.h` / `src/mpv.cpp` (IDCT, VLC tables, half- and quarter-sample motion compensation, frame
stores with edge padding) is written to be reused by the MPEG-1/2 decoder and by later H.263-family decoders.

## What it decodes

- VOS / VO / VOL / GOV / VOP headers, user data, custom and default quantiser matrices (H.263 and MPEG quantisation).
- I-, P-, B- and S(GMC)-VOPs, N-VOPs (not coded: the last reference picture is shown again).
- Intra DC/AC prediction, the three scans (zigzag, alternate horizontal, alternate vertical), escape modes 1 to 3.
- 1 and 4 motion vectors, unrestricted vectors, f_code 1 to 7, half- and quarter-sample interpolation, rounding control.
- B-VOPs: forward, backward, interpolated and direct mode (frame and field direct), the "skipped because the co-located
  macroblock was skipped" rule.
- GMC with 0 to 3 warping points and any warping accuracy (Xvid writes 3 points at 1/16 sample).
- Interlaced coding: field DCT, field motion vectors in P- and B-VOPs, alternate vertical scan.
- Video packets (resync markers), including header extension codes and packets that start at bit-less skipped
  macroblocks.
- The DivX packed bitstream: the AVI reader splits packed chunks (see `avi_read.cpp`); a packet that still holds two VOPs
  is decoded VOP by VOP.

Not decoded (the stream is refused or the picture is concealed): arbitrary shape, static sprites, scalability layers,
data partitioning and reversible VLC, short-header (H.263 baseline inside MPEG-4), complexity estimation headers,
NEWPRED, reduced resolution VOPs, sprite brightness change, more than 8 bits per sample.

## Output contract

Each `decode()` call gets one container packet with its presentation stamp. Every VOP in it is decoded at once and its
picture is handed to the sink with that stamp (decode order, no reordering delay); the callers key pictures by stamp. `drain()` has nothing left to give. `reset()` forgets the reference
pictures (used for seeking). Pictures are I420 8-bit, `width`/`height` from the VOL, chroma `(w+1)/2 x (h+1)/2`.

A damaged macroblock stops the video packet: the rest of it is copied from the previous reference picture (grey for an
intra VOP) and decoding goes on at the next resync marker. Every read is bounded; a broken stream gives a picture or a
clean `false`, never a crash.

## Choices where real encoders decide

The decoder follows what Xvid and FFmpeg's encoder put in their own reconstruction loops, measured with the Homebrew
Xvid library and the `ffmpeg` binary as black boxes (Xvid's own decode and `ffmpeg -idct xvid` agree bit for bit on all
Xvid test clips, so matching FFmpeg's logic means matching Xvid's):

- Reference pictures are padded from the macroblock-aligned edge (not from the visible size) for unrestricted vectors.
- MPEG quantisation: mismatch control on inter blocks only; intra blocks are not toggled (Xvid and FFmpeg's default).
- Quarter-sample field prediction filters the 16x8 field block as two 8x8 halves (mirroring at 8-sample edges); the
  chroma field vector is `x/2` and `y>>1` before the usual half-sample rounding.
- B-VOP field vectors keep two predictors per direction (top and bottom field, MPEG-2 style); a frame vector sets both.
- DivX 5.x quarter-sample chroma: user data `DivX<version>b<build>` (or `Build`) with build 1813 or lower makes the
  16x16 chroma vector use `(v>>1)|(v&1)` (version below 503) or `(v>>1)+{0,0,1,1,0,0,0,1}[v&7]` (503 and later) instead
  of `v/2`. An `XviD` user data string switches this off (Xvid writes a DivX string too in packed mode).

Known differences: FFmpeg-encoded interlaced streams with field motion (`-flags +ilme`) and B-frames contain direct-mode
macroblocks whose co-located macroblock is field predicted; FFmpeg derives those vectors differently from the standard
formula used here, so such macroblocks differ (Xvid never codes them). Pre-1.0 Xvid builds (user data `XviD0012` and
lower) had a quarter-sample filter bug that is not reproduced.

## Tables

- From ITU-T H.263 (2005) text in `/Volumes/KINGSTON/codecs55/specs/h263.txt`, extracted by script: TCOEF codewords
  (Table 16, also MPEG-4's inter table), MCBPC (Tables 7, 8), CBPY (Table 12), MVD (Table 14), zigzag (Figure 14),
  alternate scans (Figure I.2), 4MV chroma rounding (Table F.1).
- Typed from knowledge of ISO/IEC 14496-2: DC size codes, B macroblock type codes, sprite `dmv_length` codes, default
  MPEG quantiser matrices, the DC scaler and `intra_dc_vlc_thr` rules.
- MPEG-4's intra TCOEF table (B-16) uses H.263's codewords with its own (last, run, level) meaning. That meaning was
  measured: random intra blocks were encoded with `ffmpeg -c:v mpeg4`, decoded with `ffmpeg`, the coefficient levels were
  recovered with a forward DCT of the decoded pixels and paired with the codewords parsed from the bitstream. All 102
  entries were found with no conflicts and the result has exactly the maximum-level structure of the standard's LMAX
  table. LMAX/RMAX for escape modes 1 and 2 are computed from the tables at start-up.

## IDCT

Own separable integer IDCT (`mpv::idct`): even/odd decomposition, first pass with 15-bit cosine constants keeping 4
fractional bits, second pass with 13-bit constants, round to nearest. `ffamp idct1180` runs the IEEE 1180 procedure
(10 000 blocks for each of the six ranges); results: peak error 1, worst per-pixel MSE 0.015 (limit 0.06), overall MSE
0.012 (limit 0.02), worst per-pixel mean 0.0035 (limit 0.015), overall mean 0.00015 (limit 0.0015). DC-only blocks take
a shortcut that gives the same numbers as the full transform.

`FFAMP_EXACT_IDCT=1` swaps in a double-precision reference IDCT. It is only for tests: with it the decoder matches
`ffmpeg -idct faani` bit for bit except for rounding ties, which checks everything but the IDCT.

## Tests (`tests/suites/46_mpeg4.sh`)

Fixtures in `tests/fixtures/asp/` (`make.sh` rebuilds them): FFmpeg quarter-sample + 4MV + B in MP4/MKV/AVI and DivX
packed AVI, interlaced field DCT, field motion, custom and default MPEG matrices, video packets with B-VOPs; Xvid GMC,
interlaced + matrix, interlaced + quarter-sample (packed), GMC + interlaced + matrix.

- Picture checksums (integer decoder, same on every platform), packet tables, frame counts, random access against the
  straight decode, packed AVI timing, ten threads at once, leaks, damaged copies.
- Against `ffmpeg`: every picture at least 50 dB PSNR (the IDCTs differ; drift over 12- to 30-frame GOPs, measured 53.5
  to 66 dB, lowest on Xvid quarter-sample streams at quantiser 6); with `FFAMP_EXACT_IDCT=1` against `-idct faani` at
  least 50 dB (measured 81.9 dB and up on FFmpeg files, 56 dB on two Xvid files where ties fall the other way in whole
  DC-only blocks) and the DivX packed AVI and four more files bit-exact, random frames included.
- `ffamp idct1180` must pass.

## Speed

`ffamp bench <file> --mode sync`, 300 frames. Apple M-series Mac (arm64) against the Homebrew Xvid 1.3 build (no ARM
assembly), and an x86-64 Linux PC (WSL, GCC) against the Xvid 1.3 static library (with its x86 assembly). The new decoder is plain C++ without hand-written SIMD.

| file | Mac Xvid | Mac FFamp | x86-64 Xvid | x86-64 FFamp |
|---|---|---|---|---|
| 1280x720 ASP (FFmpeg, B-frames, 4 Mbit/s) | 1050 | 1554 | 1973 | 1096 |
| 1920x1080 ASP (FFmpeg, B-frames, 8 Mbit/s) | 428 | 720 | 595 | 466 |
| 1920x1080 ASP, quarter-sample + 4MV | 368 | 400 | 492 | 251 |
| 1920x1080 Xvid encode (B-frames, q4) | 230 | 354 to 405 | 366 | 260 |

Runs vary by about 10 % (other work on the machines). Every case is many times real time. On x86-64 Xvid's assembly keeps it 1.3 to 2 times ahead; NEON/SSE versions of the
quarter-sample filter, the IDCT and the averaging loops are the obvious next step if it ever matters.
