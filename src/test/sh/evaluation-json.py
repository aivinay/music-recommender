"""Check the packaged evaluation CLI against the shipped examples."""
import hashlib
import json
from pathlib import Path
import subprocess
import sys
import tempfile

evaluate = [sys.argv[1], "-jar", sys.argv[2], "evaluate"]
command = evaluate + ["--format", "json"]
events = ["--events", "examples/chronological-plays.tsv", "--cutoff"]


file_api = [sys.argv[1], "-Xmx32m", "-cp", sys.argv[2], "src/test/java/client/FileDiscovery.java",
            "examples/tracks.tsv"]


def report(*args):
    return json.loads(subprocess.check_output(command + ["--limit", "3", *args]))


assert report() == {
    "mode": "aggregate", "limit": 3, "eligibleListeners": 6, "insufficientHistory": 0,
    "personalized": {"hitRate": 0.5, "mrr": 0.25},
    "popularity": {"hitRate": 4/6, "mrr": 7/12},
}
with tempfile.TemporaryDirectory() as directory:
    path = Path(directory) / "history.tsv"
    for rows, eligible, skipped in [
        ("solo\tt01\t9\nregular\tt01\t1\nregular\tt02\t1\n", 1, 1),
        ("solo\tt01\t9\nother\tt01\t3\n", 0, 2),
        ("", 0, 0),
    ]:
        path.write_text("user_id\ttrack_id\tplays\n" + rows)
        aggregate = report("--listens", str(path))
        assert (aggregate["eligibleListeners"], aggregate["insufficientHistory"]) == (eligible, skipped)
        capped = report("--listens", str(path), "--max-per-artist", "1")
        counts = subprocess.check_output(
            [sys.argv[1], "-cp", sys.argv[2], "src/test/java/client/AggregateCohorts.java",
             "examples/tracks.tsv", path], text=True).splitlines()
        assert counts == [f"{r['eligibleListeners']} {r['insufficientHistory']}" for r in (aggregate, capped)]
        if eligible == 0:
            assert aggregate["personalized"] == aggregate["popularity"] == {"hitRate": None, "mrr": None}
        text = subprocess.check_output(evaluate + ["--listens", str(path)], text=True)
        assert f"Skipped with insufficient history: {skipped}" in text.splitlines()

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

# A future play can arrive before the training row that disqualifies it as a discovery.
with tempfile.TemporaryDirectory() as directory:
    path = Path(directory) / "unordered.tsv"
    cutoff = "2026-01-01T00:00:00Z"
    rows = [
        "maya\tt01\t2026-01-01T00:00:00Z",
        "maya\tt14\t2026-01-01T00:00:00Z",
        "maya\tt03\t2026-01-01T00:01:00Z",
        "maya\tt03\t2026-01-01T00:00:00Z",
        "lee\tt04\t2026-01-01T00:02:00Z",
        "newcomer\tt06\t2026-01-01T00:01:00Z",
        "lee\tt04\t2025-12-31T23:58:00Z",
        "maya\tt01\t2025-12-31T23:59:00Z",
        "maya\tt01\t2025-12-31T23:59:00Z",
    ]
    args = ["--events", str(path), "--cutoff", cutoff]
    for order in (rows, reversed(rows)):
        path.write_text("user_id\ttrack_id\tplayed_at\n" + "\n".join(order) + "\n")
        assert report(*args) == chronological

    with path.open("a") as stream:
        stream.write("maya\tt01\tinvalid-time\n")
    failed = subprocess.run(command + args, capture_output=True, text=True)
    assert failed.returncode == 1 and not failed.stdout
    assert f"{path}:{len(rows) + 2}:" in failed.stderr and "invalid-time" in failed.stderr

    failed = subprocess.run(file_api + [path, cutoff], capture_output=True, text=True)
    assert failed.returncode != 0 and f"{path}:{len(rows) + 2}:" in failed.stderr and "invalid-time" in failed.stderr

# Repeated rows for one listener/track pair must fit in a small heap.
with tempfile.TemporaryDirectory() as directory:
    path = Path(directory) / "repeated.tsv"
    with path.open("w") as stream:
        stream.write("user_id\ttrack_id\tplayed_at\n")
        for _ in range(40):
            stream.write("maya\tt01\t2026-01-01T00:00:00Z\n" * 10_000)
    small_heap = [command[0], "-Xmx32m", *command[1:], "--events", str(path),
                  "--cutoff", "2026-01-02T00:00:00Z"]
    repeated = json.loads(subprocess.check_output(small_heap))
    assert (repeated["eligibleListeners"], repeated["missingTraining"], repeated["missingDiscovery"]) == (0, 0, 1)
    assert subprocess.check_output(file_api + [path, "2026-01-02T00:00:00Z"], text=True).strip() == "0 0 1"

with tempfile.TemporaryDirectory() as directory:
    path = Path(directory) / "events.tsv"
    original = Path("examples/chronological-plays.tsv").read_bytes()
    path.write_bytes(original)
    digest = hashlib.sha256(original).hexdigest()
    args = ["--events", str(path), "--cutoff", "2026-01-01T00:00:00Z", "--limit", "3"]
    pin = ["--expect-events-sha256", digest]
    for fmt in ("text", "json"):
        cli = evaluate + args + ["--format", fmt]
        assert subprocess.check_output(cli + pin, timeout=10) == subprocess.check_output(cli, timeout=10)
    changed = original.replace(b"maya\tt03", b"maya\tt01")
    path.write_bytes(changed)
    actual = hashlib.sha256(changed).hexdigest()
    mismatch = subprocess.run(command + args + pin, capture_output=True, text=True, timeout=10)
    assert mismatch.returncode == 1 and not mismatch.stdout, mismatch
    assert all(value in mismatch.stderr for value in (str(path), digest, actual)), mismatch.stderr
    approved = json.loads(subprocess.check_output(command + args + ["--expect-events-sha256", actual], timeout=10))
    assert approved["personalized"]["mrr"] == 0.5, approved
    for invalid in (pin, ["--events", str(path), *pin], args + ["--expect-events-sha256", "bad"]):
        result = subprocess.run(evaluate + invalid, capture_output=True, timeout=10)
        assert result.returncode == 2 and not result.stdout, result

