echo "== tools: trim, extract audio, compress, reverse, GIF and merge without FFmpeg"
FX=fixtures/tools
T=$O/tools
mkdir -p $T
find $T -type f -delete
tool() { $A "$@" > $T/last.log 2>&1; }
opens() { $A probe "$1" > /dev/null 2>&1 && ../build/avcheck "$1" > /dev/null 2>&1; }
judged() { python3 tools_check.py "$@" > $T/check.log 2>&1 || { cat $T/check.log; return 1; }; }
refused() { ! "${@:2}" && [ ! -e "$1" ] && [ ! -e "$1.part" ]; }
no_crash() { "$@" > /dev/null 2>&1; [ $? -lt 126 ]; }

tool trim $FX/clip.mp4 $T/trim_mid.mp4 --start 1.3 --end 2.5
check "trim 1.3 to 2.5 s opens here and in AVFoundation" opens $T/trim_mid.mp4
check "trim 1.3 to 2.5 s: key frame start, packets byte-identical, lengths, sound in step" judged trim $FX/clip.mp4 $T/trim_mid.mp4 1.3 2.5
tool trim $FX/clip.mp4 $T/trim_head.mp4 --start 0 --end 1.0
check "trim 0 to 1 s" judged trim $FX/clip.mp4 $T/trim_head.mp4 0 1.0
tool trim $FX/clip.mp4 $T/trim_tail.mp4 --start 3.21 --end 9
check "trim 3.21 s to past the end" judged trim $FX/clip.mp4 $T/trim_tail.mp4 3.21 9
check "trim tail opens in AVFoundation" opens $T/trim_tail.mp4
tool trim fixtures/readers/h264_aac.mkv $T/trim.mkv --start 1.2 --end 1.9
check "trim a Matroska file into Matroska" judged trim fixtures/readers/h264_aac.mkv $T/trim.mkv 1.2 1.9
tool trim fixtures/readers/vp9_opus.webm $T/trim.webm --start 0.6 --end 0.9
check "trim a WebM file (VP9 + Opus) into WebM" judged trim fixtures/readers/vp9_opus.webm $T/trim.webm 0.6 0.9
tool trim fixtures/probe/h264_aac.ts $T/trim_ts.mp4 --start 1.1 --end 1.7
check "trim a transport stream into MP4 opens in AVFoundation" opens $T/trim_ts.mp4
tool trim fixtures/audio/aac_stereo_48k.m4a $T/trim_sound.m4a --start 0.5 --end 1.5
check "trim a sound-only file to exactly one second" [ "$($A probe $T/trim_sound.m4a | grep -c 'duration 1.000 ')" = 1 ]
check "trimmed sound-only file opens in AVFoundation" opens $T/trim_sound.m4a
check "trim past the end of the file is refused, nothing left behind" refused $T/trim_none.mp4 tool trim $FX/clip.mp4 $T/trim_none.mp4 --start 50 --end 60
tool trim $FX/clip.mp4 $T/trim_progress.mp4 --start 0.2 --end 3.9
check "trim reports progress lines" judged progress $T/last.log

tool extract-audio $FX/clip.mp4 $T/copy.m4a
check "extract audio by copy: every packet identical" judged same_packets $T/copy.m4a audio $FX/clip.mp4
check "extract audio by copy opens in AVFoundation" opens $T/copy.m4a
tool extract-audio $FX/clip.mp4 $T/sound.m4a --aac --bitrate 96000
check "extract audio to AAC 96 kbit/s: length, bitrate, sound" judged sound_kept $FX/clip.mp4 $T/sound.m4a 96000
check "extract audio to AAC opens in AVFoundation" opens $T/sound.m4a
tool extract-audio $FX/clip.mp4 $T/sound.mp3 --mp3 --bitrate 128000
check "extract audio to MP3 128 kbit/s: length, bitrate, sound" judged sound_kept $FX/clip.mp4 $T/sound.mp3 128000
check "extract audio to MP3 opens in AVFoundation" opens $T/sound.mp3
tool extract-audio fixtures/audio/aac_51_48k.m4a $T/six.mp3 --mp3 --bitrate 128000
check "extract 5.1 sound to stereo MP3 opens in AVFoundation" opens $T/six.mp3
tool extract-audio fixtures/readers/vp9_opus.webm $T/named
check "extract Opus by copy picks .opus and keeps every packet" judged same_packets $T/named.opus audio fixtures/readers/vp9_opus.webm
tool extract-audio fixtures/audio/mp3_stereo_44k.mp4 $T/frames.mp3
check "extract MP3 by copy into an .mp3 file keeps every packet" judged same_packets $T/frames.mp3 audio fixtures/audio/mp3_stereo_44k.mp4
check "copying Vorbis into M4A is refused with the right extension named" refused $T/no.m4a tool extract-audio fixtures/readers/vp8_vorbis.webm $T/no.m4a
check "the refusal names .mka" grep -q "\.mka" $T/last.log
check "a file without sound is refused" refused $T/no2.m4a tool extract-audio fixtures/probe/vfr.mp4 $T/no2.m4a --aac

