#!/usr/bin/env python3
"""Run synthetic PR47 acceptance tests on an explicitly selected physical ARM64 device.

Install the exact debug app/test APKs yourself first. This runner never installs,
clears application data, collects whole-device logcat or reads user documents.
Use a dedicated test device: instrumentation may restart the target application
and synthetic MediaStore tests create/remove test rows. This is a scoped test
report, not a device-wide or whole-finding certification.
"""
from __future__ import annotations

import argparse
import hashlib
import json
import re
import subprocess
import sys
import tempfile
import zipfile
from datetime import datetime, timezone
from pathlib import Path

PREFIX = "com.veilframe.app."
# Explicit synthetic methods, avoiding tests that load user-supplied media.
CASES = {
    "B01/B02/B03": {
        "cv.motion.MotionLabRawFramePipeDeviceTest": [
            "ffmpegReadsExactBitmapAndNonContiguousMatBytesWithBackpressure",
            "incompleteProducerClosesPipeAndRetiresNativeSession",
            "explicitCancellationDeliversEofAndRetiresOwnedSession",
            "simultaneousDecoderAndEncoderPreserveFramesAndRetireBothSessions",
            "decoderRejectsExtraFramesRatherThanDiscardingThem",
            "streamedH264RoundTripRetainsFrameCountAndEvenGeometry",
            "variableCadenceH264DecodeMatchesSourcePtsAndResamplesToSixtyFps",
            "invalidEncoderDoesNotLeaveProducerBlocked",
            "explicitMultiplierPreservesVariablePacketCadenceThroughAudioRemux",
        ],
    },
    "A18/A21": {
        "cv.motion.MotionLabRawFramePipeDeviceTest": [
            "galleryPublicationVerifiesBytesAndRollsBackPendingOrJustPublishedRows",
            "imageGalleryPublicationVerifiesBytesAndRollsBackPendingOrJustPublishedRows",
        ],
    },
    "B04": {
        "cv.segmentation.ImageRegionExportAcceptanceTest": [
            "nativeSizeRegionGeometryAndRotatedLosslessExportCoverSyntheticEdgesAndOverlap",
        ],
    },
    "A19": {
        "cv.motion.VideoPiiFfmpegRenderTest": [
            "sequentialDecoderPreservesEveryVariableRateFrameWithoutSpool",
            "continuousDecoderExceedsOldFrameCeilingAndCanCancelThenRetry",
            "allRedactionStylesRenderAndModifyTheTargetRegion",
        ],
    },
    "A06/A28": {
        "pdf.operations.OfficeRenderingDeviceTest": [
            "generatedPdfMarkupRemainsVisibleAfterSerializedFlatten",
            "flattenedHighlightPreservesMultiplyAndDoesNotAccumulateOverlappingQuadsInPdfium",
            "powerPointTableRendersMergedCellAndDistinctFills",
            "nativeVerticalCjkMixedOrientationPaintsAndRejectsOverflow",
            "curvedCompoundConnectorUsesTangentArrowheadsAndTransparentGaps",
            "dataBarsIconsAndBoundedFormulaRenderOnDevice",
            "shapedBengaliHindiArabicLinesRetainLogicalUnicode",
        ],
    },
    "A25/A29": {
        "upscale.NcnnCancellationOwnershipTest": [
            "concurrentHandleCancellationIsIsolatedAndTerminal",
            "cancellationBeforeNativeWorkCannotBeResetByLaterCall",
        ],
    },
    "B06": {
        "media.dialogs.CoalescingImagePreviewRendererDeviceTest": [
            "redactionAndRapidSliderUpdatesCannotMutateSourceOrBleedIntoNextRender",
        ],
    },
}


def digest_stream(stream):
    sha = hashlib.sha256()
    for chunk in iter(lambda: stream.read(1024 * 1024), b""):
        sha.update(chunk)
    return sha.hexdigest()


def digest_file(path):
    with path.open("rb") as stream:
        return digest_stream(stream)


def checked(argv, timeout=60):
    result = subprocess.run(argv, capture_output=True, text=True, encoding="utf-8",
                            errors="replace", timeout=timeout, check=False)
    if result.returncode:
        raise RuntimeError("Command failed: " + str(argv[0]) + " (" + str(result.returncode) + ")")
    return result.stdout


