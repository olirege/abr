# abr

`abr` runs Gradle in an Android project, or parses an existing Gradle console log, and writes a compact build report: what failed, which file and line, and a short hint. The default output is JSON schema **1.3**. SARIF 2.1.0 is available with `--format sarif` or `--format both`.

A passing Now in Android assemble produced a **646-byte** JSON report. The matching Gradle log from that run was 40,539 bytes. The report is small enough to read without scrolling a full console dump.

The target project's build files are not modified.

## Why a compact report

Gradle and Android builds print a long console log. `abr` keeps the facts needed to fix the build:

- status, duration, and task totals
- failed tasks
- collapsed failures with `kind`, file, line, message, and hint
- a capped `rawExcerpt`

Successful tasks are omitted from the default JSON. Full per-task timings go to `build/abr/timings.json`. Pass `--timings` to embed that list in the report.

Example from `fixtures/kotlin-error` (`abr run -- :app:assembleDebug`):

```json
{
  "schemaVersion": "1.3",
  "status": "failure",
  "durationMs": 1583,
  "source": "gradle",
  "taskCounts": { "total": 36, "failed": 1, "executed": 27, "upToDate": 3, "skipped": 5 },
  "summary": { "failureCount": 1, "kinds": { "compile": 1 } },
  "failures": [
    {
      "kind": "compile",
      "severity": "error",
      "task": ":app:compileDebugKotlin",
      "file": "app/src/main/java/com/example/abr/MainActivity.kt",
      "line": 11,
      "column": 25,
      "message": "Return type mismatch: expected 'kotlin.Int', actual 'kotlin.String'.",
      "hint": "The value's type does not match the type required at this location."
    }
  ]
}
```

The fixture source is:

```kotlin
fun answer(): Int = "not-an-int"
```

A pretty-printed copy of that report is in [`docs/example-agent-report.json`](docs/example-agent-report.json). Real-app sizes, including the 646-byte Now in Android pass, are in [`docs/validation.md`](docs/validation.md).

## Requirements

- Linux
- JDK 17 or newer
- Android SDK (`ANDROID_HOME` or `local.properties`)
- A Gradle wrapper in the Android project (`./gradlew`), or `gradle` on `PATH`

## Install

Build the fat jar and launcher. This does not publish the jar anywhere.

```bash
./gradlew dist
export PATH="$PWD/build/dist:$PATH"
abr --version
```

`./gradlew dist` writes `build/dist/abr.jar` and `build/dist/abr`. The launcher runs `java -jar` on the jar beside it. `ABR_JAR` can point at a different jar.

Development install with the Gradle application layout:

```bash
./gradlew installDist
export PATH="$PWD/build/install/abr/bin:$PATH"
abr --version
```

## CLI

```bash
abr run -- :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
abr run --project /path/to/android-project -- :app:lintDebug
abr parse --from-log path/to/gradle.log --project-dir .
abr parse --from-log - --project-dir /path/to/android-project < gradle.log
abr summary --report build/agent-report.json
abr mcp --timeout 600
```

`run` and `parse --from-log` share these options:

- `--format json|sarif|both` — output format (default: `json`). `both` writes JSON and a sibling `.sarif` file
- `--timings` — include the full per-task timing list in the JSON report
- `--max-failures N` — keep at most `N` collapsed failures (default: 20). `0` keeps every failure
- `--out FILE` — report path (default: `<project>/build/agent-report.json`, or `<project>/build/agent-report.sarif` when `--format sarif`)
- `--excerpt-lines N` — maximum `rawExcerpt` lines (default: 10)
- `--excerpt-bytes N` — maximum `rawExcerpt` bytes (default: 1024)
- `--include-warnings` — include compile, lint, and problems-report warnings

`run` also accepts `--project DIR` and `--verbose`. `parse --from-log` accepts `--project-dir DIR`. Use `--from-log -` to read the log from stdin.

`abr run` invokes Gradle with `--continue` when later tasks can still run. Full Gradle output is saved to `build/abr/gradle.log`. Exit codes: `0` success, `1` build/test/lint failure, `2` usage error, `3` tool error.

`abr parse --from-log` does not rebuild. Task durations are unavailable in that mode: the report sets `source` to `"log"` and `tasks[].durationMs` to `null`.

## GitHub Action

The composite action lives in [`action/`](action/action.yml). Copy this workflow into an Android repository after checking out `abr`, or vendor the `action/` directory:

