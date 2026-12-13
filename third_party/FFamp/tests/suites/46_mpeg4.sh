echo "== MPEG-4 part 2 through FFamp's own decoder: B-frames, quarter-pixel, GMC, matrices, interlaced, video packets, packed AVI"
PX=fixtures/asp
PX_LAVC="lavc_qpel.mp4 lavc_qpel.mkv lavc_qpel.avi lavc_packed.avi lavc_interlaced.mp4 lavc_fields.mkv lavc_matrix.mkv lavc_defmat.mkv lavc_packets.mp4"
PX_XVID="xvid_gmc.avi xvid_interlaced.avi xvid_iqpel.avi xvid_gmc_ilace.avi"
if ! $A videoinfo $PX/lavc_qpel.mp4 2> /dev/null | grep -q "backend ffamp-mpeg4"; then
    skip "MPEG-4 part 2 through FFamp's decoder (not selected)"
    return 0
fi
check "the IDCT shared by the MPEG decoders meets IEEE 1180 (all six input ranges)" $A idct1180
px_listed() { [ "$("${@:3}" 2> /dev/null | md5)" = "$(grep " $2\$" $PX/$1.md5 | cut -d' ' -f1)" ]; }
px_frames() { [ "$($A videoinfo $PX/$1 | sed 's/.* frames \([0-9]*\) .*/\1/')" = "$2" ]; }
px_same() { [ "$($A decode $PX/$1 | md5)$($A decode $PX/$1 --times | md5)" = "$($A decode $PX/$2 | md5)$($A decode $PX/$2 --times | md5)" ]; }
px_threads() { [ "$($A decode $PX/$1 --threads 10 | md5)" = "$($A decode $PX/$1 | md5)" ]; }
px_leaks() { leaks --atExit -- $A frames $PX/$1 --list 29,3,17,0,12,28,1 2> /dev/null | LC_ALL=C grep -aq ": 0 leaks for 0 total leaked bytes"; }
for f in $PX_LAVC $PX_XVID; do
    check "$f pictures decode to the checked checksum" px_listed pictures $f $A decode $PX/$f
    check "packets of $f match the checked table" px_listed packets $f $A packets $PX/$f
    check "$f has 30 frames" px_frames $f 30
    check "random frames of $f equal the straight decode" python3 comparex.py selfseek $PX/$f 16 5
done
for f in lavc_qpel.mkv lavc_qpel.avi; do check "$f gives the pictures and frame times of the same stream in MP4" px_same $f lavc_qpel.mp4; done
px_times() { [ "$($A decode $PX/$1 --times | md5)" = "$($A decode $PX/$2 --times | md5)" ]; }
check "the DivX packed AVI gives the frame times of the same stream in MP4" px_times lavc_packed.avi lavc_qpel.mp4
check "the DivX packed AVI has the packet times of the same stream in MP4" python3 formats_check.py times $PX/lavc_packed.avi $PX/lavc_qpel.mp4
for f in xvid_gmc.avi lavc_packed.avi xvid_iqpel.avi; do check "ten threads decoding $f at once each get the straight decode" px_threads $f; done
if command -v leaks > /dev/null; then
    for f in xvid_gmc.avi lavc_qpel.mkv xvid_gmc_ilace.avi; do check "jumping around $f leaks nothing" px_leaks $f; done
fi
PX_FUZZ=20
[ -n "${QUICK:-}" ] && PX_FUZZ=6
for f in lavc_packed.avi lavc_qpel.mkv lavc_packets.mp4 xvid_gmc.avi xvid_interlaced.avi xvid_gmc_ilace.avi; do check "damaged copies of $f decode or fail cleanly" python3 comparex.py fuzz $PX/$f $PX_FUZZ 9; done

have_ffmpeg || { skip "MPEG-4 part 2 against ffmpeg"; return 0; }

echo "== MPEG-4 part 2 against ffmpeg's decode"
for f in $PX_LAVC $PX_XVID; do
    [ $f = lavc_packed.avi ] && continue
    check "decode $f against ffmpeg (each picture at least 50 dB, the two IDCTs differ)" python3 comparex.py decode $PX/$f 50
    check "decode $f with the reference IDCT against ffmpeg's float IDCT (at least 50 dB, only rounding ties differ)" env FFAMP_EXACT_IDCT=1 python3 comparex.py decode $PX/$f 50 --float-idct
done
check "decode the DivX packed AVI with the DivX quarter-pixel chroma rule against ffmpeg's float IDCT" env FFAMP_EXACT_IDCT=1 python3 comparex.py decode $PX/lavc_packed.avi 99 --float-idct
for f in lavc_qpel.mp4 lavc_qpel.mkv lavc_packets.mp4 lavc_defmat.mkv; do
    check "random frames of $f with the reference IDCT equal ffmpeg's float IDCT decode" env FFAMP_EXACT_IDCT=1 python3 comparex.py seek $PX/$f 12 7 --float-idct
done
for f in lavc_qpel.mp4 lavc_qpel.mkv lavc_interlaced.mp4 lavc_fields.mkv lavc_matrix.mkv; do
    check "frame times of $f equal ffprobe's" python3 formats_check.py frametimes $PX/$f
    check "fields of $f" python3 probe_check.py compare $PX/$f stream0.bit_rate stream0.field_order stream0.color_range
done
