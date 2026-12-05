"""Interactive PySide6 Phone Simulator GUI matching the Android MainScreen.kt UI.

Lets you visually test the full Android Phone -> Windows PC flow on your desktop
using the real UDP discovery and TCP transfer engine before building an APK.
"""

from __future__ import annotations

import sys
import threading
from pathlib import Path
from typing import Any

from PySide6.QtCore import QObject, Qt, Signal
from PySide6.QtGui import QFont
from PySide6.QtWidgets import (
    QApplication,
    QFileDialog,
    QFrame,
    QHBoxLayout,
    QLabel,
    QLineEdit,
    QListWidget,
    QListWidgetItem,
    QMainWindow,
    QProgressBar,
    QPushButton,
    QVBoxLayout,
    QWidget,
)

REPO_ROOT = Path(__file__).resolve().parent.parent
if str(REPO_ROOT) not in sys.path:
    sys.path.insert(0, str(REPO_ROOT))

from desktop.constants import DEFAULT_TCP_PORT, DEFAULT_UDP_PORT  # noqa: E402
from desktop.network.discovery import discover_receivers  # noqa: E402
from desktop.transfer.integrity import format_bytes, format_speed  # noqa: E402
from desktop.transfer.sender import send_files  # noqa: E402


class _PhoneBridge(QObject):
    scan_finished = Signal(list)
    progress_updated = Signal(int, int, str, int, int, float)
    transfer_succeeded = Signal(list, int)
    transfer_failed = Signal(str)