tool compress $FX/clip.mp4 $T/small.mp4 --start 0.5 --end 2.5 --size 160x90 --fps 15 --bitrate 200000 --audio aac --audio-bitrate 64000
check "compress 0.5 to 2.5 s, 160x90, 15 fps, 200 kbit/s, AAC: size, frames, bitrate, sound, right pictures" judged compress $FX/clip.mp4 $T/small.mp4 160 90 15 0.5 2.5 200000 aac
check "compress reports progress lines" judged progress $T/last.log
check "compressed file opens in AVFoundation" opens $T/small.mp4
if have_ffmpeg && $F -f lavfi -i "testsrc2=s=640x360:r=30:d=6,noise=alls=40:allf=t" -c:v libx264 -crf 14 -preset ultrafast -pix_fmt yuv420p $T/busy.mp4 2> /dev/null; then
    tool compress $T/busy.mp4 $T/soft.mp4 --size 640x360 --fps 30 --bitrate 1000000 --audio none --software
    check "compress --software keeps very busy pictures within 15 % of 1 Mbit/s (FFamp's own H.264 encoder, capped like export)" eval "r=\$($FFPROBE -v error -select_streams v -show_entries stream=bit_rate -of csv=p=0 $T/soft.mp4 | tr -d '\r'); [ \$r -ge 600000 ] && [ \$r -le 1150000 ]"
else
    skip "compress --software rate on busy pictures (needs FFmpeg with libx264 to make them)"
fi
tool compress $FX/clip.mp4 $T/double.mp4 --size 320x180 --fps 60 --bitrate 400000
check "compress to 60 fps repeats frames, sound copied" judged compress $FX/clip.mp4 $T/double.mp4 320 180 60 0 0 400000 copy
if [ -n "$HEVC" ]; then
    tool compress $FX/clip.mp4 $T/hevc.mp4 --size 160x90 --fps 30 --bitrate 150000 --codec hevc --audio none
    check "compress to HEVC without sound" judged compress $FX/clip.mp4 $T/hevc.mp4 160 90 30 0 0 150000 none
    check "HEVC file opens in AVFoundation" opens $T/hevc.mp4
else
    check "compress to HEVC where the system has no HEVC encoder fails cleanly and leaves no file" eval "fails_saying 'this system has no HEVC encoder' $A compress $FX/clip.mp4 $T/hevc.mp4 --size 160x90 --codec hevc --audio none && [ ! -e $T/hevc.mp4 ] && [ ! -e $T/hevc.mp4.part ]"
fi
tool compress $FX/clip.mp4 $T/vp9.webm --end 2 --size 160x90 --fps 30 --bitrate 150000 --codec vp9 --audio none
check "compress to VP9 in WebM" judged compress $FX/clip.mp4 $T/vp9.webm 160 90 30 0 2 150000 none 0.6
tool compress $FX/clip.mp4 $T/av1.mp4 --end 2 --size 160x90 --fps 30 --bitrate 150000 --codec av1 --audio aac
check "compress to AV1 in MP4" judged compress $FX/clip.mp4 $T/av1.mp4 160 90 30 0 2 150000 aac 0.6
tool compress fixtures/video/hevc10_270p.mp4 $T/from10.mp4 --fit 240x240 --fps 30 --bitrate 300000
check "compress 10-bit HEVC to 8-bit H.264, fitted to 240x136" judged compress fixtures/video/hevc10_270p.mp4 $T/from10.mp4 240 136 30 0 0 300000 copy 0.5
check "10-bit to 8-bit file opens in AVFoundation" opens $T/from10.mp4
tool compress fixtures/probe/vfr.mp4 $T/steady.mp4 --size 160x90 --fps 30 --bitrate 200000
check "compress a variable frame rate clip to a constant 30 fps" judged compress fixtures/probe/vfr.mp4 $T/steady.mp4 160 90 30 0 0 200000 none 0.6
tool compress fixtures/probe/rot90.mp4 $T/turned.mp4 --size 80x44 --fps 30 --bitrate 100000
check "compress keeps the rotation" [ "$($A probe $T/turned.mp4 | grep -c 'rotation 270 ')" = 1 ]
tool compress $FX/clip.mp4 $T/late.mp4 --start 3.99 --end 3.995 --size 160x90 --fps 30 --bitrate 200000
check "compress a span with no frame in it shows the frame before it" [ "$($A probe $T/late.mp4 | grep -c 'frames 1 ')" = 1 ]
tool compress $FX/clip.mp4 $T/ntsc.mp4 --size 160x90 --fps 30000/1001 --bitrate 200000
check "compress to 30000/1001 fps" judged compress $FX/clip.mp4 $T/ntsc.mp4 160 90 29.97003 0 0 200000 copy
tool compress fixtures/probe/delay.mp4 $T/late_copy.mp4 --size 160x90 --fps 30 --bitrate 150000
check "compress keeps sound that starts late where it was (copied)" judged sync fixtures/probe/delay.mp4 $T/late_copy.mp4
tool compress fixtures/probe/delay.mp4 $T/late_aac.mp4 --size 160x90 --fps 30 --bitrate 150000 --audio aac
check "compress keeps sound that starts late where it was (AAC, silence in front)" judged quiet_until $T/late_aac.mp4 0.4787
check "compress of a file without video is refused" refused $T/novideo.mp4 tool compress fixtures/audio/aac_stereo_48k.m4a $T/novideo.mp4
check "compress to a container that cannot hold the sound is refused" refused $T/bad.webm tool compress $FX/clip.mp4 $T/bad.webm --codec vp9 --size 160x90

