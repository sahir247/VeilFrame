"""Verify production-engine JVM fixture artifacts with independent implementations."""
import argparse
import json
from pathlib import Path
from verify_pr47_artifacts import require, verify_pdf, verify_pdf_appearance, verify_bundle, read_pdf


def verify(directory):
    source, result = directory / "source.pdf", directory / "sanitized.pdf"
    original = read_pdf(source)
    require(original.metadata.author == "VF_SYNTHETIC_METADATA_47", "metadata fixture absent")
    require(len(original.pages[0]["/Annots"]) == 1, "annotation fixture absent")
    root = original.trailer["/Root"]
    require("/EmbeddedFiles" in root["/Names"], "attachment fixture absent")
    require(root["/Names"]["/Custom"]["/Names"][1].get_object()["/S"] == "/JavaScript",
            "script fixture absent")
    pdf = verify_pdf(result, source, metadata=True, scripts=True, attachments=True, flattened=True)
    appearance = verify_pdf_appearance(result, source)
    saved = read_pdf(result)
    require("Public annotation" in saved.pages[0].extract_text(), "flattened public text missing")
    pairs = saved.trailer["/Root"]["/Names"]["/Custom"]["/Names"]
    require(len(pairs) == 2 and pairs[0] == "z-public" and pairs[1] == "retained",
            "unrelated name-tree data changed")
    payload = result.read_bytes()
    for marker in ("VF_SYNTHETIC_METADATA_47", "VF_SYNTHETIC_XMP_47",
                   "VF_SYNTHETIC_SCRIPT_47", "VF_SYNTHETIC_ATTACHMENT_47"):
        require(marker.encode("ascii") not in payload and marker.encode("utf-16-be") not in payload,
                "raw synthetic marker remains")
    bundles = {}
    for encoding in ("o200k_base", "cl100k_base"):
        path = directory / f"bundle-{encoding}.json"
        tokens = int((directory / f"bundle-{encoding}.tokens").read_text())
        bundles[encoding] = verify_bundle(path, encoding, 4096, tokens, json_format=True)
        content = json.loads(path.read_text(encoding="utf-8"))["files"]["sample.md"]
        require("お誕生日おめでとう বাংলা 😀" in content, "public Unicode content changed")
        require("VF_SYNTHETIC_TOKEN_47" not in content and "[REDACTED_SECRET]" in content,
                "synthetic credential not masked")
    return {"pdf": pdf, "pdf_appearance": appearance, "bundles": bundles, "scope": "synthetic JVM production-engine outputs only"}


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("directory", type=Path)
    args = parser.parse_args()
    print(json.dumps(verify(args.directory), indent=2, sort_keys=True))
