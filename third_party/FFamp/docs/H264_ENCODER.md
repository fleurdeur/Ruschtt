# FFamp's own H.264 encoder

`src/avcenc/` is an H.264 (AVC) software encoder written for FFamp from Recommendation ITU-T H.264 (V16, 06/2026). It is
FFamp's only software H.264 encoder, so that FFamp and AbsentMotion can ship under Apache-2.0. No code from x264,
FFmpeg, OpenH264, the JM reference software or any other codec project was read, copied or ported; ffmpeg and ffprobe are used only
as black-box judges in the tests.

## Where it is used

`VideoEncoder::open` (`src/desktop/video_encode.cpp` on Windows and Linux, `src/mac/vt_encode.cpp` on the Mac) tries, for H.264:

1. the system encoder (Media Foundation, VideoToolbox; VA-API where a build has it), unless `EncodeSpec::software` is set;
2. `openOwnH264` (this encoder, backend name `ffamp-h264`).

`encoders()` lists it as `h264_ffamp` (software) on every desktop system, behind the system encoder. `ffamp encode --software` and
`ffamp transcode --software` choose it directly.

## Stream

- High profile (`profile_idc` 100), 8-bit 4:2:0, progressive frames, one slice per picture, CABAC, adaptive 4x4/8x8 transform,
  flat scaling lists, deblocking with zero offsets.
- IDR every `keyInterval` frames exactly (`idr_pic_id` alternates), P pictures in between, each referencing the picture before it
  (one reference frame, sliding window). `pic_order_cnt_type` 2, `frame_num` 4 bits. No B pictures yet: `reorder` is accepted and
  ignored, the stream never reorders (VUI `max_num_reorder_frames` 0, `max_dec_frame_buffering` 1).
- Sizes: every even width and height from 16 to 8192; sizes that are not a multiple of 16 are padded by repeating the last column and
  row and cropped in the SPS (crop units of 2).
- VUI: colour description from `EncodeSpec::color` (BT.709 when unknown), limited range, timing from the frame rate,
  `bitstream_restriction` with the reorder and buffering limits.
- Level: the lowest level whose frame size, macroblock rate, DPB size, `MaxBR` and `MaxCPB` (High: x1250) fit the size, frame rate,
  bitrate and the 2 x bitrate buffer; vertical motion vectors respect `MaxVmvR`.
- `avcC` holds the single SPS and PPS (built by `buildAvcConfig`); packets are one access unit with 4-byte NAL lengths, `pts` = `dts`
  = the caller's time stamp (variable frame rates are fine), `sync` on IDR.

## Spec tables

`tools/h264_spec_tables.py` reads the ITU-T PDF (`pdftotext -bbox` and `-layout`) and writes `src/avcenc/tables.cpp`: the CABAC
context initialisation values (Tables 9-12 to 9-24), `rangeTabLPS` (9-44), the state transitions (9-45), the 8x8 significance and
last context increments (9-43), the deblocking alpha, beta and tC0 tables (8-16, 8-17), the chroma QP mapping (8-15) and the zig-zag
scans (8-13, 8-14). The script checks that every needed entry was found.

## Coding tools and decisions

- Intra: I16x16 (4 modes), I4x4 and I8x8 (9 modes each, with the 8x8 reference filter), chroma (4 modes). Block modes are chosen
  by SATD plus mode cost, block by block, on the reconstructed neighbours.
- Inter: P_L0_16x16, 16x8, 8x16 and P_8x8 with 8x8 sub-blocks, P_Skip. Motion search: integer search seeded by the median predictor,
  the skip vector, the left, top and top-right vectors and the co-located vector of the previous picture; hexagon search, a final
  square step, then half- and quarter-sample refinement with SATD and motion vector cost. Partitions below 16x16 are tried when the
  16x16 cost is high. Transform size for inter blocks: 8x8 when SA8D beats 4x4 SATD.
