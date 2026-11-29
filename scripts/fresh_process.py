"""Fresh JVM trials; explicitly does NOT flush operating-system caches."""

from datetime import datetime, timezone
import json
import subprocess
import time
from common import ROOT, write_json
from run import java_command

trials = []
for iteration in range(5):
    started = time.perf_counter()
    process = subprocess.run(
        java_command("probe"),
        cwd=ROOT,
        check=True,
        capture_output=True,
        text=True,
        encoding="utf-8",
    )
    elapsed = (time.perf_counter() - started) * 1000
    trials.append(
        {
            "trial": iteration + 1,
            "process_wall_ms": elapsed,
            **json.loads(process.stdout),
        }
    )
write_json(
    ROOT / "reports/fresh-process.json",
    {
        "recorded_utc": datetime.now(timezone.utc).isoformat(),
        "query_id": "energy-en",
        "k": 10,
        "candidates": 50,
        "scope": "Five sequential fresh JVMs; first query after full generation hash verification/open. Includes JIT startup, excludes model inference. OS disk caches remain warm; not cold-storage performance.",
        "trials": trials,
    },
)
print("Recorded five fresh-JVM trials; operating-system caches were not flushed")
