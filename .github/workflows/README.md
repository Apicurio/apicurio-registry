# CI Workflows

## PR Verification Pipeline

Two top-level workflows make up the whole pipeline:

| Workflow | Contents |
|----------|----------|
| `quick-check.yaml` (**Quick Check**) | The fast PR gate: **Quick Verify** (~5 min, every PR push) and a fast UI build. No lifecycle awareness, no Decide job — it always runs the same way. Drives `lifecycle/tested` while a PR is in `lifecycle/ready-for-review`. |
| `verify.yaml` (**Verify**) | Everything else: Build (Java app + Docker images), unit tests, CLI, SDKs, console plugin, integration tests, extra tests, operator tests, and (on push to `main`) image publishing. One `decide` job, shared by every job in this workflow via `needs:`. Drives `lifecycle/full-verified`. |

Performance workflows are intentionally not PR gates:

- `perf-main.yaml` tracks Apicurio-specific capacity/regressions on `main`, nightly and on demand.
- `perf-comparison.yaml` is a manually dispatched, product-neutral Confluent-compatible API
  comparison across Apicurio, Confluent, Karapace, and Redpanda. It runs sequential randomized
  repetitions and publishes raw evidence; it is not part of Verify/Decide/Verification Gate.
`verify.yaml` intentionally has a single Decide job that every other job in it
depends on, rather than being split across several independently-triggered
workflow files each with their own Decide. That used to be the design (four
separate workflow files, each recomputing "is the full suite required"
independently) so that Integration Tests and Extra Tests would show up as
their own grouped sections in the PR Checks tab — but four independent Decide
evaluations for the same commit can each see different PR label state if
anything changes between when they happen to run, which repeatedly produced
real bugs (a sibling workflow's Build silently skipped while another sibling
expected to consume it; the Verification Gate reporting success while a
sibling had not actually run). Consolidating back into one workflow with one
Decide removes that entire class of problem structurally: there is exactly
one answer to "is the full suite required for this commit" per run, so
nothing in it can disagree with anything else about it. The cost is cosmetic
— Integration Tests and Extra Tests show up as `Verify / Integration Tests
(h2-default)` etc. instead of their own workflow header — which is a better
trade than the alternative.

### Centralized Decision (`decide` job)

`verify.yaml`'s `decide` job (`verify-decide.yaml`) combines **lifecycle
scope** (PR labels) and **change detection** (path-based filtering) into one
boolean output per phase, computed once and shared by every other job in the
workflow via `needs:` and a single `if:` condition each.

**Lifecycle scope** is a live, native-fact decision — not a PR label:
- author is a maintainer or in `auto_accept` (e.g. Renovate) → full suite runs
  immediately, on every push
- otherwise → full suite runs once the PR has a current approving review
  (`gh pr view --json reviewDecision` == `APPROVED`). The push's run skips it
  before then. Verify does not trigger on reviews: a review fires
  `review-relay.yaml`, and the orchestrator re-runs the push's run once the
  suite is required and that run skipped it (`maybeRunFullSuite`), so each
  commit has one Verify run and one set of checks. The same check runs when a
  skipping run completes (an approval that landed mid-run), on `/retry` and in
  the 6-hourly sweep
- `orchestrator/disabled` label → full suite runs regardless (unless
  `DO NOT MERGE` is also present). Verify does not trigger on label events,
  so when a maintainer changes this label the orchestrator re-runs the latest
  Verify run for the head SHA (unless it is green or still running)
- Push to main → always full suite

Deciding this from author identity and review state instead of a bot-applied
label (the previous `lifecycle/ready-to-merge` design) removes an entire class
of races: there is no window where a run that started before a promotion could
disagree with one that started after — Decide re-evaluates live, every time.

**Change detection** uses `dorny/paths-filter` to determine which areas changed:

| Flag | Paths | Phases |
|------|-------|--------|
| `java` | `app/`, `agents/`, `quarkus-app/`, `common/`, `schema-*/`, `serdes/`, `config-index/`, `java-sdk/`, `mcp/`, `distro/`, `pom.xml`, and the code or generated parts of `docs/` (`docs/pom.xml`, `docs/config-generator/`, `docs/rest-api/`, `ref-registry-all-configs.*`) | build, unit-tests, extras, examples, sdk |
| `ui` | `ui/` | build, extras, examples |
| `integration` | `app/`, `agents/`, `quarkus-app/`, `common/`, `integration-tests/`, `schema-*/`, `serdes/`, `distro/`, `pom.xml` | integration-tests |
| `sdk` | `java-sdk/`, `go-sdk/`, `python-sdk/`, `typescript-sdk/` | build, sdk |
| `cli` | `cli/`, `java-sdk/`, `verify-cli.yaml` | build, cli-verify |
| `examples` | `examples/`, `.github/scripts/discover-examples.sh` | build, examples |
| `ci` | `.github/workflows/**` | all test phases except cli-verify |
| `docs` | `docs/`, `docs-playbook/` | docs (Docs Check) |

Docs-only or UI-only PRs skip Java unit tests and integration tests entirely.

### Docs-only PRs

A PR is **docs-only** when every file it changes matches the `docs_only.paths`
in `.github/pr-lifecycle.yml` (`docs/**`, `docs-playbook/*.yml`,
`docs-playbook/supplemental_ui/**`) and none matches `docs_only.exclude` (the
code, scripts and generated output under `docs/`). The playbook's build
scripts, `Dockerfile` and npm manifests are not docs: `publish-docs.yaml` runs
them next to the website push token. The one implementation is
`.github/scripts/docs-only.js`. For such a PR:

- **Quick Check** skips Quick Verify and the fast UI build (its `Detect
  Docs-Only` job decides). The gate still passes, so `lifecycle/tested` is set.
- **Verify** runs only Lint and Validate and the **Docs Check**
  (`verify-docs.yaml`), part of `Verify Result` and so of the `Verification
  Gate`. It builds the docs of the commit and of its base with Antora 3, each
  with its own copy of the published playbook's attributes and UI bundle and
  its checkout as the content source (`docs-build.sh`), and fails on any error or warning the base
  does not have (`docs-check.js`): broken xrefs and includes are errors,
  unknown attribute references are warnings. Problems already on the base are
  reported but do not fail it, except a fatal one: if Antora could not build
  the head, the check fails even when the base failed the same way, since
  nothing was checked. Docs Check runs for every PR that touches `docs/`,
  docs-only or not.
