"""PySide6 Windows Receiver UI for FlashTransfer MVP."""

from __future__ import annotations

import socket
import threading
from pathlib import Path

from PySide6.QtCore import QObject, Qt, QUrl, Signal
from PySide6.QtGui import QDesktopServices, QFont
from PySide6.QtWidgets import (
    QApplication,
    QCheckBox,
    QFileDialog,
    QFrame,
    QHBoxLayout,
    QLabel,
    QListWidget,
    QMainWindow,
    QMessageBox,
    QProgressBar,
    QPushButton,
    QVBoxLayout,
    QWidget,
)

from desktop.constants import (
    DECISION_TIMEOUT_SECONDS,
    DEFAULT_SAVE_DIR,
    DEFAULT_TCP_PORT,
    DEFAULT_UDP_PORT,
)
from desktop.network.discovery import DiscoveryResponder, get_local_ip
from desktop.network.server import TransferServer
from desktop.transfer.integrity import format_bytes, format_speed
from desktop.transfer.receiver import (
    ReceiverCallbacks,
    TransferOffer,
    TransferProgress,
    TransferResult,
)


class _OfferDecision:
    """Thread-safe holder synchronizing an incoming TCP offer with the Qt UI."""

    def __init__(self, offer: TransferOffer) -> None:
        self.offer = offer
        self.event = threading.Event()
        self.accepted = False


class ReceiverBridge(QObject):
    """Bridges background network callbacks onto Qt signals."""

    offer_received = Signal(object)
    progress_updated = Signal(object)
    transfer_completed = Signal(object)
    transfer_failed = Signal(str, str)

    def __init__(self) -> None:
        super().__init__()
        self.auto_accept = False
        self._closing = False

    def shutdown(self) -> None:
        self._closing = True

    def handle_offer(self, offer: TransferOffer) -> bool:
        if self._closing:
            return False
        if self.auto_accept:
            return True

        decision = _OfferDecision(offer)
        self.offer_received.emit(decision)
        decision.event.wait(timeout=DECISION_TIMEOUT_SECONDS)
        return decision.accepted and not self._closing

    def handle_progress(self, progress: TransferProgress) -> None:
        self.progress_updated.emit(progress)

    def handle_complete(self, result: TransferResult) -> None:
        self.transfer_completed.emit(result)

    def handle_error(self, session_id: str, message: str) -> None:
        self.transfer_failed.emit(session_id, message)


