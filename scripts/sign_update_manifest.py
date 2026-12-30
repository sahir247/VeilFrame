#!/usr/bin/env python3
"""Generate an Ed25519 signing identity or canonically sign/verify android/update.json.

Produces canonical JSON identical to AppUpdateManager.canonicalizeJsonForSigning so the
repository owner can provision EMBEDDED_MANIFEST_ED25519_PUBLIC_KEY and attach an
authentic Ed25519 signature to release manifests.
"""
from __future__ import annotations

import argparse
import base64
import json
import sys
from pathlib import Path

from cryptography.hazmat.primitives import serialization
from cryptography.hazmat.primitives.asymmetric.ed25519 import (
    Ed25519PrivateKey,
    Ed25519PublicKey,
)


def canonicalize_json_for_signing(obj: dict) -> bytes:
    """Serialize manifest canonically excluding top-level 'signature'."""
    def encode_val(val):
        if isinstance(val, dict):
            items = ",".join(
                f"{json.dumps(k, ensure_ascii=False)}:{encode_val(val[k])}"
                for k in sorted(val.keys())
            )
            return "{" + items + "}"
        if isinstance(val, list):
            return "[" + ",".join(encode_val(item) for item in val) + "]"
        if val is None:
            return "null"
        if isinstance(val, bool):
            return "true" if val else "false"
        if isinstance(val, int):
            return str(val)
        if isinstance(val, float):
            if val != val or val in (float("inf"), float("-inf")):
                return "null"
            return str(int(val)) if val.is_integer() else str(val)
        return json.dumps(str(val), ensure_ascii=False)

    root_items = ",".join(
        f"{json.dumps(k, ensure_ascii=False)}:{encode_val(obj[k])}"
        for k in sorted(k for k in obj.keys() if k != "signature")
    )
    return ("{" + root_items + "}").encode("utf-8")


def validate_spki_curve_point(spki_b64: str) -> bool:
    """Verify SPKI public key decodes cleanly and lies on Curve25519."""
    raw = base64.b64decode(spki_b64.strip())
    if len(raw) != 44:
        return False
    pub = serialization.load_der_public_key(raw)
    if not isinstance(pub, Ed25519PublicKey):
        return False
    key_bytes = raw[12:]
    p = (1 << 255) - 19
    d = (-121665 * pow(121666, p - 2, p)) % p
    y_int = int.from_bytes(key_bytes, "little") & ((1 << 255) - 1)
    if y_int >= p:
        return False
    y2 = (y_int * y_int) % p
    u = (y2 - 1) % p
    v = (d * y2 + 1) % p
    x2 = (u * pow(v, p - 2, p)) % p
    return x2 == 0 or pow(x2, (p - 1) // 2, p) == 1


def sign_manifest(manifest_path: Path, private_pem: Path, out_path: Path | None = None) -> str:
    manifest = json.loads(manifest_path.read_text(encoding="utf-8"))
    priv = serialization.load_pem_private_key(private_pem.read_bytes(), password=None)
    if not isinstance(priv, Ed25519PrivateKey):
        raise ValueError("Private key is not Ed25519")
    sig = priv.sign(canonicalize_json_for_signing(manifest))
    sig_b64 = base64.b64encode(sig).decode("ascii")
    manifest["signature"] = sig_b64
    target = out_path or manifest_path
    target.write_text(json.dumps(manifest, indent=2) + "\n", encoding="utf-8")
    return sig_b64


def verify_manifest(manifest_path: Path, spki_b64: str) -> bool:
    if not validate_spki_curve_point(spki_b64):
        return False
    manifest = json.loads(manifest_path.read_text(encoding="utf-8"))
    sig_b64 = manifest.get("signature", "").strip()
    if not sig_b64:
        return False
    pub = serialization.load_der_public_key(base64.b64decode(spki_b64.strip()))
    pub.verify(base64.b64decode(sig_b64), canonicalize_json_for_signing(manifest))
    return True


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Sign or verify VeilFrame update.json manifests")
    sub = parser.add_subparsers(dest="cmd", required=True)

    p_check = sub.add_parser("check-key")
    p_check.add_argument("--spki-base64", required=True)

    p_gen = sub.add_parser("keygen")
    p_gen.add_argument("--out-private-pem", type=Path, required=True)

    p_sign = sub.add_parser("sign")
    p_sign.add_argument("--manifest", type=Path, required=True)
    p_sign.add_argument("--private-pem", type=Path, required=True)
    p_sign.add_argument("--out", type=Path)

    p_ver = sub.add_parser("verify")
    p_ver.add_argument("--manifest", type=Path, required=True)
    p_ver.add_argument("--spki-base64", required=True)

    args = parser.parse_args(argv)
    if args.cmd == "check-key":
        ok = validate_spki_curve_point(args.spki_base64)
        print("VALID_ON_CURVE" if ok else "INVALID_OFF_CURVE")
        return 0 if ok else 1
    if args.cmd == "keygen":
        priv = Ed25519PrivateKey.generate()
        args.out_private_pem.write_bytes(
            priv.private_bytes(
                encoding=serialization.Encoding.PEM,
                format=serialization.PrivateFormat.PKCS8,
                encryption_algorithm=serialization.NoEncryption(),
            )
        )
        spki = priv.public_key().public_bytes(
            encoding=serialization.Encoding.DER,
            format=serialization.PublicFormat.SubjectPublicKeyInfo,
        )
        print("SPKI_BASE64=" + base64.b64encode(spki).decode("ascii"))
        return 0
    if args.cmd == "sign":
        sig = sign_manifest(args.manifest, args.private_pem, args.out)
        print("SIGNED_BASE64=" + sig)
        return 0
    if args.cmd == "verify":
        try:
            ok = verify_manifest(args.manifest, args.spki_base64)
        except Exception:
            ok = False
        print("VERIFIED" if ok else "FAILED")
        return 0 if ok else 1
    return 1


if __name__ == "__main__":
    sys.exit(main())
