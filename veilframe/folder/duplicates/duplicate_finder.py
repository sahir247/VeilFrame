"""
veilframe.folder.duplicates.duplicate_finder — Staged duplicate file detection pipeline.
"""

from __future__ import annotations

import threading
from collections import defaultdict
from typing import Callable, Dict, List, Optional

from veilframe.folder.duplicates.hasher import (
    ParallelHashEngine,
    compute_quick_fingerprint,
)
from veilframe.folder.models.file_record import FileRecord
from veilframe.folder.models.scan_result import DuplicateGroup


class DuplicateFinder:
    """Detects identical duplicate files using size grouping, quick fingerprinting, and cryptographic hashing."""

    def __init__(
        self,
        algorithm: str = "sha256",
        hash_algorithm: Optional[str] = None,
        workers: int = 4,
        staged: bool = True,
        chunk_size: int = 1024 * 1024,
        cancel_event: Optional[threading.Event] = None,
    ) -> None:
        self.algorithm = hash_algorithm or algorithm
        self.hash_algorithm = self.algorithm
        self.workers = workers
        self.staged = staged
        self.chunk_size = chunk_size
        self.hash_engine = ParallelHashEngine(
            algorithm=self.algorithm,
            max_workers=workers,
            chunk_size=chunk_size,
            cancel_event=cancel_event,
        )

    def cancel(self) -> None:
        self.hash_engine.cancel()

    def find_duplicates(
        self,
        files: List[FileRecord],
        staged: Optional[bool] = None,
        on_progress: Optional[Callable[[int, int, str], None]] = None,
        progress_callback: Optional[Callable[[str, int, int], None]] = None,
    ) -> List[DuplicateGroup]:
        """Group files by exact content match."""
        if not files or len(files) < 2:
            return []
        use_staged = self.staged if staged is None else staged
        # Stage 1: Group by file size (> 0 bytes)
        if progress_callback:
            progress_callback("Stage 1: Grouping by size...", 0, len(files))
        size_groups: Dict[int, List[FileRecord]] = defaultdict(list)
        for f in files:
            if self.hash_engine.is_cancelled():
                return []
            if f.size > 0 and not f.error:
                size_groups[f.size].append(f)

        candidates: List[FileRecord] = []
        for sz, group in size_groups.items():
            if len(group) > 1:
                candidates.extend(group)

        if not candidates:
            return []

        # Stage 2: Quick Fingerprinting
        if use_staged:
            fp_groups: Dict[str, List[FileRecord]] = defaultdict(list)
            for f in candidates:
                if self.hash_engine.is_cancelled():
                    return []
                try:
                    fp = compute_quick_fingerprint(f.path, f.size)
                    f.quick_fingerprint = fp
                    fp_groups[fp].append(f)
                except Exception as e:
                    f.error = str(e)

            confirmed_candidates: List[FileRecord] = []
            for fp, group in fp_groups.items():
                if len(group) > 1:
                    confirmed_candidates.extend(group)
            candidates = confirmed_candidates

        if not candidates:
            return []

        # Stage 3: Full Cryptographic Hash on collisions
        unhashed = [f for f in candidates if not f.hash_value]
        if unhashed:
            if progress_callback:
                progress_callback("Stage 3: Full cryptographic hashing...", 0, len(unhashed))

            def _progress(done: int, tot: int, _path: str) -> None:
                if progress_callback:
                    progress_callback(f"Stage 3: Hashing ({done}/{tot})...", done, tot)

            self.hash_engine.hash_files(
                unhashed,
                on_progress=on_progress or (_progress if progress_callback else None),
            )

        # Stage 4: Construct Duplicate Groups
        hash_groups: Dict[str, List[FileRecord]] = defaultdict(list)
        for f in candidates:
            if self.hash_engine.is_cancelled():
                return []
            if f.hash_value and not f.error:
                hash_groups[f.hash_value].append(f)

        duplicate_groups: List[DuplicateGroup] = []
        for h, group in hash_groups.items():
            if len(group) > 1:
                duplicate_groups.append(
                    DuplicateGroup(
                        size=group[0].size,
                        hash_value=h,
                        files=group,
                    )
                )

        duplicate_groups.sort(key=lambda d: d.wasted_bytes, reverse=True)
        return duplicate_groups