class PhoneSimulatorWindow(QMainWindow):
    """Phone-sized GUI simulator for testing transfers to Windows Receiver."""

    def __init__(
        self,
        udp_port: int = DEFAULT_UDP_PORT,
        auto_scan: bool = True,
    ) -> None:
        super().__init__()
        self.setWindowTitle("FlashTransfer — Phone Simulator")
        self.resize(400, 740)

        self._udp_port = udp_port
        self._receivers: list[dict[str, Any]] = []
        self._selected_receiver: dict[str, Any] | None = None
        self._selected_files: list[Path] = []
        self._is_sending = False

        self._bridge = _PhoneBridge()
        self._bridge.scan_finished.connect(self._on_scan_finished)
        self._bridge.progress_updated.connect(self._on_progress_updated)
        self._bridge.transfer_succeeded.connect(self._on_transfer_succeeded)
        self._bridge.transfer_failed.connect(self._on_transfer_failed)

        self._build_ui()
        self._apply_styles()
        if auto_scan:
            self._start_scan()

    def _build_ui(self) -> None:
        root = QWidget()
        layout = QVBoxLayout(root)
        layout.setContentsMargins(16, 16, 16, 16)
        layout.setSpacing(12)

        # Status bar mimic
        top_bar = QHBoxLayout()
        phone_badge = QLabel("Android Phone Simulator")
        phone_badge.setObjectName("MutedText")
        wifi_badge = QLabel("Wi-Fi")
        wifi_badge.setObjectName("MutedText")
        top_bar.addWidget(phone_badge)
        top_bar.addStretch()
        top_bar.addWidget(wifi_badge)
        layout.addLayout(top_bar)

        title = QLabel("⚡ FlashTransfer")
        title_font = QFont()
        title_font.setPointSize(16)
        title_font.setBold(True)
        title.setFont(title_font)
        subtitle = QLabel("Send files from Android to your Windows PC over Wi-Fi")
        subtitle.setObjectName("MutedText")
        subtitle.setWordWrap(True)
        layout.addWidget(title)
        layout.addWidget(subtitle)

        # 1. Select Windows PC
        pc_card = QFrame()
        pc_card.setObjectName("Card")
        pc_layout = QVBoxLayout(pc_card)
        pc_layout.setSpacing(8)

        pc_header = QHBoxLayout()
        pc_title = QLabel("1. Select Windows PC")
        pc_title.setObjectName("SectionTitle")
        self._scan_btn = QPushButton("Scan Wi-Fi")
        self._scan_btn.setObjectName("SecondaryBtn")
        self._scan_btn.clicked.connect(self._start_scan)
        pc_header.addWidget(pc_title)
        pc_header.addStretch()
        pc_header.addWidget(self._scan_btn)
        pc_layout.addLayout(pc_header)

        self._scan_status = QLabel("Tap Scan Wi-Fi to find nearby Windows PC...")
        self._scan_status.setObjectName("MutedText")
        pc_layout.addWidget(self._scan_status)

        self._pc_list = QListWidget()
        self._pc_list.setMaximumHeight(95)
        self._pc_list.itemClicked.connect(self._on_pc_clicked)
        pc_layout.addWidget(self._pc_list)

        manual_label = QLabel("Or enter PC IP manually:")
        manual_label.setObjectName("MutedText")
        pc_layout.addWidget(manual_label)

        manual_row = QHBoxLayout()
        self._ip_input = QLineEdit()
        self._ip_input.setPlaceholderText("192.168.1.50")
        self._ip_input.textChanged.connect(self._update_send_enabled)
        self._port_input = QLineEdit(str(DEFAULT_TCP_PORT))
        self._port_input.setFixedWidth(72)
        manual_row.addWidget(self._ip_input, 1)
        manual_row.addWidget(self._port_input)
        pc_layout.addLayout(manual_row)
        layout.addWidget(pc_card)

        # 2. Choose Files
        files_card = QFrame()
        files_card.setObjectName("Card")
        files_layout = QVBoxLayout(files_card)
        files_layout.setSpacing(8)

        files_title = QLabel("2. Choose Files")
        files_title.setObjectName("SectionTitle")
        files_layout.addWidget(files_title)

        btn_row = QHBoxLayout()
        pick_btn = QPushButton("Pick Files")
        pick_btn.clicked.connect(self._pick_files)
        self._clear_btn = QPushButton("Clear")
        self._clear_btn.setObjectName("SecondaryBtn")
        self._clear_btn.setVisible(False)
        self._clear_btn.clicked.connect(self._clear_files)
        btn_row.addWidget(pick_btn, 1)
        btn_row.addWidget(self._clear_btn)
        files_layout.addLayout(btn_row)

        self._files_summary = QLabel("No files selected yet.")
        self._files_summary.setObjectName("MutedText")
        self._files_summary.setWordWrap(True)
        files_layout.addWidget(self._files_summary)

        self._files_list = QListWidget()
        self._files_list.setMaximumHeight(110)
        files_layout.addWidget(self._files_list)
        layout.addWidget(files_card)

        # 3. Transfer
        send_card = QFrame()
        send_card.setObjectName("Card")
        send_layout = QVBoxLayout(send_card)
        send_layout.setSpacing(8)

        send_title = QLabel("3. Transfer")
        send_title.setObjectName("SectionTitle")
        send_layout.addWidget(send_title)

        self._send_btn = QPushButton("Send to Windows PC")
        self._send_btn.setObjectName("SendBtn")
        self._send_btn.setEnabled(False)
        self._send_btn.clicked.connect(self._start_send)
        send_layout.addWidget(self._send_btn)

        self._progress_bar = QProgressBar()
        self._progress_bar.setRange(0, 100)
        self._progress_bar.setValue(0)
        send_layout.addWidget(self._progress_bar)

        self._transfer_status = QLabel("Ready to send.")
        self._transfer_status.setObjectName("MutedText")
        self._transfer_status.setWordWrap(True)
        send_layout.addWidget(self._transfer_status)
        layout.addWidget(send_card)

        layout.addStretch()
        self.setCentralWidget(root)

    def _apply_styles(self) -> None:
        self.setStyleSheet(
            """
            QMainWindow, QWidget {
                background-color: #0f172a;
                color: #e2e8f0;
                font-family: "Segoe UI", sans-serif;
                font-size: 13px;
            }
            QFrame#Card {
                background-color: #1e293b;
                border: 1px solid #334155;
                border-radius: 12px;
                padding: 10px;
            }
            QLabel#SectionTitle {
                color: #f8fafc;
                font-weight: 600;
            }
            QLabel#MutedText {
                color: #94a3b8;
                font-size: 12px;
            }
            QLineEdit {
                background-color: #0f172a;
                border: 1px solid #334155;
                border-radius: 6px;
                padding: 6px 8px;
                color: #f8fafc;
            }
            QListWidget {
                background-color: #0f172a;
                border: 1px solid #334155;
                border-radius: 8px;
                padding: 4px;
            }
            QListWidget::item {
                padding: 6px;
                border-radius: 4px;
            }
            QListWidget::item:selected {
                background-color: #1d4ed8;
                color: #ffffff;
            }
            QPushButton {
                background-color: #2563eb;
                color: #ffffff;
                border: none;
                border-radius: 7px;
                padding: 7px 12px;
                font-weight: 600;
            }
            QPushButton:hover {
                background-color: #1d4ed8;
            }
            QPushButton#SecondaryBtn {
                background-color: #0f172a;
                border: 1px solid #334155;
                color: #e2e8f0;
            }
            QPushButton#SendBtn {
                background-color: #22c55e;
                color: #052e16;
                font-weight: 700;
                padding: 9px;
            }
            QPushButton#SendBtn:disabled {
                background-color: #14532d;
                color: #64748b;
            }
            QProgressBar {
                background-color: #0f172a;
                border: 1px solid #334155;
                border-radius: 6px;
                height: 18px;
                text-align: center;
                color: #f8fafc;
            }
            QProgressBar::chunk {
                background-color: #22c55e;
                border-radius: 5px;
            }
            """
        )

    def _start_scan(self) -> None:
        self._scan_btn.setEnabled(False)
        self._scan_status.setText("Scanning Wi-Fi for Windows PC...")

        def _worker() -> None:
            peers = discover_receivers(udp_port=self._udp_port, timeout=1.8)
            self._bridge.scan_finished.emit(peers)

        threading.Thread(target=_worker, daemon=True).start()

    def _on_scan_finished(self, peers: list[dict[str, Any]]) -> None:
        self._scan_btn.setEnabled(True)
        self._receivers = peers
        self._pc_list.clear()

        if not peers:
            self._selected_receiver = None
            self._scan_status.setText("No PC found automatically. Start main.py or enter IP below.")
        else:
            self._scan_status.setText(f"Found {len(peers)} PC(s) — tap one below:")
            for peer in peers:
                item = QListWidgetItem(
                    f"{peer['device_name']}  ({peer['ip']}:{peer['tcp_port']})"
                )
                item.setData(Qt.ItemDataRole.UserRole, peer)
                self._pc_list.addItem(item)
            self._pc_list.setCurrentRow(0)
            self._selected_receiver = peers[0]

        self._update_send_enabled()

    def _on_pc_clicked(self, item: QListWidgetItem) -> None:
        self._selected_receiver = item.data(Qt.ItemDataRole.UserRole)
        self._ip_input.clear()
        self._update_send_enabled()

    def _pick_files(self) -> None:
        paths, _ = QFileDialog.getOpenFileNames(self, "Select Files to Send to PC")
        if not paths:
            return
        existing = set(self._selected_files)
        for p in paths:
            path = Path(p)
            if path not in existing:
                self._selected_files.append(path)
                existing.add(path)
        self._refresh_files_ui()

    def _clear_files(self) -> None:
        self._selected_files.clear()
        self._refresh_files_ui()

    def _refresh_files_ui(self) -> None:
        self._files_list.clear()
        if not self._selected_files:
            self._clear_btn.setVisible(False)
            self._files_summary.setText("No files selected yet.")
        else:
            self._clear_btn.setVisible(True)
            total = sum(p.stat().st_size for p in self._selected_files if p.exists())
            self._files_summary.setText(
                f"{len(self._selected_files)} file(s) • Total {format_bytes(total)}"
            )
            for p in self._selected_files:
                size = p.stat().st_size if p.exists() else 0
                self._files_list.addItem(f"{p.name} ({format_bytes(size)})")
        self._update_send_enabled()

    def _active_target(self) -> tuple[str, int] | None:
        manual_ip = self._ip_input.text().strip()
        if manual_ip:
            try:
                port = int(self._port_input.text().strip() or DEFAULT_TCP_PORT)
            except ValueError:
                port = DEFAULT_TCP_PORT
            return manual_ip, port
        if self._selected_receiver is not None:
            return (
                str(self._selected_receiver["ip"]),
                int(self._selected_receiver["tcp_port"]),
            )
        return None

    def _update_send_enabled(self) -> None:
        enabled = (
            not self._is_sending
            and bool(self._selected_files)
            and self._active_target() is not None
        )
        self._send_btn.setEnabled(enabled)

    def _start_send(self) -> None:
        target = self._active_target()
        if target is None or not self._selected_files:
            return
        host, port = target
        files = list(self._selected_files)
        total_bytes = sum(p.stat().st_size for p in files)

        self._is_sending = True
        self._progress_bar.setValue(0)
        self._transfer_status.setStyleSheet("color: #e2e8f0;")
        self._transfer_status.setText(
            f"Waiting for {host}:{port} to accept on Windows..."
        )
        self._update_send_enabled()

        def _worker() -> None:
            try:
                saved = send_files(
                    host=host,
                    port=port,
                    file_paths=files,
                    sender_name="Android-Phone-Sim",
                    on_progress=self._bridge.progress_updated.emit,
                )
                self._bridge.transfer_succeeded.emit(saved, total_bytes)
            except Exception as exc:
                self._bridge.transfer_failed.emit(str(exc))

        threading.Thread(target=_worker, daemon=True).start()

    def _on_progress_updated(
        self,
        file_index: int,
        total_files: int,
        filename: str,
        bytes_done: int,
        total_bytes: int,
        speed_bps: float,
    ) -> None:
        pct = int(min(100, (bytes_done * 100) // total_bytes)) if total_bytes > 0 else 100
        self._progress_bar.setValue(pct)
        self._transfer_status.setText(
            f"Sending ({file_index}/{total_files}): {filename}\n"
            f"{format_speed(speed_bps)} • {format_bytes(bytes_done)} / {format_bytes(total_bytes)}"
        )

    def _on_transfer_succeeded(self, saved_names: list[str], total_bytes: int) -> None:
        self._is_sending = False
        self._progress_bar.setValue(100)
        self._transfer_status.setStyleSheet("color: #34d399; font-weight: 600;")
        self._transfer_status.setText(
            f"✔ Sent {len(saved_names)} file(s) ({format_bytes(total_bytes)}) — Verified!"
        )
        self._update_send_enabled()

    def _on_transfer_failed(self, message: str) -> None:
        self._is_sending = False
        self._transfer_status.setStyleSheet("color: #f87171; font-weight: 600;")
        self._transfer_status.setText(f"✖ {message}")
        self._update_send_enabled()


def run_phone_simulator() -> int:
    app = QApplication([])
    app.setAttribute(Qt.ApplicationAttribute.AA_UseHighDpiPixmaps, True)
    win = PhoneSimulatorWindow()
    win.show()
    return app.exec()


if __name__ == "__main__":
    raise SystemExit(run_phone_simulator())
