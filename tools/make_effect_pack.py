#!/usr/bin/env python3
"""Build an optional Schnitt effect-plugin pack from YOUR effect sources.

Usage:
    python tools/make_effect_pack.py <source-dir> <out.zip> [--credits "Name <mail>"]

Scans <source-dir> recursively for effect XML files (anything with an
<effect id="..."> tag), deduplicates by effect id (first file wins,
duplicates are reported and skipped so a pack can never register the
same effect twice), and writes a zip containing:
    effects/<id>.xml        the effect definitions
    manifest.json           pack metadata (count, ids)
    CREDITS.txt             the --credits line plus the file list

The pack installs through Schnitt's normal XML effect import
(Community -> Library -> Import effect pack, or the editor's effect
import), which converts shaders and stores them deduplicated by id.

Only point this at effect sources you wrote or have the rights to
redistribute. It intentionally does not extract assets from APK files.
"""
import argparse
import json
import re
import sys
import zipfile
from pathlib import Path

ID_RE = re.compile(r'<effect\s[^>]*\bid="([^"]+)"')
TEXTURE_EXTS = {".png", ".jpg", ".jpeg", ".webp"}


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("source", help="folder containing your effect XML files")
    ap.add_argument("out", help="output .zip path")
    ap.add_argument("--credits", default="", help="credit line written to CREDITS.txt")
    args = ap.parse_args()

    source = Path(args.source)
    if not source.is_dir():
        print(f"source folder not found: {source}", file=sys.stderr)
        return 2

    seen: dict[str, Path] = {}
    duplicates: list[str] = []
    textures: list[Path] = []
    for path in sorted(source.rglob("*")):
        if path.is_dir():
            continue
        if path.suffix.lower() == ".xml":
            text = path.read_text(encoding="utf-8", errors="ignore")
            m = ID_RE.search(text)
            if not m:
                continue
            effect_id = m.group(1).strip()
            if effect_id in seen:
                duplicates.append(f"{effect_id} <- {path.relative_to(source)} (kept {seen[effect_id].name})")
                continue
            seen[effect_id] = path
        elif path.suffix.lower() in TEXTURE_EXTS:
            textures.append(path)

    if not seen:
        print("no effect XML files found", file=sys.stderr)
        return 1

    out_path = Path(args.out)
    out_path.parent.mkdir(parents=True, exist_ok=True)
    manifest = {
        "pack": out_path.stem,
        "format": "schnitt-effect-pack/1",
        "credits": args.credits,
        "effects": sorted(seen),
        "textures": sorted(p.name for p in textures),
    }
    credits_lines = [
        "Schnitt effect pack",
        f"Effects: {len(seen)}",
    ]
    if args.credits:
        credits_lines += ["", f"Credits: {args.credits}"]
    credits_lines += ["", "Effect ids:"]
    credits_lines += [f"  - {effect_id}" for effect_id in sorted(seen)]
    if duplicates:
        credits_lines += ["", "Skipped duplicates:"]
        credits_lines += [f"  - {d}" for d in duplicates]

    with zipfile.ZipFile(out_path, "w", zipfile.ZIP_DEFLATED) as z:
        for effect_id, path in sorted(seen.items()):
            z.writestr(f"effects/{effect_id}.xml", path.read_bytes())
        for path in textures:
            z.write(path, f"textures/{path.name}")
        z.writestr("manifest.json", json.dumps(manifest, indent=2, ensure_ascii=False))
        z.writestr("CREDITS.txt", "\n".join(credits_lines) + "\n")

    print(f"wrote {out_path} with {len(seen)} effects, {len(textures)} textures")
    for d in duplicates:
        print("duplicate skipped:", d)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
