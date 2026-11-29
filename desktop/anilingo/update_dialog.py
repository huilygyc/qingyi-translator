"""Clean Light-Mode In-App Update Dialog with Live Progress, Cancellation & Zero-Browser One-Click Apply."""

from __future__ import annotations

import sys
import threading
import webbrowser
from pathlib import Path
from typing import Optional

from PySide6.QtCore import Qt, Signal
from PySide6.QtWidgets import (
    QDialog,
    QFrame,
    QHBoxLayout,
    QLabel,
    QPlainTextEdit,
    QProgressBar,
    QPushButton,
    QVBoxLayout,
    QWidget,
)

from . import __version__
from .updater import (
    UpdateInfo,
    apply_hotpatch_zip,
    download_file_streaming,
    format_byte_size,
    get_app_root_dir,
    prepare_full_zip_update,
)


class UpdateDialog(QDialog):
    """Sleek light-mode in-app updater dialog supporting instant hot-patch & full portable self-replace."""

    # Signals emitted from background download/install thread back to GUI thread
    _progress_sig = Signal(int, int, float)
    _stage_sig = Signal(str, bool)  # (message, indeterminate)
    _error_sig = Signal(str)
    _ready_restart_sig = Signal(str, str)  # (mode: 'hotpatch' | 'full_zip', payload_path)

    version_skipped = Signal(str)
    request_apply_and_restart = Signal(str, str)  # (mode, payload_path)

    def __init__(self, info: UpdateInfo, parent: Optional[QWidget] = None) -> None:
        super().__init__(parent)
        self.info = info
        self._mode = info.preferred_mode()
        self._downloading = False
        self._cancel_event = threading.Event()

        self.setWindowTitle(f"轻译更新 — v{info.version}")
        self.setModal(True)
        self.setFixedWidth(520)
        self.setStyleSheet(
            """
            QDialog {
                background-color: #F5F7FA;
            }
            QFrame#updCard {
                background-color: #FFFFFF;
                border: 1px solid #E2E8F0;
                border-radius: 14px;
            }
            QLabel#updTitle {
                color: #0F172A;
                font-size: 17px;
                font-weight: 700;
            }
            QLabel#updBadge {
                background-color: #EFF6FF;
                color: #2563EB;
                border: 1px solid #BFDBFE;
                border-radius: 10px;
                padding: 3px 10px;
                font-size: 11.5px;
                font-weight: 600;
            }
            QLabel#updSub {
                color: #64748B;
                font-size: 12px;
            }
            QPlainTextEdit#updNotes {
                background-color: #F8FAFC;
                color: #334155;
                border: 1px solid #E2E8F0;
                border-radius: 10px;
                padding: 10px 12px;
                font-size: 12.5px;
            }
            QProgressBar {
                background-color: #E2E8F0;
                border: none;
                border-radius: 4px;
                max-height: 8px;
                min-height: 8px;
            }
            QProgressBar::chunk {
                background-color: #2563EB;
                border-radius: 4px;
            }
            QPushButton {
                background-color: #F1F5F9;
                color: #334155;
                border: 1px solid #DCE2EC;
                border-radius: 8px;
                padding: 7px 14px;
                font-size: 12.5px;
                font-weight: 600;
            }
            QPushButton:hover {
                background-color: #E2E8F0;
                color: #0F172A;
            }
            QPushButton#primaryBtn {
                background-color: #2563EB;
                color: #FFFFFF;
                border: 1px solid #2563EB;
                padding: 7px 18px;
            }
            QPushButton#primaryBtn:hover {
                background-color: #1D4ED8;
                border: 1px solid #1D4ED8;
            }
            QPushButton#primaryBtn:disabled {
                background-color: #93C5FD;
                border-color: #93C5FD;
            }
            QPushButton#ghostBtn {
                background: transparent;
                border: none;
                color: #64748B;
                padding: 6px 8px;
                font-weight: 500;
            }
            QPushButton#ghostBtn:hover {
                color: #0F172A;
                background-color: #F1F5F9;
            }
            """
        )

        outer = QVBoxLayout(self)
        outer.setContentsMargins(16, 16, 16, 16)

        card = QFrame()
        card.setObjectName("updCard")
        lay = QVBoxLayout(card)
        lay.setContentsMargins(22, 20, 22, 18)
        lay.setSpacing(12)

        # Header + mode pill
        hdr = QHBoxLayout()
        title_lbl = QLabel(f"发现新版本  v{info.version}")
        title_lbl.setObjectName("updTitle")
        hdr.addWidget(title_lbl)
        hdr.addSpacing(8)

        size_bytes = info.preferred_download_size()
        size_txt = format_byte_size(size_bytes)
        if self._mode == "hotpatch":
            badge_txt = f"增量极速更新 · {size_txt}" if size_bytes > 0 else "增量极速更新"
        elif self._mode == "full_zip":
            badge_txt = f"完整包自动更新 · {size_txt}" if size_bytes > 0 else "完整包自动更新"
        else:
            badge_txt = "前往发布页下载"
        badge = QLabel(badge_txt)
        badge.setObjectName("updBadge")
        hdr.addWidget(badge)
        hdr.addStretch()
        lay.addLayout(hdr)

        sub_lbl = QLabel(f"当前版本 v{__version__}  ·  更新自动保留你的全部配置、词表与翻译历史")
        sub_lbl.setObjectName("updSub")
        lay.addWidget(sub_lbl)

        # Release notes
        notes = QPlainTextEdit(info.release_notes)
        notes.setObjectName("updNotes")
        notes.setReadOnly(True)
        notes.setMinimumHeight(140)
        notes.setMaximumHeight(220)
        lay.addWidget(notes)

        # Progress container (revealed when downloading/applying)
        self.prog_wrap = QWidget()
        p_lay = QVBoxLayout(self.prog_wrap)
        p_lay.setContentsMargins(0, 4, 0, 2)
        p_lay.setSpacing(6)
        self.prog_bar = QProgressBar()
        self.prog_bar.setTextVisible(False)
        self.prog_bar.setRange(0, 100)
        self.prog_bar.setValue(0)
        self.status_lbl = QLabel("")
        self.status_lbl.setWordWrap(True)
        self.status_lbl.setStyleSheet("color: #475569; font-size: 12px;")
        p_lay.addWidget(self.prog_bar)
        p_lay.addWidget(self.status_lbl)
        self.prog_wrap.hide()
        lay.addWidget(self.prog_wrap)

        # Action row
        btn_row = QHBoxLayout()
        btn_row.setSpacing(8)

        self.btn_skip = QPushButton("跳过此版本")
        self.btn_skip.setObjectName("ghostBtn")
        self.btn_skip.clicked.connect(self._on_skip)

        self.btn_web = QPushButton("网页查看")
        self.btn_web.setObjectName("ghostBtn")
        self.btn_web.clicked.connect(lambda: webbrowser.open(self.info.html_url))

        self.btn_later = QPushButton("稍后提醒")
        self.btn_later.clicked.connect(self._on_later_or_cancel)

        primary_label = "立即更新并重启" if self._mode in ("hotpatch", "full_zip") else "前往下载"
        self.btn_update = QPushButton(primary_label)
        self.btn_update.setObjectName("primaryBtn")
        self.btn_update.clicked.connect(self._on_start_update)

        btn_row.addWidget(self.btn_skip)
        btn_row.addWidget(self.btn_web)
        btn_row.addStretch()
        btn_row.addWidget(self.btn_later)
        btn_row.addWidget(self.btn_update)
        lay.addLayout(btn_row)

        outer.addWidget(card)

        self._progress_sig.connect(self._on_progress)
        self._stage_sig.connect(self._on_stage)
        self._error_sig.connect(self._on_error)
        self._ready_restart_sig.connect(self._on_ready_restart)

    def _on_skip(self) -> None:
        if self._downloading:
            return
        self.version_skipped.emit(self.info.version)
        self.reject()

    def _on_later_or_cancel(self) -> None:
        if self._downloading:
            self._cancel_event.set()
            self.status_lbl.setText("正在取消下载...")
            self.btn_later.setEnabled(False)
            return
        self.reject()

    def _on_start_update(self) -> None:
        if self._mode == "manual":
            webbrowser.open(self.info.html_url)
            self.accept()
            return

        if not getattr(sys, "frozen", False):
            self.prog_wrap.show()
            self.prog_bar.setRange(0, 100)
            self.prog_bar.setValue(0)
            self.status_lbl.setStyleSheet("color: #2563EB; font-size: 12px;")
            self.status_lbl.setText("当前为源码调试模式，自动替换仅对打包后的 轻译.exe 生效；你可直接 git pull 或点击「网页查看」。")
            return

        self._downloading = True
        self._cancel_event.clear()
        self.prog_wrap.show()
        self.prog_bar.setRange(0, 100)
        self.prog_bar.setValue(0)
        self.status_lbl.setStyleSheet("color: #475569; font-size: 12px;")
        self.status_lbl.setText("正在连接更新服务器...")
        self.btn_update.setEnabled(False)
        self.btn_skip.setEnabled(False)
        self.btn_later.setText("取消下载")

        threading.Thread(target=self._run_update_worker, daemon=True, name="InAppUpdater").start()

    def _run_update_worker(self) -> None:
        app_dir = get_app_root_dir()
        updates_dir = app_dir / "updates"
        updates_dir.mkdir(parents=True, exist_ok=True)
        dl_path: Optional[Path] = None

        try:
            if self._mode == "hotpatch":
                dl_path = updates_dir / f"hotpatch_{self.info.version}.zip"
                self._stage_sig.emit("正在下载增量热更新包...", False)
                actual_sha = download_file_streaming(
                    self.info.hotpatch_url,
                    dl_path,
                    on_progress=lambda d, t, spd: self._progress_sig.emit(d, t, spd),
                    cancel_event=self._cancel_event,
                )
                self._stage_sig.emit("正在校验文件完整性与代码安全...", True)
                apply_hotpatch_zip(
                    dl_path,
                    app_dir,
                    expected_sha256=self.info.hotpatch_sha256,
                    actual_sha256=actual_sha,
                    target_version=self.info.version,
                    min_base_version=self.info.min_base_version,
                )
                dl_path.unlink(missing_ok=True)
                self._stage_sig.emit("更新已就绪，正在自动重启轻译...", True)
                self._ready_restart_sig.emit("hotpatch", "")
            else:
                dl_path = updates_dir / f"full_{self.info.version}.zip"
                self._stage_sig.emit("正在下载新版完整便携包...", False)
                download_file_streaming(
                    self.info.full_zip_url,
                    dl_path,
                    on_progress=lambda d, t, spd: self._progress_sig.emit(d, t, spd),
                    cancel_event=self._cancel_event,
                    timeout=30.0,
                )
                self._stage_sig.emit("正在解压并准备自动替换程序文件（保留个人配置）...", True)
                script_path = prepare_full_zip_update(dl_path, app_dir)
                dl_path.unlink(missing_ok=True)
                self._stage_sig.emit("准备完成，正在重启并应用更新...", True)
                self._ready_restart_sig.emit("full_zip", str(script_path))
        except InterruptedError:
            if dl_path is not None:
                dl_path.unlink(missing_ok=True)
            self._error_sig.emit("下载已取消。")
        except Exception as exc:
            if dl_path is not None:
                dl_path.unlink(missing_ok=True)
            self._error_sig.emit(f"更新失败：{exc}（可重试或点击“网页查看”手动下载）")

    def _on_progress(self, downloaded: int, total: int, speed_bps: float) -> None:
        spd_txt = f"{format_byte_size(int(speed_bps))}/s" if speed_bps > 0 else ""
        if total > 0:
            pct = min(100, int(downloaded * 100 / total))
            self.prog_bar.setRange(0, 100)
            self.prog_bar.setValue(pct)
            self.status_lbl.setText(
                f"正在下载更新包... {format_byte_size(downloaded)} / {format_byte_size(total)}  ({pct}%  {spd_txt})"
            )
        else:
            self.prog_bar.setRange(0, 0)
            self.status_lbl.setText(f"正在下载更新包... 已下载 {format_byte_size(downloaded)}  {spd_txt}")

    def _on_stage(self, msg: str, indeterminate: bool) -> None:
        self.status_lbl.setStyleSheet("color: #2563EB; font-size: 12px;")
        self.status_lbl.setText(msg)
        if indeterminate:
            self.prog_bar.setRange(0, 0)

    def _on_error(self, err_msg: str) -> None:
        self._downloading = False
        self.prog_bar.setRange(0, 100)
        self.prog_bar.setValue(0)
        self.status_lbl.setStyleSheet("color: #DC2626; font-size: 12px;")
        self.status_lbl.setText(err_msg)
        self.btn_update.setEnabled(True)
        self.btn_update.setText("重试更新")
        self.btn_skip.setEnabled(True)
        self.btn_later.setEnabled(True)
        self.btn_later.setText("稍后提醒")

    def _on_ready_restart(self, mode: str, payload_path: str) -> None:
        self._downloading = False
        self.request_apply_and_restart.emit(mode, payload_path)
        self.accept()

    def closeEvent(self, event) -> None:
        if self._downloading:
            self._cancel_event.set()
        super().closeEvent(event)
