#!/usr/bin/env python3
"""Inventory and classify every androidTest Kotlin source file (C03).

Fails if any test file is unclassified or if a connected XML result directory is empty.
"""
from __future__ import annotations

import argparse
import sys
import xml.parsers.expat
from pathlib import Path

ANDROID_TEST_ROOT = Path("android/app/src/androidTest/java")

# Explicit tier classification for all androidTest source files.
CLASSIFICATION: dict[str, str] = {
    "com/veilframe/app/cv/CvAuditRegressionTest.kt": "emulator",
    "com/veilframe/app/cv/CvNativeSubsystemTest.kt": "emulator",
    "com/veilframe/app/cv/PrnuOnDeviceSanitizationTest.kt": "emulator",
    "com/veilframe/app/cv/core/LiteRtModelStorageTest.kt": "emulator",
    "com/veilframe/app/cv/document/DocumentDeepDeblurDeviceTest.kt": "emulator",
    "com/veilframe/app/cv/document/DocumentFiltersDeviceTest.kt": "emulator",
    "com/veilframe/app/cv/motion/MotionFlowReuseDeviceTest.kt": "emulator",
    "com/veilframe/app/cv/motion/MotionLabRawFramePipeDeviceTest.kt": "emulator",
    "com/veilframe/app/cv/motion/MotionLabRealVideoEndToEndDeviceTest.kt": "physical_device",
    "com/veilframe/app/cv/motion/VideoPiiFfmpegRenderTest.kt": "emulator",
    "com/veilframe/app/cv/qr/QrGalleryRegionDeviceTest.kt": "emulator",
    "com/veilframe/app/cv/qr/WeChatQrRoundTripTest.kt": "emulator",
    "com/veilframe/app/cv/qr/WeChatQrStressParityTest.kt": "emulator",
    "com/veilframe/app/cv/segmentation/ImageRegionExportAcceptanceTest.kt": "emulator",
    "com/veilframe/app/cv/segmentation/NcnnMattingContractTest.kt": "emulator",
    "com/veilframe/app/cv/segmentation/rembg/OriginalResolutionCutoutDeviceTest.kt": "physical_device",
    "com/veilframe/app/document/DocumentSessionDevicePersistenceTest.kt": "emulator",
    "com/veilframe/app/markdown/MarkdownRecreationDeviceTest.kt": "emulator",
    "com/veilframe/app/media/ImageStudioExifAndStripDeviceTest.kt": "physical_device",
    "com/veilframe/app/media/compression/StreamingJpegDeviceTest.kt": "emulator",
    "com/veilframe/app/media/dialogs/CoalescingImagePreviewRendererDeviceTest.kt": "emulator",
    "com/veilframe/app/media/rife/RifeModelOnDeviceBenchmarkTest.kt": "benchmark_opt_in",
    "com/veilframe/app/media/whatsapp/WhatsappStatusPassthroughDeviceTest.kt": "physical_device",
    "com/veilframe/app/navigation/LibraryComposeDeviceTest.kt": "emulator",
    "com/veilframe/app/navigation/PredictiveBackDeviceTest.kt": "emulator",
    "com/veilframe/app/navigation/QrStudioPagerDeviceTest.kt": "emulator",
    "com/veilframe/app/ncnn/NcnnMigrationOnDeviceTest.kt": "physical_device",
    "com/veilframe/app/ocr/MlKitBenchmarkDeviceTest.kt": "benchmark_opt_in",
    "com/veilframe/app/ocr/OcrCjkRtlDeviceTest.kt": "emulator",
    "com/veilframe/app/ocr/OcrModularPacksDeviceTest.kt": "emulator",
    "com/veilframe/app/ocr/OcrNativeOcriaDeviceTest.kt": "emulator",
    "com/veilframe/app/pdf/PdfQuickHubFixesDeviceTest.kt": "emulator",
    "com/veilframe/app/pdf/operations/HtmlFileSetupDeviceTest.kt": "emulator",
    "com/veilframe/app/pdf/operations/HtmlRenderingDeviceTest.kt": "emulator",
    "com/veilframe/app/pdf/operations/OcriaRealDocumentDeviceTest.kt": "emulator",
    "com/veilframe/app/pdf/operations/OfficeRenderingDeviceTest.kt": "emulator",
    "com/veilframe/app/pdf/operations/PdfComposeWorkspaceDeviceTest.kt": "emulator",
    "com/veilframe/app/pdf/operations/PdfPageRasterDeviceTest.kt": "emulator",
    "com/veilframe/app/pdf/operations/RealDocumentConversionDeviceTest.kt": "emulator",
    "com/veilframe/app/qr/CanvasVsSvgPixelDifferentialTest.kt": "physical_device",
    "com/veilframe/app/qr/DeterministicSvgRasterizer.kt": "helper",
    "com/veilframe/app/qr/benchmark/MlKitArtisticQrBenchmarkTest.kt": "benchmark_opt_in",
    "com/veilframe/app/service/VeilFrameProcessingServiceTest.kt": "emulator",
    "com/veilframe/app/ui/QuickFileIntakeOnDeviceTest.kt": "emulator",
    "com/veilframe/app/upscale/NcnnCancellationOwnershipTest.kt": "physical_device",
    "com/veilframe/app/upscale/NcnnDeviceValidationTest.kt": "physical_device",
    "com/veilframe/app/upscale/NcnnEmulatorDiagnosticsTest.kt": "physical_device",
    "com/veilframe/app/upscale/NcnnExtendedEmulatorMatrixTest.kt": "physical_device",
    "com/veilframe/app/upscale/NcnnRealPhotoBenchmarkTest.kt": "benchmark_opt_in",
    "com/veilframe/app/upscale/UriRegionSourceDeviceTest.kt": "physical_device",
    "com/veilframe/app/validation/RealMediaEndToEndDeviceTest.kt": "physical_device",
}


