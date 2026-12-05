"""Entry point for the FlashTransfer Windows Receiver GUI."""

from __future__ import annotations

import sys
from pathlib import Path

# Ensure repo root is importable when invoked as `python desktop/main.py`.
REPO_ROOT = Path(__file__).resolve().parent.parent
if str(REPO_ROOT) not in sys.path:
    sys.path.insert(0, str(REPO_ROOT))

from desktop.ui.main_window import run_gui  # noqa: E402


if __name__ == "__main__":
    raise SystemExit(run_gui())