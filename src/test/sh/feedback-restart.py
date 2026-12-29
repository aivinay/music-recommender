"""Verify that a packaged server loads feedback and aggregate history changes on restart."""
from contextlib import contextmanager
from http.client import HTTPConnection
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile
import time

command = [sys.argv[1], "-jar", sys.argv[2]]


@contextmanager
def serve(log, *options, port=0):
    with log.open("w") as output:
        server = subprocess.Popen([*command, "serve", "--port", str(port), *options],
                                  stdout=output)
        try:
            deadline = time.monotonic() + 15
            while time.monotonic() < deadline:
                if server.poll() is not None:
                    raise AssertionError(f"Server exited during startup with status {server.returncode}")
                match = re.fullmatch(r"Listening on http://127\.0\.0\.1:(\d+)\n", log.read_text())
                if match:
                    break
                time.sleep(0.05)
            else:
                raise AssertionError(f"Timed out waiting for listening port: {log.read_text()!r}")
            yield int(match[1])
            if server.poll() is not None:
                raise AssertionError(f"Server exited before SIGTERM with status {server.returncode}")
            server.terminate()
            server.wait(timeout=3)
        finally:
            if server.poll() is None:
                server.kill()
                server.wait(timeout=5)


def get(port, path):
    conn = HTTPConnection("127.0.0.1", port, timeout=5)
    try:
        conn.request("GET", path)
        response = conn.getresponse()
        assert response.status == 200, (path, response.status)
        return response.read()
    finally:
        conn.close()


@contextmanager
def write_fifo_once(path, contents):
    os.mkfifo(path)
    # Open in the child so a server that never reads the pipe cannot block the test runner.
    writer = subprocess.Popen(["sh", "-c", 'printf %s "$2" > "$1"', "writer", path, contents])
    try:
        yield hashlib.sha256(contents).hexdigest()
        assert writer.wait(timeout=5) == 0, f"Failed to write {path}"
    finally:
        if writer.poll() is None:
            writer.kill()
            writer.wait(timeout=5)


def check_snapshot(port, track, exclusions):
    picks = json.loads(get(port, "/recommendations?user=maya&limit=1"))["recommendations"]
    assert [pick["id"] for pick in picks] == [track], picks
    metrics = get(port, "/metrics").decode().splitlines()
    assert f"music_feedback_exclusions {exclusions}" in metrics, metrics


def check_ranking_defaults(port, limit, artist_cap):
    lines = get(port, "/metrics").decode().splitlines()
    for name, value in [("music_recommendation_default_limit", limit),
                        ("music_recommendation_default_max_per_artist", artist_cap)]:
        assert f"# TYPE {name} gauge" in lines
        assert [line for line in lines if line.startswith(name)] == [f"{name} {value}"]


# The demo catalog has repeated artists, so the two policies yield different rankings.
with tempfile.TemporaryDirectory() as directory:
    log = Path(directory) / "server.log"
    with serve(log) as port:
        check_ranking_defaults(port, 5, 0)
    with serve(log, "--max-per-artist", "2147483647") as port:
        check_ranking_defaults(port, 5, 2147483647)
    rank = [*command, "recommend", "newcomer", "--limit", "14", "--format", "json"]
    one = json.loads(subprocess.check_output([*rank, "--max-per-artist", "1"], timeout=10))
    two = json.loads(subprocess.check_output([*rank, "--max-per-artist", "2"], timeout=10))
    assert len(one["recommendations"]) < len(two["recommendations"])
    with serve(log, "--limit", "14", "--max-per-artist", "1") as port:
        check_ranking_defaults(port, 14, 1)
        path = "/recommendations?user=newcomer"
        assert json.loads(get(port, path)) == one
        assert json.loads(get(port, path + "&max-per-artist=2")) == two
        assert len(json.loads(get(port, path + "&limit=2"))["recommendations"]) == 2
        check_ranking_defaults(port, 14, 1)
        assert json.loads(get(port, path)) == one


with tempfile.TemporaryDirectory() as directory:
    pipe = Path(directory) / "feedback.fifo"
    os.mkfifo(pipe)
    alias = pipe.with_suffix(".link")
    alias.symlink_to(pipe)
    for action in ("hide", "unhide"):
        for target in (pipe, alias):
            result = subprocess.run([*command, action, "maya", "t03", "--feedback", target],
                                    capture_output=True, text=True, timeout=5)
            assert result.returncode == 1 and not result.stdout, result
            assert str(target) in result.stderr and "regular file" in result.stderr, result.stderr
            assert pipe.is_fifo() and alias.is_symlink()
            assert set(pipe.parent.iterdir()) == {pipe, alias}


