import hashlib
from pathlib import Path
import sys
import pytest

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "scripts"))
import run


def test_running_server_artifact_survives_repackaging(tmp_path, monkeypatch):
    jar = tmp_path / "target/application.jar"
    jar.parent.mkdir()
    jar.write_bytes(b"first immutable application bytes")
    monkeypatch.setattr(run, "ROOT", tmp_path)
    monkeypatch.setattr(run, "JAR", jar)
    command = run.java_command("serve", "8841")
    active_jar = Path(command[command.index("-jar") + 1])
    jar.write_bytes(b"second rebuilt application bytes")
    assert active_jar.read_bytes() == b"first immutable application bytes"
    next_command = run.java_command("serve", "8841")
    next_jar = Path(next_command[next_command.index("-jar") + 1])
    assert next_jar != active_jar
    assert next_jar.read_bytes() == jar.read_bytes()


def test_corrupt_server_cache_does_not_launch(tmp_path, monkeypatch):
    jar = tmp_path / "app.jar"
    jar.write_bytes(b"trusted build bytes")
    monkeypatch.setattr(run, "ROOT", tmp_path)
    monkeypatch.setattr(run, "JAR", jar)
    command = run.java_command("serve", "8841")
    cached = Path(command[command.index("-jar") + 1])
    cached.write_bytes(b"corruption")
    with pytest.raises(ValueError, match="corrupt"):
        run.java_command("serve", "8841")
