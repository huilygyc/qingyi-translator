"""Standalone Windows EXE Entry Point for QingYi (轻译) with Crash-Safe Hot-Patch Bootloader."""

from __future__ import annotations

import ctypes
import io
import json
import os
import re
import shutil
import sys
import time
from pathlib import Path

# 1. Guard stdout/stderr in windowless (--noconsole) EXE mode so logging/HTTP/ONNX never hit NoneType
if sys.stdout is None:
    sys.stdout = io.StringIO()
if sys.stderr is None:
    sys.stderr = io.StringIO()

BUILTIN_VERSION = "1.5.0"
BUILTIN_BASE_VERSION = "1.5.0"
os.environ.setdefault("QINGYI_BASE_VERSION", BUILTIN_BASE_VERSION)

# Static hints for PyInstaller module graph analysis (never executed at startup so popup stays < 0.3s)
if False:  # pragma: no cover
    import cv2  # noqa: F401
    import ctranslate2  # noqa: F401
    import faster_whisper  # noqa: F401
    import mss  # noqa: F401
    import onnxruntime  # noqa: F401
    import pyaudiowpatch  # noqa: F401
    import rapidocr  # noqa: F401
    import sherpa_onnx  # noqa: F401


def _parse_ver(v: str) -> tuple[int, ...]:
    nums = re.findall(r"\d+", (v or "").strip().lstrip("vV"))
    return tuple(int(x) for x in nums[:4]) if nums else (0,)


def _ver_gt(a: str, b: str) -> bool:
    va, vb = list(_parse_ver(a)), list(_parse_ver(b))
    n = max(len(va), len(vb))
    va.extend([0] * (n - len(va)))
    vb.extend([0] * (n - len(vb)))
    return tuple(va) > tuple(vb)


def _wait_for_old_pid_if_requested() -> None:
    """Allows seamless self-restart after in-app update without colliding with the old single-instance IPC socket."""
    try:
        if "--wait-pid" not in sys.argv:
            return
        idx = sys.argv.index("--wait-pid")
        if idx + 1 >= len(sys.argv):
            return
        old_pid = int(sys.argv[idx + 1])
        if old_pid <= 0 or old_pid == os.getpid():
            return
        if sys.platform == "win32":
            SYNCHRONIZE = 0x00100000
            handle = ctypes.windll.kernel32.OpenProcess(SYNCHRONIZE, False, old_pid)
            if handle:
                try:
                    ctypes.windll.kernel32.WaitForSingleObject(handle, 6000)
                finally:
                    ctypes.windll.kernel32.CloseHandle(handle)
        else:
            time.sleep(0.5)
    except Exception:
        pass


def _activate_hotpatch_if_valid() -> Path | None:
    """
    Prepends <exe_dir>/updates/active to sys.path when a newer, compatible in-app hot-patch is installed.
    If the user later replaced the EXE with an even newer full package, automatically cleans up old patches.
    """
    if not getattr(sys, "frozen", False):
        return None
    exe_dir = Path(sys.executable).resolve().parent
    active_dir = exe_dir / "updates" / "active"
    meta_file = active_dir / "patch_meta.json"
    if not meta_file.exists() or not (active_dir / "anilingo" / "__init__.py").exists():
        return None
    try:
        meta = json.loads(meta_file.read_text(encoding="utf-8"))
        patch_ver = str(meta.get("version") or "").strip()
        min_base = str(meta.get("min_base_version") or "1.5.0").strip()
        if not patch_ver or not _ver_gt(patch_ver, BUILTIN_VERSION):
            # Built-in EXE is already >= this hot-patch; clean up stale patch folder
            shutil.rmtree(active_dir, ignore_errors=True)
            return None
        if _ver_gt(min_base, BUILTIN_BASE_VERSION):
            # Incompatible base binary; ignore patch safely
            return None
        sys.path.insert(0, str(active_dir))
        return active_dir
    except Exception:
        return None


def _load_main_window_class():
    """Imports MainWindow with automatic rollback to built-in bundle if an active hot-patch ever fails."""
    active_patch = _activate_hotpatch_if_valid()
    try:
        from anilingo.main_window import MainWindow

        return MainWindow
    except Exception:
        if active_patch is not None:
            # Quarantine faulty hot-patch and boot cleanly from built-in EXE code
            patch_str = str(active_patch)
            while patch_str in sys.path:
                sys.path.remove(patch_str)
            for mod_name in list(sys.modules.keys()):
                if mod_name == "anilingo" or mod_name.startswith("anilingo."):
                    del sys.modules[mod_name]
            try:
                broken_dir = active_patch.parent / f"broken_{int(time.time())}"
                active_patch.rename(broken_dir)
                backup_dir = active_patch.parent / "backup"
                if backup_dir.exists() and (backup_dir / "anilingo" / "__init__.py").exists():
                    backup_dir.rename(active_patch)
            except Exception:
                pass
            from anilingo.main_window import MainWindow

            return MainWindow
        raise


from PySide6.QtCore import Qt
from PySide6.QtNetwork import QLocalServer, QLocalSocket
from PySide6.QtWidgets import QApplication

SINGLE_INSTANCE_KEY = "AniLingo_Desktop_Panel_IPC_v1"


def main() -> int:
    _wait_for_old_pid_if_requested()

    # Bind custom taskbar icon identity on Windows
    try:
        ctypes.windll.shell32.SetCurrentProcessExplicitAppUserModelID("AniLingo.Translator.Desktop.1.0")
    except Exception:
        pass

    os.environ.setdefault("QT_ENABLE_HIGHDPI_SCALING", "1")
    QApplication.setHighDpiScaleFactorRoundingPolicy(
        Qt.HighDpiScaleFactorRoundingPolicy.PassThrough
    )

    app = QApplication(sys.argv)
    app.setApplicationName("轻译")
    app.setQuitOnLastWindowClosed(False)

    # Single-instance check: if already running, wake up existing Control Panel immediately!
    probe = QLocalSocket()
    probe.connectToServer(SINGLE_INSTANCE_KEY)
    if probe.waitForConnected(220):
        probe.write(b"SHOW_PANEL")
        probe.flush()
        probe.waitForBytesWritten(200)
        probe.disconnectFromServer()
        return 0

    QLocalServer.removeServer(SINGLE_INSTANCE_KEY)
    ipc_server = QLocalServer(app)
    ipc_server.listen(SINGLE_INSTANCE_KEY)

    MainWindow = _load_main_window_class()
    win = MainWindow()
    # Allow in-app updater to release IPC socket cleanly right before relaunching
    win._on_release_single_instance = ipc_server.close
    win.bring_panel_to_front()

    def _on_ipc_conn() -> None:
        conn = ipc_server.nextPendingConnection()
        if conn is not None:
            conn.waitForReadyRead(150)
            _ = conn.readAll()
            conn.close()
            win.bring_panel_to_front()

    ipc_server.newConnection.connect(_on_ipc_conn)
    return app.exec()


if __name__ == "__main__":
    raise SystemExit(main())
