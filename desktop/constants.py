"""Shared configuration constants for FlashTransfer MVP."""

from pathlib import Path

APP_NAME = "FlashTransfer"
PROTOCOL_VERSION = 1

DEFAULT_TCP_PORT = 5050
DEFAULT_UDP_PORT = 5051

CHUNK_SIZE = 256 * 1024  # 256 KB
MAX_CONTROL_FRAME_BYTES = 16 * 1024 * 1024  # 16 MB
SOCKET_BUFFER_BYTES = 4 * 1024 * 1024  # 4 MB

DISCOVERY_INTERVAL_SECONDS = 1.5
DECISION_TIMEOUT_SECONDS = 60.0

DEFAULT_SAVE_DIR = Path.home() / "Downloads" / "FlashTransfer"
