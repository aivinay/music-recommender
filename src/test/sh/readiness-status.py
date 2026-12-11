#!/usr/bin/env python3
"""Exercise the packaged readiness script with controlled loopback responses."""
from http.server import BaseHTTPRequestHandler, HTTPServer
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import time


class Handler(BaseHTTPRequestHandler):
    def do_GET(self):
        self.send_response(302 if self.path == os.environ["REDIRECT_PATH"] else 200)
        self.end_headers()
        bodies = {"/ready": os.environ["READY_BODY"].encode(), "/version": os.environ["VERSION_BODY"].encode()}
        self.wfile.write(bodies[self.path])


if sys.argv[1:2] == ["-jar"]:
    Path(os.environ["PID_FILE"]).write_text(str(os.getpid()))
    if os.environ["STARTUP"] == "exit":
        sys.exit("fixture startup failed")
    if os.environ["STARTUP"] == "delayed":
        time.sleep(0.3)
    with HTTPServer(("127.0.0.1", 0), Handler) as server:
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
        version = '{"revision":"fixture"}'
        cases = [
            ("", ready, version, ""),
            ("", '{\n  "status": "ready"\n}\n', version, ""),
            ("/ready", ready, version, "Expected HTTP 200 from /ready, got 302"),
            ("/version", ready, version, "Expected HTTP 200 from /version, got 302"),
            ("", "{", version, "Invalid readiness JSON"),
            ("", ready + ready, version, "Invalid readiness JSON"),
            ("", '{"status":"starting"}', version, "Unexpected readiness response"),
            ("", '{"status":"ready","extra":1}', version, "Unexpected readiness response"),
            ("", '{"status":"starting","status":"ready"}', version, "Unexpected readiness response"),
            ("", ready, '{ "revision" : "fixture" }', ""),
            ("", ready, '{"revision":"stale"}', "differs from expected revision"),
            ("", ready, '{"revision":"stale","revision":"fixture"}', "expected one string revision field"),
            ("", ready, '{"revision":"fixture","revision":"stale"}', "expected one string revision field"),
            ("", ready, '{"revision":123}', "expected one string revision field"),
        ]
        def check(path, body, version_body, diagnostic, startup="normal"):
            run = subprocess.run(
                ["bash", "src/test/sh/packaged-readiness.sh", str(Path(__file__).resolve()), "fixture.jar", "fixture"],
                env={**os.environ, "REDIRECT_PATH": path, "READY_BODY": body, "VERSION_BODY": version_body,
                     "PID_FILE": str(pid_file), "STARTUP": startup, "TMPDIR": directory},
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
            assert not list(Path(directory).iterdir()), "Readiness check left temporary files"
            return run

        for case in cases:
            check(*case)
        check("", ready, version, "", startup="delayed")
        failed = check("", ready, version, "Packaged server exited before readiness", startup="exit")
        assert "fixture startup failed" in failed.stderr, failed.stderr
