"""Deterministic stratified sampling across languages, doc types, quality, table complexity & doc length."""

from __future__ import annotations

import hashlib
import json
from collections import defaultdict
from pathlib import Path
from typing import Any


def _stable_rank(item_id: str, seed: str = "ocria_phase4_v2") -> str:
    return hashlib.sha256(f"{seed}::{item_id}".encode("utf-8")).hexdigest()


def _table_complexity_bucket(gt: dict[str, Any]) -> str:
    tables = gt.get("tables", [])
    if not tables:
        return "no_table"
    html_blob = " ".join(t.get("html", "") for t in tables)
    has_span = ("colspan=" in html_blob) or ("rowspan=" in html_blob)
    max_cells = max((t.get("n_rows", 0) * t.get("n_cols", 0) for t in tables), default=0)
    if has_span:
        return "spanned_table"
    if "borderless" in gt.get("scenario", ""):
        return "borderless_table"
    if "multiline" in gt.get("scenario", ""):
        return "multiline_table"
    if max_cells >= 20:
        return "large_table"
    return "simple_table"


def _doc_length_bucket(gt: dict[str, Any]) -> str:
    n_lines = len(gt.get("lines", []))
    if n_lines <= 6:
        return "short"
    if n_lines <= 16:
        return "medium"
    return "dense_long"


def stratified_sample_pages(
    split_dir: Path,
    target_count: int,
    seed: str = "ocria_phase4_v2",
    require_all_scenarios: bool = True,
    require_all_languages: bool = True,
) -> tuple[list[dict[str, Any]], dict[str, Any]]:
    """Deterministically sample `target_count` pages covering every language, scenario, degradation,
    table complexity, and document length stratum before round-robin proportional filling.
    """
    manifest = json.loads((split_dir / "manifest.json").read_text(encoding="utf-8"))
    pages = manifest["pages"]
    if not pages:
        return [], {"status": "INCONCLUSIVE", "reason": "Empty split manifest", "count": 0}
    if target_count >= len(pages):
        return list(pages), {"status": "FULL_SPLIT", "count": len(pages), "total_available": len(pages)}

    enriched: list[tuple[dict[str, Any], tuple[str, str, str, str, str]]] = []
    for pm in pages:
        gt = json.loads((split_dir / pm["gt_rel"]).read_text(encoding="utf-8"))
        stratum = (
            str(pm.get("lang", "unknown")),
            str(pm.get("scenario", "unknown")),
            str(pm.get("degradation", "clean")),
            _table_complexity_bucket(gt),
            _doc_length_bucket(gt),
        )
        enriched.append((pm, stratum))

    # Build ordered buckets by stratum
    by_stratum: dict[tuple[str, str, str, str, str], list[dict[str, Any]]] = defaultdict(list)
    by_lang: dict[str, list[dict[str, Any]]] = defaultdict(list)
    by_scenario: dict[str, list[dict[str, Any]]] = defaultdict(list)
    by_degrad: dict[str, list[dict[str, Any]]] = defaultdict(list)
    by_tcomp: dict[str, list[dict[str, Any]]] = defaultdict(list)
    by_dlen: dict[str, list[dict[str, Any]]] = defaultdict(list)

    for pm, st in enriched:
        by_stratum[st].append(pm)
        by_lang[st[0]].append(pm)
        by_scenario[st[1]].append(pm)
        by_degrad[st[2]].append(pm)
        by_tcomp[st[3]].append(pm)
        by_dlen[st[4]].append(pm)

    for d in (by_stratum, by_lang, by_scenario, by_degrad, by_tcomp, by_dlen):
        for k in d:
            d[k].sort(key=lambda item: _stable_rank(item["page_id"], seed))

    selected_ids: set[str] = set()
    selected: list[dict[str, Any]] = []

    def _add(pm: dict[str, Any]) -> bool:
        pid = pm["page_id"]
        if pid in selected_ids:
            return False
        selected_ids.add(pid)
        selected.append(pm)
        return True

    # Phase A: Guarantee >= 1 item per language, scenario, degradation, table complexity, and doc length
    if require_all_languages:
        for lg in sorted(by_lang):
            _add(by_lang[lg][0])
    if require_all_scenarios:
        for sc in sorted(by_scenario):
            _add(by_scenario[sc][0])
    for dg in sorted(by_degrad):
        _add(by_degrad[dg][0])
    for tc in sorted(by_tcomp):
        _add(by_tcomp[tc][0])
    for dl in sorted(by_dlen):
        _add(by_dlen[dl][0])

    # Phase B: Round-robin across fine strata until reaching target_count (preserving balance!)
    stratum_keys = sorted(by_stratum.keys(), key=lambda k: _stable_rank("|".join(k), seed))
    cursor = {k: 0 for k in stratum_keys}
    while len(selected) < target_count:
        progressed = False
        for k in stratum_keys:
            if len(selected) >= target_count:
                break
            items = by_stratum[k]
            while cursor[k] < len(items):
                cand = items[cursor[k]]
                cursor[k] += 1
                if _add(cand):
                    progressed = True
                    break
        if not progressed:
            break

    # Deterministic final order
    selected.sort(key=lambda p: p["page_id"])
    cov_langs: dict[str, int] = defaultdict(int)
    cov_scen: dict[str, int] = defaultdict(int)
    cov_deg: dict[str, int] = defaultdict(int)
    cov_tcomp: dict[str, int] = defaultdict(int)
    cov_dlen: dict[str, int] = defaultdict(int)
    st_lookup = {pm["page_id"]: st for pm, st in enriched}
    for pm in selected:
        st = st_lookup[pm["page_id"]]
        cov_langs[st[0]] += 1
        cov_scen[st[1]] += 1
        cov_deg[st[2]] += 1
        cov_tcomp[st[3]] += 1
        cov_dlen[st[4]] += 1

    meta = {
        "status": "STRATIFIED",
        "seed": seed,
        "requested_count": target_count,
        "selected_count": len(selected),
        "total_available": len(pages),
        "languages_covered": len(cov_langs),
        "languages_available": len(by_lang),
        "scenarios_covered": len(cov_scen),
        "scenarios_available": len(by_scenario),
        "degradations": dict(sorted(cov_deg.items())),
        "table_complexities": dict(sorted(cov_tcomp.items())),
        "doc_lengths": dict(sorted(cov_dlen.items())),
        "language_counts": dict(sorted(cov_langs.items())),
        "page_ids": [p["page_id"] for p in selected],
    }
    return selected, meta


def stratified_sample_crops(
    split_dir: Path,
    per_language: int | None = None,
    seed: str = "ocria_phase4_crops_v2",
) -> list[dict[str, Any]]:
    manifest = json.loads((split_dir / "manifest.json").read_text(encoding="utf-8"))
    crops = manifest.get("crops", [])
    if not per_language:
        return list(crops)
    by_lang: dict[str, list[dict[str, Any]]] = defaultdict(list)
    for c in crops:
        by_lang[c["lang"]].append(c)
    out: list[dict[str, Any]] = []
    for lg in sorted(by_lang):
        items = sorted(by_lang[lg], key=lambda c: _stable_rank(c["crop_id"], seed))
        out.extend(items[:per_language])
    return out