- **PR validation** does not check the milestone, and a missing issue link is
  advisory. DCO sign-off is still required.
- **Auto-approval** (`docs-auto-approve.yml`): when the author is a maintainer,
  every commit was authored and committed by a maintainer (`web-flow` counts
  as a committer, for edits made in the web UI), and the Verify run passed
  including Docs Check, `github-actions[bot]` approves the PR for that commit,
  so the author can merge with `/merge`. Files matching
  `docs_only.review_required_paths` (matched case-insensitively against file
  names: security, auth, TLS and similar guides, YAML examples, and all of
  `docs-playbook/`, whose playbook and UI supplements run as code in the
  publish job and on the site) still need a human review; the bot says so in a
  comment, and marks that comment resolved once such files are gone from the
  PR. The list is a filename
  heuristic, not a guarantee. A push dismisses the approval and the next Verify
  run decides again. Requires two repository settings: "Allow GitHub Actions
  to create and approve pull requests", and "Dismiss stale pull request
  approvals when new commits are pushed" on the branch protection of `main`,
  `3.4.x` and `3.3.x` (without it, a bot approval survives a push that adds non-docs
  changes).

Push to main always runs everything regardless of change detection.

### Verification Gate

The **single required check** for branch protection is the `Verification Gate`
**commit status** on the PR head commit. No job in `verify.yaml` is required.

The `gate` job in `verify.yaml` is named `Verify Result`. It runs with
`if: always()` and aggregates every job in the same run via
`needs.*.result`. It is **skipped** when Decide did not require the full suite
for the run (author not yet trusted/reviewed, or a draft). It still runs, and
fails, if Decide itself did not succeed.

The orchestrator's `gate-status` job (`pr-lifecycle.yml`, triggered by
`workflow_run` `requested`, `in_progress` and `completed` for Verify, so a
re-run attempt is picked up when it starts) posts the status from
the **newest** Verify run for the commit. "Newest" means the most recently
*started* attempt (`run_started_at`), so a re-run counts, and an older run
finishing after a newer one does not:

| Newest Verify run | `Verification Gate` status |
|---|---|
| queued / in progress | pending: full suite is running |
| awaiting fork workflow approval | pending |
| `Verify Result` skipped | pending: full suite not run yet |
| `Verify Result` success | success |
| `Verify Result` failed / cancelled, or run ended before it reported | failure |
| has a legacy `Verification Gate` job (3.3.x, pre-switch runs) | left alone; that check-run is the result |

Why a status and not the job's check-run: every workflow run is its own check
suite, and the PR page keeps the latest Gate from each run (grouped by event),
so a PR could show a red Gate from an old run next to the green one that
counted. A commit status is replaced in place per context, so a PR shows
exactly one, current `Verification Gate`. A skipped required check-run would
also count as passing, which is why the old Gate job had to fail on purpose
during review. The status can say "pending" instead.

Runs are looked up through the API by workflow **file** (`verify.yaml`), never
from the triggering event, because a PR can add a workflow of its own named
"Verify". The Stale Detection sweep (every 6 hours) and manual Reconcile
re-sync the status in case a `workflow_run` event was missed, including on
`orchestrator/disabled` PRs.

The PR lifecycle orchestrator (`pr-lifecycle.js`) independently tracks
`verify.yaml`'s latest run by head SHA before applying `lifecycle/full-verified`.

This (and the single-Decide-job design above) replaces two earlier approaches:
first, configuring 24 individual jobs as required checks, which caused skipped
jobs to show as permanently pending; then, splitting the suite across four
independently-triggered workflow files, which introduced cross-workflow
Decide-disagreement races (see above); then, gating Decide on a bot-applied
`lifecycle/ready-to-merge` label with a live re-fetch in Gate to cross-check
it, which added its own race between the live re-fetch (evaluated late, after
every other job) and Decide (evaluated once, early) — a run could look "ready"
by the time Gate's live check ran even though Decide itself had skipped
everything at the start of that same run. Deciding from live author/review
facts directly (this design) needs no live re-fetch and no bot-applied label
at all, so there is nothing left to race.

### Post-merge verification

