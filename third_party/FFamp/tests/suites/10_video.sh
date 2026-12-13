echo "== fixtures: decode, transcode and remux without FFmpeg"
FX=fixtures/video
fixture_decode() { [ "$($A decode "$FX/$1" | md5)" = "$(grep " $1\$" $FX/decoded.md5 | cut -d' ' -f1)" ]; }
for f in h264_270p.mp4 hevc_270p.mp4; do
    check "decode $f matches the checked checksum" fixture_decode $f
    $A transcode $FX/$f $O/fx_transcode_$f --codec hevc --bitrate 1000000 2> /dev/null
    check "transcode $f opens in AVFoundation" ../build/avcheck $O/fx_transcode_$f
    $A remux $FX/$f $O/fx_remux_$f
    check "remux $f opens in AVFoundation" ../build/avcheck $O/fx_remux_$f
    check "remux $f decodes to the same frames" [ "$($A decode $O/fx_remux_$f | md5)" = "$($A decode $FX/$f | md5)" ]
done
have_ffmpeg || return 0
echo "== decode: every frame against ffmpeg"
for f in h264_720.mp4 hevc_720.mp4 frag_h264.mp4 hevc_720.mov h264_1080_60s.mp4 hevc_1080_60s.mp4; do check "decode $f" python3 compare.py decode $O/$f; done

echo "== seek: 50 random frames against ffmpeg"
for f in h264_720.mp4 hevc_720.mp4 h264_1080_60s.mp4 hevc_1080_60s.mp4; do check "seek $f" python3 compare.py seek $O/$f 50 7; done
if [ "$SYSTEM" = Windows ]; then
    for f in h264_720.mp4 h264_1080_60s.mp4; do
        check "decode $f with FFamp's own decoder first (FFAMP_OWN_H264)" env FFAMP_OWN_H264=1 python3 compare.py decode $O/$f
        check "seek $f with FFamp's own decoder first (FFAMP_OWN_H264)" env FFAMP_OWN_H264=1 python3 compare.py seek $O/$f 50 7
    done
fi
if ! on_mac; then
    for f in h264_720.mp4 hevc_720.mp4; do
        check "decode $f with the system decoder failing at sample 40 (FFAMP_FAIL_SYSTEM_VIDEO): the software decoder takes over" env FFAMP_FAIL_SYSTEM_VIDEO=40 python3 compare.py decode $O/$f
        check "seek $f with the system decoder failing at sample 40 (FFAMP_FAIL_SYSTEM_VIDEO)" env FFAMP_FAIL_SYSTEM_VIDEO=40 python3 compare.py seek $O/$f 50 7
    done
fi
python3 compare.py cliseek $O/h264_1080_60s.mp4 20 7
python3 compare.py cliseek $O/hevc_1080_60s.mp4 20 7

echo "== encode: VideoToolbox + AAC into our MP4"
for c in h264 $HEVC; do
    $A encode $O/enc_$c.mp4 --video $O/raw_1080.yuv --size 1920x1080 --fps 30 --codec $c --bitrate 8000000 --audio $O/pcm.raw
    check "enc_$c.mp4 has no ffprobe or decode errors" clean $O/enc_$c.mp4
    check "enc_$c.mp4 opens in AVFoundation (QuickTime's engine)" ../build/avcheck $O/enc_$c.mp4
    check "enc_$c.mp4 audio matches the source" python3 compare.py audio $O/enc_$c.mp4 $O/pcm.raw 48000 2
    check "enc_$c.mp4 has 300 frames" [ "$("$FFPROBE" -v error -select_streams v:0 -count_frames -show_entries stream=nb_read_frames -of csv=p=0 $O/enc_$c.mp4 | tr -d ,)" = 300 ]
done

echo "== Matroska: our writer, Opus through libopus when it is installed"
if $A encode $O/enc_opus.mkv --video $O/raw_1080.yuv --size 1920x1080 --fps 30 --codec h264 --bitrate 8000000 --audio $O/pcm.raw --acodec opus 2> /dev/null; then
    check "enc_opus.mkv has no ffprobe or decode errors" clean $O/enc_opus.mkv
    check "enc_opus.mkv audio matches the source" python3 compare.py audio $O/enc_opus.mkv $O/pcm.raw 48000 2
    check "enc_opus.mkv seeks to an exact frame" python3 compare.py fileseek $O/enc_opus.mkv 225
else
    echo "SKIP  Opus (libopus not found when building)"
fi
$A encode $O/enc_aac.mkv --video $O/raw_1080.yuv --size 1920x1080 --fps 30 --codec ${HEVC:-h264} --bitrate 6000000 --audio $O/pcm.raw
check "enc_aac.mkv has no ffprobe or decode errors" clean $O/enc_aac.mkv
check "enc_aac.mkv audio matches the source" python3 compare.py audio $O/enc_aac.mkv $O/pcm.raw 48000 2
check "enc_aac.mkv seeks to an exact frame" python3 compare.py fileseek $O/enc_aac.mkv 225

