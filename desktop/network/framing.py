"""Length-prefixed JSON framing and socket helpers for FlashTransfer."""

from __future__ import annotations

import json
import socket
import struct
from typing import Any

from desktop.constants import MAX_CONTROL_FRAME_BYTES, SOCKET_BUFFER_BYTES

_HEADER_STRUCT = struct.Struct("!I")


def configure_socket_buffers(
    sock: socket.socket,
    buffer_bytes: int = SOCKET_BUFFER_BYTES,
) -> None:
    """Apply best-effort TCP performance options for high-throughput LAN transfers."""
    for opt, value in (
        (socket.SOL_SOCKET, socket.SO_RCVBUF),
        (socket.SOL_SOCKET, socket.SO_SNDBUF),
    ):
        try:
            sock.setsockopt(opt, value, buffer_bytes)
        except OSError:
            pass
    try:
        sock.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
    except OSError:
        pass


def recv_exact(sock: socket.socket, size: int) -> bytes:
    """Read exactly `size` bytes from `sock` or raise ConnectionError on EOF."""
    if size < 0:
        raise ValueError(f"Expected non-negative byte count, got {size}")
    if size == 0:
        return b""

    chunks: list[bytes] = []
    remaining = size
    while remaining > 0:
        chunk = sock.recv(remaining)
        if not chunk:
            raise ConnectionError("Connection closed before expected bytes were received")
        chunks.append(chunk)
        remaining -= len(chunk)
    return b"".join(chunks)


def send_json(sock: socket.socket, payload: dict[str, Any]) -> None:
    """Serialize `payload` as UTF-8 JSON prefixed with a 4-byte uint32 length."""
    data = json.dumps(payload, separators=(",", ":")).encode("utf-8")
    if len(data) > MAX_CONTROL_FRAME_BYTES:
        raise ValueError(f"Control message exceeds max size ({len(data)} bytes)")
    sock.sendall(_HEADER_STRUCT.pack(len(data)) + data)


def recv_json(
    sock: socket.socket,
    max_bytes: int = MAX_CONTROL_FRAME_BYTES,
) -> dict[str, Any]:
    """Read a length-prefixed JSON control frame from `sock`."""
    header = recv_exact(sock, _HEADER_STRUCT.size)
    (length,) = _HEADER_STRUCT.unpack(header)
    if length == 0 or length > max_bytes:
        raise ValueError(f"Invalid control frame length: {length}")
    raw = recv_exact(sock, length)
    parsed = json.loads(raw.decode("utf-8"))
    if not isinstance(parsed, dict):
        raise ValueError("Control frame JSON root must be an object")
    return parsed
