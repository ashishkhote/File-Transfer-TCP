"""File integrity, filename sanitization, and formatting helpers."""

from __future__ import annotations

import hashlib
import re
from pathlib import Path

from desktop.constants import CHUNK_SIZE

_INVALID_WIN_CHARS = re.compile(r'[<>:"/\\|?*\x00-\x1f]')
_RESERVED_WIN_NAMES = {
    "CON", "PRN", "AUX", "NUL",
    *(f"COM{i}" for i in range(1, 10)),
    *(f"LPT{i}" for i in range(1, 10)),
}


def sanitize_filename(raw_name: str) -> str:
    """Extract a safe single-component filename from an untrusted peer string."""
    # Split on both '/' and '\' regardless of host OS so Windows/Android paths behave identically.
    leaf = raw_name.replace("\\", "/").split("/")[-1].strip()
    cleaned = _INVALID_WIN_CHARS.sub("_", leaf).rstrip(" .")
    if not cleaned or cleaned in {".", ".."}:
        return "unnamed_file"

    stem = Path(cleaned).stem.upper()
    if stem in _RESERVED_WIN_NAMES:
        cleaned = f"_{cleaned}"
    return cleaned


def unique_destination_path(directory: Path, raw_name: str) -> Path:
    """Return a non-colliding Path inside `directory` for `raw_name`."""
    safe_name = sanitize_filename(raw_name)
    candidate = directory / safe_name
    if not candidate.exists():
        return candidate

    stem = candidate.stem
    suffix = candidate.suffix
    counter = 1
    while True:
        numbered = directory / f"{stem} ({counter}){suffix}"
        if not numbered.exists():
            return numbered
        counter += 1


def compute_file_sha256(path: Path, chunk_size: int = CHUNK_SIZE) -> str:
    """Return the lowercase hex SHA-256 digest of `path` using streaming reads."""
    digest = hashlib.sha256()
    with path.open("rb") as handle:
        while True:
            chunk = handle.read(chunk_size)
            if not chunk:
                break
            digest.update(chunk)
    return digest.hexdigest()


def format_bytes(num_bytes: float) -> str:
    """Format byte counts into human-readable units."""
    units = ("B", "KB", "MB", "GB", "TB")
    value = float(max(0.0, num_bytes))
    for unit in units[:-1]:
        if value < 1024.0:
            return f"{value:.0f} {unit}" if unit == "B" else f"{value:.2f} {unit}"
        value /= 1024.0
    return f"{value:.2f} {units[-1]}"


def format_speed(bytes_per_sec: float) -> str:
    """Format throughput in MB/s or KB/s."""
    if bytes_per_sec <= 0:
        return "0.00 MB/s"
    if bytes_per_sec >= 1024 * 1024:
        return f"{bytes_per_sec / (1024 * 1024):.2f} MB/s"
    if bytes_per_sec >= 1024:
        return f"{bytes_per_sec / 1024:.1f} KB/s"
    return f"{bytes_per_sec:.0f} B/s"
