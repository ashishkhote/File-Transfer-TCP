"""Chunked TCP file receiver with streaming SHA-256 verification."""

from __future__ import annotations

import hashlib
import socket
import threading
import time
import uuid
from dataclasses import dataclass
from pathlib import Path
from typing import Callable

from desktop.constants import CHUNK_SIZE
from desktop.network.framing import recv_json, send_json
from desktop.transfer.integrity import sanitize_filename, unique_destination_path


@dataclass(frozen=True)
class OfferedFile:
    """Single file entry described in a sender OFFER."""

    name: str
    size: int


@dataclass(frozen=True)
class TransferOffer:
    """Incoming transfer request awaiting user or automatic approval."""

    session_id: str
    sender_name: str
    sender_ip: str
    files: tuple[OfferedFile, ...]
    total_bytes: int


@dataclass(frozen=True)
class TransferProgress:
    """Live progress snapshot emitted while receiving files."""

    session_id: str
    file_index: int
    total_files: int
    filename: str
    file_bytes_done: int
    file_total_bytes: int
    session_bytes_done: int
    session_total_bytes: int
    speed_bps: float


@dataclass(frozen=True)
class TransferResult:
    """Summary of a completed incoming transfer session."""

    session_id: str
    sender_name: str
    saved_paths: tuple[Path, ...]
    total_bytes: int
    duration_seconds: float
    avg_speed_bps: float


@dataclass
class ReceiverCallbacks:
    """Callbacks invoked by a receive session."""

    on_offer: Callable[[TransferOffer], bool]
    on_progress: Callable[[TransferProgress], None] | None = None
    on_complete: Callable[[TransferResult], None] | None = None
    on_error: Callable[[str, str], None] | None = None


def _parse_offer(msg: dict, sender_ip: str) -> TransferOffer:
    if msg.get("type") != "OFFER":
        raise ValueError(f"Expected OFFER message, got {msg.get('type')!r}")

    raw_files = msg.get("files")
    if not isinstance(raw_files, list) or not raw_files:
        raise ValueError("OFFER must include a non-empty 'files' list")

    offered: list[OfferedFile] = []
    total_bytes = 0
    for entry in raw_files:
        if not isinstance(entry, dict):
            raise ValueError("Invalid file entry in OFFER")
        raw_name = str(entry.get("name", ""))
        size = entry.get("size")
        if not isinstance(size, int) or isinstance(size, bool) or size < 0:
            raise ValueError(f"Invalid file size for {raw_name!r}: {size!r}")
        safe_name = sanitize_filename(raw_name)
        offered.append(OfferedFile(name=safe_name, size=size))
        total_bytes += size

    sender_name = str(msg.get("sender_name") or sender_ip).strip() or sender_ip
    return TransferOffer(
        session_id=uuid.uuid4().hex[:12],
        sender_name=sender_name,
        sender_ip=sender_ip,
        files=tuple(offered),
        total_bytes=total_bytes,
    )


def _receive_single_file(
    sock: socket.socket,
    part_path: Path,
    file_size: int,
    on_chunk: Callable[[int], None],
    stop_event: threading.Event | None,
) -> str:
    """Stream `file_size` bytes into `part_path` and return lowercase SHA-256."""
    digest = hashlib.sha256()
    remaining = file_size

    with part_path.open("wb") as handle:
        while remaining > 0:
            if stop_event is not None and stop_event.is_set():
                raise ConnectionAbortedError("Receiver stopped during transfer")
            to_read = min(CHUNK_SIZE, remaining)
            chunk = sock.recv(to_read)
            if not chunk:
                raise ConnectionError("Sender disconnected before finishing file")
            handle.write(chunk)
            digest.update(chunk)
            remaining -= len(chunk)
            on_chunk(len(chunk))

    return digest.hexdigest()


def receive_session(
    sock: socket.socket,
    sender_ip: str,
    save_dir: Path,
    callbacks: ReceiverCallbacks,
    stop_event: threading.Event | None = None,
) -> TransferResult | None:
    """Handle one complete Phone -> PC TCP transfer session on `sock`."""
    session_id = "unknown"
    active_part: Path | None = None

    try:
        offer_msg = recv_json(sock)
        offer = _parse_offer(offer_msg, sender_ip)
        session_id = offer.session_id

        accepted = callbacks.on_offer(offer)
        if not accepted:
            send_json(sock, {"type": "REJECT", "reason": "Declined by user"})
            return None

        save_dir.mkdir(parents=True, exist_ok=True)
        send_json(sock, {"type": "ACCEPT"})

        session_start = time.monotonic()
        session_bytes_done = 0
        last_ui_emit = 0.0
        saved_paths: list[Path] = []
        total_files = len(offer.files)

        for idx, file_info in enumerate(offer.files, start=1):
            active_part = save_dir / f".flashtransfer_{offer.session_id}_{idx}.part"
            file_bytes_done = 0

            def _emit_progress(force: bool = False) -> None:
                nonlocal last_ui_emit
                if callbacks.on_progress is None:
                    return
                now = time.monotonic()
                if not force and (now - last_ui_emit) < 0.05:
                    return
                last_ui_emit = now
                elapsed = max(now - session_start, 1e-6)
                callbacks.on_progress(
                    TransferProgress(
                        session_id=offer.session_id,
                        file_index=idx,
                        total_files=total_files,
                        filename=file_info.name,
                        file_bytes_done=file_bytes_done,
                        file_total_bytes=file_info.size,
                        session_bytes_done=session_bytes_done,
                        session_total_bytes=offer.total_bytes,
                        speed_bps=session_bytes_done / elapsed,
                    )
                )

            def _on_chunk(byte_count: int) -> None:
                nonlocal file_bytes_done, session_bytes_done
                file_bytes_done += byte_count
                session_bytes_done += byte_count
                _emit_progress(force=False)

            _emit_progress(force=True)
            computed_sha256 = _receive_single_file(
                sock=sock,
                part_path=active_part,
                file_size=file_info.size,
                on_chunk=_on_chunk,
                stop_event=stop_event,
            )

            end_msg = recv_json(sock)
            if end_msg.get("type") != "FILE_END":
                raise ValueError(f"Expected FILE_END, got {end_msg.get('type')!r}")

            expected_sha256 = str(end_msg.get("sha256", "")).strip().lower()
            if not expected_sha256 or computed_sha256 != expected_sha256:
                try:
                    send_json(sock, {"type": "FILE_ERROR", "error": "SHA-256 mismatch"})
                except OSError:
                    pass
                raise ValueError(f"SHA-256 mismatch for {file_info.name}")

            final_path = unique_destination_path(save_dir, file_info.name)
            active_part.replace(final_path)
            active_part = None
            saved_paths.append(final_path)

            _emit_progress(force=True)
            send_json(sock, {"type": "FILE_OK", "saved_name": final_path.name})

        duration = max(time.monotonic() - session_start, 1e-6)
        result = TransferResult(
            session_id=offer.session_id,
            sender_name=offer.sender_name,
            saved_paths=tuple(saved_paths),
            total_bytes=session_bytes_done,
            duration_seconds=duration,
            avg_speed_bps=session_bytes_done / duration,
        )
        if callbacks.on_complete is not None:
            callbacks.on_complete(result)
        return result

    except Exception as exc:
        if active_part is not None and active_part.exists():
            try:
                active_part.unlink()
            except OSError:
                pass
        if callbacks.on_error is not None:
            callbacks.on_error(session_id, str(exc))
        raise
