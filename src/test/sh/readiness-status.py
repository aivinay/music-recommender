#!/usr/bin/env python3
"""Exercise the packaged readiness script with controlled loopback responses."""
from http.server import BaseHTTPRequestHandler, HTTPServer
import os
from pathlib import Path
import shutil
import signal
import subprocess
import sys
import tempfile
import time


class Handler(BaseHTTPRequestHandler):
    def do_GET(self):
        status = int(os.environ["HTTP_STATUS"]) if self.path == os.environ["STATUS_PATH"] else 200
        if self.path == "/ready" and os.environ["STARTUP"] in ("recover", "disconnect"):
            if not getattr(self.server, "sent_unavailable", False):
                self.server.sent_unavailable = True
                status = 503
            elif os.environ["STARTUP"] == "disconnect":
                return
        self.send_response(status)
        types = {"/ready": os.environ["READY_TYPE"], "/version": os.environ["VERSION_TYPE"], "/metrics": os.environ["METRICS_TYPE"],
                 "/recommendations?user=maya&limit=3": os.environ["RANKING_TYPE"]}
        if types[self.path]:
            self.send_header("Content-Type", types[self.path])
        self.end_headers()
        bodies = {"/ready": os.environ["READY_BODY"].encode(), "/version": os.environ["VERSION_BODY"].encode()}
        bodies["/recommendations?user=maya&limit=3"] = os.environ.get("RANKING_BODY", "").encode()
        bodies["/metrics"] = os.environ["METRICS_BODY"].encode()
        self.wfile.write(bodies[self.path])


if sys.argv[1:2] == ["-jar"]:
    Path(os.environ["PID_FILE"]).write_text(str(os.getpid()))
    if sys.argv[-1] == "--version":
        time.sleep(60 if os.environ["STARTUP"] == "hung-lookup" else 0.3)
        if os.environ["STARTUP"] == "empty-revision":
            sys.exit(0)
        print("" if os.environ["STARTUP"] == "newline-revision" else "fixture")
        sys.exit(0)
    if os.environ["STARTUP"] in ("empty-revision", "newline-revision"):
        Path(os.environ["PID_FILE"]).with_name("unexpected-serve").touch()
        sys.exit("unexpected server startup after empty revision")
    if os.environ["STARTUP"] == "hung-lookup":
        sys.exit("unexpected server startup after hung lookup")
    if os.environ["STARTUP"] == "ignore-term":
        signal.signal(signal.SIGTERM, signal.SIG_IGN)
    if os.environ["STARTUP"] == "exit":
        sys.exit("fixture startup failed")
    if os.environ["STARTUP"] == "delayed":
        time.sleep(0.3)
    if os.environ["STARTUP"] == "silent":
        time.sleep(60)
    with HTTPServer(("127.0.0.1", 0), Handler) as server:
        print(f"Listening on http://127.0.0.1:{server.server_port}", flush=True)
        server.serve_forever()
