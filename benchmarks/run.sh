#!/usr/bin/env bash
# Benchmarks dprint (with this plugin) against Spotless on android/compose-samples. See benchmarks/README.md.
set -euo pipefail

# A Mac going to sleep mid-run stretches wall times (and runs only in DarkWake windows), so keep it awake.
if [[ $(uname -s) == Darwin && -z ${BENCH_CAFFEINATED:-} ]]; then
  BENCH_CAFFEINATED=1 exec caffeinate -ims "$0" "$@"
fi

REPO_ROOT=$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)
LIB=$REPO_ROOT/benchmarks/lib
source "$LIB/common.sh"

TARGETS_FILE=$REPO_ROOT/benchmarks/targets.json
targets=all tools=dprint,dprint-ktlint2,spotless-ktlint-only,dprint-compose,dprint-ktlint2-compose,spotless-compose,spotless-as-is ops=check,format runs=5 warmup=1 parity=true ci=false

usage() {
  cat <<EOF
Usage: benchmarks/run.sh [options]
  --targets <a,b>  target names from targets.json (default: all)
  --tools <a,b>    dprint, dprint-ktlint2, spotless-ktlint-only, dprint-compose, dprint-ktlint2-compose,
                   spotless-compose, spotless-as-is (default: all)
  --ops <a,b>      check, format (default: both)
  --runs <n>       measured runs per command (default: $runs)
  --warmup <n>     unmeasured runs per command (default: $warmup)
  --no-parity      skip the output parity check
  --ci             measure the CI scenario instead: each op as the first step on a fresh runner, for targets with a sample
EOF
}

while (($#)); do
  case "$1" in
    --targets)
      targets=$2; shift 2
      ;;
    --tools)
      tools=$2; shift 2
      ;;
    --ops)
      ops=$2; shift 2
      ;;
    --runs)
      runs=$2; shift 2
      ;;
    --warmup)
      warmup=$2; shift 2
      ;;
    --no-parity)
      parity=false; shift
      ;;
    --ci)
      ci=true; shift
      ;;
    -h | --help)
      usage; exit 0
      ;;
    *)
      usage
      die "unknown option $1"
      ;;
  esac
done

require_commands
install_tools

log "building the plugin"
"$REPO_ROOT/gradlew" -p "$REPO_ROOT" -q :ktlint-plugin:pluginJson
PLUGIN_JSON=$REPO_ROOT/ktlint-plugin/build/dist/plugin.json
PLUGIN="$PLUGIN_JSON@$(python3 -c 'import hashlib,sys; print(hashlib.sha256(open(sys.argv[1],"rb").read()).hexdigest())' "$PLUGIN_JSON")"

# Everything the tools cache lives under the bench dir, so runs don't depend on (or disturb) the machine's own caches.
export DPRINT_CACHE_DIR=$BENCH_DIR/cache/dprint
export DPRINT_PLUGIN_KTLINT_CACHE_DIR=$BENCH_DIR/cache/dprint-plugin-ktlint
export DPRINT_PLUGIN_KTLINT_MAVEN_LOCAL_REPOSITORY=$BENCH_DIR/cache/m2
export GRADLE_USER_HOME=${BENCH_GRADLE_USER_HOME:-$BENCH_DIR/cache/gradle-home}

RUN_DIR=$RESULTS_DIR/$(date -u +%Y%m%dT%H%M%SZ)
mkdir -p "$RUN_DIR/hyperfine"
MIRROR=$BENCH_DIR/compose-samples.git

target_field() { python3 -c 'import json,sys; t={t["name"]:t for t in json.load(open(sys.argv[1]))["targets"]}; print(t[sys.argv[2]].get(sys.argv[3], ""))' "$TARGETS_FILE" "$1" "$2"; }
target_sample() {
  local sample
  sample=$(target_field "$1" sample)
  echo "${sample:-all}"
}

