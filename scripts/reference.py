"""Independent NumPy float64 oracle; does not import Java/Lucene output logic."""

import argparse
import os

os.environ["OPENBLAS_NUM_THREADS"] = "4"
import numpy as np
from common import ROOT, digest, read_json, write_json
from corpus import load_documents


def load():
    docs = load_documents()
    manifest = read_json(ROOT / "data/vector-manifest.json")
    chunks = []
    position = 0
    for shard in manifest["shards"]:
        raw = (ROOT / shard["path"]).read_bytes()
        assert digest(raw) == shard["sha256"]
        assert shard["start"] == position
        array = np.frombuffer(raw, dtype="<f4").reshape(-1, 384)
        assert array.shape[0] == shard["rows"]
        chunks.append(array)
        position += shard["rows"]
    vectors = np.concatenate(chunks).astype(np.float64)
    assert len(vectors) == len(docs) == manifest["documents"]
    return docs, vectors


def ci_reference():
    docs, vectors = load()
    selected = np.asarray([i for i in range(len(docs)) if (i // 2) % 10 == 0])
    queries = read_json(ROOT / "data/query-vectors.json")["queries"][:4]
    result = []
    for query in queries:
        scores = vectors[selected] @ np.asarray(query["vector"], dtype=np.float64)
        order = sorted(
            range(len(selected)), key=lambda i: (-scores[i], docs[selected[i]]["id"])
        )[:10]
        result.append(
            {
                "id": query["id"],
                "top10": [
                    {"id": docs[selected[i]]["id"], "score": float(scores[i])}
                    for i in order
                ],
            }
        )
    write_json(
        ROOT / "data/ci-exact-reference.json",
        {
            "oracle": "NumPy float64 dot product over retained float32 embeddings",
            "selection": "every tenth package in UUID order, both languages",
            "documents": len(selected),
            "queries": result,
        },
    )


def reconcile():
    docs, vectors = load()
    queries = {
        q["id"]: q for q in read_json(ROOT / "data/query-vectors.json")["queries"]
    }
    benchmark = read_json(ROOT / "reports/benchmark.json")
    count = 0
    worst = 0.0
    for case in benchmark["cases"]:
        query = np.asarray(queries[case["query_id"]]["vector"], dtype=np.float64)
        scores = vectors @ query
        predicate = case["filter"]
        eligible = [
            i
            for i, doc in enumerate(docs)
            if (
                predicate["language"] == "any"
                or doc["language"] == predicate["language"]
            )
            and (
                not predicate["organization"]
                or doc["organization"] == predicate["organization"]
            )
        ]
        assert len(eligible) == case["eligible_documents"]
        ordered = sorted(eligible, key=lambda i: (-scores[i], docs[i]["id"]))[
            : case["k"]
        ]
        assert [docs[i]["id"] for i in ordered] == [hit["id"] for hit in case["exact"]]
        assert len(ordered) == case["recall_denominator"]
        score_by_id = {docs[i]["id"]: scores[i] for i in eligible}
        for hit in case["exact"] + case["approximate"]:
            error = abs(score_by_id[hit["id"]] - hit["score"])
            worst = max(worst, float(error))
            assert error < 1e-12
        returned = {hit["id"] for hit in case["approximate"]}
        if ordered:
            boundary = scores[ordered[-1]]
            strict = {docs[i]["id"] for i in eligible if scores[i] > boundary + 1e-7}
            tied = {
                docs[i]["id"] for i in eligible if abs(scores[i] - boundary) <= 1e-7
            }
            strict_recall = len(returned & {docs[i]["id"] for i in ordered}) / len(
                ordered
            )
            tie_recall = (
                len(returned & strict)
                + min(len(ordered) - len(strict), len(returned & tied))
            ) / len(ordered)
            assert abs(strict_recall - case["agreement"]["strict_id_recall"]) < 1e-12
            assert abs(tie_recall - case["agreement"]["tie_aware_recall"]) < 1e-12
        else:
            assert case["agreement"]["tie_aware_recall"] is None
        count += 1
    write_json(
        ROOT / "reports/independent-reference.json",
        {
            "oracle": "Independent NumPy float64 exhaustive matrix product + Python ID sort and predicate",
            "cases_reconciled": count,
            "maximum_score_difference": worst,
            "eligible_counts_and_denominators": "passed",
            "strict_and_tie_aware_recall": "passed",
            "ranked_exact_ids": "passed",
            "benchmark_sha256": digest((ROOT / "reports/benchmark.json").read_bytes()),
        },
    )
    print(f"Independently reconciled {count} cases; max score error {worst:.3g}")


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("action", choices=["ci", "reconcile"])
    args = parser.parse_args()
    ci_reference() if args.action == "ci" else reconcile()
