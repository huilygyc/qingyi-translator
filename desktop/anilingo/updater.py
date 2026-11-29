"""
In-App Dual-Tier Auto-Updater for QingYi (轻译):
- Tier 1 (Lightning Hot-Patch, ~60 KB): Downloads QingYi-HotPatch.zip, verifies SHA-256 + Python syntax,
  atomically promotes updates/active with backup rollback, and relaunches cleanly in ~2 seconds.
- Tier 2 (Full Portable Self-Replace): Downloads QingYi-Windows-x64.zip with streaming progress,
  preserves user's data/ directory (config, glossary, history), swaps binaries via a hidden helper,
  and relaunches automatically.
"""

from __future__ import annotations

import hashlib
import json
import os
import re
import shutil
import subprocess
import sys
import threading
import time
import urllib.request
import zipfile
from dataclasses import dataclass
from pathlib import Path
from typing import Callable, Optional, Tuple

from . import GITHUB_REPO, MIN_BASE_VERSION, __version__


def parse_version(version_str: str) -> Tuple[int, ...]:
    """Parses semantic version strings like 'v1.10.2' or '1.5.0' into comparable integer tuples."""
    cleaned = (version_str or "").strip().lstrip("vV")
    nums = re.findall(r"\d+", cleaned)
    if not nums:
        return (0,)
    return tuple(int(n) for n in nums[:4])


def is_newer_version(remote_ver: str, current_ver: str) -> bool:
    """Returns True strictly when remote_ver > current_ver numerically."""
    r = list(parse_version(remote_ver))
    c = list(parse_version(current_ver))
    max_len = max(len(r), len(c))
    r.extend([0] * (max_len - len(r)))
    c.extend([0] * (max_len - len(c)))
    return tuple(r) > tuple(c)


def get_installed_base_version() -> str:
    """Returns the packaged EXE binary version (distinct from hot-patched Python version)."""
    return os.environ.get("QINGYI_BASE_VERSION", "").strip() or __version__


def get_app_root_dir() -> Path:
    if getattr(sys, "frozen", False):
        return Path(sys.executable).resolve().parent
    return Path(__file__).resolve().parent.parent


def format_byte_size(num_bytes: int) -> str:
    if num_bytes <= 0:
        return "未知大小"
    if num_bytes < 1024:
        return f"{num_bytes} B"
    if num_bytes < 1024 * 1024:
        return f"{num_bytes / 1024.0:.1f} KB"
    return f"{num_bytes / (1024.0 * 1024.0):.1f} MB"


def clean_release_notes(raw_md: str) -> str:
    """Formats GitHub Release Markdown into clean, readable plain text for the in-app dialog."""
    if not raw_md:
        return "包含体验优化与问题修复。"
    lines = []
    for raw_line in raw_md.splitlines():
        line = raw_line.strip()
        if not line:
            continue
        # Stop before download/install boilerplate since the app handles installation directly
        if line.startswith("### 下载安装") or line.startswith("## 下载安装"):
            break
        if line.startswith("### "):
            line = line[4:].strip()
            if line in ("更新内容", "更新日志"):
                continue
        line = re.sub(r"\*\*(.+?)\*\*", r"\1", line)
        line = re.sub(r"`([^`]+)`", r"\1", line)
        if line.startswith("- "):
            line = "• " + line[2:].strip()
        lines.append(line)
    return "\n".join(lines).strip() or "包含体验优化与问题修复。"


