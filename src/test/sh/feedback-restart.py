"""Verify that a packaged server activates CLI feedback changes on restart."""
from contextlib import contextmanager
from http.client import HTTPConnection
import json
from pathlib import Path
import re
import subprocess
import sys
import tempfile
import time

command = [sys.argv[1], "-jar", sys.argv[2]]


@contextmanager
def serve(feedback, port=0):
    log = feedback.with_name("server.log")
    with log.open("w") as output:
        server = subprocess.Popen([*command, "serve", "--port", str(port), "--feedback", feedback],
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


def check_snapshot(port, track, exclusions):
    picks = json.loads(get(port, "/recommendations?user=maya&limit=1"))["recommendations"]
    assert [pick["id"] for pick in picks] == [track], picks
    metrics = get(port, "/metrics").decode().splitlines()
    assert f"music_feedback_exclusions {exclusions}" in metrics, metrics


with tempfile.TemporaryDirectory() as directory:
    feedback = Path(directory) / "feedback.tsv"
    feedback.write_text("user_id\ttrack_id\n")
    with serve(feedback) as port:
        check_snapshot(port, "t03", 0)
        subprocess.run([*command, "hide", "maya", "t03", "--feedback", feedback], check=True, timeout=10)
        check_snapshot(port, "t03", 0)
    with serve(feedback, port) as restarted_port:
        assert restarted_port == port
        check_snapshot(restarted_port, "t10", 1)