`post-merge.yml` (`.github/scripts/post-merge.js`) handles every completed
Verify push run on `main`, `3.4.x` and `3.3.x` (#10380), each branch with a tracking
issue of its own:

| Run | Action | Slack |
|---|---|---|
| failed, first attempt (or after an attempt that passed or was cancelled, re-run by hand) | re-runs the failed jobs | none |
| failed again (or `startup_failure`, which can't be re-run) | opens the tracking issue, labelled `ci/broken`, pinging `@Apicurio/maintainers`; when one is already open, notes the newer failure on it | important, when it opens the issue |
| passed, while an issue is open | closes the issue | general: green again, and for how long it was broken |
| passed on a re-run, no issue open | none | general: flaky, naming the jobs that failed first |
| cancelled or skipped | none | none |

**Suspects.** The commits since the last green push run (or only the failing
commit, when there is none) are the suspects. The issue lists the PR each came
from and who merged it, or that it was pushed directly; the Slack message links
the same PRs. Slack has one mention slot, so it mentions one merger: whoever
merged the most suspects, a tie going to the newest merge, skipping anyone
without a `SLACK_USER_MAP` entry. The other mergers are named in the text.
Authors are not mentioned; the merger brings them in when needed. Over 100
commits since the last green one, nobody is named. Nor when the lookup fails:
the break is then reported without suspects.

There is no reminder: the important message stays in the channel, and the
issue stays open until `main` is green.

A retry can finish after the run of a newer commit, so the handler compares
commits: a failure older than the newest green commit, or than the failure the
issue already tracks, is ignored, and so is a pass older than the tracked
failure. A result that can't be ordered against the tracked failure (after a
force push) leaves the issue as it is, with a warning. Events are handled one
at a time (`queue: max`). The tracking state lives in a hidden comment in the
issue body. A run that keeps failing is re-run only once by the handler;
re-running it again by hand still counts.

### Re-runs and snapshot publishing on main

A push run on `main` that fails is retried, to tell a flake from a break (see
above). Two things keep a retry from interfering with newer commits:

- **Its own concurrency group.** A push run's attempt 2 or later runs in
  `Verify-<ref>-retry-<sha>` instead of the branch group, so it neither cancels
  the run of a newer push nor is cancelled by one. PR re-runs stay in the
  branch group.
- **Publishing only forward.** Images record the commit they were built from in
  the `org.opencontainers.image.revision` label. Before publishing,
  `verify-publish.yaml` and the operator's `operator-publish` compare that
  commit on `latest-snapshot` with their own (`.github/actions/newer-than-published`)
  and skip when theirs is older, so a retry that passes late never moves
  `latest-snapshot` back. `verify-publish.yaml` checks all six images it
  publishes, and skips them all if any one holds a newer commit: its jobs run in parallel,
  so a newer run can have published some and failed on the rest. When an image
  or the compare API can't be read, the check fails rather than publish. Each
  publish runs one at a time per branch
  (job-level `concurrency` with `queue: max`), so two runs can't both pass the
  check and then overwrite each other. `queue: max` matters: with the default,
  a second waiting run cancels the first. actionlint (v1.7.12) doesn't know
  `queue` yet and reports it as an error.

## Unit Test Sharding

The unit tests are split into 10 parallel shards to keep the critical path around
~14 min without excessive runner fan-out (see `verify-unit-tests.yaml`, the
source of truth for the exact package and module patterns; the table below
summarizes intent only). Typical durations are illustrative, not guaranteed:
actual times vary with runner load and cache state. The only CI-enforced budget
is the 600 s per-shard warning threshold in `verify-unit-tests.yaml`.

| Shard | Intent | Typical duration |
|-------|--------|-----------------|
| `app-rest-v3` | REST API v3 and Confluent-compatibility (`ccompat`) noprofile endpoint tests | ~7–8 min |
| `app-rest-misc` | Remaining noprofile REST tests (v2, root-level) | ~13 min |
| `app-sql` | SQL storage variant tests, plus shared storage tests that aren't variant-specific (search backend, polling/blue-green, read-only decorator, DTOs) and SQL eventing | ~7 min |
| `app-kafkasql` | KafkaSQL storage variant | ~7.5 min |
| `app-gitops-k8sops` | GitOps and Kubernetes ConfigMaps storage variants | ~9 min |
| `app-auth` | Authentication, authorization and rate-limit tests (`auth`, `rbac`, `limits`) | ~14 min |
| `app-transport-metrics` | TLS/mTLS, HTTP security headers, CORS, metrics, tracing and search-index tests (`tls`, `headers`, `cors`, `metrics`, `search`) | ~9 min |
| `app-other` | Catch-all for everything else in `app/`: rules, ui, services, contracts, customTypes and most of `noprofile/*` (compatibility, resolver, serde, proxy, etc.), excluding the packages claimed by every other `app-*` shard | ~11 min |
| `agents` / `agents-other` | The `agents` module (A2A, MCP tools and Registry, AI Catalog, ARD): `io.apicurio.registry.agents.**` and everything else. Built with `-pl agents -am -DskipAppTests=true` so app's own tests are left to the `app-*` shards | not yet measured |
| `non-app` | All modules except `app/`, `agents/`, `quarkus-app/`, `distro/docker`, `docs`, `docs/config-generator`, `docs/rest-api` (schema-util, serdes, java-sdk, cli, mcp, etc.) | ~5 min |

### How sharding works

- **app-rest-v3**, **app-rest-misc**, **app-sql**,
  **app-kafkasql**, **app-gitops-k8sops**, **app-auth**, and
  **app-transport-metrics** each use surefire's `-Dtest=` to *include* a
  specific set of packages.
- **app-other** uses `-Dtest=!...` to *exclude* every package claimed by those
  include shards, catching everything else in `app/`. Each exclusion in its
  filter must pair with an inclusion in another shard, or tests go missing.
- Shard boundaries are chosen by `@TestProfile` density, not just class count.
  Surefire runs a shard in one forked JVM (`forkCount=1`, `reuseForks=true`
  by default), and each distinct profile makes Quarkus tear down and rebuild
  the application in that JVM. Concentrating many profiles in one shard is what
  exhausted its heap in issue #9265.
- **agents** and **agents-other** use Maven's `-pl agents -am` with
  `-DskipAppTests=true`, so they run only the `agents` module's tests: `agents`
  includes `io.apicurio.registry.agents.**` and `agents-other` excludes it.
- **non-app** uses Maven's `-pl` to run all modules except `app`, `agents`,
  `quarkus-app` and modules that depend on the `app` JAR (`distro/docker`, `docs`,
  `docs/config-generator`, `docs/rest-api`).

### Adding new tests

Most new test classes are automatically picked up, but storage/event
subpackages are an exception. Read this before adding one:

- **In `app/`**: `noprofile.rest.v3` and `noprofile.ccompat` run in
  `app-rest-v3`; remaining `noprofile.rest` run in `app-rest-misc`. A `storage.impl.*` /
  `event.*` subpackage that is already covered by one of the storage-variant
  include filters (`app-sql`, `app-kafkasql`, `app-gitops-k8sops`) runs there.
  `auth`/`rbac`/`limits` run in `app-auth`, and
  `tls`/`headers`/`cors`/`metrics`/`search` run in `app-transport-metrics`.
  Everything else lands in `app-other` (the exclusion-based shard).
- **In `agents/`**: `io.apicurio.registry.agents.**` runs in `agents`, everything
  else in `agents-other`.
- **In any other module**: runs in `non-app`.

**Warning:** `app-other`'s filter excludes *all* of `storage.**` and
`event.**`, not just the subpackages claimed by the other shards. A new
subpackage under `io.apicurio.registry.storage` or `io.apicurio.registry.event`
that isn't added to one of the include filters runs in **zero** shards, and
does so silently: `verify-unit-tests.yaml` sets
`-Dsurefire.failIfNoSpecifiedTests=false`, so no shard fails when this
happens. Any new storage or event subpackage **must** be added to an include
shard in `verify-unit-tests.yaml`, or its tests will never run in CI.

This is enforced, not left to reviewers. The **Lint and Validate** job runs:

```bash
python3 .github/scripts/verify-test-shards.py
```

which reads the shard matrix out of `verify-unit-tests.yaml`, applies
surefire's `-Dtest=` matching rules, and fails the build if any `app/` test
class is claimed by zero shards or by more than one. Run it locally before
changing any shard boundary — it is much faster than waiting for CI.

### Rebalancing shards

If one shard grows significantly slower than the others, rebalance by moving
package patterns between the `app-*` shards in `verify-unit-tests.yaml`.
Check actual CI timings with:

```bash
gh run view <run-id> --repo Apicurio/apicurio-registry --json jobs \
  --jq '.jobs[] | select(.conclusion != "skipped") |
        select(.startedAt != "0001-01-01T00:00:00Z" and .completedAt != "0001-01-01T00:00:00Z") |
        "\(.name): \((.completedAt | fromdateiso8601) - (.startedAt | fromdateiso8601))s (\(.conclusion))"'
```

### Why not use forkCount > 1?

Quarkus's `QuarkusTestExtension` shares application instances across test classes
with the same `@TestProfile`. With `forkCount > 1`, surefire distributes classes
across JVM forks, breaking the shared lifecycle and causing
"application already been closed" errors. CI-level sharding (separate jobs) is
the only safe way to parallelize `@QuarkusTest` classes.

## Integration Tests

`verify-integration-tests.yaml` runs an 11-job matrix across storage backends:

| Storage | Jobs / test groups |
|---------|--------------------|
| h2 (in-memory) | `default`, `auth-migration-iceberg` (sequential on one Minikube), `debezium` |
| postgresql | `default`, `auth-migration` (sequential on one Minikube) |
| kafkasql | `default`, `auth-migration` (sequential on one Minikube), `kafkasql-snapshotting` |
| docker (standalone) | `federation,kafkasql-startup` (pure Testcontainers on Docker, no Minikube) |
| kubernetesops | `kubernetesops` |
| gitops | `gitops` |

Each Minikube job sets up Minikube, loads the registry Docker image, and runs
the failsafe integration tests with the appropriate storage profile
(`remote-mem`, `remote-sql`, `remote-kafka`, `remote-kubernetesops`,
`remote-gitops`). Sequential multi-group jobs compile upstream modules once and
wait for `apicurio-registry-e2e` namespace deletion between groups.

The full matrix always runs when Java code changes. It is only skipped for
non-Java changes (docs, UI).

## Verification Workflows

| Workflow | Trigger | Purpose | Duration |
|----------|---------|---------|----------|
| `verify.yaml` | PR, push to main | Main orchestrator: `decide` job determines what to run, `gate` (Verify Result) aggregates the run; the orchestrator turns it into the `Verification Gate` status, the single required check | N/A |
| `review-relay.yaml` | PR review submitted/dismissed | No-op with no permissions; exists so the review reaches `pr-lifecycle.yml` via `workflow_run`, which can re-run Verify for fork PRs too | seconds |
| `build-java`/`build-ui` (jobs in `verify.yaml`) | Called by verify | Parallel Java (`mvnw install -T 0.5C`) + UI (`npm build`) builds. Produces Docker images and build artifacts uploaded with 1-day retention. The sole build for a commit, shared by every other job in the same run via `needs:` | ~6 min |
| `verify-unit-tests.yaml` | Called by verify | Unit tests in 10 parallel shards (see above) | ~14 min (critical path) |
| `scalpel-report` (job in `verify.yaml`) | PR with java changes | Scalpel affected-module analysis in report mode; uploads a JSON artifact plus a summary for offline analysis (see [Reading the Scalpel report](#reading-the-scalpel-report)). Not in the Verification Gate. Opt out per PR with the `ci/disable-scalpel` label, which also turns off Scalpel in the `non-app` unit-test shard | ~2 min |
| `verify-integration-tests.yaml` | Called by verify | 11-job matrix across storage backends (10 Minikube + 1 pure-Docker standalone job) | ~14 min (critical path) |
| `verify-extras.yaml` | Called by verify | 2 parallel jobs: UI Playwright tests, legacy V2 compatibility tests | ~5 min |
| `verify-examples.yaml` | Called by verify | Balanced shards of runnable examples (`discover-examples.sh` + `shard-examples.sh`, each example run twice against this commit's images; see `examples/TEMPLATE.md`), plus compilation of the Java examples | ~13 min |
| `verify-sdk.yaml` | Called by verify | Combined Python, Go, and TypeScript SDK verification in a single job | ~3 min |
| `verify-cli.yaml` | Called by verify | CLI native build (GraalVM) + tests on Linux and macOS. Conditional on `cli/` or `java-sdk/` changes | ~15-25 min |
| `verify-publish.yaml` | Called by verify | Push Docker images (app, UI, MCP, GitOps) to DockerHub and Quay.io. Main branch only, one run at a time, and only a commit newer than the one `latest-snapshot` holds (see [Re-runs and snapshot publishing on main](#re-runs-and-snapshot-publishing-on-main)). Uses `reusable-docker-build.yaml` for multi-arch builds | ~30-40 min |

### Reading the Scalpel report

The `scalpel-report` job runs `mode=report`. It works out which modules a PR
affects and writes `scalpel-report.json`. It does not trim anything. That job
builds the whole reactor, and so does every other job in the run. The report
describes what a trimming build would do, so nothing in it is a saving that
already happened.

The reactor splits three ways, and only the last part is a saving:

```
reactor   = buildSetSize + skippedModules
build set = affectedModules + excludedUpstreamCount
```

Since Scalpel 0.4.1 every part of that split is a native report field:
`buildSetSize`, `reactorModuleCount`, `testedModulesCount` and the
`skippedModules` list. `excludedUpstreamCount` counts upstream build
prerequisites of the affected modules: Scalpel drops them from the report and
not from the build, so they still compile. Taking `affectedModules` as the
build set therefore understates it by exactly that count.

A worked example, from a real run on this repository with the pinned version
(one Java file changed in `app`):

| field | value |
| --- | ---: |
| `affectedModules` | 5 |
| `excludedUpstreamCount` | 42 |
| `buildSetSize` | 47 |
| `testedModulesCount` | 5 |
| `skippedModules` | 10 |
| `reactorModuleCount` | 57 |

Read naively, "5 affected out of 57" looks like a 91% saving. The projection is
10 modules out of 57, which is 17.5%.

Every decision is anchored by `decisionId`, `mergeBaseId`, `headId` and
`configFingerprint`, all carried in the report, so two artifacts can be compared
without consulting git history.

The job writes `scalpel-report-summary.md` next to the JSON and into the run
summary, so the table above is already built for the run you are looking at.
The summary reads the native fields only. The summary lives in
[`scalpel-summary.sh`](../scripts/scalpel-summary.sh) and is unit tested by
[`scalpel-summary.test.sh`](../scripts/scalpel-summary.test.sh). When the native
counts are missing, malformed, negative or mutually inconsistent, the summary
says so instead of reading anything as zero.

Not every run produces a decision table. When a changed file matches
`scalpel.disableTriggers`, or when `scalpel.excludePaths` removes every changed
file, Scalpel writes a status report instead: `status`, `reason`, and, since
0.4.1, the `triggerFile` responsible plus `changedFiles`, `decisionId` and
`timings`. The summary names the file and reads the reason, because the
reason decides which explanation the run gets. A full-build report with no
`status` and no `reason` is the third table-less shape, described with the
root-level files below.

Two reasons would empty the reactor. They are the only two that reach Scalpel's
`trimReactorToEmpty`: `all changed files excluded by path filters` and `no
changes detected`. Only the first mentions path filters, so a summary that
keyed the empty case on that phrase alone would misreport the second. Neither
reason describes a working outcome in this repository: `.mvn/maven.config`
pins `scalpel.buildAllIfNoChanges=true`, so a trimming build runs every module
on both (the log line reads `building all modules (buildAllIfNoChanges=true)`),
and with the Scalpel default of false the zero-project reactor dies in Maven
proper with `NoGoalSpecifiedException`, because a session with no projects has
no goals. Scalpel 0.4.0 and earlier built every module here too, so the empty
build the reason's wording suggests has never been a reachable outcome on any
pin of this extension. Both facts were verified on 0.4.2 in `mode=trim` with
synthetic change sets (REG-304).

Five reasons project a full build, because Scalpel returns without touching the
reactor. Configuration stands it down in three of them, `disabled by
disableTriggers match`, `disabled by disableOnBranch` and `disabled by
disableOnBaseBranch`. In the other two it never gets far enough to compare
anything: `not a git repository` and `no base branch configured`. Those last
four come from a different jar than the rest. `extension3` writes most of what
lands in the report, but `ScalpelCore` abandons detection with a skip reason of
its own and the caller copies it in verbatim, so reading only `extension3`
yields an incomplete set. A `failed` status carrying `change detection did not
run (see build log)` leaves the reactor whole too, so it is a full build as
well, but the cause rather than the projection is the part worth chasing.

Three reasons never appear in this report as a status, because Scalpel routes
them to `target/scalpel-shadow.json`: `no modules affected by changes`, `no
modules match includePaths filters` and `disabled by -pl project selection`. A
run that hits one of those writes an ordinary report here, with no `status`
field, so it lands in the counts path rather than as a skip. The first of the
three is reachable in this repository: a change confined to a module outside
the default reactor, such as `operator/` or `mcp/`, affects no module this
job's reactor builds. Its report carries a
decision table with `buildSetSize` 0 and `skippedModules` naming all 57
modules, but a trimming build does not perform that projection on Scalpel
0.4.2, with `buildAllIfNoChanges` either way (verified with the operator-only
change set of commit `0b35b825b`): the reactor stays whole and every module
builds. The summary recognizes the zero build set and says so rather than
drawing that table.

`scalpel.excludePaths` carries no slash-free pattern, and 0.5.0 keeps the
reason: Scalpel rewrites a pattern without a slash to match at
every depth, and 0.3.10 matched the root only, so the 0.4.x bump silently
widened the old `*.md` and `LICENSE` entries from root files to the whole
tree. Verified by probing the same in-tree change,
`app/src/test/resources/git/invalid-content-ref/README.md`, against both pins:
0.3.10 attributes it to `app` (a test fixture `GitOpsStatusTest` loads), 0.4.2
with the widened pattern excluded it and every other in-tree markdown file,
111 tracked files in all. The list this branch ships drops the slash-free
entries, which restores attribution for all of them and leaves root markdown
and LICENSE unlisted.

Scalpel 0.5.0 moved root-level files out of that family
([maveniverse/scalpel#229](https://github.com/maveniverse/scalpel/issues/229)).
A changed file at the repository root that no module owns, such as `README.md`,
`LICENSE` or `.gitignore`, now ends detection with a full build, whether it is
the only change or sits next to module changes. In `mode=report`, `mode=shadow`
and any run with `verifyFullBuild=true` the outcome is a `writeFullBuildReport`
report: no `status`, `fullBuildTriggered` true, and `triggerFile` holding the
unowned root files joined with `, `. A `scalpel.fullBuildTriggers` match writes
the same shape with one path; none is configured here and the default `.mvn/**`
is covered by `disableTriggers`. The report names no cause, so the summary
reads it from `triggerFile`: a value with a slash, or `pom.xml`, which Scalpel
classifies before root files, is a trigger match, and any other value is the
root-file list. The shadow carrier gets a skip-status document for the same
change sets, `full build triggered by` followed by the files. Only paths
without a slash qualify (`ModuleMapper`, `changedFile.indexOf('/') < 0`), so
files in a module outside the reactor keep the zero-build-set path above.
Verified on 0.5.0 in `mode=report` against a base that pins 0.5.0: `README.md`
alone and `README.md` with an `app` source change both report
`fullBuildTriggered` true and `triggerFile` `README.md`, the `app` change alone
still reports `buildSetSize` 51, and a change confined to an
`operator/controller` source file still reports `buildSetSize` 0. The same
`README.md` change sets on 0.4.3 report `buildSetSize` 0 and 51. Over the last
300 first-parent commits on `main`, 12 touched a root file of this kind, but 7
of those also matched `disableTriggers`, which Scalpel checks first, leaving 5
whose report changes. 4 of those commits touched only root files, and 1 also
changed modules, including the root pom.

The report also sets `fullBuildTriggered` to true on the exhaustion outcome.
Under this repository's `buildAllIfNoChanges=true` pin that is now the truth:
the trimming build runs every module. Against the Scalpel default of false the
same field states the opposite of the behaviour, because the reactor empties
and the build fails rather than building everything, which is REG-307, so the
summary still branches on `status` and the reason before it reads that field.
The summary matches each reason in full rather than by substring and refuses
to name a projection for a reason it does not know, because the same `skipped`
status covers both an empty reactor and a full build and there is no safe
default. Of the two trigger patterns, only `scalpel.disableTriggers` is set in
`.mvn/maven.config`; `scalpel.fullBuildTriggers` is left at the Scalpel default.

The summary understands report schema version 2, which is what the version
pinned in `.mvn/extensions.xml` writes today. On any other schema the summary
refuses the decision table and prints the producer version it found, rather
than reading absent fields as zero and claiming the whole reactor as a saving.
That refusal is safe but quiet, so `scalpel-summary.test.sh` also asserts that
the pinned version is one that writes schema 2. A pull request moving the pin
fails that assertion until the script learns the newer schema. The
`lint-and-validate` job is in the Verification Gate, the single required check
for branch protection, so the failure blocks the merge. That job runs only once
Decide requires the full suite. For authors on neither the maintainer nor the
`auto_accept` list, that normally means after an approving review.
`scripts-tests.yaml` runs the same suite earlier, on pull requests to `main` or
`3.3.x` that touch the scripts or the `.mvn` pins, but it is not in the Gate.

Both places CI runs Scalpel, the `scalpel-report` job and the shadow carrier
described below, pass `scalpel.baseBranch=origin/<base branch>`. Decide builds
the value from `github.event.pull_request.base.ref` (`origin/main` for most PRs)
and hands it to both as its `scalpel-base-branch` output. They do not rely on
Scalpel's fallback, `GITHUB_BASE_REF`, because GitHub leaves it empty on
`pull_request_review`, one of the events the shadow carrier runs on. If the ref
is ever empty, the output is empty and both drop the flag instead of failing,
because both only collect data and the carrier shares a shard with real unit
tests. Scalpel then falls back to `GITHUB_BASE_REF`, and reports `no base branch
configured` where that is empty too. `scalpel-summary.test.sh` checks the
wiring from Decide to both consumers. `scripts-tests.yaml` does not watch the
other workflow and action files the suite reads, so a pull request that changes
them without touching the scripts or the `.mvn` pins runs those checks only in
`lint-and-validate`.

The shadow carrier is the `non-app` unit-test shard, which runs Scalpel in
`mode=shadow` and uploads `target/scalpel-shadow.json` and
`target/scalpel-shadow-history.jsonl` as `scalpel-shadow-<shard>-<sha>`. A
review run that runs the unit-test shards gets a carrier document reflecting
the change set. A change that touches only `app` gets a skip-status document
instead, because `app` is not in the carrier's session, and from Scalpel 0.5.0
so does any change set that includes a root-level file no module owns. A review
run superseded while still pending starts no jobs and adds nothing.

The `<sha>` in the artifact name is the merge commit, which does not reliably
pair runs. To pair documents, group runs by `head_sha` from the API and keep
the latest. Two documents for the same head can still differ if `main` moved
between the runs, because the merge base moves with it.

#### Measured baseline

Scalpel 0.4.1 replayed over the last 40 first-parent commits of `main`, on
2026-09-16:

| outcome | runs | share |
| --- | ---: | ---: |
| empty build, every changed file matched `excludePaths` | 16 | 40.0% |
| trimmed | 11 | 27.5% |
| full build, `disableTriggers` matched | 6 | 15.0% |
| empty build, analysis found no affected module | 4 | 10.0% |
| no saving, the build set is the whole reactor | 3 | 7.5% |

Mean modules not built over all 40 runs: 53.7%. Over the 11 partially trimmed
runs alone: 13.7%.

Both empty-build rows are projections under `buildAllIfNoChanges=false`, which
`.mvn/maven.config` no longer uses: with the pin at `true` the exhaustion runs
build every module, and the zero-build-set runs build every module too, because
a trimming build never applies that decision on Scalpel 0.4.2 with the flag
either way. The rows above were counted under the pre-narrowing excludePaths
list; under the list this branch ships the split moves to 12 exhausted and 8
zero-build-set, and the total projecting a zero-module build stays 20 of 40.
On the 0.5.0 pin, runs whose change set includes a root-level file that no
module owns project a full build instead; the replay was not repeated on 0.5.0.
The behavior statements are 0.4.2 facts; the replay rows themselves are 0.4.1
reports, whose schema is byte-identical to 0.4.2 by the hash check recorded in
REG-245. The mean under the shipped configuration is the trimmed row alone,
about 4% of module-builds, plus the test-time saving that
`scalpel.skipTestsForUpstream` would add on the trimmed runs, which this
replay did not measure and whose adoption is undecided (REG-303).

An earlier replay of the same 40 commits on 0.4.0 put the mean at 5.8%. Almost
all of that difference is one upstream fix,
[maveniverse/scalpel#184](https://github.com/maveniverse/scalpel/issues/184):
exhausting `excludePaths` used to build every module and now builds none, which
moves 16 of the 40 runs from the worst outcome to the best one. The two
remaining issues from that round are also closed.
[#185](https://github.com/maveniverse/scalpel/issues/185) was the root-aggregator
cascade, and a root-level file that no pom names then projected an empty build
rather than the whole reactor. [#187](https://github.com/maveniverse/scalpel/issues/187)
asked for the three-way split to be readable from the report, which is what the
native count fields above deliver.

Three caveats. The replay ran on 0.4.1 rather than the 0.4.2 now pinned in
`.mvn/extensions.xml`; the two ship a byte-identical report schema and differ
only in how an empty trim is applied to the session, which `mode=report` never
reaches. The replay also predates the current `scalpel.excludePaths` list, so
the 16 exhausted runs come from re-applying the current list to each commit's
changed files using Scalpel's own glob rules, and the 11 trimmed percentages are
as measured, which makes them a lower bound: excluding more files can only
shrink an affected set. And the replay harness is not in this repository, so the
table cannot be regenerated from a checkout. Treat it as a dated observation and
re-measure rather than trusting it indefinitely.

## Validation Workflows

| Workflow | Trigger | Purpose | Duration |
|----------|---------|---------|----------|
| `validate-docs.yaml` | PR (docs-playbook/**), workflow_call | Runs `docs-playbook/_build-all.sh`, the production site build. Its playbook takes content from the published branches, so it validates the playbook and build, not a PR's docs content (that is `verify-docs.yaml`) | ~10 min |
| `verify-docs.yaml` | Called by verify (`run-docs`) | Docs Check: Antora build of the commit and its base, failing on new errors or warnings. See [Docs-only PRs](#docs-only-prs) | ~2 min |
| `docs-auto-approve.yml` | `workflow_run` Verify completed | Approves docs-only PRs by maintainers whose Verify run passed. See [Docs-only PRs](#docs-only-prs) | seconds |
| `validate-openapi.yaml` | PR (openapi.json), workflow_call | Lints OpenAPI spec with `@rhoas/spectral-ruleset` | ~5 min |
| `pr-validation.yml` | `pull_request_target` opened/reopened/synchronize/edited/milestoned/demilestoned | Checks the PR body links an issue (closing keywords in code spans/blocks don't count), every commit is DCO signed, and the PR plus every *open* issue it closes carries an open milestone (a closed issue's milestone records when it shipped, so it isn't checked; docs-only PRs are exempt from the milestone check and their issue link is advisory, see [Docs-only PRs](#docs-only-prs)); that existing SQL upgrade scripts are never changed (on `main` they may only be added; on a maintenance branch nothing under `upgrades/`, nor `db-version`, may change; a maintainer can accept a change with the `db-upgrade/change-approved` label and `/retry`, see #10141); flags possible duplicate PRs by linked issue or overlapping files. The comment groups failures by who can fix them (author / maintainer). Independent of the lifecycle: a red check never blocks a merge, and PRs are not auto-closed. Uses `pull_request_target` (write token) instead of `pull_request` so it can comment/label on fork PRs; it never checks out the PR head, only the base branch and PR metadata via the API. The milestone activity types matter because setting a milestone is the only way to clear that check; when a linked issue's milestone or open/closed state changes, the `revalidate` job in `pr-lifecycle.yml` re-runs the validation of each open PR closing it (keeping that `issues`-only job off PR check lists). The `validate` job checks out the default branch's current head, so a re-run runs today's validator rather than the one from when the PR last changed. `/retry` also re-runs a failed validation run | <1 min |

## Release Workflows

All release workflows trigger on `release` (type: released) events and support
`workflow_dispatch` for manual re-runs. They gate on `github.repository_owner == 'Apicurio'`
and tags starting with `3.`.

| Workflow | Purpose | Duration | Key details |
|----------|---------|----------|-------------|
| `release.yaml` | Main release orchestrator. Phase 1: version bump + commit. Phase 2: parallel builds (Java app, UI, CLI native on Linux + macOS via GraalVM). Phase 3: create GitHub release with artifacts, bump to next SNAPSHOT. A minor release (`X.Y.0` from `main`) also creates the `X.Y.x` maintenance branch at `X.Y.1-SNAPSHOT` and moves `main` to `X.(Y+1).0-SNAPSHOT`; the new branch still needs adding to the CI branch lists, Renovate and the backport workflow (see #11677) | 60-120 min | CLI native compilation is the bottleneck (~20-40 min per platform) |
| `release-artifacts.yaml` | Publish to Maven Central (GPG-signed), generate SBOMs (`mvn dependency:tree` + `npm list`), build Maven plugin site, publish `artifact-type-builtins` npm package. Selectable via `artifacts` input (maven, sboms, site, builtins, all) | 30-90 min | 90-min timeout on Maven Central deploy. Uses GPG key for signing |
| `release-images.yaml` | Build and push multi-arch Docker images (linux/amd64, arm64, s390x, ppc64le) for app, UI, operator, GitOps sync, and MCP server to DockerHub + Quay.io. Frees disk space first (removes Android/Haskell/.NET SDKs). Determines `latest` tag via release pagination | 90-120 min | 120-min timeout. 5 separate multi-arch builds |
| `release-sdks.yaml` | Publish SDKs: Python (Poetry + PyPI), Go (git tag + proxy verification with retry), TypeScript (npm publish). Selectable via `sdks` input | 10-30 min | Go SDK uses retry loop (5 attempts) waiting for Go module proxy |
| `release-operator.yaml` | Build + push operator image, create OLM bundle + catalog, run Minikube tests (smoke, OLM v0, OLM v1), upload dist archive to GitHub release, create PRs to community-operators (k8s + OpenShift), sync post-release changes back to main | 120-180 min | 180-min timeout. Opens PRs to 2 external repos. Has tmate debug session on failure |
| `release-milestones.yaml` | Close the current milestone and create the next patch milestone | 2-5 min | Pure GitHub API operations |
| `release-release-notes.yaml` | Generate release notes from milestone issues. Categorizes as Bug Fixes, Enhancements, or Other based on labels. Updates the GitHub release body | 5-10 min | Fetches up to 1000 closed issues |

## Automation Workflows

| Workflow | Trigger | Purpose | Duration |
|----------|---------|---------|----------|
| `pr-lifecycle.yml` | `workflow_run`, `issue_comment`, `issues`, `workflow_dispatch`, every 6 hours | Background PR & issue automation (zero PR check-runs). Handles comment commands (`/reject`, `/merge`, `/unstale`, `/retry`), `Verify` / `Quick Check` result reconciliation, `Verification Gate` commit status sync, `Review Relay` (starts Verify and reconciles labels on approval for fork and same-repo PRs), issue classification (`classify-issue`), PR revalidation when a linked issue changes (`revalidate`), manual reconciliation, and 6-hour stale / review-overdue sweeps. | <1 min per event |
| `pr-lifecycle-events.yml` | `pull_request_target` opened/reopened/synchronize/ready_for_review/converted_to_draft/labeled/unlabeled | Single-job PR event dispatcher (`PR Lifecycle`) for the label state machine and human label-guard checks so PRs show 1 check instead of a dozen skipped orchestrator jobs. Never checks out or executes PR code. | <1 min per event |
| `post-merge.yml` | Verify completed (push to main, 3.4.x or 3.3.x) | Re-runs a failed Verify push run once to confirm it, keeps a `ci/broken` tracking issue open per branch while it is broken, posts the transitions to Slack. See [Post-merge verification](#post-merge-verification) | <1 min |
| `classify.yml` | `pull_request_target` opened/ready for review (non-draft), `workflow_dispatch` | Embedding classifier (`.github/scripts/label-classification`) assigns `area/*` labels to PRs, then picks a reviewer (`pr-reviewer-assignment.js`): assigns contributor PRs, posts a suggestion on maintainer PRs, rotates Renovate PRs. Configured by `reviewer_assignment` in `.github/pr-lifecycle.yml`; see [PR_LIFECYCLE.md](../PR_LIFECYCLE.md#reviewer-assignment). `pull_request_target`, never checks out or runs PR code. Issue classification lives in `pr-lifecycle.yml` (`classify-issue`). | 2-4 min |
| `update-openapi.yaml` | Push to main (openapi.json changes) | Auto-copies v3 OpenAPI spec to v2 path, commits if changed, then validates via `validate-openapi.yaml` | 10-15 min |
| `update-website.yaml` | Release event, workflow_dispatch | Updates `latestRelease.json` on apicurio.github.io with release metadata | 5-10 min |
| `publish-docs.yaml` | Push to main (docs/**), workflow_dispatch | Builds documentation via Antora playbook and publishes to apicurio.github.io | 15-30 min |
| `operator.yaml` | Push/PR to main (operator/**) | Operator CI: build + share images (operand, gitops-sync, operator, OLM bundle/catalog) between jobs via save/load-docker-image and a per-job local registry, 9-group test matrix on Minikube (smoke, kafka, auth, database, feature-a, feature-b, feature-setup, OLM v0, OLM v1) plus a single-JVM "Local Tests" run of the full IT suite against the same Minikube cluster, publish to Quay.io on push only, and only a commit newer than the one `latest-snapshot` holds. Cancels in-progress on new push | 45-90 min |
| `image-scan.yaml` | Daily at 06:00 UTC, workflow_dispatch | Trivy vulnerability scan on `latest-snapshot` image (CRITICAL + HIGH severity). Results uploaded to GitHub Security tab as SARIF | 5-10 min |

## Reusable Workflows

| Workflow | Used by | Purpose |
|----------|---------|---------|
| `reusable-docker-build.yaml` | verify-publish, release-images | Multi-arch Docker build with QEMU + Buildx. Supports optional Maven/npm pre-build steps. Pushes to DockerHub and/or Quay.io. Includes retry logic (3 attempts with 30s then 60s backoff, 45 min timeout per attempt). Configurable platforms, tags, registries | 30-60 min |
| `reusable-notify.yaml` | release-*, release, update-website, publish-docs | Final Slack notification of a run, from the results of all its jobs: failure to the important channel mentioning the owner; success to general only when the caller asks (`release.yaml`). See [Notifications](#notifications) |

## Notifications

Workflows post to Slack through the shared
[`notify-slack`](https://github.com/Apicurio/apicurio-github-actions/tree/v2.3.0/notify-slack)
action. A message goes to a channel by whether anyone has to act on it, not by its status
(#10380):

| Level | Channel | When |
|-------|---------|------|
| **important** | team channel | Someone must act. Names one owner with a Slack mention (see below). |
| **general** | notification channel | Worth knowing, nothing to do. No mention. |
| none | — | Routine success. It stays in the GitHub UI. |

| Workflow | Success | Failure |
|----------|---------|---------|
| `release.yaml` | general: the release was created, and the rest is being published | important |
| `release-artifacts.yaml`, `release-images.yaml`, `release-sdks.yaml`, `release-operator.yaml`, `release-release-notes.yaml`, `update-website.yaml`, `publish-docs.yaml` | none | important |
| `post-merge.yml` (Verify on `main`) | general when `main` is green again, or a re-run passed (a flake) | important when a re-run confirms `main` is broken |
| `perf-main.yaml` | none | general |

A release posts one success message, from `release.yaml`. The workflows the release sets off post
only failures, so after that message, silence means the rest was published. That relies on the
release being created with a PAT: a release created with `GITHUB_TOKEN` would start none of them,
and nothing would be reported.

The release, website and docs workflows end with a `notify` job that calls
`reusable-notify.yaml`. The owner it mentions is whoever started or re-ran the run. Most of these
runs are started by `apicurio-ci`: `release.yaml` creates the release with its token, so every
workflow the release triggers runs as `apicurio-ci`. So does `release-operator.yaml`, which
`release-images.yaml` dispatches, and `publish-docs.yaml` for the release's version bumps. In
those cases the owner is whoever ran `release.yaml`, found by its run name,
`Release <version>`.

For `post-merge.yml`, the owner is a merger of the PRs suspected of breaking
`main`; see [Post-merge verification](#post-merge-verification).

When `release-post` in `release-operator.yaml` fails in a run started by a person, the message
goes out before its tmate session starts, and says so: that person can SSH into the runner to
debug until the job times out. tmate admits only the SSH keys of the user who started the run, so
there is no session when `apicurio-ci` started it.

A run cancelled by hand, or by a newer push, says nothing. In the release workflows, a single job
cancelled while its run was not has timed out, and counts as a failure.

The action needs three organization secrets: `SLACK_IMPORTANT_NOTIFICATION_WEBHOOK`,
`SLACK_GENERAL_NOTIFICATION_WEBHOOK` and `SLACK_USER_MAP` (GitHub login to Slack member ID). To be
mentioned, ask an organization admin to add you to the map. Bots (`apicurio-ci`, `*[bot]`) are
never mentioned or named. When none of the candidates has a mapping, the message names them in the
text and goes out without a mention.

This applies to `main`. Workflows run from the branch or tag they were triggered on, so `3.3.x`
pushes and patch releases tagged from it still use that branch's copies.
