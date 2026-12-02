"""Exercise packaged feedback updates with a small heap and repeated exclusions."""
from pathlib import Path
import subprocess
import sys
import tempfile

with tempfile.TemporaryDirectory() as directory:
    path = Path(directory) / "feedback.tsv"
    header = b"user_id\ttrack_id\n"
    first = b"first\tt02\n"
    last = b"last\tt03\n"
    original = header + first + b"new\tt01\n" * 400_000 + last
    path.write_bytes(original)
    command = [sys.argv[1], "-Xmx32m", "-jar", sys.argv[2]]

    def update(action, listener, track):
        return subprocess.run(command + [action, listener, track, "--feedback", path],
                              capture_output=True, text=True, timeout=30)

    inode = path.stat().st_ino
    for args in [("hide", "new", "t01"), ("unhide", "missing", "t01")]:
        result = update(*args)
        assert result.returncode == 0, result.stderr
        assert path.read_bytes() == original and path.stat().st_ino == inode

    invalid = original + b"other\tunknown\n"
    path.write_bytes(invalid)
    result = update("hide", "new", "t01")
    assert result.returncode == 1 and f"{path}:400004:" in result.stderr, result.stderr
    assert path.read_bytes() == invalid and not list(path.parent.glob(".feedback-*.tmp"))

    path.write_bytes(original)
    result = update("hide", "extra", "t04")
    assert result.returncode == 0, result.stderr
    assert path.read_bytes() == original + b"extra\tt04\n"
    result = update("unhide", "new", "t01")
    assert result.returncode == 0, result.stderr
    assert path.read_bytes() == header + first + last + b"extra\tt04\n"