# Compare preflight with the running snapshot, including repeated feedback rows.
with tempfile.TemporaryDirectory() as directory:
    log = Path(directory) / "server.log"
    feedback = Path(directory) / "feedback.tsv"
    for rows, listeners, exclusions in [
        (None, 0, 0),
        ("", 0, 0),
        ("maya\tt03\nmaya\tt04\n", 1, 2),
        ("maya\tt03\ntheo\tt04\ntheo\tt04\n", 2, 2),
    ]:
        options = []
        if rows is not None:
            feedback.write_text("user_id\ttrack_id\n" + rows)
            options = ["--feedback", feedback]
            report = subprocess.check_output([*command, "validate", *options, "--feedback-listeners",
                                              "--format", "json"], timeout=10)
            assert json.loads(report)["feedbackListeners"] == listeners
        with serve(log, *options) as port:
            metrics = get(port, "/metrics").decode().splitlines()
            for name, count in [("music_feedback_listeners", listeners), ("music_feedback_exclusions", exclusions)]:
                assert f"# TYPE {name} gauge" in metrics
                assert [line for line in metrics if line.startswith(name)] == [f"{name} {count}"]


# A stale catalog must fail before the feedback writer opens its target or lock.
with tempfile.TemporaryDirectory() as directory:
    target = Path(directory) / "feedback.tsv"
    catalog = Path("examples/tracks.tsv")
    digest = hashlib.sha256(catalog.read_bytes()).hexdigest()
    for action in ("hide", "unhide"):
        args = [*command, action, "maya", "t03", "--feedback", target, "--tracks", catalog,
                "--expect-tracks-sha256"]
        before = target.read_bytes() if target.exists() else None
        rejected = subprocess.run([*args, "0" * 64], capture_output=True, text=True, timeout=10)
        assert rejected.returncode == 1 and not rejected.stdout, rejected
        assert str(catalog) in rejected.stderr and digest in rejected.stderr, rejected.stderr
        if before is None:
            assert not list(target.parent.iterdir())
        else:
            assert target.read_bytes() == before
        subprocess.run([*args, digest], check=True, timeout=10)
        assert ("maya\tt03" in target.read_text().splitlines()) == (action == "hide")


