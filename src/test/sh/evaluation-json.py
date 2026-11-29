"""Check the packaged evaluation CLI against the shipped examples."""
import json
import subprocess
import sys

command = [sys.argv[1], "-jar", sys.argv[2], "evaluate", "--format", "json"]
events = ["--events", "examples/chronological-plays.tsv", "--cutoff"]


def report(*args):
    return json.loads(subprocess.check_output(command + ["--limit", "3", *args]))


assert report() == {
    "mode": "aggregate", "limit": 3, "eligibleListeners": 6,
    "personalized": {"hitRate": 0.5, "mrr": 0.25},
    "popularity": {"hitRate": 4/6, "mrr": 7/12},
}
chronological = report(*events, "2026-01-01T00:00:00Z")
assert chronological == {
    "cutoff": "2026-01-01T00:00:00Z",
    "mode": "chronological", "limit": 3, "eligibleListeners": 1,
    "personalized": {"hitRate": 1, "mrr": 1},
    "popularity": {"hitRate": 1, "mrr": 1/3},
    "missingTraining": 1, "missingDiscovery": 1,
}
assert report(*events, "2025-12-31T19:00:00-05:00") == chronological
earlier = "2025-12-31T23:59:59.999999999Z"
assert report(*events, earlier) == dict(chronological, cutoff=earlier)

empty = report(*events, "2000-01-01T00:00:00Z")
assert empty["cutoff"] == "2000-01-01T00:00:00Z"
assert empty["eligibleListeners"] == 0
assert empty["personalized"] == empty["popularity"] == {"hitRate": None, "mrr": None}
invalid = subprocess.run(command + ["--format", "xml"], capture_output=True)
assert invalid.returncode == 2 and invalid.stderr and not invalid.stdout
