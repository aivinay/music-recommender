# Music Recommender

A Java 17 library and command-line app that recommends songs a listener has yet to play. It combines listening habits, artist and genre preferences, and the tastes of similar listeners. Every result includes a score and a reason.

## Run the demo

You need Make and a JDK (17 or newer) whose `jar` tool supports `--date`. Run these commands from the repository root. The build uses the JDK alone, and the demo includes 14 fictional songs and six listeners.

```sh
make build
java -jar build/music-recommender.jar recommend maya --limit 5
```

The default ranking and `--format text` write tab-separated rows in UTF-8, including when redirected to a file.

For the same ordered JSON array and numeric scores as the HTTP API, run `java -jar build/music-recommender.jar recommend maya --limit 5 --format json`. All three commands that support `--format json` (`recommend`, `validate`, and `evaluate`) write one UTF-8 JSON object to stdout on success. Read the picks from the `recommendations` field. It contains an empty array when no tracks qualify.

Maya has played two breakbeat songs. Her top pick is **Last Train in Violet**, another track by Copper Meridian. She also gets **Paper Constellation**, a jazz track played by people who share her taste in breakbeat. **Dawn at Switchpoint** makes the list through its artist and genre even though it has zero plays.

```sh
# See how the ranking changes for a first-time listener
java -jar build/music-recommender.jar recommend newcomer --limit 3

# Evaluate against a popularity baseline
java -jar build/music-recommender.jar evaluate --limit 3

# Build the JAR and run the test suite
make test
```

### Publish a JSON report from a script

Use the exit status of `recommend`, `validate`, or `evaluate` to decide whether to publish its output.

| Exit status | Meaning |
| --- | --- |
| 0 | The report completed. A valid empty ranking or an evaluation with zero eligible listeners also succeeds. |
| 1 | The command could not read or validate its data, or could not write or flush the report. |
| 2 | A command argument or option is invalid. |

The JSON goes to stdout and diagnostics go to stderr. An output device can accept part of a report before a write fails. Redirecting directly to an existing report also truncates it before Java opens the input files.

From the repository root after `make build`, the following shell example saves a validation report as `validation.json`. Set `LISTENS` to validate a different history file. The temporary file is in the destination directory so the final rename publishes the complete report atomically.

```sh
(
    report=./validation.json
    tmp=$(mktemp "$report.tmp.XXXXXX") || exit $?
    trap 'rm -f "$tmp"' EXIT
    trap 'exit 1' HUP INT TERM
    java -jar build/music-recommender.jar validate --format json \
        --listens "${LISTENS:-examples/listens.tsv}" > "$tmp" || exit $?
    mv -f "$tmp" "$report"
)
```

The subshell returns the command’s failing status if validation fails. Its exit trap removes the temporary file and leaves any previous report in place.

## Identify a deployed build

Run `java -jar /path/to/music-recommender.jar --version` from any directory to print the Git commit recorded at build time. The default build appends `-dirty` when Git reports staged or unstaged changes under `src/main/java`, in the Makefile, or in `scripts/source-revision.sh`. This includes untracked, non-ignored files in that scope. Generated build output, documentation, tests, and example data do not affect the marker. The CLI and HTTP endpoint report the value embedded at build time. A source archive without Git metadata reports `unknown` by default. If the source revision is known, supply it when packaging with `make build REVISION=<commit>` (replace `<commit>` with the actual identifier).

With identical application sources, revision metadata, and JDK toolchain (including vendor and version), repeated builds produce byte-identical JARs. The build gives every archive entry a fixed timestamp so build time does not affect the checksum.

### Download a tested JAR

To verify a candidate before advancing `main`, push it to a branch under `ci/`. In **Actions → Java CI**, select the push for that branch and commit. Check that both `test` and `verify-download` pass on Java 17 and 21. Download the candidate artifact within three days of the run. Packages from `main` use the repository’s default retention period. Each run has its own **music-recommender** artifact. Use the branch name and commit SHA on the run page to distinguish a candidate from the published `main` build.

In the repository’s **Actions → Java CI** tab, open a successful push run for `main`. Download **music-recommender** under **Artifacts** while signed in to GitHub. Extract the ZIP and run these commands from the extracted directory with Java 17 or newer:

