"""Run with python3 benchmarks/HttpFeedback.py after make build."""
from http.client import HTTPConnection
import json
from math import ceil
from pathlib import Path
from queue import Empty, Queue
import re
from statistics import median
import subprocess
import tempfile
from threading import Thread
from time import perf_counter_ns


def startup_port(server):
    # A partial line can block readline even after the pipe becomes readable.
    lines = Queue(maxsize=1)
    reader = Thread(target=lambda: lines.put(server.stdout.readline(256)), daemon=True)
    reader.start()
    try:
        line = lines.get(timeout=15)
    except Empty:
        raise SystemExit("Timed out waiting for the server address; check the server startup logs.")
    if not line:
        raise SystemExit("Server closed stdout before announcing its address; run make build and check stderr.")
    match = re.fullmatch(rb"Listening on http://127\.0\.0\.1:([0-9]{1,5})\r?\n", line)
    if not match or not 1 <= int(match[1]) <= 65535:
        raise SystemExit("Unexpected server startup output; expected a loopback listening address.")
    return int(match[1])


def fetch_ranking(conn, user, limit):
    conn.request("GET", f"/recommendations?user={user}&limit={limit}")
    response = conn.getresponse()
    return response.status, response.read()


def check_ids(body, user, expected_ids):
    try:
        picks = json.loads(body)["recommendations"]
        if not isinstance(picks, list):
            raise TypeError
        ids = [pick["id"] for pick in picks]
    except (ValueError, TypeError, KeyError):
        raise SystemExit(f"{user}: invalid recommendation response")
    if ids != expected_ids:
        raise SystemExit(f"{user}: expected recommendation IDs {expected_ids}, got {ids}")


with tempfile.TemporaryDirectory() as directory:
    root = Path(directory)
    tracks, listens, feedback = (root / name for name in ("tracks.tsv", "listens.tsv", "feedback.tsv"))
    tracks.write_text("id\ttitle\tartist\tgenre\n" + "".join(
        f"{i:05d}\tSong\tArtist\tJazz\n" for i in range(20_001)))
    listens.write_text("user_id\ttrack_id\tplays\n")
    feedback.write_text("user_id\ttrack_id\n" + "".join(
        f"filtered\t{i:05d}\n" for i in range(1, 20_001)))
    try:
        server = subprocess.Popen(["java", "-jar", "build/music-recommender.jar", "serve", "--port", "0",
                                   "--tracks", tracks, "--listens", listens, "--feedback", feedback],
                                  stdout=subprocess.PIPE)
    except OSError as error:
        raise SystemExit(f"Could not start Java: {error}")
    try:
        port = startup_port(server)
        # The timed limit=1 requests return the same track with or without feedback.
        for user, expected_ids in (("unfiltered", ["00000", "00001"]), ("filtered", ["00000"])):
            conn = HTTPConnection("127.0.0.1", port, timeout=5)
            try:
                status, body = fetch_ranking(conn, user, 2)
            finally:
                conn.close()
            if status != 200:
                raise SystemExit(f"{user}: expected HTTP 200, got {status}")
            check_ids(body, user, expected_ids)

        timings = {"unfiltered": [], "filtered": []}
        expected = None
        for iteration in range(45):
            users = ("unfiltered", "filtered") if iteration % 2 == 0 else ("filtered", "unfiltered")
            for user in users:
                conn = HTTPConnection("127.0.0.1", port, timeout=5)
                try:
                    start = perf_counter_ns()
                    status, body = fetch_ranking(conn, user, 1)
                    elapsed = perf_counter_ns() - start
                finally:
                    conn.close()
                if status != 200:
                    raise SystemExit(f"{user}: expected HTTP 200, got {status}")
                if expected is None:
                    check_ids(body, user, ["00000"])
                    expected = body
                elif body != expected:
                    raise SystemExit(f"{user}: response differs from the initial unfiltered ranking")
                if iteration >= 15:
                    timings[user].append(elapsed)
        for user, samples in timings.items():
            p95 = sorted(samples)[ceil(0.95 * len(samples)) - 1]
            print(f"{user}: {len(samples)} samples, median {median(samples) / 1e6:.3f} ms, "
                  f"p95 {p95 / 1e6:.3f} ms per request")
    finally:
        server.terminate()
        try:
            server.wait(timeout=2)
        except subprocess.TimeoutExpired:
            server.kill()
            server.wait()
        server.stdout.close()
