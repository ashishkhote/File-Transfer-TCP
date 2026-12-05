"""Unit and end-to-end tests for FlashTransfer MVP (Phone -> Windows PC)."""

from __future__ import annotations

import os
import socket
import sys
from pathlib import Path

import pytest

REPO_ROOT = Path(__file__).resolve().parent.parent
if str(REPO_ROOT) not in sys.path:
    sys.path.insert(0, str(REPO_ROOT))

from desktop.constants import PROTOCOL_VERSION  # noqa: E402
from desktop.network.discovery import DiscoveryResponder, discover_receivers  # noqa: E402
from desktop.network.framing import recv_json, send_json  # noqa: E402
from desktop.network.server import TransferServer  # noqa: E402
from desktop.transfer.integrity import (  # noqa: E402
    compute_file_sha256,
    sanitize_filename,
    unique_destination_path,
)
from desktop.transfer.receiver import (  # noqa: E402
    ReceiverCallbacks,
    TransferProgress,
    TransferResult,
)
from desktop.transfer.sender import send_files  # noqa: E402


def test_sanitize_filename_prevents_traversal_and_reserved_names() -> None:
    assert sanitize_filename("../../etc/passwd") == "passwd"
    assert sanitize_filename(r"C:\Users\phone\DCIM\photo:1.jpg") == "photo_1.jpg"
    assert sanitize_filename("..") == "unnamed_file"
    assert sanitize_filename("   ") == "unnamed_file"
    assert sanitize_filename("CON.txt") == "_CON.txt"


def test_unique_destination_path_increments_on_collision(tmp_path: Path) -> None:
    first = unique_destination_path(tmp_path, "clip.mp4")
    assert first.name == "clip.mp4"
    first.write_bytes(b"one")

    second = unique_destination_path(tmp_path, "clip.mp4")
    assert second.name == "clip (1).mp4"
    second.write_bytes(b"two")

    third = unique_destination_path(tmp_path, "clip.mp4")
    assert third.name == "clip (2).mp4"


def test_discovery_responder_replies_to_probe() -> None:
    responder = DiscoveryResponder(
        device_name="Test-Win-PC",
        tcp_port=5050,
        udp_port=0,
        interval=10.0,
        bind_host="127.0.0.1",
    )
    responder.start()
    try:
        peers = discover_receivers(
            udp_port=responder.bound_port,
            timeout=1.0,
            target_host="127.0.0.1",
        )
        assert len(peers) == 1
        assert peers[0]["device_name"] == "Test-Win-PC"
        assert peers[0]["tcp_port"] == 5050
        assert peers[0]["ip"] == "127.0.0.1"
    finally:
        responder.stop()


def test_end_to_end_multi_file_transfer_and_collision(tmp_path: Path) -> None:
    src_dir = tmp_path / "phone"
    dst_dir = tmp_path / "pc"
    src_dir.mkdir()
    dst_dir.mkdir()

    file_large = src_dir / "video.bin"
    file_text = src_dir / "notes.txt"
    file_empty = src_dir / "empty.dat"

    large_payload = os.urandom(1_500_000)  # ~1.5 MB (> 5 chunks of 256 KB)
    file_large.write_bytes(large_payload)
    file_text.write_text("Hello from Android to Windows!", encoding="utf-8")
    file_empty.write_bytes(b"")

    # Pre-create notes.txt on PC to verify collision auto-renaming.
    (dst_dir / "notes.txt").write_text("existing", encoding="utf-8")

    progress_events: list[TransferProgress] = []
    completed: list[TransferResult] = []
    errors: list[tuple[str, str]] = []

    server = TransferServer(
        callbacks=ReceiverCallbacks(
            on_offer=lambda _offer: True,
            on_progress=progress_events.append,
            on_complete=completed.append,
            on_error=lambda sid, msg: errors.append((sid, msg)),
        ),
        save_dir=dst_dir,
        tcp_port=0,
        bind_host="127.0.0.1",
    )
    server.start()
    try:
        saved_names = send_files(
            host="127.0.0.1",
            port=server.bound_port,
            file_paths=[file_large, file_text, file_empty],
            sender_name="Pixel-8",
        )
    finally:
        server.stop()

    assert errors == []
    assert saved_names == ["video.bin", "notes (1).txt", "empty.dat"]
    assert len(completed) == 1
    assert completed[0].sender_name == "Pixel-8"
    assert completed[0].total_bytes == len(large_payload) + len("Hello from Android to Windows!")
    assert len(progress_events) >= 3

    assert compute_file_sha256(dst_dir / "video.bin") == compute_file_sha256(file_large)
    assert (dst_dir / "notes (1).txt").read_text(encoding="utf-8") == "Hello from Android to Windows!"
    assert (dst_dir / "notes.txt").read_text(encoding="utf-8") == "existing"
    assert (dst_dir / "empty.dat").read_bytes() == b""
    assert not list(dst_dir.glob("*.part"))


