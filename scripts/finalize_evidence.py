"""Summarize executed checks and bind retained evidence after final verification."""

from datetime import datetime, timezone
import importlib.metadata
import json
from pathlib import Path
import statistics
import subprocess
import xml.etree.ElementTree as ET
from common import ROOT, digest, read_json, write_json


def xml_counts(paths):
    total = failed = errors = skipped = 0
    for path in paths:
        root = ET.parse(path).getroot()
        suites = [root] if root.tag == "testsuite" else root.findall("testsuite")
        for suite in suites:
            total += int(suite.attrib.get("tests", 0))
            failed += int(suite.attrib.get("failures", 0))
            errors += int(suite.attrib.get("errors", 0))
            skipped += int(suite.attrib.get("skipped", 0))
    assert total and not failed and not errors and not skipped
    return {"tests": total, "failures": failed, "errors": errors, "skipped": skipped}


java = xml_counts((ROOT / "target/surefire-reports").glob("TEST-*.xml"))
python = xml_counts([ROOT / "runtime/pytest.xml"])
reports = {
    name: read_json(ROOT / f"reports/{name}.json")
    for name in [
        "http-validation",
        "browser-validation",
        "model-validation",
        "lifecycle",
        "independent-reference",
        "benchmark",
        "fresh-process",
    ]
}
for name in ["http-validation", "browser-validation", "model-validation", "lifecycle"]:
    assert all(reports[name]["checks"].values())
assert (
    reports["independent-reference"]["cases_reconciled"]
    == len(reports["benchmark"]["cases"])
    == 300
)
assert reports["independent-reference"]["benchmark_sha256"] == digest(
    (ROOT / "reports/benchmark.json").read_bytes()
)
video = ROOT / "docs/recordings/query-inspector-walkthrough.mp4"
probe = json.loads(
    subprocess.check_output(
        [
            "ffprobe",
            "-v",
            "error",
            "-show_entries",
            "format=duration:stream=codec_name,width,height",
            "-of",
            "json",
            str(video),
        ],
        text=True,
    )
)
media = []
for path in sorted((ROOT / "docs/screenshots").glob("*.png")) + [video]:
    media.append(
        {
            "path": path.relative_to(ROOT).as_posix(),
            "bytes": path.stat().st_size,
            "sha256": digest(path.read_bytes()),
        }
    )
assert len(media) == 9
summary = []
for pool in (10, 50, 150):
    cases = [
        case
        for case in reports["benchmark"]["cases"]
        if case["scenario"] == "all" and case["candidate_pool_target"] == pool
    ]
    summary.append(
        {
            "candidate_pool": pool,
            "mean_strict_recall": statistics.mean(
                case["agreement"]["strict_id_recall"] for case in cases
            ),
            "median_lucene_plus_rerank_ms": statistics.median(
                sample["lucene_plus_rerank"]
                for case in cases
                for sample in case["samples_ms"]
            ),
        }
    )
report_files = [
    path
    for path in (ROOT / "reports").glob("*.json")
    if path.name != "final-validation.json"
]
write_json(
    ROOT / "reports/final-validation.json",
    {
        "recorded_utc": datetime.now(timezone.utc).isoformat(),
        "status": "passed locally; GitHub publication and hosted CI are separate",
        "java": java,
        "python": python,
        "http_checks": reports["http-validation"]["passed"],
        "browser_checks": reports["browser-validation"]["passed"],
        "executed_model_checks": len(reports["model-validation"]["checks"]),
        "executed_lifecycle_checks": len(reports["lifecycle"]["checks"]),
        "independently_reconciled_cases": 300,
        "unfiltered_summary": summary,
        "video_probe": probe,
        "media": media,
        "python_packages": {
            name: importlib.metadata.version(name)
            for name in ["numpy", "onnxruntime", "tokenizers", "pytest", "playwright"]
        },
        "evidence_hashes": {
            path.relative_to(ROOT).as_posix(): digest(path.read_bytes())
            for path in sorted(report_files)
        },
        "limitations": "Offline CI verifies retained real embeddings; full model inference was executed locally. No public hosting, production workload or human relevance evaluation is claimed.",
    },
)
print(
    json.dumps(
        {
            "java": java["tests"],
            "python": python["tests"],
            "http": reports["http-validation"]["passed"],
            "browser": reports["browser-validation"]["passed"],
            "screenshots": len(media) - 1,
            "recording_seconds": float(probe["format"]["duration"]),
            "summary": summary,
        },
        indent=2,
    )
)