with tempfile.TemporaryDirectory() as directory:
    catalog = Path(directory) / "tracks.tsv"
    original = Path("examples/tracks.tsv").read_bytes()
    catalog.write_bytes(original)
    digest = hashlib.sha256(original).hexdigest()
    catalog_pin = ["--tracks", str(catalog), "--expect-tracks-sha256", digest]
    event_file = Path("examples/chronological-plays.tsv")
    event_args = ["--events", str(event_file), "--cutoff", "2026-01-01T00:00:00Z"]
    event_pin = ["--expect-events-sha256", hashlib.sha256(event_file.read_bytes()).hexdigest()]
    assert report(*catalog_pin) == report()
    assert report(*catalog_pin, *event_args) == chronological
    assert report(*catalog_pin, *event_args, *event_pin) == chronological

    changed = original.replace(b"Last Train in Violet\tCopper Meridian\tBreakbeat",
                               b"Last Train in Violet\tOther Artist\tAmbient")
    catalog.write_bytes(changed)
    actual = hashlib.sha256(changed).hexdigest()
    assert actual != digest
    for event_path in (event_file, Path(directory) / "missing-events.tsv"):
        args = ["--events", str(event_path), "--cutoff", "2026-01-01T00:00:00Z"]
        mismatch = subprocess.run(command + catalog_pin + args + event_pin, capture_output=True, text=True, timeout=10)
        assert mismatch.returncode == 1 and not mismatch.stdout, mismatch
        assert all(value in mismatch.stderr for value in (str(catalog), digest, actual)), mismatch.stderr

with tempfile.TemporaryDirectory() as directory:
    history = Path(directory) / "history.tsv"
    original = Path("examples/listens.tsv").read_bytes()
    history.write_bytes(original)
    expected = hashlib.sha256(original).hexdigest()
    pin = ["--listens", str(history), "--expect-history-sha256", expected]
    catalog_digest = hashlib.sha256(Path("examples/tracks.tsv").read_bytes()).hexdigest()
    baseline = report()
    assert report(*pin) == baseline
    assert report(*pin, "--expect-tracks-sha256", catalog_digest) == baseline

    changed = original.replace(b"maya\tt02\t8", b"maya\tt03\t8")
    history.write_bytes(changed)
    actual = hashlib.sha256(changed).hexdigest()
    assert actual != expected
    mismatch = subprocess.run(command + pin, capture_output=True, text=True, timeout=10)
    assert mismatch.returncode == 1 and not mismatch.stdout, mismatch
    assert all(value in mismatch.stderr for value in (str(history), expected, actual)), mismatch.stderr
    for invalid in (["--expect-history-sha256", "bad"],
                    ["--expect-history-sha256", expected, "--events", "missing.tsv", "--cutoff", "2026-01-01T00:00:00Z"]):
        result = subprocess.run(command + invalid, capture_output=True, text=True, timeout=10)
        assert result.returncode == 2 and not result.stdout and "--expect-history-sha256" in result.stderr, result

# The two highest-ranked unheard tracks share an artist (with different casing).
# With a cap of one, the held-out track moves into the second slot in both models.
with tempfile.TemporaryDirectory() as directory:
    tracks = Path(directory) / "tracks.tsv"
    history = Path(directory) / "history.tsv"
    plays = Path(directory) / "events.tsv"
    tracks.write_text("id\ttitle\tartist\tgenre\na\tA\tBand\tG\nb\tB\tBAND\tG\n"
                      "c\tC\tOther\tG\nx\tX\tTraining\tG\n")
    history.write_text("user_id\ttrack_id\tplays\nmaya\tx\t1\nmaya\tc\t1\n")
    cutoff = "2026-01-01T00:00:00Z"
    plays.write_text(f"user_id\ttrack_id\tplayed_at\nmaya\tc\t{cutoff}\n"
                     "maya\tx\t2025-12-31T00:00:00Z\nmaya\tx\t2025-12-31T00:00:00Z\n")
    for split in (["--listens", history], ["--events", plays, "--cutoff", cutoff]):
        args = evaluate + ["--tracks", tracks, "--limit", "2", *split]
        plain = json.loads(subprocess.check_output(args + ["--format", "json"]))
        capped = args + ["--max-per-artist", "1"]
        result = json.loads(subprocess.check_output(capped + ["--format", "json"]))
        assert "maxPerArtist" not in plain and result["maxPerArtist"] == 1
        for model in ("personalized", "popularity"):
            assert plain[model] == {"hitRate": 0, "mrr": 0}, plain
            assert result[model] == {"hitRate": 1, "mrr": 0.5}, result
        assert "Max per artist: 1" in subprocess.check_output(capped, text=True).splitlines()
        for bad_cap in ("0", "-1", "many"):
            invalid = subprocess.run(args + ["--max-per-artist", bad_cap], capture_output=True)
            assert invalid.returncode == 2 and not invalid.stdout and b"--max-per-artist" in invalid.stderr

    subprocess.run([sys.argv[1], "-cp", sys.argv[2], "src/test/java/client/CappedEvaluation.java",
                    tracks, history, plays, cutoff], check=True)
