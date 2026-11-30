"""Run dataset preflight through the packaged CLI."""
from pathlib import Path
import subprocess
import sys
import tempfile

command = [sys.argv[1], "-jar", str(Path(sys.argv[2]).resolve()), "validate"]


def validate(*args):
    return subprocess.run(command + list(args), capture_output=True, text=True, timeout=10)


demo = validate()
assert demo.returncode == 0 and demo.stdout.strip() == "Valid dataset: 14 tracks, 24 listening rows."
with tempfile.TemporaryDirectory() as directory:
    history = Path(directory) / "history.tsv"
    feedback = Path(directory) / "feedback.tsv"
    history.write_text("user_id\ttrack_id\tplays\nmaya\tmissing\t1\n")
    feedback.write_text("user_id\ttrack_id\nmaya\tt01\n")
    assert validate("--feedback", feedback).returncode == 0
    feedback.write_text("user_id\ttrack_id\nmaya\tmissing\n")
    for option, path in [("--listens", history), ("--feedback", feedback)]:
        original = path.read_bytes()
        invalid = validate(option, path)
        assert invalid.returncode == 1 and not invalid.stdout
        assert f"{path}:2:" in invalid.stderr and "missing" in invalid.stderr
        assert path.read_bytes() == original

for args in [("--port", "0"), ("--limit", "1"), ("--tracks", "one", "--tracks", "two")]:
    assert validate(*args).returncode == 2
