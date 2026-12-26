"""Failure and cancellation cases for the desktop folder scanner."""

import argparse
import json
from pathlib import Path

import pytest

from veilframe.folder import cli
from veilframe.folder.duplicates import duplicate_finder, hasher
from veilframe.folder.scanner import FolderScanner, ScanConfig, ScanProfile


@pytest.fixture
def copies(tmp_path):
    for i in range(8):
        (tmp_path / f"copy{i}.txt").write_bytes(b"same bytes" * 1024)
    return tmp_path


@pytest.mark.parametrize("profile", [ScanProfile.INTEGRITY, ScanProfile.DUPLICATES])
def test_cancel_during_hash_does_not_publish_results(copies, profile):
    scanner = FolderScanner(ScanConfig.from_profile(profile, hash_workers=1))
    completed = []
    db = copies / "cancelled.db"

    def cancel_after_one(done, total, path):
        if Path(path).parent == copies:
            completed.append(path)
            scanner.cancel()

    result = scanner.scan(str(copies), db_path=str(db), on_progress=cancel_after_one)
    assert len(completed) == 1
    assert result.is_cancelled and result.stats is None
    assert not db.exists()


def test_cancel_during_fingerprint_stops_before_full_read(copies, monkeypatch):
    scanner = FolderScanner(ScanConfig.from_profile(ScanProfile.DUPLICATES))
    calls = []
    original = duplicate_finder.compute_quick_fingerprint

    def fingerprint(path, size):
        calls.append(path)
        scanner.cancel()
        return original(path, size)

    monkeypatch.setattr(duplicate_finder, "compute_quick_fingerprint", fingerprint)
    result = scanner.scan(str(copies))
    assert len(calls) == 1
    assert result.is_cancelled and not any(f.hash_value for f in result.files)


@pytest.mark.parametrize("profile", [ScanProfile.INTEGRITY, ScanProfile.DUPLICATES])
def test_unreadable_file_is_reported_once(copies, profile, monkeypatch):
    failed = copies / "copy0.txt"
    original = hasher.compute_file_hash

    def read(path, **kwargs):
        if Path(path) == failed:
            raise OSError("file went offline")
        return original(path, **kwargs)

    errors = []
    monkeypatch.setattr(hasher, "compute_file_hash", read)
    result = FolderScanner(ScanConfig.from_profile(profile)).scan(str(copies), on_error=errors.append)
    assert result.stats.error_count == 1
    assert errors == result.errors
    assert errors[0].path == str(failed)
    assert "offline" in errors[0].message
    assert result.stats.duplicate_groups[0].file_count == 7


def test_hash_none_still_verifies_duplicate_candidates(copies, capsys):
    (copies / "unique.txt").write_text("only one")
    parser = argparse.ArgumentParser()
    cli.add_folder_subparsers(parser.add_subparsers())
    args = parser.parse_args(["folder", "scan", str(copies), "--duplicates", "--hash", "none", "--json"])
    args.func(args)
    report = json.loads(capsys.readouterr().out)
    assert report["stats"]["duplicate_groups"][0]["file_count"] == 8
    assert report["stats"]["error_count"] == 0
    assert next(f for f in report["files"] if f["name"] == "unique.txt")["hash_value"] is None


def test_dupes_export_keeps_stdout_machine_readable(copies, capsys):
    args = argparse.Namespace(target=str(copies), hash="sha256", json=True, export=str(copies / "dupes.json"))
    cli.cmd_folder_dupes(args)
    assert json.loads(capsys.readouterr().out)["duplicate_groups_count"] == 1
    assert Path(args.export).is_file()


def test_zero_chunk_size_cannot_make_different_files_look_identical(tmp_path):
    for name, byte in (("a", b"a"), ("b", b"b")):
        (tmp_path / name).write_bytes(b"x" * 8192 + byte + b"x" * 8192)
    config = ScanConfig.from_profile(ScanProfile.INTEGRITY, chunk_size_bytes=0)
    result = FolderScanner(config).scan(str(tmp_path))
    assert result.stats.duplicate_groups == []
    assert result.stats.error_count == 2
