"""Independent fixture-output checks, not a general privacy or visual-fidelity certificate."""
import argparse
import hashlib
import json
import subprocess
import tempfile
from fractions import Fraction
from pathlib import Path


class VerificationError(ValueError):
    pass


def require(condition, message):
    if not condition:
        raise VerificationError(message)


def digest(path):
    with Path(path).open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def read_pdf(path):
    from pypdf import PdfReader
    reader = PdfReader(path, strict=True)
    require(not reader.is_encrypted, "encrypted fixture output")
    return reader


def pdf_ids(reader):
    values = reader.trailer.get("/ID")
    return [] if values is None else [value.original_bytes for value in values]


def verify_pdf(path, source, metadata=False, scripts=False, attachments=False,
               flattened=False, max_entries=250_000):
    from pypdf.generic import ArrayObject, DictionaryObject, IndirectObject

    def value(dictionary, key):
        raw = dictionary.get(key)
        return raw.get_object() if isinstance(raw, IndirectObject) else raw
    require(metadata or scripts or attachments or flattened, "select at least one PDF contract")
    original, output = read_pdf(source), read_pdf(path)
    require(len(original.pages) == len(output.pages), "page count changed")
    for before, after in zip(original.pages, output.pages):
        for box in ("mediabox", "cropbox"):
            require(tuple(getattr(before, box)) == tuple(getattr(after, box)), "page box changed")
        require(before.rotation == after.rotation, "page rotation changed")
        if flattened:
            require(not value(after, "/Annots"), "page annotations remain")
    if flattened:
        require(not output.get_fields(), "form fields remain")
    if metadata:
        require(not output.metadata, "Info dictionary not empty")
        ids = pdf_ids(output)
        require(len(ids) == 2 and len(ids[0]) == 16 and ids[0] == ids[1], "invalid regenerated ID")
        require(ids[0] not in pdf_ids(original), "source ID reused")
    pending = [output.trailer if metadata else output.trailer.raw_get("/Root")]
    seen_refs, seen_objects = set(), set()
    entries = 0
    while pending:
        node = pending.pop()
        entries += 1
        require(entries <= max_entries, "PDF traversal budget exceeded")
        if isinstance(node, IndirectObject):
            key = (node.idnum, node.generation)
            if key in seen_refs:
                continue
            seen_refs.add(key)
            resolved = node.get_object()
            require(resolved is not None and not isinstance(resolved, IndirectObject), "invalid PDF reference")
            pending.append(resolved)
            continue
        if not isinstance(node, (DictionaryObject, ArrayObject)):
            continue
        if id(node) in seen_objects:
            continue
        seen_objects.add(id(node))
        if isinstance(node, DictionaryObject):
            keys = set(node.keys())
            if metadata:
                require(not keys.intersection({"/Metadata", "/PieceInfo"}), "metadata entry remains")
            if scripts:
                require(not keys.intersection({"/JS", "/JavaScript", "/XFA"}) and
                        value(node, "/S") != "/JavaScript", "script or XFA remains")
            if attachments:
                require(not keys.intersection({"/EmbeddedFiles", "/AF", "/EF", "/RF"}) and
                        value(node, "/Type") != "/EmbeddedFile" and value(node, "/Subtype") != "/FileAttachment" and
                        not (value(node, "/Type") == "/Filespec" and "/EP" in keys), "attachment entry remains")
            if scripts or attachments:
                require(value(node, "/Subtype") not in {"/RichMedia", "/3D", "/Movie", "/Sound", "/Screen"},
                        "unsupported multimedia payload")
            children = node.values()
        else:
            children = node
        require(len(children) <= max_entries - entries - len(pending), "PDF traversal budget exceeded")
        pending.extend(children)
    return {"pages": len(output.pages), "graph_entries": entries, "source_sha256": digest(source),
            "sha256": digest(path), "contracts": {"metadata": metadata, "scripts": scripts,
            "attachments": attachments, "flattened": flattened}, "scope": "reachable PDF structure only"}


def _raster_min_pixel(path, page_index):
    """Best-effort independent page rasterizer returning (min_channel, max_channel) or None."""
    import shutil
    try:
        import pypdfium2 as pdfium  # type: ignore
        doc = pdfium.PdfDocument(str(path))
        try:
            page = doc[page_index]
            bitmap = page.render(scale=1.0).to_pil().convert("RGB")
            extrema = bitmap.getextrema()
            return min(lo for lo, _ in extrema), max(hi for _, hi in extrema)
        finally:
            doc.close()
    except Exception:
        pass
    try:
        import fitz  # type: ignore
        doc = fitz.open(str(path))
        try:
            pix = doc[page_index].get_pixmap(dpi=72, colorspace=fitz.csRGB, alpha=False)
            samples = pix.samples
            return (min(samples), max(samples)) if samples else (255, 255)
        finally:
            doc.close()
    except Exception:
        pass
    if shutil.which("pdftoppm"):
        with tempfile.TemporaryDirectory() as tmp:
            prefix = Path(tmp) / "page"
            subprocess.run(
                ["pdftoppm", "-f", str(page_index + 1), "-l", str(page_index + 1),
                 "-r", "72", "-ppm", "-singlefile", str(path), str(prefix)],
                check=True, stdout=subprocess.DEVNULL, stderr=subprocess.PIPE, timeout=30,
            )
            ppm = prefix.with_suffix(".ppm").read_bytes()
            # Binary P6 header: P6\n<w> <h>\n<maxval>\n<rgb bytes>
            parts = ppm.split(b"\n", 3)
            if len(parts) == 4 and parts[0].strip() == b"P6":
                rgb = parts[3]
                return (min(rgb), max(rgb)) if rgb else (255, 255)
    return None


