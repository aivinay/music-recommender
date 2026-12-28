#!/usr/bin/env bash
set -eu

if (( $# < 2 || $# > 5 )) || { (( $# == 5 )) && [[ $5 != --demo-metrics ]]; }; then
    echo "Usage: bash packaged-readiness.sh JAVA JAR [EXPECTED_REVISION [RANKING_REPORT [--demo-metrics]]]" >&2
    exit 2
fi

if (( $# >= 3 )); then
    expected_revision=$3
    if [[ -z "$expected_revision" ]]; then
        echo "Expected revision must not be empty" >&2
        exit 2
    fi
fi
for dependency in curl python3; do
    if [[ ! -x $(type -P "$dependency") ]]; then
        echo "Packaged readiness check requires $dependency on PATH" >&2
        exit 1
    fi
done

work=$(mktemp -d)
log=$work/server.log
body=$work/response
child_pid=
cleanup() {
    if [[ -n $child_pid ]]; then
        kill -KILL "$child_pid" 2>/dev/null || true
        wait "$child_pid" 2>/dev/null || true
    fi
    rm -rf "$work"
}
trap cleanup EXIT
trap 'exit 1' INT TERM

if (( $# == 2 )); then
    "$1" -jar "$2" --version >"$work/revision" &
    child_pid=$!
    lookup_deadline=$((SECONDS + 5))
    while kill -0 "$child_pid" 2>/dev/null; do
        if (( SECONDS >= lookup_deadline )); then
            echo "Timed out waiting for CLI revision (--version) after 5 seconds" >&2
            exit 1
        fi
        sleep 0.1
    done
    lookup_status=0
    wait "$child_pid" || lookup_status=$?
    child_pid=
    if (( lookup_status != 0 )); then
        echo "CLI revision lookup failed with status $lookup_status" >&2
        exit "$lookup_status"
    fi
    expected_revision=$(<"$work/revision")
    if [[ -z "$expected_revision" ]]; then
        echo "CLI revision is empty (--version)" >&2
        exit 1
    fi
fi

# Create the log before the polling loop can race the child's redirection.
: >"$log"
"$1" -jar "$2" serve --port 0 >>"$log" 2>&1 &
child_pid=$!

require_media_type() {
    python3 -c '
import sys
endpoint, expected, content_type = sys.argv[1:]
if content_type.partition(";")[0].strip().lower() != expected:
    received = content_type or "(missing)"
    sys.exit(f"Expected {expected} from {endpoint}, got {received}")
' "$1" "$2" "$3"
}

last_status=
deadline=$((SECONDS + 15))
while (( SECONDS < deadline )); do
    if ! kill -0 "$child_pid" 2>/dev/null; then
        cat "$log" >&2
        echo "Packaged server exited before readiness" >&2
        exit 1
    fi
    port=$(sed -n 's|^Listening on http://127\.0\.0\.1:\([0-9][0-9]*\)$|\1|p' "$log")
    if [[ -n "$port" ]]; then
        if metadata=$(curl --noproxy '*' -fs --max-time 1 -o "$body" -w '%{http_code} %{content_type}' "http://127.0.0.1:$port/ready"); then
            status=${metadata%% *}
            if [[ $status != 200 ]]; then
                echo "Expected HTTP 200 from /ready, got $status" >&2
                exit 1
            fi
            require_media_type /ready application/json "${metadata#* }"
            python3 -c '
import json, sys
try:
    # Preserve object members so duplicate status fields cannot mask an earlier value.
    members = json.load(sys.stdin, object_pairs_hook=tuple)
except (ValueError, UnicodeError) as error:
    sys.exit(f"Invalid readiness JSON: {error}")
if members != (("status", "ready"),):
    sys.exit("Unexpected readiness response: expected an object with status ready")
' < "$body"
            metadata=$(curl --noproxy '*' -sS --max-time 1 -o "$body" -w '%{http_code} %{content_type}' "http://127.0.0.1:$port/version")
            status=${metadata%% *}
            if [[ $status != 200 ]]; then
                echo "Expected HTTP 200 from /version, got $status" >&2
                exit 1
            fi
            require_media_type /version application/json "${metadata#* }"
            python3 -c '
import json, sys
try:
    members = json.load(sys.stdin, object_pairs_hook=tuple)
except (ValueError, UnicodeError) as error:
    sys.exit(f"Invalid version JSON: {error}")
revisions = [value for key, value in members if key == "revision"] if isinstance(members, tuple) else []
if len(revisions) != 1 or not isinstance(revisions[0], str):
    sys.exit("Unexpected version response: expected one string revision field")
actual = revisions[0]
expected = sys.argv[1]
if actual != expected:
    sys.exit(f"Packaged HTTP revision {actual!r} differs from expected revision {expected!r}")
' "$expected_revision" < "$body"
            if (( $# >= 4 )); then
                ranking=$work/ranking.json
                metadata=$(curl --noproxy '*' -sS --max-time 3 -o "$ranking" -w '%{http_code} %{content_type}' \
                    "http://127.0.0.1:$port/recommendations?user=maya&limit=3")
                status=${metadata%% *}
                if [[ $status != 200 ]]; then
                    echo "Expected HTTP 200 from /recommendations, got $status" >&2
                    exit 1
                fi
                require_media_type /recommendations application/json "${metadata#* }"
                python3 - "$ranking" "$4" <<'PY'
import json
import sys
from decimal import Decimal, InvalidOperation

def unique_fields(pairs):
    obj = {}
    for key, value in pairs:
        if key in obj:
            raise ValueError(f"duplicate field {key!r}")
        obj[key] = value
    return obj

def number(text):
    # JSON booleans must compare differently from 0 and 1.
    return ("number", Decimal(text))

def invalid_constant(text):
    raise ValueError(f"invalid JSON number {text}")

def load_report(path, label):
    try:
        with open(path, encoding="utf-8") as stream:
            report = json.load(stream, object_pairs_hook=unique_fields, parse_int=number,
                               parse_float=number, parse_constant=invalid_constant)
        if not isinstance(report, dict):
            raise ValueError("expected a JSON object")
        return report
    except (OSError, ValueError, InvalidOperation) as error:
        sys.exit(f"Invalid {label}: {error}")

actual = load_report(sys.argv[1], "HTTP ranking response")
expected = load_report(sys.argv[2], f"ranking reference {sys.argv[2]}")
if actual != expected:
    sys.exit(f"HTTP recommendation report differs from {sys.argv[2]}")
PY
            fi
            if (( $# == 5 )); then
                metadata=$(curl --noproxy '*' -sS --max-time 3 -o "$body" -w '%{http_code} %{content_type}' "http://127.0.0.1:$port/metrics")
                status=${metadata%% *}
                if [[ $status != 200 ]]; then
                    echo "Expected HTTP 200 from /metrics, got $status" >&2
                    exit 1
                fi
                require_media_type /metrics text/plain "${metadata#* }"
                python3 - "$body" "$ranking" <<'PYMETRICS'
import json
import sys

with open(sys.argv[2], encoding="utf-8") as stream:
    tracks = json.load(stream).get("recommendations")
if not isinstance(tracks, list):
    sys.exit("Expected a recommendations array in the verified ranking")
expected = {"music_catalog_tracks": "14", "music_listening_rows": "24",
            "music_recommendation_tracks_total": str(len(tracks))}
samples = {name: [] for name in expected}
with open(sys.argv[1], encoding="utf-8") as stream:
    for line in stream:
        fields = line.split()
        if fields:
            name = fields[0].partition("{")[0]
            if name in samples:
                samples[name].append(fields)
for name, value in expected.items():
    if samples[name] != [[name, value]]:
        sys.exit(f"Expected one sample '{name} {value}', got {samples[name]}")
PYMETRICS
            fi
            if ! kill -TERM "$child_pid" 2>/dev/null; then
                echo "Packaged server exited before the shutdown check" >&2
                exit 1
            fi
            stop_deadline=$((SECONDS + 5))
            while kill -0 "$child_pid" 2>/dev/null; do
                if (( SECONDS >= stop_deadline )); then
                    echo "Packaged server did not exit within 5 seconds of SIGTERM; forcing shutdown" >&2
                    exit 1
                fi
                sleep 0.1
            done
            status=0
            wait "$child_pid" || status=$?
            child_pid=
            if (( status != 0 && status != 143 )); then
                echo "Packaged server exited with status $status after SIGTERM" >&2
                exit 1
            fi
            exit 0
        elif [[ ${metadata%% *} =~ ^[1-5][0-9][0-9]$ ]]; then
            last_status=${metadata%% *}
        fi
    fi
    sleep 0.1
done
cat "$log" >&2
if [[ -n "$last_status" ]]; then
    echo "Timed out waiting for /ready: last HTTP status $last_status" >&2
else
    echo "Timed out waiting for /ready: no HTTP response received" >&2
fi
exit 1