stopped() {
    local out=$T/$1 signal=$2
    "${@:3}" > $T/stop.log 2>&1 &
    local pid=$!
    for n in $(seq 400); do grep -q "progress 0.0[2-9]" $T/stop.log && break; sleep 0.01; done
    kill -$signal $pid
    wait $pid
    [ $? = 130 ] && [ ! -e $out ] && [ -z "$(ls $T | grep "^$1\.")" ] && grep -q cancelled $T/stop.log
}
if [ $SYSTEM != Windows ]; then
check "compress stopped with SIGINT leaves no file" stopped stop1.mp4 INT $A compress $FX/clip.mp4 $T/stop1.mp4 --size 1920x1080 --fps 240 --bitrate 20000000
check "compress stopped with SIGTERM leaves no file" stopped stop2.mp4 TERM $A compress $FX/clip.mp4 $T/stop2.mp4 --size 1920x1080 --fps 240 --bitrate 20000000 --audio aac
check "reverse stopped with SIGINT leaves no file, also no scratch file" stopped stop3.mp4 INT $A reverse $FX/clip.mp4 $T/stop3.mp4 --memory 1
else
    skip "stopping a tool with SIGINT or SIGTERM (Windows has no such signals for a console program)"
fi

tool reverse $FX/clip.mp4 $T/back.mp4
check "reverse the whole clip: frame N is source frame (last - N), timing, sound backwards" judged reverse $FX/clip.mp4 $T/back.mp4
check "reversed file opens in AVFoundation" opens $T/back.mp4
check "reverse reports progress lines" judged progress $T/last.log
tool reverse $FX/clip.mp4 $T/back_part.mp4 --start 0.7 --end 3.1 --memory 1
check "reverse 0.7 to 3.1 s with a 1 MB frame budget (scratch file used)" judged reverse $FX/clip.mp4 $T/back_part.mp4 0.7 3.1
check "the scratch file was used and removed" [ "$(grep -c 'spilled [1-9]' $T/last.log)" = 1 -a ! -e $T/back_part.mp4.spill.mp4 ]
tool reverse fixtures/probe/vfr.mp4 $T/back_vfr.mp4
check "reverse a variable frame rate clip" judged reverse fixtures/probe/vfr.mp4 $T/back_vfr.mp4
tool reverse fixtures/video/hevc10_270p.mp4 $T/back10.mp4
check "reverse a 10-bit HEVC clip into 8-bit H.264 opens in AVFoundation" opens $T/back10.mp4
check "reversed 10-bit clip has every frame" [ "$($A probe $T/back10.mp4 | grep -c 'video avc1 480x270 rotation 0 frames 48 ')" = 1 ]
tool reverse fixtures/probe/rot90.mp4 $T/back_turned.mp4
check "reverse keeps the rotation" [ "$($A probe $T/back_turned.mp4 | grep -c 'rotation 270 ')" = 1 ]
tool reverse fixtures/readers/vp9_opus.webm $T/back_webm.mp4
check "reverse VP9 + Opus into H.264 + AAC" judged reverse fixtures/readers/vp9_opus.webm $T/back_webm.mp4 0 0 28

for name in opaque alpha woven partial; do
    check "GIF $name: ImageIO frames and delays equal the reference drawing" judged gif_frames $FX/$name.gif $name.gif $T/$name.bgra
    tool gif-video $FX/$name.gif $T/$name.mp4 $T/$name-mask.mp4
    check "GIF $name: colour and matte videos (size, frame times, premultiplied colour, alpha)" judged gif_video $name.gif $T/$name.mp4 $T/$name-mask.mp4
    check "GIF $name: colour video opens in AVFoundation" opens $T/$name.mp4
done
check "GIF alpha: matte video opens in AVFoundation" opens $T/alpha-mask.mp4
check "a still GIF is refused, nothing left behind" refused $T/still.mp4 tool gif-video $FX/still.gif $T/still.mp4 $T/still-mask.mp4
check "no matte left behind either" [ ! -e $T/still-mask.mp4 -a ! -e $T/still-mask.mp4.part ]
check "a file that is not a GIF is refused" refused $T/notgif.mp4 tool gif-video $FX/clip.mp4 $T/notgif.mp4
check "a GIF into WebM is refused, nothing left behind" refused $T/gif.webm tool gif-video $FX/opaque.gif $T/gif.webm
check "the GIF into WebM refusal names what WebM holds" grep -q "WebM holds only" $T/last.log

