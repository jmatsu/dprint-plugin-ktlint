#!/usr/bin/env bash
# Runs a Spotless task in every sample, like the samples' scripts/gradlew_recursive.sh, but without stopping at the first
# failing sample (that script uses `set -e`): with violations present, it would otherwise skip the remaining samples'
# work and make Spotless look faster than it is. Exits non-zero if any sample failed.
# Usage: spotless.sh <checkout> <sample|all> <task> [gradle flags...]
set -uo pipefail
checkout=$1 sample=$2 task=$3
shift 3
status=0
pattern="*"
[[ $sample != all ]] && pattern=$sample
for gradlew in "$checkout"/$pattern/gradlew; do
  bash "$gradlew" -p "$(dirname "$gradlew")" "$task" --continue "$@" || status=1
done
exit $status
