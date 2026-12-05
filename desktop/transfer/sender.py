"""Simple TCP file sender implementing the FlashTransfer MVP protocol."""

from __future__ import annotations

import hashlib
import socket
import time
from pathlib import Path
from typing import Callable, Sequence

from desktop.constants import CHUNK_SIZE, PROTOCOL_VERSION
from desktop.network.framing import configure_socket_buffers, recv_json, send_json


def send_files(
    host: str,
    port: int,
    file_paths: Sequence[Path | str],
    sender_name: str | None = None,
    on_progress: Callable[[int, int, str, int, int, float], None] | None = None,
    timeout: float = 15.0,
) -> list[str]:
    """Send one or more files to a FlashTransfer receiver and return saved filenames."""
    resolved: list[Path] = []
    for item in file_paths:
        path = Path(item)
        if not path.is_file():
            raise FileNotFoundError(f"File not found: {path}")
        resolved.append(path)

    if not resolved:
        raise ValueError("At least one file must be provided")

    manifest = [{"name": p.name, "size": p.stat().st_size} for p in resolved]
    total_session_bytes = sum(entry["size"] for entry in manifest)
    effective_sender = sender_name or socket.gethostname()

    saved_names: list[str] = []
    with socket.create_connection((host, port), timeout=timeout) as sock:
        configure_socket_buffers(sock)
        # Allow long-running user accept prompts & large file transfers once connected.
        sock.settimeout(None)

        send_json(
            sock,
            {
                "type": "OFFER",
                "version": PROTOCOL_VERSION,
                "sender_name": effective_sender,
                "files": manifest,
            },
        )

        reply = recv_json(sock)
        reply_type = reply.get("type")
        if reply_type == "REJECT":
            reason = str(reply.get("reason") or "Transfer rejected by receiver")
            raise PermissionError(reason)
        if reply_type != "ACCEPT":
            raise ValueError(f"Unexpected receiver reply: {reply!r}")

        start_time = time.monotonic()
        bytes_sent_total = 0

        for idx, path in enumerate(resolved, start=1):
            digest = hashlib.sha256()
            file_size = path.stat().st_size

            with path.open("rb") as handle:
                while True:
                    chunk = handle.read(CHUNK_SIZE)
                    if not chunk:
                        break
                    sock.sendall(chunk)
                    digest.update(chunk)
                    bytes_sent_total += len(chunk)

                    if on_progress is not None:
                        elapsed = max(time.monotonic() - start_time, 1e-6)
                        on_progress(
                            idx,
                            len(resolved),
                            path.name,
                            bytes_sent_total,
                            total_session_bytes,
                            bytes_sent_total / elapsed,
                        )

            if file_size == 0 and on_progress is not None:
                elapsed = max(time.monotonic() - start_time, 1e-6)
                on_progress(
                    idx,
                    len(resolved),
                    path.name,
                    bytes_sent_total,
                    total_session_bytes,
                    bytes_sent_total / elapsed,
                )

            send_json(sock, {"type": "FILE_END", "sha256": digest.hexdigest()})

            ack = recv_json(sock)
            ack_type = ack.get("type")
            if ack_type == "FILE_ERROR":
                raise RuntimeError(str(ack.get("error") or "Receiver reported file error"))
            if ack_type != "FILE_OK":
                raise ValueError(f"Unexpected file acknowledgement: {ack!r}")

            saved_names.append(str(ack.get("saved_name") or path.name))

    return saved_names
