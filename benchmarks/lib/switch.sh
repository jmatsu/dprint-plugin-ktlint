#!/usr/bin/env bash
# Moves a benchmark checkout to a revision and sets the tool up for it, like a developer pulling and then formatting.
# Untracked-but-ignored state (build/, .gradle/) is kept, so Gradle and dprint caches carry over.
# Usage: switch.sh <checkout> <revision> <tool> [plugin reference] [sample|all]
set -euo pipefail
checkout=$1 revision=$2 tool=$3 plugin=${4:-} sample=${5:-all}
lib=$(dirname "$0")
# The latest compose-rules for each ktlint major.
COMPOSE_RULES_KTLINT1=io.nlopez.compose.rules:ktlint:0.6.10
COMPOSE_RULES_KTLINT2=io.nlopez.compose.rules:ktlint:0.7.0

git -C "$checkout" checkout -q -f "$revision"
git -C "$checkout" clean -q -f -d

config() { python3 -I "$lib/dprint_config.py" "$checkout" "$plugin" --sample "$sample" "$@" >"$checkout/.bench-config.json"; }
# dprint has no license header step; dropping Spotless's leaves ktlint on both sides.
drop_license_header() { perl -ni -e 'print unless /licenseHeaderFile\(/' "$checkout"/*/build.gradle.kts; }

case "$tool" in
  dprint) config ;;
  # Spotless can't run ktlint 2, so the ktlint 2 variants have no Spotless counterpart.
  dprint-ktlint2) config --ktlint 2.0.0 ;;
  dprint-compose) config --ruleset "$COMPOSE_RULES_KTLINT1" ;;
  dprint-ktlint2-compose) config --ktlint 2.0.0 --ruleset "$COMPOSE_RULES_KTLINT2" ;;
  spotless-ktlint-only) drop_license_header ;;
  spotless-compose)
    drop_license_header
    perl -pi -e "s/\\bktlint\\(\\)/ktlint().customRuleSets(listOf(\"$COMPOSE_RULES_KTLINT1\"))/g" "$checkout"/*/build.gradle.kts
    for build in "$checkout"/*/build.gradle.kts; do
      grep -q customRuleSets "$build" || {
        echo "no ktlint() to add compose-rules to in $build" >&2; exit 1
      }
    done
    ;;
  spotless-as-is) ;;
  *)
    echo "unknown tool: $tool" >&2; exit 1
    ;;
esac
