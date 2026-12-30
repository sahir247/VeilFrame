"""Image preprocessing, geometry, connected-components, and quad rectification ops.

Ported directly from `run-llama/liteparse` (`ocr/ocria/img.rs`, `ocr/ocria/page.rs`).
"""

from __future__ import annotations

import math
from dataclasses import dataclass
from typing import Iterable

import cv2
import numpy as np

Quad = list[list[float]]  # 4 x [x, y] corners: TL, TR, BR, BL


def rgb_to_gray(img: np.ndarray) -> np.ndarray:
    """Convert HxWx3 RGB uint8 (or HxW gray) to HxW uint8 grayscale matching BT.601 fixed-point."""
    if img.ndim == 2:
        return img.astype(np.uint8, copy=False)
    if img.shape[2] == 1:
        return img[:, :, 0].astype(np.uint8, copy=False)
    r = img[:, :, 0].astype(np.uint32)
    g = img[:, :, 1].astype(np.uint32)
    b = img[:, :, 2].astype(np.uint32)
    return ((77 * r + 150 * g + 29 * b + 128) >> 8).astype(np.uint8)


def rot90_cw(img: np.ndarray, k: int) -> np.ndarray:
    """Rotate clockwise by `k % 4` quarter turns (`Img::rot90` in `img.rs`)."""
    k %= 4
    if k == 0:
        return img
    if k == 1:
        return cv2.rotate(img, cv2.ROTATE_90_CLOCKWISE)
    if k == 2:
        return cv2.rotate(img, cv2.ROTATE_180)
    return cv2.rotate(img, cv2.ROTATE_90_COUNTERCLOCKWISE)


def resize_area(img: np.ndarray, w: int, h: int) -> np.ndarray:
    """OpenCV INTER_AREA resize."""
    if img.shape[1] == w and img.shape[0] == h:
        return img
    return cv2.resize(img, (w, h), interpolation=cv2.INTER_AREA)


def resize_linear(img: np.ndarray, w: int, h: int) -> np.ndarray:
    """OpenCV INTER_LINEAR resize."""
    if img.shape[1] == w and img.shape[0] == h:
        return img
    return cv2.resize(img, (w, h), interpolation=cv2.INTER_LINEAR)


def round_ties_even(x: float) -> int:
    """IEEE round-ties-to-even (matches Rust `f64::round_ties_even`)."""
    return int(round(x))


def order_quad(q: Quad) -> Quad:
    """Order 4 vertices into canonical TL, TR, BR, BL (`det.rs::order_quad`)."""
    pts = [list(p) for p in q]
    pts.sort(key=lambda p: (p[0], p[1]))
    left = sorted(pts[:2], key=lambda p: (p[1], p[0]))
    right = sorted(pts[2:], key=lambda p: (p[1], p[0]))
    return [left[0], right[0], right[1], left[1]]


def bounds_of_quad(q: Quad) -> tuple[float, float, float, float]:
    """Axis-aligned (x0, y0, x1, y1)."""
    xs = [p[0] for p in q]
    ys = [p[1] for p in q]
    return (min(xs), min(ys), max(xs), max(ys))


@dataclass(slots=True)
class Component:
    x0: int
    y0: int
    x1: int
    y1: int
    pixels: list[tuple[int, int]]


def components4(mask: np.ndarray) -> list[Component]:
    """Extract 4-connected foreground components in row-major order (`img.rs::components4`)."""
    num_labels, labels, stats, _ = cv2.connectedComponentsWithStats(
        mask.astype(np.uint8), connectivity=4, ltype=cv2.CV_32S
    )
    comps: list[Component] = []
    for lbl in range(1, num_labels):
        x0 = int(stats[lbl, cv2.CC_STAT_LEFT])
        y0 = int(stats[lbl, cv2.CC_STAT_TOP])
        w = int(stats[lbl, cv2.CC_STAT_WIDTH])
        h = int(stats[lbl, cv2.CC_STAT_HEIGHT])
        sub = labels[y0 : y0 + h, x0 : x0 + w]
        ys, xs = np.where(sub == lbl)
        pixels = [(x0 + int(x), y0 + int(y)) for y, x in zip(ys, xs)]
        comps.append(Component(x0=x0, y0=y0, x1=x0 + w - 1, y1=y0 + h - 1, pixels=pixels))
    return comps


def min_area_rect(pts: np.ndarray) -> tuple[tuple[float, float], tuple[float, float], float]:
    """Return `((cx, cy), (w, h), angle)` matching OpenCV `minAreaRect`."""
    arr = np.asarray(pts, dtype=np.float32).reshape(-1, 1, 2)
    return cv2.minAreaRect(arr)


def box_points(rect: tuple[tuple[float, float], tuple[float, float], float]) -> Quad:
    """Return 4 corner coordinates for rotated rect."""
    pts = cv2.boxPoints(rect)
    return [[float(p[0]), float(p[1])] for p in pts]


def crop_quad(img: np.ndarray, q: Quad) -> np.ndarray:
    """Perspective-crop quad using INTER_CUBIC + BORDER_REPLICATE, rotating vertical lines 90 CW."""
    w = max(int(max(math.hypot(q[0][0] - q[1][0], q[0][1] - q[1][1]),
                    math.hypot(q[2][0] - q[3][0], q[2][1] - q[3][1]))), 2)
    h = max(int(max(math.hypot(q[0][0] - q[3][0], q[0][1] - q[3][1]),
                    math.hypot(q[1][0] - q[2][0], q[1][1] - q[2][1]))), 2)
    src = np.array(q, dtype=np.float32)
    dst = np.array([[0.0, 0.0], [float(w), 0.0], [float(w), float(h)], [0.0, float(h)]], dtype=np.float32)
    m = cv2.getPerspectiveTransform(src, dst)
    cropped = cv2.warpPerspective(img, m, (w, h), flags=cv2.INTER_CUBIC, borderMode=cv2.BORDER_REPLICATE)
    if float(h) / float(w) >= 1.5:
        return rot90_cw(cropped, 1)
    return cropped


def looks_sideways(boxes: Iterable[Quad]) -> bool:
    """True when text lines on page are predominantly vertical (`page.rs::looks_sideways`)."""
    total = 0
    tall = 0
    for q in boxes:
        x0, y0, x1, y1 = bounds_of_quad(q)
        w = max(x1 - x0, 1.0)
        h = max(y1 - y0, 1.0)
        if max(w / h, h / w) < 2.0 or max(w, h) < 25.0:
            continue
        total += 1
        if h > w:
            tall += 1
    return total >= 3 and tall > total // 2


def mostly_tall(boxes: Iterable[Quad]) -> bool:
    """Check if majority of detected boxes are vertical."""
    total = 0
    tall = 0
    for q in boxes:
        x0, y0, x1, y1 = bounds_of_quad(q)
        w = max(x1 - x0, 1.0)
        h = max(y1 - y0, 1.0)
        total += 1
        if h > 1.5 * w:
            tall += 1
    return total >= 3 and tall * 2 > total


def reading_frame(q: Quad, flip: bool, sideways: bool, img_w: int) -> Quad:
    """Project page box into text reading coordinates for sorting (`page.rs::reading_frame`)."""
    out = []
    for x, y in q:
        if sideways:
            out.append([y, float(img_w) - x])
        elif flip:
            out.append([-x, -y])
        else:
            out.append([x, y])
    return out


def otsu_threshold(gray: np.ndarray) -> int:
    """Compute Otsu threshold matching `img.rs::otsu`."""
    thr, _ = cv2.threshold(gray, 0, 255, cv2.THRESH_BINARY + cv2.THRESH_OTSU)
    return int(thr)
