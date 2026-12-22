# Benchmarks: dprint vs Spotless on android/compose-samples

`benchmarks/run.sh` measures `check` and `format` with dprint (this plugin, built from the working tree) and with Spotless, as [android/compose-samples](https://github.com/android/compose-samples) runs it: `scripts/gradlew_recursive.sh spotlessCheck|spotlessApply` over its six Gradle builds.

```sh
benchmarks/run.sh # everything (long: Spotless dominates)
benchmarks/run.sh --targets pr-1737 --ops check --runs 3
```

Requirements: git, JDK 17, python3, curl, unzip, and an Android SDK (`ANDROID_HOME`), which the samples' Android Gradle Plugin needs even for Spotless tasks. dprint and hyperfine are downloaded at pinned versions into `.bench/bin`. All caches (Gradle user home, Maven local repository, dprint caches) live under `.bench/` (or `$BENCH_WORK_DIR`), and results go to `.bench/results/<timestamp>/report.md`.

CI: the `Benchmark` workflow (`workflow_dispatch`) runs the same script on `ubuntu-latest`, writes the report to the job summary, and uploads the results. On CircleCI (`benchmarks/circleci.sh`), trigger a pipeline with `run-benchmark: true`, a `target` with a sample, an `op` and optionally `compose-rules: true`. Each tool gets a main job, which runs `check` at the target's base revision and saves what that project's CI would cache (dprint: its plugins and incremental state, the plugin's caches and the Maven local repository; Spotless: Gradle's `modules-2`, `jars-9`, build cache and wrapper, as compose-samples' `build-sample.yml` does), and a PR job, which restores that cache on a fresh container and runs the op once at the target's revision. The PR jobs' `Measured` steps are the comparison; Both tools run on the `medium` and `large` resource classes; on `medium`, Spotless gets a 3 GiB Gradle heap instead of the 5 GiB its CI asks for, which doesn't fit in 4 GiB. `benchmarks/circleci-trigger.sh` triggers pipelines through the API and `benchmarks/circleci-collect.sh` tabulates their results. Shared runners are noisy; compare ratios rather than absolute times.

## Targets

`targets.json` pins revisions by SHA.

| name                    | kind        | what changes                                                                       |
| ----------------------- | ----------- | ---------------------------------------------------------------------------------- |
| `head`                  | full        | the whole tree at main 2026-12-04                                                  |
| `range-2026-03`         | incremental | 270 commits of main (2026-02-26 → 2026-12-04): 133 `.kt`/`.kts` files, ~9.7k lines |
| `pr-1675`               | incremental | #1675, Jetnews to Navigation 3: 31 files, ~2.3k lines                              |
| `pr-1737`               | incremental | #1737, one Jetchat test file                                                       |
| `jetcaster-head`        | full        | Jetcaster alone, the largest sample (165 files)                                    |
| `jetchat-range-2026-03` | incremental | the same range in Jetchat alone, the most changed sample: 38 files, ~6.2k lines    |
| `jetnews-pr-1675`       | incremental | #1675 in JetNews alone, the only sample it changes                                 |
| `jetchat-pr-1737`       | incremental | #1737 in Jetchat alone, the only sample it changes                                 |

The repository has six independent Gradle builds, so the whole-repository targets make Spotless configure six builds per run. The single-sample targets (`sample` in `targets.json`) run Spotless in that sample's build only and give dprint the same files, as for a single-project repository.

PRs are taken as landed on main: the merge commit's first parent is the base. #1565 (135 files) was left out because it adds Jetcaster's `.editorconfig`, and neither tool's incremental cache notices `.editorconfig` changes (see "Caveats").

## What is measured

| mode              | dprint                               | Spotless                                       |
| ----------------- | ------------------------------------ | ---------------------------------------------- |
| full, cold        | `--incremental=false`                | `--rerun-tasks --no-daemon`                    |
| full, warm daemon | (same as cold: dprint has no daemon) | `--rerun-tasks` with a running daemon          |
| incremental       | default incremental cache            | Gradle up-to-date checks with a running daemon |

Every Spotless measurement series starts with fresh Gradle daemons. A daemon kept for a whole run accumulated heap from every earlier build until it ran out of its 2 GiB and stalled, slowing every later measurement. The warmup run (and, for incremental runs, the unmeasured base run) warms the new daemon.

Incremental runs start from the tool having just processed the base revision (unmeasured `--prepare`); the checkout then moves to the target revision, and only the tool run is timed. Spotless always runs with `--offline --no-build-cache`. Without `--no-build-cache`, the build cache would return results from earlier runs of the same revision, which a developer pulling new changes doesn't have, and dprint has no equivalent cache.

Spotless is measured twice:

- `spotless-ktlint-only`: `licenseHeaderFile(...)` removed. This variant only runs ktlint, like dprint, and is the comparison the ratio column uses.
- `spotless-as-is`: the samples' configuration unchanged, for reference.

`dprint-ktlint2` runs dprint with ktlint 2.0.0 for every sample, as a reference only: Spotless doesn't support ktlint 2, and ktlint 2 formats some code differently, so it has no Spotless counterpart and is left out of the parity check.

The `*-compose` variants add [compose-rules](https://github.com/mrmans0n/compose-rules), which the samples don't use, to measure an external ruleset: `spotless-compose` is `spotless-ktlint-only` with `ktlint().customRuleSets(listOf("io.nlopez.compose.rules:ktlint:0.6.10"))`, `dprint-compose` sets the same coordinate in `rulesets`, and `dprint-ktlint2-compose` uses 0.7.0, the release for ktlint 2. Spotless resolves custom rulesets in the same Gradle configuration as ktlint, so 0.6.10 raises the rule engine to 1.8.0 for samples on an older default, but not `ktlint-cli`'s standard ruleset, so formatting still follows the sample's ktlint version, as the generated dprint config keeps it. dprint doesn't cache files that end in an error, so with violations left (the samples don't follow compose-rules), every dprint run rechecks those files, while Spotless's incremental task keeps their lint results. The compose pair gets its own parity check and ratio column.

## CI scenario (`--ci`)

`--ci` measures each op as the first step of a CI job instead, for the single-sample targets, following compose-samples' own `build-sample.yml`: each sample has its own workflow, and its first Gradle step is `./gradlew spotlessCheck --stacktrace` with `.github/ci-gradle.properties` (no daemon). Before every run (unmeasured):

- the checkout is cleaned with `git clean -fdx`, so there is no `.gradle/` or `build/`, as after a fresh clone;
- Spotless gets a new Gradle user home holding only what that workflow restores, `caches/modules-*`, `caches/jars-*` and `caches/build-cache-*`, plus the wrapper distributions. The build cache is the one `spotlessCheck` filled at the target's base revision, as on main before the change. Build scripts are compiled and the Gradle API jars generated in every run, as on CI;
- dprint keeps its plugin and Maven caches (the CI equivalent of restoring them) and runs `dprint check --incremental=false`.

## Following Spotless's configuration

`lib/dprint_config.py` writes a `dprint.json` for each revision:

- **Files**: the Spotless targets of every subproject in each sample's `settings.gradle.kts`: `<project>/**/*.kt` and `<project>/*.gradle.kts`, including implicit parents such as `core` for `:core:data`. So `spotless/copyright.kt` and the samples' root build scripts are not formatted, as in Spotless.
- **ktlint version**: `ktlint("x")` if given, otherwise the default of the sample's Spotless version (7.x → 1.5.0, 8.0–8.1 → 1.7.1, 8.2–8.12 → 1.8.0, checked against the Spotless sources at each tag). When samples differ (Jetcaster used Spotless 7.0.4 until late 2026), the plugin's `overrides` select the version per sample, and one dprint process runs both engines.
- **Rules**: nothing to mirror. Both read each sample's `.editorconfig`.
- **Uncorrectable errors**: `failOnUnfixable: true`. Spotless fails a file and leaves it unwritten when ktlint reports a violation it could not autocorrect (e.g. `max-line-length`). Both tools collect these from ktlint's format callback, so neither lints the file a second time.

The generator fails instead of guessing when the Spotless block has another shape (other targets, `editorConfigOverride`, custom rulesets, or a Spotless version missing from its table).

## Parity

Before measuring, for each target revision `lib/parity.sh` checks the following, and the report lists any differences:

1. `dprint check` and `spotlessCheck` (ktlint only) give the same result on the clean tree.
2. After `lib/perturb.py` breaks every tracked `.kt`/`.kts` file the same way (halved indentation, trailing spaces), both formatters touch the same files and produce identical output.

## Caveats

- With the license header step removed, `check` fails on both sides (⚠️ in the report) at every target revision: the committed files are formatted by ktlint _and_ the header step, so ktlint alone wants to drop the blank line after some headers, and a few lines exceed `max_line_length`. Parity confirms both tools report and fix the same files identically. The work measured is the real one; only the exit code differs from a clean `spotlessCheck`.
- Duration: a full local run (Apple M3, 8 CPUs, `--runs 5`) takes about 2–3 hours with every tool (each Spotless variant about 1 hour), almost all of it Spotless. The first run also downloads ~4 GB into the Gradle user home. On CI, expect roughly twice that; pass fewer `--tools` to fit the 6-hour job limit.

- Neither tool invalidates its incremental cache when an `.editorconfig` changes. Spotless notes this at the top of the samples' `.editorconfig`, and dprint keys its cache on the plugin configuration and file contents only. After editing `.editorconfig`, run with `--incremental=false` / `--rerun-tasks`.
- The first run of a revision downloads Gradle distributions, Spotless's ktlint and the plugin's ktlint engines. `run.sh` does this in an unmeasured priming step.