def device_identity(abi, qemu, boot_qemu, sdk):
    if abi != "arm64-v8a" or qemu not in ("", "0") or boot_qemu not in ("", "0"):
        raise ValueError("Physical ARM64 device required; emulator/x86 results are not accepted")
    if not sdk.isdecimal() or not 1 <= int(sdk) <= 999:
        raise ValueError("Missing device SDK")
    return int(sdk)


def parse_result(output, class_name, method, returncode):
    """Require an exact single started/completed test and normal runner exit.
    adb transport success alone, JUnit summary alone, skipped/assumed tests,
    duplicate events and unknown status codes never count as passes.
    """
    fields = {}
    events = []
    codes = []
    invalid = False
    for line in output.splitlines():
        if line.startswith("INSTRUMENTATION_STATUS: "):
            if codes:
                invalid = True
            pair = line[len("INSTRUMENTATION_STATUS: "):].split("=", 1)
            if len(pair) == 2 and pair[0] in ("class", "test", "numtests"):
                if pair[0] in fields:
                    invalid = True
                fields[pair[0]] = pair[1].strip()
        elif line.startswith("INSTRUMENTATION_STATUS_CODE: "):
            if codes:
                invalid = True
            try:
                code = int(line.split(": ", 1)[1])
            except ValueError:
                invalid = True
                continue
            events.append((code, fields.get("class"), fields.get("test"), fields.get("numtests")))
            fields = {}
        elif line.startswith("INSTRUMENTATION_CODE: "):
            if fields or len(events) != 2 or codes:
                invalid = True
            codes.append(line.split(": ", 1)[1].strip())
    expected = [(1, class_name, method, "1"), (0, class_name, method, "1")]
    # Runner implementations may omit numtests on the terminal event.
    if len(events) == 2 and events[1][3] is None:
        events[1] = (*events[1][:3], "1")
    passed = (not invalid and not fields and returncode == 0 and codes == ["-1"] and events == expected
              and "INSTRUMENTATION_FAILED" not in output
              and "INSTRUMENTATION_ABORTED" not in output
              and not re.search(r"(?m)^INSTRUMENTATION_RESULT: (shortMsg|longMsg)=", output))
    return {"passed": passed, "events": events, "runner_codes": codes, "returncode": returncode}