@dataclass
class UpdateInfo:
    version: str
    tag_name: str
    title: str
    release_notes: str
    html_url: str
    min_base_version: str = "1.5.0"
    hotpatch_url: str = ""
    hotpatch_sha256: str = ""
    hotpatch_size: int = 0
    full_zip_url: str = ""
    full_zip_size: int = 0
    apk_url: str = ""
    apk_size: int = 0

    def preferred_mode(self, base_version: Optional[str] = None) -> str:
        """
        Determines the safest & fastest in-app update mode:
        - 'hotpatch': Tiny ~60 KB Python/UI hot-patch when installed EXE base >= min_base_version.
        - 'full_zip': Full portable package auto-replace when native DLLs/dependencies changed.
        - 'manual': Fallback browser link if no downloadable asset was attached.
        """
        bv = base_version or get_installed_base_version()
        if self.hotpatch_url and not is_newer_version(self.min_base_version, bv):
            return "hotpatch"
        if self.full_zip_url:
            return "full_zip"
        return "manual"

    def preferred_download_size(self, base_version: Optional[str] = None) -> int:
        mode = self.preferred_mode(base_version)
        if mode == "hotpatch":
            return self.hotpatch_size
        if mode == "full_zip":
            return self.full_zip_size
        return 0


def _http_get_json(url: str, timeout: float = 8.0) -> dict:
    req = urllib.request.Request(
        url,
        headers={
            "User-Agent": f"QingYi-Updater/{__version__}",
            "Accept": "application/json",
        },
    )
    with urllib.request.urlopen(req, timeout=timeout) as resp:
        return json.loads(resp.read().decode("utf-8"))


def fetch_latest_release(repo: str = GITHUB_REPO, timeout: float = 8.0) -> UpdateInfo:
    """
    Fetches latest release metadata resiliently:
    1. Direct CDN manifest (zero GitHub API rate-limit!)
    2. GitHub Releases API fallback (works even for releases without manifest asset)
    """
    manifest_url = f"https://github.com/{repo}/releases/latest/download/update_manifest.json"
    api_url = f"https://api.github.com/repos/{repo}/releases/latest"
    fallback_html = f"https://github.com/{repo}/releases/latest"

    last_err: Optional[Exception] = None

    # 1) Try direct update_manifest.json (fast, no API rate limit)
    try:
        m = _http_get_json(manifest_url, timeout=timeout)
        ver = str(m.get("version", "")).strip().lstrip("vV")
        if ver:
            tag = str(m.get("tag_name") or f"v{ver}").strip()
            return UpdateInfo(
                version=ver,
                tag_name=tag,
                title=str(m.get("title") or f"轻译 {tag}"),
                release_notes=clean_release_notes(str(m.get("release_notes") or "")),
                html_url=str(m.get("html_url") or fallback_html),
                min_base_version=str(m.get("min_base_version") or "1.5.0").lstrip("vV"),
                hotpatch_url=str(m.get("hotpatch_url") or ""),
                hotpatch_sha256=str(m.get("hotpatch_sha256") or "").lower(),
                hotpatch_size=int(m.get("hotpatch_size") or 0),
                full_zip_url=str(m.get("full_zip_url") or ""),
                full_zip_size=int(m.get("full_zip_size") or 0),
                apk_url=str(m.get("apk_url") or ""),
                apk_size=int(m.get("apk_size") or 0),
            )
    except Exception as exc:
        last_err = exc

    # 2) Fallback: GitHub Releases API
    try:
        data = _http_get_json(api_url, timeout=timeout)
        tag = str(data.get("tag_name") or "").strip()
        ver = tag.lstrip("vV")
        if not ver:
            raise RuntimeError("Empty tag_name from GitHub API")
        hot_url = ""
        hot_size = 0
        zip_url = ""
        zip_size = 0
        apk_url = ""
        apk_size = 0
        manifest_asset_url = ""

        for asset in data.get("assets", []) or []:
            name = str(asset.get("name") or "")
            dl = str(asset.get("browser_download_url") or "")
            sz = int(asset.get("size") or 0)
            low = name.lower()
            if low == "update_manifest.json":
                manifest_asset_url = dl
            elif "hotpatch" in low and low.endswith(".zip"):
                hot_url, hot_size = dl, sz
            elif low.endswith(".zip") and "windows" in low:
                zip_url, zip_size = dl, sz
            elif low.endswith(".apk"):
                apk_url, apk_size = dl, sz

        hot_sha = ""
        min_base = "1.5.0"
        if manifest_asset_url:
            try:
                m2 = _http_get_json(manifest_asset_url, timeout=5.0)
                hot_sha = str(m2.get("hotpatch_sha256") or "").lower()
                min_base = str(m2.get("min_base_version") or "1.5.0").lstrip("vV")
            except Exception:
                pass

        return UpdateInfo(
            version=ver,
            tag_name=tag,
            title=str(data.get("name") or f"轻译 {tag}"),
            release_notes=clean_release_notes(str(data.get("body") or "")),
            html_url=str(data.get("html_url") or fallback_html),
            min_base_version=min_base,
            hotpatch_url=hot_url,
            hotpatch_sha256=hot_sha,
            hotpatch_size=hot_size,
            full_zip_url=zip_url,
            full_zip_size=zip_size,
            apk_url=apk_url,
            apk_size=apk_size,
        )
    except Exception as exc:
        raise RuntimeError(f"无法连接更新服务器：{exc or last_err}") from exc


