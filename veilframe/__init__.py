"""
VeilFrame — Privacy-focused media sanitization with independent visual-fidelity verification and cryptographically signed audit manifests.
"""
from __future__ import annotations

import re
from importlib.metadata import PackageNotFoundError, version as _pkg_version
from pathlib import Path


def _resolve_version() -> str:
    pyproject = Path(__file__).resolve().parent.parent / "pyproject.toml"
    if pyproject.is_file():
        text = pyproject.read_text(encoding="utf-8")
        section = re.search(r"(?ms)^\[project\]\s*$(.*?)(?=^\[|\Z)", text)
        if section:
            match = re.search(r'(?m)^\s*version\s*=\s*"([^"]+)"\s*$', section.group(1))
            if match:
                return match.group(1)
    try:
        return _pkg_version("veilframe")
    except PackageNotFoundError:
        return "2.3.2"


__version__ = _resolve_version()
__all__ = ["__version__", "main"]


def main():
    """Launch the VeilFrame desktop GUI application."""
    from .app import main as app_main
    return app_main()
