# Sourced by run.sh. Pinned tool versions keep local and CI runs comparable.
DPRINT_VERSION=0.67.1
HYPERFINE_VERSION=2.0.0

BENCH_DIR=${BENCH_WORK_DIR:-$REPO_ROOT/.bench}
export BIN_DIR=$BENCH_DIR/bin
RESULTS_DIR=$BENCH_DIR/results

log() { printf '\033[1m[bench]\033[0m %s\n' "$*" >&2; }
die() {
  log "error: $*"; exit 1
}

platform_triple() {
  local arch os
  case "$(uname -m)" in
    arm64 | aarch64) arch=aarch64 ;;
    x86_64) arch=x86_64 ;;
    *) die "unsupported architecture $(uname -m)" ;;
  esac
  case "$(uname -s)" in
    Darwin) os=apple-darwin ;;
    Linux) os=unknown-linux-gnu ;;
    *) die "unsupported OS $(uname -s)" ;;
  esac
  echo "$arch-$os"
}

install_tools() {
  mkdir -p "$BIN_DIR"
  local triple tmp
  triple=$(platform_triple)
  if [[ "$("$BIN_DIR/dprint" --version 2>/dev/null)" != "dprint $DPRINT_VERSION" ]]; then
    log "installing dprint $DPRINT_VERSION"
    tmp=$(mktemp -d)
    curl -fsSL -o "$tmp/dprint.zip" "https://github.com/dprint/dprint/releases/download/$DPRINT_VERSION/dprint-$triple.zip"
    unzip -qo "$tmp/dprint.zip" -d "$BIN_DIR"
    rm -rf "$tmp"
  fi
  if [[ "$("$BIN_DIR/hyperfine" --version 2>/dev/null)" != "hyperfine $HYPERFINE_VERSION" ]]; then
    log "installing hyperfine $HYPERFINE_VERSION"
    tmp=$(mktemp -d)
    curl -fsSL "https://github.com/sharkdp/hyperfine/releases/download/v$HYPERFINE_VERSION/hyperfine-v$HYPERFINE_VERSION-$triple.tar.gz" | tar xz -C "$tmp"
    mv "$tmp"/hyperfine-*/hyperfine "$BIN_DIR/hyperfine"
    rm -rf "$tmp"
  fi
}

require_commands() {
  local missing=()
  for command in git java python3 curl unzip; do
    command -v "$command" >/dev/null || missing+=("$command")
  done
  ((${#missing[@]} == 0)) || die "missing commands: ${missing[*]}"
  [[ -n "${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}" ]] || die "ANDROID_HOME is not set; the samples' Android Gradle Plugin needs an SDK even for Spotless tasks"
}