def download_file_streaming(
    url: str,
    dest_path: Path,
    on_progress: Optional[Callable[[int, int, float], None]] = None,
    cancel_event: Optional[threading.Event] = None,
    timeout: float = 20.0,
) -> str:
    """Streams a remote file to dest_path safely with SHA-256 hashing, speed reporting, and cancellation."""
    dest_path.parent.mkdir(parents=True, exist_ok=True)
    part_path = dest_path.with_suffix(dest_path.suffix + ".part")
    if part_path.exists():
        part_path.unlink(missing_ok=True)

    req = urllib.request.Request(url, headers={"User-Agent": f"QingYi-Updater/{__version__}"})
    hasher = hashlib.sha256()
    downloaded = 0
    t_start = time.monotonic()
    last_emit = 0.0

    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            total = int(resp.headers.get("Content-Length") or 0)
            with open(part_path, "wb") as fp:
                while True:
                    if cancel_event is not None and cancel_event.is_set():
                        raise InterruptedError("已取消下载")
                    chunk = resp.read(65536)
                    if not chunk:
                        break
                    fp.write(chunk)
                    hasher.update(chunk)
                    downloaded += len(chunk)
                    now = time.monotonic()
                    if on_progress is not None and (now - last_emit >= 0.08 or (total > 0 and downloaded >= total)):
                        elapsed = max(0.05, now - t_start)
                        on_progress(downloaded, total, downloaded / elapsed)
                        last_emit = now

        if dest_path.exists():
            dest_path.unlink(missing_ok=True)
        part_path.replace(dest_path)
        return hasher.hexdigest().lower()
    except Exception:
        part_path.unlink(missing_ok=True)
        raise


def _safe_extract_zip(zip_path: Path, target_dir: Path) -> None:
    """Extracts zip into target_dir while blocking Zip-Slip path traversal."""
    target_dir.mkdir(parents=True, exist_ok=True)
    base_resolved = target_dir.resolve()
    with zipfile.ZipFile(zip_path, "r") as zf:
        bad = zf.testzip()
        if bad is not None:
            raise ValueError(f"更新包校验损坏：{bad}")
        for member in zf.infolist():
            dest = (target_dir / member.filename).resolve()
            if not str(dest).startswith(str(base_resolved)):
                raise ValueError(f"非法压缩路径：{member.filename}")
        zf.extractall(target_dir)