# A daemon kept across measurements accumulates heap from every earlier build (it ran out of its 2 GiB over one full
# run), which slows later Spotless measurements; each measurement series starts with fresh daemons instead.
stop_gradle_daemons() {
  local gradlew
  for gradlew in "$1"/*/gradlew; do bash "$gradlew" -p "$(dirname "$gradlew")" --stop --quiet >/dev/null 2>&1 || true; done
}
selected_targets() {
  if [[ $targets == all ]]; then
    python3 -c 'import json,sys; print(" ".join(t["name"] for t in json.load(open(sys.argv[1]))["targets"]))' "$TARGETS_FILE"
  else
    tr ',' ' ' <<<"$targets"
  fi
}

prepare_mirror() {
  local repository
  repository=$(python3 -c 'import json,sys; print(json.load(open(sys.argv[1]))["repository"])' "$TARGETS_FILE")
  if [[ ! -d $MIRROR ]]; then
    log "cloning $repository (blobs on demand)"
    git clone -q --bare --filter=blob:none "$repository" "$MIRROR"
  fi
  local target revision
  for target in $(selected_targets); do
    for revision in $(target_field "$target" base) $(target_field "$target" revision); do
      git -C "$MIRROR" cat-file -e "$revision^{commit}" 2>/dev/null || git -C "$MIRROR" fetch -q origin "$revision"
    done
  done
}

# A checkout per target and tool: formatting writes files, and each tool keeps its own caches in the tree.
checkout_for() {
  local target=$1 tool=$2 dir=$BENCH_DIR/work/$1/$2
  if [[ ! -d $dir ]]; then
    git -C "$MIRROR" worktree prune
    git -C "$MIRROR" worktree add -q --detach "$dir" "$(target_field "$target" revision)"
  fi
  echo "$dir"
}

# mode: full-cold | full-warm | incremental | ci
tool_command() {
  local tool=$1 op=$2 mode=$3 dir=$4 sample=$5
  case "$tool" in
    dprint*)
      local subcommand=check
      [[ $op == format ]] && subcommand=fmt
      local incremental=--incremental=false
      [[ $mode == incremental ]] && incremental=--incremental=true
      echo "'$BIN_DIR/dprint' $subcommand $incremental --config '$dir/dprint.json'"
      ;;
    spotless-*)
      local task=spotlessCheck
      [[ $op == format ]] && task=spotlessApply
      if [[ $mode == ci ]]; then
        # As build-sample.yml runs it, with the user home ci_home.sh builds before every run.
        echo "GRADLE_USER_HOME='$(ci_home_for "$dir")' bash '$LIB/spotless.sh' '$dir' '$sample' $task --stacktrace"
        return
      fi
      # The build cache would hand back results from earlier runs of the same revision, which a developer pulling
      # new changes doesn't get; dprint has no such cache either.
      local flags="--offline --no-build-cache --quiet"
      [[ $mode == full-* ]] && flags+=" --rerun-tasks"
      [[ $mode == full-cold ]] && flags+=" --no-daemon"
      echo "bash '$LIB/spotless.sh' '$dir' '$sample' $task $flags"
      ;;
  esac
}

switch_command() { echo "bash '$LIB/switch.sh' '$1' '$2' '$3' '$PLUGIN' '$4'"; }

ci_home_for() { echo "$1.gradle-home"; }
ci_build_cache_for() { echo "$BENCH_DIR/ci-build-cache/$1/$2"; }

# The build cache a CI run restores: what spotlessCheck stored at the base revision, as on main before the change.
prime_ci() {
  local target=$1 tool=$2 dir sample base home
  dir=$(checkout_for "$target" "$tool-ci")
  sample=$(target_sample "$target")
  base=$(target_field "$target" base)
  [[ -n $base && $tool == spotless-* ]] || return 0
  log "priming the CI build cache of $tool at ${base:0:10} for $target"
  home=$(ci_home_for "$dir")
  git -C "$dir" clean -q -f -d -x
  bash "$LIB/switch.sh" "$dir" "$base" "$tool" "$PLUGIN" "$sample"
  bash "$LIB/ci_home.sh" "$home" "$GRADLE_USER_HOME" "" "$dir/.github/ci-gradle.properties"
  GRADLE_USER_HOME=$home bash "$LIB/spotless.sh" "$dir" "$sample" spotlessCheck >"$RUN_DIR/prime-ci-$target-$tool.log" 2>&1 || true
  rm -rf "$(ci_build_cache_for "$target" "$tool")"
  mkdir -p "$(dirname "$(ci_build_cache_for "$target" "$tool")")"
  mv "$home"/caches/build-cache-1 "$(ci_build_cache_for "$target" "$tool")"
}

measure_ci() {
  local target=$1 tool=$2 op=$3 dir revision sample command prepare
  dir=$(checkout_for "$target" "$tool-ci")
  revision=$(target_field "$target" revision)
  sample=$(target_sample "$target")
  [[ $sample != all ]] || die "$target: the CI scenario needs a target with a sample, as compose-samples' CI runs per sample"
  command=$(tool_command "$tool" "$op" ci "$dir" "$sample")
  # A fresh clone: no .gradle/ or build/ in the tree, and no dprint incremental state (--incremental=false).
  prepare="git -C '$dir' clean -q -f -d -x && $(switch_command "$dir" "$revision" "$tool" "$sample")"
  [[ $tool == spotless-* ]] && prepare+=" && bash '$LIB/ci_home.sh' '$(ci_home_for "$dir")' '$GRADLE_USER_HOME' '$(ci_build_cache_for "$target" "$tool")' '$dir/.github/ci-gradle.properties'"
  local name="$target/$tool/$op/ci"
  log "measuring $name"
  "$BIN_DIR/hyperfine" --shell=default --style basic --ignore-failure --warmup "$warmup" --runs "$runs" \
    --prepare "$prepare" --command-name "$name" \
    --export-json "$RUN_DIR/hyperfine/${name//\//__}.json" "$command"
}

# Online once per revision: Gradle distributions, Spotless's ktlint and the plugin's engines get downloaded here.
prime() {
  local target=$1 tool=$2 dir revision sample
  dir=$(checkout_for "$target" "$tool")
  sample=$(target_sample "$target")
  local base
  base=$(target_field "$target" base)
  for revision in $base $(target_field "$target" revision); do
    log "priming $tool at ${revision:0:10} for $target"
    bash "$LIB/switch.sh" "$dir" "$revision" "$tool" "$PLUGIN" "$sample"
    if [[ $tool == dprint* ]]; then
      local suffix=""
      [[ $revision == "$base" ]] && suffix=-base
      [[ $tool == dprint ]] && cp "$dir/.bench-config.json" "$RUN_DIR/ktlint-$target$suffix.json"
      "$BIN_DIR/dprint" check --incremental=false --config "$dir/dprint.json" >/dev/null 2>&1 || true
    else
      stop_gradle_daemons "$dir"
      bash "$LIB/spotless.sh" "$dir" "$sample" spotlessCheck --quiet >"$RUN_DIR/prime-$target-$tool-${revision:0:10}.log" 2>&1 || true
    fi
  done
}

measure() {
  local target=$1 tool=$2 op=$3 mode=$4 dir revision base prepare command sample
  dir=$(checkout_for "$target" "$tool")
  revision=$(target_field "$target" revision)
  base=$(target_field "$target" base)
  sample=$(target_sample "$target")
  command=$(tool_command "$tool" "$op" "$mode" "$dir" "$sample")
  if [[ $mode == incremental ]]; then
    # Every run starts from the tool having just processed the base revision, then the checkout moves to the target.
    prepare="$(switch_command "$dir" "$base" "$tool" "$sample") && ($command) >/dev/null 2>&1; $(switch_command "$dir" "$revision" "$tool" "$sample")"
  else
    prepare=$(switch_command "$dir" "$revision" "$tool" "$sample")
  fi
  [[ $tool == spotless-* ]] && stop_gradle_daemons "$dir"
  local name="$target/$tool/$op/$mode"
  log "measuring $name"
  "$BIN_DIR/hyperfine" --shell=default --style basic --ignore-failure --warmup "$warmup" --runs "$runs" \
    --prepare "$prepare" --command-name "$name" \
    --export-json "$RUN_DIR/hyperfine/${name//\//__}.json" "$command"
}

# variant:dprint tool:Spotless tool
PARITY_PAIRS="ktlint-only:dprint:spotless-ktlint-only compose:dprint-compose:spotless-compose"

run_parity() {
  local revisions pair variant dprint_tool spotless_tool
  revisions=$(for target in $(selected_targets); do target_field "$target" revision; done | sort -u)
  for pair in $PARITY_PAIRS; do
    IFS=: read -r variant dprint_tool spotless_tool <<<"$pair"
    [[ ,$tools, == *,$dprint_tool,* || ,$tools, == *,$spotless_tool,* ]] || continue
    for revision in $revisions; do
      log "checking $variant output parity at ${revision:0:10}"
      bash "$LIB/parity.sh" "$MIRROR" "$revision" "$PLUGIN" "$BENCH_DIR/parity" "$RUN_DIR/parity-$variant-${revision:0:10}.json" "$dprint_tool" "$spotless_tool"
    done
  done
}

write_meta() {
  python3 - "$RUN_DIR/meta.json" "$BIN_DIR" "$REPO_ROOT" "$targets" "$tools" "$ops" "$runs" "$warmup" <<'EOF_PY'
import json, os, platform, subprocess, sys
meta, bin_dir, repo, targets, tools, ops, runs, warmup = sys.argv[1:]
def out(*cmd):
    done = subprocess.run(cmd, capture_output=True, text=True)
    return (done.stdout.strip() or done.stderr.strip()).splitlines()[0]
json.dump({
    "date": subprocess.run(["date", "-u", "+%FT%TZ"], capture_output=True, text=True).stdout.strip(),
    "host": {"os": platform.platform(), "machine": platform.machine(), "cpus": os.cpu_count(), "ci": os.environ.get("CI") == "true"},
    "java": out("java", "-version"),
    "dprint": out(f"{bin_dir}/dprint", "--version"),
    "hyperfine": out(f"{bin_dir}/hyperfine", "--version"),
    "plugin": {"commit": out("git", "-C", repo, "rev-parse", "HEAD"), "dirty": bool(subprocess.run(["git", "-C", repo, "status", "--porcelain"], capture_output=True, text=True).stdout.strip())},
    "options": {"targets": targets, "tools": tools, "ops": ops, "runs": int(runs), "warmup": int(warmup)},
}, open(meta, "w"), indent=2)
EOF_PY
}

prepare_mirror
write_meta
for target in $(selected_targets); do
  for tool in ${tools//,/ }; do
    prime "$target" "$tool"
    [[ $ci == true ]] && prime_ci "$target" "$tool"
  done
done
[[ $parity == true ]] && run_parity

if [[ $ci == true ]]; then
  for target in $(selected_targets); do
    for tool in ${tools//,/ }; do
      for op in ${ops//,/ }; do measure_ci "$target" "$tool" "$op"; done
    done
  done
  python3 -I "$LIB/report.py" "$RUN_DIR" "$TARGETS_FILE" >"$RUN_DIR/report.md"
  log "report: $RUN_DIR/report.md"
  exit 0
fi

for target in $(selected_targets); do
  kind=$(target_field "$target" kind)
  for tool in ${tools//,/ }; do
    for op in ${ops//,/ }; do
      if [[ $kind == incremental ]]; then
        measure "$target" "$tool" "$op" incremental
      elif [[ $tool == dprint* ]]; then
        # dprint has no daemon: every run is a fresh process, so cold and warm are the same.
        measure "$target" "$tool" "$op" full-cold
      else
        measure "$target" "$tool" "$op" full-cold
        measure "$target" "$tool" "$op" full-warm
      fi
    done
  done
done

python3 -I "$LIB/report.py" "$RUN_DIR" "$TARGETS_FILE" >"$RUN_DIR/report.md"
log "report: $RUN_DIR/report.md"
