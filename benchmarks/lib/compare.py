"""Compares two perturbed-then-formatted checkouts of the same revision.
Usage: compare.py <dprint checkout> <spotless checkout> <dprint check exit> <spotless check exit> > parity.json
"""

import json
import subprocess
import sys
from pathlib import Path


def main():
    dprint, spotless = Path(sys.argv[1]), Path(sys.argv[2])
    checkouts = {"dprint": dprint, "spotless": spotless}
    # Each checkout's own baseline: the Spotless one had licenseHeaderFile removed from its build scripts beforehand.
    baselines = {tool: json.loads((checkout / ".bench-perturbed.json").read_text()) for tool, checkout in checkouts.items()}
    covered = {tool: set() for tool in checkouts}
    differing = []
    files = sorted(baselines["dprint"])
    for path in files:
        outputs = {tool: (checkout / path).read_text() for tool, checkout in checkouts.items()}
        for tool, output in outputs.items():
            if output != baselines[tool][path]:
                covered[tool].add(path)
        if outputs["dprint"] != outputs["spotless"] and path in covered["dprint"] & covered["spotless"]:
            differing.append(path)
    json.dump(
        {
            "revision": subprocess.run(["git", "-C", str(dprint), "rev-parse", "HEAD"], capture_output=True, text=True).stdout.strip(),
            "files": len(files),
            "checkExitCodes": {"dprint": int(sys.argv[3]), "spotless": int(sys.argv[4])},
            "covered": {tool: len(paths) for tool, paths in covered.items()},
            "onlyDprint": sorted(covered["dprint"] - covered["spotless"]),
            "onlySpotless": sorted(covered["spotless"] - covered["dprint"]),
            "outputsDiffer": differing,
        },
        sys.stdout,
        indent=2,
    )


if __name__ == "__main__":
    main()
