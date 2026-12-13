echo "== exports: every codec, file type and sound format the computer app's export screen offers"
if have_ffmpeg; then
    check "every export the app offers is written and FFmpeg reads it cleanly (tests/export_check.py)" eval "python3 export_check.py > $O/exports.log 2>&1 || { grep '^BAD' $O/exports.log; false; }"
else
    skip "exports (FFmpeg judges)"
fi
