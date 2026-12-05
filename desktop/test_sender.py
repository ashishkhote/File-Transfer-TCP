"""CLI test sender that simulates an Android phone sending files to Windows."""

from __future__ import annotations

import argparse
import sys
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parent.parent
if str(REPO_ROOT) not in sys.path:
    sys.path.insert(0, str(REPO_ROOT))

from desktop.constants import DEFAULT_TCP_PORT, DEFAULT_UDP_PORT  # noqa: E402
from desktop.network.discovery import discover_receivers  # noqa: E402
from desktop.transfer.integrity import format_bytes, format_speed  # noqa: E402
from desktop.transfer.sender import send_files  # noqa: E402


def _print_progress(
    file_index: int,
    total_files: int,
    filename: str,
    bytes_done: int,
    total_bytes: int,
    speed_bps: float,
) -> None:
    pct = (bytes_done * 100.0 / total_bytes) if total_bytes > 0 else 100.0
    print(
        f"\r[{file_index}/{total_files}] {filename}: {pct:5.1f}% "
        f"({format_bytes(bytes_done)} / {format_bytes(total_bytes)}) "
        f"@ {format_speed(speed_bps)}",
        end="",
        flush=True,
    )


def main() -> int:
    parser = argparse.ArgumentParser(
        description="Simulate a phone sending files to FlashTransfer Windows Receiver."
    )
    parser.add_argument("files", nargs="+", help="One or more file paths to send")
    parser.add_argument(
        "--host",
        help="Receiver IP/hostname (if omitted, auto-discovers via UDP)",
    )
    parser.add_argument(
        "--port",
        type=int,
        default=DEFAULT_TCP_PORT,
        help=f"Receiver TCP port (default: {DEFAULT_TCP_PORT})",
    )
    parser.add_argument(
        "--udp-port",
        type=int,
        default=DEFAULT_UDP_PORT,
        help=f"UDP discovery port (default: {DEFAULT_UDP_PORT})",
    )
    parser.add_argument(
        "--name",
        default="Test-Phone",
        help="Sender device name shown on the Windows PC",
    )
    args = parser.parse_args()

    target_host = args.host
    target_port = args.port

    if not target_host:
        print("Searching for FlashTransfer Windows receiver on LAN...")
        peers = discover_receivers(udp_port=args.udp_port, timeout=2.0)
        if not peers:
            print(
                "No receiver found via UDP discovery. "
                "Start the Windows Receiver or pass --host <PC_IP>."
            )
            return 1
        chosen = peers[0]
        target_host = chosen["ip"]
        target_port = chosen["tcp_port"]
        print(f"Found receiver: {chosen['device_name']} ({target_host}:{target_port})")

    print(f"Sending {len(args.files)} file(s) to {target_host}:{target_port}...")
    saved = send_files(
        host=target_host,
        port=target_port,
        file_paths=args.files,
        sender_name=args.name,
        on_progress=_print_progress,
    )
    print()
    print(f"Transfer verified and saved on PC: {', '.join(saved)}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
