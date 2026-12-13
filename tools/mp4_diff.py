#!/usr/bin/env python3
"""Diff MP4 containers box-by-box (for comparing optimizer outputs).

Usage: python tools/mp4_diff.py fileA.mp4 [fileB.mp4 ...]

Prints, per file: top-level box order, moov children, per-track handler
type / sample-entry type / chunk-offset sample, edit-list presence,
mvhd duration + timescale, udta encoder string, and ftyp brands.
Designed to answer "what does a working optimized file carry that mine
does not" without needing ffprobe.
"""
import struct
import sys
from pathlib import Path

CONTAINERS = {b"moov", b"trak", b"mdia", b"minf", b"stbl", b"edts", b"udta", b"meta", b"ilst"}


def boxes(data, start=0, end=None, depth=0):
    end = len(data) if end is None else end
    out = []
    pos = start
    while pos + 8 <= end:
        size = struct.unpack(">I", data[pos:pos + 4])[0]
        typ = data[pos + 4:pos + 8]
        header = 8
        if size == 1:
            size = struct.unpack(">Q", data[pos + 8:pos + 16])[0]
            header = 16
        elif size == 0:
            size = end - pos
        if size < header or pos + size > end:
            break
        out.append((typ, pos, size, header, depth))
        if typ in CONTAINERS and typ != b"meta":
            out += boxes(data, pos + header, pos + size, depth + 1)
        elif typ == b"meta":
            out += boxes(data, pos + header + 4, pos + size, depth + 1)
        pos += size
    return out


def u32(data, at):
    return struct.unpack(">I", data[at:at + 4])[0]


def summarize(path: Path):
    data = path.read_bytes()
    print(f"\n===== {path.name} ({len(data) / 1048576:.2f} MB) =====")
    top = boxes(data)
    print("top-level:", " ".join(t.decode("latin1") for t, _, _, _, d in top if d == 0))
    # moov children
    moov = [(t, p, s, h) for t, p, s, h, d in top if t == b"moov"]
    if moov:
        _, mp, ms, mh = moov[0]
        kids = [t.decode("latin1") for t, _, _, _, d in boxes(data, mp + mh, mp + ms) if d == 1]
        print("moov children:", " ".join(kids))
    for typ, pos, size, header, depth in top:
        if typ == b"ftyp":
            brands = [data[pos + header + i:pos + header + i + 4].decode("latin1") for i in range(0, min(size - header, 32), 4)]
            print("ftyp brands:", brands)
        if typ == b"mvhd":
            ver = data[pos + header]
            if ver == 0:
                ts = u32(data, pos + header + 12)
                dur = u32(data, pos + header + 16)
            else:
                ts = u32(data, pos + header + 20)
                dur = struct.unpack(">Q", data[pos + header + 24:pos + header + 32])[0]
            print(f"mvhd timescale={ts} duration={dur}")
        if typ == b"udta":
            chunk = data[pos:pos + size]
            text = "".join(chr(c) if 32 <= c < 127 else " " for c in chunk)
            text = " ".join(text.split())
            print("udta text:", text[:200])
    # tracks: walk moov>...>trak ranges from flat list
    flat = top
    for i, (typ, pos, size, header, depth) in enumerate(flat):
        if typ != b"trak":
            continue
        seg = [b for b in flat[i + 1:] if b[4] > depth]
        endpos = pos + size
        seg = [b for b in seg if b[1] < endpos]
        handler = ""
        sampletype = ""
        firstchunk = None
        has_elst = any(t == b"elst" for t, _, _, _, _ in seg)
        for t, p, s, h, _ in seg:
            if t == b"hdlr" and s >= header + 12:
                handler = data[p + h + 8:p + h + 12].decode("latin1")
            if t == b"stsd" and s >= header + 16:
                sampletype = data[p + h + 12:p + h + 16].decode("latin1")
            if t in (b"stco", b"co64") and firstchunk is None and s >= header + 12:
                firstchunk = u32(data, p + h + 8) if t == b"stco" else struct.unpack(">Q", data[p + h + 8:p + h + 16])[0]
        tkhd = next((b for b in seg if b[0] == b"tkhd"), None)
        trackid = ""
        if tkhd:
            _, p, _, h, _ = tkhd
            ver = data[p + h]
            trackid = u32(data, p + h + (12 if ver == 0 else 20))
        print(f"trak id={trackid} handler={handler} sample={sampletype} elst={'yes' if has_elst else 'no'} firstChunk={firstchunk}")
    print("mdat starts at:", next((p for t, p, _, _, d in top if t == b"mdat" and d == 0), None))


def main():
    if len(sys.argv) < 2:
        print(__doc__)
        return 2
    for arg in sys.argv[1:]:
        summarize(Path(arg))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
