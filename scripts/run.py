"""Portable Java 21 entry point; bootstraps checksum-pinned Maven if absent."""

import argparse
import hashlib
import os
from pathlib import Path
import shutil
import subprocess
import urllib.request
import zipfile

from common import ROOT

MAVEN_VERSION = "3.9.11"
MAVEN_SHA512 = "03e2d65d4483a3396980629f260e25cac0d8b6f7f2791e4dc20bc83f9514db8d0f05b0479e699a5f34679250c49c8e52e961262ded468a20de0be254d8207076"
JAR = ROOT / "target/canada-vector-search-lab-1.0.0.jar"


def maven():
    installed = shutil.which("mvn")
    if installed:
        return installed
    executable = (
        ROOT
        / f".cache/apache-maven-{MAVEN_VERSION}/bin"
        / ("mvn.cmd" if os.name == "nt" else "mvn")
    )
    if not executable.exists():
        archive = ROOT / ".cache/maven.zip"
        archive.parent.mkdir(parents=True, exist_ok=True)
        url = f"https://repo.maven.apache.org/maven2/org/apache/maven/apache-maven/{MAVEN_VERSION}/apache-maven-{MAVEN_VERSION}-bin.zip"
        urllib.request.urlretrieve(url, archive)
        if hashlib.sha512(archive.read_bytes()).hexdigest() != MAVEN_SHA512:
            raise ValueError("Maven distribution checksum mismatch")
        with zipfile.ZipFile(archive) as bundle:
            for item in bundle.infolist():
                target = (archive.parent / item.filename).resolve()
                if not target.is_relative_to(archive.parent.resolve()):
                    raise ValueError("Archive path traversal")
            bundle.extractall(archive.parent)
        if os.name != "nt":
            executable.chmod(0o755)
    return str(executable)


def java_command(*args):
    artifact = JAR
    if args and args[0] == "serve":
        # A JVM lazily loads classes. Repackaging target/*.jar while it is serving
        # can invalidate its ZIP offsets. Serve an immutable content-addressed copy.
        content = JAR.read_bytes()
        artifact = (
            ROOT / "runtime/apps" / (hashlib.sha256(content).hexdigest() + ".jar")
        )
        artifact.parent.mkdir(parents=True, exist_ok=True)
        if not artifact.exists():
            artifact.write_bytes(content)
        if (
            hashlib.sha256(artifact.read_bytes()).hexdigest()
            != hashlib.sha256(content).hexdigest()
        ):
            raise ValueError("Immutable server application artifact is corrupt")
    return [
        "java",
        "--add-modules",
        "jdk.incubator.vector",
        "-XX:ActiveProcessorCount=4",
        "-Xmx1200m",
        "-jar",
        str(artifact),
        *args,
    ]


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument(
        "action",
        choices=[
            "package",
            "test",
            "build",
            "benchmark",
            "lifecycle",
            "inspect",
            "serve",
            "probe",
            "search",
        ],
    )
    parser.add_argument("--port", type=int, default=8841)
    parser.add_argument("--repeats", type=int, default=5)
    parser.add_argument("--vector-file")
    args = parser.parse_args()
    if args.action in ("package", "test"):
        subprocess.run([maven(), "-B", args.action], cwd=ROOT, check=True)
    else:
        if not JAR.exists():
            subprocess.run([maven(), "-B", "package"], cwd=ROOT, check=True)
        extra = (
            [str(args.port)]
            if args.action == "serve"
            else [str(args.repeats)]
            if args.action == "benchmark"
            else []
        )
        if args.action == "search":
            if not args.vector_file:
                parser.error("search requires --vector-file")
            extra = [args.vector_file]
        subprocess.run(java_command(args.action, *extra), cwd=ROOT, check=True)