with tempfile.TemporaryDirectory() as directory:
    feedback = Path(directory) / "feedback.tsv"
    feedback.write_text("user_id\ttrack_id\n")
    log = Path(directory) / "server.log"
    with serve(log, "--feedback", feedback) as port:
        check_snapshot(port, "t03", 0)
        subprocess.run([*command, "hide", "maya", "t03", "--feedback", feedback], check=True, timeout=10)
        check_snapshot(port, "t03", 0)
    with serve(log, "--feedback", feedback, port=port) as restarted_port:
        assert restarted_port == port
        check_snapshot(restarted_port, "t10", 1)

    pins = []
    for name, dataset in (("tracks", "tracks"), ("history", "listens")):
        contents = Path(f"examples/{dataset}.tsv").read_bytes()
        pins += [f"--expect-{name}-sha256", hashlib.sha256(contents).hexdigest()]
    approved_feedback = hashlib.sha256(feedback.read_bytes()).hexdigest()
    with serve(log, *pins, "--feedback", feedback, "--expect-feedback-sha256", approved_feedback) as port:
        check_snapshot(port, "t10", 1)

    feedback.write_bytes(b"user_id\ttrack_id\n")
    empty_digest = hashlib.sha256(feedback.read_bytes()).hexdigest()
    with serve(log, "--expect-feedback-sha256", empty_digest.upper(), "--feedback", feedback) as port:
        check_snapshot(port, "t03", 0)
    for options, status, messages in [
        (["--feedback", feedback, "--expect-feedback-sha256", approved_feedback],
         1, [str(feedback), approved_feedback, empty_digest]),
        (["--expect-feedback-sha256", empty_digest], 2, ["requires --feedback"]),
        (["--feedback", feedback, "--expect-feedback-sha256", "bad"], 2, ["64 hexadecimal digits"]),
    ]:
        result = subprocess.run([*command, "serve", "--port", "0", *options],
                                capture_output=True, text=True, timeout=10)
        assert result.returncode == status and not result.stdout, result
        assert all(message in result.stderr for message in messages), result.stderr

    history = Path(directory) / "history.tsv"
    header = "user_id\ttrack_id\tplays\n"
    history.write_text(header)
    for expected in (0, 2147483649):
        preflight = subprocess.check_output(
            [*command, "validate", "--listens", history, "--total-plays", "--format", "json"], timeout=10)
        total = json.loads(preflight)["totalPlays"]
        assert total == expected, preflight
        with serve(log, "--listens", history, port=port) as active_port:
            if expected == 0:
                history.write_text(header + "a\tt01\t2147483647\nb\tt01\t1\na\tt02\t1\n")
            metrics = get(active_port, "/metrics").decode().splitlines()
            assert any(line.startswith("# HELP music_history_plays ") for line in metrics), metrics
            assert "# TYPE music_history_plays gauge" in metrics, metrics
            assert [line for line in metrics if line.startswith("music_history_plays")] == [
                f"music_history_plays {total}"], metrics

    approved = hashlib.sha256(history.read_bytes()).hexdigest()
    with serve(log, "--listens", history, "--expect-history-sha256", approved.upper()) as active_port:
        assert b"music_history_plays 2147483649\n" in get(active_port, "/metrics")
    history.write_bytes(history.read_bytes().replace(b"\n", b"\r\n"))
    actual = hashlib.sha256(history.read_bytes()).hexdigest()
    for expected, status, messages in [(approved, 1, [approved, actual]), ("bad", 2, ["64 hexadecimal digits"])]:
        result = subprocess.run([*command, "serve", "--port", "0", "--listens", history,
                                 "--expect-history-sha256", expected], capture_output=True, text=True, timeout=10)
        assert result.returncode == status and not result.stdout, result
        assert all(message in result.stderr for message in messages), result.stderr

    catalog = Path(directory) / "tracks.tsv"
    catalog.write_bytes(Path("examples/tracks.tsv").read_bytes())
    catalog_digest = hashlib.sha256(catalog.read_bytes()).hexdigest()
    catalog_options = ["--tracks", catalog, "--expect-tracks-sha256", catalog_digest.upper()]
    history_options = ["--listens", history, "--expect-history-sha256", actual]
    for options in (catalog_options, catalog_options + history_options):
        with serve(log, *options) as active_port:
            assert json.loads(get(active_port, "/ready"))["status"] == "ready"

    for path in (catalog, history):
        original = path.read_bytes()
        path.write_bytes(b"\xef\xbb\xbf" + original)
        changed = hashlib.sha256(path.read_bytes()).hexdigest()
        failed = subprocess.run([*command, "serve", "--port", "0", *catalog_options, *history_options],
                                capture_output=True, text=True, timeout=10)
        assert failed.returncode == 1 and not failed.stdout, failed
        expected = catalog_digest.upper() if path == catalog else actual
        assert all(value in failed.stderr for value in (str(path), expected, changed)), failed.stderr
        path.write_bytes(original)

    malformed = subprocess.run([*command, "serve", "--port", "0", "--expect-tracks-sha256", "bad"],
                               capture_output=True, text=True, timeout=10)
    assert malformed.returncode == 2 and not malformed.stdout and "64 hexadecimal digits" in malformed.stderr

    tracks_pipe = Path(directory) / "tracks.pipe"
    listens_pipe = Path(directory) / "listens.pipe"
    tracks_bytes = b"id\ttitle\tartist\tgenre\r\nt1\tStreamed title\tArtist\tGenre\r\n"
    listens_bytes = b"user_id\ttrack_id\tplays\nu\tt1\t7\n"
    with write_fifo_once(tracks_pipe, tracks_bytes) as tracks_pin, \
            write_fifo_once(listens_pipe, listens_bytes) as listens_pin:
        with serve(log, "--tracks", tracks_pipe, "--expect-tracks-sha256", tracks_pin,
                   "--listens", listens_pipe, "--expect-history-sha256", listens_pin) as port:
            picks = json.loads(get(port, "/recommendations?user=newcomer&limit=1"))["recommendations"]
            assert [(p["id"], p["title"]) for p in picks] == [("t1", "Streamed title")], picks
            assert "music_history_plays 7" in get(port, "/metrics").decode().splitlines()