```sh
sha256sum -c music-recommender.jar.sha256
java -jar music-recommender.jar --version
```

The checksum should report `OK` for the JAR, the offline guide `QUICKSTART.md`, `packaged-readiness.sh`, `compare-reports.py`, `build-info.txt`, each example TSV, and all three demo JSON files. Open `build-info.txt` in the extracted directory to find the source SHA and the publishing JVM’s vendor, full runtime version, operating system, and architecture. Use these values when selecting a toolchain for a rebuild. Compare the printed revision with the full commit SHA linked from the run. On macOS, use `shasum -a 256 -c music-recommender.jar.sha256` for the checksum.

To check HTTP startup, stay in the extracted directory with the bundled `examples/` folder in place. The check uses Java 17 or newer, Bash, curl, Python 3, and standard Unix utilities. Copy the full commit SHA linked from the selected Actions run and paste it at the prompt.

```sh
printf 'Expected commit SHA: '
IFS= read -r expected_sha && test -n "$expected_sha" &&
    bash packaged-readiness.sh java music-recommender.jar "$expected_sha"
```

The script starts a temporary loopback server, checks `/ready`, compares `/version` with the supplied SHA, and stops the server. Success is silent and returns exit status 0. A mismatch returns a nonzero status and prints both revisions in the diagnostic `Packaged HTTP revision … differs from expected revision …`.

To reproduce `reports/maya.json`, run this command from the extracted directory using the included catalog and listening history.

```sh
java -jar music-recommender.jar recommend maya --limit 3 --format json
```

The track IDs should be `t03`, `t10`, and `t14` in that order, with **Last Train in Violet** by Copper Meridian first.

The download includes `reports/aggregate.json` and `reports/chronological.json`. These demo measurements compare personalized rankings with the popularity baseline on the bundled examples. To reproduce them, run the following from the extracted directory and compare the JSON objects with the corresponding files in `reports/`.

```sh
java -jar music-recommender.jar evaluate --limit 3 --format json
java -jar music-recommender.jar evaluate --limit 3 --format json \
  --events examples/chronological-plays.tsv --cutoff 2026-01-01T00:00:00Z
```

## Request recommendations over HTTP

Before deployment, check the catalog, history, and optional feedback file with the same loaders the server uses. Run from the repository root after `make build`:

```sh
java -jar build/music-recommender.jar validate --tracks examples/tracks.tsv --listens examples/listens.tsv
```

Add `--feedback FILE` if the deployment uses feedback. For automated preflight checks, add `--format json`. The example returns `{"tracks":14,"listeningRows":24}`. The default is `--format text`. A file error goes to stderr and leaves stdout empty.

To pin the catalog and listening history for a rollout, record the SHA-256 of each approved TSV (for example, with `sha256sum approved/tracks.tsv approved/listens.tsv`). Set the two variables below to the corresponding recorded values. Either checksum option can also be used independently.

```sh
java -jar build/music-recommender.jar serve \
    --tracks deployed/tracks.tsv --expect-tracks-sha256 "$EXPECTED_TRACKS_SHA256" \
    --listens deployed/listens.tsv --expect-history-sha256 "$EXPECTED_HISTORY_SHA256"
```

The server hashes the exact bytes it loads, including line endings, and exits before binding the port if the checksum differs.

For deployments with listener exclusions, record the digest of the approved feedback file with `sha256sum approved/feedback.tsv`. Add `--feedback deployed/feedback.tsv --expect-feedback-sha256 "$EXPECTED_FEEDBACK_SHA256"` to the server command. You can also pin feedback independently. After intentional edits, approve the revised TSV and update the expected digest before restarting the service.

To check the same approved files offline before rollout, run:

```sh
java -jar build/music-recommender.jar validate --format json \
    --tracks deployed/tracks.tsv --expect-tracks-sha256 "$EXPECTED_TRACKS_SHA256" \
    --listens deployed/listens.tsv --expect-history-sha256 "$EXPECTED_HISTORY_SHA256" \
    --feedback deployed/feedback.tsv --expect-feedback-sha256 "$EXPECTED_FEEDBACK_SHA256"
```

