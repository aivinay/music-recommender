"""Run dataset preflight through the packaged CLI."""
from pathlib import Path
import hashlib
import json
import subprocess
import sys
import tempfile

command = [sys.argv[1], "-jar", str(Path(sys.argv[2]).resolve()), "validate"]


def validate(*args):
    return subprocess.run(command + list(args), capture_output=True, text=True, timeout=10)


def summary(*args):
    result = validate(*args, "--format", "json")
    assert result.returncode == 0 and not result.stderr, result.stderr
    return json.loads(result.stdout)


for action, diagnostic in (("validate", "requires --events"), ("evaluate", "requires validate")):
    invalid = subprocess.run([*command[:-1], action, "--event-listeners"], capture_output=True, text=True, timeout=10)
    assert invalid.returncode == 2 and not invalid.stdout and diagnostic in invalid.stderr, invalid

demo = validate()
assert validate("--format", "text").stdout == demo.stdout
assert summary() == {"tracks": 14, "listeningRows": 24}
assert demo.returncode == 0 and demo.stdout.strip() == "Valid dataset: 14 tracks, 24 listening rows."
events_demo = validate("--events", "examples/chronological-plays.tsv")
assert events_demo.returncode == 0 and events_demo.stdout.splitlines() == [
    "Valid event dataset (tracks=14, events=6).",
    "UTC event range: 2025-12-31T23:58:00Z to 2026-01-01T00:02:00Z",
]
demo_coverage = summary("--events", "examples/chronological-plays.tsv", "--catalog-coverage")
assert (demo_coverage["tracks"], demo_coverage["events"], demo_coverage["tracksWithEvents"]) == (14, 6, 5)
with tempfile.TemporaryDirectory() as directory:
    history = Path(directory) / "encoding.tsv"
    header_bytes = b"\xef\xbb\xbfuser_id\ttrack_id\tplays\r\n"
    # U+10000 starts with D800 in UTF-16. Both it and a literal U+FFFD are valid text.
    valid_row = "\U00010000\ufffd\tt03\t1\r\n".encode()
    history.write_bytes(header_bytes + valid_row)
    pin = hashlib.sha256(history.read_bytes()).hexdigest()
    assert summary("--listens", history, "--expect-history-sha256", pin)["listeningRows"] == 1
    for contents, line in [(b"\xff" + header_bytes, 1),
                           (header_bytes + valid_row + b"bad\xff\tt04\t1\r\n", 3),
                           (header_bytes + valid_row + b"x" * 16384 + b"\xe2", 3)]:
        history.write_bytes(contents)
        result = validate("--listens", history, "--format", "json")
        assert result.returncode == 1 and not result.stdout, result
        assert f"{history}:{line}: Expected UTF-8 text" in result.stderr, result.stderr

    feedback = Path(directory) / "restricted feedback.tsv"
    feedback.write_text("user_id\ttrack_id\nmaya\tt03\n")
    feedback.chmod(0)
    try:
        # A privileged account may still be able to open a mode-000 file.
        try:
            feedback.read_bytes()
        except PermissionError:
            denied = validate("--feedback", feedback, "--format", "json")
            assert denied.returncode == 1 and not denied.stdout, denied
            assert f"{feedback}: access denied" in denied.stderr, denied.stderr
        else:
            assert summary("--feedback", feedback, "--feedback-count")["feedbackRows"] == 1
    finally:
        feedback.chmod(0o600)
    assert summary("--feedback", feedback, "--feedback-count")["feedbackRows"] == 1

    for option in ("--tracks", "--listens", "--events", "--feedback"):
        missing = Path(directory) / "not yet created.tsv"
        result = validate(option, missing, "--format", "json")
        assert result.returncode == 1 and not result.stdout, result
        assert f"{missing}: file not found" in result.stderr, result.stderr
        assert not missing.exists()

        empty = validate(option, "", "--format", "json")
        assert empty.returncode == 2 and not empty.stdout, empty
        assert f"{option} requires a nonempty file path" in empty.stderr, empty.stderr

        result = validate(option, directory, "--format", "json")
        assert result.returncode == 1 and not result.stdout, result
        assert f"{directory}: expected a TSV file, found a directory" in result.stderr, result.stderr

    catalog = Path(directory) / "track catalog.tsv "
    events = Path(directory) / "events.tsv"
    catalog.write_text("id\ttitle\tartist\tgenre\nx\tTitle\tArtist\tGenre\n")
    header = "user_id\ttrack_id\tplayed_at\n"
    events.write_text(header + "maya\tx\t2026-01-01T00:00:00Z\n")
    valid = validate("--tracks", catalog, "--events", events)
    assert valid.returncode == 0 and valid.stdout.splitlines() == [
        "Valid event dataset (tracks=1, events=1).",
        "UTC event range: 2026-01-01T00:00:00Z to 2026-01-01T00:00:00Z",
    ]
    events.write_text(header + "maya\tx\t2025-12-31T20:00:00-05:00\nmaya\tx\t2026-01-01T02:00:00+03:00\n")
    mixed = validate("--tracks", catalog, "--events", events)
    assert mixed.returncode == 0 and mixed.stdout.splitlines()[-1] == (
        "UTC event range: 2025-12-31T23:00:00Z to 2026-01-01T01:00:00Z")
    assert summary("--tracks", catalog, "--events", events) == {
        "tracks": 1, "events": 2, "earliestUtc": "2025-12-31T23:00:00Z", "latestUtc": "2026-01-01T01:00:00Z",
    }
    assert summary("--tracks", catalog, "--events", events, "--catalog-coverage")["tracksWithEvents"] == 1
    events.write_text(header)
    assert summary("--tracks", catalog, "--events", events, "--catalog-coverage")["tracksWithEvents"] == 0
    assert summary("--tracks", catalog, "--events", events, "--event-listeners")["eventListeners"] == 0
    empty_coverage = validate("--tracks", catalog, "--events", events, "--catalog-coverage")
    assert empty_coverage.returncode == 0 and empty_coverage.stdout.splitlines()[-1] == "Catalog tracks with events: 0"
    assert summary("--tracks", catalog, "--events", events) == {
        "tracks": 1, "events": 0, "earliestUtc": None, "latestUtc": None,
    }
    empty = validate("--tracks", catalog, "--events", events)
    assert empty.returncode == 0 and empty.stdout.splitlines() == [
        "Valid event dataset (tracks=1, events=0).", "UTC event range: empty",
    ]
    for row, diagnostic in [("maya\tmissing\t2026-01-01T00:00:00Z", "Unknown track ID"),
                            ("maya\tx\tyesterday", "ISO-8601")]:
        events.write_text(header + row + "\n")
        invalid = validate("--tracks", catalog, "--events", events)
        assert invalid.returncode == 1 and not invalid.stdout
        assert f"{events}:2:" in invalid.stderr and diagnostic in invalid.stderr
    events.write_text(header + "maya\tx\t2026-01-01T00:00:00Z\n" * 1000 + "maya\tx\tyesterday\n")
    late = validate("--tracks", catalog, "--events", events, "--catalog-coverage", "--format", "json")
    assert late.returncode == 1 and not late.stdout
    assert f"{events}:1002:" in late.stderr and "ISO-8601" in late.stderr
    for option, value in [("--listens", "missing"), ("--feedback", "missing"), ("--cutoff", "2026-01-01T00:00:00Z")]:
        conflict = validate("--events", "missing-events", option, value)
        assert conflict.returncode == 2 and not conflict.stdout and option in conflict.stderr

    history = Path(directory) / "history.tsv"
    for track_ids, count in [([], 0), (["t01", "t01"], 1), (["t01", "t02"], 2)]:
        history.write_text("user_id\ttrack_id\tplays\n" + "".join(
            f"u{i}\t{track}\t1\n" for i, track in enumerate(track_ids)))
        assert summary("--catalog-coverage", "--listens", history) == {
            "tracks": 14, "listeningRows": len(track_ids), "tracksWithHistory": count,
        }
        result = validate("--listens", history, "--catalog-coverage")
        assert result.returncode == 0 and result.stdout.splitlines()[-1] == f"Catalog tracks with history: {count}"

    for counts, total in [([], 0), ([1, 1, 1], 3), ([2147483647, 1, 1], 2147483649)]:
        history.write_text("user_id\ttrack_id\tplays\n" + "".join(
            f"u{i}\tt01\t{plays}\n" for i, plays in enumerate(counts)))
        args = ("--listens", history, "--total-plays")
        assert summary(*args) == {"tracks": 14, "listeningRows": len(counts), "totalPlays": total}
        assert validate(*args).stdout.splitlines()[-1] == f"Total plays: {total}"
    assert validate("--events", events, "--total-plays").returncode == 2

    for rows, line, diagnostic in [
        ("new\tunknown\t1\n", 2, "Unknown track ID 'unknown'"),
        ("new\tt01\t1\nnew\tt01\t2\n", 3, "Duplicate history for user 'new' and track 't01'"),
    ]:
        history.write_text("user_id\ttrack_id\tplays\n" + rows + "new\tt02\tbad\n")
        invalid = validate("--listens", history, "--total-plays", "--format", "json")
        assert invalid.returncode == 1 and not invalid.stdout
        assert f"{history}:{line}: {diagnostic}" in invalid.stderr, invalid.stderr

    feedback = Path(directory) / "feedback.tsv"
    feedback.write_text("user_id\ttrack_id\nfeedback-only\tt01\n")
    for rows, count in [("", 0), ("maya\tt01\t1\nmaya\tt02\t1\ntheo\tt01\t2\n", 2)]:
        history.write_text("user_id\ttrack_id\tplays\n" + rows)
        args = ("--listens", history, "--history-listeners", "--feedback", feedback)
        assert summary(*args)["historyListeners"] == count
        assert validate(*args).stdout.splitlines()[-1] == f"History listeners: {count}"
    assert validate("--events", events, "--history-listeners").returncode == 2
    for count in (0, 2):
        feedback.write_text("user_id\ttrack_id\n" + "maya\tt01\n" * count)
        args = ("--feedback", feedback, "--feedback-count")
        assert summary(*args) == {"tracks": 14, "listeningRows": 24, "feedbackRows": count}
        report = validate(*args)
        assert report.returncode == 0 and report.stdout.splitlines()[-1] == f"Feedback rows: {count}"
    for content, rows, exclusions in [("", 0, 0), ("maya\tt01\n" * 2 + "theo\tt01\n", 3, 2)]:
        feedback.write_text("user_id\ttrack_id\n" + content)
        args = ("--feedback", feedback, "--feedback-exclusions")
        assert summary(*args) == {"tracks": 14, "listeningRows": 24, "feedbackExclusions": exclusions}
        both = summary(*args, "--feedback-count")
        assert (both["feedbackRows"], both["feedbackExclusions"]) == (rows, exclusions)
        assert f"Feedback exclusions: {exclusions}" in validate(*args).stdout.splitlines()
    for content, listeners, rows, pairs in [
        ("", 0, 0, 0),
        ("maya\tt03\nmaya\tt04\n", 1, 2, 2),
        ("maya\tt03\ntheo\tt04\n", 2, 2, 2),
        ("maya\tt03\nmaya\tt03\n", 1, 2, 1),
    ]:
        feedback.write_text("user_id\ttrack_id\n" + content)
        args = ("--feedback", feedback, "--feedback-listeners")
        expected = {"tracks": 14, "listeningRows": 24, "feedbackListeners": listeners}
        assert summary(*args) == expected
        assert validate(*args).stdout.splitlines()[-1] == f"Feedback listeners: {listeners}"
        assert summary(*args, "--feedback-count", "--feedback-exclusions") == dict(
            expected, feedbackRows=rows, feedbackExclusions=pairs)
    assert validate("--feedback-listeners").returncode == 2
    assert validate("--feedback-exclusions").returncode == 2
    assert validate("--feedback-count").returncode == 2
    history.write_text("user_id\ttrack_id\tplays\nmaya\tmissing\t1\n")
    feedback.write_text("user_id\ttrack_id\nmaya\tt01\n")
    assert validate("--feedback", feedback).returncode == 0
    feedback.write_text("user_id\ttrack_id\nmaya\tmissing\n")
    invalid = validate("--feedback", feedback, "--feedback-count", "--format", "json")
    assert invalid.returncode == 1 and not invalid.stdout and f"{feedback}:2:" in invalid.stderr
    for option, path in [("--listens", history), ("--feedback", feedback)]:
        original = path.read_bytes()
        invalid = validate(option, path)
        assert invalid.returncode == 1 and not invalid.stdout
        assert f"{path}:2:" in invalid.stderr and "missing" in invalid.stderr
        assert path.read_bytes() == original

    with history.open("w") as file:
        file.write("user_id\ttrack_id\tplays\n")
        file.writelines(f"u{i}\tt01\t1\n" for i in range(180_000))
    small_heap = [sys.argv[1], "-Xmx32m", *command[1:], "--listens", history, "--format", "json"]
    valid = subprocess.run(small_heap, capture_output=True, text=True, timeout=30)
    assert valid.returncode == 0 and not valid.stderr, valid.stderr
    assert json.loads(valid.stdout) == {"tracks": 14, "listeningRows": 180_000}
    with history.open("a") as file:
        file.write("u0\tt01\t2\n")
    duplicate = subprocess.run(small_heap, capture_output=True, text=True, timeout=30)
    assert duplicate.returncode == 1 and not duplicate.stdout
    assert f"{history}:180002: Duplicate history for user 'u0' and track 't01'" in duplicate.stderr

    feedback.write_text("user_id\ttrack_id\n" + "new\tt01\n" * 400_000)
    def with_feedback(*args):
        return subprocess.run([sys.argv[1], "-Xmx32m", "-jar", sys.argv[2], *args, "--feedback", feedback],
                              capture_output=True, text=True, timeout=30)

    result = with_feedback("validate", "--format", "json")
    assert result.returncode == 0, result.stderr
    assert json.loads(result.stdout) == {"tracks": 14, "listeningRows": 24}
    result = with_feedback("validate", "--feedback-count", "--format", "json")
    assert result.returncode == 0 and json.loads(result.stdout)["feedbackRows"] == 400_000
    for listener in ["new", "other"]:
        result = with_feedback("recommend", listener, "--limit", "14")
        assert result.returncode == 0, result.stderr
        ids = [line.split("\t")[1] for line in result.stdout.splitlines()[1:]]
        assert len(ids) == (13 if listener == "new" else 14)
        assert ("t01" in ids) == (listener == "other")

    with feedback.open("a") as file:
        file.write("other\tmissing\n")
    result = with_feedback("recommend", "new")
    assert result.returncode == 1 and not result.stdout
    assert f"{feedback}:400002:" in result.stderr and "Unknown track ID" in result.stderr

