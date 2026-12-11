#!/usr/bin/env python3
"""Exercise the packaged readiness script with controlled loopback responses."""
from http.server import BaseHTTPRequestHandler, HTTPServer
import os
from pathlib import Path
import subprocess
import sys
import tempfile


class Handler(BaseHTTPRequestHandler):
    def do_GET(self):
        self.send_response(302 if self.path == os.environ["REDIRECT_PATH"] else 200)
        self.end_headers()
        bodies = {"/ready": os.environ["READY_BODY"].encode(), "/version": b'{"revision":"fixture"}'}
        self.wfile.write(bodies[self.path])


if sys.argv[1:2] == ["-jar"]:
    with HTTPServer(("127.0.0.1", 0), Handler) as server:
        Path(os.environ["PID_FILE"]).write_text(str(os.getpid()))
        print(f"Listening on http://127.0.0.1:{server.server_port}", flush=True)
        server.serve_forever()
else:
    usage = "Usage: bash packaged-readiness.sh JAVA JAR [EXPECTED_REVISION [RANKING_REPORT]]"
    for args in ([], ["missing-java"], ["missing-java", "demo.jar", "revision", "report.json", "extra"]):
        run = subprocess.run(["bash", "src/test/sh/packaged-readiness.sh", *args],
                             capture_output=True, text=True, timeout=5)
        assert run.returncode == 2 and not run.stdout and run.stderr.strip() == usage, run

    with tempfile.TemporaryDirectory() as directory:
        pid_file = Path(directory) / "pid"
        ready = '{"status":"ready"}'
        cases = [
            ("", ready, ""),
            ("", '{\n  "status": "ready"\n}\n', ""),
            ("/ready", ready, "Expected HTTP 200 from /ready, got 302"),
            ("/version", ready, "Expected HTTP 200 from /version, got 302"),
            ("", "{", "Invalid readiness JSON"),
            ("", ready + ready, "Invalid readiness JSON"),
            ("", '{"status":"starting"}', "Unexpected readiness response"),
            ("", '{"status":"ready","extra":1}', "Unexpected readiness response"),
            ("", '{"status":"starting","status":"ready"}', "Unexpected readiness response"),
        ]
        for path, body, diagnostic in cases:
            run = subprocess.run(
                ["bash", "src/test/sh/packaged-readiness.sh", str(Path(__file__).resolve()), "fixture.jar", "fixture"],
                env={**os.environ, "REDIRECT_PATH": path, "READY_BODY": body, "PID_FILE": str(pid_file)},
                capture_output=True, text=True, timeout=20,
            )
            assert run.returncode == (1 if diagnostic else 0), run.stderr
            if diagnostic:
                assert diagnostic in run.stderr, run.stderr
            try:
                os.kill(int(pid_file.read_text()), 0)
            except ProcessLookupError:
                pass
            else:
                raise AssertionError("Fixture server still running after startup check")
            pid_file.unlink()
