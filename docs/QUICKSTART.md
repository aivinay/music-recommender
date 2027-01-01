# Run the Music Recommender demo

Extract the ZIP and open a terminal in the directory containing `music-recommender.jar`. Keep `examples/` and `reports/` alongside the JAR. Use Java 17 or newer.

Verify the files before running the demo. Each entry should report `OK`.

```sh
sha256sum -c music-recommender.jar.sha256
```

On macOS, use `shasum -a 256 -c music-recommender.jar.sha256`.

To see Maya’s three highest-ranked unheard tracks, run:

```sh
java -jar music-recommender.jar recommend maya --limit 3
```

## Choose a favorite for a first visit

The demo listener `newcomer` has no listening history. Run these commands from the extracted directory to see how choosing *Platform After Rain* (`t01`) changes the ranking:

```sh
java -jar music-recommender.jar recommend newcomer --limit 3
java -jar music-recommender.jar recommend newcomer --limit 3 --seed-track t01
java -jar music-recommender.jar recommend newcomer --limit 3
```

The first ranking follows popularity: `t09`, `t01`, `t02`. With the favorite, the demo recommends three other breakbeat tracks: `t02`, `t03`, `t14`. The favorite applies only to that invocation. The third command returns the original three tracks in their original order.

## Hide and restore a track

Maya’s top three tracks start as `t03`, `t10`, and `t14`. From the extracted directory, run this example with jq and Python 3 installed. It keeps feedback in a temporary directory and removes it when the example finishes.

```sh
(
    set -eu
    state=$(mktemp -d)
    trap 'rm -rf "$state"' EXIT
    catalog_sha=$(awk '$2 == "examples/tracks.tsv" {print $1}' music-recommender.jar.sha256)
    feedback="$state/feedback.tsv"
    report="$state/ranking.json"

    java -jar music-recommender.jar hide maya t03 --feedback "$feedback" \
        --expect-tracks-sha256 "$catalog_sha"
    java -jar music-recommender.jar recommend maya --limit 3 --feedback "$feedback" --format json > "$report"
    jq -c '[.recommendations[].id]' "$report"

    java -jar music-recommender.jar unhide maya t03 --feedback "$feedback" \
        --expect-tracks-sha256 "$catalog_sha"
    java -jar music-recommender.jar recommend maya --limit 3 --feedback "$feedback" --format json > "$report"
    python3 compare-reports.py reports/maya.json "$report"
)
```

With `t03` hidden, the first command that prints a result shows `["t10","t14","t04"]`. After restoring `t03`, the comparison prints `true` if the full ranking matches, including scores and explanations.

Both writes use the catalog digest from the manifest you verified above. If the bytes of `examples/tracks.tsv` change, the command exits 1, reports the expected and actual digests, and leaves feedback untouched. Restore the catalog from the verified package before retrying.

For persistent feedback, keep `feedback.tsv` and its sibling `feedback.tsv.lock` together. The TSV stores the exclusions. After the last exclusion is removed, it contains only the header. Each `hide` or `unhide` process takes a lock on the sibling file so concurrent updates run one at a time. The lock file remains after the command exits. Leave it in place while writers may run, even when it appears idle.

Give the writer access to create files in the containing directory and rename them there. It writes the updated TSV to a temporary file in that directory, then atomically replaces `feedback.tsv`.

### Diagnose a rejected feedback file

Run this example from the extracted demo directory. It creates a temporary feedback file with two identical rows, validates it against the bundled catalog, then adds an invalid row.

```sh
(
    set -eu
    state=$(mktemp -d)
    trap 'rm -rf "$state"' EXIT
    feedback="$state/feedback.tsv"
    printf 'user_id\ttrack_id\nmaya\tt03\nmaya\tt03\n' > "$feedback"
    java -jar music-recommender.jar validate --feedback "$feedback" \
        --feedback-count --feedback-exclusions --format json

    printf 'maya\tmissing-track\n' >> "$feedback"
    java -jar music-recommender.jar hide maya t03 --feedback "$feedback"
)
```

