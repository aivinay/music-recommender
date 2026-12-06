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