for args in [("--port", "0"), ("--limit", "1"), ("--tracks", "one", "--tracks", "two")]:
    assert validate(*args).returncode == 2

with tempfile.TemporaryDirectory() as directory:
    feedback = Path(directory) / "feedback.tsv"
    feedback.write_bytes(b"user_id\ttrack_id\r\nmaya\tt03\r\n")
    inputs = {"tracks": Path("examples/tracks.tsv"), "history": Path("examples/listens.tsv"), "feedback": feedback}
    args = ["--feedback", feedback, "--feedback-exclusions", "--format", "json"]
    baseline = validate(*args)
    assert baseline.returncode == 0
    pins = []
    for name, path in inputs.items():
        option = f"--expect-{name}-sha256"
        digest = hashlib.sha256(path.read_bytes()).hexdigest()
        pins.extend([option, digest])
        match = validate(*args, option, digest.upper())
        assert match.returncode == 0 and match.stdout == baseline.stdout, match
        mismatch = validate(*args, option, "0" * 64)
        assert mismatch.returncode == 1 and not mismatch.stdout, mismatch
        assert all(value in mismatch.stderr for value in (str(path), digest, "0" * 64)), mismatch.stderr
    combined = validate(*args, *pins)
    assert combined.returncode == 0 and combined.stdout == baseline.stdout, combined
    event_args = ["--events", "examples/chronological-plays.tsv"]
    pinned_events = validate(*event_args, *pins[:2])
    assert pinned_events.returncode == 0 and pinned_events.stdout == events_demo.stdout
    for invalid_args in ([*event_args, "--expect-history-sha256", "0" * 64],
                         [*event_args, "--feedback", feedback, "--expect-feedback-sha256", "0" * 64],
                         ["--expect-feedback-sha256", "0" * 64], ["--expect-tracks-sha256", "bad"]):
        invalid = validate(*invalid_args)
        assert invalid.returncode == 2 and not invalid.stdout, invalid

