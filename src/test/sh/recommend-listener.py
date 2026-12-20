"""Check listener argument handling in the packaged recommendation CLI."""
import hashlib
import json
from pathlib import Path
import tempfile
import subprocess
import sys

command = [sys.argv[1], "-jar", sys.argv[2], "recommend"]
for listener in ("maya", "new listener"):
    result = subprocess.run([*command, listener, "--limit", "3"], capture_output=True, text=True, timeout=10)
    assert result.returncode == 0 and result.stdout.startswith("rank\tid\t"), result.stderr

for options, diagnostic in [
    (["--limti"], "unknown option: --limti"),
    (["--limti", "3"], "unknown option: --limti"),
    (["--limit"], "missing value for --limit"),
]:
    result = subprocess.run([*command, "maya", *options], capture_output=True, text=True, timeout=10)
    assert result.returncode == 2 and not result.stdout, result
    assert result.stderr.strip() == f"Error: {diagnostic}", result.stderr

for delimiter in ("\t", "\r", "\n"):
    result = subprocess.run([*command, "ma" + delimiter + "ya"], capture_output=True, text=True, timeout=10)
    assert result.returncode == 2 and not result.stdout, result
    assert "User ID must not contain tabs or line breaks" in result.stderr, result.stderr

default = subprocess.check_output([*command, "maya"])
assert subprocess.check_output([*command, "maya", "--format", "text"]) == default

with tempfile.TemporaryDirectory() as directory:
    catalog = Path(directory) / "tracks.tsv"
    listens = Path(directory) / "listens.tsv"
    feedback = Path(directory) / "feedback.tsv"
    for action in ("hide", "unhide"):
        for invalid_id in ("--listener=", " maya", "maya ", "ma\tya", "ma\rya", "ma\nya"):
            result = subprocess.run([*command[:-1], action, invalid_id, "x", "--tracks", catalog,
                                     "--feedback", feedback], capture_output=True, text=True, timeout=10)
            assert result.returncode == 2 and not result.stdout and "User ID" in result.stderr, result
        for track in ("", "  ", "--track=", "--track=  "):
            result = subprocess.run([*command[:-1], action, "maya", track, "--tracks", catalog,
                                     "--feedback", feedback], capture_output=True, text=True, timeout=10)
            assert result.returncode == 2 and not result.stdout, result
            assert result.stderr.strip() == "Error: Track ID must not be blank", result.stderr
    assert not list(Path(directory).iterdir())

    title = 'Café 東京 "Live" \\ Encore'
    catalog.write_text(f"id\ttitle\tartist\tgenre\nx\t{title}\tArtist\tJazz\n", encoding="utf-8")
    listens.write_text("user_id\ttrack_id\tplays\n")
    args = [*command, "new", "--format", "json", "--tracks", catalog, "--listens", listens]
    ranking = json.loads(subprocess.check_output(args))
    ascii_args = [args[0], "-Dfile.encoding=US-ASCII", "-Dstdout.encoding=US-ASCII", *args[1:]]
    redirected = subprocess.check_output(ascii_args, timeout=10).decode("utf-8")
    assert json.loads(redirected) == ranking
    pick, = ranking["recommendations"]
    assert pick["id"] == "x" and pick["title"] == title and isinstance(pick["score"], (float, int))
    feedback.write_text("user_id\ttrack_id\nnew\tx\n")
    assert json.loads(subprocess.check_output([*args, "--feedback", feedback])) == {"recommendations": []}
    lookup = [*args, "--feedback", feedback]
    baseline = subprocess.check_output(lookup, timeout=10)
    pins = []
    for name, path in (("tracks", catalog), ("history", listens), ("feedback", feedback)):
        flag = f"--expect-{name}-sha256"
        digest = hashlib.sha256(path.read_bytes()).hexdigest()
        pins.extend([flag, digest])
        assert subprocess.check_output([*lookup, flag, digest], timeout=10) == baseline
        mismatch = subprocess.run([*lookup, flag, "0" * 64], capture_output=True, text=True, timeout=10)
        assert mismatch.returncode == 1 and not mismatch.stdout, mismatch
        assert all(part in mismatch.stderr for part in (str(path), digest, "0" * 64)), mismatch.stderr
    assert subprocess.check_output([*lookup, *pins], timeout=10) == baseline
    with feedback.open("a") as stream:
        stream.write("other\tx\n")
    changed = subprocess.run([*lookup, *pins], capture_output=True, text=True, timeout=10)
    assert changed.returncode == 1 and not changed.stdout and str(feedback) in changed.stderr, changed
    missing_file = subprocess.run([*args, "--expect-feedback-sha256", "0" * 64],
                                  capture_output=True, text=True, timeout=10)
    assert missing_file.returncode == 2 and not missing_file.stdout and "requires --feedback" in missing_file.stderr

    invalid = subprocess.run([*args, "--seed-track", "absent"], capture_output=True)
    assert invalid.returncode == 2 and not invalid.stdout and b"absent" in invalid.stderr

    for listener in ("--maya", "--help"):
        listens.write_text(f"user_id\ttrack_id\tplays\n{listener}\tx\t1\n")
        lookup = [*command, f"--listener={listener}", "--limit", "1", "--format", "json",
                  "--tracks", catalog, "--listens", listens]
        assert json.loads(subprocess.check_output(lookup, timeout=10)) == {"recommendations": []}

    listens.write_text("user_id\ttrack_id\tplays\n")
    feedback.write_text("user_id\ttrack_id\n")
    options = ["--tracks", catalog, "--feedback", feedback]
    lookup = [*command, "--listener=--help", "--listens", listens, "--format", "json", *options]
    for track_id, track_arg in (("x", "x"), ("--help", "--track=--help")):
        catalog.write_text(f"id\ttitle\tartist\tgenre\n{track_id}\tSong\tArtist\tJazz\n")
        original = json.loads(subprocess.check_output(lookup, timeout=10))
        assert [pick["id"] for pick in original["recommendations"]] == [track_id]
        for action in ("hide", "unhide"):
            for _ in range(2):
                subprocess.run([*command[:-1], action, "--listener=--help", track_arg, *options], check=True, timeout=10)
            hidden = action == "hide"
            assert feedback.read_text() == "user_id\ttrack_id\n" + (f"--help\t{track_id}\n" if hidden else "")
            assert json.loads(subprocess.check_output(lookup, timeout=10)) == (
                {"recommendations": []} if hidden else original)
            assert json.loads(subprocess.check_output([*args, "--feedback", feedback], timeout=10)) == original


    catalog.write_text("id\ttitle\tartist\tgenre\n--help\tFirst\tArtist\tJazz\nx\tSecond\tArtist\tJazz\ny\tThird\tArtist\tJazz\n")
    seeded = json.loads(subprocess.check_output([*args, "--seed-track=--help", "--seed-track", "x"], timeout=10))
    assert [pick["id"] for pick in seeded["recommendations"]] == ["y"]
    unknown = subprocess.run([*args, "--seed-track=--absent"], capture_output=True, timeout=10)
    assert unknown.returncode == 2 and b"Unknown seed track ID '--absent'" in unknown.stderr
    missing = subprocess.run([*args, "--seed-track", "--limit", "1"], capture_output=True, timeout=10)
    assert missing.returncode == 2 and b"missing value for --seed-track" in missing.stderr

assert "Usage:" in subprocess.check_output([*command, "--help"], text=True)
for invalid_args in ([], ["--maya"], ["--listener="]):
    result = subprocess.run([*command, *invalid_args], capture_output=True, timeout=10)
    assert result.returncode == 2 and not result.stdout, result
