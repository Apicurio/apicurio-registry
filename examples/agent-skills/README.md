# Agent Skills

A complete, local example of storing [Agent Skills](https://agentskills.io/specification) in Apicurio Registry
as `SKILL` artifacts:

- **Apicurio Registry** stores [`pdf-processing/SKILL.md`](pdf-processing/SKILL.md), takes the artifact ID from
  the skill's `name`, validates the frontmatter, and uses a `BACKWARD` compatibility rule to reject a version
  that removes a pre-approved tool.
- **Apicurio Registry UI** lists the skill and its versions.

> Skills are executable instructions for AI agents. The registry checks their format and the compatibility of
> their versions, not their safety. Review a skill before you let an agent use it.

**New to this? Follow the [step-by-step guide](GUIDE.md).** It walks through every check in the API, with
commands and expected output, in about 10 minutes.

## Quick start

Requires Docker (or Podman) with Compose v2, `curl` and `jq`.

```bash
docker compose up -d     # starts the Registry and its UI
./demo.sh                # publishes the skill, then checks the expected behaviour
```

`demo.sh` prints one line per check and ends with `All checks passed.` (it exits non-zero if a check
fails). Then open the UI at <http://localhost:8888>.

To explore the API yourself, load the helper commands:

```bash
source ./demo-env.sh
call GET /groups/skills/artifacts/pdf-processing/versions
```

Stop and remove everything with `docker compose down -v`.

## Services

| Service               | URL                   | Purpose                      |
|-----------------------|-----------------------|------------------------------|
| Apicurio Registry API | http://localhost:8081 | Stores and checks the skills |
| Apicurio Registry UI  | http://localhost:8888 | Web console                  |

## Files

| File | Purpose |
|------|---------|
| [`GUIDE.md`](GUIDE.md) | Step-by-step walkthrough and presenter notes |
| [`pdf-processing/SKILL.md`](pdf-processing/SKILL.md) | The example skill; its body contains `---` lines, which do not end the frontmatter |
| [`docker-compose.yml`](docker-compose.yml) | The services; the Registry configuration is in its `environment` |
| [`demo.sh`](demo.sh) | Publishes the skill and checks the expected behaviour |
| [`demo-env.sh`](demo-env.sh) | Shell helpers (`status`, `call`) to call the API by hand |

## Notes

- **Other ports:** if 8081 or 8888 are in use, see [Using other ports](GUIDE.md#using-other-ports).
- **Local build:** the example uses the `latest-snapshot` images, which include the `SKILL` type only once it
  is merged. To run a locally built registry, build it (`./mvnw install -pl distro/docker -am -DskipTests`),
  build `distro/docker/target/docker/Dockerfile.jvm` as an image, and start the example with
  `REGISTRY_IMAGE=<that image> docker compose up -d`.
- **Local only:** in-memory storage and no authentication.
- **Single file:** only `SKILL.md` is stored; skill directories with scripts or other files are not supported
  yet.

## Learn more

- *Agent Skill (`SKILL`) artifacts* in the Registry documentation
  ([source](../../docs/modules/ROOT/pages/getting-started/assembly-artifact-reference.adoc)): validation,
  compatibility and artifact ID rules.
- [ADR-0014](../../adr/0014-agent-registry.md): the agent registry.
