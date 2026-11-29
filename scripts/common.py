"""Small deterministic file primitives shared by the preparation commands."""

import hashlib
import json
import os
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]


def digest(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def canonical(value) -> bytes:
    return (
        json.dumps(value, ensure_ascii=False, sort_keys=True, separators=(",", ":"))
        + "\n"
    ).encode()


def write_json(path: Path, value) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    data = (json.dumps(value, ensure_ascii=False, indent=2) + "\n").encode()
    staging = path.with_suffix(path.suffix + ".tmp")
    staging.write_bytes(data)
    os.replace(staging, path)


def read_json(path: Path):
    return json.loads(path.read_text(encoding="utf-8"))