Supply any subset of the three checksum options. A mismatch exits 1, identifies the file and both digests on stderr, and leaves stdout empty. For chronological preflight, use `--expect-events-sha256` with the recorded SHA-256 of the approved events TSV. You can also supply the catalog checksum. The event validator rejects history and feedback pins. Pass the same approved catalog and event digests to both commands. Scoring checks the catalog before opening the event file. The catalog pin can also be used on its own with either chronological or aggregate evaluation.

```sh
java -jar build/music-recommender.jar validate --events examples/chronological-plays.tsv \
    --tracks examples/tracks.tsv --expect-tracks-sha256 "$EXPECTED_TRACKS_SHA256" \
    --expect-events-sha256 "$EXPECTED_EVENTS_SHA256" --format json
java -jar build/music-recommender.jar evaluate --events examples/chronological-plays.tsv \
    --tracks examples/tracks.tsv --expect-tracks-sha256 "$EXPECTED_TRACKS_SHA256" \
    --cutoff 2026-01-01T00:00:00Z --limit 3 --expect-events-sha256 "$EXPECTED_EVENTS_SHA256" --format json
```

To reproduce a listener’s ranking offline, use the same approved digests and files as the deployed service. The feedback check covers every listener’s rows, including those that do not affect this ranking.

```sh
java -jar build/music-recommender.jar recommend maya --format json \
    --tracks deployed/tracks.tsv --expect-tracks-sha256 "$EXPECTED_TRACKS_SHA256" \
    --listens deployed/listens.tsv --expect-history-sha256 "$EXPECTED_HISTORY_SHA256" \
    --feedback deployed/feedback.tsv --expect-feedback-sha256 "$EXPECTED_FEEDBACK_SHA256"
```

For aggregate evaluation, pass the same approved catalog and history digests to preflight and scoring:

```sh
check_inputs() {
    java -jar build/music-recommender.jar "$1" --format json \
        --tracks deployed/tracks.tsv --expect-tracks-sha256 "$EXPECTED_TRACKS_SHA256" \
        --listens deployed/listens.tsv --expect-history-sha256 "$EXPECTED_HISTORY_SHA256"
}
check_inputs validate && check_inputs evaluate
```

To compare an aggregate history import with the source’s play total, run `java -jar build/music-recommender.jar validate --total-plays --format json`. The `totalPlays` field sums the `plays` column, while `listeningRows` counts listener-track rows. Compare `totalPlays` with the label-free `music_history_plays` gauge at `/metrics` after restarting the server with the same catalog and history files. A header-only history reports zero plays. Use this flag with aggregate history only. Combining it with `--events` produces a usage error.

To count distinct listeners in aggregate listening history before deployment, run `java -jar build/music-recommender.jar validate --history-listeners --format json`. Compare `historyListeners` with the server’s `music_history_listeners` gauge. Each listener with a history row counts once across tracks. Feedback-only listeners are excluded. This option applies to aggregate history and rejects `--events`.

To verify the size of a feedback import, run `java -jar build/music-recommender.jar validate --feedback feedback.tsv --feedback-count --format json`. The `feedbackRows` field counts data rows, including repeated listener-track pairs. A header-only file reports zero. Omit `--format json` for a text report.

To preview the server’s `music_feedback_exclusions` gauge before restart, run `validate --feedback feedback.tsv --feedback-exclusions --format json`. The `feedbackExclusions` field counts distinct listener-track pairs. Add `--feedback-count` to see both counts: two rows for Maya hiding the same track and one for Theo hiding it produce three rows and two exclusions. Add `--feedback-listeners` to count the people affected by the feedback file. In this example, `feedbackListeners` is 2. Hiding another track for Maya increases the exclusion count while the listener count stays at 2.

To check how many distinct catalog tracks appear in the aggregate listening history, run the following command. Compare `tracksWithHistory` with `tracks` to spot a partial import. Multiple listeners playing the same track count once.

```sh
java -jar build/music-recommender.jar validate --catalog-coverage --format json --listens examples/listens.tsv
```

From the repository root, start the server with the example dataset. Port `0` lets the operating system choose an available loopback port.

```sh
make build
java -jar build/music-recommender.jar serve --port 0
```

If startup fails, use the error on stderr to choose a recovery step.

