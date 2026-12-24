"""Real loopback HTTP checks; requires an already running project server."""

import argparse
from datetime import datetime, timezone
import json
import urllib.error
import urllib.request
from common import ROOT, write_json

parser = argparse.ArgumentParser()
parser.add_argument("--port", type=int, default=8841)
args = parser.parse_args()
base = f"http://127.0.0.1:{args.port}"
checks = {}
request = {
    "query_id": "energy-en",
    "language": "any",
    "organization": "",
    "k": 10,
    "candidates": 50,
    "visit_limit": 2147483647,
}


def call(path="/api/search", body=request, headers=None, method="POST"):
    payload = (
        body
        if isinstance(body, bytes)
        else json.dumps(body).encode()
        if body is not None
        else None
    )
    request_headers = {"Content-Type": "application/json", **(headers or {})}
    req = urllib.request.Request(
        base + path, data=payload, method=method, headers=request_headers
    )
    try:
        with urllib.request.urlopen(req) as response:
            return response.status, response.read(), response.headers
    except urllib.error.HTTPError as error:
        return error.code, error.read(), error.headers


status, raw, headers = call()
result = json.loads(raw)
checks["valid_real_search"] = (
    status == 200
    and len(result["exact"]) == 10
    and result["eligible_documents"] == 12000
)
checks["response_security_headers"] = headers.get(
    "X-Content-Type-Options"
) == "nosniff" and "frame-ancestors 'none'" in headers.get(
    "Content-Security-Policy", ""
)
status, raw, _ = call(body={**request, "language": "fr", "organization": "nrcan-rncan"})
filtered = json.loads(raw)
checks["filtered_all_methods_do_not_leak"] = status == 200 and all(
    hit["document"]["language"] == "fr"
    and hit["document"]["organization"] == "nrcan-rncan"
    for name in ("exact", "approximate", "lexical")
    for hit in filtered[name]
)
status, raw, _ = call(body={**request, "organization": "fixture-no-such-organization"})
checks["empty_filter_is_not_perfect_recall"] = (
    status == 200 and json.loads(raw)["agreement"]["tie_aware_recall"] is None
)
for name, changes in [
    ("unknown_field", {"surprise": 1}),
    ("unknown_query", {"query_id": "not-a-query"}),
    ("invalid_language", {"language": "DE"}),
    ("boolean_k", {"k": True}),
    ("fractional_k", {"k": 1.5}),
    ("zero_k", {"k": 0}),
    ("pool_smaller_than_k", {"candidates": 1}),
    ("oversized_pool", {"candidates": 10000}),
    ("invalid_visit_budget", {"visit_limit": 1}),
    ("nonstring_filter", {"organization": []}),
]:
    checks[name + "_rejected"] = call(body={**request, **changes})[0] == 400
missing = request.copy()
del missing["k"]
checks["missing_field_rejected"] = call(body=missing)[0] == 400
checks["malformed_json_rejected"] = call(body=b"{broken")[0] == 400
checks["nan_json_rejected"] = call(body=b'{"k": NaN}')[0] == 400
checks["concatenated_json_rejected"] = (
    call(body=json.dumps(request).encode() + b" {}")[0] == 400
)
checks["trailing_garbage_rejected"] = (
    call(body=json.dumps(request).encode() + b" garbage")[0] == 400
)
checks["duplicate_json_key_rejected"] = (
    call(
        body=b'{"query_id":"energy-en","language":"any","organization":"","k":10,"k":10,"candidates":50,"visit_limit":2147483647}'
    )[0]
    == 400
)
checks["large_body_rejected"] = call(body=b" " * 4097)[0] == 413
checks["wrong_content_type_rejected"] = (
    call(headers={"Content-Type": "text/plain"})[0] == 415
)
checks["foreign_origin_rejected"] = (
    call(headers={"Origin": "https://example.org"})[0] == 403
)
checks["foreign_host_rejected"] = call(headers={"Host": "example.org"})[0] == 403
checks["file_route_not_exposed"] = (
    call("/data/source-manifest.json", body=None, method="GET")[0] == 404
)
checks["unsupported_method_rejected"] = (
    call("/api/meta", body=None, method="DELETE")[0] == 405
)
checks["meta_is_readable"] = call("/api/meta", body=None, method="GET")[0] == 200
assert all(checks.values()), {key: value for key, value in checks.items() if not value}
write_json(
    ROOT / "reports/http-validation.json",
    {
        "recorded_utc": datetime.now(timezone.utc).isoformat(),
        "checks": checks,
        "passed": len(checks),
    },
)
print(f"Passed {len(checks)} actual HTTP checks")