echo "== stream copy and compress"
for f in h264_720 hevc_720; do
    $A remux $O/$f.mp4 $O/remux_$f.mp4
    check "remux $f keeps every packet" same_packets $O/$f.mp4 $O/remux_$f.mp4
    check "remux $f opens in AVFoundation" ../build/avcheck $O/remux_$f.mp4
done
$A remux $O/frag_h264.mp4 $O/remux_frag.mp4
check "fragmented MP4 turned into a plain MP4" clean $O/remux_frag.mp4
$A transcode $O/h264_720.mp4 $O/compress.mp4 --codec ${HEVC:-h264} --bitrate 2000000
check "compress output is clean" clean $O/compress.mp4
check "compress output opens in AVFoundation" ../build/avcheck $O/compress.mp4

if have_ffmpeg; then
    $F -f lavfi -i "testsrc2=s=640x360:r=30,noise=alls=12:allf=t" -t 3 -pix_fmt yuv420p -f rawvideo $O/busy.yuv
    for c in h264 $HEVC; do
        $A encode $O/rate_$c.mp4 --video $O/busy.yuv --size 640x360 --fps 30 --codec $c --bitrate 500000 > /dev/null 2>&1
        if [ "$SYSTEM" = Windows ]; then skip "$c at 500 kbit/s on busy pictures (Media Foundation's encoder keeps its own rate control: 660 kbit/s for H.264, 616 for HEVC on the test PC)"; else check "$c at 500 kbit/s on busy pictures stays within 15 % of the rate (system encoder, data-rate limit)" eval "r=\$($FFPROBE -v error -select_streams v -show_entries stream=bit_rate -of csv=p=0 $O/rate_$c.mp4 | tr -d '\r'); [ \$r -ge 425000 ] && [ \$r -le 575000 ]"; fi
    done
    [ -z "$HEVC" ] && check "hevc where the system has no HEVC encoder (none listed) fails cleanly" fails_saying 'this system has no HEVC encoder' $A encode $O/rate_hevc.mp4 --video $O/busy.yuv --size 640x360 --fps 30 --codec hevc --bitrate 500000
    $A encode $O/soft_h264.mp4 --video $O/busy.yuv --size 640x360 --fps 30 --codec h264 --bitrate 1500000 --software > /dev/null 2>&1
    check "h264 through the software encoder (FFamp's own H.264 encoder) when asked: 90 frames that decode cleanly" eval "[ \"\$($FFPROBE -v error -count_frames -select_streams v -show_entries stream=codec_name,nb_read_frames -of csv=p=0 $O/soft_h264.mp4 | tr -d '\r')\" = 'h264,90' ] && clean $O/soft_h264.mp4"
    check "hevc through the software encoder is refused (FFamp has no software HEVC encoder)" fails_saying 'no software encoder for this codec' $A encode $O/soft_hevc.mp4 --video $O/busy.yuv --size 640x360 --fps 30 --codec hevc --bitrate 1500000 --software
    $A encode $O/rate_vp9.webm --video $O/busy.yuv --size 640x360 --fps 30 --codec vp9 --bitrate 500000 > /dev/null 2>&1
    if $F -f rawvideo -pix_fmt yuv420p -s 640x360 -r 30 -i $O/busy.yuv -c:v libvpx-vp9 -deadline realtime -cpu-used 8 -row-mt 1 -b:v 500000 -minrate 500000 -maxrate 500000 -bufsize 500000 -g 30 $O/rate_vp9_ffmpeg.webm 2> /dev/null; then
        check "vp9 at 500 kbit/s on busy pictures is within 10 % of the size of FFmpeg's constant-rate VP9 (the app's FFmpeg command)" eval "a=\$(stat -f %z $O/rate_vp9.webm); b=\$(stat -f %z $O/rate_vp9_ffmpeg.webm); [ \$((a * 10)) -ge \$((b * 9)) ] && [ \$((a * 10)) -le \$((b * 11)) ]"
    else
        skip "vp9 rate against FFmpeg (this FFmpeg has no libvpx-vp9)"
    fi
    $F -f lavfi -i "testsrc2=s=640x360:r=30,noise=alls=40:allf=t" -t 6 -pix_fmt yuv420p -f rawvideo $O/busy40.yuv
    $A encode $O/rate_soft.mp4 --video $O/busy40.yuv --size 640x360 --fps 30 --codec h264 --bitrate 1000000 --software > /dev/null 2>&1
    check "h264 through FFamp's own encoder at 1 Mbit/s on very busy pictures stays within 5 % of the rate (x264 veryfast gives 1105 kbit/s here)" eval "r=\$($FFPROBE -v error -select_streams v -show_entries stream=bit_rate -of csv=p=0 $O/rate_soft.mp4 | tr -d '\r'); [ \$r -ge 950000 ] && [ \$r -le 1050000 ]"
    rm -f $O/busy40.yuv
    rm -f $O/busy.yuv
fi
