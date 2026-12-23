#!/usr/bin/env bash
# Simulate the composite action locally. This Origin checkout cannot run GitHub Actions,
# and this machine has neither Docker nor act.
set -euo pipefail

root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$root"

if [[ -z "${ANDROID_HOME:-}" && -z "${ANDROID_SDK_ROOT:-}" ]]; then
  echo "ANDROID_HOME or ANDROID_SDK_ROOT is required" >&2
  exit 1
fi
export ANDROID_HOME="${ANDROID_HOME:-$ANDROID_SDK_ROOT}"
export ANDROID_SDK_ROOT="${ANDROID_SDK_ROOT:-$ANDROID_HOME}"
export GITHUB_WORKSPACE="$root"
export GITHUB_ACTION_PATH="$root/action"
unset GITHUB_ACTIONS || true

./gradlew dist --quiet

run_case() {
  local name="$1"
  shift
  local out_dir
  out_dir="$(mktemp -d)"
  export GITHUB_OUTPUT="$out_dir/outputs"
  export GITHUB_STEP_SUMMARY="$out_dir/summary.md"
  : > "$GITHUB_OUTPUT"
  : > "$GITHUB_STEP_SUMMARY"

  set +e
  bash "$root/action/run.sh"
  local exit_code=$?
  set -e

  echo "---- $name exit $exit_code ----"
  cat "$GITHUB_OUTPUT"
  echo "---- $name summary ----"
  cat "$GITHUB_STEP_SUMMARY"
  printf '%s\n' "$exit_code" > "$out_dir/exit"
  printf '%s\n' "$out_dir"
}

assert_output() {
  local file="$1"
  local key="$2"
  local expected="$3"
  local actual
  actual="$(awk -F= -v key="$key" '$1 == key { print substr($0, index($0, "=") + 1) }' "$file")"
  if [[ "$actual" != "$expected" ]]; then
    echo "expected $key=$expected, got $actual" >&2
    exit 1
  fi
}

# Passing fixture.
ABR_TASKS=":app:assembleDebug" \
ABR_WORKING_DIRECTORY="fixtures/passing" \
ABR_FORMAT="json" \
ABR_FAIL_ON_FAILURE="true" \
ABR_UPLOAD_SARIF="false" \
ABR_JAR="$root/build/dist/abr.jar" \
  run_case passing >/tmp/abr-action-passing.log
passing_dir="$(tail -n 1 /tmp/abr-action-passing.log)"
passing_exit="$(cat "$passing_dir/exit")"
if [[ "$passing_exit" != "0" ]]; then
  cat /tmp/abr-action-passing.log
  echo "passing fixture action failed" >&2
  exit 1
fi
assert_output "$passing_dir/outputs" status success
assert_output "$passing_dir/outputs" failure-count 0
passing_report="$(awk -F= '$1 == "report-path" { print substr($0, index($0, "=") + 1) }' "$passing_dir/outputs")"
test -f "$passing_report"
grep -Fq '**Status:** `success`' "$passing_dir/summary.md"
grep -Fq 'No failures.' "$passing_dir/summary.md"

# Failing fixture, action stays green because fail-on-failure is false.
ABR_TASKS=":app:assembleDebug" \
ABR_WORKING_DIRECTORY="fixtures/kotlin-error" \
ABR_FORMAT="both" \
ABR_FAIL_ON_FAILURE="false" \
ABR_UPLOAD_SARIF="false" \
ABR_JAR="$root/build/dist/abr.jar" \
  run_case failing >/tmp/abr-action-failing.log
failing_dir="$(tail -n 1 /tmp/abr-action-failing.log)"
failing_exit="$(cat "$failing_dir/exit")"
if [[ "$failing_exit" != "0" ]]; then
  cat /tmp/abr-action-failing.log
  echo "failing fixture should succeed when fail-on-failure is false" >&2
  exit 1
fi
assert_output "$failing_dir/outputs" status failure
failing_count="$(awk -F= '$1 == "failure-count" { print substr($0, index($0, "=") + 1) }' "$failing_dir/outputs")"
if [[ "$failing_count" -lt 1 ]]; then
  echo "expected at least one failure, got $failing_count" >&2
  exit 1
fi
failing_report="$(awk -F= '$1 == "report-path" { print substr($0, index($0, "=") + 1) }' "$failing_dir/outputs")"
test -f "$failing_report"
test -f "$root/fixtures/kotlin-error/build/agent-report.sarif"
grep -Fq '**Status:** `failure`' "$failing_dir/summary.md"
grep -Fq 'MainActivity.kt:11' "$failing_dir/summary.md"
grep -Fq 'Hint:' "$failing_dir/summary.md"
grep -Fq 'fixtures/kotlin-error/app/src/main/java/com/example/abr/MainActivity.kt#L11' "$failing_dir/summary.md"

# The same failure must fail the action when fail-on-failure stays at the default.
ABR_TASKS=":app:assembleDebug" \
ABR_WORKING_DIRECTORY="fixtures/kotlin-error" \
ABR_FORMAT="json" \
ABR_FAIL_ON_FAILURE="true" \
ABR_UPLOAD_SARIF="false" \
ABR_JAR="$root/build/dist/abr.jar" \
  run_case failing-strict >/tmp/abr-action-strict.log
strict_dir="$(tail -n 1 /tmp/abr-action-strict.log)"
strict_exit="$(cat "$strict_dir/exit")"
if [[ "$strict_exit" == "0" ]]; then
  cat /tmp/abr-action-strict.log
  echo "fail-on-failure=true should fail the action" >&2
  exit 1
fi
assert_output "$strict_dir/outputs" status failure

mkdir -p "$root/build/action-test"
cp "$failing_dir/summary.md" "$root/build/action-test/failing-summary.md"
cp "$passing_dir/summary.md" "$root/build/action-test/passing-summary.md"
echo "action simulation passed"
echo "failing summary: $root/build/action-test/failing-summary.md"
