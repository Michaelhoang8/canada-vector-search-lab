"""Own a temporary local Java server, execute HTTP/browser checks, always stop it."""

import argparse
import subprocess
import sys
import time
import urllib.error
import urllib.request
from common import ROOT
from run import java_command

parser = argparse.ArgumentParser()
parser.add_argument("--capture", action="store_true")
parser.add_argument("--port", type=int, default=8841)
args = parser.parse_args()
log = ROOT / "runtime/service-validation.log"
log.parent.mkdir(parents=True, exist_ok=True)
with log.open("w", encoding="utf-8") as output:
    process = subprocess.Popen(
        java_command("serve", str(args.port)),
        cwd=ROOT,
        stdout=output,
        stderr=subprocess.STDOUT,
    )
    try:
        for _ in range(100):
            if process.poll() is not None:
                raise RuntimeError(f"Server exited before readiness; see {log}")
            try:
                with urllib.request.urlopen(
                    f"http://127.0.0.1:{args.port}/api/meta", timeout=1
                ) as response:
                    if response.status == 200:
                        break
            except (urllib.error.URLError, TimeoutError):
                time.sleep(0.2)
        else:
            raise TimeoutError("Server readiness timeout")
        subprocess.run(
            [sys.executable, "scripts/validate_http.py", "--port", str(args.port)],
            cwd=ROOT,
            check=True,
        )
        command = [
            sys.executable,
            "scripts/validate_browser.py",
            "--port",
            str(args.port),
        ]
        if args.capture:
            command.append("--capture")
        subprocess.run(command, cwd=ROOT, check=True)
    finally:
        process.terminate()
        try:
            process.wait(timeout=10)
        except subprocess.TimeoutExpired:
            process.kill()
            process.wait(timeout=10)
print("Owned validation server stopped")
