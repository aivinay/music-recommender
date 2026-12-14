"""Run with python3 benchmarks/HttpFeedback.py after make build."""
from http.client import HTTPConnection
import json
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
        timings = {"unfiltered": [], "filtered": []}
        expected = None
        for iteration in range(45):
            for user, samples in timings.items():
                conn = HTTPConnection("127.0.0.1", port, timeout=5)
                try:
                    start = perf_counter_ns()
                    conn.request("GET", f"/recommendations?user={user}&limit=1")
                    response = conn.getresponse()
                    body = response.read()
                    elapsed = perf_counter_ns() - start
                finally:
                    conn.close()
                if response.status != 200:
                    raise SystemExit(f"{user}: expected HTTP 200, got {response.status}")
                if expected is None:
                    try:
                        picks = json.loads(body)["recommendations"]
                    except (ValueError, TypeError, KeyError):
                        raise SystemExit(f"{user}: invalid recommendation response")
                    if (not isinstance(picks, list) or len(picks) != 1
                            or not isinstance(picks[0], dict) or picks[0].get("id") != "00000"):
                        raise SystemExit(f"{user}: expected one recommendation with ID 00000")
                    expected = body
                elif body != expected:
                    raise SystemExit(f"{user}: response differs from the initial unfiltered ranking")
                if iteration >= 15:
                    samples.append(elapsed)
        for user, samples in timings.items():
            print(f"{user}: median {median(samples) / 1e6:.3f} ms per request")
    finally:
        server.terminate()
        try:
            server.wait(timeout=2)
        except subprocess.TimeoutExpired:
            server.kill()
            server.wait()
        server.stdout.close()
