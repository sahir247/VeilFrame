"""Tests for scripts/sign_update_manifest.py Curve25519 key validation and canonical signing."""
import json
import tempfile
import unittest
from pathlib import Path

from scripts.sign_update_manifest import (
    canonicalize_json_for_signing,
    main,
    sign_manifest,
    validate_spki_curve_point,
    verify_manifest,
)


class SignUpdateManifestTests(unittest.TestCase):
    PLACEHOLDER_OFF_CURVE_SPKI = "MCowBQYDK2VwAyEAm+y6kG/gWd7rU6B6z7VpW3rM5s+bL1/uP4V5mK3Q0G8="

    def test_rejects_off_curve_placeholder_key(self):
        self.assertFalse(validate_spki_curve_point(self.PLACEHOLDER_OFF_CURVE_SPKI))

    def test_keygen_sign_and_verify_roundtrip_and_tamper_rejection(self):
        with tempfile.TemporaryDirectory() as tmp_dir:
            tmp = Path(tmp_dir)
            priv_pem = tmp / "ed25519_priv.pem"
            manifest = tmp / "update.json"
            manifest.write_text(
                json.dumps({
                    "versionCode": 231,
                    "versionName": "2.3.1",
                    "apk": "VeilFrame-android-arm64-v8a.apk",
                    "sha256": "a" * 64,
                }),
                encoding="utf-8",
            )
            import io
            from contextlib import redirect_stdout

            buf = io.StringIO()
            with redirect_stdout(buf):
                rc = main(["keygen", "--out-private-pem", str(priv_pem)])
            self.assertEqual(rc, 0)
            spki_line = [ln for ln in buf.getvalue().splitlines() if ln.startswith("SPKI_BASE64=")][0]
            spki_b64 = spki_line.split("=", 1)[1].strip()
            self.assertTrue(validate_spki_curve_point(spki_b64))

            canonical = canonicalize_json_for_signing(json.loads(manifest.read_text(encoding="utf-8")))
            self.assertEqual(
                canonical.decode("utf-8"),
                '{"apk":"VeilFrame-android-arm64-v8a.apk","sha256":"' + ("a" * 64) + '","versionCode":231,"versionName":"2.3.1"}',
            )

            sign_manifest(manifest, priv_pem)
            self.assertTrue(verify_manifest(manifest, spki_b64))

            tampered = json.loads(manifest.read_text(encoding="utf-8"))
            tampered["sha256"] = "b" * 64
            manifest.write_text(json.dumps(tampered), encoding="utf-8")
            with self.assertRaises(Exception):
                verify_manifest(manifest, spki_b64)


if __name__ == "__main__":
    unittest.main()
