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
        bodies = {"/ready": b'{"status":"ready"}', "/version": b'{"revision":"fixture"}'}
        self.wfile.write(bodies[self.path])


if sys.argv[1:2] == ["-jar"]:
    with HTTPServer(("127.0.0.1", 0), Handler) as server:
        Path(os.environ["PID_FILE"]).write_text(str(os.getpid()))
        print(f"Listening on http://127.0.0.1:{server.server_port}", flush=True)
        server.serve_forever()
else:
    with tempfile.TemporaryDirectory() as directory:
        pid_file = Path(directory) / "pid"
        for path in ("", "/ready", "/version"):
            run = subprocess.run(
                ["bash", "src/test/sh/packaged-readiness.sh", str(Path(__file__).resolve()), "fixture.jar", "fixture"],
                env={**os.environ, "REDIRECT_PATH": path, "PID_FILE": str(pid_file)},
                capture_output=True, text=True, timeout=20,
            )
            assert run.returncode == (1 if path else 0), run.stderr
            if path:
                assert f"Expected HTTP 200 from {path}, got 302" in run.stderr, run.stderr
            try:
                os.kill(int(pid_file.read_text()), 0)
            except ProcessLookupError:
                pass
            else:
                raise AssertionError("Fixture server still running after startup check")
            pid_file.unlink()
