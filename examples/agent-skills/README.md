# Agent Skills

Store an [Agent Skill](https://agentskills.io/specification) in Apicurio Registry as a `SKILL` artifact, and
use a compatibility rule to stop a new version from silently dropping a tool that agents rely on.

[`pdf-processing/SKILL.md`](pdf-processing/SKILL.md) is the example skill. Its body contains `---` lines,
which do not end the frontmatter.

> Skills are executable instructions for AI agents. The registry checks their format and the compatibility of
> their versions, not their safety. Review a skill before you let an agent use it.

This example has no Compose file or `demo.sh`: run the commands against any registry, for example
`docker run -p 8080:8080 apicurio/apicurio-registry:latest-snapshot`.

## Steps

```bash
API=${API:-http://localhost:8080/apis/registry/v3}
GROUP=skills
SKILL_JSON=$(jq -Rs . pdf-processing/SKILL.md)

# 1. Create the skill without an artifact ID: the artifact ID is the skill's name, pdf-processing.
curl -s -X POST "$API/groups/$GROUP/artifacts" -H 'Content-Type: application/json' -d "{
  \"firstVersion\": {\"content\": {\"content\": $SKILL_JSON, \"contentType\": \"text/markdown\"}}
}" | jq '.artifact | {artifactId, artifactType}'
# {"artifactId": "pdf-processing", "artifactType": "SKILL"}

# 2. Validate every new version and keep its tools.
curl -s -X POST "$API/groups/$GROUP/artifacts/pdf-processing/rules" -H 'Content-Type: application/json' \
  -d '{"ruleType": "VALIDITY", "config": "FULL"}'
curl -s -X POST "$API/groups/$GROUP/artifacts/pdf-processing/rules" -H 'Content-Type: application/json' \
  -d '{"ruleType": "COMPATIBILITY", "config": "BACKWARD"}'

# 3. A new version that changes only the instructions is accepted.
V2=$(sed 's/Summarise the extracted text/Summarise the extracted text and tables/' pdf-processing/SKILL.md | jq -Rs .)
curl -s -X POST "$API/groups/$GROUP/artifacts/pdf-processing/versions" -H 'Content-Type: application/json' \
  -d "{\"content\": {\"content\": $V2, \"contentType\": \"text/markdown\"}}" | jq '{version}'
# {"version": "2"}

# 4. A new version that removes the Read tool is rejected by the BACKWARD rule.
V3=$(sed 's/^allowed-tools: .*/allowed-tools: Bash(python3:*)/' pdf-processing/SKILL.md | jq -Rs .)
curl -s -o /dev/stderr -w '%{http_code}\n' -X POST "$API/groups/$GROUP/artifacts/pdf-processing/versions" \
  -H 'Content-Type: application/json' -d "{\"content\": {\"content\": $V3, \"contentType\": \"text/markdown\"}}"
# 400, with a violation whose context is /allowed-tools

# 5. An artifact ID that differs from the skill's name is rejected.
curl -s -o /dev/null -w '%{http_code}\n' -X POST "$API/groups/$GROUP/artifacts" -H 'Content-Type: application/json' \
  -d "{\"artifactId\": \"my-pdf-skill\", \"firstVersion\": {\"content\": {\"content\": $SKILL_JSON, \"contentType\": \"text/markdown\"}}}"
# 400
```

## Learn more

- [Agent Skill (`SKILL`) artifacts](../../docs/modules/ROOT/pages/getting-started/assembly-artifact-reference.adoc):
  validation, compatibility and artifact ID rules.
