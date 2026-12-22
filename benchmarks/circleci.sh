#!/usr/bin/env bash
# Steps of the CircleCI benchmark: a main job runs a tool at the target's base revision and saves its caches, and a PR
# job restores them and runs the tool once at the target's revision, as a project's own CI would.
# Usage: circleci.sh setup
#        circleci.sh checkout <target> base|revision dprint|spotless
#        circleci.sh run <target> dprint|spotless check|format
# COMPOSE_RULES=true picks the compose-rules variant of the tool.
set -euo pipefail
REPO_ROOT=$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)
LIB=$REPO_ROOT/benchmarks/lib
TARGETS_FILE=$REPO_ROOT/benchmarks/targets.json
SAMPLES=${BENCH_SAMPLES_DIR:-$HOME/compose-samples}
source "$LIB/common.sh"

target_field() { python3 -I -c 'import json,sys; t={t["name"]:t for t in json.load(open(sys.argv[1]))["targets"]}; print(t[sys.argv[2]].get(sys.argv[3], ""))' "$TARGETS_FILE" "$1" "$2"; }
now() { python3 -I -c 'import time; print(time.time())'; }
tool_for() {
  case "$1:${COMPOSE_RULES:-false}" in
    dprint:false) echo dprint ;;
    dprint:true) echo dprint-compose ;;
    spotless:false) echo spotless-ktlint-only ;;
    spotless:true) echo spotless-compose ;;
    *) die "unknown tool $1" ;;
  esac
}
plugin_reference() {
  local json=$REPO_ROOT/ktlint-plugin/build/dist/plugin.json
  echo "$json@$(python3 -I -c 'import hashlib,sys; print(hashlib.sha256(open(sys.argv[1],"rb").read()).hexdigest())' "$json")"
}

case "$1" in
  setup)
    install_tools
    "$REPO_ROOT/gradlew" -p "$REPO_ROOT" -q :ktlint-plugin:pluginJson
    ;;
  checkout)
    target=$2 which=$3 tool=$(tool_for "$4")
    sample=$(target_field "$target" sample)
    [[ -n $sample ]] || die "$target: pick a target with a sample, as compose-samples' CI runs per sample"
    [[ -d $SAMPLES ]] || git clone -q --filter=blob:none "$(python3 -I -c 'import json,sys; print(json.load(open(sys.argv[1]))["repository"])' "$TARGETS_FILE")" "$SAMPLES"
    plugin=""
    [[ $tool == dprint* ]] && plugin=$(plugin_reference)
    bash "$LIB/switch.sh" "$SAMPLES" "$(target_field "$target" "$which")" "$tool" "$plugin" "$sample"
    # As build-sample.yml does before its first Gradle step.
    if [[ $tool == spotless-* ]]; then
      mkdir -p "${GRADLE_USER_HOME:-$HOME/.gradle}"
      cp "$SAMPLES/.github/ci-gradle.properties" "${GRADLE_USER_HOME:-$HOME/.gradle}/gradle.properties"
      # The 5 GiB heap it asks for doesn't fit a 4 GiB machine; BENCH_GRADLE_HEAP (e.g. 3g) replaces it there.
      if [[ -n ${BENCH_GRADLE_HEAP:-} ]]; then
        perl -pi -e "s/-Xmx\\S+/-Xmx$BENCH_GRADLE_HEAP/" "${GRADLE_USER_HOME:-$HOME/.gradle}/gradle.properties"
      fi
    fi
    ;;
  run)
    target=$2 tool=$(tool_for "$3") op=$4
    sample=$(target_field "$target" sample)
    status=0
    start=$(now)
    if [[ $tool == dprint* ]]; then
      subcommand=check
      [[ $op == format ]] && subcommand=fmt
      "$BIN_DIR/dprint" "$subcommand" --config "$SAMPLES/dprint.json" || status=$?
    else
      task=spotlessCheck
      [[ $op == format ]] && task=spotlessApply
      bash "$LIB/spotless.sh" "$SAMPLES" "$sample" "$task" --stacktrace || status=$?
    fi
    elapsed=$(python3 -I -c 'import sys; print(f"{float(sys.argv[2]) - float(sys.argv[1]):.2f}")' "$start" "$(now)")
    mkdir -p "$RESULTS_DIR"
    # A non-zero exit is expected: the samples have violations ktlint can't fix.
    printf '{"target": "%s", "tool": "%s", "op": "%s", "seconds": %s, "exitCode": %d, "resourceClass": "%s", "gradleHeap": "%s"}\n' \
      "$target" "$tool" "$op" "$elapsed" "$status" "${BENCH_RESOURCE_CLASS:-}" "${BENCH_GRADLE_HEAP:-}" | tee "$RESULTS_DIR/result.json"
    ;;
  *) die "unknown step: $1" ;;
esac