tool merge $FX/dash_video.mp4 $FX/dash_audio.m4a $T/merged.mp4
check "merge fragmented H.264 + AAC pieces into MP4: every packet kept" judged merge $FX/dash_video.mp4 $FX/dash_audio.m4a $T/merged.mp4
check "merged MP4 opens in AVFoundation" opens $T/merged.mp4
tool merge $FX/dash_video.webm $FX/dash_audio.webm $T/merged.webm
check "merge VP9 + Opus pieces into WebM: every packet kept" judged merge $FX/dash_video.webm $FX/dash_audio.webm $T/merged.webm
tool merge $FX/dash_video.webm $FX/dash_audio.webm $T/auto_open
check "merge without an extension picks .webm for VP9 + Opus" [ -s $T/auto_open.webm ]
tool merge $FX/dash_video.mp4 $FX/dash_audio.webm $T/auto_mixed
check "merge picks .mp4 for H.264 + Opus and keeps every packet" judged merge $FX/dash_video.mp4 $FX/dash_audio.webm $T/auto_mixed.mp4
tool merge $FX/dash_video.mp4 fixtures/readers/vp8_vorbis.webm $T/auto_other
check "merge picks .mkv for H.264 + Vorbis and keeps every packet" judged merge $FX/dash_video.mp4 fixtures/readers/vp8_vorbis.webm $T/auto_other.mkv
check "merge into a container that cannot hold the codecs is refused" refused $T/wrong.webm tool merge $FX/dash_video.mp4 $FX/dash_audio.m4a $T/wrong.webm
tool strip-audio $FX/clip.mp4 $T/silent.mp4
check "strip-audio keeps every video packet" judged same_packets $T/silent.mp4 video $FX/clip.mp4
check "strip-audio leaves no sound" [ "$($A probe $T/silent.mp4 | grep -c audio)" = 0 ]
tool rewrap fixtures/probe/h264_aac.ts $T/from_ts.mp4
check "rewrap a transport stream into MP4: every video packet kept" judged same_packets $T/from_ts.mp4 video fixtures/probe/h264_aac.ts
check "rewrap a transport stream into MP4: every sound packet kept" judged same_packets $T/from_ts.mp4 audio fixtures/probe/h264_aac.ts
check "rewrap keeps picture and sound in step and starts at zero" judged sync fixtures/probe/h264_aac.ts $T/from_ts.mp4
check "rewrapped file opens in AVFoundation" opens $T/from_ts.mp4
tool rewrap fixtures/probe/delay.mp4 $T/delay.mkv
check "rewrap a file with late sound into Matroska keeps the gap" judged sync fixtures/probe/delay.mp4 $T/delay.mkv
tool rewrap fixtures/probe/delay.mp4 $T/delay.mp4
check "rewrap a file with late sound into MP4 keeps the gap" judged sync fixtures/probe/delay.mp4 $T/delay.mp4

python3 -c "
for source, out, old, new in (('$FX/clip.mp4', '$T/avc3.mp4', b'avc1', b'avc3'), ('fixtures/video/hevc_270p.mp4', '$T/hev1.mp4', b'hvc1', b'hev1')):
    data = bytearray(open(source, 'rb').read())
    at = data.find(b'stsd')
    while at >= 0:
        if data[at + 16:at + 20] == old: data[at + 16:at + 20] = new
        at = data.find(b'stsd', at + 4)
    open(out, 'wb').write(data)"
check "H.264 in an avc3 sample entry reads as avc1" [ "$($A probe $T/avc3.mp4 | grep -c 'video avc1 ')" = 1 ]
check "HEVC in a hev1 sample entry reads as hvc1" [ "$($A probe $T/hev1.mp4 | grep -c 'video hvc1 ')" = 1 ]
tool trim $T/avc3.mp4 $T/avc3_cut.mp4 --start 1.3 --end 2.5
check "trim an avc3 file by copy" judged trim $T/avc3.mp4 $T/avc3_cut.mp4 1.3 2.5
tool trim $T/hev1.mp4 $T/hev1_cut.mp4 --start 0.5 --end 1.5
check "trim a hev1 file by copy" judged trim $T/hev1.mp4 $T/hev1_cut.mp4 0.5 1.5
tool trim $T/hev1.mp4 $T/hev1_cut.mkv --start 0.5 --end 1.5
check "trim a hev1 file by copy into Matroska" [ "$($A probe $T/hev1_cut.mkv | grep -c 'video hvc1 ')" = 1 ]
tool strip-audio $T/avc3.mp4 $T/avc3_silent.mp4
check "strip-audio of an avc3 file keeps every video packet" judged same_packets $T/avc3_silent.mp4 video $T/avc3.mp4
tool merge $T/hev1.mp4 $FX/dash_audio.m4a $T/hev1_joined.mp4
check "merge hev1 video with AAC sound: every packet kept" judged merge $T/hev1.mp4 $FX/dash_audio.m4a $T/hev1_joined.mp4
FM=fixtures/formats
for f in avi_mpeg4_mp3.avi avi_asp_ac3.avi avi_mpeg2_mp2.avi mjpeg.mov mpeg2.mp4; do
    tool trim $FM/$f $T/cut_${f%.*}.mp4 --start 0.3 --end 0.7
    check "trim $f by copy into MP4" judged trim $FM/$f $T/cut_${f%.*}.mp4 0.3 0.7
done
while read f kinds; do
    for ext in mp4 mkv; do
        tool rewrap $FM/$f $T/kept_${f%.*}.$ext
        for kind in $kinds; do check "rewrap $f into .$ext keeps every $kind packet" judged same_packets $T/kept_${f%.*}.$ext $kind $FM/$f; done
    done
done <<TABLE
avi_mpeg4_mp3.avi video audio
avi_asp_ac3.avi video audio
avi_mpeg2_mp2.avi video audio
ac3_stereo.mp4 audio
mjpeg.mov video
mpeg1.mov video
mpeg2.mp4 video
TABLE
for f in mjpeg.mov mpeg1.mov mpeg2.mov; do
    tool strip-audio $FM/$f $T/silent_$f
    check "strip-audio of $f into QuickTime keeps every video packet" judged same_packets $T/silent_$f video $FM/$f
done

