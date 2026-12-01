# Writing an example

Every example shows one feature set end to end, and checks itself. The reference is
[`per-resource-authorization`](per-resource-authorization/). Start from the skeleton in
[`_template/`](_template/):

```bash
cp -r examples/_template examples/<feature>
```

Then replace every `<placeholder>`, rename the `*-template` container names to `*-<feature>`, and
delete the template comments. The skeleton runs as-is (`docker compose up -d && ./demo.sh`), so you
can check it works before changing anything.

## Required files

| File | Purpose |
|---|---|
| `README.md` | Summary, quick start, services, files, notes, learn more |
| `GUIDE.md` | Step-by-step walkthrough with API commands, expected output and UI screenshots |
| `docker-compose.yml` | Everything the example needs; nothing to install apart from Docker, `curl` and `jq` |
| `demo.sh` | Seeds the data, then checks the expected behaviour; exits non-zero on any failure |
| `demo-env.sh` | Optional: shell helpers to call the API by hand (`source ./demo-env.sh`) |
| `images/` | Optional: screenshots, named `NN-what-it-shows.png` in step order |
| `ci.env` | Optional: settings for CI (see [In CI](#in-ci)) |

Example-specific files (rules, schemas, configuration) live next to these, with a comment on each
non-obvious line.

## Rules

- **Two commands to run it:** `docker compose up -d` then `./demo.sh`. Success is the literal line
  `All checks passed.`
- **`demo.sh` checks behaviour, not just reachability.** Assert exact status codes and exact values,
  including the failure cases (400 on a rule violation, 403 on a denial). Each check prints one
  `ok`/`FAIL` line. It must be safe to run twice. CI runs it, so it must not need a browser or input.
- **One idea per guide step.** Show the API command, its expected output, then the same thing in the
  UI when the UI shows it. End with Clean up, Presenter notes, Troubleshooting and Using other ports.
- **Ports are overridable** through environment variables (`REGISTRY_PORT`, `UI_PORT`, ...), and the
  scripts read `API` and the other URLs from the environment.
- **Compose is commented**: every non-default setting says why it is there. Use health checks and
  `depends_on: condition: service_healthy` instead of sleeps. Reuse shared files (for example
  `distro/docker-compose/config/realm.json`) rather than copying them.
- **Select the Registry images through `REGISTRY_IMAGE`, `REGISTRY_UI_IMAGE` and
  `MCP_SERVER_IMAGE`**, defaulting to `latest-snapshot`
  (`image: ${REGISTRY_IMAGE:-apicurio/apicurio-registry:latest-snapshot}`). CI sets them to the images
  built for the pull request, and fails an example that would run any other Apicurio Registry image;
  locally they also run a local build.
- **Say what is not production-ready** (dev-mode Keycloak, relaxed issuer checks, in-memory storage).
- **Link both ways:** the README links the user documentation and the ADR; the ADR links the example.
- **Replaces older examples?** Delete them in the same PR, and update [`README.md`](README.md).

## In CI

Every directory under `examples/` with an executable `demo.sh` and a Compose file runs in CI
([`verify-examples.yaml`](../.github/workflows/verify-examples.yaml)), packed into balanced shards
by `.github/scripts/shard-examples.sh`, on every pull request that changes an example, the server
or the UI, and on every push (to `main` or a release branch):

1. `docker compose up -d`, with `REGISTRY_IMAGE`, `REGISTRY_UI_IMAGE` and `MCP_SERVER_IMAGE` set to
   the images built for the pull request. The example fails first if the stack would run any other
   Apicurio Registry image. Other images (Keycloak, Kafka, ...) are pulled, with retries.
2. `./demo.sh`, then `./demo.sh` again. Both must exit 0. On a suite job each run is bounded by
   the example's `CI_COMMAND_TIMEOUT_MINUTES` (default 10), not by the suite job's `CI_TIMEOUT_MINUTES` budget, which covers the suite step only
   budget; a shard bounds each command at its own `CI_TIMEOUT_MINUTES`.
3. Optional, with `CI_SUITE`: the example's own suite, once, after both runs and with the stack still up (see below).
   An example with `CI_SUITE` runs in its own job rather than in a shard. On a pull request that
   job runs only when the change touches the paths the `example-suites` filter in
   `.github/workflows/verify-decide.yaml` selects, which must include `examples/<name>/**`; a
   push to `main` or a release branch always runs it. A skipped suite job does not block the
   merge; a failed one does.
4. `docker compose down -v --remove-orphans`. When a sharded example fails, the Compose logs are
   uploaded as an artifact and each example's status is listed in the shard's job summary. An
   example with `CI_SUITE` publishes only its suite's artifacts, never the raw Compose logs.

For a sharded example there is nothing to register: adding the example is enough. An example with `CI_SUITE` also needs its `examples/<name>/**` entry in the `example-suites` filter of `.github/workflows/verify-decide.yaml`, or its suite job never runs on a pull request (the wiring test fails while it is missing). A failure blocks the merge.

Optional settings go in `ci.env` next to `demo.sh`, one `KEY=value` per line, each with a comment
saying why:

| Key | Default | Meaning |
|---|---|---|
| `CI_TIMEOUT_MINUTES` | `20` | For a sharded example: the shard job's budget and the bound of each of its commands (`build.sh`, each `demo.sh` pass). For a `CI_SUITE` example: the suite step's own budget, which covers the suite only; the suite job's budget adds a fixed overhead for everything around it (image loads, browser system packages, stack start, the two command-bounded demo runs, a collect-only run and the upload), and its commands are bounded separately by `CI_COMMAND_TIMEOUT_MINUTES` |
| `CI_COMMAND_TIMEOUT_MINUTES` | `10` | `CI_SUITE` examples: the bound of one command in the suite job (`build.sh`, each `demo.sh` pass); must stay below `CI_TIMEOUT_MINUTES`, the suite step's own budget (the job budget adds a fixed overhead around it) job |
| `CI_ENABLED` | `true` | `false` skips the example in CI; say why, and prefer fixing it |
| `CI_NEEDS_BUILD` | `false` | `true` sets up a JDK and the Maven cache, then runs the example's `build.sh` before `demo.sh` |
| `CI_MATRIX` | none | Space-separated values: one job per value, for an example too long for one job. Each job sets `CI_VARIANT` and `COMPOSE_PROFILES` to its value, so put each variant's services in a Compose profile of that name |
| `CI_NEEDS_MUTABLE_IMAGE` | `false` | `true` loads this commit's re-augmentable registry image as `REGISTRY_MUTABLE_IMAGE`, for an example that builds an image with its own Java providers from it |
| `CI_RELEASED_IMAGES` | none | Space-separated `image:tag` values: released Apicurio Registry images the example runs on purpose besides this commit's (for example, the source of a migration). They are exempt from the check that every Apicurio Registry image is this commit's |
| `CI_SELF_MANAGED` | `false` | `true`: `demo.sh` starts and stops its own containers, for an example that must prepare something first; the runner skips its start step. A self-managed example may have no Compose file at all (for example one that creates a kind cluster): the runner then skips every Compose step, and `demo.sh` must deploy `REGISTRY_IMAGE` and `REGISTRY_UI_IMAGE` |
| `CI_TOOLCHAINS` | none | Space-separated values of `go`, `node` and `python`: sets up those toolchains before `build.sh`, for an example with clients in other languages. See [`registry-clients`](registry-clients/) |
| `CI_SUITE` | none | A relative path to an executable regular file of the example (no `..`, no link): its own checks beyond the demo (unit, lifecycle, browser suites). The workflow runs the example in its own job instead of a shard, and runs the script there once as its own step after both `demo.sh` runs, with the stack still up, `REGISTRY_IMAGE` and the other image variables set to this commit's images and `CI_ARTIFACT_DIR` set to a new directory; the script's exit status is the step's, and nothing it writes can make a later run skip anything. Everything below `$CI_ARTIFACT_DIR/publish` is uploaded as `example-ci-<name>` (also on failure), so the script must put there only what is safe to publish. When a step before the suite fails, or the job is cancelled before the suite runs, the workflow calls the same script again with `--collect-only`: it must then only collect what is safe to publish (container log tails, a summary) and exit 0, never run phases or change the job's verdict. Not combinable with `CI_MATRIX`. On a pull request the job runs only when the change touches the paths the `example-suites` filter in `.github/workflows/verify-decide.yaml` selects; registering the example as a suite example therefore means adding `examples/<name>/**` to that filter (the wiring test fails while it is missing). A push to `main` or a release branch always runs it. See [`usage-telemetry-otel`](usage-telemetry-otel/) |
| `CI_PLAYWRIGHT_DIR` | none | A relative directory of the example with a locked Playwright package (`package.json` and `package-lock.json`); needs `CI_TOOLCHAINS` to include `node`. The workflow runs `npm ci` there and installs the operating system packages Chromium needs (`playwright install-deps chromium`, with the runner's `sudo`). The convention is that privileged installation lives in the workflow only: a test (`.github/scripts/test_example_suite_wiring.py`) fails when any file of the example runs `sudo` or `install-deps` (it scans every text file, docs included, with an allowlist for prose that only describes the rule), which keeps the browser download unprivileged; it is a convention, not an isolation boundary |
| any other key | | Exported to `docker compose` and `demo.sh`, for example `SKIP_LLM=1`. Names the CI environment sets itself are refused: see `.github/scripts/ci-env-reserved.txt` (the one list discovery and the workflow's Apply ci.env step both read); names the suite job's own steps set, such as `TAG`, are refused for `CI_SUITE` examples only |

**Java clients.** Snapshots of the client libraries (SDK, serdes, validation library) are not
published, so an example with Java code builds it from the checkout. Give it a `build.sh` that runs
`./mvnw install -Pexamples -pl examples/<name>/<module> -am -DskipTests` from the repository root,
call it from `demo.sh` when the classes are missing, and set `CI_NEEDS_BUILD=true`. See
[`rules-and-compatibility`](rules-and-compatibility/) and [`kafka-serdes`](kafka-serdes/). The Go,
Python and TypeScript SDKs are built from the checkout the same way; set `CI_TOOLCHAINS` too, as
[`registry-clients`](registry-clients/) does.

To run the same check locally against a local build:

```bash
REGISTRY_IMAGE=apicurio/apicurio-registry:latest-snapshot docker compose up -d && ./demo.sh && ./demo.sh
```
