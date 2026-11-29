import gzip
import json
from pathlib import Path
import sys
import numpy as np
import pytest

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "scripts"))
from common import ROOT, canonical, digest, read_json
from corpus import derive, load_documents, source_packages
from reference import load


def test_frozen_source_reconciles_exact_language_grain():
    packages = source_packages()
    derived, skipped = derive(packages)
    assert derived == load_documents()
    assert len(packages) == 6000
    assert len(derived) == 12000
    assert not skipped
    assert {p["license_id"] for p in packages} == {"ca-ogl-lgo"}
    assert len({p["id"] for p in packages}) == 6000
    assert len({d["id"] for d in derived}) == 12000
    assert sum(d["language"] == "en" for d in derived) == 6000


def test_manifest_hash_chain_is_complete():
    corpus = read_json(ROOT / "data/corpus-manifest.json")
    vector = read_json(ROOT / "data/vector-manifest.json")
    for path, expected in [
        ("data/source-manifest.json", corpus["source_manifest_sha256"]),
        ("data/corpus-manifest.json", vector["corpus_manifest_sha256"]),
        ("config/model-lock.json", vector["model_lock_sha256"]),
        ("config/queries.json", vector["query_source_sha256"]),
        ("data/query-vectors.json", vector["query_vectors_sha256"]),
    ]:
        assert digest((ROOT / path).read_bytes()) == expected


def test_all_real_vectors_are_finite_normalized_aligned_and_sharded():
    documents, vectors = load()
    assert vectors.shape == (12000, 384)
    assert np.isfinite(vectors).all()
    assert np.max(np.abs(np.linalg.norm(vectors, axis=1) - 1)) < 1e-5
    assert len(read_json(ROOT / "data/vector-manifest.json")["shards"]) == 6
    for path in (ROOT / "data").rglob("*"):
        if path.is_file():
            assert path.stat().st_size < 50_000_000


def test_query_vectors_have_explicit_fixture_identity_and_contract():
    source = read_json(ROOT / "config/queries.json")
    encoded = read_json(ROOT / "data/query-vectors.json")
    assert "fixtures" in source["origin"]
    assert len(encoded["queries"]) == len(source["queries"]) == 20
    for original, query in zip(source["queries"], encoded["queries"]):
        assert all(original[key] == query[key] for key in original)
        vector = np.asarray(query["vector"])
        assert vector.shape == (384,)
        assert np.isfinite(vector).all()
        assert abs(np.linalg.norm(vector) - 1) < 1e-5
        assert query["tokens_before_truncation"] <= 128


def test_truncation_and_backend_evidence_are_not_synthetic():
    result = read_json(ROOT / "reports/embedding-run.json")
    assert result["backend"]["name"] == "onnxruntime"
    assert result["backend"]["providers"] == ["CPUExecutionProvider"]
    assert result["backend"]["intra_op_threads"] == 4
    assert result["backend"]["session_runs"] == 751
    assert result["token_counts"]["passages_truncated"] == 5059
    assert result["max_tokens"] == 128
    assert result["passage_template"].startswith("passage: ")
    assert result["query_template"].startswith("query: ")


def test_missing_language_is_quarantined_without_fabricated_translation():
    package = source_packages()[0].copy()
    package["title_translated"] = {"en": "Known English source title"}
    documents, skipped = derive([package])
    assert len(documents) == 1 and documents[0]["language"] == "en"
    assert skipped == [
        {
            "package_id": package["id"],
            "language": "fr",
            "reason": "missing title or description",
        }
    ]


def test_wrong_licence_and_duplicate_grain_fail_closed():
    package = source_packages()[0].copy()
    with pytest.raises(ValueError, match="Duplicate"):
        derive([package, package])
    package["license_id"] = "unverified"
    with pytest.raises(ValueError, match="Non-OGL"):
        derive([package])


def test_source_order_manifest_and_page_count():
    manifest = read_json(ROOT / "data/source-manifest.json")
    assert len(manifest["pages"]) == 12
    assert [p["start"] for p in manifest["pages"]] == list(range(0, 6000, 500))
    assert sum(p["rows"] for p in manifest["pages"]) == 6000
    assert manifest["matching_source_packages"] >= manifest["selected_packages"]
    assert "not a transactional snapshot" in manifest["verification"]