def installed_hash(adb, package):
    lines = checked(adb + ["shell", "pm", "path", package]).splitlines()
    if len(lines) != 1 or not lines[0].startswith("package:"):
        raise ValueError("Expected one installed APK for " + package + "; split/missing package refused")
    path = lines[0][len("package:"):].strip()
    # Android-generated paths may contain URL-safe base64, hyphens and equals.
    if not re.fullmatch(r"/[A-Za-z0-9_./+=~-]+\.apk", path):
        raise ValueError("Unexpected installed APK path")
    # A pipe read before wait(timeout) can hang forever on a stalled adb.
    # Spool to a temporary file so subprocess.run owns the entire deadline
    # without retaining an APK-sized byte array in memory.
    with tempfile.TemporaryFile() as stream:
        result = subprocess.run(adb + ["exec-out", "cat", path], stdout=stream,
                                stderr=subprocess.DEVNULL, timeout=60, check=False)
        if result.returncode:
            raise RuntimeError("Cannot read installed APK")
        stream.seek(0)
        return digest_stream(stream)


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--serial", required=True)
    p.add_argument("--app-apk", type=Path, required=True)
    p.add_argument("--test-apk", type=Path, required=True)
    p.add_argument("--source-sha", required=True)
    p.add_argument("--package", default="com.veilframe.app.debug")
    p.add_argument("--test-package", default="com.veilframe.app.debug.test")
    p.add_argument("--out", type=Path, required=True)
    p.add_argument("--timeout", type=int, default=600)
    args = p.parse_args()
    if not re.fullmatch(r"[0-9a-f]{40}", args.source_sha):
        p.error("source-sha must be an exact full git SHA")
    if not 30 <= args.timeout <= 3600:
        p.error("timeout must be 30..3600 seconds per method")
    for package in (args.package, args.test_package):
        if not re.fullmatch(r"[A-Za-z][A-Za-z0-9_.]*", package):
            p.error("invalid package name")
    if args.package == args.test_package:
        p.error("app/test package identities must differ")
    if checked(["git", "rev-parse", "HEAD"]).strip() != args.source_sha:
        p.error("source SHA does not match current checkout")
    if checked(["git", "status", "--porcelain", "--untracked-files=no"]).strip():
        p.error("tracked checkout is dirty")
    adb = ["adb", "-s", args.serial]
    if checked(adb + ["get-state"]).strip() != "device":
        p.error("device is not available")
    def prop(key):
        return checked(adb + ["shell", "getprop", key]).strip()
    sdk = device_identity(prop("ro.product.cpu.abi"), prop("ro.kernel.qemu"),
                          prop("ro.boot.qemu"), prop("ro.build.version.sdk"))
    with zipfile.ZipFile(args.app_apk) as apk:
        native = {n.split("/")[1] for n in apk.namelist() if n.startswith("lib/") and n.endswith(".so")}
        if native != {"arm64-v8a"}:
            p.error("expected an ARM64-only app APK")
    app_sha, test_sha = digest_file(args.app_apk), digest_file(args.test_apk)
    if installed_hash(adb, args.package) != app_sha or installed_hash(adb, args.test_package) != test_sha:
        p.error("installed APK bytes do not match supplied artifacts")
    runner = args.test_package + "/androidx.test.runner.AndroidJUnitRunner"
    if ("instrumentation:" + runner + " (target=" + args.package + ")") not in checked(
        adb + ["shell", "pm", "list", "instrumentation"]).splitlines():
        p.error("expected instrumentation runner and target not installed")
    args.out.mkdir(parents=True, exist_ok=False)
    report = {
        "schema": 1, "started_utc": datetime.now(timezone.utc).isoformat(),
        "source_sha": args.source_sha, "app_sha256": app_sha, "test_sha256": test_sha,
        "device": {"abi": "arm64-v8a", "sdk": sdk, "model": prop("ro.product.model")},
        "source_binding": "checkout SHA and installed APK byte equality; build provenance not independently proven",
        "scope": "synthetic selected instrumentation only; no whole-finding, UI, performance or reference parity certification",
        "results": [], "complete": False,
    }
    def save():
        temp = args.out / "report.tmp"
        temp.write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
        temp.replace(args.out / "report.json")
    save()
    index = 0
    for findings, classes in CASES.items():
        for suffix, methods in classes.items():
            for method in methods:
                index += 1
                class_name = PREFIX + suffix
                try:
                    result = subprocess.run(adb + ["shell", "am", "instrument", "-w", "-r",
                                                   "-e", "class", class_name + "#" + method, runner],
                                            capture_output=True, text=True, encoding="utf-8",
                                            errors="replace", timeout=args.timeout, check=False)
                    log = result.stdout + "\n" + result.stderr
                    verdict = parse_result(log, class_name, method, result.returncode)
                except subprocess.TimeoutExpired:
                    log = "Instrumentation timed out; subsequent device state not trusted.\n"
                    verdict = {"passed": False, "timeout": True}
                file = args.out / f"{index:03d}.txt"
                file.write_text(log, encoding="utf-8")
                report["results"].append({"findings": findings, "class": class_name,
                                          "method": method, "log_sha256": digest_file(file), **verdict})
                save()
                print(f"{index}: {'PASS' if verdict['passed'] else 'FAIL'} {method}", flush=True)
                if not verdict["passed"]:
                    # Stop on first nonpassing result; don't treat possible
                    # native/process contamination as an independent test.
                    return 1
    # Recheck installed identity after the run.
    if installed_hash(adb, args.package) != app_sha or installed_hash(adb, args.test_package) != test_sha:
        return 1
    report["complete"] = True
    report["finished_utc"] = datetime.now(timezone.utc).isoformat()
    save()
    return 0


if __name__ == "__main__":
    try:
        sys.exit(main())
    except (OSError, ValueError, RuntimeError, subprocess.TimeoutExpired) as exc:
        print("Acceptance refused: " + str(exc), file=sys.stderr)
        sys.exit(2)