```yaml
name: android-abr

on:
  push:
  pull_request:

permissions:
  contents: read
  actions: read
  security-events: write

jobs:
  build:
    runs-on: ubuntu-latest
    steps:
      - uses: actions/checkout@v4
      - uses: actions/setup-java@v4
        with:
          distribution: temurin
          java-version: "21"
      - uses: android-actions/setup-android@v3
        with:
          packages: platform-tools
      - name: Build abr
        run: |
          git clone https://github.com/olirege/abr.git /tmp/abr
          /tmp/abr/gradlew -p /tmp/abr dist
      - uses: /tmp/abr/action
        with:
          tasks: :app:assembleDebug :app:testDebugUnitTest
          working-directory: .
          format: both
          max-failures: "20"
          include-warnings: "false"
          fail-on-failure: "true"
          jar: /tmp/abr/build/dist/abr.jar
```

The action writes a Markdown summary to `$GITHUB_STEP_SUMMARY` and sets `status`, `failure-count`, and `report-path`. When `format` is `sarif` or `both` and `upload-sarif` is true, it uploads SARIF with `github/codeql-action/upload-sarif`. If code scanning is not enabled, the upload is skipped and the action still succeeds. The action fails when the build fails, unless `fail-on-failure` is `false`.

This repository's [`.github/workflows/abr-action.yml`](.github/workflows/abr-action.yml) runs the action against `fixtures/passing` and `fixtures/kotlin-error`.

A passing fixture summary looks like:

```markdown
## abr

- **Status:** `success`
- **Failures:** 0
- **Duration:** 103316 ms
- **Tasks:** 45 total, 0 failed
- **Log:** `build/abr/gradle.log`

No failures.
```

## MCP server