def _stream_has_non_white_paint_ops(page) -> bool:
    """Fallback operator check rejecting white-only rectangles when no rasterizer is installed."""
    contents = page.get_contents()
    if contents is None:
        return False
    raw = contents.get_data()
    if not raw:
        return False
    if page.get("/Resources") and page["/Resources"].get_object().get("/XObject"):
        return True
    text = raw.decode("latin-1", errors="ignore")
    # Text drawing operators always render foreground glyphs.
    if any(tok in text for tok in (" Tj", " TJ", "\nTj", "\nTJ")):
        return True
    # Reject streams that only set white color (1 1 1 rg/RG or 1 g/G) and paint rectangles.
    import re
    non_white = False
    for m in re.finditer(r"(\d*\.?\d+)\s+(\d*\.?\d+)\s+(\d*\.?\d+)\s+(?:rg|RG)\b", text):
        if any(float(g) < 0.98 for g in m.groups()):
            non_white = True
    for m in re.finditer(r"(?<![\d.])(\d*\.?\d+)\s+(?:g|G)\b", text):
        if float(m.group(1)) < 0.98:
            non_white = True
    for m in re.finditer(r"(\d*\.?\d+)\s+(\d*\.?\d+)\s+(\d*\.?\d+)\s+(\d*\.?\d+)\s+(?:k|K)\b", text):
        if any(float(g) > 0.02 for g in m.groups()):
            non_white = True
    return non_white


def verify_pdf_appearance(path, source, require_non_blank_when_source_non_blank=True, min_text_ratio=0.5):
    """Independent appearance check catching white/erased pages that pass structure checks (H08)."""
    original, output = read_pdf(source), read_pdf(path)
    require(len(original.pages) == len(output.pages), "page count changed")
    page_checks = []
    used_rasterizer = False
    for index, (before, after) in enumerate(zip(original.pages, output.pages), start=1):
        src_text = (before.extract_text() or "").strip()
        out_text = (after.extract_text() or "").strip()
        src_range = _raster_min_pixel(source, index - 1)
        out_range = _raster_min_pixel(path, index - 1)
        if src_range is not None and out_range is not None:
            used_rasterizer = True
            src_non_blank = src_range[0] < 250 or bool(src_text)
            out_non_blank = out_range[0] < 250 or bool(out_text)
        else:
            src_non_blank = bool(src_text) or _stream_has_non_white_paint_ops(before)
            out_non_blank = bool(out_text) or _stream_has_non_white_paint_ops(after)
        if require_non_blank_when_source_non_blank and src_non_blank:
            require(out_non_blank, f"page {index} rendered blank/white-only while source page has visible content")
        if src_text:
            src_tokens = set(src_text.split())
            out_tokens = set(out_text.split())
            ratio = len(src_tokens & out_tokens) / max(1, len(src_tokens))
            if out_text and ratio < min_text_ratio:
                raise VerificationError(
                    f"page {index} extracted text overlap too low ({ratio:.2f} < {min_text_ratio:.2f})"
                )
        page_checks.append({
            "page": index,
            "source_text_len": len(src_text),
            "output_text_len": len(out_text),
            "source_non_blank": src_non_blank,
            "output_non_blank": out_non_blank,
            "raster_min_source": src_range[0] if src_range else None,
            "raster_min_output": out_range[0] if out_range else None,
        })
    return {
        "pages": len(output.pages),
        "source_sha256": digest(source),
        "sha256": digest(path),
        "used_rasterizer": used_rasterizer,
        "page_checks": page_checks,
        "scope": "raster pixel non-blank check" if used_rasterizer else "text + non-white paint-operator check",
    }


def probe(path, *options):
    with tempfile.TemporaryFile() as report:
        result = subprocess.run(["ffprobe", "-v", "error", *options, "-of", "json", str(path)],
                                check=True, stdout=report, stderr=subprocess.PIPE, timeout=120)
        require(not result.stderr, "ffprobe reported decoding errors")
        require(report.tell() <= 32 * 1024 * 1024, "probe output budget exceeded")
        report.seek(0)
        return json.load(report)


