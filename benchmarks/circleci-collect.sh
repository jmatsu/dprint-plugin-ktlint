#!/usr/bin/env bash
# Collects the PR jobs' result.json from CircleCI benchmark pipelines and prints a Markdown table of the measured
# times, grouped by target, op, compose-rules, tool and resource class.
# Needs CIRCLE_TOKEN (a personal API token) and, for a GitHub App project, CIRCLE_PROJECT_SLUG.
# Usage: benchmarks/circleci-collect.sh <pipeline number>... (ranges like 3-11 work too)
set -euo pipefail
(($#)) || {
  sed -n '2,5p' "$0" >&2; exit 2
}
[[ -n ${CIRCLE_TOKEN:-} ]] || {
  echo "CIRCLE_TOKEN is not set" >&2; exit 1
}

remote=$(git -C "$(dirname "$0")" remote get-url origin)
repo=$(sed -E 's#(git@github.com:|https://github.com/)##; s#\.git$##' <<<"$remote")
export CIRCLE_TOKEN SLUG=${CIRCLE_PROJECT_SLUG:-gh/$repo}

numbers=()
for arg in "$@"; do
  if [[ $arg == *-* ]]; then
    for ((n = ${arg%-*}; n <= ${arg#*-}; n++)); do numbers+=("$n"); done
  else
    numbers+=("$arg")
  fi
done

# The token goes to Python through the environment, so it shows up neither in argv nor in the process list.
python3 -I - "${numbers[@]}" <<'EOF_PY'
import json, os, statistics, sys, urllib.request
from collections import defaultdict

API = "https://circleci.com/api/v2"
SLUG = os.environ["SLUG"]
HEADERS = {"Circle-Token": os.environ["CIRCLE_TOKEN"]}


def get(url):
    request = urllib.request.Request(url if url.startswith("http") else API + url, headers=HEADERS)
    with urllib.request.urlopen(request) as response:
        return json.load(response)


rows, problems = [], []
for number in sys.argv[1:]:
    pipeline = get(f"/project/{SLUG}/pipeline/{number}")
    for workflow in get(f"/pipeline/{pipeline['id']}/workflow")["items"]:
        for job in get(f"/workflow/{workflow['id']}/job")["items"]:
            if "-pr" not in job["name"]:
                continue
            if job["status"] != "success":
                problems.append(f"pipeline {number} {job['name']}: {job['status']}")
                continue
            artifacts = get(f"/project/{SLUG}/{job['job_number']}/artifacts")["items"]
            result = next((a for a in artifacts if a["path"].endswith("result.json")), None)
            if result is None:
                problems.append(f"pipeline {number} {job['name']}: no result.json")
                continue
            row = get(result["url"])
            # The tool that ran says it; the API doesn't return the pipeline's parameters reliably.
            row["composeRules"] = row["tool"].endswith("-compose")
            row["pipeline"] = number
            rows.append(row)

groups = defaultdict(list)
for row in rows:
    key = (row["target"], row["op"], row["composeRules"], row["tool"], row["resourceClass"], row.get("gradleHeap") or "-")
    groups[key].append(row["seconds"])

print("| target | op | compose-rules | tool | resource class | Gradle heap | runs | median | min | max |")
print("|---|---|---|---|---|---|---|---|---|---|")
for (target, op, compose, tool, resource, heap), seconds in sorted(groups.items(), key=lambda g: [str(k) for k in g[0]]):
    print(f"| {target} | {op} | {compose} | {tool} | {resource} | {heap} | {len(seconds)} | "
          f"{statistics.median(seconds):.2f}s | {min(seconds):.2f}s | {max(seconds):.2f}s |")
for problem in problems:
    print(f"\n- {problem}", file=sys.stderr)
EOF_PY
