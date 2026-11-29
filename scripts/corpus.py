"""Freeze a bounded, twice-read catalogue slice; reproduce bilingual documents offline."""

import argparse
from collections import Counter
from datetime import datetime, timezone
import gzip
import html
import json
import re
import urllib.parse
import urllib.request

from common import ROOT, canonical, digest, read_json, write_json

API = "https://open.canada.ca/data/en/api/3/action/package_search"
LIMIT = 6000
PAGE_SIZE = 500


def clean(value):
    # Keep source language and case; remove HTML tags/entities, collapse whitespace.
    return " ".join(html.unescape(re.sub(r"<[^>]+>", " ", value or "")).split())


def derive(packages):
    documents = []
    skipped = []
    for package in packages:
        if package["license_id"] != "ca-ogl-lgo":
            raise ValueError("Non-OGL package in frozen scope")
        for language in ("en", "fr"):
            title = clean(package.get("title_translated", {}).get(language))
            description = clean(package.get("notes_translated", {}).get(language))
            if not title or not description:
                skipped.append(
                    {
                        "package_id": package["id"],
                        "language": language,
                        "reason": "missing title or description",
                    }
                )
                continue
            documents.append(
                {
                    "id": package["id"] + ":" + language,
                    "package_id": package["id"],
                    "language": language,
                    "title": title,
                    "description": description,
                    "organization": package["organization"]["name"],
                    "organization_title": package["organization"]["title"],
                    "modified": package["metadata_modified"],
                    "licence": package["license_id"],
                    "url": "https://open.canada.ca/data/"
                    + language
                    + "/dataset/"
                    + package["id"],
                }
            )
    ids = [d["id"] for d in documents]
    if len(ids) != len(set(ids)):
        raise ValueError("Duplicate package/language grain")
    return documents, skipped


def request_page(start):
    params = {
        "rows": PAGE_SIZE,
        "start": start,
        "sort": "id asc",
        "fq": "license_id:ca-ogl-lgo",
    }
    url = API + "?" + urllib.parse.urlencode(params)
    with urllib.request.urlopen(url, timeout=90) as response:
        raw = response.read()
    body = json.loads(raw)
    if not body.get("success"):
        raise ValueError("CKAN request failed")
    records = body["result"]["results"]
    return url, raw, body["result"]["count"], records


def freeze():
    started = datetime.now(timezone.utc).isoformat()
    pages = []
    packages = []
    count = None
    for start in range(0, LIMIT, PAGE_SIZE):
        url, raw, current_count, records = request_page(start)
        if count is None:
            count = current_count
        if count != current_count or len(records) != PAGE_SIZE:
            raise ValueError(
                "Source count changed or incomplete page; no manifest published"
            )
        sha = digest(raw)
        path = ROOT / "data/source" / (sha + ".json.gz")
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_bytes(gzip.compress(raw, mtime=0))
        pages.append(
            {
                "start": start,
                "rows": len(records),
                "url": url,
                "path": path.relative_to(ROOT).as_posix(),
                "raw_sha256": sha,
                "gzip_sha256": digest(path.read_bytes()),
                "records_sha256": digest(canonical(records)),
            }
        )
        packages.extend(records)
        print(f"Frozen {len(packages):,} packages", flush=True)
    ids = [p["id"] for p in packages]
    if ids != sorted(set(ids)):
        raise ValueError("Source IDs are duplicated or not strictly increasing")
    # A live catalogue has no transactional snapshot API. Re-read ALL selected
    # records, not just count/boundaries; fail closed if any content/order changed.
    for page in pages:
        _, _, current_count, records = request_page(page["start"])
        if (
            current_count != count
            or digest(canonical(records)) != page["records_sha256"]
        ):
            raise ValueError(
                "Catalogue changed during two-pass extraction; old manifest preserved"
            )
    manifest = {
        "publisher": "Government of Canada Open Government Portal",
        "api": API,
        "retrieval_started_utc": started,
        "retrieval_finished_utc": datetime.now(timezone.utc).isoformat(),
        "filter": "license_id:ca-ogl-lgo",
        "order": "id asc",
        "limit": LIMIT,
        "matching_source_packages": count,
        "selected_packages": len(packages),
        "first_id": ids[0],
        "last_id": ids[-1],
        "selected_ids_sha256": digest(canonical(ids)),
        "verification": "Two full identical selected-record passes with unchanged matching source count; not a transactional snapshot or full catalogue.",
        "licence_url": "https://open.canada.ca/en/open-government-licence-canada",
        "attribution": "Contains information licensed under the Open Government Licence – Canada.",
        "pages": pages,
    }
    write_json(ROOT / "data/source-manifest.json", manifest)
    materialize()


