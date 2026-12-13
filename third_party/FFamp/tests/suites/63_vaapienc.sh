echo "== VA-API encoding on Linux: h264_vaapi and hevc_vaapi on the GPU, FFamp's own H.264 encoder as the fallback; ffmpeg is only the judge"
if [ "$SYSTEM" != Linux ]; then
    skip "VA-API encoding (Linux only)"
    return 0
fi
have_ffmpeg || { skip "VA-API encoding checks (they need ffmpeg as the judge)"; return 0; }
check "--software, FFAMP_NO_SYSTEM_ENCODER and FFAMP_NO_VAAPI keep H.264 on h264_ffamp" python3 vaapienc.py fallback
if ! $A encoders | grep -q "^h264_vaapi .* hardware"; then
    skip "h264_vaapi (no VA-API driver with a working H.264 encoder on this machine)"
else
    check "h264_vaapi: 720p, 1080p, odd 642x362 and 2160p decode in ffmpeg, exact size, IDR every --gop, bitrate within 10%, sane avcC, PSNR floor" python3 vaapienc.py h264
    check "h264_vaapi writes the asked colour tags into the VUI (BT.709, BT.2020 PQ, SMPTE 170M), limited range" python3 vaapienc.py colour264
fi
if ! $A encoders | grep -q "^hevc_vaapi .* hardware"; then
    skip "hevc_vaapi (no VA-API driver with a working HEVC encoder on this machine)"
else
    check "hevc_vaapi: the same sizes and checks with hvcC" python3 vaapienc.py hevc
    check "hevc_vaapi writes the asked colour tags into the VUI" python3 vaapienc.py colour265
fi
python3 vaapienc.py clean
