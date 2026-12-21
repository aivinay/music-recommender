"""Verify packaged report encodings with redirected stdout."""
import json
from pathlib import Path
import subprocess
import sys
import tempfile

java, jar = sys.argv[1:]
events = ["--events", "examples/chronological-plays.tsv"]
cutoff = ["--cutoff", "2026-01-01T00:00:00Z"]
for args in (["validate"], ["validate", *events], ["evaluate"], ["evaluate", *events, *cutoff]):
    command = ["-jar", jar, *args, "--format", "json"]
    default = subprocess.check_output([java, *command], timeout=10)
    redirected = subprocess.check_output(
        [java, "-Dfile.encoding=UTF-16LE", "-Dstdout.encoding=UTF-16LE", *command], timeout=10)
    expected = json.loads(default.decode("utf-8"))
    assert isinstance(expected, dict) and json.loads(redirected.decode("utf-8")) == expected, args

for options in ([], [*events, *cutoff]):
    command = ["-jar", jar, "evaluate", "--limit", "12", *options]
    baseline = subprocess.check_output([java, "-Duser.language=en", "-Duser.country=US", *command], timeout=10)
    localized = subprocess.check_output([java, "-Duser.language=ar", "-Duser.country=EG", *command], timeout=10)
    assert b"model\thit_rate@12\tmrr@12" in baseline.splitlines()
    assert localized == baseline, localized

with tempfile.TemporaryDirectory() as directory:
    tracks = Path(directory) / "tracks.tsv"
    history = Path(directory) / "listens.tsv"
    tracks.write_text("id\ttitle\tartist\tgenre\né\tCafé\tÁgua\tJazz\nø\tOslo\tÅse\tPop\n", encoding="utf-8")
    history.write_text("user_id\ttrack_id\tplays\n", encoding="utf-8")
    command = ["-jar", jar, "recommend", "new", "--tracks", tracks, "--listens", history]
    baseline = subprocess.check_output([java, *command], timeout=10)
    rows = [row.split("\t") for row in baseline.decode("utf-8").splitlines()[1:]]
    assert [row[1:4] for row in rows] == [["é", "Café", "Água"], ["ø", "Oslo", "Åse"]]
    for options in ([], ["--format", "text"]):
        actual = subprocess.check_output(
            [java, "-Dfile.encoding=US-ASCII", "-Dstdout.encoding=US-ASCII", *command, *options], timeout=10)
        assert actual == baseline, actual.decode("utf-8")