with tempfile.TemporaryDirectory() as directory:
    events = Path(directory) / "events.tsv"
    original = Path("examples/chronological-plays.tsv").read_bytes()
    events.write_bytes(original)
    digest = hashlib.sha256(original).hexdigest()
    pin = ["--expect-events-sha256", digest.upper()]
    counted = ["--events", events, "--event-listeners", "--catalog-coverage", *pin]
    counts = summary(*counted)
    assert (counts["eventListeners"], counts["tracksWithEvents"], counts["events"]) == (3, 5, 6)
    assert "Event listeners: 3" in validate(*counted).stdout.splitlines()
    for fmt in ("json", "text"):
        args = ["--events", events, "--format", fmt]
        baseline = validate(*args)
        pinned = validate(*args, *pin)
        assert baseline.returncode == pinned.returncode == 0 and baseline.stdout == pinned.stdout, pinned
    events.write_bytes(original.replace(b"maya\tt03", b"maya\tt01"))
    actual = hashlib.sha256(events.read_bytes()).hexdigest()
    mismatch = validate("--events", events, *pin, "--format", "json")
    assert mismatch.returncode == 1 and not mismatch.stdout, mismatch
    assert all(value in mismatch.stderr for value in (str(events), digest.upper(), actual)), mismatch.stderr
    for invalid_args in (pin, ["--events", events, "--expect-events-sha256", "bad"]):
        invalid = validate(*invalid_args)
        assert invalid.returncode == 2 and not invalid.stdout, invalid

