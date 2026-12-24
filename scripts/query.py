"""Embed new query text locally, then pass the resulting JSON to the Java CLI."""

import argparse
from pathlib import Path
from embed import Encoder
from common import write_json

parser = argparse.ArgumentParser()
parser.add_argument("text")
parser.add_argument("--output", type=Path, default=Path("runtime/query.json"))
args = parser.parse_args()
if not args.text.strip() or len(args.text) > 500:
    parser.error("Query must contain 1–500 characters")
encoder = Encoder()
vectors, counts = encoder.encode([args.text], "query: ")
write_json(
    args.output,
    {
        "text": args.text,
        "vector": vectors[0].tolist(),
        "tokens_before_truncation": counts[0],
        "model": encoder.lock["model"],
        "revision": encoder.lock["revision"],
        "prefix": "query: ",
        "max_tokens": 128,
    },
)
print(args.output)
