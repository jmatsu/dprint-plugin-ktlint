# dprint-plugin-ktlint

A [dprint](https://dprint.dev) process plugin that formats Kotlin (`.kt`, `.kts`) with [ktlint](https://pinterest.github.io/ktlint/). The ktlint version is chosen in the config (1.2.0+ or 2.x) and, like external rulesets, is resolved from Maven at runtime, so a project can keep the ktlint version it uses elsewhere (e.g. with Spotless).

The plugin is a plain JVM process that speaks dprint's process plugin protocol directly (no Rust shim). It requires **Java 17+ on `PATH`**. Note that the Java runtime is not covered by dprint's plugin checksum.

## Usage

```jsonc
{
  "ktlint": {
    "ktlintVersion": "1.8.0", // default 2.0.0
    "codeStyle": "ktlint_official", // or intellij_idea / android_studio
    "rulesets": [
      "io.nlopez.compose.rules:ktlint:0.6.10", // Maven coordinates; 0.6.x targets ktlint 1.x, 0.7.x ktlint 2.x
      "/abs/path/to/custom-rules.jar" // or an absolute path / ~/...
    ],
    "rules": {
      "standard:no-wildcard-imports": "disabled", // rule
      "compose": "enabled" // whole ruleset
    },
    "editorConfig": {
      "ktlint_function_naming_ignore_when_annotated_with": "Composable"
    }
  },
  "plugins": ["https://plugins.dprint.dev/jmatsu/ktlint-<version>.json@<sha256>"] // see the release notes
}
```

| Key                                                  | Default                                                                 | Notes                                                                                                                                                                                                                     |
| ---------------------------------------------------- | ----------------------------------------------------------------------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `ktlintVersion`                                      | `2.0.0`                                                                 | `1.2.0` or later 1.x (`com.pinterest.ktlint`), or 2.x (`io.github.ktlint.core`). Downloaded on first use (tens of MB, into the Maven local repository)                                                                    |
| `codeStyle`                                          | `.editorconfig` / ktlint                                                | `ktlint_code_style`                                                                                                                                                                                                       |
| `lineWidth`, `indentWidth`, `useTabs`, `newLineKind` | dprint global config                                                    | Mapped to `max_line_length`, `indent_size`, `indent_style`, `end_of_line`                                                                                                                                                 |
| `rulesets`                                           | `[]`                                                                    | Jars built for the chosen ktlint major: `RuleSetProviderV3` for 1.x, `RuleSetV2Provider` for 2.x. Relative paths are rejected: the plugin runs inside its extracted zip and dprint doesn't pass the config file location. |
| `mavenRepositories`                                  | Maven Central                                                           | Used for coordinate entries                                                                                                                                                                                               |
| `mavenLocalRepository`                               | `$DPRINT_PLUGIN_KTLINT_MAVEN_LOCAL_REPOSITORY`, then `~/.m2/repository` | Absolute or `~/`. Shared with Maven by default (Maven Central is tracked as `central`, as Maven 3.9 does)                                                                                                                 |
| `rules`                                              | `{}`                                                                    | `enabled` / `disabled` or `true` / `false`                                                                                                                                                                                |
| `editorConfig`                                       | `{}`                                                                    | Any `.editorconfig` property declared by a loaded rule                                                                                                                                                                    |
| `failOnUnfixable`                                    | `false`                                                                 | Report remaining lint errors as a format error                                                                                                                                                                            |

Values set in the dprint config override `.editorconfig`. Unset values defer to `.editorconfig` next to each file, then to ktlint defaults. Range formatting is not supported.

dprint's incremental cache is keyed on the plugin configuration and the file contents, so it doesn't notice `.editorconfig` changes. Spotless has the same limitation. After editing `.editorconfig`, run `dprint fmt --incremental=false` once.

To use a different ktlint version for part of a repository, use dprint's plugin `overrides`:

```jsonc
"ktlint": {
  "ktlintVersion": "1.8.0",
  "overrides": [{ "files": ["legacy/**"], "ktlintVersion": "1.5.0" }]
}
```

ktlint and the rulesets run in their own class loader, which sees only the JDK and the plugin's engine API. ktlint therefore runs on the Kotlin stdlib it ships with, not the plugin's. Rulesets are resolved in the same dependency graph as ktlint, so their ktlint and Kotlin dependencies mediate to the engine's versions.

The resolved classpath of fixed-version coordinates is cached, so later runs skip Maven Resolver altogether. The entry is invalidated when a jar is missing. SNAPSHOT versions, version ranges and `LATEST`/`RELEASE` are always resolved again.

| Environment variable                          | Default                                                                                                                                                                             |
| --------------------------------------------- | ----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `DPRINT_PLUGIN_KTLINT_CACHE_DIR`              | `~/Library/Caches/dprint-plugin-ktlint` (macOS), `$XDG_CACHE_HOME/dprint-plugin-ktlint` or `~/.cache/dprint-plugin-ktlint` (Linux), `%LOCALAPPDATA%\dprint-plugin-ktlint` (Windows) |
| `DPRINT_PLUGIN_KTLINT_MAVEN_LOCAL_REPOSITORY` | `~/.m2/repository`                                                                                                                                                                  |

Rulesets are arbitrary code and run unsandboxed, like any formatter plugin loaded by a build tool. dprint passes a process plugin only the configuration from local files and from remote configuration extended with a checksum, so unpinned remote `extends` cannot add rulesets.

## License

MIT. The distributed zip bundles third-party software under Apache-2.0, MIT and BSD-3-Clause (Maven Resolver and its dependencies); see `THIRD-PARTY-NOTICES.txt` and `third-party/` in the zip, or run `dprint license`. ktlint is not bundled: it is downloaded from the configured Maven repositories at runtime.

`./gradlew :ktlint-plugin:licensee` fails the build when a dependency is under a license that hasn't been reviewed. `thirdPartyNotices` fails when an MIT or BSD component ships no license file. In that case, add its upstream license file to `ktlint-plugin/licenses/components/` (see `SOURCES.md` there).

## Layout

```
dprint-process-plugin-kotlin/  dprint process plugin protocol (schema v5) for Kotlin/JVM, standalone Gradle build
ktlint-plugin/                 the plugin; no ktlint dependency, bundles the engine adapters as resources
ktlint-engine-api/             (Java) boundary between the plugin and the engine class loader, JDK types only
ktlint-engine-ktlint1/         (Java) adapter for ktlint 1.2.0+
ktlint-engine-ktlint2/         (Java) adapter for ktlint 2.x
test-ruleset{,-ktlint1}/       fixture rulesets for ktlint 2.x / 1.x, loaded dynamically by the tests
```

The adapters are Java so they don't depend on a Kotlin stdlib version: each ktlint release brings its own.

`dprint-process-plugin-kotlin` is an [included build](https://docs.gradle.org/current/userguide/composite_builds.html) and has no references to the parent build. To move it to its own repository:

1. Move the directory and add a Gradle wrapper to it.
2. Publish `io.github.jmatsu:dprint-process-plugin-kotlin`.
3. Remove `includeBuild(...)` from `settings.gradle.kts`. The dependency in `gradle/libs.versions.toml` then resolves to the published artifact.

## Development

```sh
./gradlew build                                      # all tests
./gradlew :ktlint-plugin:test -PmavenIntegrationTest # + resolve real ktlint releases and rulesets from Maven Central
./gradlew -p dprint-process-plugin-kotlin test       # protocol library alone
./gradlew :ktlint-plugin:pluginJson -PpluginZipUrl=https://.../dprint-plugin-ktlint.zip
```

`pluginJson` writes `ktlint-plugin/build/dist/{dprint-plugin-ktlint.zip,plugin.json}`. Without `-PpluginZipUrl`, the zip is referenced relative to `plugin.json`, so a local `"/path/to/plugin.json@<sha256 of plugin.json>"` works for testing.

This repository formats itself with the locally built plugin: run `./gradlew :ktlint-plugin:pluginJson`, then `dprint fmt`.

### Releasing

Set `version` in `ktlint-plugin/build.gradle.kts`, commit, then push a tag with the bare version (`0.1.0`, no `v`). The `Release` workflow checks the tag against `version`, runs the tests including the Maven integration tests, and publishes `plugin.json` and `dprint-plugin-ktlint.zip` as a GitHub release whose notes carry the `plugins` entry with its checksum. plugins.dprint.dev serves `https://plugins.dprint.dev/jmatsu/ktlint-<version>.json` from that release, which works only while the repository is public.
