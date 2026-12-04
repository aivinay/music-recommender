"""Parse packaged JSON reports as UTF-8 even when stdout defaults to UTF-16LE."""
import json
import subprocess
import sys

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