def verify_timeline(streams, frames, plan):
    video = [s for s in streams if s["codec_type"] == "video"]
    audio = [s for s in streams if s["codec_type"] == "audio"]
    require(len(video) == 1, "expected one video stream")
    require(type(plan["audio_streams"]) is int and len(audio) == plan["audio_streams"], "audio stream count differs")
    scale = Fraction(video[0]["time_base"])
    require(type(plan["tolerance_us"]) is int and plan["tolerance_us"] >= 0, "invalid tolerance")
    tolerance = Fraction(plan["tolerance_us"], 1_000_000)
    require(scale > 0, "invalid timestamp units")

    def rational(value):
        require(type(value) in {str, int}, "expected rational string or integer")
        return Fraction(value)

    expected = [rational(value) for value in plan["pts_seconds"]]
    actual = [int(frame["pts"]) * scale for frame in frames]
    require(0 < len(expected) == len(actual) <= 250_000, "frame count differs")
    require(all(b > a for a, b in zip(actual, actual[1:])), "non-increasing frame timestamps")
    require(all(abs(a-b) <= tolerance for a,b in zip(actual, expected)), "frame timestamp differs")
    duration = int(video[0]["duration_ts"]) * scale
    require(abs(duration - rational(plan["duration_seconds"])) <= tolerance, "video duration differs")
    if audio:
        expected_audio = plan["audio_duration_seconds"]
        require(len(expected_audio) == len(audio), "missing expected audio durations")
        expected_starts = plan.get("audio_start_seconds")
        if expected_starts is not None:
            require(len(expected_starts) == len(audio), "missing expected audio starts")
        for index, (stream, target) in enumerate(zip(audio, expected_audio)):
            audio_scale = Fraction(stream["time_base"])
            require(audio_scale > 0, "invalid audio timestamp units")
            duration_a = int(stream["duration_ts"]) * audio_scale
            require(abs(duration_a - rational(target)) <= tolerance, "audio duration differs")
            if expected_starts is not None:
                require("start_pts" in stream and
                        abs(int(stream["start_pts"]) * audio_scale - rational(expected_starts[index])) <= tolerance,
                        "audio start differs")
    return {"frames": len(actual), "duration_seconds": str(duration), "audio_streams": len(audio)}


def verify_video(path, plan):
    streams = probe(path, "-show_streams")["streams"]
    frames = probe(path, "-select_streams", "v:0", "-show_frames", "-show_entries",
                   "frame=pts")["frames"]
    return {**verify_timeline(streams, frames, plan), "sha256": digest(path)}


def unique_object(pairs):
    result = {}
    for key, value in pairs:
        require(key not in result, "duplicate JSON key")
        result[key] = value
    return result


def verify_bundle(path, encoding, budget, expected_tokens=None, json_format=False):
    import tiktoken
    require(encoding in {"cl100k_base", "o200k_base"} and budget > 0, "invalid token contract")
    with Path(path).open("rb") as stream:
        raw = stream.read(2 * 1024 * 1024 + 1)
    require(0 < len(raw) <= 2 * 1024 * 1024, "bundle exceeds exact-tokenization byte limit")
    text = raw.decode("utf-8", errors="strict")
    if json_format:
        data = json.loads(text, object_pairs_hook=unique_object)
        files = data["files"]
        require(isinstance(files, dict) and all(isinstance(v, str) for v in files.values()), "invalid files map")
        require(type(data["included_files"]) is int and len(files) == data["included_files"] > 0,
                "included file count differs")
    count = len(tiktoken.get_encoding(encoding).encode_ordinary(text))
    require(count <= budget, "complete bundle exceeds token budget")
    require(expected_tokens is None or count == expected_tokens, "app and independent token counts differ")
    return {"tokens": count, "encoding": encoding, "sha256": hashlib.sha256(raw).hexdigest()}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    sub = parser.add_subparsers(dest="mode", required=True)
    pdf = sub.add_parser("pdf")
    pdf.add_argument("path", type=Path)
    pdf.add_argument("source", type=Path)
    for flag in ("metadata", "scripts", "attachments", "flattened"):
        pdf.add_argument("--" + flag, action="store_true")
    pdf_app = sub.add_parser("pdf-appearance")
    pdf_app.add_argument("path", type=Path)
    pdf_app.add_argument("source", type=Path)
    pdf_app.add_argument("--min-text-ratio", type=float, default=0.5)
    video = sub.add_parser("video")
    video.add_argument("path", type=Path)
    video.add_argument("plan", type=Path)
    bundle = sub.add_parser("bundle")
    bundle.add_argument("path", type=Path)
    bundle.add_argument("encoding", choices=("cl100k_base", "o200k_base"))
    bundle.add_argument("budget", type=int)
    bundle.add_argument("--expected-tokens", type=int)
    bundle.add_argument("--json-format", action="store_true")
    args = vars(parser.parse_args())
    mode = args.pop("mode")
    if mode == "video":
        args["plan"] = json.loads(args["plan"].read_text(encoding="utf-8"), object_pairs_hook=unique_object)
    report = {
        "pdf": verify_pdf,
        "pdf-appearance": verify_pdf_appearance,
        "video": verify_video,
        "bundle": verify_bundle,
    }[mode](**args)
    print(json.dumps(report, indent=2, sort_keys=True))


if __name__ == "__main__":
    main()