- Early skip: when the skip vector's prediction quantises to zero in every luma and chroma block, the macroblock is P_Skip at once.
- Rate-distortion choice: the best inter candidate, P_Skip and the best one or two intra candidates are coded in full and compared
  by SSD + lambda x bits, the bits counted with the slice's current CABAC context states (lambda = 0.85 x 2^((QP - 12) / 3)).
- Quantisation: dead zone (1/3 of a step for intra, 1/6 for inter), and inter 8x8 blocks or macroblocks holding only a few isolated
  +-1 levels are zeroed (lone coefficients cost more than they give).
- Reconstruction follows clause 8.5 exactly (inverse transforms, DC transforms, scaling, rounding), so the encoder's pictures equal
  any conforming decoder's.

## Rate control (ABR with a VBV cap)

- Look-ahead: each input picture is shrunk to half size and given an intra cost (SATD of DC, H, V predictions) and an inter cost
  (small search against the previous picture) per macroblock. The look-ahead holds about one second of pictures (at most 40, at most
  16 above 2.5 megapixels).
- Macroblock tree: the inter costs and vectors of the look-ahead pictures carry how much of each macroblock later pictures reuse;
  macroblocks that are reused a lot get a lower QP (up to 15 lower, strength 2).
- Frame QP: for the window of look-ahead pictures the controller finds the scale that spends `bitrate x window length` minus the
  error so far, with per-type (I, P) models bits = c x complexity / qscale^p fitted to the last pictures; I pictures get qscale / 1.4.
  The first 6 pictures are coded one after another so the models are measured before threads start; after that P QPs move at most
  2 per picture.
- VBV: maxrate = bitrate, buffer = 2 x bitrate, starting 90 % full. The controller keeps the planned buffer above 20 % over the
  window, raises the QP of a picture that would take the buffer below 15 %, and inside a picture raises the QP row by row when the
  picture runs over its plan or its share of the buffer.
- Measured: the average bitrate is within +-5 % of the target for 2-second and 4-second clips (`tests/h264enc/suite.py bitrate`) and
  the buffer never ran empty in the tests, also with a scene change every 10 pictures. Pictures that are too simple to use the bitrate
  even at QP 4 stay below it.

## Threads

Frame threads: up to `encoderThreads()` pictures are coded at the same time (at most 16, 8 above 2.5 megapixels, fewer for short
pictures). A picture codes macroblock row r once the picture it refers to has finished, deblocked, padded and interpolated the rows
its motion vectors can reach: vertical vectors are limited to 48 samples with up to 4 threads and 24 above. Rate control decides a
picture's QP only from pictures that finished at least `threads` pictures earlier, so the output is the same on every run for a given
thread count (the 4-thread and 8-thread streams differ from each other, each is repeatable). With the same thread count the arm64
and x86-64 builds give the same bytes.

## SIMD

`Kernels` in `avcenc.h` holds SAD, SATD (4x4 Hadamard), SA8D (8x8 Hadamard), SSD, the half-sample planes (6-tap, rounding and
clipping as clause 8.4.2.2.1), quarter-sample averaging and quantisation. `dsp.cpp` has the portable versions, `dsp_neon.cpp` NEON
(arm64: Mac, Linux, Android) and `dsp_x86.cpp` SSE2 with AVX2 SATD chosen at run time (CPUID and XGETBV). All give the same results
as the portable code. CABAC, intra prediction and deblocking are still scalar C++.