def apply_hotpatch_zip(
    zip_path: Path,
    app_dir: Path,
    expected_sha256: str = "",
    actual_sha256: str = "",
    target_version: str = "",
    min_base_version: str = MIN_BASE_VERSION,
) -> Path:
    """
    Validates and atomically installs a lightweight Python hot-patch under <app_dir>/updates/active.
    Verifies SHA-256 + compiles every .py file before swapping, keeping <app_dir>/updates/backup for rollback.
    """
    if expected_sha256:
        digest = actual_sha256.lower() if actual_sha256 else hashlib.sha256(zip_path.read_bytes()).hexdigest().lower()
        if digest != expected_sha256.lower():
            raise ValueError("热更新包 SHA-256 校验失败，已中止安装")

    updates_dir = app_dir / "updates"
    updates_dir.mkdir(parents=True, exist_ok=True)
    staging = updates_dir / f"staging_patch_{int(time.time() * 1000)}"

    try:
        _safe_extract_zip(zip_path, staging)

        # Locate anilingo package root inside extracted archive
        pkg_root = staging
        if not (pkg_root / "anilingo" / "__init__.py").exists():
            # Allow one wrapper directory
            for sub in staging.iterdir():
                if sub.is_dir() and (sub / "anilingo" / "__init__.py").exists():
                    pkg_root = sub
                    break
        anilingo_dir = pkg_root / "anilingo"
        if not (anilingo_dir / "__init__.py").exists():
            raise ValueError("热更新包缺少核心程序目录 anilingo/")

        # Compile-check EVERY .py file before touching live installation
        py_files = list(anilingo_dir.rglob("*.py"))
        if len(py_files) < 4:
            raise ValueError("热更新包内容不完整")
        for pyf in py_files:
            src = pyf.read_text(encoding="utf-8")
            compile(src, str(pyf), "exec")

        # Write canonical patch_meta.json
        meta_path = pkg_root / "patch_meta.json"
        meta = {}
        if meta_path.exists():
            try:
                meta = json.loads(meta_path.read_text(encoding="utf-8"))
            except Exception:
                meta = {}
        if target_version:
            meta["version"] = target_version.lstrip("vV")
        meta.setdefault("min_base_version", min_base_version.lstrip("vV"))
        meta["applied_at"] = time.time()
        meta_path.write_text(json.dumps(meta, ensure_ascii=False, indent=2), encoding="utf-8")

        active_dir = updates_dir / "active"
        backup_dir = updates_dir / "backup"
        if backup_dir.exists():
            shutil.rmtree(backup_dir, ignore_errors=True)
        if active_dir.exists():
            active_dir.rename(backup_dir)

        try:
            pkg_root.rename(active_dir)
        except Exception:
            if backup_dir.exists() and not active_dir.exists():
                backup_dir.rename(active_dir)
            raise

        if staging.exists() and staging != active_dir:
            shutil.rmtree(staging, ignore_errors=True)
        return active_dir
    except Exception:
        shutil.rmtree(staging, ignore_errors=True)
        raise


