echo "== sweep: every file type the computer app imports, through every tool, judged by FFmpeg"
if have_ffmpeg; then
    check "every import type opens, probes, gives frames and sound, and goes through trim, compress, reverse, join, strip and extract wherever the app's FFmpeg commands could (tests/sweep.py)" eval "python3 sweep.py > $O/sweep.log 2>&1 || { grep '^BAD' $O/sweep.log; false; }"
else
    skip "sweep (FFmpeg makes the files and judges)"
fi