with tempfile.TemporaryDirectory() as directory:
    catalog = Path(directory) / "large-catalog.tsv"
    history = Path(directory) / "listens.tsv"
    history.write_text("user_id\ttrack_id\tplays\n")
    with catalog.open("w", encoding="utf-8") as stream:
        stream.write("id\ttitle\tartist\tgenre\n")
        title = "x" * 1024
        for i in range(60_000):
            stream.write(f"{i}\t{title}\tartist\tgenre\n")
    events = Path(directory) / "events.tsv"
    events.write_text("user_id\ttrack_id\tplayed_at\n")
    for option, data, expected in [
        ("--listens", history, {"tracks": 60_000, "listeningRows": 0}),
        ("--events", events, {"tracks": 60_000, "events": 0, "earliestUtc": None, "latestUtc": None}),
    ]:
        result = subprocess.run([command[0], "-Xmx48m", *command[1:], "--tracks", catalog,
                                 option, data, "--format", "json"], capture_output=True, text=True, timeout=60)
        assert result.returncode == 0 and not result.stderr, result.stderr
        assert json.loads(result.stdout) == expected

    feedback = Path(directory) / "feedback.tsv"
    feedback_header = b"user_id\ttrack_id\n"
    update_args = ["u", "59999", "--tracks", catalog, "--feedback", feedback]
    java = [command[0], "-Xmx48m", *command[1:-1]]
    for action, expected in [("hide", feedback_header + b"u\t59999\n"), ("unhide", feedback_header)]:
        result = subprocess.run([*java, action, *update_args], capture_output=True, text=True, timeout=60)
        assert result.returncode == 0, result.stderr
        assert feedback.read_bytes() == expected

    with catalog.open("a", encoding="utf-8") as stream:
        stream.write("59999\tDuplicate\tartist\tgenre\n")
    result = subprocess.run([*java, "hide", *update_args], capture_output=True, text=True, timeout=60)
    assert result.returncode == 1 and f"{catalog}:60002: Duplicate track ID" in result.stderr, result.stderr
    assert feedback.read_bytes() == feedback_header