## Files

    src/avcenc/avcenc.h        planes, frames, CABAC engine, kernels, the Encoder class
    src/avcenc/stream.cpp      CABAC engine (byte output with carry), bit cost table, bit writer, NAL escaping
    src/avcenc/macroblock.cpp  neighbours, motion vector prediction, macroblock syntax (real and bit-counting CABAC)
    src/avcenc/analyse.cpp     mode decision, motion search, transform, quantisation and reconstruction of one macroblock
    src/avcenc/dsp*.cpp        intra prediction, transforms, interpolation, kernels (portable, NEON, x86)
    src/avcenc/deblock.cpp     deblocking filter (clause 8.7)
    src/avcenc/lookahead.cpp   half-size analysis and the macroblock tree
    src/avcenc/encoder.cpp     SPS/PPS/VUI, slices, rate control, frame threads, the public Encoder
    src/avcenc/soft_encoder.cpp  openOwnH264 (the SoftEncoder FFamp calls)
    src/avcenc/tables.cpp      generated by tools/h264_spec_tables.py
    tests/h264enc/             bench program, exactness, suite and quality scripts
    tests/suites/55_h264enc.sh the test suite

## Tests

`tests/suites/55_h264enc.sh` (run with `ONLY=55_h264enc ./run.sh`):

- the encoder's reconstruction equals ffmpeg's decode, frame by frame, for 34 streams: sizes from 16x16 to 1280x720 including
  32x18, 200x120 and 642x362 (cropped), QP 0 to 51, rate control with 1 to 8 threads, key frame intervals 1 to 30;
- the same stream on every run for 1, 2 and 8 threads;
- bitrate within 5 % for 2 s and 4 s clips;
- IDR exactly every `--gop` pictures (30, 8, 1) through `ffamp encode --software`;
- colour tags (BT.709, BT.2020 PQ, SMPTE 170M), limited range, High profile, read back by ffprobe;
- the VBV buffer never runs empty, also with scene changes;
- VideoToolbox on the Mac (`ffamp decode`) gives the same pictures as ffmpeg;
- PSNR-Y and SSIM at least x264 veryfast's minus 1 dB / 0.01 with the same ABR/VBV settings and no more bits;
- `fixcheck encoder-names`: `h264_ffamp` is listed and works.

`tests/h264enc/quality.py` makes the comparison tables below.

## Quality and speed against x264 veryfast

Both encoders: ABR at the target, maxrate = target, buffer = 2 x target, key frame every 30 pictures, High profile, no B pictures;
x264 is `ffmpeg -c:v libx264 -preset veryfast -bf 0` (ffmpeg 8, x264 core 165). 120 pictures (4 s at 30 fps) per clip. PSNR-Y and
SSIM (Y) from ffmpeg's filters on the decoded pictures. No camera recordings were available (the fixtures only hold 2- and 3-picture DV clips), so the camera-like clip is Perlin noise with a slow pan and temporal grain; `test-video.mp4` is
AbsentMotion's motion-graphics test clip. Speeds in this table are wall-clock frames per second on an arm64 Mac with 9 threads for ours
and x264's default threads, both reading raw YUV from disk.