The validation report shows `feedbackRows` of 2 and `feedbackExclusions` of 1. Both rows hide the same track for the same listener. The final command exits 1 even though Maya already hid `t03`: a repeated hide checks every feedback row before it can succeed. The diagnostic ends with `feedback.tsv:4: Unknown track ID 'missing-track'`. For your own file, inspect the reported line (the header is line 1), check its track ID against the catalog, and rerun validation after correcting it.

## Validate listening history before serving it

From the extracted directory, check the listening history against the catalog. To check your own history, replace the path after `--listens`.

```sh
java -jar music-recommender.jar validate --tracks examples/tracks.tsv \
    --listens examples/listens.tsv --catalog-coverage --format json
```

The demo reports 14 catalog tracks and 24 listening rows. Its `tracksWithHistory` count of 13 means that 13 distinct catalog tracks appear in at least one row.

To see how to find a bad row, add an unknown track to a temporary copy of the demo history.

```sh
(
    history=$(mktemp) || exit 1
    trap 'rm -f "$history"' EXIT
    cp examples/listens.tsv "$history" &&
        printf 'maya\tmissing-track\t1\n' >> "$history" &&
        java -jar music-recommender.jar validate --listens "$history" --format json
)
```

This example exits 1. The error on stderr gives the temporary file path, line 26 and the unknown track ID `missing-track`. For your own file, use the reported line number to find the row and check its track ID against the catalog.

## Check the HTTP service

With just the Java executable and JAR arguments, the script allows five seconds for the CLI to report its revision before starting the HTTP server.

After the HTTP checks pass, the script sends SIGTERM to its server and waits up to five seconds for it to exit. If the deadline expires, the script stops the server with SIGKILL and reports failure.

The startup check uses Bash, curl, Python 3, and standard Unix utilities. Open the GitHub Actions run listed as `build.run_url` in `build-info.txt`. In the repository’s **Actions → Java CI** history, confirm the run and its branch against `source.ref` in the file. Use the commit linked on the run summary as the independent source of the expected revision. A candidate run shows a branch under `ci/`. A published run shows `main`. Follow the commit link and copy its full SHA. Paste that SHA at the prompt below in the extracted directory. The first two checks compare the run’s SHA with the package metadata and the JAR before the HTTP check starts.

```sh
printf 'Expected commit SHA: '
IFS= read -r expected_sha && test -n "$expected_sha" &&
    grep -Fx "source.sha = $expected_sha" build-info.txt &&
    test "$(java -jar music-recommender.jar --version)" = "$expected_sha" &&
    bash packaged-readiness.sh java music-recommender.jar "$expected_sha"
```

The check starts a temporary loopback server, verifies readiness and the running revision, then stops it. A successful check exits 0. A revision mismatch prints the actual and expected revisions and exits nonzero.

To also compare Maya’s complete HTTP ranking with the bundled report, run:

```sh
bash packaged-readiness.sh java music-recommender.jar "$expected_sha" reports/maya.json
```

To check the loaded demo data as well as Maya’s ranking, run the same command with `--demo-metrics`:

```sh
bash packaged-readiness.sh java music-recommender.jar "$expected_sha" reports/maya.json --demo-metrics
```

The script expects one unlabeled sample each for `music_catalog_tracks 14` and `music_listening_rows 24`. It also checks that `music_recommendation_tracks_total` equals the number of tracks in the verified HTTP ranking (three for the bundled demo). A missing, duplicated, labeled, or incorrect sample makes the command exit nonzero and print the metric name, expected value, and received samples. For custom data, use the readiness-and-revision command above with just Java, the JAR, and the expected SHA.

## Reproduce the evaluation reports

Both evaluations compare personalized recommendations with a popularity ranking at a limit of three tracks. In a POSIX shell in the extracted directory, define this helper. It runs the evaluation, checks its exit status, and uses Python 3 to compare the complete JSON report with the bundled reference. A repeated field in either file makes the comparison fail, even when the last value matches.

```sh
compare_evaluation() (
    reference=$1
    shift
    report=$(mktemp) || exit $?
    trap 'rm -f "$report"' 0
    trap 'exit 1' HUP INT TERM
    java -jar music-recommender.jar evaluate --limit 3 --format json "$@" > "$report" || exit $?
    python3 compare-reports.py "$reference" "$report"
)
```

The aggregate evaluation holds out one known track per eligible listener and measures whether the ranking recovers it.