head -c 70000 $FX/clip.mp4 > $T/cut.mp4
head -c 30000 $FX/dash_video.mp4 > $T/cut_frag.mp4
head -c 40001 fixtures/probe/h264_aac.ts > $T/cut.ts
head -c 20000 $FX/dash_video.webm > $T/cut.webm
head -c 2000 $FX/opaque.gif > $T/cut.gif
python3 -c "
import sys
data = bytearray(open('$FX/alpha.gif', 'rb').read())
for at in range(40, len(data), 7): data[at] ^= 0x5A
open('$T/noise.gif', 'wb').write(data)
data = bytearray(open('$FX/clip.mp4', 'rb').read())
for at in range(len(data) - 9000, len(data), 5): data[at] ^= 0xA5
open('$T/noise.mp4', 'wb').write(data)"
damaged_inputs_never_crash() {
    local f
    for f in cut.mp4 cut_frag.mp4 cut.ts cut.webm noise.mp4 cut.gif noise.gif; do
        no_crash $A trim $T/$f $T/d1.mp4 --start 0.5 --end 1.5 || return 1
        no_crash $A compress $T/$f $T/d2.mp4 --size 160x90 --fps 30 --audio aac || return 1
        no_crash $A reverse $T/$f $T/d3.mp4 || return 1
        no_crash $A rewrap $T/$f $T/d4.mkv || return 1
        no_crash $A extract-audio $T/$f $T/d5.m4a --aac || return 1
        no_crash $A merge $T/$f $T/$f $T/d6.mkv || return 1
        no_crash $A gif-video $T/$f $T/d7.mp4 $T/d7-mask.mp4 || return 1
        no_crash $A strip-audio $T/$f $T/d8.mp4 || return 1
    done
}
check "cut-off and scrambled inputs give an error or a file, never a crash (56 runs)" damaged_inputs_never_crash

have_ffmpeg || { skip "tools against the app's FFmpeg command lines"; return 0; }
clean_timed() { [ -z "$("$FFPROBE" -v error "$1" 2>&1)" ] && [ -z "$("$FFMPEG" -nostdin -v error -i "$1" -fps_mode passthrough -f null - 2>&1)" ]; }
echo "== tools: against what the app's FFmpeg command lines produce"
for f in trim_mid.mp4 trim_tail.mp4 trim.mkv trim.webm trim_ts.mp4 copy.m4a sound.m4a sound.mp3 named.opus small.mp4 double.mp4 ${HEVC:+hevc.mp4} vp9.webm av1.mp4 from10.mp4 steady.mp4 back.mp4 back_part.mp4 back_vfr.mp4 \
    opaque.mp4 alpha.mp4 alpha-mask.mp4 woven.mp4 woven-mask.mp4 partial.mp4 partial-mask.mp4 ntsc.mp4 late_copy.mp4 late_aac.mp4 trim_sound.m4a merged.mp4 merged.webm auto_mixed.mp4 auto_other.mkv silent.mp4 from_ts.mp4 delay.mkv delay.mp4 \
    avc3_cut.mp4 hev1_cut.mp4 hev1_cut.mkv avc3_silent.mp4 hev1_joined.mp4 cut_avi_mpeg4_mp3.mp4 cut_avi_asp_ac3.mp4 cut_avi_mpeg2_mp2.mp4 cut_mjpeg.mp4 cut_mpeg2.mp4 \
    kept_avi_mpeg4_mp3.mp4 kept_avi_mpeg4_mp3.mkv kept_avi_asp_ac3.mp4 kept_avi_asp_ac3.mkv kept_avi_mpeg2_mp2.mp4 kept_avi_mpeg2_mp2.mkv kept_ac3_stereo.mp4 kept_ac3_stereo.mkv \
    kept_mjpeg.mp4 kept_mjpeg.mkv kept_mpeg1.mp4 kept_mpeg1.mkv kept_mpeg2.mp4 kept_mpeg2.mkv silent_mjpeg.mov silent_mpeg1.mov silent_mpeg2.mov; do
    check "$f has no ffprobe or decode messages" clean_timed $T/$f
done
$F -ss 1.300000 -i $FX/clip.mp4 -t 1.200000 -map 0:v:0 -map "0:a:0?" -c copy -avoid_negative_ts make_zero -movflags +faststart $T/ff_trim.mp4
check "trim: same first key frame, our video packets are among FFmpeg's" judged subset $T/trim_mid.mp4 $T/ff_trim.mp4 video
check "trim: our sound packets are among FFmpeg's" judged subset $T/trim_mid.mp4 $T/ff_trim.mp4 audio
$F -i $FX/clip.mp4 -vn -map 0:a:0 -c:a copy -movflags +faststart $T/ff_copy.m4a
check "extract by copy: the same packets as FFmpeg" judged same_packets $T/copy.m4a audio $T/ff_copy.m4a
$F -i $FX/clip.mp4 -vn -map 0:a:0 -c:a $FF_AAC -b:a 96k -movflags +faststart $T/ff_sound.m4a
check "extract to AAC: length, bitrate and sound like FFmpeg's" judged sound_like $T/sound.m4a $T/ff_sound.m4a 96000
$F -i $FX/clip.mp4 -vn -map 0:a:0 -c:a libmp3lame -b:a 128k $T/ff_sound.mp3
check "extract to MP3: length, bitrate and sound like FFmpeg's" judged sound_like $T/sound.mp3 $T/ff_sound.mp3 128000
case "$SYSTEM" in Linux) SMALL_H264="$FF_H264 -maxrate 200000 -bufsize 400000" ;; Windows) SMALL_H264="libx264 -preset veryfast -profile:v high -maxrate 200000 -bufsize 400000" ;; *) SMALL_H264="$FF_H264" ;; esac
$F -ss 0.500000 -noautorotate -i $FX/clip.mp4 -t 2.000000 -map 0:v:0 -map "0:a:0?" -vf scale=160:90,fps=15 -c:v $SMALL_H264 -b:v 200000 -g 15 -pix_fmt yuv420p \
    -colorspace bt709 -color_primaries bt709 -color_trc bt709 -color_range tv -c:a $FF_AAC -b:a 64k -movflags +faststart $T/ff_small.mp4
