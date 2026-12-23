# Changelog

All notable changes to this project are documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/),
and this project uses [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [0.1.1] - 2026-12-23

### Added

- JSON schema 1.3 with `causeFile` / `causeLine` on test failures and `summary.skippedTasks`.
- AAPT resource XML parse errors report kind `aapt` with file and line.
- AndroidManifest AAPT errors report kind `manifest`.
- Missing-resource hints name a nearby defined resource when one exists.
- Compile hints for a missing package or import, and for constructor arity.
- Lint excerpts keep the `Previously defined here` location.

### Changed

- MCP tool results put the compact report in `structuredContent` and a short summary in `content`, without a second full copy.
- Test failures collapse by class and method, not by message.
- `abr mcp` reuses the Gradle daemon across calls in one long-lived server process.

## [0.1.0] - 2026-12-23

### Added

- `abr run` executes Gradle tasks in an Android project and writes a compact JSON report.
- JSON schema 1.2 with collapsed failures, capped excerpts, and failed tasks only by default.
- SARIF 2.1.0 output through `--format sarif` or `--format both`.
- `abr parse --from-log` rebuilds the same report from a saved Gradle console log or stdin.
- Parsers for compile, test, lint, manifest merger, AAPT, dependency, KSP, KAPT, D8, R8, and Gradle problems-report failures.
- Per-task timings in `build/abr/timings.json`, with `--timings` to embed the full list.
- Composite GitHub Action in `action/` with status outputs, a Markdown step summary, and optional SARIF upload.
- `abr mcp` stdio server with `run_build`, `parse_log`, `get_failure`, and `get_timings`.
- Fixture projects and tests for passing builds and the main failure kinds.

[0.1.0]: https://github.com/olirege/abr/releases/tag/v0.1.0
