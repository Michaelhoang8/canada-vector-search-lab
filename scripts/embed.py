"""Pinned local E5 ONNX inference, explicitly bounded to four CPU threads."""

import argparse
from collections import Counter
from datetime import datetime, timezone
import gzip
import os
from pathlib import Path
import time
import urllib.request

os.environ["OMP_NUM_THREADS"] = "4"
os.environ["MKL_NUM_THREADS"] = "4"
os.environ["OPENBLAS_NUM_THREADS"] = "4"
os.environ["TOKENIZERS_PARALLELISM"] = "false"

import numpy as np
import onnxruntime as ort
from tokenizers import Tokenizer

from common import ROOT, canonical, digest, read_json, write_json
from corpus import load_documents


def model_files(download=False):
    lock = read_json(ROOT / "config/model-lock.json")
    for entry in lock["files"]:
        path = ROOT / entry["path"]
        if not path.exists() and download:
            path.parent.mkdir(parents=True, exist_ok=True)
            staging = path.with_suffix(path.suffix + ".tmp")
            urllib.request.urlretrieve(entry["url"], staging)
            if digest(staging.read_bytes()) != entry["sha256"]:
                staging.unlink()
                raise ValueError("Downloaded model hash differs from pinned lock")
            os.replace(staging, path)
        if not path.exists() or digest(path.read_bytes()) != entry["sha256"]:
            raise ValueError(
                f"Missing or corrupt model file: {entry['path']}; run embed.py download"
            )
    return lock


class Encoder:
    def __init__(self):
        self.lock = model_files()
        options = ort.SessionOptions()
        options.intra_op_num_threads = 4
        options.inter_op_num_threads = 1
        options.execution_mode = ort.ExecutionMode.ORT_SEQUENTIAL
        self.session = ort.InferenceSession(
            str(ROOT / ".cache/model/model.onnx"),
            sess_options=options,
            providers=["CPUExecutionProvider"],
        )
        self.tokenizer = Tokenizer.from_file(str(ROOT / ".cache/model/tokenizer.json"))
        self.tokenizer.enable_truncation(max_length=128)
        self.tokenizer.enable_padding(pad_id=1, pad_token="<pad>")
        self.counter = Tokenizer.from_file(str(ROOT / ".cache/model/tokenizer.json"))
        self.counter.no_truncation()
        self.counter.no_padding()
        self.token_counts = []
        self.runs = 0

    def encode(self, texts, prefix):
        if prefix not in ("query: ", "passage: "):
            raise ValueError("E5 requires an explicit query or passage prefix")
        inputs = [prefix + text for text in texts]
        counts = [len(e.ids) for e in self.counter.encode_batch(inputs)]
        self.token_counts.extend(counts)
        encoded = self.tokenizer.encode_batch(inputs)
        ids = np.asarray([e.ids for e in encoded], dtype=np.int64)
        mask = np.asarray([e.attention_mask for e in encoded], dtype=np.int64)
        assert ids.shape[1] <= 128 and ids.shape == mask.shape
        feed = {"input_ids": ids, "attention_mask": mask}
        if any(i.name == "token_type_ids" for i in self.session.get_inputs()):
            feed["token_type_ids"] = np.zeros_like(ids)
        hidden = self.session.run(None, feed)[0]
        self.runs += 1
        if hidden.shape != (len(texts), ids.shape[1], 384):
            raise ValueError(f"Unexpected encoder output shape {hidden.shape}")
        pooled = (hidden * mask[..., None]).sum(axis=1) / mask.sum(axis=1)[:, None]
        vectors = pooled / np.linalg.norm(pooled, axis=1, keepdims=True)
        vectors = vectors.astype("<f4")
        if (
            not np.isfinite(vectors).all()
            or np.max(np.abs(np.linalg.norm(vectors, axis=1) - 1)) > 1e-5
        ):
            raise ValueError("Non-finite or non-normalized embedding")
        return vectors, counts


def build():
    documents = load_documents()
    encoder = Encoder()
    started = time.perf_counter()
    chunks = []
    for start in range(0, len(documents), 16):
        batch = documents[start : start + 16]
        vectors, _ = encoder.encode(
            [d["title"] + "\n" + d["description"] for d in batch], "passage: "
        )
        chunks.append(vectors)
        if start % 512 == 0:
            print(
                f"Embedded {min(start + 16, len(documents)):,}/{len(documents):,}; elapsed {time.perf_counter() - started:.1f}s",
                flush=True,
            )
    all_vectors = np.concatenate(chunks)
    passage_counts = encoder.token_counts.copy()
    shards = []
    for start in range(0, len(documents), 2000):
        raw = all_vectors[start : start + 2000].tobytes()
        sha = digest(raw)
        path = ROOT / "data/vectors" / (sha + ".f32")
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_bytes(raw)
        shards.append(
            {
                "path": path.relative_to(ROOT).as_posix(),
                "start": start,
                "rows": min(2000, len(documents) - start),
                "sha256": sha,
                "bytes": len(raw),
            }
        )
    query_source = read_json(ROOT / "config/queries.json")
    query_vectors, query_counts = encoder.encode(
        [q["text"] for q in query_source["queries"]], "query: "
    )
    queries = [
        {**q, "vector": v.tolist(), "tokens_before_truncation": count}
        for q, v, count in zip(query_source["queries"], query_vectors, query_counts)
    ]
    write_json(
        ROOT / "data/query-vectors.json",
        {"origin": query_source["origin"], "queries": queries},
    )
    manifest = {
        "generated_utc": datetime.now(timezone.utc).isoformat(),
        "model": encoder.lock["model"],
        "revision": encoder.lock["revision"],
        "model_lock_sha256": digest((ROOT / "config/model-lock.json").read_bytes()),
        "corpus_manifest_sha256": digest(
            (ROOT / "data/corpus-manifest.json").read_bytes()
        ),
        "query_source_sha256": digest((ROOT / "config/queries.json").read_bytes()),
        "query_vectors_sha256": digest((ROOT / "data/query-vectors.json").read_bytes()),
        "documents": len(documents),
        "dimensions": 384,
        "encoding": "little-endian IEEE754 float32, row-major",
        "passage_template": "passage: {title}\\n{description}",
        "query_template": "query: {text}",
        "pooling": "attention-mask mean pooling followed by L2 normalization",
        "max_tokens": 128,
        "token_counts": {
            "passages_truncated": sum(t > 128 for t in passage_counts),
            "passages": len(passage_counts),
            "min": min(passage_counts),
            "max": max(passage_counts),
            "median": float(np.median(passage_counts)),
            "p95": float(np.percentile(passage_counts, 95)),
        },
        "backend": {
            "name": "onnxruntime",
            "version": ort.__version__,
            "providers": encoder.session.get_providers(),
            "intra_op_threads": 4,
            "inter_op_threads": 1,
            "session_runs": encoder.runs,
            "input_names": [i.name for i in encoder.session.get_inputs()],
            "output_names": [o.name for o in encoder.session.get_outputs()],
        },
        "elapsed_seconds": time.perf_counter() - started,
        "maximum_norm_error": float(
            np.max(np.abs(np.linalg.norm(all_vectors, axis=1) - 1))
        ),
        "shards": shards,
    }
    write_json(ROOT / "data/vector-manifest.json", manifest)
    write_json(ROOT / "reports/embedding-run.json", manifest)
    print(
        f"Completed {len(documents):,} passage and {len(queries)} query embeddings in {manifest['elapsed_seconds']:.1f}s",
        flush=True,
    )


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("action", choices=["download", "build"])
    args = parser.parse_args()
    model_files(download=True) if args.action == "download" else build()
