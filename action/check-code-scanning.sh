#!/usr/bin/env bash
# Probe whether this repository can accept a code scanning SARIF upload.
# Private repositories without GitHub Advanced Security / code scanning must
# skip the upload instead of failing the action.
set -euo pipefail

write_available() {
  local value="$1"
  if [[ -n "${GITHUB_OUTPUT:-}" ]]; then
    printf 'available=%s\n' "$value" >> "$GITHUB_OUTPUT"
  fi
  printf 'abr-output code-scanning-available=%s\n' "$value"
}

api="${GITHUB_API_URL:-https://api.github.com}"
repo="${GITHUB_REPOSITORY:-}"
token="${GITHUB_TOKEN:-${GH_TOKEN:-}}"

if [[ -z "$repo" || -z "$token" ]]; then
  echo "abr: missing repository or token; skipping SARIF upload"
  write_available false
  exit 0
fi

body_file="$(mktemp)"
trap 'rm -f "$body_file"' EXIT

http_code="$(
  curl -sS -o "$body_file" -w '%{http_code}' \
    -H "Authorization: Bearer ${token}" \
    -H "Accept: application/vnd.github+json" \
    -H "X-GitHub-Api-Version: 2022-11-28" \
    "${api}/repos/${repo}/code-scanning/alerts?per_page=1"
)"
body="$(cat "$body_file")"

if [[ "$http_code" == "200" ]]; then
  write_available true
  exit 0
fi

if grep -qiE 'code scanning is not enabled|advanced security|not enabled for this repository' <<<"$body"; then
  echo "abr: code scanning is not enabled for ${repo}; SARIF upload will be skipped"
  write_available false
  exit 0
fi

echo "abr: unexpected code scanning probe status ${http_code}: ${body}" >&2
exit 1