| Clip | Size | Ours kbit/s | Ours PSNR-Y | Ours SSIM | Ours fps | x264 kbit/s | x264 PSNR-Y | x264 SSIM | x264 fps |
|---|---|---|---|---|---|---|---|---|---|
| testsrc2 | 1280x720 | 464 | 34.91 | 0.9646 | 506 | 579 | 33.70 | 0.9559 | 1157 |
| testsrc2 | 1280x720 | 976 | 37.48 | 0.9766 | 411 | 1188 | 37.86 | 0.9787 | 1161 |
| testsrc2 | 1280x720 | 2009 | 40.27 | 0.9860 | 379 | 2371 | 41.19 | 0.9897 | 1083 |
| testsrc2 + noise | 1280x720 | 1997 | 35.54 | 0.8339 | 362 | 2209 | 35.52 | 0.8329 | 937 |
| testsrc2 + noise | 1280x720 | 4005 | 36.89 | 0.8431 | 274 | 4400 | 35.97 | 0.8352 | 751 |
| testsrc2 + noise | 1280x720 | 8035 | 37.22 | 0.8450 | 116 | 9144 | 36.59 | 0.8481 | 545 |
| mandelbrot | 1280x720 | 980 | 32.09 | 0.9528 | 259 | 1200 | 32.27 | 0.9554 | 873 |
| mandelbrot | 1280x720 | 1981 | 34.29 | 0.9689 | 258 | 2397 | 34.67 | 0.9725 | 400 |
| mandelbrot | 1280x720 | 3986 | 37.60 | 0.9825 | 230 | 4775 | 38.09 | 0.9850 | 779 |
| life | 1280x720 | 1010 | 14.50 | 0.3194 | 114 | 991 | 14.56 | 0.2864 | 875 |
| life | 1280x720 | 1957 | 14.95 | 0.3954 | 107 | 2102 | 14.97 | 0.3796 | 791 |
| life | 1280x720 | 4019 | 15.70 | 0.5113 | 97 | 4147 | 15.60 | 0.4772 | 628 |
| perlin + pan + grain | 1280x720 | 494 | 36.39 | 0.8449 | 267 | 451 | 35.84 | 0.8409 | 732 |
| perlin + pan + grain | 1280x720 | 1005 | 37.29 | 0.8525 | 120 | 969 | 36.90 | 0.8503 | 675 |
| perlin + pan + grain | 1280x720 | 1975 | 37.62 | 0.8567 | 118 | 2141 | 37.59 | 0.8573 | 557 |
| test-video.mp4 | 1280x720 | 95 | 41.85 | 0.9949 | 201 | 104 | 30.12 | 0.9677 | 891 |
| test-video.mp4 | 1280x720 | 187 | 49.21 | 0.9995 | 215 | 176 | 45.42 | 0.9976 | 794 |
| test-video.mp4 | 1280x720 | 345 | 54.97 | 0.9999 | 188 | 396 | 49.90 | 0.9992 | 783 |
| testsrc2 | 1920x1080 | 960 | 35.71 | 0.9685 | 220 | 1163 | 35.74 | 0.9705 | 558 |
| testsrc2 | 1920x1080 | 1991 | 38.05 | 0.9777 | 200 | 2307 | 38.65 | 0.9812 | 566 |
| testsrc2 | 1920x1080 | 4090 | 40.64 | 0.9865 | 174 | 4619 | 41.58 | 0.9903 | 522 |
| testsrc2 + noise | 1920x1080 | 3987 | 35.61 | 0.8299 | 167 | 4465 | 35.52 | 0.8280 | 408 |
| testsrc2 + noise | 1920x1080 | 7960 | 36.85 | 0.8386 | 136 | 8828 | 35.94 | 0.8278 | 339 |
| testsrc2 + noise | 1920x1080 | 16079 | 37.17 | 0.8399 | 51 | 18226 | 36.54 | 0.8418 | 253 |
| mandelbrot | 1920x1080 | 1950 | 32.76 | 0.9598 | 130 | 2407 | 32.82 | 0.9609 | 456 |
| mandelbrot | 1920x1080 | 3943 | 34.95 | 0.9735 | 125 | 4760 | 35.29 | 0.9763 | 423 |
| mandelbrot | 1920x1080 | 7976 | 38.37 | 0.9852 | 114 | 9527 | 38.84 | 0.9874 | 395 |
| life | 1920x1080 | 2030 | 14.48 | 0.3069 | 55 | 1771 | 14.48 | 0.2632 | 398 |
| life | 1920x1080 | 3958 | 14.89 | 0.3911 | 49 | 4200 | 14.89 | 0.3644 | 334 |
| life | 1920x1080 | 7912 | 15.56 | 0.4915 | 46 | 8284 | 15.47 | 0.4580 | 304 |
| perlin + pan + grain | 1920x1080 | 984 | 36.80 | 0.8515 | 136 | 904 | 35.55 | 0.8464 | 398 |
| perlin + pan + grain | 1920x1080 | 1994 | 37.61 | 0.8566 | 94 | 1819 | 37.35 | 0.8545 | 354 |
| perlin + pan + grain | 1920x1080 | 4030 | 37.88 | 0.8594 | 60 | 3785 | 37.85 | 0.8593 | 325 |
| test-video.mp4 | 1920x1080 | 191 | 45.00 | 0.9957 | 120 | 202 | 37.58 | 0.9844 | 510 |
| test-video.mp4 | 1920x1080 | 372 | 52.06 | 0.9988 | 112 | 339 | 46.47 | 0.9963 | 447 |
| test-video.mp4 | 1920x1080 | 728 | 58.65 | 0.9997 | 103 | 795 | 49.99 | 0.9979 | 436 |