- If the requested loopback port is already in use, restart with `--port 0` and use the newly printed URL. The existing listener keeps its port.
- If the catalog is missing, check the reported path relative to the working directory, or pass an existing catalog with `--tracks /path/to/tracks.tsv`.
- If an input file reports an encoding error, re-export the named TSV as UTF-8 from its source, then restart with the corrected file.
- If the history is malformed, inspect the reported line in the `--listens` file. Use tab-separated fields, a catalog track ID, and a positive integer play count, then restart the server.

On SIGTERM the server closes its listening socket and gives active exchanges up to one second to finish before closing their connections and stopping the workers.

In a second terminal, paste the URL printed after `Listening on` at the prompt. This request returns Maya’s top unheard track.

```sh
printf 'Server URL: '
read -r base_url
curl -fsS "${base_url}/recommendations?user=maya&limit=1"
```

```json
{"recommendations":[{"id":"t03","title":"Last Train in Violet","artist":"Copper Meridian","genre":"Breakbeat","score":0.5058485492490495,"explanation":"Matches a genre you play: Breakbeat"}]}
```

After startup, `curl -fsS "${base_url}/ready"` returns `{"status":"ready"}` when the model is loaded and the HTTP service is accepting requests. For a headers-only probe, run `curl --fail --head "${base_url}/ready"` and check for HTTP 200. Both readiness methods and the metrics endpoint send `Cache-Control: no-store` so each probe or scrape reaches the running process.

To check the deployed ranking defaults, run `curl -fsS "${base_url}/metrics" | grep '^music_recommendation_default_'`. The `music_recommendation_default_limit` gauge reports the startup result limit (5 by default). The `music_recommendation_default_max_per_artist` gauge reports the supplied per-artist cap, or 0 for unlimited when the option was omitted. Request overrides affect only that ranking.

The `music_http_active_workers` gauge estimates how many of the two HTTP pool threads are executing tasks. A metrics scrape can itself occupy one worker. Tasks running on the submitting thread are excluded.

The `music_http_queue_depth` gauge reports how many HTTP tasks are waiting for a worker at scrape time. A depth of 1 means one task is queued in addition to any tasks already running.

The `music_http_caller_runs_total` counter starts at zero. When both HTTP workers are busy and their 32-task queue is full, the submitting thread runs the next task itself. An increase counts one such fallback for any HTTP endpoint. Tasks processed by a worker or discarded after shutdown do not increment the counter.

The `music_catalog_tracks` and `music_listening_rows` gauges report the number of catalog tracks and aggregated listening rows in the running snapshot. A listener who played one track ten times contributes one listening row. The `music_catalog_tracks_with_history` gauge counts each catalog track with at least one listening row once, even if several listeners played it. Compare it with `music_catalog_tracks` to check snapshot coverage. A header-only history gives zero covered tracks. The `music_history_listeners` gauge counts each distinct listener ID with at least one row in the loaded history. A header-only history gives zero. Feedback entries and incoming requests do not add listeners to this gauge.

The `music_feedback_exclusions` gauge counts distinct listener-track pairs loaded at startup. Repeated rows for one pair count once. Two listeners hiding the same track count as two exclusions. The `music_feedback_listeners` gauge counts distinct listeners with at least one loaded exclusion. Compare it with `feedbackListeners` from `validate --feedback feedback.tsv --feedback-listeners --format json` using the same feedback file. Both gauges are zero when feedback is omitted or the file contains only a header.

Scrape `curl -fsS "${base_url}/metrics"` for recommendation request counts since startup. For example, after two successful recommendation requests and one invalid request:

```text
# HELP music_recommendation_requests_total Successful recommendations and query validation failures. Excludes probes and routing errors.
# TYPE music_recommendation_requests_total counter
music_recommendation_requests_total{status="200"} 2
music_recommendation_requests_total{status="400"} 1
```

The `music_server_start_time_seconds` gauge gives the Unix timestamp, in whole seconds, when the HTTP server instance started. Compare it across scrapes to identify a restart when interpreting request counters. Requests and scrapes leave the timestamp unchanged.

The counter `music_recommendation_tracks_total` starts at zero per server and counts the tracks in each successful ranking. A request for ten tracks that returns three adds three. To calculate the average number returned per successful request over five minutes, including empty rankings, use:

```promql
sum(rate(music_recommendation_tracks_total{job="music-recommender"}[5m]))
/
(sum(rate(music_recommendation_requests_total{job="music-recommender",status="200"}[5m])) > 0)
```