class MainWindow(QMainWindow):
    """Main Windows Receiver window."""

    def __init__(self) -> None:
        super().__init__()
        self.setWindowTitle("FlashTransfer — Windows Receiver")
        self.resize(680, 560)

        self._device_name = socket.gethostname()
        self._local_ip = get_local_ip()
        self._save_dir = DEFAULT_SAVE_DIR
        self._save_dir.mkdir(parents=True, exist_ok=True)

        self._bridge = ReceiverBridge()
        self._bridge.offer_received.connect(self._on_offer_received)
        self._bridge.progress_updated.connect(self._on_progress_updated)
        self._bridge.transfer_completed.connect(self._on_transfer_completed)
        self._bridge.transfer_failed.connect(self._on_transfer_failed)

        callbacks = ReceiverCallbacks(
            on_offer=self._bridge.handle_offer,
            on_progress=self._bridge.handle_progress,
            on_complete=self._bridge.handle_complete,
            on_error=self._bridge.handle_error,
        )
        self._server = TransferServer(
            callbacks=callbacks,
            save_dir=self._save_dir,
            tcp_port=DEFAULT_TCP_PORT,
        )
        self._discovery = DiscoveryResponder(
            device_name=self._device_name,
            tcp_port=DEFAULT_TCP_PORT,
            udp_port=DEFAULT_UDP_PORT,
        )

        self._build_ui()
        self._apply_styles()
        self._start_services()

    def _build_ui(self) -> None:
        root = QWidget()
        layout = QVBoxLayout(root)
        layout.setContentsMargins(20, 20, 20, 20)
        layout.setSpacing(14)

        # Header Card
        header_card = QFrame()
        header_card.setObjectName("Card")
        header_layout = QVBoxLayout(header_card)
        header_layout.setSpacing(6)

        title = QLabel("⚡ FlashTransfer")
        title_font = QFont()
        title_font.setPointSize(16)
        title_font.setBold(True)
        title.setFont(title_font)

        self._status_label = QLabel("Starting receiver...")
        self._status_label.setObjectName("StatusBadge")

        ip_row = QHBoxLayout()
        self._endpoint_label = QLabel(
            f"PC Name: {self._device_name}   •   Address: {self._local_ip}:{DEFAULT_TCP_PORT}"
        )
        self._endpoint_label.setObjectName("MutedText")
        copy_btn = QPushButton("Copy IP")
        copy_btn.setFixedWidth(90)
        copy_btn.clicked.connect(self._copy_address)
        ip_row.addWidget(self._endpoint_label, 1)
        ip_row.addWidget(copy_btn)

        header_layout.addWidget(title)
        header_layout.addWidget(self._status_label)
        header_layout.addLayout(ip_row)
        layout.addWidget(header_card)

        # Save Folder & Auto-Accept Card
        settings_card = QFrame()
        settings_card.setObjectName("Card")
        settings_layout = QVBoxLayout(settings_card)
        settings_layout.setSpacing(8)

        folder_row = QHBoxLayout()
        self._folder_label = QLabel(f"Save to: {self._save_dir}")
        self._folder_label.setWordWrap(True)
        browse_btn = QPushButton("Change Folder")
        browse_btn.clicked.connect(self._choose_folder)
        open_btn = QPushButton("Open Folder")
        open_btn.clicked.connect(self._open_save_folder)
        folder_row.addWidget(self._folder_label, 1)
        folder_row.addWidget(browse_btn)
        folder_row.addWidget(open_btn)

        self._auto_accept_checkbox = QCheckBox(
            "Auto-accept incoming files from my phone without asking"
        )
        self._auto_accept_checkbox.toggled.connect(self._on_auto_accept_toggled)

        settings_layout.addLayout(folder_row)
        settings_layout.addWidget(self._auto_accept_checkbox)
        layout.addWidget(settings_card)

        # Live Progress Card
        progress_card = QFrame()
        progress_card.setObjectName("Card")
        progress_layout = QVBoxLayout(progress_card)
        progress_layout.setSpacing(8)

        self._transfer_title = QLabel("Waiting for incoming transfer from phone...")
        self._progress_bar = QProgressBar()
        self._progress_bar.setRange(0, 100)
        self._progress_bar.setValue(0)
        self._progress_bar.setTextVisible(True)

        self._transfer_stats = QLabel("0.00 MB/s   •   0 B / 0 B")
        self._transfer_stats.setObjectName("MutedText")

        progress_layout.addWidget(self._transfer_title)
        progress_layout.addWidget(self._progress_bar)
        progress_layout.addWidget(self._transfer_stats)
        layout.addWidget(progress_card)

        # Recent Transfers List
        history_label = QLabel("Received Files & Activity")
        history_label.setObjectName("SectionLabel")
        self._history_list = QListWidget()
        layout.addWidget(history_label)
        layout.addWidget(self._history_list, 1)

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
                border-radius: 10px;
                padding: 12px;
            }
            QLabel#StatusBadge {
                color: #34d399;
                font-weight: 600;
            }
            QLabel#MutedText {
                color: #94a3b8;
            }
            QLabel#SectionLabel {
                color: #cbd5e1;
                font-weight: 600;
                margin-top: 4px;
            }
            QPushButton {
                background-color: #2563eb;
                color: #ffffff;
                border: none;
                border-radius: 6px;
                padding: 6px 12px;
                font-weight: 600;
            }
            QPushButton:hover {
                background-color: #1d4ed8;
            }
            QProgressBar {
                background-color: #0f172a;
                border: 1px solid #334155;
                border-radius: 6px;
                height: 20px;
                text-align: center;
                color: #f8fafc;
            }
            QProgressBar::chunk {
                background-color: #22c55e;
                border-radius: 5px;
            }
            QListWidget {
                background-color: #1e293b;
                border: 1px solid #334155;
                border-radius: 8px;
                padding: 6px;
            }
            QListWidget::item {
                padding: 6px;
                border-bottom: 1px solid #283548;
            }
            """
        )

    def _start_services(self) -> None:
        try:
            self._server.start()
            self._discovery.start()
            self._status_label.setText(
                f"● Ready — Listening on TCP {self._server.bound_port} (UDP discovery {self._discovery.bound_port})"
            )
            self._endpoint_label.setText(
                f"PC Name: {self._device_name}   •   IP: {self._local_ip}:{self._server.bound_port}"
            )
        except OSError as exc:
            self._status_label.setText(f"● Error starting listener: {exc}")
            self._status_label.setStyleSheet("color: #f87171; font-weight: 600;")

    def _copy_address(self) -> None:
        clipboard = QApplication.clipboard()
        clipboard.setText(f"{self._local_ip}:{self._server.bound_port}")
        self._history_list.insertItem(
            0, f"Copied address {self._local_ip}:{self._server.bound_port} to clipboard."
        )

    def _choose_folder(self) -> None:
        chosen = QFileDialog.getExistingDirectory(
            self,
            "Select Folder for Incoming Files",
            str(self._save_dir),
        )
        if chosen:
            self._save_dir = Path(chosen)
            self._save_dir.mkdir(parents=True, exist_ok=True)
            self._server.save_dir = self._save_dir
            self._folder_label.setText(f"Save to: {self._save_dir}")

    def _open_save_folder(self) -> None:
        self._save_dir.mkdir(parents=True, exist_ok=True)
        QDesktopServices.openUrl(QUrl.fromLocalFile(str(self._save_dir)))

    def _on_auto_accept_toggled(self, checked: bool) -> None:
        self._bridge.auto_accept = checked

    def _on_offer_received(self, decision: _OfferDecision) -> None:
        offer = decision.offer
        file_preview = "\n".join(
            f"• {f.name} ({format_bytes(f.size)})" for f in offer.files[:5]
        )
        if len(offer.files) > 5:
            file_preview += f"\n• ...and {len(offer.files) - 5} more file(s)"

        reply = QMessageBox.question(
            self,
            "Incoming File Transfer",
            (
                f"{offer.sender_name} ({offer.sender_ip}) wants to send "
                f"{len(offer.files)} file(s) ({format_bytes(offer.total_bytes)}):\n\n"
                f"{file_preview}\n\nAccept transfer?"
            ),
            QMessageBox.StandardButton.Yes | QMessageBox.StandardButton.No,
            QMessageBox.StandardButton.Yes,
        )
        decision.accepted = reply == QMessageBox.StandardButton.Yes
        decision.event.set()

        if not decision.accepted:
            self._history_list.insertItem(
                0, f"Declined transfer from {offer.sender_name} ({offer.sender_ip})."
            )

    def _on_progress_updated(self, progress: TransferProgress) -> None:
        self._transfer_title.setText(
            f"Receiving {progress.filename} ({progress.file_index}/{progress.total_files})"
        )
        if progress.session_total_bytes > 0:
            pct = int(
                min(
                    100,
                    (progress.session_bytes_done * 100) // progress.session_total_bytes,
                )
            )
        else:
            pct = 100
        self._progress_bar.setValue(pct)
        self._transfer_stats.setText(
            f"{format_speed(progress.speed_bps)}   •   "
            f"{format_bytes(progress.session_bytes_done)} / "
            f"{format_bytes(progress.session_total_bytes)}"
        )

    def _on_transfer_completed(self, result: TransferResult) -> None:
        self._progress_bar.setValue(100)
        self._transfer_title.setText(
            f"Completed: {len(result.saved_paths)} file(s) from {result.sender_name}"
        )
        self._transfer_stats.setText(
            f"Average: {format_speed(result.avg_speed_bps)}   •   "
            f"{format_bytes(result.total_bytes)} in {result.duration_seconds:.2f}s"
        )
        names = ", ".join(p.name for p in result.saved_paths)
        self._history_list.insertItem(
            0,
            f"✔ {result.sender_name}: {names} "
            f"({format_bytes(result.total_bytes)} @ {format_speed(result.avg_speed_bps)})",
        )

    def _on_transfer_failed(self, _session_id: str, message: str) -> None:
        self._transfer_title.setText("Transfer failed")
        self._history_list.insertItem(0, f"✖ Transfer error: {message}")

    def closeEvent(self, event) -> None:  # noqa: N802 (Qt override)
        self._bridge.shutdown()
        self._discovery.stop()
        self._server.stop()
        event.accept()


def run_gui() -> int:
    """Create the Qt application and show the FlashTransfer Receiver window."""
    app = QApplication([])
    app.setAttribute(Qt.ApplicationAttribute.AA_UseHighDpiPixmaps, True)
    window = MainWindow()
    window.show()
    return app.exec()
