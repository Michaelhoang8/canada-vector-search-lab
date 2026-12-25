import json

import numpy as np

from warmer.prepare import HERE, load, squeeze, twins


def test_the_page_uses_the_real_pages_and_vectors():
    docs, vectors = load()
    page = json.loads((HERE / "pages.json").read_text(encoding="utf-8"))
    keep = [i for i, doc in enumerate(docs) if doc["language"] == "en"]
    assert page["packages"] == [docs[i]["package_id"] for i in keep]
    points = np.fromfile(HERE / "points.bin", np.int8).reshape(len(keep), -1)
    assert (points == squeeze(vectors[keep], 127 / float(np.abs(vectors).max()))).all()
    assert page["twins"] == twins(docs, vectors)


def test_twins_counts_ties_as_found():
    docs = [
        {"language": lang, "package_id": page} for page in ("a", "b") for lang in ("en", "fr")
    ]
    same = np.array([[1, 0]] * 4, dtype=np.float32)
    assert twins(docs, same) == {"pages": 2, "first": 2, "ten": 2}
    crossed = np.array([[1, 0], [0, 1], [0, 1], [1, 0]], dtype=np.float32)
    assert twins(docs, crossed)["first"] == 0
