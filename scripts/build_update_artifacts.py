"""
Builds QingYi-HotPatch.zip (~60 KB) and update_manifest.json for zero-browser in-app auto-updates.
Run locally or inside .github/workflows/release.yml after packaging QingYi-Windows-x64.zip.
"""

from __future__ import annotations

import argparse
import hashlib
import json
import sys
import time
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "desktop"))

from anilingo import GITHUB_REPO, MIN_BASE_VERSION, __version__  # noqa: E402


def sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with open(path, "rb") as fp:
        for chunk in iter(lambda: fp.read(65536), b""):
            h.update(chunk)
    return h.hexdigest().lower()


def build_hotpatch_zip(out_zip: Path, version: str, min_base_version: str) -> tuple[str, int]:
    pkg_dir = ROOT / "desktop" / "anilingo"
    if not (pkg_dir / "__init__.py").exists():
        raise FileNotFoundError(f"Missing package directory: {pkg_dir}")

    out_zip.parent.mkdir(parents=True, exist_ok=True)
    meta = {
        "version": version.lstrip("vV"),
        "min_base_version": min_base_version.lstrip("vV"),
        "built_at": int(time.time()),
    }

    with zipfile.ZipFile(out_zip, "w", compression=zipfile.ZIP_DEFLATED, compresslevel=9) as zf:
        zf.writestr("patch_meta.json", json.dumps(meta, ensure_ascii=False, indent=2))
        for py_file in sorted(pkg_dir.rglob("*.py")):
            if "__pycache__" in py_file.parts:
                continue
            rel = py_file.relative_to(ROOT / "desktop").as_posix()
            zf.write(py_file, arcname=rel)

    return sha256_file(out_zip), out_zip.stat().st_size


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--tag", default=f"v{__version__}")
    parser.add_argument("--title", default="")
    parser.add_argument("--notes-file", default="")
    parser.add_argument("--out-dir", default=str(ROOT))
    parser.add_argument("--full-zip", default=str(ROOT / "QingYi-Windows-x64.zip"))
    parser.add_argument("--apk", default=str(ROOT / "downloads" / "QingYi-Android.apk"))
    args = parser.parse_args()

    tag = args.tag.strip() or f"v{__version__}"
    version = tag.lstrip("vV")
    out_dir = Path(args.out_dir).resolve()
    hotpatch_zip = out_dir / "QingYi-HotPatch.zip"
    manifest_path = out_dir / "update_manifest.json"

    hot_sha, hot_size = build_hotpatch_zip(hotpatch_zip, version=version, min_base_version=MIN_BASE_VERSION)

    full_zip_path = Path(args.full_zip)
    apk_path = Path(args.apk)
    full_zip_size = full_zip_path.stat().st_size if full_zip_path.exists() else 0
    apk_size = apk_path.stat().st_size if apk_path.exists() else 0

    notes = ""
    if args.notes_file and Path(args.notes_file).exists():
        notes = Path(args.notes_file).read_text(encoding="utf-8").strip()

    base_dl = f"https://github.com/{GITHUB_REPO}/releases/download/{tag}"
    manifest = {
        "version": version,
        "tag_name": tag,
        "title": args.title.strip() or f"轻译 {tag}",
        "min_base_version": MIN_BASE_VERSION,
        "release_notes": notes,
        "html_url": f"https://github.com/{GITHUB_REPO}/releases/tag/{tag}",
        "hotpatch_url": f"{base_dl}/QingYi-HotPatch.zip",
        "hotpatch_sha256": hot_sha,
        "hotpatch_size": hot_size,
        "full_zip_url": f"{base_dl}/QingYi-Windows-x64.zip",
        "full_zip_size": full_zip_size,
        "apk_url": f"{base_dl}/QingYi-Android.apk",
        "apk_size": apk_size,
    }
    manifest_path.write_text(json.dumps(manifest, ensure_ascii=False, indent=2), encoding="utf-8")
    print(f"Built {hotpatch_zip.name} ({hot_size} bytes, sha256={hot_sha[:12]}...) & {manifest_path.name}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
