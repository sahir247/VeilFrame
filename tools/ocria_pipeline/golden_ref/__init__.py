"""Golden desktop reference implementation of OCRia-nano-1.5 (LiteParse 17-stage pipeline).

This package ports the preprocessing, detection, routing, recognition, Unicode cleanup,
PDF merge, LayoutNet visual+tabular feature extraction, AxialGridHead TNET executor,
and grid decoding algorithms from pinned upstream `run-llama/liteparse` (Apache-2.0)
strictly for local Phase 2-6 research evaluation using runtime assets in `scratch/`.
"""

from .engine import OcriaOptions, OcriaReferenceEngine, PageOcrOutcome, TableOutput

__all__ = [
    "OcriaOptions",
    "OcriaReferenceEngine",
    "PageOcrOutcome",
    "TableOutput",
]
