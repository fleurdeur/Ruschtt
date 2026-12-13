echo "== H.264 encoder: FFamp's own (src/avcenc), written from ITU-T H.264; ffmpeg is only the judge"
[ -x ../build/h264enc_bench ] || { skip "H.264 encoder checks (h264enc_bench is not built on this system)"; return 0; }
have_ffmpeg || { skip "H.264 encoder checks (they need ffmpeg as the judge)"; return 0; }
check "the encoder's own reconstruction equals ffmpeg's decode, frame by frame, for 34 streams (sizes 16x16 to 1280x720, odd crops, QP 0 to 51, rate control, 1 to 8 threads)" python3 h264enc/check.py ../build/h264enc_bench $O/h264enc_exact
check "the same input gives the same stream on every run, for 1, 2 and 8 threads" python3 h264enc/suite.py threads
check "average bitrate within 5% of the target for 2 s and 4 s clips (1 and 8 threads)" python3 h264enc/suite.py bitrate
check "ffamp encode --software puts an IDR exactly every --gop frames (30, 8 and 1)" python3 h264enc/suite.py keyframes
check "colour tags reach the VUI (BT.709, BT.2020 PQ, SMPTE 170M), limited range, High profile" python3 h264enc/suite.py colour
check "the 2 s VBV buffer at maxrate = bitrate never runs empty, also with a scene change every 10 frames" python3 h264enc/suite.py vbv
if on_mac; then
    check "VideoToolbox (ffamp decode) gives the same pictures as ffmpeg for a cropped stream" python3 h264enc/suite.py decoders
else
    check "the system or own decoder (ffamp decode) gives the same pictures as ffmpeg for a cropped stream" python3 h264enc/suite.py decoders
fi
check "PSNR-Y and SSIM at least those of x264 veryfast minus 1 dB / 0.01 with the same ABR and VBV, using no more bits" python3 h264enc/suite.py quality
mkdir -p $O/h264enc_fixes
check "encoder-names lists h264_ffamp, every listed video encoder works, and HEVC without a listed encoder fails cleanly" $A fixcheck encoder-names $O/h264enc_fixes fixtures
if [ "$SYSTEM" = Windows ]; then
    check "with the hardware encoder lookup failing (FFAMP_FAIL_HARDWARE_MFT) h264_mf is not listed: no software H.264 MFT stands in for the GPU's" eval "FFAMP_FAIL_HARDWARE_MFT=1 $A encoders > $O/mft_fail.txt && grep -q '^h264_ffamp ' $O/mft_fail.txt && ! grep -q '^h264_mf ' $O/mft_fail.txt"
    check "and hevc_mf, when a software HEVC MFT keeps it listed, is marked software, not hardware" eval "! grep -q '^hevc_mf .* hardware' $O/mft_fail.txt"
    check "and 640x360 H.264 then goes to FFamp's own encoder" eval "head -c 1036800 /dev/zero | FFAMP_FAIL_HARDWARE_MFT=1 $A encode $O/mft_fail.mp4 --video - --size 640x360 --frames 3 --codec h264 2>&1 | grep -q ' with ffamp-h264 '"
fi
