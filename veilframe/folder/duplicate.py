"""
veilframe.folder.duplicate — Compatibility adapter matching the legacy positional API.
"""

from __future__ import annotations

import threading
from typing import Callable, List, Optional

from veilframe.folder.duplicates.duplicate_finder import (
    DuplicateFinder as _ModernDuplicateFinder,
)
from veilframe.folder.models.file_record import FileRecord
from veilframe.folder.models.scan_result import DuplicateGroup


class DuplicateFinder(_ModernDuplicateFinder):
    """Legacy positional constructor and method adapter for DuplicateFinder."""

    def __init__(
        self,
        hash_algorithm: str = "sha256",
        workers: int = 4,
        chunk_size: int = 1024 * 1024,
        *,
        algorithm: Optional[str] = None,
        staged: bool = True,
        cancel_event: Optional[threading.Event] = None,
    ) -> None:
        super().__init__(
            algorithm=algorithm or hash_algorithm,
            hash_algorithm=algorithm or hash_algorithm,
            workers=workers,
            staged=staged,
            chunk_size=chunk_size,
            cancel_event=cancel_event,
        )

    def find_duplicates(
        self,
        files: List[FileRecord],
        staged: bool = True,
        progress_callback: Optional[Callable[[str, int, int], None]] = None,
        *,
        on_progress: Optional[Callable[[int, int, str], None]] = None,
    ) -> List[DuplicateGroup]:
        return super().find_duplicates(
            files=files,
            staged=staged,
            on_progress=on_progress,
            progress_callback=progress_callback,
        )


__all__ = ["DuplicateFinder"]
