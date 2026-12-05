"""UDP LAN discovery broadcaster and probe responder."""

from __future__ import annotations

import json
import socket
import threading
import time
from typing import Any

from desktop.constants import (
    APP_NAME,
    DEFAULT_TCP_PORT,
    DEFAULT_UDP_PORT,
    DISCOVERY_INTERVAL_SECONDS,
    PROTOCOL_VERSION,
)


def get_local_ip() -> str:
    """Return the primary local IPv4 address for this machine."""
    try:
        with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as probe:
            probe.connect(("8.8.8.8", 80))
            ip = probe.getsockname()[0]
            if ip and not ip.startswith("127."):
                return ip
    except OSError:
        pass

    try:
        ip = socket.gethostbyname(socket.gethostname())
        if ip:
            return ip
    except OSError:
        pass
    return "127.0.0.1"


def build_beacon_payload(device_name: str, tcp_port: int) -> bytes:
    """Build the UTF-8 JSON discovery beacon bytes."""
    payload = {
        "app": APP_NAME,
        "version": PROTOCOL_VERSION,
        "type": "BEACON",
        "device_name": device_name,
        "role": "receiver",
        "tcp_port": tcp_port,
    }
    return json.dumps(payload, separators=(",", ":")).encode("utf-8")


class DiscoveryResponder:
    """Broadcasts PC presence on UDP and replies directly to DISCOVER probes."""

    def __init__(
        self,
        device_name: str,
        tcp_port: int = DEFAULT_TCP_PORT,
        udp_port: int = DEFAULT_UDP_PORT,
        interval: float = DISCOVERY_INTERVAL_SECONDS,
        bind_host: str = "0.0.0.0",
    ) -> None:
        self.device_name = device_name
        self.tcp_port = tcp_port
        self.udp_port = udp_port
        self.interval = interval
        self.bind_host = bind_host

        self._stop_event = threading.Event()
        self._thread: threading.Thread | None = None
        self._sock: socket.socket | None = None
        self.bound_port: int = udp_port

    def start(self) -> None:
        """Bind the UDP socket and start the background beacon/listener thread."""
        if self._thread and self._thread.is_alive():
            return

        sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        sock.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        sock.setsockopt(socket.SOL_SOCKET, socket.SO_BROADCAST, 1)
        sock.settimeout(0.4)
        sock.bind((self.bind_host, self.udp_port))
        self.bound_port = sock.getsockname()[1]
        self._sock = sock

        self._stop_event.clear()
        self._thread = threading.Thread(
            target=self._run_loop,
            name="FlashTransferDiscovery",
            daemon=True,
        )
        self._thread.start()

    def stop(self) -> None:
        """Stop broadcasting and close the discovery socket."""
        self._stop_event.set()
        if self._sock is not None:
            try:
                self._sock.close()
            except OSError:
                pass
            self._sock = None
        if self._thread is not None:
            self._thread.join(timeout=2.0)
            self._thread = None

    def _run_loop(self) -> None:
        sock = self._sock
        if sock is None:
            return

        beacon = build_beacon_payload(self.device_name, self.tcp_port)
        next_broadcast = 0.0

        while not self._stop_event.is_set():
            now = time.monotonic()
            if now >= next_broadcast:
                try:
                    sock.sendto(beacon, ("255.255.255.255", self.udp_port))
                except OSError:
                    pass
                next_broadcast = now + self.interval

            try:
                data, addr = sock.recvfrom(2048)
            except TimeoutError:
                continue
            except OSError:
                break

            try:
                msg = json.loads(data.decode("utf-8"))
            except (UnicodeDecodeError, json.JSONDecodeError):
                continue

            if (
                isinstance(msg, dict)
                and msg.get("app") == APP_NAME
                and msg.get("type") == "DISCOVER"
            ):
                try:
                    sock.sendto(beacon, addr)
                except OSError:
                    pass


def discover_receivers(
    udp_port: int = DEFAULT_UDP_PORT,
    timeout: float = 1.5,
    target_host: str = "255.255.255.255",
) -> list[dict[str, Any]]:
    """Actively probe for FlashTransfer receivers on the LAN."""
    probe = json.dumps(
        {"app": APP_NAME, "version": PROTOCOL_VERSION, "type": "DISCOVER"},
        separators=(",", ":"),
    ).encode("utf-8")

    found: dict[tuple[str, int], dict[str, Any]] = {}
    deadline = time.monotonic() + timeout

    with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as sock:
        sock.setsockopt(socket.SOL_SOCKET, socket.SO_BROADCAST, 1)
        sock.settimeout(0.3)
        sock.sendto(probe, (target_host, udp_port))

        while time.monotonic() < deadline:
            try:
                data, (sender_ip, _) = sock.recvfrom(2048)
            except TimeoutError:
                continue
            except OSError:
                break

            try:
                msg = json.loads(data.decode("utf-8"))
            except (UnicodeDecodeError, json.JSONDecodeError):
                continue

            if (
                isinstance(msg, dict)
                and msg.get("app") == APP_NAME
                and msg.get("type") == "BEACON"
                and msg.get("role") == "receiver"
            ):
                tcp_port = int(msg.get("tcp_port", DEFAULT_TCP_PORT))
                key = (sender_ip, tcp_port)
                found[key] = {
                    "ip": sender_ip,
                    "tcp_port": tcp_port,
                    "device_name": str(msg.get("device_name", sender_ip)),
                    "version": int(msg.get("version", PROTOCOL_VERSION)),
                }

    return list(found.values())
