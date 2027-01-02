#!/bin/bash
# kept.sh get|put <name> <folder> [tar options]: compiled files that go from one build to the next.
# They travel as build artifacts: GitHub caches are separate for every branch, and a release
# should go on from the trial builds before it. Without them a build only takes longer.
set -uo pipefail
name=$2 folder=$3
temp=$RUNNER_TEMP; command -v cygpath > /dev/null && temp=$(cygpath -u "$temp")
case $1 in
  get)
    # Only from builds of this repository's own branches: a fork may upload anything.
    pick='[.artifacts[] | select((.expired | not) and .workflow_run.repository_id == .workflow_run.head_repository_id
      and (.workflow_run.head_branch == "main" or .workflow_run.head_branch == "ci-test"))] | sort_by(.created_at) | last | .id // empty'
    for try in 1 2 3; do
      if id=$(gh api "repos/$GITHUB_REPOSITORY/actions/artifacts?name=$name&per_page=50" --jq "$pick"); then
        [ -n "$id" ] || { echo "Nothing is kept as $name yet."; exit 0; }
        mkdir -p "$folder"
        if gh api "repos/$GITHUB_REPOSITORY/actions/artifacts/$id/zip" > "$temp/kept.zip" &&
           unzip -p "$temp/kept.zip" kept.tar.zst | zstd -dq | tar -xf - -C "$folder"; then
          rm -f "$temp/kept.zip"; echo "Kept $name, artifact $id:"; du -sh "$folder"; exit 0
        fi
        rm -rf "$folder"
      fi
      sleep 10
    done
    echo "::warning::The kept $name could not be taken, everything is compiled."
    rm -f "$temp/kept.zip" ;;
  put)
    set -e
    mkdir -p "$temp/kept"
    # The times of the files matter to the next build, posix keeps them exactly.
    tar --format=posix "${@:4}" -cf - -C "$folder" . | zstd -q -T0 -3 -f -o "$temp/kept/kept.tar.zst"
    du -sh "$folder" "$temp/kept/kept.tar.zst" ;;
esac
