"""Writes a dprint.json for a compose-samples checkout that mirrors its Spotless setup at that revision.

Each sample is its own Gradle build applying, to every subproject:
    kotlin       { target("**/*.kt");        ktlint(); licenseHeaderFile(...) }
    kotlinGradle { target("*.gradle.kts");  ktlint(); licenseHeaderFile(...) }
ktlint reads each sample's .editorconfig, which the plugin does too, so only the file set, the ktlint version
(Spotless's default for its version, or an explicit ktlint("x")) and Spotless failing on uncorrectable errors
(failOnUnfixable) need mirroring. Anything else fails loudly rather
than producing a silently different comparison.

Usage: dprint_config.py <checkout> <plugin reference> [--sample <name|all>] [--ktlint <version>] [--ruleset <coordinate>] > summary.json
  --sample          only this sample, as when running Spotless in that sample's Gradle build alone
  --ktlint          use this ktlint version for every sample instead of following Spotless
  --ruleset         an external ruleset, as Spotless's ktlint().customRuleSets(...) adds it
"""

import argparse
import json
import re
import sys
from collections import Counter
from pathlib import Path

# Spotless Gradle plugin version ranges to the ktlint version its ktlint() defaults to, checked against the
# KtLintStep sources (and gradle/libs.versions.toml from 8.10.3) at each gradle/<version> tag.
SPOTLESS_DEFAULT_KTLINT = [
    ((7, 0, 0), (8, 0, 0), "1.5.0"),
    ((8, 0, 0), (8, 2, 0), "1.7.1"),
    ((8, 2, 0), (8, 13, 0), "1.8.0"),
]


def fail(message):
    sys.exit(f"dprint_config.py: {message}")


def spotless_version(sample):
    toml = (sample / "gradle" / "libs.versions.toml").read_text()
    match = re.search(r'^spotless\s*=\s*"([^"]+)"', toml, re.M)
    if not match:
        fail(f"{sample.name}: no spotless version in gradle/libs.versions.toml")
    return match.group(1)


def default_ktlint(version):
    parsed = tuple(int(part) for part in version.split(".")[:3])
    for low, high, ktlint in SPOTLESS_DEFAULT_KTLINT:
        if low <= parsed < high:
            return ktlint
    fail(f"Spotless {version} is not in SPOTLESS_DEFAULT_KTLINT; look up its default ktlint and add it")


def spotless_block(sample):
    build = (sample / "build.gradle.kts").read_text()
    start = build.find("configure<com.diffplug.gradle.spotless.SpotlessExtension>")
    if start < 0 or "subprojects {" not in build[:start]:
        fail(f"{sample.name}: Spotless is not configured through subprojects {{ configure<SpotlessExtension> }}")
    return build[start:]


def ktlint_version(sample, block):
    calls = re.findall(r"\bktlint\(([^)]*)\)", block)
    if len(calls) != 2:
        fail(f"{sample.name}: expected ktlint() in the kotlin and kotlinGradle blocks, found {len(calls)}")
    versions = {call.strip().strip('"') for call in calls}
    if len(versions) > 1:
        fail(f"{sample.name}: the kotlin and kotlinGradle blocks use different ktlint versions: {versions}")
    if re.search(r"\.(editorConfigOverride|customRuleSets|setEditorConfigPath)\(", block):
        fail(f"{sample.name}: ktlint is configured beyond .editorconfig, which this generator does not mirror")
    return versions.pop() or default_ktlint(spotless_version(sample))


def check_targets(sample, block):
    for expected in ('target("**/*.kt")', 'target("*.gradle.kts")'):
        if expected not in block:
            fail(f"{sample.name}: Spotless target {expected} not found")


def project_dirs(sample):
    """Directories of every subproject, including the implicit parents Gradle creates for nested paths (:core:data)."""
    settings = (sample / "settings.gradle.kts").read_text()
    if "projectDir" in settings:
        fail(f"{sample.name}: custom projectDir mappings are not supported")
    paths = set()
    for include in re.findall(r"\binclude\s*\(([^)]*)\)", settings, re.S):
        for path in re.findall(r'"(:[^"]+)"', include):
            segments = path.strip(":").split(":")
            paths.update("/".join(segments[: i + 1]) for i in range(len(segments)))
    if not paths:
        fail(f"{sample.name}: no subprojects found in settings.gradle.kts")
    return sorted(paths)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("checkout", type=Path)
    parser.add_argument("plugin")
    parser.add_argument("--sample", default="all")
    parser.add_argument("--ktlint")
    parser.add_argument("--ruleset")
    args = parser.parse_args()
    checkout, plugin = args.checkout, args.plugin
    samples = sorted(p.parent for p in checkout.glob("*/settings.gradle.kts") if (p.parent / "gradlew").exists())
    if args.sample != "all":
        samples = [s for s in samples if s.name == args.sample]
    if not samples:
        fail(f"no Gradle samples under {checkout}")

    includes, summary = [], {}
    for sample in samples:
        block = spotless_block(sample)
        check_targets(sample, block)
        dirs = project_dirs(sample)
        includes += [f"{sample.name}/{d}/**/*.kt" for d in dirs] + [f"{sample.name}/{d}/*.gradle.kts" for d in dirs]
        summary[sample.name] = {"spotless": spotless_version(sample), "ktlint": ktlint_version(sample, block), "projects": dirs}

    # A ruleset built against a newer ktlint raises only the rule engine in Spotless's Gradle resolution, not
    # ktlint-cli's standard ruleset, so formatting still follows the sample's ktlint version.
    for s in summary.values():
        if args.ktlint:
            s["ktlint"] = args.ktlint
    versions = Counter(s["ktlint"] for s in summary.values())
    root_version = versions.most_common(1)[0][0]
    # Spotless fails a file (and leaves it unwritten) when ktlint reports something it could not autocorrect.
    ktlint = {"ktlintVersion": root_version, "failOnUnfixable": True}
    overrides = [{"files": [f"{name}/**"], "ktlintVersion": s["ktlint"]} for name, s in summary.items() if s["ktlint"] != root_version]
    if overrides:
        ktlint["overrides"] = overrides
    if args.ruleset:
        ktlint["rulesets"] = [args.ruleset]

    config = {"includes": includes, "excludes": ["**/build/**"], "ktlint": ktlint, "plugins": [plugin]}
    (checkout / "dprint.json").write_text(json.dumps(config, indent=2) + "\n")
    json.dump(summary, sys.stdout, indent=2)


if __name__ == "__main__":
    main()
