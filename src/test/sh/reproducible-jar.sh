#!/usr/bin/env bash
set -eu

# Compare the tested artifact with a later build from a separate source directory.
# The exported REVISION supplies the same metadata to this copy without .git.
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
mkdir -p "$work/src"
cp Makefile "$work/"
cp -R src/main "$work/src/"
sleep 2  # ZIP timestamps have two-second resolution.
"$1" -s -C "$work" build JAVAC="$2" JAR="$3"
cmp "$4" "$work/build/music-recommender.jar"

# A bad override must fail before touching the successfully built artifact.
for goal in build test; do
    if log=$("$1" -s -C "$work" "$goal" REVISION= 2>&1); then
        echo "Accepted an empty revision for $goal" >&2
        exit 1
    fi
    [[ $log == *"REVISION is empty"* ]]
    cmp "$4" "$work/build/music-recommender.jar"
done
