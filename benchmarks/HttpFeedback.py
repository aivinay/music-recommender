"""Run with python3 benchmarks/HttpFeedback.py after make build."""
from http.client import HTTPConnection
import json
from pathlib import Path
from statistics import median
import subprocess
import tempfile
from time import perf_counter_ns


with tempfile.TemporaryDirectory() as directory:
    root = Path(directory)
    tracks, listens, feedback = (root / name for name in ("tracks.tsv", "listens.tsv", "feedback.tsv"))
    tracks.write_text("id\ttitle\tartist\tgenre\n" + "".join(
        f"{i:05d}\tSong\tArtist\tJazz\n" for i in range(20_001)))
    listens.write_text("user_id\ttrack_id\tplays\n")
    feedback.write_text("user_id\ttrack_id\n" + "".join(
        f"filtered\t{i:05d}\n" for i in range(1, 20_001)))
    server = subprocess.Popen(["java", "-jar", "build/music-recommender.jar", "serve", "--port", "0",
                               "--tracks", tracks, "--listens", listens, "--feedback", feedback],
                              stdout=subprocess.PIPE, text=True)
    try:
        port = int(server.stdout.readline().strip().rsplit(":", 1)[1])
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
                assert response.status == 200, body
                if expected is None:
                    assert [pick["id"] for pick in json.loads(body)["recommendations"]] == ["00000"]
                    expected = body
                assert body == expected
                if iteration >= 15:
                    samples.append(elapsed)
        for user, samples in timings.items():
            print(f"{user}: median {median(samples) / 1e6:.3f} ms per request")
    finally:
        server.terminate()
        server.wait(timeout=10)
