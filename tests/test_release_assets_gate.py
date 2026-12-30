"""Release publication accepts only complete production artifact sets."""
import hashlib
import json
import tempfile
import unittest
import zipfile
from pathlib import Path

from scripts.assemble_release_assets import ReleaseAssetError, assemble


class ReleaseArtifactGateTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.repo = self.root / "repo"
        self.downloads = self.root / "downloads"
        self.out = self.root / "final_release"
        (self.repo / "android/app").mkdir(parents=True)
        (self.repo / "pyproject.toml").write_text('[project]\nversion = "2.3.1"\n')
        (self.repo / "android/app/build.gradle.kts").write_text(
            'versionCode = 231\nversionName = "2.3.1"\n')
        (self.repo / "android/update.json").write_text(json.dumps({
            "versionCode": 231, "versionName": "2.3.1", "tag": "v2.3.1",
            "apk": "VeilFrame-android-arm64-v8a.apk", "sha256": "a" * 64,
            "changelog": ["fixture"],
        }))
        self.assets = {
            "VeilFrame-windows-x86_64": ["VeilFrame-windows-x86_64.exe"],
            "VeilFrame-linux-x86_64": [
                "VeilFrame-linux-x86_64.deb", "VeilFrame-linux-x86_64.tar.gz"],
            "VeilFrame-macos-arm64-tar": ["VeilFrame-macos-arm64.tar.gz"],
            "VeilFrame-macos-arm64-dmg": ["VeilFrame-macos-arm64.dmg"],
            "VeilFrame-python-dist": [
                "veilframe-2.3.1-py3-none-any.whl", "veilframe-2.3.1.tar.gz"],
            "VeilFrame-android-packages": ["VeilFrame-android-arm64-v8a.apk"],
        }
        for group, filenames in self.assets.items():
            folder = self.downloads / group
            folder.mkdir(parents=True)
            for name in filenames:
                path = folder / name
                if name.endswith(".apk"):
                    with zipfile.ZipFile(path, "w") as archive:
                        archive.writestr("AndroidManifest.xml", b"manifest")
                        archive.writestr("classes.dex", b"dex")
                else:
                    path.write_bytes(b"nonempty test artifact")

    def test_complete_release_has_correct_sha_without_debug(self):
        names = assemble(self.repo, self.downloads, self.out)
        self.assertEqual(len(names), 10)
        self.assertNotIn("app-debug.apk", names)
        actual = hashlib.sha256(
            (self.downloads / "VeilFrame-android-packages/VeilFrame-android-arm64-v8a.apk").read_bytes()
        ).hexdigest()
        data = json.loads((self.out / "update.json").read_text())
        self.assertEqual(data["sha256"], actual)
        self.assertIn("VeilFrame-android-arm64-v8a.apk",
                      (self.out / "SHA256SUMS.txt").read_text())

    def test_missing_production_apk_rejected(self):
        (self.downloads / "VeilFrame-android-packages/VeilFrame-android-arm64-v8a.apk").unlink()
        with self.assertRaises(ReleaseAssetError):
            assemble(self.repo, self.downloads, self.out)

    def test_debug_apk_cannot_substitute(self):
        folder = self.downloads / "VeilFrame-android-packages"
        (folder / "VeilFrame-android-arm64-v8a.apk").unlink()
        (folder / "app-debug.apk").write_bytes(b"debug")
        with self.assertRaises(ReleaseAssetError):
            assemble(self.repo, self.downloads, self.out)

    def test_unexpected_debug_artifact_group_rejected(self):
        folder = self.downloads / "VeilFrame-android-debug-arm64"
        folder.mkdir()
        (folder / "app-debug.apk").write_bytes(b"debug")
        with self.assertRaises(ReleaseAssetError):
            assemble(self.repo, self.downloads, self.out)

    def test_mismatched_android_version_rejected(self):
        (self.repo / "android/app/build.gradle.kts").write_text(
            'versionCode = 232\nversionName = "2.3.2"\n')
        with self.assertRaises(ReleaseAssetError):
            assemble(self.repo, self.downloads, self.out)

    def test_invalid_release_apk_rejected(self):
        (self.downloads / "VeilFrame-android-packages/VeilFrame-android-arm64-v8a.apk").write_bytes(
            b"bad content")
        with self.assertRaises(ReleaseAssetError):
            assemble(self.repo, self.downloads, self.out)

    def test_extra_files_rejected(self):
        (self.downloads / "VeilFrame-python-dist/app-debug.apk").write_bytes(b"debug")
        with self.assertRaises(ReleaseAssetError):
            assemble(self.repo, self.downloads, self.out)

    def test_partial_release_with_missing_platform_rejected(self):
        for path in (self.downloads / "VeilFrame-linux-x86_64").iterdir():
            path.unlink()
        with self.assertRaises(ReleaseAssetError):
            assemble(self.repo, self.downloads, self.out)

    def test_android_only_release_succeeds_without_desktop_assets(self):
        import shutil
        for group in (
            "VeilFrame-windows-x86_64",
            "VeilFrame-linux-x86_64",
            "VeilFrame-macos-arm64-tar",
            "VeilFrame-macos-arm64-dmg",
            "VeilFrame-python-dist",
        ):
            shutil.rmtree(self.downloads / group)
        names = assemble(self.repo, self.downloads, self.out, include_desktop=False)
        self.assertEqual(names, ["VeilFrame-android-arm64-v8a.apk", "update.json", "SHA256SUMS.txt"])
        self.assertTrue((self.out / "VeilFrame-android-arm64-v8a.apk").is_file())

    def test_android_only_release_rejects_unexpected_desktop_assets(self):
        with self.assertRaises(ReleaseAssetError):
            assemble(self.repo, self.downloads, self.out, include_desktop=False)

    def test_candidate_mode_builds_from_repo_without_mutating_live_feed_and_signs_before_sums(self):
        import base64
        import shutil
        from cryptography.hazmat.primitives import serialization
        from cryptography.hazmat.primitives.asymmetric.ed25519 import Ed25519PrivateKey
        from scripts.sign_update_manifest import verify_manifest

        # Simulate repo state: live signed 231 feed with legacy APK name, project at 232
        (self.repo / "pyproject.toml").write_text('[project]\nversion = "2.3.2"\n')
        (self.repo / "android/app/build.gradle.kts").write_text(
            'versionCode = 232\nversionName = "2.3.2"\n')
        live_feed = {
            "versionCode": 231, "versionName": "2.3.1", "tag": "v2.3.1",
            "apk": "VeilFrame-android-arm64.apk", "sha256": "b" * 64,
            "signature": "stale-signature", "changelog": ["old"],
        }
        (self.repo / "android/update.json").write_text(json.dumps(live_feed))
        (self.repo / "RELEASE_NOTES.md").write_text("# 2.3.2\n- Fixed release candidate generation\n")
        for group in (
            "VeilFrame-windows-x86_64", "VeilFrame-linux-x86_64",
            "VeilFrame-macos-arm64-tar", "VeilFrame-macos-arm64-dmg",
            "VeilFrame-python-dist",
        ):
            shutil.rmtree(self.downloads / group)

        key = Ed25519PrivateKey.generate()
        pem = self.root / "key.pem"
        pem.write_bytes(key.private_bytes(
            serialization.Encoding.PEM,
            serialization.PrivateFormat.PKCS8,
            serialization.NoEncryption(),
        ))
        spki_b64 = base64.b64encode(key.public_key().public_bytes(
            serialization.Encoding.DER,
            serialization.PublicFormat.SubjectPublicKeyInfo,
        )).decode("ascii")

        extra = self.root / "model.bin"
        extra.write_bytes(b"extra-model-bytes")

        names = assemble(
            self.repo, self.downloads, self.out,
            include_desktop=False, candidate_mode=True,
            private_pem=pem, expected_spki_base64=spki_b64,
            require_signature=True, extra_assets=[extra],
        )
        self.assertEqual(names, ["VeilFrame-android-arm64-v8a.apk", "model.bin", "update.json", "SHA256SUMS.txt"])
        # Live feed untouched
        self.assertEqual(json.loads((self.repo / "android/update.json").read_text()), live_feed)
        # Candidate manifest has new version, new apk name, verified signature
        candidate_path = self.out / "update.json"
        candidate = json.loads(candidate_path.read_text())
        self.assertEqual(candidate["versionCode"], 232)
        self.assertEqual(candidate["versionName"], "2.3.2")
        self.assertEqual(candidate["apk"], "VeilFrame-android-arm64-v8a.apk")
        self.assertNotEqual(candidate.get("signature"), "stale-signature")
        self.assertTrue(verify_manifest(candidate_path, spki_b64))
        # Final SHA256SUMS.txt matches every final file INCLUDING signed update.json and extra asset
        sums = {}
        for line in (self.out / "SHA256SUMS.txt").read_text().splitlines():
            digest, fname = line.split("  ", 1)
            sums[fname] = digest
        for fname in ("VeilFrame-android-arm64-v8a.apk", "model.bin", "update.json"):
            self.assertEqual(sums[fname], hashlib.sha256((self.out / fname).read_bytes()).hexdigest())

    def test_require_signature_without_key_fails_closed(self):
        import shutil
        for group in (
            "VeilFrame-windows-x86_64", "VeilFrame-linux-x86_64",
            "VeilFrame-macos-arm64-tar", "VeilFrame-macos-arm64-dmg",
            "VeilFrame-python-dist",
        ):
            shutil.rmtree(self.downloads / group)
        with self.assertRaises(ReleaseAssetError):
            assemble(
                self.repo, self.downloads, self.out,
                include_desktop=False, candidate_mode=True,
                require_signature=True,
            )

    def test_changed_digest_drops_stale_signature(self):
        import shutil
        data = json.loads((self.repo / "android/update.json").read_text())
        data["signature"] = "old-invalid-sig"
        (self.repo / "android/update.json").write_text(json.dumps(data))
        for group in (
            "VeilFrame-windows-x86_64", "VeilFrame-linux-x86_64",
            "VeilFrame-macos-arm64-tar", "VeilFrame-macos-arm64-dmg",
            "VeilFrame-python-dist",
        ):
            shutil.rmtree(self.downloads / group)
        assemble(self.repo, self.downloads, self.out, include_desktop=False)
        out_manifest = json.loads((self.out / "update.json").read_text())
        self.assertNotIn("signature", out_manifest)

    def test_module_cli_entry_point_signs_verifies_and_rejects_wrong_key(self):
        import base64
        import os
        import shutil
        import subprocess
        import sys
        from cryptography.hazmat.primitives import serialization
        from cryptography.hazmat.primitives.asymmetric.ed25519 import Ed25519PrivateKey

        (self.repo / "pyproject.toml").write_text('[project]\nversion = "2.3.2"\n')
        (self.repo / "android/app/build.gradle.kts").write_text(
            'versionCode = 232\nversionName = "2.3.2"\n')
        (self.repo / "RELEASE_NOTES.md").write_text(
            "# 2.3.2\n- Candidate note\n\n# 2.3.1\n- Old note must not leak\n"
        )
        for group in (
            "VeilFrame-windows-x86_64", "VeilFrame-linux-x86_64",
            "VeilFrame-macos-arm64-tar", "VeilFrame-macos-arm64-dmg",
            "VeilFrame-python-dist",
        ):
            shutil.rmtree(self.downloads / group)

        key = Ed25519PrivateKey.generate()
        other_key = Ed25519PrivateKey.generate()
        pem = self.root / "key.pem"
        pem.write_bytes(key.private_bytes(
            serialization.Encoding.PEM,
            serialization.PrivateFormat.PKCS8,
            serialization.NoEncryption(),
        ))
        good_spki = base64.b64encode(key.public_key().public_bytes(
            serialization.Encoding.DER,
            serialization.PublicFormat.SubjectPublicKeyInfo,
        )).decode("ascii")
        bad_spki = base64.b64encode(other_key.public_key().public_bytes(
            serialization.Encoding.DER,
            serialization.PublicFormat.SubjectPublicKeyInfo,
        )).decode("ascii")

        # Clean subprocess WITHOUT PYTHONPATH, matching CI invocation.
        env = {k: v for k, v in os.environ.items() if k != "PYTHONPATH"}
        repo_root = Path(__file__).resolve().parent.parent
        ok = subprocess.run(
            [
                sys.executable, "-m", "scripts.assemble_release_assets",
                "--repo-root", str(self.repo),
                "--download-root", str(self.downloads),
                "--output", str(self.out),
                "--android-only", "--candidate-mode",
                "--notes-file", str(self.repo / "RELEASE_NOTES.md"),
                "--private-pem", str(pem),
                "--expected-spki-base64", good_spki,
                "--require-signature",
            ],
            cwd=repo_root, env=env, capture_output=True, text=True, timeout=30,
        )
        self.assertEqual(ok.returncode, 0, msg=ok.stderr + ok.stdout)
        manifest = json.loads((self.out / "update.json").read_text())
        self.assertEqual(manifest["changelog"], ["Candidate note"])

        bad_out = self.root / "bad_release"
        bad = subprocess.run(
            [
                sys.executable, "-m", "scripts.assemble_release_assets",
                "--repo-root", str(self.repo),
                "--download-root", str(self.downloads),
                "--output", str(bad_out),
                "--android-only", "--candidate-mode",
                "--private-pem", str(pem),
                "--expected-spki-base64", bad_spki,
                "--require-signature",
            ],
            cwd=repo_root, env=env, capture_output=True, text=True, timeout=30,
        )
        self.assertNotEqual(bad.returncode, 0)
        self.assertIn("failed verification", (bad.stderr + bad.stdout).lower())

    def test_extract_notes_bullets_strips_inline_markdown(self):
        from scripts.assemble_release_assets import extract_notes_bullets

        notes = self.root / "NOTES.md"
        notes.write_text(
            "## v2.3.2\n"
            "- **Brand & Icons:** Bone Monolith `VF` identity with *clean* [docs](https://example.com/d).\n"
            "- Models on [`ocria-models-v1.5.2`](https://example.com/m) and **plain** `flag`.\n"
            "## v2.3.1\n"
            "- Old item\n",
            encoding="utf-8",
        )
        bullets = extract_notes_bullets(notes, "2.3.2")
        self.assertEqual(
            bullets,
            [
                "Brand & Icons: Bone Monolith VF identity with clean docs.",
                "Models on ocria-models-v1.5.2 and plain flag.",
            ],
        )


if __name__ == "__main__":
    unittest.main()