def test_transfer_rejected_writes_nothing(tmp_path: Path) -> None:
    src_file = tmp_path / "secret.txt"
    src_file.write_text("do not save", encoding="utf-8")
    dst_dir = tmp_path / "pc_reject"

    server = TransferServer(
        callbacks=ReceiverCallbacks(on_offer=lambda _offer: False),
        save_dir=dst_dir,
        tcp_port=0,
        bind_host="127.0.0.1",
    )
    server.start()
    try:
        with pytest.raises(PermissionError):
            send_files(
                host="127.0.0.1",
                port=server.bound_port,
                file_paths=[src_file],
            )
    finally:
        server.stop()

    assert not dst_dir.exists() or not any(dst_dir.iterdir())


def test_sha256_mismatch_cleans_up_part_file(tmp_path: Path) -> None:
    dst_dir = tmp_path / "pc_corrupt"
    dst_dir.mkdir()
    errors: list[tuple[str, str]] = []

    server = TransferServer(
        callbacks=ReceiverCallbacks(
            on_offer=lambda _offer: True,
            on_error=lambda sid, msg: errors.append((sid, msg)),
        ),
        save_dir=dst_dir,
        tcp_port=0,
        bind_host="127.0.0.1",
    )
    server.start()
    try:
        with socket.create_connection(("127.0.0.1", server.bound_port), timeout=5.0) as sock:
            send_json(
                sock,
                {
                    "type": "OFFER",
                    "version": PROTOCOL_VERSION,
                    "sender_name": "Bad-Phone",
                    "files": [{"name": "corrupt.bin", "size": 10}],
                },
            )
            assert recv_json(sock)["type"] == "ACCEPT"
            sock.sendall(b"0123456789")
            send_json(sock, {"type": "FILE_END", "sha256": "0" * 64})
            ack = recv_json(sock)
            assert ack["type"] == "FILE_ERROR"
    finally:
        server.stop()

    assert len(errors) == 1
    assert "SHA-256 mismatch" in errors[0][1]
    assert list(dst_dir.iterdir()) == []


def test_pyside6_main_window_initializes_offscreen(monkeypatch: pytest.MonkeyPatch, tmp_path: Path) -> None:
    monkeypatch.setenv("QT_QPA_PLATFORM", "offscreen")
    from PySide6.QtWidgets import QApplication
    from desktop.ui import main_window

    monkeypatch.setattr(main_window, "DEFAULT_SAVE_DIR", tmp_path / "recv")
    monkeypatch.setattr(main_window, "DEFAULT_TCP_PORT", 0)
    monkeypatch.setattr(main_window, "DEFAULT_UDP_PORT", 0)

    app = QApplication.instance() or QApplication([])
    win = main_window.MainWindow()
    assert win._server.bound_port > 0
    assert win._discovery.bound_port > 0
    win.close()
    app.processEvents()


def test_pyside6_phone_simulator_initializes_offscreen(monkeypatch: pytest.MonkeyPatch) -> None:
    monkeypatch.setenv("QT_QPA_PLATFORM", "offscreen")
    from PySide6.QtWidgets import QApplication
    from desktop.phone_simulator import PhoneSimulatorWindow

    app = QApplication.instance() or QApplication([])
    phone = PhoneSimulatorWindow(auto_scan=False)
    assert not phone._send_btn.isEnabled()
    phone.close()
    app.processEvents()