`abr mcp` is a stdio [Model Context Protocol](https://modelcontextprotocol.io/) server. It speaks protocol revision `2026-07-28` and the older `initialize` handshake. stdout carries only JSON-RPC. Logs go to stderr.

Tools:

- `run_build` — `projectDir`, `tasks`, optional `maxFailures`, `includeWarnings`, `timings`. Returns the compact 1.3 report in `structuredContent`, with a short text summary.
- `parse_log` — `logPath` or `logText`, optional `projectDir`. Returns the same report without rebuilding.
- `get_failure` — `projectDir`, `index`. Returns one failure with a longer `rawExcerpt`, capped at 40 lines and 8 KB.
- `get_timings` — `projectDir`, optional `limit`. Returns the slowest tasks from `build/abr/timings.json`.

`projectDir` must exist and contain `gradlew`. `run_build` executes only that wrapper. Task names must match a plain Gradle path. `--timeout` defaults to 600 seconds and can also be set with `ABR_MCP_TIMEOUT`.

Sample client config:

```json
{
  "mcpServers": {
    "abr": {
      "command": "java",
      "args": ["-jar", "/absolute/path/to/abr.jar", "mcp", "--timeout", "600"]
    }
  }
}
```

## Failure kinds

| Kind | Typical source | Fixture |
| --- | --- | --- |
| `compile` | Kotlin or Java compile error | `fixtures/kotlin-error` (`MainActivity.kt:11`) |
| `test` | Failing JUnit test | `fixtures/failing-test` (`MathTest.addsWrong`) |
| `lint` | Android lint error | `fixtures/lint-error` (`NewApi`) |
| `manifest` | Manifest merger conflict | `fixtures/manifest-merger` |
| `aapt` | AAPT2 resource error | `fixtures/aapt-missing-resource` (`@string/missing_label`) |
| `dependency` | Unresolved Maven coordinate | `fixtures/dependency-missing` (`com.example.abr:does-not-exist:9.9.9`) |
| `configuration` | Gradle configuration failure | reported from the console log |
| `gradle` | Other Gradle failure | fallback when no tighter kind matches |
| `gradle-problem` | Gradle problems report | `fixtures/problems-java-error` |
| `ksp` | KSP processor error | `fixtures/ksp-error` |
| `kapt` | KAPT processor error | `fixtures/kapt-error` |
| `dex` | D8 duplicate type | `fixtures/dex-duplicate` |
| `r8` | R8 missing class | `fixtures/r8-missing` |

## SARIF

`--format sarif` writes SARIF 2.1.0. Each failure becomes one result:

- `ruleId` is the failure `kind`
- `level` is `error` or `warning`
- `message.text` is the failure message
- `locations[].physicalLocation` uses a path relative to the project root, plus `startLine` and `startColumn` when known
- `properties.hint` holds the hint

SARIF lists every failure, including failures collapsed or truncated in the JSON report.

## JSON schema

Schema version `1.3`. Machine-readable schema: [`schema/agent-report.schema.json`](schema/agent-report.schema.json). Version `1.3` adds `failures[].causeFile` / `causeLine` for the first in-project production frame of a test failure, and `summary.skippedTasks` for later tasks that did not run. Version `1.2` makes the default JSON compact. Version `1.1` added `source` and allowed `tasks[].durationMs` to be `null`. Existing `1.0`, `1.1`, and `1.2` fields keep the same meaning when they are present.

| Field | Meaning |
| --- | --- |
| `schemaVersion` | Report schema version (`1.3`) |
| `status` | `success` or `failure` |
| `durationMs` | Wall time of the whole `abr` run or parse |
| `source` | `gradle` when `abr run` executed the build, `log` when the report was parsed from an existing log |
| `gradle.command` | Gradle command, with paths relative to the project root |
| `gradle.exitCode` | Gradle process exit code |
| `gradle.requestedTasks` | Tasks passed on the command line |
| `taskCounts` | `total`, `failed`, `executed`, `upToDate`, and `skipped` |
| `tasks[]` | Failed tasks by default. The full list is present only with `--timings`. `durationMs` is `null` when `source` is `log` |
| `summary.failureCount` | Number of failures after identical kind, rule, and message are collapsed, before `--max-failures` |
| `summary.truncated` | Collapsed failures omitted by `--max-failures`. Omitted when zero |
| `summary.kinds` | Counts by `kind` after collapse |
| `summary.skippedTasks` | Later tasks that were skipped after a failure. Empty when none |
| `failures[]` | Compact failure list |
| `failures[].kind` | One of the kinds listed above |
| `failures[].file` / `line` / `column` | Location when known. For a collapsed failure, this is the first location |
| `failures[].message` | What failed |
| `failures[].hint` | Probable cause / next check |
| `failures[].rawExcerpt` | Log or report excerpt, default at most 10 lines and 1024 bytes |
| `failures[].className` / `method` | Failed test identity, or the class named by a dex/R8 error |
| `failures[].ruleId` | Lint rule id, or the Gradle problem id when the failure came from a problems report |
| `failures[].count` | Present when identical failures were collapsed. The value is at least 2 |
| `failures[].locations` | Up to 10 locations for a collapsed failure |
| `failures[].locationsTruncated` | Locations omitted from `locations`. Omitted when zero |
| `failures[].causeFile` / `causeLine` | First in-project production frame for a test failure, when the stack has one |
| `logFile` | Relative path to the full Gradle log |
| `timingsFile` | Relative path to the full task timing list |

Null and empty fields are omitted. Duplicate failures are removed. Failures that share `kind`, `ruleId`, and message are collapsed into one entry. Test failures collapse by class and method instead of by message.

## Limitations

- Instrumented and device tests are out of scope.
- detekt is parsed only when a SARIF report is already present.
- `--from-log` cannot recover per-task durations.
- Gradle 8.13 writes structured problems into `problems-report.html`. The JSON inside that HTML is an internal format. A standalone public `problems.json` is still an open request ([gradle/gradle#32586](https://github.com/gradle/gradle/issues/32586)). `abr` reads the 8.13 HTML payload when the log says a problems report is available, and falls back to console parsing when it does not.
- Gradle 9.9 changed the embedded problems format. `abr` parses the 8.13 shape defensively.
- Hints are heuristic.

## Related work

Gradle `--agent` and `build-summary.json` are in-progress work ([gradle/gradle#39245](https://github.com/gradle/gradle/issues/39245)). `abr` is a local Android report: compile, KSP/KAPT, D8/R8, JUnit, lint, and manifest failures in one schema 1.3 JSON file or SARIF, without a hosted scan and without editing the target project.

## Tests

```bash
export ANDROID_HOME=/path/to/android-sdk
./gradlew test
```

Parser unit tests use sample logs and XML. Integration tests copy each fixture to a temp directory, run `abr`, then feed the captured `build/abr/gradle.log` through `abr parse --from-log`.

## License

Copyright 2026 Olivier Regimbal-Côté

Licensed under the Apache License, Version 2.0. See [LICENSE](LICENSE).