else:
    usage = "Usage: bash packaged-readiness.sh JAVA JAR [EXPECTED_REVISION [RANKING_REPORT [--demo-metrics]]]"
    for args in ([], ["missing-java"], ["missing-java", "demo.jar", "revision", "report.json", "extra"]):
        run = subprocess.run(["bash", "src/test/sh/packaged-readiness.sh", *args],
                             capture_output=True, text=True, timeout=5)
        assert run.returncode == 2 and not run.stdout and run.stderr.strip() == usage, run

    with tempfile.TemporaryDirectory() as directory:
        java = Path(directory) / "java"
        marker = Path(directory) / "launched"
        java.write_text('#!/bin/sh\n: > "$LAUNCH_MARKER"\nexit 1\n')
        java.chmod(0o755)
        env = {**os.environ, "PATH": directory, "LAUNCH_MARKER": str(marker)}
        probe = [shutil.which("bash"), "src/test/sh/packaged-readiness.sh", str(java)]
        for args, status, diagnostic in [
            ([], 2, usage),
            (["demo.jar"], 1, "Packaged readiness check requires curl on PATH"),
            (["demo.jar", "revision"], 1, "Packaged readiness check requires curl on PATH"),
        ]:
            run = subprocess.run(probe + args, env=env, capture_output=True, text=True, timeout=5)
            assert run.returncode == status and run.stderr.splitlines() == [diagnostic], run
            assert not marker.exists(), "Java launched without curl"
        # Bash can find a non-executable file by name when searching PATH.
        (Path(directory) / "curl").touch()
        run = subprocess.run(probe + ["demo.jar"], env=env, capture_output=True, text=True, timeout=5)
        assert run.returncode == 1 and run.stderr.splitlines() == ["Packaged readiness check requires curl on PATH"], run
        assert not marker.exists()

        (Path(directory) / "curl").chmod(0o755)
        for non_executable in (False, True):
            if non_executable:
                (Path(directory) / "python3").touch(mode=0o644)
            for args in (["demo.jar"], ["demo.jar", "revision"]):
                run = subprocess.run(probe + args, env=env, capture_output=True, text=True, timeout=5)
                assert run.returncode == 1 and not run.stdout, run
                assert run.stderr.splitlines() == ["Packaged readiness check requires python3 on PATH"], run
                assert not marker.exists(), "Java launched without python3"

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
        def check(path, body, version_body, diagnostic, startup="normal", ranking="", reference=None,
                  ranking_type="application/json", implicit_revision=False,
                  ready_type="application/json", version_type="application/json", http_status=302, metrics=None, metrics_type="text/plain"):
            run = subprocess.run(
                ["bash", "src/test/sh/packaged-readiness.sh", str(Path(__file__).resolve()), "fixture.jar",
                 *([] if implicit_revision else ["fixture"]),
                 *([str(reference)] if reference is not None else []), *(["--demo-metrics"] if metrics is not None else [])],
                env={**os.environ, "STATUS_PATH": path, "HTTP_STATUS": str(http_status), "READY_BODY": body, "VERSION_BODY": version_body,
                     "METRICS_BODY": metrics or "", "METRICS_TYPE": metrics_type,
                     "PID_FILE": str(pid_file), "STARTUP": startup, "RANKING_BODY": ranking,
                     "READY_TYPE": ready_type, "VERSION_TYPE": version_type, "RANKING_TYPE": ranking_type, "TMPDIR": directory},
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

        for startup in ("empty-revision", "newline-revision"):
            check("", ready, version, "CLI revision is empty", startup=startup, implicit_revision=True)
        check("", ready, version, "", implicit_revision=True)
        check("", ready, version, "Timed out waiting for CLI revision", startup="hung-lookup", implicit_revision=True)
        for endpoint in ("ready", "version"):
            for media_type, diagnostic in [
                ("", f"Expected application/json from /{endpoint}, got (missing)"),
                ("text/plain", f"Expected application/json from /{endpoint}, got text/plain"),
                ("Application/JSON; charset=utf-8", ""),
            ]:
                check("", ready, version, diagnostic, **{f"{endpoint}_type": media_type})
        for status in (404, 503):
            check("/version", ready, version, f"Expected HTTP 200 from /version, got {status}", http_status=status)
        for case in cases:
            check(*case)
        check("", ready, version, "did not exit within 5 seconds of SIGTERM", startup="ignore-term")
        check("/version", ready, version, "Expected HTTP 200 from /version, got 302", startup="ignore-term")
        check("", ready, version, "", startup="delayed")
        check("", ready, version, "", startup="recover")
        check("", ready, version, "Timed out waiting for /ready: last HTTP status 503", startup="disconnect")
        check("", ready, version, "Timed out waiting for /ready: no HTTP response received", startup="silent")
        failed = check("", ready, version, "Packaged server exited before readiness", startup="exit")
        assert "fixture startup failed" in failed.stderr, failed.stderr

        with tempfile.TemporaryDirectory() as refs:
            reference = Path(refs) / "ranking.json"
            valid = '{"recommendations":[{"id":"a","score":1},{"id":"b","score":2}]}'
            for body, saved, diagnostic in [
                ('{ "recommendations": [{"score":1.0,"id":"a"},{"id":"b","score":2}]}', valid, ""),
                ('{"recommendations":[],"recommendations":[]}', valid, "Invalid HTTP ranking response: duplicate"),
                (valid, valid.replace('"id":"a"', '"id":"b","id":"a"'), "Invalid ranking reference"),
                (valid.replace('"score":1', '"score":0,"score":1'), valid, "Invalid HTTP ranking response: duplicate"),
                (valid + valid, valid, "Invalid HTTP ranking response"),
                (valid, valid + valid, "Invalid ranking reference"),
                (valid.replace('"score":1', '"score":true'), valid, "report differs"),
                ('{"recommendations":[{"id":"b","score":2},{"id":"a","score":1}]}', valid, "report differs"),
            ]:
                reference.write_text(saved)
                check("", ready, version, diagnostic, ranking=body, reference=reference)
            reference.write_text(valid)
            check("", ready, version, f'HTTP recommendation report differs from {reference} at "/recommendations/0/id"',
                  ranking=valid.replace('"id":"a"', '"id":"changed"'), reference=reference)
            for status in (404, 503):
                check("/recommendations?user=maya&limit=3", ready, version,
                      f"Expected HTTP 200 from /recommendations, got {status}",
                      ranking=valid, reference=reference, http_status=status)
            for ranking_type, diagnostic in [
                ("Application/JSON; charset=utf-8", ""),
                ("text/plain", "Expected application/json from /recommendations, got text/plain"),
                ("", "Expected application/json from /recommendations, got (missing)"),
            ]:
                check("", ready, version, diagnostic, ranking=valid, reference=reference, ranking_type=ranking_type)

            gauges = "music_catalog_tracks 14\nmusic_listening_rows 24\n"
            count = "music_recommendation_tracks_total 2"
            for metrics, diagnostic in [
                (gauges + count, ""),
                (gauges, f"Expected one sample '{count}'"),
                (gauges + "music_recommendation_tracks_total 3", f"Expected one sample '{count}'"),
                (gauges + count + "\n" + count, f"Expected one sample '{count}'"),
                (gauges + 'music_recommendation_tracks_total{user="maya"} 2', f"Expected one sample '{count}'"),
                ("music_listening_rows 24\n", "Expected one sample 'music_catalog_tracks 14'"),
                (gauges + "music_catalog_tracks 14\n", "Expected one sample 'music_catalog_tracks 14'"),
                (gauges.replace("24", "23"), "Expected one sample 'music_listening_rows 24'"),
            ]:
                check("", ready, version, diagnostic, ranking=valid, reference=reference, metrics=metrics)
            check("/metrics", ready, version, "Expected HTTP 200 from /metrics, got 302",
                  ranking=valid, reference=reference, metrics=gauges)
            check("", ready, version, "Expected text/plain from /metrics", ranking=valid,
                  reference=reference, metrics=gauges, metrics_type="application/json")