check "compress: size, frames, length and frame times like FFmpeg's" judged against $T/small.mp4 $T/ff_small.mp4 18
check "compress: picture quality against the source not below FFmpeg's" judged quality $FX/clip.mp4 $T/small.mp4 $T/ff_small.mp4 0.5 15
near_size() { local a=$(stat -f %z $1) b=$(stat -f %z $2); [ $((a * 100)) -ge $((b * 70)) ] && [ $((a * 100)) -le $((b * 130)) ]; }
check "compress: file size within 30 % of FFmpeg's" near_size $T/small.mp4 $T/ff_small.mp4
$F -noautorotate -i $FX/clip.mp4 -map 0:v:0 -map "0:a:0?" -vf scale=320:180,fps=60 -c:v $FF_H264 -b:v 400000 -g 60 -pix_fmt yuv420p -c:a copy -movflags +faststart $T/ff_double.mp4
check "compress to 60 fps: the same frames at the same times as FFmpeg's" judged against $T/double.mp4 $T/ff_double.mp4 36
check "compress to 60 fps: picture quality against the source not below FFmpeg's" judged quality $FX/clip.mp4 $T/double.mp4 $T/ff_double.mp4 0 60
mkdir -p $T/parts
for i in 1 0; do
    start=$(python3 -c "print('%.6f' % max(0, ($i * 60 - 0.5) / 30))")
    $F -noautorotate -ss $start -t 2.000000 -i $FX/clip.mp4 -map 0:v:0 -map "0:a:0?" -frames:v 60 -vf "reverse,setpts=PTS-STARTPTS,pad=ceil(iw/2)*2:ceil(ih/2)*2" -c:v mpeg4 -q:v 2 -pix_fmt yuv420p \
        -af "areverse,asetpts=PTS-STARTPTS" -c:a pcm_s16le $T/parts/$i.mkv
done
printf "file '1.mkv'\nfile '0.mkv'\n" > $T/parts/list.txt
$F -f concat -safe 0 -i $T/parts/list.txt -c:v copy -c:a aac $T/ff_back.mp4
check "reverse: frames, length and pictures like the app's FFmpeg steps" judged against $T/back.mp4 $T/ff_back.mp4 36 ffyuv
for name in opaque alpha; do
    size=$($A gif-info $FX/$name.gif | head -1 | cut -d' ' -f4 | tr x :)
    $F -ignore_loop 1 -min_delay 2 -default_delay 10 -i $FX/$name.gif -vf "scale=$size:flags=neighbor,format=rgba,premultiply=inplace=1,format=yuv420p" -fps_mode vfr -c:v libx264 -pix_fmt yuv420p -an $T/ff_$name.mp4
    check "GIF $name: FFmpeg's colour video shows the same drawing (BT.601 luma)" judged gif_drawing $name.gif $T/ff_$name.mp4 601
    check "GIF $name: our colour video, decoded by FFmpeg, shows it too (BT.709 luma)" judged gif_drawing $name.gif $T/$name.mp4 709
done
check "GIF opaque: same size and frame count as FFmpeg's (it shows 0.01 s delays as they are, we use the app's 0.1 s rule)" judged against $T/opaque.mp4 $T/ff_opaque.mp4 0 none 0.25 0
check "GIF alpha: same size, frame count, length and frame times as FFmpeg's" judged against $T/alpha.mp4 $T/ff_alpha.mp4 0 none
$F -ignore_loop 1 -min_delay 2 -default_delay 10 -i $FX/alpha.gif -vf "scale=38:24:flags=neighbor,format=rgba,alphaextract,format=yuv420p" -fps_mode vfr -c:v libx264 -pix_fmt yuv420p -an $T/ff_alpha-mask.mp4
check "GIF alpha: matte video like FFmpeg's" judged against $T/alpha-mask.mp4 $T/ff_alpha-mask.mp4 30 rgb
$F -i $FX/dash_video.mp4 -i $FX/dash_audio.m4a -c copy -map 0:v:0 -map 1:a:0 -movflags +faststart $T/ff_merged.mp4
check "merge to MP4: the same video packets as FFmpeg's merge" judged same_packets $T/merged.mp4 video $T/ff_merged.mp4
check "merge to MP4: the same sound packets as FFmpeg's merge" judged same_packets $T/merged.mp4 audio $T/ff_merged.mp4
$F -i $FX/dash_video.webm -i $FX/dash_audio.webm -c copy -map 0:v:0 -map 1:a:0 $T/ff_merged.webm
check "merge to WebM: the same video packets as FFmpeg's merge" judged same_packets $T/merged.webm video $T/ff_merged.webm
check "merge to WebM: the same sound packets as FFmpeg's merge" judged same_packets $T/merged.webm audio $T/ff_merged.webm
$F -i $FX/clip.mp4 -map 0:v -c copy $T/ff_silent.mp4
check "strip-audio: the same packets as FFmpeg" judged same_packets $T/silent.mp4 video $T/ff_silent.mp4
$F -i fixtures/probe/h264_aac.ts -c copy -movflags +faststart $T/ff_from_ts.mp4
check "transport stream to MP4: the same sound packets as FFmpeg" judged same_packets $T/from_ts.mp4 audio $T/ff_from_ts.mp4
same_gap() {
    python3 -c "
import subprocess, sys
gaps = []
for path in sys.argv[1:3]:
    starts = [float(v) for v in subprocess.run(['$FFPROBE', '-v', 'error', '-show_entries', 'stream=start_time', '-of', 'csv=p=0', path], capture_output=True, text=True).stdout.split()]
    gaps.append(starts[0] - starts[1])
sys.exit(0 if abs(gaps[0] - gaps[1]) < 0.001 else 1)" $1 $2
}
check "transport stream to MP4: ffprobe sees the same gap between picture and sound as in FFmpeg's file (1 ms)" same_gap $T/from_ts.mp4 $T/ff_from_ts.mp4
for f in avi_mpeg4_mp3.avi mjpeg.mov mpeg2.mp4; do
    $F -ss 0.300000 -i $FM/$f -t 0.400000 -map 0:v:0 -map "0:a:0?" -c copy -avoid_negative_ts make_zero -movflags +faststart $T/ff_cut_${f%.*}.mp4
    check "trim $f: our video packets are among those of the app's FFmpeg trim" judged subset $T/cut_${f%.*}.mp4 $T/ff_cut_${f%.*}.mp4 video
