import subprocess

import pytest
from verify_pr47_artifacts import (
    VerificationError, verify_pdf, verify_timeline, verify_video, unique_object, verify_bundle
)


def pdf_fixture(path, ident, extra=b""):
    # Independent fixture producer: do not depend on pypdf's private writer
    # fields, including the renamed _ID in pypdf 7.3.
    objects = [
        b"<< /Type /Catalog /Pages 2 0 R " + extra + b" >>",
        b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
        b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 300 400] /Resources << >> >>",
    ]
    pdf = bytearray(b"%PDF-1.7\n")
    offsets = [0]
    for number, obj in enumerate(objects, 1):
        offsets.append(len(pdf))
        pdf.extend(f"{number} 0 obj\n".encode() + obj + b"\nendobj\n")
    xref = len(pdf)
    pdf.extend(f"xref\n0 {len(offsets)}\n0000000000 65535 f \n".encode())
    for offset in offsets[1:]:
        pdf.extend(f"{offset:010d} 00000 n \n".encode())
    identifier = ident.hex().encode()
    pdf.extend(b"trailer\n<< /Size 4 /Root 1 0 R /ID [<" + identifier + b"><" + identifier +
               b">] >>\nstartxref\n" + str(xref).encode() + b"\n%%EOF\n")
    path.write_bytes(pdf)


def test_pdf_independent_structure(tmp_path):
    src, out = tmp_path / "source.pdf", tmp_path / "result.pdf"
    pdf_fixture(src, b"s" * 16)
    pdf_fixture(out, b"o" * 16)
    assert verify_pdf(out, src, metadata=True, scripts=True, attachments=True, flattened=True)["pages"] == 1
    pdf_fixture(out, b"s" * 16)
    with pytest.raises(VerificationError, match="source ID reused"):
        verify_pdf(out, src, metadata=True)
    pdf_fixture(out, b"o" * 16, b"/PieceInfo << >>")
    with pytest.raises(VerificationError, match="metadata entry remains"):
        verify_pdf(out, src, metadata=True)
    pdf_fixture(out, b"o" * 16, b"/OpenAction << /S /JavaScript >>")
    with pytest.raises(VerificationError, match="script or XFA"):
        verify_pdf(out, src, scripts=True)
    pdf_fixture(out, b"o" * 16, b"/AF []")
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

@pytest.mark.parametrize("encoding,tokens", [("o200k_base", 8), ("cl100k_base", 9)])
def test_independent_reference_token_counts(tmp_path, encoding, tokens):
    # Same published reference vector as Android BundleTokenizerTest.
    # https://developers.openai.com/cookbook/examples/how_to_count_tokens_with_tiktoken
    path = tmp_path / "fixture.txt"
    path.write_text("お誕生日おめでとう", encoding="utf-8")
    assert verify_bundle(path, encoding, tokens, expected_tokens=tokens)["tokens"] == tokens
    with pytest.raises(VerificationError, match="token budget"):
        verify_bundle(path, encoding, tokens - 1)
    with pytest.raises(VerificationError, match="token counts differ"):
        verify_bundle(path, encoding, tokens, expected_tokens=tokens - 1)


def test_bundle_json_structure_and_unicode(tmp_path):
    path = tmp_path / "bundle.json"
    path.write_text('{"included_files":1,"files":{"日本語.md":"বাংলা 😀"}}', encoding="utf-8")
    assert verify_bundle(path, "o200k_base", 100, json_format=True)["tokens"] > 0
    path.write_text('{"included_files":2,"files":{"a":"x","a":"y"}}', encoding="utf-8")
    with pytest.raises(VerificationError, match="duplicate JSON key"):
        verify_bundle(path, "o200k_base", 100, json_format=True)
    path.write_text('{"included_files":true,"files":{"a":"x"}}', encoding="utf-8")
    with pytest.raises(VerificationError, match="included file count"):
        verify_bundle(path, "o200k_base", 100, json_format=True)


def test_audio_offset_and_invalid_timeline_plan():
    streams = [{"codec_type": "video", "time_base": "1/1000", "duration_ts": 120},
               {"codec_type": "audio", "time_base": "1/1000", "duration_ts": 120, "start_pts": 20}]
    frames = [{"pts": t} for t in (0, 40, 90)]
    plan = {"audio_streams": 1, "duration_seconds": "3/25", "audio_duration_seconds": ["3/25"],
            "audio_start_seconds": ["0"], "pts_seconds": ["0", "1/25", "9/100"], "tolerance_us": 0}
    with pytest.raises(VerificationError, match="audio start"):
        verify_timeline(streams, frames, plan)
    plan["audio_start_seconds"] = ["1/50"]
    assert verify_timeline(streams, frames, plan)["frames"] == 3
    plan["audio_streams"] = True
    with pytest.raises(VerificationError, match="audio stream count"):
        verify_timeline(streams, frames, plan)
