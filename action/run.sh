#!/usr/bin/env bash
# Run abr for the composite action, or for a local simulation of that action.
set -euo pipefail

action_path="${GITHUB_ACTION_PATH:-$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)}"
repo_root="$(cd "$action_path/.." && pwd)"
workspace="${GITHUB_WORKSPACE:-$(pwd)}"

tasks_input="${ABR_TASKS:-}"
working_directory="${ABR_WORKING_DIRECTORY:-.}"
format="${ABR_FORMAT:-json}"
max_failures="${ABR_MAX_FAILURES:-20}"
include_warnings="${ABR_INCLUDE_WARNINGS:-false}"
fail_on_failure="${ABR_FAIL_ON_FAILURE:-true}"
upload_sarif="${ABR_UPLOAD_SARIF:-true}"
jar_input="${ABR_JAR:-}"

truthy() {
  case "${1,,}" in
    1|true|yes|on) return 0 ;;
    *) return 1 ;;
  esac
}

write_output() {
  local key="$1"
  local value="$2"
  if [[ -n "${GITHUB_OUTPUT:-}" ]]; then
    printf '%s=%s\n' "$key" "$value" >> "$GITHUB_OUTPUT"
  fi
  printf 'abr-output %s=%s\n' "$key" "$value"
}

if [[ -z "$tasks_input" ]]; then
  echo "abr: tasks input is required" >&2
  exit 2
fi

case "$format" in
  json|sarif|both) ;;
  *)
    echo "abr: format must be json, sarif, or both" >&2
    exit 2
    ;;
esac

if [[ "$working_directory" = /* ]]; then
  project_dir="$working_directory"
else
  project_dir="$workspace/$working_directory"
fi
project_dir="$(cd "$project_dir" && pwd)"

if [[ ! -d "$project_dir" ]]; then
  echo "abr: working directory does not exist: $project_dir" >&2
  exit 2
fi

sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
if [[ -n "$sdk" && ! -f "$project_dir/local.properties" ]]; then
  printf 'sdk.dir=%s\n' "$sdk" > "$project_dir/local.properties"
fi

resolve_jar() {
  if [[ -n "$jar_input" ]]; then
    if [[ "$jar_input" == http://* || "$jar_input" == https://* ]]; then
      local dest="${RUNNER_TEMP:-/tmp}/abr-download.jar"
      echo "abr: downloading $jar_input"
      curl -fsSL "$jar_input" -o "$dest"
      printf '%s\n' "$dest"
      return
    fi
    if [[ "$jar_input" = /* ]]; then
      printf '%s\n' "$jar_input"
    else
      printf '%s\n' "$workspace/$jar_input"
    fi
    return
  fi

  local dist_jar="$repo_root/build/dist/abr.jar"
  if [[ -f "$dist_jar" ]]; then
    printf '%s\n' "$dist_jar"
    return
  fi

  echo "abr: building fat jar" >&2
  (cd "$repo_root" && ./gradlew dist --quiet)
  printf '%s\n' "$dist_jar"
}

jar="$(resolve_jar)"
if [[ ! -f "$jar" ]]; then
  echo "abr: jar not found: $jar" >&2
  exit 3
fi

if ! command -v java >/dev/null 2>&1; then
  echo "abr: java is not on PATH" >&2
  exit 3
fi

# Always write JSON so the summary and outputs can be read. SARIF is added when requested.
abr_format="json"
if [[ "$format" == "sarif" || "$format" == "both" ]]; then
  abr_format="both"
fi

json_report="$project_dir/build/agent-report.json"
sarif_report="$project_dir/build/agent-report.sarif"

args=(run --project "$project_dir" --format "$abr_format" --max-failures "$max_failures" --out "$json_report")
if truthy "$include_warnings"; then
  args+=(--include-warnings)
fi
args+=(--)

# Tasks may be space-separated or one task per line.
read -r -a task_args <<< "${tasks_input//$'\n'/ }"
if [[ ${#task_args[@]} -eq 0 ]]; then
  echo "abr: tasks input is required" >&2
  exit 2
fi
args+=("${task_args[@]}")

set +e
java -jar "$jar" "${args[@]}"
abr_exit=$?
set -e

status="error"
failure_count=""
report_path="$json_report"
if [[ -f "$json_report" ]]; then
  status="$(python3 -c 'import json,sys; print(json.load(open(sys.argv[1]))["status"])' "$json_report")"
  failure_count="$(python3 -c 'import json,sys; print(json.load(open(sys.argv[1]))["summary"]["failureCount"])' "$json_report")"
fi
if [[ "$format" == "sarif" && -f "$sarif_report" ]]; then
  report_path="$sarif_report"
fi

write_output "status" "$status"
write_output "failure-count" "$failure_count"
write_output "report-path" "$report_path"
write_output "sarif-path" "$sarif_report"

should_upload="false"
if truthy "$upload_sarif" && [[ "$abr_format" == "both" && -f "$sarif_report" && "${GITHUB_ACTIONS:-}" == "true" ]]; then
  should_upload="true"
fi
write_output "upload-sarif" "$should_upload"

if [[ -f "$json_report" ]]; then
  prefix="."
  if [[ "$project_dir" != "$workspace" ]]; then
    prefix="${project_dir#"$workspace"/}"
  fi
  summary_file="$(mktemp)"
  java -jar "$jar" summary --report "$json_report" --path-prefix "$prefix" --out "$summary_file"
  cat "$summary_file"
  if [[ -n "${GITHUB_STEP_SUMMARY:-}" ]]; then
    cat "$summary_file" >> "$GITHUB_STEP_SUMMARY"
  fi
  rm -f "$summary_file"
fi

if [[ "$abr_exit" -eq 0 ]]; then
  exit 0
fi
if [[ "$abr_exit" -eq 1 ]] && ! truthy "$fail_on_failure"; then
  echo "abr: build failed; fail-on-failure is false, so the action succeeds"
  exit 0
fi
exit "$abr_exit"
