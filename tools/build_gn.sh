#!/bin/sh
set -e
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
REV=b2afae122eeb6ce09c52d63f67dc53fc517dbdc8
DIR="$ROOT/third_party/gn-src"
BIN="$DIR/out/gn"
if [ -f "$BIN.exe" ]; then BIN="$BIN.exe"; fi
if [ ! -x "$BIN" ]; then
    rm -rf "$DIR"
    mkdir -p "$DIR"
    git -C "$DIR" init -q
    git -C "$DIR" remote add origin https://gn.googlesource.com/gn
    git -C "$DIR" fetch -q --depth 1 origin "$REV"
    git -C "$DIR" checkout -q FETCH_HEAD
    # Newer MSVC STL no longer pulls <string> in through <string_view>.
    ESCAPE="$DIR/src/gn/escape.h"
    if ! grep -q '#include <string>' "$ESCAPE"; then
        awk '{ if ($0 == "#include <string_view>") print "#include <string>"; print }' "$ESCAPE" > "$ESCAPE.tmp"
        mv "$ESCAPE.tmp" "$ESCAPE"
    fi
    (cd "$DIR" && python3 build/gen.py --no-last-commit-position)
    printf '#ifndef OUT_LAST_COMMIT_POSITION_H_\n#define OUT_LAST_COMMIT_POSITION_H_\n#define LAST_COMMIT_POSITION_NUM 0\n#define LAST_COMMIT_POSITION "0 (%s)"\n#endif\n' "$(printf '%s' "$REV" | cut -c1-12)" > "$DIR/out/last_commit_position.h"
    case "$(uname -s)" in
        MINGW*|MSYS*|CYGWIN*)
            # Git's own link.exe shadows the MSVC linker in a Git Bash PATH.
            CLEAN_PATH="$(printf '%s' "$PATH" | sed -e 's|/usr/bin:||g' -e 's|:/usr/bin||g')"
            PATH="$CLEAN_PATH" ninja -C "$DIR/out" gn.exe ;;
        *) ninja -C "$DIR/out" gn ;;
    esac
    BIN="$DIR/out/gn"
    if [ -f "$BIN.exe" ]; then BIN="$BIN.exe"; fi
fi
echo "$BIN"