```sh
compare_evaluation reports/aggregate.json
```

The chronological evaluation predicts each eligible listener’s first new track at or after midnight UTC on January 1, 2026, using earlier plays for training.

```sh
compare_evaluation reports/chronological.json \
    --events examples/chronological-plays.tsv --cutoff 2026-01-01T00:00:00Z
```

Each comparison prints `true` when the evaluation succeeds and its report matches. If Java fails, the helper returns Java’s exit status and leaves its diagnostic on stderr.

## Choose a cutoff for your event file

Inspect the event timestamps before choosing a cutoff. Substitute your event file for the demo path when using your own data.

```sh
java -jar music-recommender.jar validate --events examples/chronological-plays.tsv --format json
```

The six demo plays span `2025-12-31T23:58:00Z` to `2026-01-01T00:02:00Z` (`earliestUtc` and `latestUtc`). A listener needs training history strictly before the cutoff and a play of a previously unheard track at or after it. At midnight UTC, Maya meets both conditions. Lee has training history but repeats a track, and the newcomer has no earlier plays.

Move the cutoff one second past the last event to see what happens when all plays fall on the training side.

```sh
java -jar music-recommender.jar evaluate --events examples/chronological-plays.tsv \
    --cutoff 2026-01-01T00:02:01Z --limit 3 --format json
```

The report shows `missingDiscovery` of 3 and `eligibleListeners` of 0. Both models report `null` for hit rate and mean reciprocal rank because there are no discoveries to score.

## Verify approved inputs from Java

For a reproducible discovery evaluation, obtain both expected SHA-256 values from your approved dataset manifest. The evaluator checks each TSV as it reads it. A catalog mismatch stops evaluation before it opens the events file. Either pin can be `null` when that file does not need verification.

Save the following as `PinnedDiscovery.java` in the extracted package directory. It requires both pins and prints the report only after verification succeeds.

```java
import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import music.Evaluator;

class PinnedDiscovery {
    public static void main(String[] args) throws IOException {
        if (args.length != 2) {
            throw new IllegalArgumentException("Supply the approved catalog and event SHA-256 values");
        }
        var report = Evaluator.evaluateDiscoveryFiles(
                Path.of("examples/tracks.tsv"), Path.of("examples/chronological-plays.tsv"),
                Instant.parse("2026-01-01T00:00:00Z"), 3, 1, args[0], args[1]);
        System.out.println(report);
    }
}
```

With a JDK 17 or newer, set `TRACKS_SHA256` and `EVENTS_SHA256` to the approved values and run the example from the package directory.

```sh
java --class-path music-recommender.jar PinnedDiscovery.java \
    "${TRACKS_SHA256:?set the approved catalog digest}" \
    "${EVENTS_SHA256:?set the approved event digest}"
```

For the bundled files, the report counts one eligible listener, one listener missing training history, and one missing a discovery.

### Load a catalog and aggregate listening history

For aggregate evaluation, obtain the approved SHA-256 values for `tracks.tsv` and `listens.tsv` from your dataset manifest. Save this client as `PinnedAggregate.java` in the extracted package directory. `MusicData.load` checks each file during parsing. A catalog mismatch stops the load before the history file is opened. Pass `null` for either digest to verify only the other file.

```java
import java.io.IOException;
import java.nio.file.Path;
import music.MusicData;

class PinnedAggregate {
    public static void main(String[] args) throws IOException {
        if (args.length != 2) {
            throw new IllegalArgumentException("Supply the approved catalog and history SHA-256 values");
        }
        var data = MusicData.load(Path.of("examples/tracks.tsv"), Path.of("examples/listens.tsv"),
                args[0], args[1]);
        System.out.printf("%d tracks, %d history rows%n", data.tracks().size(), data.history().size());
    }
}
```

Set `TRACKS_SHA256` and `HISTORY_SHA256` to those manifest values and run the client with JDK 17 or newer.

```sh
java --class-path music-recommender.jar PinnedAggregate.java \
    "${TRACKS_SHA256:?set the approved catalog digest}" \
    "${HISTORY_SHA256:?set the approved aggregate history digest}"
```

The bundled dataset prints `14 tracks, 24 history rows`. A checksum mismatch reports the input path and the expected and actual digests.
