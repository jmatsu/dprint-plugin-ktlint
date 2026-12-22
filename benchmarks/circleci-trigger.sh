#!/usr/bin/env bash
# Triggers the CircleCI benchmark pipeline (.circleci/config.yml), once per combination and repeat.
# Needs a CircleCI personal API token in CIRCLE_TOKEN. For a project connected through the GitHub App, also set
# CIRCLE_PROJECT_SLUG (circleci/<org id>/<project id>, Project Settings > Overview); the pipeline definition is looked
# up when the project has only one, or set CIRCLE_DEFINITION_ID.
# Usage: benchmarks/circleci-trigger.sh [options]
#   --targets <a,b>         default: jetchat-range-2026-03
#   --ops <a,b>             check, format (default: check)
#   --compose-rules <a,b>   true, false (default: true)
#   --repeat <n>            pipelines per combination (default: 1)
#   --branch <name>         default: main
#   --dry-run               print the requests instead of sending them
set -euo pipefail

targets=jetchat-range-2026-03 ops=check compose_rules=true repeat=1 branch=main dry_run=false
while (($#)); do
  case "$1" in
    --targets)
      targets=$2; shift 2
      ;;
    --ops)
      ops=$2; shift 2
      ;;
    --compose-rules)
      compose_rules=$2; shift 2
      ;;
    --repeat)
      repeat=$2; shift 2
      ;;
    --branch)
      branch=$2; shift 2
      ;;
    --dry-run)
      dry_run=true; shift
      ;;
    *)
      sed -n '2,10p' "$0" >&2; exit 2
      ;;
  esac
done

remote=$(git -C "$(dirname "$0")" remote get-url origin)
repo=$(sed -E 's#(git@github.com:|https://github.com/)##; s#\.git$##' <<<"$remote")
slug=${CIRCLE_PROJECT_SLUG:-gh/$repo}
[[ $dry_run == true || -n ${CIRCLE_TOKEN:-} ]] || {
  echo "CIRCLE_TOKEN is not set" >&2; exit 1
}

# The token goes in a header read from stdin, so it shows up neither in argv nor in the process list.
api() {
  local response status
  response=$(curl -sS -w '\n%{http_code}' "$@" -H @- <<<"Circle-Token: $CIRCLE_TOKEN")
  status=${response##*$'\n'} response=${response%$'\n'*}
  if [[ $status != 2* ]]; then
    echo "HTTP $status from CircleCI: $response" >&2
    return 1
  fi
  echo "$response"
}

definition=${CIRCLE_DEFINITION_ID:-}
if [[ -z $definition && $slug == circleci/* && $dry_run == false ]]; then
  definitions=$(api "https://circleci.com/api/v2/projects/${slug##*/}/pipeline-definitions")
  definition=$(python3 -I -c '
import json, sys
items = json.load(sys.stdin)["items"]
if len(items) != 1:
    sys.exit("set CIRCLE_DEFINITION_ID to one of: " + ", ".join(i["id"] + " (" + i["name"] + ")" for i in items))
print(items[0]["id"])' <<<"$definitions")
fi

for target in ${targets//,/ }; do
  for op in ${ops//,/ }; do
    for compose in ${compose_rules//,/ }; do
      for ((i = 1; i <= repeat; i++)); do
        body=$(python3 -I - "$target" "$op" "$compose" "$branch" "$definition" <<'EOF_PY'
import json, sys
target, op, compose, branch, definition = sys.argv[1:]
body = {
    "config": {"branch": branch},
    "checkout": {"branch": branch},
    "parameters": {"run-benchmark": True, "target": target, "op": op, "compose-rules": compose == "true"},
}
if definition:
    body["definition_id"] = definition
print(json.dumps(body))
EOF_PY
        )
        if [[ $dry_run == true ]]; then
          echo "POST $slug/pipeline/run $body"
          continue
        fi
        response=$(api -X POST "https://circleci.com/api/v2/project/$slug/pipeline/run" -H 'Content-Type: application/json' --data "$body")
        # 200 means CircleCI chose not to run it (e.g. [ci skip]); its message says why.
        number=$(python3 -I -c 'import json,sys; r=json.load(sys.stdin); print(r.get("number") or "not triggered: " + r.get("message", ""))' <<<"$response")
        echo "$target op=$op compose-rules=$compose #$i: pipeline $number"
      done
    done
  done
done
