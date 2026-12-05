"""TCP receiver server managing incoming Phone -> Windows PC sessions."""

from __future__ import annotations

import socket
import threading
from pathlib import Path

from desktop.constants import DEFAULT_SAVE_DIR, DEFAULT_TCP_PORT
from desktop.network.framing import configure_socket_buffers
from desktop.transfer.receiver import ReceiverCallbacks, receive_session


class TransferServer:
    """Listens on TCP for incoming FlashTransfer sessions."""

    def __init__(
        self,
        callbacks: ReceiverCallbacks,
        save_dir: Path = DEFAULT_SAVE_DIR,
        tcp_port: int = DEFAULT_TCP_PORT,
        bind_host: str = "0.0.0.0",
    ) -> None:
        self._callbacks = callbacks
        self._save_dir = Path(save_dir)
        self._save_dir_lock = threading.Lock()
        self.tcp_port = tcp_port
        self.bind_host = bind_host

        self._stop_event = threading.Event()
        self._accept_thread: threading.Thread | None = None
        self._server_sock: socket.socket | None = None
        self._worker_threads: set[threading.Thread] = set()
        self._workers_lock = threading.Lock()
        self.bound_port: int = tcp_port

    @property
    def save_dir(self) -> Path:
        with self._save_dir_lock:
            return self._save_dir

    @save_dir.setter
    def save_dir(self, value: Path | str) -> None:
        with self._save_dir_lock:
            self._save_dir = Path(value)

    def start(self) -> None:
        """Bind the TCP socket and start accepting incoming phone connections."""
        if self._accept_thread and self._accept_thread.is_alive():
            return

        sock = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
        sock.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        sock.settimeout(0.5)
        sock.bind((self.bind_host, self.tcp_port))
        sock.listen(8)

        self.bound_port = sock.getsockname()[1]
        self._server_sock = sock
        self._stop_event.clear()

        self._accept_thread = threading.Thread(
            target=self._accept_loop,
            name="FlashTransferTCPServer",
            daemon=True,
        )
        self._accept_thread.start()

    def stop(self) -> None:
        """Stop accepting connections and wait briefly for active sessions."""
        self._stop_event.set()
        if self._server_sock is not None:
            try:
                self._server_sock.close()
            except OSError:
                pass
            self._server_sock = None

        if self._accept_thread is not None:
            self._accept_thread.join(timeout=2.0)
            self._accept_thread = None

        with self._workers_lock:
            workers = list(self._worker_threads)
        for thread in workers:
            thread.join(timeout=2.0)

    def _accept_loop(self) -> None:
        server_sock = self._server_sock
        if server_sock is None:
            return

        while not self._stop_event.is_set():
            try:
                client_sock, addr = server_sock.accept()
            except TimeoutError:
                continue
            except OSError:
                break

            worker = threading.Thread(
                target=self._handle_client,
                args=(client_sock, addr[0]),
                name=f"FlashTransferSession-{addr[0]}",
                daemon=True,
            )
            with self._workers_lock:
                self._worker_threads.add(worker)
            worker.start()

    def _handle_client(self, client_sock: socket.socket, sender_ip: str) -> None:
        try:
            with client_sock:
                configure_socket_buffers(client_sock)
                receive_session(
                    sock=client_sock,
                    sender_ip=sender_ip,
                    save_dir=self.save_dir,
                    callbacks=self._callbacks,
                    stop_event=self._stop_event,
                )
        except Exception:
            # Errors are already reported through callbacks.on_error inside receive_session.
            pass
        finally:
            with self._workers_lock:
                self._worker_threads.discard(threading.current_thread())
