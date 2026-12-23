#!/usr/bin/env bash
# Publishes the pdf-processing Agent Skill and verifies the SKILL artifact type against the running example.
# Usage: ./demo.sh   (after `docker compose up -d`; requires curl and jq)
# Prints one ok/FAIL line per check, ends with "All checks passed." and exits non-zero on failure.
set -euo pipefail

cd "$(dirname "$0")"
API=${API:-http://localhost:8081/apis}
V3="$API/registry/v3"
GROUP=skills
SKILL_FILE=pdf-processing/SKILL.md
failures=0

# check <description> <expected> <actual>
check() {
  if [[ "$3" == "$2" ]]; then
    printf '  ok    %-62s %s\n' "$1" "$3"
  else
    printf '  FAIL  %-62s %s (expected %s)\n' "$1" "$3" "$2"
    failures=$((failures + 1))
  fi
}

# post <path> <json body>: prints the response body, then the HTTP status on the last line
post() {
  curl -s -w '\n%{http_code}' -X POST "$V3$1" -H 'Content-Type: application/json' -d "$2"
}

# create_body [artifactId] < SKILL.md: a create-artifact request for the skill on stdin
create_body() {
  jq -Rs --arg id "${1:-}" '{firstVersion: {content: {content: ., contentType: "text/markdown"}}}
    + (if $id == "" then {} else {artifactId: $id} end)'
}

# version_body < SKILL.md: a create-version request for the skill on stdin
version_body() {
  jq -Rs '{content: {content: ., contentType: "text/markdown"}}'
}

# wait_for <name> <url>: polls every 2s, gives up after WAIT_TIMEOUT seconds (default 180)
wait_for() {
  local deadline=$((SECONDS + ${WAIT_TIMEOUT:-180}))
  until curl -sf "$2" > /dev/null; do
    if [ "$SECONDS" -ge "$deadline" ]; then
      echo "Timed out waiting for $1 at $2 (is 'docker compose up' running?)" >&2
      exit 1
    fi
    sleep 2
  done
}

echo "Waiting for Registry..."
wait_for Registry "$V3/system/info"

# Start from an empty group, so the script can run twice
curl -s -o /dev/null -X DELETE "$V3/groups/$GROUP"

echo "The artifact ID is the skill's name:"
response=$(post "/groups/$GROUP/artifacts" "$(create_body < "$SKILL_FILE")")
check "create without an artifact ID" 200 "$(tail -n1 <<< "$response")"
check "artifact ID is the skill's name" pdf-processing "$(sed '$d' <<< "$response" | jq -r .artifact.artifactId)"
check "artifact type is detected" SKILL "$(sed '$d' <<< "$response" | jq -r .artifact.artifactType)"
response=$(post "/groups/$GROUP/artifacts" "$(create_body my-pdf-skill < "$SKILL_FILE")")
check "create with an artifact ID that is not the name is rejected" 400 "$(tail -n1 <<< "$response")"

echo "Rules:"
check "add VALIDITY FULL" 204 "$(post "/groups/$GROUP/artifacts/pdf-processing/rules" \
  '{"ruleType": "VALIDITY", "config": "FULL"}' | tail -n1)"
check "add COMPATIBILITY BACKWARD" 204 "$(post "/groups/$GROUP/artifacts/pdf-processing/rules" \
  '{"ruleType": "COMPATIBILITY", "config": "BACKWARD"}' | tail -n1)"

echo "New versions:"
# New instructions and one more tool: compatible under BACKWARD
response=$(post "/groups/$GROUP/artifacts/pdf-processing/versions" "$(sed \
  -e 's/Summarise the extracted text/Summarise the extracted text and tables/' \
  -e 's/^allowed-tools: .*/allowed-tools: Bash(python3:*) Read Write/' "$SKILL_FILE" | version_body)")
check "new instructions and an added tool are accepted" 200 "$(tail -n1 <<< "$response")"
check "the new version is 2" 2 "$(sed '$d' <<< "$response" | jq -r .version)"
# Without Read: an agent relying on the skill reading files would break
response=$(post "/groups/$GROUP/artifacts/pdf-processing/versions" "$(sed \
  -e 's/^allowed-tools: .*/allowed-tools: Bash(python3:*) Write/' "$SKILL_FILE" | version_body)")
check "a removed tool is rejected by BACKWARD" 400 "$(tail -n1 <<< "$response")"
check "the violation names the field" /allowed-tools "$(sed '$d' <<< "$response" | jq -r '.causes[0].context')"
# allowed-tools as a YAML list instead of a space-separated string
response=$(post "/groups/$GROUP/artifacts/pdf-processing/versions" "$(sed \
  -e 's/^allowed-tools: .*/allowed-tools: [Bash(python3:*), Read]/' "$SKILL_FILE" | version_body)")
check "allowed-tools as a list is rejected by VALIDITY" 400 "$(tail -n1 <<< "$response")"
response=$(post "/groups/$GROUP/artifacts/pdf-processing/versions" "$(sed \
  -e 's/^name: .*/name: pdf-tools/' "$SKILL_FILE" | version_body)")
check "a version with another name is rejected" 400 "$(tail -n1 <<< "$response")"
check "the artifact still has 2 versions" 2 \
  "$(curl -s "$V3/groups/$GROUP/artifacts/pdf-processing/versions" | jq -r .count)"

if [[ $failures -gt 0 ]]; then
  echo "$failures check(s) failed."
  exit 1
fi
echo "All checks passed."
