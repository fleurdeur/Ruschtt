# LGPL files

FFamp's own code is under the Apache License 2.0 (`LICENSE`). The files listed here are not: they are based on FFmpeg's code,
which is licensed under the GNU Lesser General Public License, version 2.1 or later, and they stay under that licence
(`COPYING.LGPLv2.1`, FFmpeg's copy of it) as a separate LGPL part of FFamp. `docs/NOTICE.md` names, for each file, the FFmpeg
files it is based on and their copyright holders; those notices are kept as they are. A file whose origin is not certain is
listed too. When a file is rewritten from the specifications, it leaves this list.

## Based on FFmpeg (LGPL-2.1-or-later)

`src/read_common.cpp`, `src/tools_encode.cpp` and `src/tools_copy.cpp` are only partly based on FFmpeg (the functions named in
`docs/NOTICE.md`); the whole file is LGPL until that part is rewritten. `src/mdct.cpp` also contains a Bessel function under the
Boost Software License 1.0 and `src/hap_decode.cpp` DXT block formulas under the MIT licence; both texts are in `docs/NOTICE.md`.

- `src/wma_decode.cpp`
- `src/wma_common.cpp`
- `src/wma.h`
- `src/wma_tables.cpp`
- `src/mdct.cpp`
- `src/vlc.cpp`
- `src/wmapro_decode.cpp`
- `src/vc1.h`
- `src/vc1_tables.h`
- `src/vc1_tables.cpp`
- `src/vc1_header.cpp`
- `src/vc1_block.cpp`
- `src/vc1_pred.cpp`
- `src/vc1_mc.cpp`
- `src/vc1_filter.cpp`
- `src/vc1_dsp.cpp`
- `src/vc1_decode.cpp`
- `src/wmalossless_decode.cpp`
- `src/h263.h`
- `src/h263.cpp`
- `src/msmpeg4.cpp`
- `src/msmpeg4_tables.cpp`
- `src/intrax8.h`
- `src/intrax8.cpp`
- `src/wmavoice_decode.cpp`
- `src/wmavoice_tables.cpp`
- `src/wmavoice_dsp.cpp`
- `src/wmavoice.h`
- `src/wave_audio.cpp`
- `src/wav_read.cpp`
- `src/mp4_read.cpp`
- `src/tta_decode.cpp`
- `src/mkv_read.cpp`
- `src/alac_decode.cpp`
- `src/ac3_decode.cpp`
- `src/ac3_tables.h`
- `src/ac3_tables.cpp`
- `src/aac_decode.cpp`
- `src/aac_sbr.cpp`
- `src/aac_tables.cpp`
- `src/aac.h`
- `src/prores_decode.cpp`
- `src/dv_decode.cpp`
- `src/h263_decode.cpp`
- `src/raw_video.cpp`
- `src/qtrle_decode.cpp`
- `src/dnxhd_decode.cpp`
- `src/dnxhd_tables.h`
- `src/dnxhd_tables.cpp`
- `src/hap_decode.cpp`
- `src/utvideo_decode.cpp`
- `src/ffv1_decode.cpp`
- `src/resample.cpp`
- `src/dts_decode.cpp`
- `src/dts_tables.h`
- `src/dts_tables.cpp`
- `src/truehd_decode.cpp`
- `src/wavpack_decode.cpp`
- `src/avi_read.cpp`
- `src/cinepak_decode.cpp`
- `src/mp4_write.cpp`
- `src/mkv_write.cpp`
- `src/writers.h`
- `src/tools_encode.cpp`
- `src/tools_copy.cpp`
- `src/read_common.cpp`
- `tests/fixtures/wmapro/make.py`
- `tests/fixtures/wmalossless/make.py`
- `tests/fixtures/wmavoice/make.py`
- `tests/fixtures/sound/make.py`
- `tests/ac3_make.py`
- `src/h264/bit_depth_template.c`
- `src/h264/cabac.c`
- `src/h264/cabac.h`
- `src/h264/cabac_functions.h`
- `src/h264/copy_block.h`
- `src/h264/error_resilience.c`
- `src/h264/error_resilience.h`
- `src/h264/get_bits.h`
- `src/h264/golomb.c`
- `src/h264/golomb.h`
- `src/h264/h264.h`
- `src/h264/h2645_parse.c`
- `src/h264/h2645_parse.h`
- `src/h264/h2645_sei.c`
- `src/h264/h2645_sei.h`
- `src/h264/h2645_vui.c`
- `src/h264/h2645_vui.h`
- `src/h264/h2645data.c`
- `src/h264/h2645data.h`
- `src/h264/h264_cabac.c`
- `src/h264/h264_cavlc.c`
- `src/h264/h264_direct.c`
- `src/h264/h264_loopfilter.c`
- `src/h264/h264_mb.c`
- `src/h264/h264_mb_template.c`
- `src/h264/h264_mc_template.c`
- `src/h264/h264_mvpred.h`
- `src/h264/h264_parse.c`
- `src/h264/h264_parse.h`
- `src/h264/h264_picture.c`
- `src/h264/h264_ps.c`
- `src/h264/h264_ps.h`
- `src/h264/h264_refs.c`
- `src/h264/h264_sei.c`
- `src/h264/h264_sei.h`
- `src/h264/h264_slice.c`
- `src/h264/h264addpx_template.c`
- `src/h264/h264chroma.c`
- `src/h264/h264chroma.h`
- `src/h264/h264chroma_template.c`
- `src/h264/h264data.c`
- `src/h264/h264data.h`
- `src/h264/h264dec.c`
- `src/h264/h264dec.h`
- `src/h264/h264dsp.c`
- `src/h264/h264dsp.h`
- `src/h264/h264dsp_template.c`
- `src/h264/h264idct.c`
- `src/h264/h264idct.h`
- `src/h264/h264idct_template.c`
- `src/h264/h264pred.c`
- `src/h264/h264pred.h`
- `src/h264/h264pred_template.c`
- `src/h264/h264qpel.c`
- `src/h264/h264qpel.h`
- `src/h264/h264qpel_template.c`
- `src/h264/hpel_template.c`
- `src/h264/mathops.h`
- `src/h264/mathtables.c`
- `src/h264/mpegutils.h`
- `src/h264/pel_template.c`
- `src/h264/pixels.h`
- `src/h264/rectangle.h`
- `src/h264/rnd_avg.h`
- `src/h264/sei.h`
- `src/h264/startcode.c`
- `src/h264/startcode.h`
- `src/h264/videodsp.c`
- `src/h264/videodsp.h`
- `src/h264/videodsp_template.c`
- `src/h264/vlc.c`
- `src/h264/vlc.h`
- `src/h264/ffbase.h`
- `src/h264/ffbase.c`
- `src/h264/h264_ffamp.c`
- `src/h264/h264_threads.h`
- `src/h264/h274.c`
- `src/h264/h274.h`
- `src/h264/x86/asm.h`
- `src/h264/x86/cabac.h`
- `src/h264/x86/constants.c`
- `src/h264/x86/constants.h`
- `src/h264/x86/cpu.c`
- `src/h264/x86/cpu.h`
- `src/h264/x86/cpuid.asm`
- `src/h264/x86/fpel.asm`
- `src/h264/x86/fpel.h`
- `src/h264/x86/h264_cabac.c`
- `src/h264/x86/h264_chromamc.asm`
- `src/h264/x86/h264_chromamc_10bit.asm`
- `src/h264/x86/h264_deblock.asm`
- `src/h264/x86/h264_deblock_10bit.asm`
- `src/h264/x86/h264_idct.asm`
- `src/h264/x86/h264_idct_10bit.asm`
- `src/h264/x86/h264_intrapred.asm`
- `src/h264/x86/h264_intrapred_10bit.asm`
- `src/h264/x86/h264_intrapred_init.c`
- `src/h264/x86/h264_qpel.c`
- `src/h264/x86/h264_qpel_10bit.asm`
- `src/h264/x86/h264_qpel_8bit.asm`
- `src/h264/x86/h264_weight.asm`
- `src/h264/x86/h264_weight_10bit.asm`
- `src/h264/x86/h264chroma_init.c`
- `src/h264/x86/h264dsp_init.c`
- `src/h264/x86/mathops.h`
- `src/h264/x86/qpel.asm`
- `src/h264/x86/qpel.h`
- `src/h264/x86/videodsp.asm`
- `src/h264/x86/videodsp.h`
- `src/h264/x86/videodsp_init.c`
- `src/h264/x86/x86util.asm`
- `src/h264/x86/config.asm`
- `src/h264/aarch64/asm.S`
- `src/h264/aarch64/cabac.h`
- `src/h264/aarch64/cpu.h`
- `src/h264/aarch64/h264chroma_init_aarch64.c`
- `src/h264/aarch64/h264cmc_neon.S`
- `src/h264/aarch64/h264dsp_init_aarch64.c`
- `src/h264/aarch64/h264dsp_neon.S`
- `src/h264/aarch64/h264idct_neon.S`
- `src/h264/aarch64/h264pred_init.c`
- `src/h264/aarch64/h264pred_neon.S`
- `src/h264/aarch64/h264qpel_init_aarch64.c`
- `src/h264/aarch64/h264qpel_neon.S`
- `src/h264/aarch64/hpeldsp_neon.S`
- `src/h264/aarch64/neon.S`
- `src/h264/aarch64/videodsp.S`
- `src/h264/aarch64/videodsp_init.c`
- `src/h264/aarch64/config.h`
- `src/linux/vaapi_h264.cpp`
- `src/linux/vaapi_hevc.cpp`
- `src/linux/vaapi_vp9.cpp`
- `src/linux/vaapi_av1.cpp`

## Kept LGPL because their origin is not certain

Interfaces and helpers of the files above, written while porting them:

- `src/bits.h`
- `src/vlc.h`
- `src/mdct.h`
- `src/resample.h`
- `src/read_common.h`
- `src/audio_decode.cpp`
- `src/h264/ffamp_names.h`
- `src/h264/h264_ffamp.h`

## Not LGPL, under their own permissive licence

- `src/h264/x86/x86inc.asm`: from FFmpeg's `libavutil/x86/x86inc.asm`, Copyright (C) 2005-2024 x264 project, under the ISC
  licence; the notice is in `docs/NOTICE.md`.

## LGPL libraries FFamp links

`third_party/build_mac.sh`, `build_windows.sh` and `build_linux.sh` build these from their unchanged release archives, which
carry their licences and notices; no file of them is stored in this repository. FFamp's code that calls them is its own
(Apache-2.0).

- LAME 4.0 (`libmp3lame`): GNU Library General Public License, version 2 or later. Called by `src/opt/mp3_write.cpp`.
- mpg123 1.33.7 (`libmpg123`): GNU Lesser General Public License, version 2.1. Called by `src/opt/mpg123_decode.cpp`.
- libde265 1.1.3: GNU Lesser General Public License, version 3 or later. Called by `src/opt/de265_decode.cpp`.
