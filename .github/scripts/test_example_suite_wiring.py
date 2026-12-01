"""Wiring checks of the example CI suite in the required Verify pipeline; no network, container daemon or browser required.

They read the real workflow files and scripts and check what the acceptance of the pipeline stands on: that an example with a CI suite
runs in its own job and never in a shard, that the suite jobs run when Decide selects them (always on a push, on a pull request
only for changes a suite exercises), that the example's own suite is one explicit step after both bounded demo runs, that nothing in it can mask a failure, that a failure reaches the Verify gate, that a change
of what a suite exercises selects the suite jobs, that artifacts leave the runner only through
the suite's collector, and that privileged installation stays in the workflow, a convention this file's scan enforces, not an isolation boundary.
"""
import json
import os
import re
import subprocess
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
IS_PUSH_LINE = r"^ {10}IS_PUSH=.*$"
WORKFLOWS = ROOT / ".github" / "workflows"
EXAMPLE = ROOT / "examples" / "usage-telemetry-otel"
DASHBOARD = "distro/metrics/usage/grafana/schema-usage.json"


def code_lines(path):
    """The lines of a file without comment-only lines, so a comment never satisfies or breaks a check."""
    return [line for line in path.read_text().splitlines() if not line.lstrip().startswith("#")]


def job_steps(path, job):
    """The steps of one job as (name, text), by indentation: a job at two spaces, its steps as list items at six."""
    lines = code_lines(path)
    start = next(i for i, line in enumerate(lines) if line == "  %s:" % job)
    end = next((i for i in range(start + 1, len(lines)) if re.match(r"^  [A-Za-z0-9_-]+:", lines[i])), len(lines))
    steps = []
    for line in lines[start:end]:
        if re.match(r"^      - ", line):
            steps.append([line, []])
        elif steps and line.startswith("      "):
            steps[-1][1].append(line)
    result = []
    for first, rest in steps:
        text = "\n".join([first] + rest)
        name = re.search(r"name:\s*(.+)", text)
        result.append((name.group(1).strip() if name else first.strip(), text))
    return result


def step(steps, name):
    found = [text for step_name, text in steps if step_name == name]
    assert len(found) == 1, "expected exactly one step named %r, found %d" % (name, len(found))
    return found[0]


def index(steps, name):
    return [step_name for step_name, _ in steps].index(name)


_DISCOVERED = None


def discovered_examples():
    """discover-examples.sh run once for the whole module, its parsed output."""
    global _DISCOVERED
    if _DISCOVERED is None:
        run = subprocess.run([str(ROOT / ".github/scripts/discover-examples.sh")], cwd=ROOT, capture_output=True, text=True, timeout=60)
        assert run.returncode == 0, run.stderr
        _DISCOVERED = json.loads(run.stdout)
    return _DISCOVERED


def gate_block():
    """The gate job of verify.yaml, from its key to the next top-level section marker."""
    verify = (WORKFLOWS / "verify.yaml").read_text()
    return re.search(r"\n  gate:\n(.*?)\n  # =+\n  # PUBLISH", verify, re.S).group(1)


def job_block(workflow_text, job):
    """The body of one top-level job, from its key to the next one."""
    return re.search(r"\n  %s:\n(.*?)(?=\n  [A-Za-z][A-Za-z0-9_-]*:\n)" % job, workflow_text, re.S).group(1)