done
$F -f lavfi -i testsrc2=s=320x240:r=25:d=2 -f lavfi -i sine=r=48000:d=2 -c:v libx265 -x265-params log-level=error -c:a aac $T/ff_hev1.mp4
tool trim $T/ff_hev1.mp4 $T/ff_hev1_cut.mp4 --start 0.5 --end 1.5
$F -ss 0.500000 -i $T/ff_hev1.mp4 -t 1.000000 -map 0:v:0 -map "0:a:0?" -c copy -avoid_negative_ts make_zero -movflags +faststart $T/ff_hev1_ff.mp4
check "trim of FFmpeg's default HEVC MP4 (hev1): our video packets are among those of the app's FFmpeg trim" judged subset $T/ff_hev1_cut.mp4 $T/ff_hev1_ff.mp4 video
check "trim of FFmpeg's default HEVC MP4 (hev1) has no ffprobe or decode messages" clean_timed $T/ff_hev1_cut.mp4
join_clip() {
    $F -f lavfi -t $2 -i "color=c=gray:s=$4:r=$5,drawbox=c=white:t=fill:enable='lt(mod(t\,1)\,0.03)'" -f lavfi -t $3 -i "aevalsrc='if(lt(mod(t\,1)\,0.05)\,0.6*sin(2*PI*1000*t)\,0)':s=$6" \
        -c:v libx264 -preset veryfast -g 30 -pix_fmt yuv420p -colorspace bt709 -color_primaries bt709 -color_trc bt709 -color_range tv -c:a aac -b:a 128k "${@:7}" $1
}
ff_join() {
    local out=$1 W=$2 H=$3 fps=$4 kbps=$5 graph="" inputs=() i=0 n
    shift 5
    n=$#
    for f in "$@"; do
        inputs+=(-i "$f")
        graph+="[$i:v:0]scale=$W:$H:force_original_aspect_ratio=decrease,pad=$W:$H:(ow-iw)/2:(oh-ih)/2,setsar=1,fps=$fps,format=yuv420p[v$i];"
        if "$FFPROBE" -v error -select_streams a -show_entries stream=index -of csv=p=0 "$f" | grep -q .; then
            graph+="[$i:a:0]aresample=48000,aformat=sample_fmts=fltp:channel_layouts=stereo[a$i];"
        else
            graph+="anullsrc=r=48000:cl=stereo,atrim=duration=$("$FFPROBE" -v error -show_entries format=duration -of csv=p=0 "$f")[a$i];"
        fi
        i=$((i + 1))
    done
    for ((j = 0; j < n; j++)); do graph+="[v$j][a$j]"; done
    $F "${inputs[@]}" -filter_complex "${graph}concat=n=$n:v=1:a=1[v][a]" -map "[v]" -c:v $FF_H264 -b:v 1500000 -g $fps -pix_fmt yuv420p \
        -colorspace bt709 -color_primaries bt709 -color_trc bt709 -color_range tv -map "[a]" -c:a $FF_AAC -b:a ${kbps}k -movflags +faststart $out
}
if have_ffmpeg; then
    join_clip $T/join1.mp4 3.0 3.0 640x360 30 48000
    join_clip $T/join2.mp4 2.2 2.6 480x360 25 44100
    join_clip $T/join3.mp4 2.0 2.0 360x640 30 48000 -an
    join_clip $T/join4_plain.mp4 2.5 2.5 640x360 30 48000
    $F -display_rotation 90 -i $T/join4_plain.mp4 -c copy $T/join4.mp4
    tool join $T/joined.mp4 $T/join1.mp4 $T/join2.mp4 $T/join3.mp4 $T/join4.mp4 --size 320x180 --fps 30 --bitrate 1500000 --audio-bitrate 128000
    check "join reports progress lines" judged progress $T/last.log
    ff_join $T/ff_joined.mp4 320 180 30 128 $T/join1.mp4 $T/join2.mp4 $T/join3.mp4 $T/join4.mp4
    check "join of four clips (other sizes and rates, one without sound, one with longer sound, one turned): the frames, times and pictures of the app's FFmpeg join" judged against $T/joined.mp4 $T/ff_joined.mp4 35
    check "join puts every flash where the app's FFmpeg join puts it and every beep on its flash (2 ms)" judged same_sync $T/joined.mp4 $T/ff_joined.mp4 2
    check "joined file opens in AVFoundation" opens $T/joined.mp4
    join_clip $T/join5.mp4 2.5 2.5 640x360 30 48000
    join_clip $T/join6.mp4 3.4 3.4 640x360 30 48000
    tool join $T/copied.mp4 $T/join1.mp4 $T/join5.mp4 $T/join6.mp4 --copy
    here=$PWD
    command -v cygpath > /dev/null && here=$(cygpath -m "$PWD")
    printf "file '%s'\n" "$here/$T/join1.mp4" "$here/$T/join5.mp4" "$here/$T/join6.mp4" > $T/join_list.txt
    $F -f concat -safe 0 -i $T/join_list.txt -map 0:v:0 -map "0:a:0?" -c copy -movflags +faststart $T/ff_copied.mp4
    check "join by copy: every video packet as in FFmpeg's concat copy" judged same_packets $T/copied.mp4 video $T/ff_copied.mp4
    check "join by copy keeps each beep within half a sound packet of its flash away from the joins (FFmpeg's copy drifts by 30 to 70 ms)" judged in_step $T/copied.mp4 12 3.0,5.5
    check "join of a missing clip is refused, nothing left behind" refused $T/join_none.mp4 tool join $T/join_none.mp4 $T/join1.mp4 $T/nothing.mp4 --size 320x180