The unlabeled counter `music_recommendation_empty_results_total` starts at zero and counts successful recommendation requests that returned no tracks. For example, a listener who has played the entire catalog increments both this counter and the HTTP 200 counter.

Only GET requests to `/recommendations` contribute to these counters. Scrapes and readiness checks leave the counts unchanged.

To monitor the fraction of successful requests that returned no tracks over the last five minutes, replace `music-recommender` in both selectors with your Prometheus scrape job:

```promql
sum(rate(music_recommendation_empty_results_total{job="music-recommender"}[5m]))
/
(sum(rate(music_recommendation_requests_total{job="music-recommender",status="200"}[5m])) > 0)
```

Both sums cover the same service instances. The comparison keeps the successful request rate as the denominator when it is positive and omits the result when it is zero. For example, with one catalog track already played by Maya, a request for Maya returns no tracks and a request for a new listener returns one. With those two successes in the same scrape interval, the fraction is 1/2 (50%). A request with `limit=0` increments only the 400 counter and leaves the fraction unchanged.

The `music_recommendation_duration_seconds` histogram times each recommendation from handler entry through preparation of its success or error response, before the network write. Its inclusive upper bounds are 1, 5, 10, 25, 50, 100, 250, 500, and 1000 milliseconds, plus infinity. To estimate the 95th percentile in seconds across all instances of one scrape job over five minutes, replace `music-recommender` with that job’s label value in the query below.

```promql
histogram_quantile(0.95, sum by (le) (rate(music_recommendation_duration_seconds_bucket{job="music-recommender"}[5m])))
```

To identify the build serving that port, run `curl -fsS "${base_url}/version"`. The JSON `revision` field contains the same value as the running JAR’s `--version` command, including `unknown` for builds without revision metadata.

To personalize a new listener’s list with two favorites and return at most one song per artist, use the same server URL:

```sh
curl -fsS "${base_url}/recommendations?user=new&limit=5&seed-track=t01&seed-track=t04&max-per-artist=1"
```

Both options apply only to this request. Each favorite must be a catalog track ID, and the artist limit must be a positive integer.

Successful `GET /recommendations` responses and query validation errors include `Cache-Control: no-store` so HTTP caches do not retain listener-specific results or errors.

Use the listener ID as it appears in the loaded dataset. For a recommendation CLI lookup where the ID starts with two hyphens, use `--listener=ID` in the listener position. For example, `java -jar build/music-recommender.jar recommend --listener=--help --limit 1 --format json` ranks tracks for the listener named `--help`. Listener IDs must fit in one TSV field. The recommendation CLI and HTTP API reject tabs, carriage returns, line feeds, and leading or trailing whitespace. Interior spaces are valid.

For a listener such as `André + Co`, pass the UTF-8 ID to curl as a quoted value. Use the server URL from the second terminal above.

```sh
listener='André + Co'
curl -fsS --get --data-urlencode "user=$listener" "$base_url/recommendations"
```

Curl encodes the literal plus as `%2B`. A bare `+` in the query represents a space, so it can select a different listener. Malformed UTF-8 in a query parameter returns HTTP 400 with `{"error":"Query parameter contains invalid UTF-8"}`.

To use the artist cap from an offline evaluation as the server default, start the demo from the repository root:

```sh
java -jar build/music-recommender.jar serve --port 8080 --limit 5 --max-per-artist 1
```

Requests to `/recommendations?user=maya` now return at most one track per artist. Adding `&max-per-artist=2` overrides the cap for that request. Omitting the startup option keeps the default unlimited.

If a parameter name is misspelled, the service returns HTTP 400 with a JSON error. For example, `limti=1` produces `{"error":"Unknown query parameter 'limti'"}`. Correct it to `limit=1` and retry. Supply `user`, `limit`, and `max-per-artist` at most once each. Repeating one returns HTTP 400 and names the duplicate. Only `seed-track` may repeat.

## Supply your own music

Pass a track catalog and aggregated play counts as UTF-8 tab-separated files. The defaults are [examples/tracks.tsv](examples/tracks.tsv) and [examples/listens.tsv](examples/listens.tsv), relative to the working directory.

