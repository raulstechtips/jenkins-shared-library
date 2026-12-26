#!/bin/sh
# Writes the "Dependency updates" block of one Renovate branch into CHANGELOG.md.
#
# Renovate runs it in the repository before each commit. It starts from CHANGELOG.md on origin/main
# every time, so a branch has exactly one block of its own, above the blocks that main already has.
# RENOVATE_POST_UPGRADE_COMMAND_DATA_FILE has one line for each update, separated by tabs:
# manager, datasource, dependency name, old version, new version (dataFileTemplate in config.json).
set -eu

if ! git rev-parse --quiet --verify 'refs/remotes/origin/main^{commit}' >/dev/null; then
  echo 'origin/main does not exist in this clone.' >&2
  exit 1
fi
if ! git cat-file -e refs/remotes/origin/main:CHANGELOG.md 2>/dev/null; then
  echo 'main has no CHANGELOG.md: no entry written.'
  exit 0
fi

work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT

awk -F '\t' '
  $3 == "" { next }
  {
    name = "`" $3 "`"
    if ($1 == "helmv3") name = "the " name " chart"
    else if ($2 == "docker") name = "the " name " image"
    line = "  - Upgrade " name ($4 == "" ? "" : " from `" $4 "`") " to `" $5 "`."
    if (!seen[line]++) print line
  }
' "$RENOVATE_POST_UPGRADE_COMMAND_DATA_FILE" > "$work/entries"
if [ ! -s "$work/entries" ]; then
  echo 'Renovate listed no updates: no entry written.'
  exit 0
fi

git show refs/remotes/origin/main:CHANGELOG.md > "$work/main.md"
awk -v entries="$work/entries" '
  function block(    line) {
    print "- Dependency updates"
    while ((getline line < entries) > 0) print line
  }
  { lines[NR] = $0 }
  END {
    for (i = 1; i <= NR && !start; i++) if (lines[i] ~ /^## \[Unreleased\][ \t]*$/) start = i
    if (!start) {
      print "CHANGELOG.md on main has no \"## [Unreleased]\" heading." > "/dev/stderr"
      exit 1
    }
    # The section ends at the next release heading or at the first link definition.
    stop = NR + 1
    for (i = start + 1; i <= NR; i++) if (lines[i] ~ /^## / || lines[i] ~ /^\[[^]]+\]:[ \t]/) { stop = i; break }
    for (i = start + 1; i < stop && !changed; i++) if (lines[i] ~ /^### Changed[ \t]*$/) changed = i
    if (changed) {
      last = changed
      next_line = changed + 1
    } else {
      # Added comes before Changed; every other category comes after it.
      next_line = stop
      for (i = start + 1; i < stop; i++) if (lines[i] ~ /^### / && lines[i] !~ /^### Added[ \t]*$/) { next_line = i; break }
      last = next_line - 1
      while (lines[last] ~ /^[ \t]*$/) last--
    }
    while (next_line <= NR && lines[next_line] ~ /^[ \t]*$/) next_line++
    for (i = 1; i <= last; i++) print lines[i]
    print ""
    if (!changed) print "### Changed\n"
    block()
    if (next_line <= NR) print ""
    for (i = next_line; i <= NR; i++) print lines[i]
  }
' "$work/main.md" > "$work/new.md"
cat "$work/new.md" > CHANGELOG.md
