"""Deterministically breaks the formatting of every tracked .kt/.kts file, so both formatters have real work to do.

Halves indentation and adds trailing spaces: many ktlint rules fire (indent, no-trailing-spaces, wrapping that depends
on indentation), and a file left untouched by a formatter stays visibly broken, which reveals the file set it covers.
Writes the perturbed contents to <checkout>/.bench-perturbed.json, the baseline the formatted output is compared to.
Usage: perturb.py <checkout>
"""

import json
import subprocess
import sys
from pathlib import Path


def kotlin_files(checkout):
    listed = subprocess.run(["git", "-C", str(checkout), "ls-files", "*.kt", "*.kts"], capture_output=True, text=True, check=True)
    return sorted(listed.stdout.split())


def perturb(text):
    lines = []
    for line in text.splitlines(keepends=True):
        body = line.rstrip("\r\n")
        ending = line[len(body) :]
        if body.strip():
            indent = len(body) - len(body.lstrip(" "))
            body = " " * (indent // 2) + body.lstrip(" ") + "  "
        lines.append(body + ending)
    return "".join(lines)


def main():
    checkout = Path(sys.argv[1])
    perturbed = {}
    for path in kotlin_files(checkout):
        file = checkout / path
        perturbed[path] = perturb(file.read_text())
        file.write_text(perturbed[path])
    (checkout / ".bench-perturbed.json").write_text(json.dumps(perturbed))


if __name__ == "__main__":
    main()