| File | Header fields, in order | Each row represents |
| --- | --- | --- |
| Tracks | `id`, `title`, `artist`, `genre` | One song with a unique ID |
| Listens | `user_id`, `track_id`, `plays` | One listener's total plays of one catalog track |

Use the exact headers with a tab between fields. Every field is required. Counts must be positive 32-bit integers. IDs are case-sensitive. A listening file containing only the header is valid.

```sh
java -jar build/music-recommender.jar recommend listener-42 \
  --tracks /path/to/tracks.tsv --listens /path/to/listens.tsv --limit 10
```

To personalize a first visit, run `java -jar build/music-recommender.jar recommend newcomer --seed-track t01 --limit 5`. On the demo catalog, choosing *Platform After Rain* moves *Last Train in Violet* ahead of the popularity leader, *Slow Hours Market*. Repeat `--seed-track` to add more favorites. For a catalog ID beginning with two hyphens, attach the ID with an equals sign, as in `recommend newcomer --seed-track=--help`. Both seed forms can appear in the same request. Supply each other value-taking CLI option at most once. Each distinct favorite counts once for this request unless the listener already has plays for it, in which case their stored count applies.

To request at most one track per artist, run `java -jar build/music-recommender.jar recommend maya --limit 5 --max-per-artist 1`. The cap applies to personalized and popularity rankings, matches artist names case-insensitively, and can yield a shorter list when too few artists qualify. Java callers can use `model.recommend("maya", 5, 1)`.

### Hide tracks using a feedback file

Pass `--feedback FILE` to `recommend` to skip tracks for a particular listener. The UTF-8 TSV has two columns, `user_id` and `track_id`, with one hidden pair per row. From the repository root, try:

```sh
java -jar build/music-recommender.jar hide maya t04 --feedback example-feedback.tsv
java -jar build/music-recommender.jar recommend maya --feedback example-feedback.tsv
```

To check the catalog before changing feedback, pass the SHA-256 digest recorded for the approved catalog. Both commands verify the catalog before opening the feedback file or its writer lock.

```sh
java -jar build/music-recommender.jar hide maya t04 --feedback example-feedback.tsv \
    --tracks examples/tracks.tsv --expect-tracks-sha256 "$EXPECTED_TRACKS_SHA256"
java -jar build/music-recommender.jar unhide maya t04 --feedback example-feedback.tsv \
    --tracks examples/tracks.tsv --expect-tracks-sha256 "$EXPECTED_TRACKS_SHA256"
```

For a listener ID beginning with two hyphens, use the same literal spelling as for recommendations. These commands hide and then restore track `t04` for the listener named `--help`:

```sh
java -jar build/music-recommender.jar hide --listener=--help t04 --feedback example-feedback.tsv
java -jar build/music-recommender.jar unhide --listener=--help t04 --feedback example-feedback.tsv
```

For a catalog track whose ID starts with two hyphens, put `--track=ID` in the track position. For example, `hide maya --track=--help --feedback example-feedback.tsv` hides the track named `--help` for Maya. Use the same arguments with `unhide` to restore it.