class ExampleSuiteWiringTest(unittest.TestCase):
    # Short failure messages: the texts under test are whole files, which a default message would print
    def assertIn(self, needle, haystack, msg=None):
        if needle not in haystack:
            self.fail("%s: %r is missing" % (msg or "expected text", needle))

    def assertNotIn(self, needle, haystack, msg=None):
        if needle in haystack:
            self.fail("%s: %r is present" % (msg or "unexpected text", needle))

    def assertRegex(self, text, pattern, msg=None):
        if not re.search(pattern, text):
            self.fail("%s: nothing matches %r" % (msg or "expected text", pattern))

    def assertNotRegex(self, text, pattern, msg=None):
        found = re.search(pattern, text)
        if found:
            self.fail("%s: %r matches %r" % (msg or "unexpected text", found.group(0), pattern))

    def setUp(self):
        self.examples = job_steps(WORKFLOWS / "verify-examples.yaml", "suite")
        self.shards = job_steps(WORKFLOWS / "verify-examples.yaml", "run")
        self.suite_steps_text = "\n".join(text for _, text in self.examples)

    # --- the split between the shards and the suite job -------------------------------------------------------------------------
    def test_discovery_puts_a_suite_example_in_its_own_job_and_every_other_example_in_a_shard(self):
        discover = step(job_steps(WORKFLOWS / "verify-examples.yaml", "discover"), "List and shard runnable examples")
        script = re.search(r"run: \|\n(.*)", discover, re.S).group(1)
        with tempfile.TemporaryDirectory() as work:
            output = Path(work) / "out"
            run = subprocess.run(["bash", "-euo", "pipefail", "-c", script], cwd=ROOT, env=dict(os.environ, GITHUB_OUTPUT=str(output)), capture_output=True, text=True, timeout=120)
            self.assertEqual(0, run.returncode, run.stderr)
            outputs = dict(line.split("=", 1) for line in output.read_text().splitlines())
        sharded = [item for shard in json.loads(outputs["shards"]) for item in shard["examples"]]
        suited = json.loads(outputs["suite-examples"])
        self.assertIn("usage-telemetry-otel", [item["name"] for item in suited], "the example with a CI suite gets its own job")
        self.assertEqual([], [item["name"] for item in suited if not item["suite"]], "and only such examples do")
        self.assertNotIn("usage-telemetry-otel", [item["name"] for item in sharded], "and is not also in a shard")
        self.assertEqual([], [item["name"] for item in sharded if item["suite"]], "no shard holds an example with a CI suite")
        everything = sorted((item["name"], item["variant"]) for item in discovered_examples())
        self.assertEqual(everything, sorted((item["name"], item["variant"]) for item in sharded + suited), "every example runs exactly once")

    def test_the_suite_steps_exist_only_in_the_suite_job(self):
        names = [name for name, _ in self.shards]
        for name in ("Install the browser's system packages", "Run the example's CI suite", "Upload the example's CI artifacts"):
            self.assertNotIn(name, names, "the shard job")
        shards = "\n".join(text for _, text in self.shards)
        self.assertNotIn("sudo", shards, "no privileged installation in a shard")
        self.assertNotIn("example-ci-", shards, "no suite artifact from a shard")
        suite = (WORKFLOWS / "verify-examples.yaml").read_text()
        self.assertIn("if: needs.discover.outputs.suite-examples != '[]'", suite)
        self.assertIn("example: ${{ fromJSON(needs.discover.outputs.suite-examples) }}", suite)

    # --- the steps of the suite job ---------------------------------------------------------------------------------------------
    def test_the_suite_is_one_explicit_step_after_both_bounded_demo_runs(self):
        names = [name for name, _ in self.examples]
        demo, again, install = "Run demo.sh", "Run demo.sh again (must be safe to repeat)", "Install the browser's system packages"
        suite, upload = "Run the example's CI suite", "Upload the example's CI artifacts"
        self.assertEqual(1, names.count(suite), "the suite is one step, not one per phase or per demo run")
        # The browser packages install before the stack starts, so their failure costs no stack start
        self.assertLess(index(self.examples, install), index(self.examples, demo))
        self.assertLess(index(self.examples, demo), index(self.examples, again))
        self.assertLess(index(self.examples, again), index(self.examples, suite))
        self.assertLess(index(self.examples, suite), index(self.examples, upload))
        self.assertLess(index(self.examples, upload), index(self.examples, "Stop the stack"))
        for name in (demo, again):
            self.assertRegex(step(self.examples, name), r'run: timeout "\$\{COMMAND_TIMEOUT_MINUTES\}m" \./demo\.sh\s*$', "each demo pass is bounded like every command of a shard")
            self.assertNotIn("if:", step(self.examples, name), "the demos are not conditional")
        workflow_text = "\n".join(code_lines(WORKFLOWS / "verify-examples.yaml"))
        self.assertIn("COMMAND_TIMEOUT_MINUTES: ${{ matrix.example.commandTimeout }}", workflow_text, "the command bound is the example's own, kept below the job budget")
        self.assertIn("timeout-minutes: ${{ matrix.example.jobTimeout }}", job_block(workflow_text, "suite"), "the suite job's budget adds SUITE_JOB_OVERHEAD_MINUTES")
        apply_step = [text for _, text in self.examples if "Apply ci.env" in text]
        self.assertEqual(1, len(apply_step), "one Apply ci.env step")
        self.assertIn("ci-env-reserved.txt", apply_step[0], "the apply step refuses the reserved names from the one shared list")
        self.assertTrue((ROOT / ".github/scripts/ci-env-reserved.txt").is_file(), "the shared reserved-key list exists")
        self.assertRegex(step(self.examples, "Build the example's Java parts (build.sh)"), r'run: timeout "\$\{COMMAND_TIMEOUT_MINUTES\}m" \./build\.sh\s*$', "the build is bounded the same way")

    def test_nothing_masks_a_failure_of_the_suite(self):
        text = step(self.examples, "Run the example's CI suite")
        self.assertNotIn("if:", text, "the job exists only for an example with a suite, so the suite always runs in it")
        self.assertNotIn("continue-on-error", text)
        self.assertNotRegex(text, r"\|\|\s*(true|:|exit 0)", "no unconditional success after the suite")
        self.assertRegex(text, r'run: exec \./"\$CI_SUITE_SCRIPT"\s*$', "the suite is the step's process, so a runner cancellation reaches its own exit hook without depending on the shell forwarding signals")
        self.assertIn("id: suite-run", text, "the collect-only step reads this step's outcome")
        self.assertIn("timeout-minutes: ${{ matrix.example.suiteTimeout }}", text, "the suite step's own budget is CI_TIMEOUT_MINUTES")
        workflow = (WORKFLOWS / "verify-examples.yaml").read_text()
        # Scoped to the places that hold the gate: the suite job's steps and the shard job here,
        # the Examples job and the gate of the Verify workflow. A continue-on-error elsewhere is
        # that job's own business.
        self.assertNotIn("continue-on-error", self.suite_steps_text, "the suite job")
        workflow = (WORKFLOWS / "verify-examples.yaml").read_text()
        self.assertNotIn("continue-on-error", job_block(workflow, "run"), "the shard job, the other place example failures reach the gate")
        verify = (WORKFLOWS / "verify.yaml").read_text()
        self.assertNotIn("continue-on-error", job_block(verify, "examples"), "the Examples job of the Verify workflow")
        self.assertNotIn("continue-on-error", gate_block(), "the gate of the Verify workflow")

    def test_the_suite_gets_this_commits_image_and_a_fresh_artifact_directory(self):
        text = step(self.examples, "Run the example's CI suite")
        self.assertIn("CI_ARTIFACT_DIR: ${{ runner.temp }}/example-ci-${{ matrix.example.name }}", text)
        self.assertIn("-mutable.tar", self.suite_steps_text, "this commit's mutable image is loaded by the suite job's own steps")
        self.assertNotIn("CONTAINER_RUNTIME", self.suite_steps_text, "the runtime is the example's own setting (ci.env), not a pin of the shared workflow")
        jobenv = "\n".join(code_lines(WORKFLOWS / "verify-examples.yaml"))
        self.assertIn("REGISTRY_IMAGE: apicurio/apicurio-registry:${{ inputs.image-tag }}", jobenv)
        suite_script = (EXAMPLE / "tests" / "ci-suite.sh").read_text()
        self.assertIn('[ -n "${REGISTRY_IMAGE:-}" ] || die', suite_script, "the suite refuses to run without the image of this commit")
        ci_env = (EXAMPLE / "ci.env").read_text()
        self.assertIn("CONTAINER_RUNTIME=docker", ci_env, "the example's scripts pick Podman when it is there; the workflow loads the images into Docker")

    def test_only_the_collectors_publish_directory_leaves_the_runner(self):
        text = step(self.examples, "Upload the example's CI artifacts")
        self.assertIn("if: always()", text, "also on failure and cancellation")
        self.assertIn("name: example-ci-${{ matrix.example.name }}", text)
        self.assertIn("path: ${{ runner.temp }}/example-ci-${{ matrix.example.name }}/publish", text)
        self.assertNotIn("work", text.replace("workspace", ""), "the full logs and work files stay on the runner")
        self.assertNotRegex(text, r"path:.*(test-results|playwright-report|node_modules|\.browsers|\.local)")
        collect_only = step(self.examples, "Collect the suite's artifacts (the suite did not run)")
        self.assertIn("if: always() && (failure() || cancelled()) && steps.suite-run.outcome == 'skipped'", collect_only, "the collection runs on the failure paths, only when the suite itself never ran and so collected nothing")
        self.assertIn('run: exec ./"$CI_SUITE_SCRIPT" --collect-only', collect_only, "the example's own script runs in its collect-only mode")
        self.assertIn("CI_COLLECT_SECONDS: 60", collect_only, "the collect-only collection is bounded to 60 seconds")
        self.assertIn("timeout-minutes: 3", collect_only, "the whole step is capped so a hung collector cannot eat the job")
        self.assertLess(index(self.examples, "Run the example's CI suite"), index(self.examples, "Collect the suite's artifacts (the suite did not run)"), "the collect-only step sits between the suite and the upload")
        self.assertLess(index(self.examples, "Collect the suite's artifacts (the suite did not run)"), index(self.examples, "Upload the example's CI artifacts"), "and before the upload")

        uploads = [t for _, t in self.examples if "actions/upload-artifact@" in t]
        self.assertEqual(1, len(uploads), "the suite job uploads only the collector's publish directory")
        pins = {re.search(r"upload-artifact@(\S+)", t).group(1) for _, t in self.examples + self.shards if "actions/upload-artifact@" in t}
        self.assertEqual(1, len(pins), "this upload and the shards' stack-log upload use the same pinned version")

    def test_raw_compose_logs_are_not_replayed_or_uploaded_for_an_example_with_a_suite(self):
        names = [name for name, _ in self.examples]
        self.assertNotIn("Stack logs", names)
        self.assertNotIn("Upload stack logs", names)
        self.assertNotIn("docker compose logs", self.suite_steps_text, "nothing in the suite job replays the raw Compose logs")
        self.assertNotIn("example-logs", self.suite_steps_text, "nor uploads them")
        self.assertIn("Upload stack logs", [name for name, _ in self.shards], "the shards keep their failure logs")

    def test_the_privileged_installation_is_in_the_workflow_and_not_in_the_examples_scripts(self):
        text = step(self.examples, "Install the browser's system packages")
        self.assertIn("if: matrix.example.playwrightDir != ''", text)
        self.assertIn('npm ci --prefix "$PLAYWRIGHT_DIR"', text)
        self.assertRegex(text, r'sudo env "PATH=\$PATH" "\$PLAYWRIGHT_DIR/node_modules/\.bin/playwright" install-deps chromium')
        self.assertRegex(text, r"for attempt in 1 2 3", "the installation retries, like the stack start")
        self.assertRegex(text, r"did not install", "the retries end in an explicit failure")
        # A convention enforced here for every example, not an isolation boundary: every text file
        # is scanned (any suffix, package.json included), and only specific documented lines are
        # allowed, per example, each named with the path it sits in.
        allowed_by_example = {
            "usage-telemetry-otel": [
                ("GUIDE.md", "It never runs `playwright install-deps` and never needs administrator rights"),
                ("GUIDE.md", "`playwright install-deps chromium`; no script of the example does that"),
            ],
        }
        offenders = []
        for example_dir in sorted((ROOT / "examples").iterdir()):
            if not example_dir.is_dir():
                continue
            allowed = allowed_by_example.get(example_dir.name, [])
            for root, dirs, files in os.walk(example_dir):
                dirs[:] = [d for d in dirs if d not in ("node_modules", ".browsers")]
                for name in files:
                    path = Path(root) / name
                    try:
                        lines = path.read_text().splitlines()
                    except (UnicodeDecodeError, OSError):
                        continue
                    for number, line in enumerate(lines, 1):
                        if not re.search(r"\bsudo\b|install-deps|--with-deps", line) or line.lstrip().startswith(("#", "//")):
                            continue
                        rel = str(path.relative_to(example_dir))
                        if any(rel == allowed_path and snippet in line for allowed_path, snippet in allowed):
                            continue
                        offenders.append("%s:%d: %s" % (path.relative_to(ROOT), number, line.strip()[:120]))
        self.assertEqual([], offenders, "no file of any example installs system packages or uses sudo")

    # --- discovery and the example's settings -----------------------------------------------------------------------------------
    def test_discovery_hands_the_example_its_suite_and_the_workflow_reads_only_discovered_values(self):
        overhead = int(re.search(r"^SUITE_JOB_OVERHEAD_MINUTES=(\d+)$", (ROOT / ".github/scripts/discover-examples.sh").read_text(), re.M).group(1))
        for item in discovered_examples():
            self.assertEqual(item["timeout"], item["suiteTimeout"], "the suite step's budget is the suite's own CI_TIMEOUT_MINUTES")
            self.assertEqual(item["timeout"] + overhead, item["jobTimeout"], "the suite job's budget adds SUITE_JOB_OVERHEAD_MINUTES")
        entry = next(item for item in discovered_examples() if item["name"] == "usage-telemetry-otel")
        self.assertEqual("tests/ci-suite.sh", entry["suite"])
        self.assertEqual("tests/ui", entry["playwrightDir"])
        self.assertIn("node", entry["toolchains"].split())
        self.assertGreaterEqual(entry["timeout"], 40, "the budget covers the measured 22-24 minutes with headroom")
        self.assertTrue(os.access(EXAMPLE / entry["suite"], os.X_OK))
        yaml = "\n".join(code_lines(WORKFLOWS / "verify-examples.yaml"))
        self.assertNotIn("run: ./tests/", yaml, "no suite command is spelled in the shared workflow")
        for template in re.findall(r"run: \|.*?(?=\n      - |\Z)", yaml, re.S):
            self.assertNotRegex(template, r"\$\{\{ matrix\.example\.(suite|playwrightDir) \}\}", "discovered values reach shell steps through env, not interpolation")

    def test_the_suite_runs_the_required_phases_in_the_required_order_and_never_in_parallel(self):
        text = "\n".join(code_lines(EXAMPLE / "tests" / "ci-suite.sh"))
        order = ["./tests/unit-test.sh", "./tests/dashboard-unit-test.sh", "./tests/dashboard-promql-test.sh", "./test-ui.sh --setup-only", "./tests/lifecycle-test.sh",
                 "./tests/dashboard-scenarios.sh --keep", "./test-ui.sh --no-install --scenario"]
        positions = [text.index(item) for item in order]
        self.assertEqual(sorted(positions), positions, "the phases are in the documented order")
        self.assertNotRegex(text, r"(^|[^&|])&\s*$", "no phase is started in the background")
        self.assertIn("real-tooling-test.sh", text)
        self.assertIn("clone-dir-test.sh", text)
        self.assertIn("--no-install", text, "the browser phases never download")

    def test_the_template_documents_the_settings_and_when_the_suite_runs(self):
        # the assertions match single-space fragments of a whitespace-normalised text, so reflowing
        # a paragraph cannot fail the gate, and the file keeps its own wrap style
        template = " ".join((ROOT / "examples" / "TEMPLATE.md").read_text().split())
        for key in ("CI_SUITE", "CI_PLAYWRIGHT_DIR"):
            self.assertIn("`%s`" % key, template)
        self.assertIn("example-suites", template, "the template says when a suite job runs and where the selection lives")
        self.assertIn("down -v --remove-orphans", template, "the template's teardown matches the workflow's")
        self.assertIn("bounded by the example's `CI_COMMAND_TIMEOUT_MINUTES` (default 10), not by the suite job's `CI_TIMEOUT_MINUTES` budget, which covers the suite step only", template, "the template says each suite-job command is bounded by the command key, not the suite budget")
        self.assertIn("convention, not an isolation boundary", template, "the privileged-install rule is stated as a tested convention")
        guide = (EXAMPLE / "GUIDE.md").read_text() + (EXAMPLE / "README.md").read_text()
        self.assertIn("example-ci-usage-telemetry-otel", guide, "the artifact name is documented")

    # --- the Verify pipeline ----------------------------------------------------------------------------------------------------
    def test_the_examples_job_is_part_of_the_required_gate_and_a_failure_fails_it(self):
        verify = (WORKFLOWS / "verify.yaml").read_text()
        examples = job_block(verify, "examples")
        self.assertIn("if: needs.decide.outputs.run-examples == 'true'", examples)
        self.assertIn("uses: ./.github/workflows/verify-examples.yaml", examples)
        self.assertNotIn("continue-on-error", examples)
        gate = gate_block()
        needs = re.search(r"needs: \[(.*?)\]", gate, re.S).group(1)
        self.assertIn("examples", [item.strip() for item in needs.split(",")], "the Verify result waits for the Examples job")
        command = re.search(r"FAILED=\$\((.*)\)\n", gate).group(0).strip()

        def failed(results):
            run = subprocess.run(["bash", "-c", 'RESULTS=\'%s\'; %s; echo "$FAILED"' % (json.dumps(results), command)], capture_output=True, text=True, timeout=30)
            self.assertEqual(0, run.returncode, run.stderr)
            return int(run.stdout.strip())

        self.assertEqual(0, failed(["success", "skipped", "success"]), "green and skipped jobs pass the gate")
        self.assertEqual(1, failed(["success", "failure", "skipped"]), "a failed Examples job fails the gate")
        self.assertEqual(1, failed(["success", "cancelled"]), "a cancelled one (a timeout) fails it too")

    def filters_of(self, decide):
        """The paths-filter groups of verify-decide.yaml as {group: [patterns]}."""
        block = re.search(r"filters: \|\n(.*?)\n\n      - name:", decide, re.S).group(1)
        filters = {}
        current = None
        for line in block.splitlines():
            key = re.match(r"^ {12}([a-z-]+):\s*$", line)
            pattern = re.match(r"^ {14}- '([^']+)'", line)
            if key:
                current = filters.setdefault(key.group(1), [])
            elif pattern and current is not None:
                current.append(pattern.group(1))
        return filters

    def group_matches(self, pattern, path):
        """The matcher for the groups' two forms: a literal path or a dir/** prefix. The form assertion in the caller rejects any other spelling, so an unknown form fails loudly instead of matching wrongly."""
        if pattern.endswith("/**"):
            return path.startswith(pattern[:-3] + "/")
        return path == pattern

    def decide_parts(self, source, path):
        """The decide() body, the Phase 2 flag assignments with their paths-filter expressions
        substituted by the flags `path` sets, the real IS_PUSH line and the real invocation lines
        of verify-decide.yaml."""
        body = re.search(r"\n {10}decide\(\) \{\n(.*?)\n {10}\}\n", source, re.S).group(1)
        assignments = re.findall(r"^ {10}([A-Z_]+)='\$\{\{ steps\.filter\.outputs\.([a-z-]+) \}\}'$", source, re.M)
        for output, patterns in self.filters.items():
            bad = [pattern for pattern in patterns if "*" in pattern.rstrip("*")]
            assert not bad, "unsupported filter form, the matcher would silently never match: %s" % bad
        lines = []
        for name, output in assignments:
            value = "true" if any(self.group_matches(pattern, path) for pattern in self.filters[output]) else "false"
            lines.append("%s=%s" % (name, value))
        lines.append(re.search(IS_PUSH_LINE, source, re.M).group(0))
        script = "decide() {\n%s\n}\n" % body
        script += "\n".join(lines) + "\n"
        script += "\n".join(re.findall(r"^ {10}decide (?:run-examples|run-example-suites) .*$", source, re.M)) + "\n"
        return script

    def run_script(self, script):
        with tempfile.TemporaryDirectory() as work:
            output = Path(work) / "out"
            run = subprocess.run(["bash", "-c", script], env=dict(os.environ, GITHUB_OUTPUT=str(output)), capture_output=True, text=True, timeout=30)
            self.assertEqual(0, run.returncode, run.stderr)
            return dict(line.split("=", 1) for line in output.read_text().splitlines())

    def decided(self, script, scope="true", event="pull_request"):
        """Runs the script with the event and lifecycle scope inputs set around it."""
        return self.run_script("EVENT=%s\nrun_tests=%s\n" % (event, scope) + script)

    def test_decide_selects_the_examples_and_the_suites(self):
        self.assertTrue((ROOT / DASHBOARD).is_file(), "the canonical dashboard is where the example mounts it from")
        decide = (WORKFLOWS / "verify-decide.yaml").read_text()
        filters = self.filters_of(decide)

        self.assertIn("distro/**", filters["java"], "a distro change is a Java-side change, so the image is built and the examples can run")
        assignments = re.findall(r"^ {10}([A-Z_]+)='\$\{\{ steps\.filter\.outputs\.([a-z-]+) \}\}'$", decide, re.M)
        self.assertIn("EXAMPLE_SUITES", [name for name, _ in assignments], "the suites flag reads a filter output")
        self.assertIn("EXAMPLES", [name for name, _ in assignments], "the examples flag reads a filter output")
        for name, output in assignments:
            self.assertIn(output, filters, "the assignment reads an existing filter group: %s" % output)
        group = filters["example-suites"]
        self.assertEqual([], [p for p in group if "*" in p.rstrip("*")], "the group holds only literal paths and dir/** prefixes")
        for pattern in group:
            root = pattern[:-3] if pattern.endswith("/**") else pattern
            self.assertTrue((ROOT / root).exists(), "the path the filter names exists: %s" % pattern)

        # The usage counter's producer side is derived from the source, not kept as a copy of the
        # filter list: every app file that references the counter selects the suite jobs.
        counter_files = []
        for path in (ROOT / "app/src/main/java").rglob("*.java"):
            if re.search(r"recordSchemaFetch|SCHEMA_FETCHES_METRIC_NAME|USAGE_SCHEMA_FETCHES\b|schema\.fetches", path.read_text()):
                counter_files.append(str(path.relative_to(ROOT)))
        self.assertTrue(counter_files, "the counter has producers in app/src/main/java")
        for rel in counter_files:
            self.assertTrue(any(self.group_matches(pattern, rel) for pattern in group), "%s produces or carries the usage counter and must be in the example-suites filter" % rel)
        self.assertFalse(any(self.group_matches(pattern, "app/src/main/java/io/apicurio/registry/rest/ApiDtoUtils.java") for pattern in group), "a plain Java change does not select the suite jobs")

        # Every discovered CI_SUITE example's own directory is in the group: a suite example that
        # forgets its registration would never run on a pull request touching it.
        for item in discovered_examples():
            if item["suite"]:
                self.assertTrue(any(self.group_matches(pattern, "examples/%s/**" % item["name"]) for pattern in group), "examples/%s/** is in the example-suites filter" % item["name"])
                self.assertIn("--collect-only", (ROOT / "examples" / item["name"] / item["suite"]).read_text(), "the CI_SUITE contract: the script handles --collect-only, the workflow's failure path calls it again with it")

        # The executed decision: the real decide(), assignments, IS_PUSH line and invocation lines
        # run with the flags each path sets, under the real lifecycle scope and push inputs.
        self.filters = filters
        cases = [
            (DASHBOARD, {"scope": "true"}, {"run-examples": "true", "run-example-suites": "true"}, "the dashboard alone builds the image and runs the suites"),
            ("app/src/main/java/io/apicurio/registry/rest/ApiDtoUtils.java", {"scope": "true"}, {"run-examples": "true", "run-example-suites": "false"}, "a plain Java change runs the examples but not the suites"),
            ("app/src/main/java/io/apicurio/registry/rest/ApiDtoUtils.java", {"scope": "true", "event": "push"}, {"run-examples": "true", "run-example-suites": "true"}, "a push always runs the suites"),
            ("app/src/main/java/io/apicurio/registry/rest/UsageTelemetryFilter.java", {"scope": "true"}, {"run-examples": "true", "run-example-suites": "true"}, "a change to the counter's producer runs the suites"),
            (".github/workflows/verify-cli.yaml", {"scope": "true"}, {"run-examples": "true", "run-example-suites": "false"}, "an unrelated workflow change runs the examples but not the suites"),
            (DASHBOARD, {"scope": "false"}, {"run-examples": "false", "run-example-suites": "false"}, "outside the lifecycle scope nothing runs"),
        ]
        for path, inputs, expected, why in cases:
            one = self.decide_parts(decide, path)
            actual = self.decided(one, **inputs)
            self.assertEqual(expected, {key: actual[key] for key in expected}, why)

        # The real IS_PUSH line: true for a push event, false for a pull request.
        is_push = re.search(IS_PUSH_LINE, decide, re.M).group(0)
        self.assertEqual("true", self.run_script("EVENT=push\n%s\necho \"IS_PUSH=$IS_PUSH\" >> \"$GITHUB_OUTPUT\"" % is_push)["IS_PUSH"], "a push event sets IS_PUSH")
        self.assertEqual("false", self.run_script("EVENT=pull_request\n%s\necho \"IS_PUSH=$IS_PUSH\" >> \"$GITHUB_OUTPUT\"" % is_push)["IS_PUSH"], "a pull request does not")

        # The real draft branch: every output it writes is false.
        block = re.search(r"^ {12}if \[ \"\$IS_DRAFT\" = \"true\" \]; then\n.*?\n {12}fi$", decide, re.M | re.S).group(0)
        draft = self.run_script('IS_DRAFT="true"\n%s\n' % block)
        for output in ("run-examples", "run-example-suites"):
            self.assertEqual("false", draft[output], "a draft runs nothing")

        # The wiring around the decision: the output exists, the draft branch lists it, and
        # verify.yaml hands it to the gated input of the Examples workflow.
        self.assertIn("run-example-suites", re.search(r"for out in ([^\n]*); do", decide).group(1), "a draft turns the suite jobs off with the rest")
        self.assertIn("run-example-suites:\n        value: ${{ jobs.decide.outputs.run-example-suites }}", decide, "the Decide output is exposed")
        verify = (WORKFLOWS / "verify.yaml").read_text()
        self.assertRegex(verify, r"example-suites: \$\{\{ needs\.decide\.outputs\.run-example-suites == 'true' \}\}", "the Verify workflow hands the decision to the Examples call")
        workflow = (WORKFLOWS / "verify-examples.yaml").read_text()
        self.assertRegex(workflow, r"example-suites:\n        type: boolean\n        required: true", "the Examples workflow requires the input")
        self.assertIn("if: needs.discover.outputs.suite-examples != '[]' && inputs.example-suites", workflow, "the suite job is gated on the input, so removing the gate fails this test")



if __name__ == "__main__":
    unittest.main()