def source_packages():
    manifest = read_json(ROOT / "data/source-manifest.json")
    packages = []
    for page in manifest["pages"]:
        packed = (ROOT / page["path"]).read_bytes()
        if digest(packed) != page["gzip_sha256"]:
            raise ValueError("Frozen page integrity failure")
        raw = gzip.decompress(packed)
        if digest(raw) != page["raw_sha256"]:
            raise ValueError("Raw page integrity failure")
        body = json.loads(raw)
        records = body["result"]["results"]
        if (
            len(records) != page["rows"]
            or digest(canonical(records)) != page["records_sha256"]
        ):
            raise ValueError("Frozen page count/content mismatch")
        packages.extend(records)
    ids = [p["id"] for p in packages]
    if (
        ids != sorted(set(ids))
        or digest(canonical(ids)) != manifest["selected_ids_sha256"]
    ):
        raise ValueError("Selected IDs changed")
    if len(packages) != manifest["selected_packages"]:
        raise ValueError("Package conservation failure")
    return packages


def materialize():
    documents, skipped = derive(source_packages())
    # Content-addressed shards allow a new manifest to publish atomically without
    # overwriting the previously accepted inputs after a failed refresh.
    shards = []
    for start in range(0, len(documents), 2000):
        data = b"".join(canonical(d) for d in documents[start : start + 2000])
        sha = digest(data)
        path = ROOT / "data/documents" / (sha + ".jsonl.gz")
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_bytes(gzip.compress(data, mtime=0))
        shards.append(
            {
                "path": path.relative_to(ROOT).as_posix(),
                "rows": min(2000, len(documents) - start),
                "raw_sha256": sha,
                "sha256": digest(path.read_bytes()),
            }
        )
    manifest = {
        "grain": "One source package × available language (English/French)",
        "source_manifest_sha256": digest(
            (ROOT / "data/source-manifest.json").read_bytes()
        ),
        "documents": len(documents),
        "skipped": skipped,
        "languages": dict(Counter(d["language"] for d in documents)),
        "organizations": dict(
            sorted(Counter(d["organization"] for d in documents).items())
        ),
        "shards": shards,
    }
    write_json(ROOT / "data/corpus-manifest.json", manifest)
    print(
        json.dumps(
            {
                "documents": len(documents),
                "skipped": len(skipped),
                "languages": manifest["languages"],
            }
        ),
        flush=True,
    )


def load_documents():
    manifest = read_json(ROOT / "data/corpus-manifest.json")
    docs = []
    for shard in manifest["shards"]:
        packed = (ROOT / shard["path"]).read_bytes()
        if digest(packed) != shard["sha256"]:
            raise ValueError("Corpus integrity failure")
        raw = gzip.decompress(packed)
        if digest(raw) != shard["raw_sha256"]:
            raise ValueError("Corpus text integrity failure")
        rows = [json.loads(line) for line in raw.splitlines()]
        if len(rows) != shard["rows"]:
            raise ValueError("Corpus shard row mismatch")
        docs.extend(rows)
    if len(docs) != manifest["documents"]:
        raise ValueError("Corpus count mismatch")
    return docs


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("action", choices=["fetch", "derive", "verify"])
    args = parser.parse_args()
    if args.action == "fetch":
        freeze()
    elif args.action == "derive":
        materialize()
    else:
        docs, _ = derive(source_packages())
        assert docs == load_documents()
        print(f"Verified {len(docs):,} documents against frozen source pages")
