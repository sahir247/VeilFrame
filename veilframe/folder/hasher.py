"""
veilframe.folder.hasher — Compatibility adapter matching the legacy positional API.
"""

from __future__ import annotations

import threading
from typing import Callable, List, Optional, Tuple

from veilframe.folder.duplicates.hasher import (
    ParallelHashEngine as _ModernParallelHashEngine,
    compute_file_hash,
    compute_quick_fingerprint,
    get_hash_object,
)
from veilframe.folder.models.file_record import FileRecord


class ParallelHashEngine(_ModernParallelHashEngine):
    """Legacy positional constructor and callback adapter passing FileRecord."""

    def __init__(
        self,
        workers: int = 4,
        algorithm: str = "sha256",
        chunk_size: int = 1024 * 1024,
        *,
        max_workers: Optional[int] = None,
        cancel_event: Optional[threading.Event] = None,
    ) -> None:
        super().__init__(
            algorithm=algorithm,
            max_workers=max_workers if max_workers is not None else workers,
            workers=workers,
            chunk_size=chunk_size,
            cancel_event=cancel_event,
        )

    def hash_files(
        self,
        files: List[FileRecord],
        progress_callback: Optional[Callable[[int, int, FileRecord], None]] = None,
        *,
        on_progress: Optional[Callable[[int, int, str], None]] = None,
    ) -> List[Tuple[FileRecord, Optional[str], Optional[str]]]:
        return super().hash_files(
            files=files,
            on_progress=on_progress,
            progress_callback=progress_callback,
        )


__all__ = [
    "ParallelHashEngine",
    "compute_file_hash",
    "compute_quick_fingerprint",
    "get_hash_object",
]
