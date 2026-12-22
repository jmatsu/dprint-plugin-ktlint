#!/usr/bin/env bash
# Checks that dprint and Spotless (ktlint only) agree at a revision: on the check result of the clean tree, on which
# files they cover, and on the formatted output of a deliberately broken tree.
# Usage: parity.sh <mirror> <revision> <plugin reference> <work dir> <output json> <dprint tool> <spotless tool>
set -euo pipefail
mirror=$1 revision=$2 plugin=$3 work=$4/${2:0:10} output=$5 dprint_tool=$6 spotless_tool=$7
lib=$(cd "$(dirname "$0")" && pwd)

for tool in "$dprint_tool" "$spotless_tool"; do
  if [[ ! -d $work/$tool ]]; then
    git -C "$mirror" worktree prune
    git -C "$mirror" worktree add -q --detach "$work/$tool" "$revision"
  fi
  bash "$lib/switch.sh" "$work/$tool" "$revision" "$tool" "$plugin"
done

dprint() { "$BIN_DIR/dprint" "$1" --incremental=false --config "$work/$dprint_tool/dprint.json" >/dev/null 2>&1; }
spotless() { bash "$lib/spotless.sh" "$work/$spotless_tool" all "$1" --offline --no-build-cache --rerun-tasks --quiet >/dev/null 2>&1; }

dprint_check=0 spotless_check=0
dprint check || dprint_check=$?
spotless spotlessCheck || spotless_check=$?

python3 -I "$lib/perturb.py" "$work/$dprint_tool"
python3 -I "$lib/perturb.py" "$work/$spotless_tool"
dprint fmt || true
spotless spotlessApply || true

python3 -I "$lib/compare.py" "$work/$dprint_tool" "$work/$spotless_tool" "$dprint_check" "$spotless_check" >"$output"