If the feedback directory is missing, create its parent directory and retry the same command. For example, run `mkdir -p state` before using `--feedback state/feedback.tsv`. The first successful hide creates the file. For directory permissions and the purpose of the persistent `feedback.tsv.lock` file, see the [packaged feedback guide](docs/QUICKSTART.md#hide-and-restore-a-track).

Maya's list skips *Paper Constellation* and fills the slot with the next eligible track. Other listeners can still receive it. Run `unhide maya t04 --feedback example-feedback.tsv` with the same JAR to restore the track. Its rank still depends on Maya’s listening history. Repeating either command is safe.

To serve recommendations using the same exclusions, start the server from the repository root:

```sh
java -jar build/music-recommender.jar serve --port 8080 --feedback example-feedback.tsv
```

From another terminal, run `curl -fsS 'http://127.0.0.1:8080/recommendations?user=maya&limit=5'`. The server reads the feedback file at startup and applies only the requested listener’s exclusions. Restart it after changing the file to load the new feedback.

### Measure HTTP request time with feedback exclusions

From the repository root, use JDK 17 or newer, GNU Make, and Python 3 to run the benchmark:

```sh
make build
python3 benchmarks/HttpFeedback.py
```

The script starts a loopback server with a temporary catalog of 20,001 tracks and an empty listening history. The `filtered` listener has hidden every track except `00000`. Before timing, the script requests two recommendations. It checks that `unfiltered` receives `00000` and `00001`, and that `filtered` receives only `00000`. The timed requests ask for one track, so both listeners receive the same ranking.

After 15 warmup requests per listener, the script prints two lines:

```text
unfiltered: 30 samples, median ... ms, p95 ... ms per request
filtered: 30 samples, median ... ms, p95 ... ms per request
```

Each summary covers 30 measured requests for that listener. The nearest-rank p95 is the 29th value in ascending order (rank rounded up), so only one observation lies above that rank. With so few samples, tail estimates can vary substantially between runs. Elapsed time includes establishing the loopback connection, serving the ranking, and reading the full response body. Use the medians to compare end-to-end request times on the same machine. They do not isolate model latency or define a pass/fail threshold.

## Ranking

The engine excludes tracks the listener has already played. For each remaining track it computes a weighted sum. The explanation names the largest contribution.

| Weight | Signal | Calculation |
| ---: | --- | --- |
| 45% | Similar listeners | Cosine similarity on log-weighted play counts. Each neighbor contributes its similarity times its normalized weight for the candidate. Divide the sum by the total similarity, with a minimum divisor of one. |
| 25% | Genre | Share of the listener's log-weighted plays in the track's genre |
| 20% | Artist | Share of the listener's log-weighted plays for the track's artist |
| 10% | Popularity | Log of one plus total track plays, divided by the same value for the most-played track |

Log weighting uses `log(1 + plays)` to soften the influence of repeated plays. Artist and genre matching ignore case. A new listener who supplies no favorite tracks gets the popularity ranking with ties broken by track ID. If the dataset also has no listening history, every popularity score is zero. The model runs in memory. It skips peer scoring if the listener’s history, favorites and hidden tracks leave no eligible tracks, or if a first-time listener’s favorites have no recorded plays.

### Measure queries that skip peer scoring

From the repository root with JDK 17 or newer, run:

```sh
make build
java -cp build/music-recommender.jar benchmarks/PeerScanCases.java
```

The benchmark compares one peer with 20,000 peers. On a two-track catalog, it checks that a returning listener who has heard every played track can still receive the unplayed track. For a returning listener, it checks that either seeding or hiding the last unheard track leaves no recommendations. For a new listener who seeds an unplayed track, it checks that the other track is recommended. A three-track case hides the only played candidate and checks that the remaining unplayed track is recommended. The `exclusive` case gives the listener one track and all peers a different track. At construction the model records the first listener for each played track in a temporary map and retains a set of listeners who share at least one track. Building the index takes one pass over the history. An unseeded request checks membership once. A favorite played by another listener can still introduce overlap. Each row reports the expected IDs and the median of 101 queries after 50 warmups. Model construction and result checks are outside the timed query.

## Evaluate recommendations

To score the same artist cap used for recommendations, run `java -jar build/music-recommender.jar evaluate --limit 5 --max-per-artist 1 --format json`. Both the personalized and popularity rankings skip additional tracks by an artist before scoring the top five. Artist names are matched case-insensitively. The same option works with chronological evaluation. JSON reports record an explicitly supplied cap in `maxPerArtist`.

`evaluate --limit K` hides one track per listener who has played at least two distinct tracks. It sorts each listener's track IDs and uses the listener ID to seed a reproducible choice. Both rankings use the same training data with all held-out plays removed. Both exclude tracks the listener still has in training.

**HitRate@K** is the fraction of eligible listeners whose hidden track appears in their top K. **MRR@K** averages the reciprocal of its rank, counting a miss as zero. This split measures recovery of a known interest.

To evaluate the next new track each listener discovers, use a UTF-8 TSV with one play per row and columns `user_id`, `track_id`, and `played_at`. Both timestamps and the cutoff take an explicit UTC offset. Check the event file against the catalog before choosing a cutoff:

```sh
java -jar build/music-recommender.jar validate --events examples/chronological-plays.tsv
```

With `--format json`, the event summary is `{"tracks":14,"events":6,"earliestUtc":"2025-12-31T23:58:00Z","latestUtc":"2026-01-01T00:02:00Z"}`. Both timestamps are `null` for a header-only file.

To check coverage before evaluation, run `java -jar build/music-recommender.jar validate --events examples/chronological-plays.tsv --catalog-coverage --format json`. The example reports `tracksWithEvents` as 5. Each track counts once across all listeners and timestamps. A header-only event file gives zero.

To count listeners, add `--event-listeners` to the validation command above. The six demo events represent three distinct listeners. At the midnight UTC cutoff below, the chronological report accounts for all three: one eligible listener, one missing training history, and one missing a discovery. For your own feed, compare `eventListeners` with the sum of `eligibleListeners`, `missingTraining`, and `missingDiscovery` from evaluation of the same file.

The shipped example reports 14 tracks and 6 play events spanning `2025-12-31T23:58:00Z` through `2026-01-01T00:02:00Z`. Choose a cutoff after the earliest play and at or before the latest to have data on both sides of the split. A header-only file reports an empty UTC range. Add `--tracks FILE` for a different catalog. To score the example at the start of 2026:

```sh
java -jar build/music-recommender.jar evaluate --events examples/chronological-plays.tsv --cutoff 2026-01-01T00:00:00Z --limit 3
```

Both rankings train on plays strictly before the cutoff. In this example, Maya discovers two tracks at the cutoff. Track ID breaks the tie, making `t03` her target. Personalization ranks it first and popularity ranks it third, giving both a HitRate@3 of 1 and MRR@3 values of 1 and 1/3 respectively. Lee only repeats a track and the newcomer has no training plays, so both are skipped.

### JSON evaluation reports

Use the packaged CLI to capture both models’ scores in one JSON object.

```sh
java -jar build/music-recommender.jar evaluate --format json --limit 3
```

```json
{"mode":"aggregate","limit":3,"eligibleListeners":6,"insufficientHistory":0,"personalized":{"hitRate":0.5,"mrr":0.25},"popularity":{"hitRate":0.6666666666666666,"mrr":0.5833333333333334}}
```

In aggregate mode, `insufficientHistory` counts listeners with only one distinct track, regardless of play count. Add it to `eligibleListeners` to get the number of listeners represented in the input. Only eligible listeners contribute to the ranking metrics.

Adding `--format json` to the chronological example sets `mode` to `chronological` and includes integer counts `missingTraining` and `missingDiscovery`. The chronological report also records the effective `cutoff` as a UTC timestamp. For example, `2025-12-31T19:00:00-05:00` is reported as `2026-01-01T00:00:00Z`. In either mode, zero eligible listeners yields JSON `null` for each model’s hit rate and MRR. The default format is `text`.

## Use from Java

Add `build/music-recommender.jar` to your classpath. A single model can serve multiple listeners from the same snapshot.

```java
import java.nio.file.Path;
import music.MusicData;
import music.Recommender;

// Inside a method that can throw IOException:
var data = MusicData.load(Path.of("examples/tracks.tsv"), Path.of("examples/listens.tsv"));
var model = new Recommender(data);

for (var pick : model.recommend("maya", 5)) {
    System.out.println(pick.track().title() + " — " + pick.reason());
}
```

To evaluate the demo with at most one track per artist in each top-three ranking, run this from the repository root after `make build`. Both the personalized model and popularity baseline use the cap. The chronological example streams the events TSV and needs only the catalog and events files.

```sh
jshell --class-path build/music-recommender.jar <<'EOF'
import music.*;
import java.nio.file.Path;
import java.time.Instant;
var data = MusicData.load(Path.of("examples/tracks.tsv"), Path.of("examples/listens.tsv"));
var summary = Evaluator.evaluateAggregate(data, 3, 1);
System.out.println(summary.rankings());
System.out.println("Skipped for insufficient history: " + summary.insufficientHistory());
var events = Path.of("examples/chronological-plays.tsv");
System.out.println(Evaluator.evaluateDiscoveryFiles(Path.of("examples/tracks.tsv"), events, Instant.parse("2026-01-01T00:00:00Z"), 3, 1));
/exit
EOF
```

To interpret the aggregate summary, check both counts. An empty history gives zero for both `summary.rankings().listeners()` and `summary.insufficientHistory()`. If the first is zero and the second is positive, the history contains listeners, but each played only one distinct track. Repeated plays of one track still count as one distinct track.