else
    skip "join (FFmpeg makes the clips and judges)"
fi
if have_ffmpeg; then
    $F -f lavfi -i testsrc2=s=320x240:r=25 -f lavfi -i sine=r=48000 -t 4 -c:v libx264 -g 25 -c:a dca -strict -2 -ac 2 $T/dts.mkv
    tool trim $T/dts.mkv $T/dts_cut.mp4 --start 1 --end 3
    check "trim DTS in Matroska into MP4: DTS kept (as FFmpeg stores it, mp4a 0xA9), 2 s" eval "[ \"\$($FFPROBE -v error -show_entries stream=codec_name:format=duration -of csv=p=0 $T/dts_cut.mp4 | tr -d '\r' | tr '\n' ' ')\" = 'h264 dts 2.000000 ' ]"
    $F -f lavfi -i testsrc2=s=176x144:r=15 -f lavfi -i sine=r=8000 -t 3 -c:v h263 -c:a aac -ac 1 $T/phone.3gp
    tool strip-audio $T/phone.3gp $T/phone_silent.3gp
    check "strip the sound of an H.263 3GP: every video packet kept, no sound" judged same_packets $T/phone_silent.3gp video $T/phone.3gp
    $F -i $T/dts.mkv -an -c copy $T/dts_picture.mp4
    $F -i $T/dts.mkv -vn -c copy $T/dts_sound.mp4
    tool merge $T/dts_picture.mp4 $T/dts_sound.mp4 $T/dts_joined.mp4
    check "merge an MP4 picture with DTS sound in MP4 (downloader)" judged merge $T/dts_picture.mp4 $T/dts_sound.mp4 $T/dts_joined.mp4
    check "the copies with DTS and H.263 decode cleanly in FFmpeg" eval "clean $T/dts_cut.mp4 && clean $T/phone_silent.3gp && clean $T/dts_joined.mp4"
fi
if have_ffmpeg; then
    $F -f lavfi -i testsrc=size=64x48:rate=10:duration=1 -vf "format=yuv420p10le,setparams=color_trc=arib-std-b67:color_primaries=bt2020:colorspace=bt2020nc" -c:v libx264 $T/hlg.mp4
    tool compress $T/hlg.mp4 $T/hlg_small.mp4 --size 64x48 --fps 10 --bitrate 200000 --audio none
    check "compress keeps the HLG and BT.2020 labels of the source, as the app's FFmpeg command copies them" eval "[ \"\$($FFPROBE -v error -select_streams v:0 -show_entries stream=color_space,color_transfer,color_primaries -of csv=p=0 $T/hlg_small.mp4 | tr -d '\r')\" = 'bt2020nc,arib-std-b67,bt2020' ]"
fi
if [ "$SYSTEM" = Windows ]; then
    long=$T/$(printf 'a-folder-name-that-makes-the-path-long-%s/' 1 2 3 4 5 6 7)
    mkdir -p "$long"
    long=$(cygpath -m "$PWD/$long")
    cp $FX/clip.mp4 "$long/clip.mp4"
    check "a file in a folder past 260 characters can be read" eval "$A probe '$long/clip.mp4' | grep -q video"
    check "trim writes into a folder past 260 characters" eval "tool trim '$long/clip.mp4' '$long/trimmed.mp4' --start 0.5 --end 1.5 && [ -s '$long/trimmed.mp4' ]"
    rm -rf $T/a-folder-name-that-makes-the-path-long-1
fi
