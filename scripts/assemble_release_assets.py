#!/usr/bin/env python3
"""Fail-closed VeilFrame release assembly: production artifacts only."""
from __future__ import annotations

import argparse
import hashlib
import json
import re
import shutil
import zipfile
from pathlib import Path

EXPECTED_APK_NAME = "VeilFrame-android-arm64-v8a.apk"


class ReleaseAssetError(ValueError):
    pass


def require(ok: bool, message: str) -> None:
    if not ok:
        raise ReleaseAssetError(message)


def checksum(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as source:
        for chunk in iter(lambda: source.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


def read_repo_versions(repo: Path) -> tuple[str, int]:
    """Read authoritative versionName from pyproject.toml and versionCode/Name from Gradle."""
    project_text = (repo / "pyproject.toml").read_text(encoding="utf-8")
    project_section = re.search(r"(?ms)^\[project\]\s*$(.*?)(?=^\[|\Z)", project_text)
    require(project_section is not None, "Missing [project] in pyproject.toml")
    version_match = re.search(r'(?m)^\s*version\s*=\s*"([^"]+)"\s*$', project_section.group(1))
    require(version_match is not None, "Missing [project].version in pyproject.toml")
    version = version_match.group(1)
    gradle = (repo / "android/app/build.gradle.kts").read_text(encoding="utf-8")
    code = re.search(r"(?m)^\s*versionCode\s*=\s*(\d+)\s*$", gradle)
    name = re.search(r'(?m)^\s*versionName\s*=\s*"([^"]+)"\s*$', gradle)
    require(code is not None and name is not None, "Android Gradle version missing")
    require(
        version == name.group(1),
        f"Version mismatch between pyproject.toml ({version}) and build.gradle.kts ({name.group(1)})",
    )
    return version, int(code.group(1))


def _strip_inline_markdown(text: str) -> str:
    text = re.sub(r"\[([^\]]+)\]\([^)]+\)", r"\1", text)
    text = re.sub(r"`([^`]+)`", r"\1", text)
    text = re.sub(r"\*\*([^*]+)\*\*", r"\1", text)
    text = re.sub(r"(?<!\w)\*([^*\n]+)\*(?!\w)", r"\1", text)
    return text.strip()


def extract_notes_bullets(notes_path: Path | None, version: str) -> list[str]:
    if notes_path is None or not notes_path.is_file():
        return [f"VeilFrame {version} release"]
    lines = notes_path.read_text(encoding="utf-8").splitlines()
    heading_re = re.compile(
        rf"^\s*#{{1,4}}\s+(?:VeilFrame\s+)?(?:v\.?\s*)?\[?{re.escape(version)}\]?(?:\b|\s|-|\)|$)",
        re.IGNORECASE,
    )
    any_version_heading_re = re.compile(r"^\s*#{1,3}\s+(?:VeilFrame\s+)?v?\.?\s*\[?\d+\.\d+\.\d+")
    start_idx = next((i for i, line in enumerate(lines) if heading_re.match(line)), None)
    if start_idx is not None:
        scoped: list[str] = []
        for line in lines[start_idx + 1:]:
            if re.match(r"^\s*#{1,2}\s+", line) and (
                any_version_heading_re.match(line) or heading_re.match(line)
            ):
                break
            scoped.append(line)
        lines = scoped
    elif any(any_version_heading_re.match(line) for line in lines):
        return [f"VeilFrame {version} release"]

    bullets: list[str] = []
    for raw_line in lines:
        line = raw_line.strip()
        if line.startswith(("- ", "* ")):
            text = _strip_inline_markdown(line[2:].strip())
            if text:
                bullets.append(text)
        if len(bullets) >= 20:
            break
    return bullets or [f"VeilFrame {version} release"]


def extract_embedded_spki_from_repo(repo: Path) -> str | None:
    updater_kt = repo / "android/app/src/main/java/com/veilframe/app/updates/AppUpdateManager.kt"
    if not updater_kt.is_file():
        return None
    match = re.search(
        r'const\s+val\s+EMBEDDED_MANIFEST_ED25519_PUBLIC_KEY\s*=\s*"([^"]+)"',
        updater_kt.read_text(encoding="utf-8"),
    )
    return match.group(1).strip() if match else None


def assemble(
    repo: Path,
    downloaded: Path,
    output: Path,
    include_desktop: bool = True,
    candidate_mode: bool = False,
    notes_path: Path | None = None,
    private_pem: Path | None = None,
    expected_spki_base64: str | None = None,
    require_signature: bool = False,
    extra_assets: list[Path] | None = None,
    mandatory: bool = False,
) -> list[str]:
    version, version_code = read_repo_versions(repo)

    if candidate_mode:
        # R01: Generate the candidate manifest separately from the live checked-in signed feed.
        updater: dict = {
            "versionCode": version_code,
            "versionName": version,
            "tag": f"v{version}",
            "apk": EXPECTED_APK_NAME,
            "sha256": "",
            "mandatory": bool(mandatory),
            "changelog": extract_notes_bullets(notes_path or (repo / "RELEASE_NOTES.md"), version),
        }
    else:
        updater = json.loads((repo / "android/update.json").read_text(encoding="utf-8"))
        require(
            version == updater.get("versionName")
            and updater.get("tag") == "v" + version
            and updater.get("versionCode") == version_code,
            "Version mismatch in pyproject.toml, build.gradle.kts or update.json",
        )
        require(
            updater.get("apk") == EXPECTED_APK_NAME,
            "Unexpected updater APK filename",
        )

    expected = {
        "VeilFrame-android-packages": {EXPECTED_APK_NAME},
    }
    if include_desktop:
        expected.update({
            "VeilFrame-windows-x86_64": {"VeilFrame-windows-x86_64.exe"},
            "VeilFrame-linux-x86_64": {
                "VeilFrame-linux-x86_64.deb", "VeilFrame-linux-x86_64.tar.gz",
            },
            "VeilFrame-macos-arm64-tar": {"VeilFrame-macos-arm64.tar.gz"},
            "VeilFrame-macos-arm64-dmg": {"VeilFrame-macos-arm64.dmg"},
            "VeilFrame-python-dist": {
                f"veilframe-{version}-py3-none-any.whl", f"veilframe-{version}.tar.gz",
            },
        })
    require(downloaded.is_dir(), "Release artifact directory missing")
    require(
        {p.name for p in downloaded.iterdir()} == set(expected),
        "Missing release group or unexpected debug/non-release artifact",
    )
    require(
        not output.exists() or not any(output.iterdir()),
        "Destination must be empty before assembling release",
    )
    for group, names in expected.items():
        directory = downloaded / group
        require(
            directory.is_dir() and not directory.is_symlink(),
            f"Missing release artifact group {group}",
        )
        found = {
            p.relative_to(directory).as_posix()
            for p in directory.rglob("*")
            if p.is_file() or p.is_symlink()
        }
        require(found == names, f"{group} contains unexpected/missing files: {found ^ names}")
        for filename in names:
            path = directory / filename
            require(
                path.is_file() and not path.is_symlink() and path.stat().st_size > 0,
                f"Missing/empty/unsafe release asset: {path}",
            )

    if require_signature:
        require(
            private_pem is not None and private_pem.is_file(),
            "Production Ed25519 signing key is required for release publication",
        )

    output.mkdir(parents=True, exist_ok=True)
    files: list[str] = []
    for group, names in expected.items():
        for filename in sorted(names):
            shutil.copyfile(downloaded / group / filename, output / filename)
            files.append(filename)

    for extra in extra_assets or []:
        require(
            extra.is_file() and not extra.is_symlink() and extra.stat().st_size > 0,
            f"Missing/empty/unsafe extra release asset: {extra}",
        )
        require(extra.name not in files and extra.name not in {"update.json", "SHA256SUMS.txt"},
                f"Duplicate or reserved extra asset name: {extra.name}")
        shutil.copyfile(extra, output / extra.name)
        files.append(extra.name)

    apk = output / EXPECTED_APK_NAME
    require(zipfile.is_zipfile(apk), "Release APK is not a valid ZIP")
    with zipfile.ZipFile(apk) as archive:
        require(
            {"AndroidManifest.xml", "classes.dex"} <= set(archive.namelist()),
            "Release APK missing manifest/classes.dex",
        )

    new_sha = checksum(apk)
    old_sha = updater.get("sha256")
    updater["sha256"] = new_sha
    # R02: Never carry over a stale signature after changing the manifest payload.
    if candidate_mode or old_sha != new_sha or private_pem is not None:
        updater.pop("signature", None)

    manifest_path = output / "update.json"
    manifest_path.write_text(json.dumps(updater, indent=2) + "\n", encoding="utf-8")

    if private_pem is not None:
        from scripts.sign_update_manifest import sign_manifest, verify_manifest

        sign_manifest(manifest_path, private_pem, manifest_path)
        spki = expected_spki_base64 or extract_embedded_spki_from_repo(repo)
        if require_signature or spki:
            require(bool(spki), "Expected Ed25519 SPKI public key is missing for manifest verification")
            try:
                ok = verify_manifest(manifest_path, spki)
            except Exception as exc:
                raise ReleaseAssetError(f"Signed candidate manifest failed verification: {exc}") from exc
            require(ok, "Signed candidate manifest did not verify against expected public key")
    elif require_signature:
        raise ReleaseAssetError("Signature required but no private key provided")

    files.append("update.json")
    # R02: Generate SHA256SUMS.txt LAST after signing and staging every final asset.
    (output / "SHA256SUMS.txt").write_text(
        "".join(f"{checksum(output / name)}  {name}\n" for name in sorted(files)),
        encoding="utf-8",
    )
    return sorted(files) + ["SHA256SUMS.txt"]


if __name__ == "__main__":
    import sys

    if __package__ in (None, ""):
        repo_parent = str(Path(__file__).resolve().parent.parent)
        if repo_parent not in sys.path:
            sys.path.insert(0, repo_parent)

    parser = argparse.ArgumentParser()
    parser.add_argument("--repo-root", type=Path, required=True)
    parser.add_argument("--download-root", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument(
        "--android-only",
        action="store_true",
        help="Validate and assemble Android release assets only.",
    )
    parser.add_argument(
        "--candidate-mode",
        action="store_true",
        help="Generate candidate update.json from pyproject.toml/Gradle/APK without modifying live android/update.json.",
    )
    parser.add_argument("--notes-file", type=Path)
    parser.add_argument("--private-pem", type=Path)
    parser.add_argument("--expected-spki-base64")
    parser.add_argument("--require-signature", action="store_true")
    parser.add_argument("--extra-asset", type=Path, action="append", default=[])
    args = parser.parse_args()
    try:
        files = assemble(
            args.repo_root,
            args.download_root,
            args.output,
            include_desktop=not args.android_only,
            candidate_mode=args.candidate_mode,
            notes_path=args.notes_file,
            private_pem=args.private_pem,
            expected_spki_base64=args.expected_spki_base64,
            require_signature=args.require_signature,
            extra_assets=args.extra_asset,
        )
        print("Verified production-only release assets:\n" + "\n".join(files))
    except (ReleaseAssetError, OSError, ValueError, KeyError) as error:
        parser.exit(1, f"::error::Release asset validation failed: {error}\n")
