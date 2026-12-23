# Agent Skills: step-by-step guide

This guide walks through Apicurio Registry's `SKILL` artifact type with a running example. Follow it on your
own, or use it as the script for a live demo. Every step builds on the previous ones, so run them in order.

**Time:** about 10 minutes. **You will see:**

- a skill published without an artifact ID, which takes its `name`;
- an artifact ID that differs from the name, rejected;
- a compatible new version, and a version that removes a tool, rejected by a `BACKWARD` rule.

For the reference documentation, see *Agent Skill (`SKILL`) artifacts* in the Registry documentation
([source](../../docs/modules/ROOT/pages/getting-started/assembly-artifact-reference.adoc)).

## Before you start

You need:

- Docker with Docker Compose v2, or Podman with a Compose provider;
- `curl` and `jq`;
- a shell: bash or zsh;
- a browser, for the UI;
- free ports 8081 (Registry API) and 8888 (Registry UI). If they are in use, see
  [Using other ports](#using-other-ports).

Run every command from this directory:

```bash
cd examples/agent-skills
```

## Step 1: Start the example

```bash
docker compose up -d
docker compose ps --format '{{.Name}}: {{.Status}}'
```

```
apicurio-registry-api-agent-skills: Up ...
apicurio-registry-ui-agent-skills: Up ...
```

## Step 2: Publish the skill and check everything works

```bash
./demo.sh
```

It ends with:

```
All checks passed.
```

The script deletes and recreates its group, so it is safe to run again. The data it creates:

| Group | Artifacts |
|-------|-----------|
| `skills` | `pdf-processing` (`SKILL`, versions 1 and 2) |

## Step 3: Load the helper commands

```bash
source ./demo-env.sh
```

## Step 4: The artifact ID is the skill's name

The specification requires a skill's `name` to match its directory; in the registry the artifact ID plays that
role, so a skill created without an artifact ID gets its `name`.

```bash
call GET /groups/skills/artifacts/pdf-processing | jq '{artifactId, artifactType}'
```

```
{"artifactId": "pdf-processing", "artifactType": "SKILL"}
```

An artifact ID that differs from the name is rejected:

```bash
status POST /groups/skills/artifacts "$(jq -Rs '{artifactId: "my-pdf-skill",
  firstVersion: {content: {content: ., contentType: "text/markdown"}}}' pdf-processing/SKILL.md)"
```

```
400
```

**In the UI:** open <http://localhost:8888>, then the `skills` group: `pdf-processing` is listed as an Agent
Skill.

## Step 5: Removing a tool breaks compatibility

The artifact has a `BACKWARD` rule: a new version must keep every tool in `allowed-tools`, so agents that rely
on the skill using a tool keep working. Adding a tool is allowed.

```bash
call POST /groups/skills/artifacts/pdf-processing/versions "$(sed \
  's/^allowed-tools: .*/allowed-tools: Bash(python3:*)/' pdf-processing/SKILL.md \
  | jq -Rs '{content: {content: ., contentType: "text/markdown"}}')" | jq '{status, causes}'
```

Version 2 allows `Bash(python3:*) Read Write`, so both `Read` and `Write` are reported:

```
{"status": 400, "causes": [{"description": "Tool 'Write' is in 'allowed-tools' of one version but not the other. ...", "context": "/allowed-tools"}, {"description": "Tool 'Read' ...", "context": "/allowed-tools"}]}
```

## Step 6: Clean up

```bash
docker compose down -v
```

## Presenter notes

- **Before the session:** run steps 1 to 3 in advance, so the images are downloaded and the data exists.
- **The story in one sentence per step:** a skill is identified by its name; `allowed-tools` is a permission
  set, and the registry stops a new version from silently changing it.
- **Questions that usually come up:**
  - *Does the registry check that a skill is safe?* No. It checks the format and compatibility; review the
    instructions as you would review code.
  - *Can I store the scripts of a skill?* Not yet: only `SKILL.md`.
- **To reset between runs:** `docker compose down -v`, then steps 1 to 3 again.

## Troubleshooting

| Symptom | What to do |
|---|---|
| `demo.sh` times out waiting for the Registry | Check `docker logs apicurio-registry-api-agent-skills`. Usually a port conflict: see [Using other ports](#using-other-ports). |
| `artifact type is detected` fails | The image predates the `SKILL` type; use a local build (see the README). |
| Helper commands print nothing, or `jq: error` | Check that `curl` and `jq` are installed, and that you ran `source ./demo-env.sh` in the current shell. |

## Using other ports

If ports 8081 or 8888 are in use, choose others, and tell both Compose and the helpers:

```bash
export REGISTRY_PORT=18081 UI_PORT=18888
docker compose up -d
API=http://localhost:$REGISTRY_PORT/apis ./demo.sh
export API=http://localhost:$REGISTRY_PORT/apis
source ./demo-env.sh
```

The UI is then at `http://localhost:18888`.
