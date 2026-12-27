#!/usr/bin/env python3
"""Print one nonempty CHANGELOG version section for release preview."""
import re
import sys
from pathlib import Path


def main():
    if len(sys.argv) != 2 or not re.fullmatch(r"v?\d+\.\d+\.\d+(?:-[0-9A-Za-z.-]+)?", sys.argv[1]):
        sys.exit("Usage: python3 scripts/release_notes.py v<version>")
    version = sys.argv[1].removeprefix("v")
    changelog = (Path(__file__).resolve().parent.parent / "CHANGELOG.md").read_text(encoding="utf-8")
    matches = list(re.finditer(r"^## \[" + re.escape(version) + r"\][^\n]*\n(.*?)(?=^## \[|\Z)", changelog, re.M | re.S))
    if len(matches) != 1:
        sys.exit("Version section missing or duplicated")
    body = matches[0].group(1).strip()
    substantive = [line.strip()[2:].strip() for line in body.splitlines() if line.strip().startswith('- ')]
    if not substantive or any(not item or re.fullmatch(r"(?i)(todo|tbd|待补充|暂无|无|占位)[.。… ]*", item) for item in substantive):
        sys.exit("Release notes are empty or contain placeholders")
    print(body)


if __name__ == "__main__":
    main()
