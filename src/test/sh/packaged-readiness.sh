#!/usr/bin/env bash
set -eu

if (( $# >= 3 )); then
    expected_revision=$3
    if [[ -z "$expected_revision" ]]; then
        echo "Expected revision must not be empty" >&2
        exit 2
    fi
else
    expected_revision=$("$1" -jar "$2" --version)
fi
log=$(mktemp)
"$1" -jar "$2" serve --port 0 >"$log" 2>&1 &
server_pid=$!
cleanup() {
    kill -KILL "$server_pid" 2>/dev/null || true
    wait "$server_pid" 2>/dev/null || true
    rm -f "$log"
}
trap cleanup EXIT
trap 'exit 1' INT TERM

deadline=$((SECONDS + 15))
while (( SECONDS < deadline )); do
    if ! kill -0 "$server_pid" 2>/dev/null; then
        cat "$log" >&2
        echo "Packaged server exited before readiness" >&2
        exit 1
    fi
    port=$(sed -n 's|^Listening on http://127\.0\.0\.1:\([0-9][0-9]*\)$|\1|p' "$log")
    if [[ -n "$port" ]]; then
        if response=$(curl --noproxy '*' -fs --max-time 1 "http://127.0.0.1:$port/ready"); then
            if [[ $response != '{"status":"ready"}' ]]; then
                echo "Unexpected readiness response: $response" >&2
                exit 1
            fi
            version=$(curl --noproxy '*' -fsS --max-time 1 "http://127.0.0.1:$port/version")
            python3 -c '
import json, sys
actual = json.load(sys.stdin)["revision"]
expected = sys.argv[1]
if actual != expected:
    sys.exit(f"Packaged HTTP revision {actual!r} differs from expected revision {expected!r}")
' "$expected_revision" <<< "$version"
            if (( $# >= 4 )); then
                ranking=$(curl --noproxy '*' -fsS --max-time 3 --write-out '\n%{http_code}' \
                    "http://127.0.0.1:$port/recommendations?user=maya&limit=3")
                if [[ ${ranking##*$'\n'} != 200 ]]; then
                    echo "Expected HTTP 200 for Maya's recommendations" >&2
                    exit 1
                fi
                if ! jq -es --slurpfile expected "$4" \
                    'length == 1 and (.[0] | type) == "object" and . == $expected' \
                    <<< "${ranking%$'\n'*}" > /dev/null; then
                    echo "HTTP recommendation report differs from $4 or is invalid" >&2
                    exit 1
                fi
            fi
            exit 0
        fi
    fi
    sleep 0.1
done
cat "$log" >&2
echo "Timed out waiting for packaged server readiness" >&2
exit 1
