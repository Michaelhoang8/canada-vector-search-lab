"""Get the page's points ready: python -m warmer.prepare

Takes the 6,000 English descriptions, squeezes each number of their vectors into one byte, and lays them out
flat so that similar ones sit together. Needs numpy and scikit-learn. The search never uses the flat layout.
"""

import gzip
import json
from pathlib import Path

import numpy as np

ROOT = Path(__file__).resolve().parents[1]
HERE = ROOT / "warmer"


def load():
    corpus = json.loads((ROOT / "data/corpus-manifest.json").read_text())
    manifest = json.loads((ROOT / "data/vector-manifest.json").read_text())
    docs = [
        json.loads(line)
        for shard in corpus["shards"]
        for line in gzip.open(ROOT / shard["path"], "rt", encoding="utf-8")
    ]
    vectors = np.concatenate(
        [
            np.fromfile(ROOT / shard["path"], "<f4").reshape(shard["rows"], -1)
            for shard in manifest["shards"]
        ]
    )
    return docs, vectors


def squeeze(vectors, scale):
    return np.clip(np.rint(vectors * scale), -127, 127).astype(np.int8)


def twins(docs, vectors):
    """How often is a page's nearest neighbour in French its own translation?"""
    english = [i for i, d in enumerate(docs) if d["language"] == "en"]
    french = [i for i, d in enumerate(docs) if d["language"] == "fr"]
    where = {docs[i]["package_id"]: n for n, i in enumerate(french)}
    own = np.array([where[docs[i]["package_id"]] for i in english])
    scores = vectors[english].astype(np.float64) @ vectors[french].astype(np.float64).T
    mine = scores[np.arange(len(english)), own]
    # Some descriptions are word for word the same, so count a tie for first as a hit.
    better = (scores > mine[:, None] + 1e-9).sum(axis=1)
    return {
        "pages": len(english),
        "first": int((better == 0).sum()),
        "ten": int((better < 10).sum()),
    }


def main():
    from sklearn.manifold import TSNE

    docs, vectors = load()
    keep = [i for i, d in enumerate(docs) if d["language"] == "en"]
    scale = 127 / float(np.abs(vectors).max())
    points = squeeze(vectors[keep], scale)
    (HERE / "points.bin").write_bytes(points.tobytes())
    flat = TSNE(metric="cosine", init="pca", perplexity=40, random_state=4).fit_transform(
        vectors[keep]
    )
    low, high = np.percentile(flat, [0.2, 99.8], axis=0)
    flat = np.rint(np.clip((flat - low) / (high - low), 0, 1) * 1000).astype(int)
    queries = json.loads((ROOT / "data/query-vectors.json").read_text(encoding="utf-8"))["queries"]
    asked = squeeze(np.array([q["vector"] for q in queries]), scale)
    page = {
        "titles": [docs[i]["title"].strip() for i in keep],
        "packages": [docs[i]["package_id"] for i in keep],
        "flat": flat.reshape(-1).tolist(),
        "questions": [
            {"text": q["text"], "language": q["language"], "vector": v.tolist()}
            for q, v in zip(queries, asked)
        ],
        "twins": twins(docs, vectors),
    }
    (HERE / "pages.json").write_text(
        json.dumps(page, ensure_ascii=False, separators=(",", ":")) + "\n",
        encoding="utf-8",
        newline="\n",
    )
    full = vectors[keep] @ vectors[keep[:500]].T
    small = points.astype(np.int32) @ points[:500].astype(np.int32).T
    same = [
        len(set(np.argsort(-full[:, i])[:11]) & set(np.argsort(-small[:, i])[:11])) / 11
        for i in range(500)
    ]
    print(page["twins"], "squeezing keeps", round(100 * float(np.mean(same)), 1), "% of the top 11")


if __name__ == "__main__":
    main()
