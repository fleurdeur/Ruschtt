#!/usr/bin/env python3
"""Checks every shipped What's New file parses to visible content.

A notes file with no "## " section headers silently renders nothing: the
parser drops every item that appears before one, WhatsNewNotes.read()
rejects the file for having no sections, the dialog never opens, and the
changelog button stays hidden. That exact breakage shipped in 5.36.3.
This mirrors what the unit test
(WhatsNewTest.shippedNotesParseAndUseKnownLinks) asserts, but runs in
milliseconds during tools/check.sh, before any Gradle build.
"""
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
NOTES = ROOT / "shared" / "assets" / "whats-new"
VERSION = re.compile(r"^\d+\.\d+\.\d+$")
LINK = re.compile(r"\[([^\]]+)]\(([^)\s]+)\)")
KNOWN_LINKS = {"github-issues", "chat", "discord", "bug-form", "feature-form"}


def check(name: str, text: str) -> list:
    where = "whats-new/" + name
    problems = []
    if not VERSION.fullmatch(name.removesuffix(".md")):
        problems.append(f"{where}: the name must be a plain x.y.z version")
    lines = [line.strip() for line in text.removeprefix("\uFEFF").splitlines()]
    if not any(line.startswith("# ") and line[2:].strip() for line in lines):
        problems.append(f"{where}: no '# title' line, so the dialog has no heading")
    sections = [line for line in lines if line.startswith("## ")]
    groups = [line for line in lines if line.startswith("### ")]
    if not sections:
        problems.append(f"{where}: no '## section' heading, so the notes parse to nothing and Open What's New shows an empty dialog")
    else:
        # The parser only places content under headings: everything before
        # the first ## section is treated as intro. Bullets or flowing text
        # after a section heading both render.
        first = next(i for i, line in enumerate(lines) if line.startswith("## "))
        body = [line for line in lines[first:] if line and not line.startswith("#")]
        if not body:
            problems.append(f"{where}: every section is empty, so the dialog has no content")
    for heading in sections + groups:
        if not heading[3:].strip():
            problems.append(f"{where}: an empty {'##' if heading.startswith('## ') else '###'} heading renders as a blank row")
    if "`" in text:
        problems.append(f"{where}: backticks are not rendered by the dialog")
    for match in LINK.finditer(text):
        target = match.group(2)
        if target not in KNOWN_LINKS and not target.startswith("https://"):
            problems.append(f"{where}: the link target '{target}' is neither a known name nor an https URL, so it renders as plain text")
    return problems


def main() -> None:
    files = sorted(NOTES.glob("*.md"))
    if not files:
        sys.exit("whatsnew_check: shared/assets/whats-new is empty, so releases have no notes")
    problems = []
    for file in files:
        problems += check(file.name, file.read_text(encoding="utf-8"))
    props = (ROOT / "version.properties").read_text(encoding="utf-8")
    version = re.search(r"^versionName=(\d+\.\d+\.\d+)$", props, re.MULTILINE)
    if version and not (NOTES / f"{version.group(1)}.md").is_file():
        problems.append(f"version.properties says {version.group(1)} but shared/assets/whats-new/{version.group(1)}.md is missing, so What's New cannot open")
    if problems:
        print("\n".join(problems), file=sys.stderr)
        sys.exit(1)
    print(f"whatsnew_check: {len(files)} notes files parse to visible content")


if __name__ == "__main__":
    main()
