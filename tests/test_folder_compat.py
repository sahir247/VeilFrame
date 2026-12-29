"""Regression tests for legacy positional folder-module compatibility APIs (D01)."""
import tempfile
import unittest
from pathlib import Path

from veilframe.folder.duplicate import DuplicateFinder
from veilframe.folder.hasher import ParallelHashEngine
from veilframe.folder.models.file_record import FileRecord


class FolderCompatibilityTests(unittest.TestCase):
    def test_positional_duplicate_finder_groups_identical_files(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            a = root / "a.bin"
            b = root / "b.bin"
            c = root / "c.bin"
            a.write_bytes(b"identical-payload-47")
            b.write_bytes(b"identical-payload-47")
            c.write_bytes(b"distinct-payload-99!")
            records = [
                FileRecord(path=str(p), relative_path=p.name, size=p.stat().st_size, modified=p.stat().st_mtime)
                for p in (a, b, c)
            ]
            seen = []
            finder = DuplicateFinder("sha256", 2, 4096)
            groups = finder.find_duplicates(records, True, lambda stage, cur, tot: seen.append((stage, cur, tot)))
            self.assertEqual(len(groups), 1)
            self.assertEqual({r.relative_path for r in groups[0].files}, {"a.bin", "b.bin"})
            self.assertTrue(seen)

    def test_positional_parallel_hash_engine_callback_receives_file_record(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            p1 = root / "one.txt"
            p2 = root / "two.txt"
            p1.write_text("alpha", encoding="utf-8")
            p2.write_text("beta", encoding="utf-8")
            records = [
                FileRecord(path=str(p), relative_path=p.name, size=p.stat().st_size, modified=p.stat().st_mtime)
                for p in (p1, p2)
            ]
            callbacks = []
            engine = ParallelHashEngine(2, "sha256", 4096)
            results = engine.hash_files(records, lambda cur, tot, rec: callbacks.append((cur, tot, rec)))
            self.assertEqual(len(results), 2)
            self.assertEqual(len(callbacks), 2)
            self.assertTrue(all(isinstance(rec, FileRecord) for _, _, rec in callbacks))


if __name__ == "__main__":
    unittest.main()
