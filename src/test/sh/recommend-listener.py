"""Check listener argument handling in the packaged recommendation CLI."""
import subprocess
import sys

command = [sys.argv[1], "-jar", sys.argv[2], "recommend"]
for listener in ("maya", "new listener"):
    result = subprocess.run([*command, listener, "--limit", "3"], capture_output=True, text=True, timeout=10)
    assert result.returncode == 0 and result.stdout.startswith("rank\tid\t"), result.stderr

for delimiter in ("\t", "\r", "\n"):
    result = subprocess.run([*command, "ma" + delimiter + "ya"], capture_output=True, text=True, timeout=10)
    assert result.returncode == 2 and not result.stdout, result
    assert "User ID must not contain tabs or line breaks" in result.stderr, result.stderr