def verify_inventory(root: Path) -> dict[str, list[str]]:
    discovered = sorted(
        p.relative_to(root).as_posix() for p in root.rglob("*.kt")
    )
    unclassified = [p for p in discovered if p not in CLASSIFICATION]
    stale = [p for p in sorted(CLASSIFICATION) if p not in discovered]
    if unclassified or stale:
        raise SystemExit(
            f"androidTest inventory mismatch! unclassified={unclassified}, stale={stale}"
        )
    tiers: dict[str, list[str]] = {}
    for path in discovered:
        tier = CLASSIFICATION[path]
        tiers.setdefault(tier, []).append(path)
    return tiers


def _parse_junit_xml(xml_path: Path) -> tuple[int, int, int, int, set[str]]:
    raw = xml_path.read_bytes()
    executed = 0
    skipped = 0
    failures = 0
    errors = 0
    observed_classes: set[str] = set()
    in_testcase = False
    current_class = ""
    current_skipped = False
    current_failed = False
    current_error = False

    def _start_element(name: str, attrs: dict[str, str]) -> None:
        nonlocal in_testcase, current_class, current_skipped, current_failed, current_error
        if name == "testcase":
            in_testcase = True
            current_class = attrs.get("classname", "")
            current_skipped = False
            current_failed = False
            current_error = False
        elif in_testcase and name == "skipped":
            current_skipped = True
        elif in_testcase and name == "failure":
            current_failed = True
        elif in_testcase and name == "error":
            current_error = True

    def _end_element(name: str) -> None:
        nonlocal in_testcase, executed, skipped, failures, errors
        if name == "testcase" and in_testcase:
            in_testcase = False
            # Class presence and test execution are separate signals. A JUnit
            # testcase remains evidence that the runner discovered the class even
            # when an Assume/fixture precondition caused that testcase to skip.
            if current_class:
                observed_classes.add(current_class)
            if current_skipped:
                skipped += 1
            else:
                executed += 1
            if current_failed:
                failures += 1
            if current_error:
                errors += 1

    def _reject_dtd(*_args: object) -> None:
        raise SystemExit(f"Unsafe XML DTD/entity declaration rejected in {xml_path}")

    parser = xml.parsers.expat.ParserCreate()
    parser.StartElementHandler = _start_element
    parser.EndElementHandler = _end_element
    parser.StartDoctypeDeclHandler = _reject_dtd
    parser.EntityDeclHandler = _reject_dtd
    parser.ExternalEntityRefHandler = _reject_dtd
    parser.SetParamEntityParsing(xml.parsers.expat.XML_PARAM_ENTITY_PARSING_NEVER)
    parser.Parse(raw, True)
    return executed, skipped, failures, errors, observed_classes


def _expected_classes_for_tier(root: Path, tier: str) -> set[str]:
    expected: set[str] = set()
    for rel, rel_tier in CLASSIFICATION.items():
        if rel_tier == tier and (root / rel).is_file():
            expected.add(rel.removesuffix(".kt").replace("/", "."))
    return expected


def verify_xml_dir(xml_dir: Path, expected_tier: str | None = None, root: Path | None = None) -> int:
    xml_files = sorted(xml_dir.rglob("*.xml"))
    total_executed = 0
    total_skipped = 0
    total_failures = 0
    total_errors = 0
    observed_classes: set[str] = set()
    for xml_path in xml_files:
        ex, sk, fa, er, classes = _parse_junit_xml(xml_path)
        total_executed += ex
        total_skipped += sk
        total_failures += fa
        total_errors += er
        observed_classes |= classes
    if total_failures > 0 or total_errors > 0:
        raise SystemExit(
            f"Connected instrumentation reported failures={total_failures}, errors={total_errors} in {xml_dir}"
        )
    if total_executed <= 0:
        raise SystemExit(
            f"Connected instrumentation produced 0 executed tests (skipped={total_skipped}) in {xml_dir}"
        )
    if expected_tier and root is not None:
        expected_classes = _expected_classes_for_tier(root, expected_tier)
        missing = sorted(expected_classes - observed_classes)
        if missing:
            raise SystemExit(
                f"Connected instrumentation missed expected {expected_tier} test classes: {missing}"
            )
    print(
        f"Verified {total_executed} executed ({total_skipped} skipped, {total_failures} failed, "
        f"{total_errors} errors) connected instrumentation tests across {len(xml_files)} XML files "
        f"({len(observed_classes)} classes)."
    )
    return total_executed


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", type=Path, default=ANDROID_TEST_ROOT)
    parser.add_argument("--verify-xml-dir", type=Path)
    parser.add_argument("--expected-tier")
    args = parser.parse_args()
    tiers = verify_inventory(args.root)
    for tier in sorted(tiers):
        print(f"{tier}: {len(tiers[tier])}")
    if args.verify_xml_dir is not None:
        verify_xml_dir(args.verify_xml_dir, expected_tier=args.expected_tier, root=args.root)
    return 0


if __name__ == "__main__":
    sys.exit(main())
