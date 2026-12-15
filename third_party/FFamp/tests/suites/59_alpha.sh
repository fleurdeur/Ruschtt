echo "== alpha: ProRes 4444 and VP9 with transparency from our own writers"
AO=$O/alpha
FC="python3 formats_check.py"
mkdir -p $AO
alpha_mode() { "$FFPROBE" -v error -show_streams "$1" | grep -q "TAG:alpha_mode=1"; }
av_frames_video() { ../build/avcheck "$1" | grep -q "playable 1 .* video_frames $2 "; }
four_four() { [ "$("$FFPROBE" -v error -select_streams v -show_entries stream=codec_name,profile,pix_fmt -of csv=p=0 "$1")" = "prores,4444,yuva444p12le" ]; }
check "ProRes 4444 with alpha encodes" $A alphaencode $AO/clear.mov --size 160x120 --frames 30
check "ProRes 4444 with alpha at an odd size encodes" $A alphaencode $AO/odd.mov --size 150x94 --frames 3
check "ProRes 4444 alpha keeps its ramp through our decoder" $FC veil $AO/clear.mov 160 120
check "ProRes 4444 at an odd size decodes with its alpha" [ "$($A decode $AO/odd.mov --bgra | wc -c | tr -d ' ')" = $((150 * 94 * 4 * 3)) ]
check "ProRes 4444 opens in AVFoundation with every frame" av_frames_video $AO/clear.mov 30
if have_ffmpeg; then
    check "ProRes 4444 is clean in FFmpeg" clean $AO/clear.mov
    check "ProRes 4444 is a 4444 stream with alpha for FFmpeg" four_four $AO/clear.mov
    check "ProRes 4444 colour and alpha come back here and in FFmpeg" $FC roundtrip $AO/clear.mov 160 120 30 2
else skip "ProRes 4444 against FFmpeg"; fi
if have_ffmpeg && $A encoders | grep -q libvpx-vp9; then
    check "VP9 with alpha encodes into WebM" $A alphaencode $AO/clear.webm --size 160x120 --frames 30
    check "WebM marks the alpha track" alpha_mode $AO/clear.webm
    check "WebM alpha stream is read back from the block additions" $FC veil $AO/clear.webm 160 120 -c:v libvpx-vp9
    check "WebM colour and alpha come back here and in FFmpeg" $FC roundtrip $AO/clear.webm 160 120 30 8 -c:v libvpx-vp9
    check "WebM is clean in FFmpeg" clean $AO/clear.webm
else skip "VP9 with alpha (needs libvpx and FFmpeg)"; fi
