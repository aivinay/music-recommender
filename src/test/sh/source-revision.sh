#!/usr/bin/env bash
set -eu

work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
mkdir -p "$work/src/main/java" "$work/scripts"
cp scripts/source-revision.sh "$work/scripts/"
cd "$work"
unset GIT_INDEX_FILE GIT_WORK_TREE
alternate_index="$work/build-index"
revision() { GIT_INDEX_FILE="$alternate_index" sh scripts/source-revision.sh; }

[[ $(revision) == unknown ]]
git init -q
printf 'class Song {}\n' > src/main/java/Song.java
printf '/build/\n' > .gitignore
git add .
git -c user.name=Test -c user.email=test@example.invalid commit -qm fixture
head_sha=$(git rev-parse HEAD)
GIT_INDEX_FILE="$alternate_index" git read-tree --empty
cp "$alternate_index" "$alternate_index.before"
mkdir build
touch build/generated.jar
[[ $(revision) == "$head_sha" ]]
echo '// edit' >> src/main/java/Song.java
[[ $(revision) == "$head_sha-dirty" ]]
git add src/main/java/Song.java
git show HEAD:src/main/java/Song.java > src/main/java/Song.java
[[ $(revision) == "$head_sha-dirty" ]]
git restore --staged --worktree src/main/java/Song.java
touch src/main/java/New.java
[[ $(revision) == "$head_sha-dirty" ]]
cmp "$alternate_index.before" "$alternate_index"

# The two checkouts share HEAD, but only this checkout has the untracked Java file.
linked="$work/build/linked"
git worktree add --quiet --detach "$linked" HEAD
[[ $(GIT_WORK_TREE="$linked" revision) == "$head_sha-dirty" ]]
(cd "$linked" && [[ $(GIT_WORK_TREE="$work" revision) == "$head_sha" ]])
