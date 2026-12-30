"""Exercise the comparator distributed with the offline demo."""
import json
from pathlib import Path
import subprocess
import sys
import tempfile


def compare(reference, actual, interpreter_args=()):
    return subprocess.run([sys.executable, *interpreter_args, "scripts/compare-reports.py", reference, actual],
                          text=True, capture_output=True)


with tempfile.TemporaryDirectory() as directory:
    reference, actual = (Path(directory) / name for name in ("reference.json", "actual.json"))
    reference.write_text('{"eligibleListeners":6,"scores":[1,2]}')
    actual.write_text('{"scores":[1.0,2e0],"eligibleListeners":6.00}')
    result = compare(reference, actual)
    assert result.returncode == 0 and result.stdout.strip() == "true", result

    for malformed, key in [
        ('{"eligibleListeners":0,"eligibleListeners":6,"scores":[1,2]}', "eligibleListeners"),
        ('{"scores":[{"mrr":0,"mrr":1}]}', "mrr"),
    ]:
        actual.write_text(malformed)
        for left, right in [(reference, actual), (actual, reference)]:
            result = compare(left, right)
            assert result.returncode != 0 and str(actual) in result.stderr, result
            assert f"duplicate field {key!r}" in result.stderr, result

    for invalid in ['{} {}', '[]', '{"eligibleListeners":6,"scores":[2,1]}',
                    '{"eligibleListeners":6,"scores":[true,2]}']:
        actual.write_text(invalid)
        assert compare(reference, actual).returncode != 0, invalid

    for before, after, pointer in [
        ({"recommendations": [{"id": "t01"}]}, {"recommendations": [{"id": "t02"}]}, "/recommendations/0/id"),
        ({"z": 0, "a": 1}, {"a": True, "z": 1}, "/a"),
        ({"a/b~": {}}, {"a/b~": {"": None}}, "/a~1b~0/"),
        ({"ids": [0, 1]}, {"ids": [0]}, "/ids/1"),
        ({"ids": []}, {"ids": {}}, "/ids"),
    ]:
        reference.write_text(json.dumps(before))
        actual.write_text(json.dumps(after))
        for left, right in [(reference, actual), (actual, reference)]:
            result = compare(left, right)
            assert result.returncode == 1 and not result.stdout, result
            assert result.stderr.strip() == f"{right} differs from {left} at {json.dumps(pointer)}", result

    # The accelerated decoder's nesting limit varies across Python builds.
    # Use the standard Python scanner with a known limit for this regression.
    driver = """
import decimal, json, runpy, sys
json.scanner.make_scanner = json.scanner.py_make_scanner
sys.setrecursionlimit(120)
sys.argv = sys.argv[1:]
runpy.run_path(sys.argv[0], run_name="__main__")
"""
    actual.write_text('{"levels":' + '[' * 150 + '0' + ']' * 150 + '}')
    for left, right in [(reference, actual), (actual, reference)]:
        result = compare(left, right, ("-c", driver))
        assert result.returncode == 1 and not result.stdout, result
        assert result.stderr.strip() == f"Invalid report {actual}: nesting is too deep", result