The targets were 0.5/1/2, 2/4/8, 1/2/4, 1/2/4, 0.5/1/2, 0.1/0.2/0.4 Mbit/s at 720p and twice that at 1080p. Our encoder lands within
a few per cent of the target; x264 overshoots by 10 to 25 % on these 4-second clips, which helps its PSNR at the same target. At the
same achieved bitrate (BD-rate over the three points, PSNR-Y; negative = ours needs fewer bits):

| Clip | 720p | 1080p |
|---|---|---|
| testsrc2 | -13.0 % | -1.1 % |
| testsrc2 + noise | about -60 % (curves flatten, indicative only) | about -63 % (indicative only) |
| mandelbrot | -9.4 % | -10.3 % |
| life | -5.2 % | -5.5 % |
| perlin + pan + grain | -31.7 % | -22.8 % |
| test-video.mp4 | -30.5 % | -44.3 % |

So on these clips the encoder is at least on par with x264 veryfast without B pictures; it is clearly ahead on grain and on flat
motion graphics (where its rate control spends the bits better) and slightly behind at matched rates on testsrc2 at 1080p.
Three-point BD-rates on synthetic clips are rough; the per-point numbers above are the reliable part. No camera footage was tested.

Speed (raw YUV in, ABR, key frame every 30, testsrc2 + noise, 240 pictures, 90 at 4K). With the same thread count both machines
write the same bytes.

| Machine | Size | Bitrate | Ours, 1 thread | Ours, 4 threads | Ours, all threads | x264 veryfast |
|---|---|---|---|---|---|---|
| arm64 Mac | 1280x720 | 4 Mbit/s | 62 fps | 192 fps | 237 fps (9 threads) | 755 fps |
| arm64 Mac | 1920x1080 | 8 Mbit/s | 28 fps | 93 fps | 114 fps (9) | 388 fps |
| arm64 Mac | 3840x2160 | 25 Mbit/s | 8 fps | 23 fps | 34 fps (8) | 84 fps |
| x86-64 PC (16 threads), Linux under WSL2, clang | 1280x720 | 4 Mbit/s | 38 fps | 123 fps | 171 fps (15 threads) | 509 fps (Windows ffmpeg) |
| x86-64 PC | 1920x1080 | 8 Mbit/s | 18 fps | 60 fps | 79 fps (15) | 305 fps |
| x86-64 PC | 3840x2160 | 25 Mbit/s | 5 fps | 15 fps | 22 fps (8) | 73 fps |

1080p30 runs in real time on 4 threads on both machines and 1080p60 on the PC. x264 veryfast is still 3 to 4 times faster: its
CABAC, intra prediction, deblocking and transforms are hand-written assembly and it searches less (no partitions below 16x16, no
rate-distortion choice); here CABAC bit counting for the rate-distortion choice, the scalar intra prediction and deblocking, and the
motion search take most of the time.

## Not done yet

- B pictures (`reorder` is ignored): planned as one non-reference B picture between P pictures with spatial direct and B_Skip.
- More than one reference picture, weighted prediction, adaptive quantisation by variance, scene-cut key frames, interlaced coding,
  CAVLC (Baseline/Main for old players), 10-bit and 4:2:2/4:4:4.
- SIMD for CABAC-adjacent work, intra prediction, deblocking, transforms and chroma interpolation.