def prepare_full_zip_update(zip_path: Path, app_dir: Path) -> Path:
    """
    Extracts full QingYi-Windows-x64.zip into staging and generates a hidden PowerShell updater
    that waits for this EXE to exit, preserves data/, replaces binaries cleanly, and relaunches 轻译.exe.
    """
    updates_dir = app_dir / "updates"
    updates_dir.mkdir(parents=True, exist_ok=True)
    staging = updates_dir / f"staging_full_{int(time.time() * 1000)}"
    _safe_extract_zip(zip_path, staging)

    # Locate the folder containing 轻译.exe
    payload_dir: Optional[Path] = None
    if (staging / "轻译.exe").exists():
        payload_dir = staging
    else:
        for sub in staging.iterdir():
            if sub.is_dir() and (sub / "轻译.exe").exists():
                payload_dir = sub
                break
    if payload_dir is None:
        shutil.rmtree(staging, ignore_errors=True)
        raise ValueError("完整更新包中未找到 轻译.exe")

    exe_name = Path(sys.executable).name if getattr(sys, "frozen", False) else "轻译.exe"
    script_path = updates_dir / "apply_full_update.ps1"

    # Escape single quotes for PowerShell literal strings
    def ps_q(p: Path | str) -> str:
        return "'" + str(p).replace("'", "''") + "'"

    ps_script = f"""param([int]$ParentPid = 0)
$ErrorActionPreference = 'Continue'
$appDir = {ps_q(app_dir)}
$payloadDir = {ps_q(payload_dir)}
$stagingRoot = {ps_q(staging)}
$exePath = Join-Path $appDir {ps_q(exe_name)}

if ($ParentPid -gt 0) {{
    for ($i = 0; $i -lt 80; $i++) {{
        $p = Get-Process -Id $ParentPid -ErrorAction SilentlyContinue
        if (-not $p) {{ break }}
        Start-Sleep -Milliseconds 250
    }}
}}
Start-Sleep -Milliseconds 400

# Remove obsolete hot-patch folder since full binary includes latest code
$activePatch = Join-Path (Join-Path $appDir 'updates') 'active'
if (Test-Path $activePatch) {{
    Remove-Item -Recurse -Force $activePatch -ErrorAction SilentlyContinue
}}

# Replace binaries & _internal while preserving user's data/ directory 100% intact
Get-ChildItem -LiteralPath $payloadDir | ForEach-Object {{
    if ($_.Name -ieq 'data') {{ return }}
    $dest = Join-Path $appDir $_.Name
    for ($retry = 0; $retry -lt 8; $retry++) {{
        try {{
            if ($_.PSIsContainer) {{
                if (Test-Path $dest) {{
                    Remove-Item -LiteralPath $dest -Recurse -Force -ErrorAction Stop
                }}
                Copy-Item -LiteralPath $_.FullName -Destination $dest -Recurse -Force -ErrorAction Stop
            }} else {{
                Copy-Item -LiteralPath $_.FullName -Destination $dest -Force -ErrorAction Stop
            }}
            break
        }} catch {{
            Start-Sleep -Milliseconds 350
        }}
    }}
}}

if (Test-Path $exePath) {{
    Start-Process -FilePath $exePath -WorkingDirectory $appDir
}}

Start-Sleep -Milliseconds 600
Remove-Item -LiteralPath $stagingRoot -Recurse -Force -ErrorAction SilentlyContinue
Remove-Item -LiteralPath $MyInvocation.MyCommand.Path -Force -ErrorAction SilentlyContinue
"""
    script_path.write_text(ps_script, encoding="utf-8-sig")
    return script_path


def launch_full_update_helper(script_path: Path, parent_pid: int) -> None:
    creation_flags = 0
    if sys.platform == "win32":
        creation_flags = getattr(subprocess, "CREATE_NO_WINDOW", 0x08000000) | getattr(
            subprocess, "DETACHED_PROCESS", 0x00000008
        )
    subprocess.Popen(
        [
            "powershell.exe",
            "-NoProfile",
            "-ExecutionPolicy",
            "Bypass",
            "-WindowStyle",
            "Hidden",
            "-File",
            str(script_path),
            "-ParentPid",
            str(parent_pid),
        ],
        creationflags=creation_flags,
        close_fds=True,
    )


def relaunch_self_after_hotpatch(old_pid: int) -> None:
    """Detaches a fresh instance of the current EXE that waits for old_pid to close before starting."""
    creation_flags = 0
    if sys.platform == "win32":
        creation_flags = getattr(subprocess, "DETACHED_PROCESS", 0x00000008) | getattr(
            subprocess, "CREATE_NEW_PROCESS_GROUP", 0x00000200
        )
    if getattr(sys, "frozen", False):
        cmd = [sys.executable, "--wait-pid", str(old_pid)]
    else:
        cmd = [sys.executable, str(Path(__file__).resolve().parent.parent / "run_desktop.py"), "--wait-pid", str(old_pid)]
    subprocess.Popen(cmd, cwd=str(get_app_root_dir()), creationflags=creation_flags, close_fds=True)
