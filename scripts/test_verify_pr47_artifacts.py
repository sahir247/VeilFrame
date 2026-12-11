import subprocess

import pytest
from pypdf import PdfWriter
from pypdf.generic import ArrayObject, ByteStringObject, DictionaryObject, NameObject

from verify_pr47_artifacts import VerificationError, verify_pdf, verify_timeline, verify_video, unique_object


def pdf_fixture(path, ident, extra=None):
    writer = PdfWriter()
    writer.add_blank_page(300, 400)
    writer.metadata = None
    writer._ID = ArrayObject([ByteStringObject(ident), ByteStringObject(ident)])
    if extra:
        writer.root_object.update(extra)
    with path.open("wb") as output:
        writer.write(output)


def test_pdf_independent_structure(tmp_path):
    src, out = tmp_path / "source.pdf", tmp_path / "result.pdf"
    pdf_fixture(src, b"s" * 16)
    pdf_fixture(out, b"o" * 16)
    assert verify_pdf(out, src, metadata=True, scripts=True, attachments=True, flattened=True)["pages"] == 1
    pdf_fixture(out, b"s" * 16)
    with pytest.raises(VerificationError, match="source ID reused"):
        verify_pdf(out, src, metadata=True)
    pdf_fixture(out, b"o" * 16, {NameObject("/PieceInfo"): DictionaryObject()})
    with pytest.raises(VerificationError, match="metadata entry remains"):
        verify_pdf(out, src, metadata=True)
    pdf_fixture(out, b"o" * 16, {NameObject("/OpenAction"): DictionaryObject({NameObject("/S"): NameObject("/JavaScript")})})
    with pytest.raises(VerificationError, match="script or XFA"):
        verify_pdf(out, src, scripts=True)
    pdf_fixture(out, b"o" * 16, {NameObject("/AF"): ArrayObject()})
    with pytest.raises(VerificationError, match="attachment entry remains"):
        verify_pdf(out, src, attachments=True)
    with pytest.raises(VerificationError, match="budget"):
        verify_pdf(out, src, metadata=True, max_entries=1)


def test_vfr_ticks_and_audio_contract():
    streams = [{"codec_type": "video", "time_base": "1/1000", "duration_ts": 120},
               {"codec_type": "audio", "time_base": "1/1000", "duration_ts": 120}]
    frames = [{"pts": t} for t in (0, 40, 90)]
    plan = {"audio_streams": 1, "duration_seconds": "3/25", "audio_duration_seconds": ["3/25"],
            "pts_seconds": ["0", "1/25", "9/100"], "tolerance_us": 0}
    assert verify_timeline(streams, frames, plan)["frames"] == 3
    with pytest.raises(VerificationError, match="frame timestamp differs"):
        verify_timeline(streams, [{"pts": t} for t in (0, 40, 80)], plan)
    with pytest.raises(VerificationError, match="non-increasing"):
        verify_timeline(streams, [{"pts": t} for t in (0, 40, 40)], plan)
    with pytest.raises(VerificationError, match="audio stream count"):
        verify_timeline(streams[:1], frames, plan)


def test_real_ffprobe_fixture(tmp_path):
    output = tmp_path / "cfr.mp4"
    subprocess.run(["ffmpeg", "-v", "error", "-f", "lavfi", "-i", "color=s=64x64:r=4:d=1",
                    "-c:v", "mpeg4", "-an", str(output)], check=True, timeout=30)
    plan = {"audio_streams": 0, "duration_seconds": "1", "pts_seconds": ["0", "1/4", "1/2", "3/4"],
            "tolerance_us": 0}
    assert verify_video(output, plan)["frames"] == 4


def test_reject_duplicate_json_key():
    with pytest.raises(VerificationError, match="duplicate JSON key"):
        unique_object([("x", 1), ("x", 2)])
