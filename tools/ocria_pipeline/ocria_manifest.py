"""Pinned upstream revisions, hashes, and byte sizes for OCRia-nano-1.5 and LiteParse.

Do NOT commit model binaries or Licensed Code (.onnx, .bin, .charset.json, .meta.json)
to Git; all runtime downloads live under gitignored `scratch/ocria_models/`.
"""

from dataclasses import dataclass
from typing import Final


OCRIA_NANO_WEIGHTS_COMMIT: Final[str] = "ed2c3847a05b3e3294244d3efa2b027dcdae8c02"
OCRIA_NANO_DOCS_COMMIT: Final[str] = "333fa66aa46147c2b87f00e68d2323e85c18a559"
LITEPARSE_COMMIT: Final[str] = "41e039488c56ebcb50fd33e192a41f2d1dac69eb"

HF_BASE_URL: Final[str] = (
    f"https://huggingface.co/llamaindex/OCRia-nano/resolve/{OCRIA_NANO_WEIGHTS_COMMIT}"
)
HF_DOCS_BASE_URL: Final[str] = (
    f"https://huggingface.co/llamaindex/OCRia-nano/resolve/{OCRIA_NANO_DOCS_COMMIT}"
)


@dataclass(frozen=True)
class PinnedAsset:
    name: str
    size: int
    sha256: str
    role: str
    required_for_primary_android: bool


# Exact SHA-256 and byte sizes from run-llama/liteparse crates/liteparse/src/ocr/ocria/package.rs
OCRIA_NANO_V15_ASSETS: Final[tuple[PinnedAsset, ...]] = (
    PinnedAsset(
        name="det.onnx",
        size=1841590,
        sha256="1b02389ed66947eedf208dbf8547491d8c03a929b4e17b9529a9b601a21f7f83",
        role="detector",
        required_for_primary_android=True,
    ),
    PinnedAsset(
        name="det.meta.json",
        size=17,
        sha256="ada6b3c5de0800eb43fa81dbec714d47cd2a712a22952ef23cf38c805b27350e",
        role="detector_meta",
        required_for_primary_android=True,
    ),
    PinnedAsset(
        name="router.onnx",
        size=159029,
        sha256="daccb2e3ce3891b7cb95037ada3861e05fd288d7678d2a1e662d9483e04dd361",
        role="router",
        required_for_primary_android=True,
    ),
    PinnedAsset(
        name="rec_latin.onnx",
        size=4923509,
        sha256="5e97fcd6a2ce80dc0dbf7f5765d1536344dd6f89bb83444861b6d9432940db10",
        role="recognizer_latin",
        required_for_primary_android=True,
    ),
    PinnedAsset(
        name="rec_latin.u8.onnx",
        size=4923509,
        sha256="30cae919d054ab25a4cd161d268b3c8b54001d5a360fccb5a7c7385be3874508",
        role="recognizer_latin_x86_u8",
        required_for_primary_android=False,  # x86-64 non-VNNI workaround only; exclude on ARM64
    ),
    PinnedAsset(
        name="rec_latin.charset.json",
        size=5106,
        sha256="28750343723775058ac5f5455bca5d23bd31a9f93d887ae70260e3ac029988d0",
        role="charset_latin",
        required_for_primary_android=True,
    ),
    PinnedAsset(
        name="rec_latin.meta.json",
        size=36,
        sha256="955ab1af09fed77c7da9449693e4a1aab79ca50c9fb258a4c431e9acec0e21dd",
        role="meta_latin",
        required_for_primary_android=True,
    ),
    PinnedAsset(
        name="rec_world.onnx",
        size=11045186,
        sha256="48ecf28f1643f8a606e9fb15a523ef5480bc69d552a6fff70062262286ad588a",
        role="recognizer_world",
        required_for_primary_android=True,
    ),
    PinnedAsset(
        name="rec_world.charset.json",
        size=11602,
        sha256="ebfd39142cec3f267eda2b81b42966ac9b0f73841a52285770f4db40a016d689",
        role="charset_world",
        required_for_primary_android=True,
    ),
    PinnedAsset(
        name="rec_world.meta.json",
        size=36,
        sha256="955ab1af09fed77c7da9449693e4a1aab79ca50c9fb258a4c431e9acec0e21dd",
        role="meta_world",
        required_for_primary_android=True,
    ),
    PinnedAsset(
        name="tablenet.onnx",
        size=25319221,
        sha256="29835cbe0fb30eef1594b255fa474d2bffc261c01439dd6a6c4b8bb38aedfeba",
        role="layoutnet",
        required_for_primary_android=True,
    ),
    PinnedAsset(
        name="tablenet_axial.bin",
        size=1731674,
        sha256="de72d28d308d8fac68c7d7277312abab36ba35a2c53fd71c79bdf6f149727921",
        role="axial_table_head",
        required_for_primary_android=True,
    ),
    # Optional script packs:
    PinnedAsset(
        name="rec_cjk.onnx",
        size=5549085,
        sha256="369272ef08815c473f99c54f7835ccb9efe3c30f44ae0ee140cd30cf04bfd266",
        role="recognizer_cjk",
        required_for_primary_android=False,
    ),
    PinnedAsset(
        name="rec_cjk.charset.json",
        size=43274,
        sha256="0e48eca81c1c0afa5a3e081fdf5fcbdc669e746e7e0a7f264e85ac76c496035b",
        role="charset_cjk",
        required_for_primary_android=False,
    ),
    PinnedAsset(
        name="rec_cjk.meta.json",
        size=36,
        sha256="955ab1af09fed77c7da9449693e4a1aab79ca50c9fb258a4c431e9acec0e21dd",
        role="meta_cjk",
        required_for_primary_android=False,
    ),
    PinnedAsset(
        name="rec_rtl.onnx",
        size=4725018,
        sha256="672586fdadcd5666887eafa9b58809644ec2e6d966884b3fcb16f2dfe6ed1637",
        role="recognizer_rtl",
        required_for_primary_android=False,
    ),
    PinnedAsset(
        name="rec_rtl.charset.json",
        size=1876,
        sha256="8ad9b8f6c1bdc17b42a2351948e84a73c487f5bed7f783bc5e8474efad126a80",
        role="charset_rtl",
        required_for_primary_android=False,
    ),
    PinnedAsset(
        name="rec_rtl.meta.json",
        size=35,
        sha256="1094046ecf470064c93cf757f569691e81f664fb62fbd1cbca0cc8421dd8c488",
        role="meta_rtl",
        required_for_primary_android=False,
    ),
)
