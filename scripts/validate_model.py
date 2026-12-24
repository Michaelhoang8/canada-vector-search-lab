"""Executed model checks; intentionally separate from offline CI's retained-vector contracts."""

from datetime import datetime, timezone
import numpy as np
from common import ROOT, write_json
from corpus import load_documents
from embed import Encoder
from reference import load

encoder = Encoder()
checks = {}
text = "Qualité de l'eau des rivières au Canada"
query, _ = encoder.encode([text], "query: ")
passage, _ = encoder.encode([text], "passage: ")
checks["prefixes_affect_encoding"] = bool(np.max(np.abs(query - passage)) > 1e-5)
batch, _ = encoder.encode(
    [
        text,
        "A longer English query about monitoring water quality and freshwater ecosystems in Canada",
    ],
    "query: ",
)
checks["padding_mask_preserves_embedding"] = bool(
    np.max(np.abs(batch[0] - query[0])) < 1e-5
)
long_prefix = "Canadian freshwater monitoring and river quality " * 100
truncated, counts = encoder.encode(
    [long_prefix + " red", long_prefix + " blue"], "passage: "
)
checks["suffix_beyond_cap_is_truncated"] = bool(
    np.array_equal(truncated[0], truncated[1]) and min(counts) > 128
)
documents, frozen = load()
sample, _ = encoder.encode(
    [documents[0]["title"] + "\n" + documents[0]["description"]], "passage: "
)
maximum_error = float(np.max(np.abs(sample[0].astype(np.float64) - frozen[0])))
checks["retained_first_vector_reproduces"] = maximum_error < 1e-6
checks["dimensions_and_norms"] = (
    query.shape == (1, 384) and abs(float(np.linalg.norm(query)) - 1) < 1e-5
)
try:
    encoder.encode([text], "missing-prefix")
    checks["unknown_prefix_rejected"] = False
except ValueError:
    checks["unknown_prefix_rejected"] = True
assert all(checks.values()), checks
write_json(
    ROOT / "reports/model-validation.json",
    {
        "recorded_utc": datetime.now(timezone.utc).isoformat(),
        "backend": encoder.session.get_providers(),
        "revision": encoder.lock["revision"],
        "checks": checks,
        "maximum_frozen_vector_difference": maximum_error,
        "padding_maximum_difference": float(np.max(np.abs(batch[0] - query[0]))),
        "inference_calls": encoder.runs,
    },
)
print(f"Passed {len(checks)} executed ONNX contract checks")
