"""Renders a benchmark run directory as Markdown.
Usage: report.py <run dir> <targets.json>
"""

import json
import sys
from collections import defaultdict
from pathlib import Path

TOOLS = [
    "dprint",
    "dprint-ktlint2",
    "spotless-ktlint-only",
    "dprint-compose",
    "dprint-ktlint2-compose",
    "spotless-compose",
    "spotless-as-is",
]
# The ratio columns: a Spotless variant against the dprint run with the same ktlint and rulesets.
RATIOS = {"ktlint only": ("spotless-ktlint-only", "dprint"), "compose-rules": ("spotless-compose", "dprint-compose")}
MODES = {
    "full-cold": "full, cold",
    "full-warm": "full, warm daemon",
    "incremental": "incremental",
    "ci": "CI, first step on a fresh runner",
}


def seconds(result):
    return f"{result['mean']:.2f} ± {result['stddev'] or 0:.2f}s"


def load(file):
    """Wall time and exit codes from a hyperfine 2 (schema 2) export. CPU and memory are not reported: for Spotless
    they would only cover the Gradle client, not the daemon doing the work."""
    result = json.load(open(file))["results"][0]
    wall = result["summary"]["time_wall_clock"]
    return {
        **{key: wall[key] for key in ("mean", "stddev", "median", "min", "max")},
        "exit_codes": [m["exit_code"] for m in result["measurements"]],
    }


def main():
    run, targets = Path(sys.argv[1]), json.load(open(sys.argv[2]))["targets"]
    meta = json.load(open(run / "meta.json"))
    results = defaultdict(dict)
    for file in sorted((run / "hyperfine").glob("*.json")):
        result = load(file)
        # run.sh names exports <target>__<tool>__<op>__<mode>.json; hyperfine records the command itself.
        target, tool, op, mode = file.stem.split("__")
        results[(target, op, mode)][tool] = result

    out = ["# dprint-plugin-ktlint vs Spotless on android/compose-samples", ""]
    host = meta["host"]
    out += [
        f"- Date: {meta['date']} ({'CI' if host['ci'] else 'local'}, {host['os']}, {host['cpus']} CPUs)",
        f"- {meta['java']}; {meta['dprint']}; {meta['hyperfine']}",
        f"- Plugin commit: {meta['plugin']['commit'][:12]}{' (dirty)' if meta['plugin']['dirty'] else ''}",
        f"- Runs per command: {meta['options']['runs']} (+{meta['options']['warmup']} warmup); mean ± stddev of wall time",
        "",
    ]

    for target in targets:
        rows = [key for key in results if key[0] == target["name"]]
        if not rows:
            continue
        out += [f"## {target['name']}", "", target["description"], ""]
        versions = run / f"ktlint-{target['name']}.json"
        if versions.exists():
            summary = json.load(open(versions))
            out += [
                "ktlint per sample (from each sample's Spotless version): "
                + ", ".join(f"{name} {s['ktlint']} (Spotless {s['spotless']})" for name, s in summary.items()),
                "",
            ]
        present = [tool for tool in TOOLS if any(tool in results[key] for key in rows)]
        ratios = {label: pair for label, pair in RATIOS.items() if all(tool in present for tool in pair)}
        header = present + [f"{label}: Spotless / dprint" for label in ratios]
        out += ["| op | mode | " + " | ".join(header) + " |", "|---" * (len(header) + 2) + "|"]
        for key in sorted(rows, key=lambda k: (k[1], list(MODES).index(k[2]))):
            _, op, mode = key

            def result(tool):
                # dprint has no daemon, so its full run is the baseline for both cold and warm Spotless.
                if tool.startswith("dprint") and mode == "full-warm":
                    return results.get((key[0], op, "full-cold"), {}).get(tool)
                return results[key].get(tool)

            cells = []
            for tool in present:
                r = result(tool)
                failed = r and any(code != 0 for code in r.get("exit_codes", []))
                cells.append("—" if not r else seconds(r) + (" ⚠️ exit≠0" if failed else ""))
            for spotless_tool, dprint_tool in ratios.values():
                spotless, dprint = result(spotless_tool), result(dprint_tool)
                cells.append(f"{spotless['mean'] / dprint['mean']:.1f}×" if spotless and dprint else "—")
            out.append(f"| {op} | {MODES[mode]} | " + " | ".join(cells) + " |")
        out.append("")

    for variant in ("ktlint-only", "compose"):
        out += parity_section(variant, sorted(run.glob(f"parity-{variant}-*.json")))

    print("\n".join(out))


def parity_section(variant, parity):
    out = []
    if parity:
        out += [
            f"## Parity (dprint vs Spotless, {variant})",
            "",
            "| revision | files | covered by dprint / Spotless | only dprint | only Spotless | outputs differ | check exit (dprint / Spotless) |",
            "|---|---|---|---|---|---|---|",
        ]
        details = []
        for file in parity:
            p = json.load(open(file))
            out.append(
                f"| {p['revision'][:10]} | {p['files']} | {p['covered']['dprint']} / {p['covered']['spotless']} | {len(p['onlyDprint'])} | "
                f"{len(p['onlySpotless'])} | {len(p['outputsDiffer'])} | {p['checkExitCodes']['dprint']} / {p['checkExitCodes']['spotless']} |"
            )
            for label, paths in (
                ("only dprint", p["onlyDprint"]),
                ("only Spotless", p["onlySpotless"]),
                ("outputs differ", p["outputsDiffer"]),
            ):
                if paths:
                    details.append(
                        f"- {p['revision'][:10]} {label}: "
                        + ", ".join(f"`{path}`" for path in paths[:20])
                        + (" …" if len(paths) > 20 else "")
                    )
        out += [""] + details + [""] if details else [""]
    return out


if __name__ == "__main__":
    main()
