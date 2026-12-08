#!/usr/bin/env python3
"""Verify reviewed, offline preview distribution inputs. Never download or execute package code."""
import argparse
import hashlib
import json
import re
from pathlib import Path
from zipfile import ZipFile


def verify_math(root: Path) -> None:
    lock = json.loads((root / "config/math/katex.lock.json").read_text())
    assets = root / "ui/shared/src/main/assets/math"
    expected = lock["files"]
    actual = {p.relative_to(assets).as_posix() for p in assets.rglob("*") if p.is_file()}
    if actual != set(expected):
        raise ValueError("Formula asset inventory differs from the reviewed lock")
    for name, digest in expected.items():
        if hashlib.sha256((assets / name).read_bytes()).hexdigest() != digest:
            raise ValueError(f"Formula asset hash mismatch: {name}")
    license_file = root / "ui/shared/src/main/assets/licenses/KaTeX-MIT.txt"
    if hashlib.sha256(license_file.read_bytes()).hexdigest() != lock["licenseSha256"]:
        raise ValueError("Formula license changed")


def verify_mermaid(root: Path) -> None:
    lock = json.loads((root / "config/mermaid/mermaid.lock.json").read_text())
    assets = root / "ui/shared/src/main/assets/mermaid"
    actual = {p.relative_to(root).as_posix() for p in assets.rglob("*") if p.is_file()}
    expected_assets = {p for p in lock["files"] if p.startswith("ui/shared/src/main/assets/mermaid/")}
    if actual != expected_assets:
        raise ValueError("Diagram asset inventory differs from the reviewed lock")
    for name, digest in lock["files"].items():
        if hashlib.sha256((root / name).read_bytes()).hexdigest() != digest:
            raise ValueError("Diagram asset/license hash mismatch: " + name)
    svg_lock = json.loads((root / "config/svg/dompurify.lock.json").read_text())
    bundle = (assets / "mermaid.tiny.js").read_bytes()
    version = svg_lock["version"].encode("ascii")
    banners = set(re.findall(rb"@license DOMPurify ([\d.]+) \|", bundle))
    if banners != {version} or b'.version="' + version + b'"' not in bundle:
        raise ValueError("Embedded DOMPurify version differs from the SVG sanitizer lock")


def verify_svg(root: Path) -> None:
    lock = json.loads((root / "config/svg/dompurify.lock.json").read_text())
    assets = root / "ui/shared/src/main/assets/svg"
    if {p.name for p in assets.iterdir() if p.is_file()} != {"purify.min.js", "sanitize.js"}:
        raise ValueError("SVG asset inventory differs from the reviewed sources")
    sanitizer = assets / "purify.min.js"
    license_file = assets.parent / "licenses/DOMPurify-LICENSE.txt"
    if set(lock["files"]) != {p.relative_to(root).as_posix() for p in (sanitizer, license_file)}:
        raise ValueError("SVG sanitizer/license lock inventory differs from the reviewed sources")
    banner = f"/*! @license DOMPurify {lock['version']} |".encode()
    for name, digest in lock["files"].items():
        if hashlib.sha256((root / name).read_bytes()).hexdigest() != digest:
            raise ValueError("SVG asset/license hash mismatch: " + name)
    if not sanitizer.read_bytes().startswith(banner):
        raise ValueError("SVG DOMPurify version differs from the lock")


def verify(root: Path) -> None:
    verify_math(root)
    verify_mermaid(root)
    verify_svg(root)


def verify_apk(root: Path, apk: Path) -> None:
    with ZipFile(apk) as archive:
        names = archive.namelist()
        for lockfile in ("config/mermaid/mermaid.lock.json", "config/svg/dompurify.lock.json"):
            lock = json.loads((root / lockfile).read_text())
            for source, digest in lock["files"].items():
                member = Path(source).relative_to("ui/shared/src/main").as_posix()
                if names.count(member) != 1 or hashlib.sha256(archive.read(member)).hexdigest() != digest:
                    raise ValueError(f"{apk.name}: missing, duplicate or changed {member}")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--apk", type=Path, action="append", default=[], help="Check packaged Tiny, DOMPurify and their licenses")
    args = parser.parse_args()
    root = Path(__file__).resolve().parents[1]
    verify(root)
    for apk in args.apk:
        verify_apk(root, apk)
        print(f"Verified packaged diagram assets and licenses in {apk}")
    print("Pinned offline formula/diagram assets and licenses verified.")
