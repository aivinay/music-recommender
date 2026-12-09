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

## Check the HTTP service

The startup check uses Bash, curl, Python 3, and standard Unix utilities. Copy the full commit SHA from the **main push** in GitHub Actions that produced this ZIP. Paste it at the prompt in the same terminal.

```sh
printf 'Expected commit SHA: '
IFS= read -r expected_sha && test -n "$expected_sha" &&
    bash packaged-readiness.sh java music-recommender.jar "$expected_sha"
```

The check starts a temporary loopback server, verifies readiness and the running revision, then stops it. A successful check exits 0. A revision mismatch prints the actual and expected revisions and exits nonzero.

To also compare Maya’s complete HTTP ranking with the bundled report, install jq and run:

```sh
bash packaged-readiness.sh java music-recommender.jar "$expected_sha" reports/maya.json
```

## Reproduce the evaluation reports

Both evaluations compare personalized recommendations with a popularity ranking at a limit of three tracks. From the extracted directory, define this helper to compare each JSON result with its bundled reference. It requires jq and reads the reference file without modifying it.

```sh
matches_report() {
    jq -es --slurpfile reference "$1" 'length == 1 and . == $reference'
}
```

The aggregate evaluation holds out one known track per eligible listener and measures whether the ranking recovers it. Compare the result with `reports/aggregate.json`:

```sh
java -jar music-recommender.jar evaluate --limit 3 --format json |
    matches_report reports/aggregate.json
```

The chronological evaluation trains on plays before midnight UTC on January 1, 2026. It measures whether the ranking predicts each eligible listener’s first new track at or after that cutoff. Compare the result with `reports/chronological.json`:

```sh
java -jar music-recommender.jar evaluate --limit 3 --format json \
    --events examples/chronological-plays.tsv --cutoff 2026-01-01T00:00:00Z |
    matches_report reports/chronological.json
```

Each comparison prints `true` and exits successfully when the result matches.
