"""
veilframe.folder.hasher — Compatibility re-export shim for veilframe.folder.duplicates.hasher.
"""

from veilframe.folder.duplicates.hasher import (
    ParallelHashEngine,
    compute_file_hash,
    compute_quick_fingerprint,
    get_hash_object,
)

__all__ = [
    "ParallelHashEngine",
    "compute_file_hash",
    "compute_quick_fingerprint",
    "get_hash_object",
]
