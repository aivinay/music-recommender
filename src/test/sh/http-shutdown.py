"""Exercise SIGTERM while the packaged server is sending a recommendation response."""
from http.client import HTTPConnection
from pathlib import Path
import select
import socket
import subprocess
import sys
import tempfile
import time
from unittest.mock import patch
from urllib.parse import urlsplit


def wait_for_listener_close(address):
    deadline = time.monotonic() + 3
    while (remaining := deadline - time.monotonic()) > 0:
        try:
            with socket.create_connection(address, timeout=min(1, remaining)):
                pass
        except ConnectionRefusedError:
            return
        except ConnectionResetError:
            # A reset during teardown still needs a follow-up probe for refusal.
            pass
        time.sleep(0.01)
    raise AssertionError("Listener did not refuse connections after SIGTERM")


def check_shutdown(tracks, listens, resume):
    server = subprocess.Popen([sys.argv[1], "-jar", sys.argv[2], "serve", "--port", "0",
                               "--tracks", tracks, "--listens", listens], stdout=subprocess.PIPE, text=True)
    try:
        assert select.select([server.stdout], [], [], 10)[0], "Server startup timed out"
        port = urlsplit(server.stdout.readline().removeprefix("Listening on ").strip()).port
        assert port, "Missing server port"
        conn = HTTPConnection("127.0.0.1", port, timeout=5)
        try:
            # Limit the receive window before connecting so the whole body cannot be buffered.
            conn.sock = socket.socket()
            conn.sock.settimeout(5)
            conn.sock.setsockopt(socket.SOL_SOCKET, socket.SO_RCVBUF, 65536)
            conn.sock.connect((conn.host, conn.port))
            conn.request("GET", "/recommendations?user=maya&limit=3000")
            with conn.getresponse() as response:
                assert response.status == 200
                length = int(response.getheader("Content-Length"))
                assert length > 8_000_000 and response.read(1)
                server.terminate()
                if resume:
                    # Observe listener shutdown before letting the active response finish.
                    wait_for_listener_close((conn.host, port))
                    assert len(response.read()) == length - 1
                server.wait(timeout=4)
        finally:
            conn.close()
    finally:
        if server.poll() is None:
            server.kill()
            server.wait(timeout=5)


with patch.object(socket, "create_connection", side_effect=[ConnectionResetError(), ConnectionRefusedError()]) as probe:
    wait_for_listener_close(("127.0.0.1", 12345))
    assert probe.call_count == 2, "A reset alone does not establish listener shutdown"


with tempfile.TemporaryDirectory() as directory:
    tracks = Path(directory) / "tracks.tsv"
    listens = Path(directory) / "listens.tsv"
    with tracks.open("w") as rows:
        rows.write("id\ttitle\tartist\tgenre\n")
        title = "A" * 3072
        for track in range(3000):
            rows.write(f"t{track}\t{title}\tArtist\tJazz\n")
    listens.write_text("user_id\ttrack_id\tplays\n")
    check_shutdown(tracks, listens, resume=True)
    check_shutdown(tracks, listens, resume=False)
