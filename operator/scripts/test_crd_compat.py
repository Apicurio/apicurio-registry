import json
import os
from pathlib import Path
import shutil
import re
import subprocess
import tempfile
import textwrap
import unittest


SCRIPTS = Path(__file__).resolve().parent
SCRIPT = SCRIPTS / "crd-compat.sh"
CONFIG = SCRIPTS / "crdify-config.yaml"
INSTALL = SCRIPTS.parent / "install"
WORKFLOWS = SCRIPTS.parent.parent / ".github" / "workflows"
REMOVAL = "- existingFieldRemoval - ERROR - removed field : v1.^.spec.app.sql"
REMOVAL_2 = "- existingFieldRemoval - ERROR - removed field : v1.^.spec.app.kafkasql"
WARNING = ('- v1 - ^.spec.app.storage.gitops - default - WARNING - '
           'default value changed : "a" -> "b"')
CRD = ("apiVersion: apiextensions.k8s.io/v1\nkind: CustomResourceDefinition\nmetadata:\n  name: {}\n"
       "spec:\n  versions:\n  - name: v1\n    storage: true\n")
STORED = "status:\n  storedVersions:\n  - v1\n"
OTHER = "---\napiVersion: v1\nkind: ServiceAccount\nmetadata:\n  name: operator\n"


def run_script(crdify, *args, cwd=None):
    return subprocess.run(["bash", str(SCRIPT), *args], cwd=cwd,
                          env=dict(os.environ, CRDIFY=str(crdify)),
                          capture_output=True, text=True, timeout=120)


class StubCrdifyTest(unittest.TestCase):
    """Script logic against a stub crdify: no Go, no network."""

    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.install = self.root / "install"
        self.install.mkdir()
        self.log = self.root / "calls.log"
        self.output = self.root / "output.txt"
        self.output.write_text("")
        self.errors = self.root / "errors.txt"
        self.errors.write_text("")
        self.stub = self.root / "crdify"

    def install_file(self, name, text=None):
        """An install file whose CRD name records the file it came from."""
        (self.install / name).write_text(text if text is not None else CRD.format(name) + OTHER)

    def files(self, *names):
        for name in names:
            self.install_file(name)

    def standard_files(self):
        self.files("install.yaml", "install-namespaced.yaml",
                   "apicurio-registry-operator-3.3.5.yaml",
                   "apicurio-registry-operator-namespaced-3.3.5.yaml")

    def accept(self, version, text):
        (self.install / f"crd-compat-accepted-{version}.txt").write_text(text)

    def run_stub(self, *args, exit_code=0, cwd=None):
        # Logs the arguments, then the content of each file:// argument.
        self.stub.write_text(textwrap.dedent(f"""\
            #!/usr/bin/env bash
            {{ printf 'ARGS %s\\n' "$*"
              for a in "$@"; do case $a in file://*) cat "${{a#file://}}";; esac; done
            }} >> '{self.log}'
            cat '{self.output}'
            cat '{self.errors}' >&2
            exit {exit_code}
            """))
        self.stub.chmod(0o755)
        if cwd is None:
            args = ("--install-dir", str(self.install), *args)
        return run_script(self.stub, *args, cwd=cwd)

    def run_with_findings(self, *lines):
        """Standard install files; crdify reports the given lines and exits 1."""
        self.standard_files()
        self.output.write_text("".join(f"{line}\n" for line in lines))
        return self.run_stub(exit_code=1)

    def log_text(self):
        return self.log.read_text() if self.log.exists() else ""

    def assertExit(self, result, code):
        self.assertEqual(result.returncode, code, result.stdout + result.stderr)

    def test_picks_highest_version_with_version_sort(self):
        self.files("install.yaml", "install-namespaced.yaml",
                   "apicurio-registry-operator-3.3.9.yaml",
                   "apicurio-registry-operator-3.3.10.yaml",
                   "apicurio-registry-operator-3.2.6.yaml",
                   "apicurio-registry-operator-namespaced-3.3.10.yaml",
                   "apicurio-registry-operator-namespaced-3.3.2.yaml",
                   "apicurio-registry-operator-3.4.0-RC1.yaml")
        result = self.run_stub()
        self.assertExit(result, 0)
        self.assertIn("Checking CRD compatibility: apicurio-registry-operator-3.3.10.yaml -> install.yaml",
                      result.stdout)
        self.assertIn("Checking CRD compatibility: apicurio-registry-operator-namespaced-3.3.10.yaml"
                      " -> install-namespaced.yaml", result.stdout)
        self.assertIn("CRD is compatible with 3.3.10.", result.stdout)

    def test_different_cluster_and_namespaced_baselines_are_environment_error(self):
        # Accepted files are keyed to one baseline, so the two must be the same release.
        self.files("install.yaml", "install-namespaced.yaml",
                   "apicurio-registry-operator-3.3.6.yaml",
                   "apicurio-registry-operator-namespaced-3.3.5.yaml")
        result = self.run_stub()
        self.assertExit(result, 2)
        self.assertIn("Latest released install files differ: apicurio-registry-operator-3.3.6.yaml"
                      " and apicurio-registry-operator-namespaced-3.3.5.yaml", result.stderr)
        self.assertEqual(self.log_text(), "")

    def test_passes_only_the_crd_document_and_config(self):
        self.files("install.yaml", "apicurio-registry-operator-3.3.5.yaml")
        self.install_file("install-namespaced.yaml",
                          OTHER.lstrip("-\n") + "---\n" + CRD.format("namespaced-new"))
        self.install_file("apicurio-registry-operator-namespaced-3.3.5.yaml",
                          OTHER + "---\n" + CRD.format("namespaced-old"))
        self.assertExit(self.run_stub(), 0)
        log = self.log_text()
        self.assertEqual(log.count(f"ARGS --config {CONFIG} --output plaintext file://"), 2)
        for name in ("apicurio-registry-operator-3.3.5.yaml", "install.yaml",
                     "namespaced-old", "namespaced-new"):
            self.assertIn(f"  name: {name}\n", log)
        self.assertNotIn("ServiceAccount", log)

    def test_baseline_gets_its_storage_version_as_stored(self):
        # Released files have no status; without one crdify cannot see a stored version removed.
        self.standard_files()
        self.install_file("apicurio-registry-operator-3.3.5.yaml", CRD.format("old").replace(
            "  - name: v1\n    storage: true\n",
            "  - name: v1beta1\n    storage: false\n  # stored\n  - storage: true\n    name: v1\n") + OTHER)
        self.assertExit(self.run_stub(), 0)
        log = self.log_text()
        # The stub logs each baseline right before its new file; both baselines get the status.
        self.assertIn("    name: v1\n" + STORED + "apiVersion:", log)
        self.assertIn("    storage: true\n" + STORED + "apiVersion:", log)
        self.assertEqual(log.count("status:"), 2, log)

    def test_baseline_without_one_storage_version_is_environment_error(self):
        for name, text in (("none", CRD.format("old").replace("storage: true", "storage: false")),
                           ("two", CRD.format("old") + "  - name: v2\n    storage: true\n"),
                           ("status", CRD.format("old") + STORED)):
            with self.subTest(name):
                self.files("install.yaml")
                self.install_file("apicurio-registry-operator-3.3.5.yaml", text)
                result = self.run_stub()
                self.assertExit(result, 2)
                self.assertIn("Expected no status and one spec.versions entry with storage: true, in the"
                              " layout of the generated install files, in the CRD of"
                              " apicurio-registry-operator-3.3.5.yaml", result.stderr)
                self.assertEqual(self.log_text(), "")

    def test_install_file_without_exactly_one_crd_is_environment_error(self):
        for text in (OTHER, CRD.format("a") + "---\n" + CRD.format("b")):
            with self.subTest(text=text):
                self.standard_files()
                self.install_file("install.yaml", text)
                result = self.run_stub()
                self.assertExit(result, 2)
                self.assertIn("Expected exactly one CustomResourceDefinition", result.stderr)

    def test_unaccepted_error_fails_once_per_finding(self):
        result = self.run_with_findings(REMOVAL)
        self.assertExit(result, 1)
        self.assertEqual(result.stdout.count(f"BLOCKING: {REMOVAL}"), 1)
        self.assertIn("1 finding(s) above would make OLM v1 reject the upgrade from the last release",
                      result.stdout)
        self.assertIn("crd-compat-accepted-<X.Y.Z>.txt", result.stdout)

    def test_accepted_error_for_unreleased_version_passes(self):
        self.accept("3.4.0", f"  # removed in 3.4.0 on purpose\n\n  {REMOVAL}  \r\n   \r\n")
        result = self.run_with_findings(REMOVAL)
        self.assertExit(result, 0)
        self.assertIn(f"accepted: {REMOVAL}", result.stdout)

    def test_maintenance_release_keeps_acceptance(self):
        # 3.3.6 synced to main from 3.3.x moves the baseline but has not shipped 3.4.0's break.
        self.files("apicurio-registry-operator-3.3.6.yaml", "apicurio-registry-operator-namespaced-3.3.6.yaml")
        self.accept("3.4.0", REMOVAL + "\n")
        result = self.run_with_findings(REMOVAL)
        self.assertExit(result, 0)
        self.assertIn("apicurio-registry-operator-3.3.6.yaml -> install.yaml", result.stdout)

    def test_shipped_acceptance_is_not_read(self):
        self.files("apicurio-registry-operator-3.4.0.yaml", "apicurio-registry-operator-namespaced-3.4.0.yaml")
        self.accept("3.4.0", REMOVAL + "\n")
        result = self.run_with_findings(REMOVAL)
        self.assertExit(result, 1)
        self.assertIn(f"BLOCKING: {REMOVAL}", result.stdout)
        self.assertIn("crd-compat-accepted-3.4.0.txt shipped in 3.4.0 and is no longer read",
                      result.stdout)

    def test_partially_accepted_fails_on_the_rest(self):
        self.accept("3.4.0", REMOVAL + "\n")
        result = self.run_with_findings(REMOVAL, REMOVAL_2)
        self.assertExit(result, 1)
        self.assertIn(f"BLOCKING: {REMOVAL_2}", result.stdout)
        self.assertNotIn(f"BLOCKING: {REMOVAL}\n", result.stdout)

    def test_accepted_files_without_final_newline_stay_separate(self):
        self.accept("3.4.0", REMOVAL)
        self.accept("3.5.0", REMOVAL_2)
        result = self.run_with_findings(REMOVAL, REMOVAL_2)
        self.assertExit(result, 0)
        self.assertIn(f"accepted: {REMOVAL}\n", result.stdout)
        self.assertIn(f"accepted: {REMOVAL_2}\n", result.stdout)

    def with_unreadable_accepted_file(self, version, check):
        """Runs check() once per case, with crd-compat-accepted-<version>.txt unreadable."""
        path = self.install / f"crd-compat-accepted-{version}.txt"

        def clear():
            if path.is_symlink() or path.is_file():
                path.unlink()
            elif path.is_dir():
                path.rmdir()

        self.addCleanup(clear)
        cases = [("directory", path.mkdir), ("broken symlink", lambda: path.symlink_to("missing"))]
        if os.geteuid() != 0:  # root can read a mode-000 file
            cases.append(("mode 000", lambda: (path.write_text(REMOVAL + "\n"), path.chmod(0))))
        for name, make in cases:
            with self.subTest(case=name):
                clear()
                make()
                self.log.unlink(missing_ok=True)
                check()

    def test_unreadable_accepted_file_is_environment_error(self):
        def check():
            result = self.run_with_findings(REMOVAL)
            self.assertExit(result, 2)
            self.assertIn("Cannot read", result.stderr)
            self.assertEqual(self.log_text(), "")
        self.with_unreadable_accepted_file("3.4.0", check)

    def test_unreadable_shipped_accepted_file_is_not_read(self):
        def check():
            result = self.run_stub()
            self.assertExit(result, 0)
            self.assertIn("crd-compat-accepted-3.3.0.txt shipped in 3.3.0 and is no longer read",
                          result.stdout)
        self.standard_files()
        self.with_unreadable_accepted_file("3.3.0", check)

    def test_stale_accepted_line_fails(self):
        self.accept("3.4.0", f"{REMOVAL}\n{REMOVAL_2}\n")
        result = self.run_with_findings(REMOVAL)
        self.assertExit(result, 1)
        self.assertIn(f"STALE accepted line, matches no finding: {REMOVAL_2}", result.stdout)
        self.assertNotIn("BLOCKING", result.stdout)

    def unhandled(self, old, new):
        return ("- v1 - ^.spec.x - unhandled - ERROR - unhandled changes found :",
                "  &v1.JSONSchemaProps{", f"- \tFormat:      {old},", f"+ \tFormat:      {new},",
                "  \tTitle:       \"\",", "  }", "")

    def test_unhandled_finding_carries_its_diff(self):
        result = self.run_with_findings(*self.unhandled('""', '"byte"'))
        self.assertExit(result, 1)
        self.assertIn('BLOCKING: - v1 - ^.spec.x - unhandled - ERROR - unhandled changes found :'
                      ' - Format: "", + Format: "byte",\n', result.stdout)
        self.assertIn('    + \tFormat:      "byte",', result.stdout)

    def test_accepted_unhandled_change_does_not_cover_another(self):
        self.accept("3.4.0", '- v1 - ^.spec.x - unhandled - ERROR - unhandled changes found :'
                    ' - Format: "", + Format: "byte",\n')
        result = self.run_with_findings(*self.unhandled('""', '"int32"'))
        self.assertExit(result, 1)
        self.assertIn('BLOCKING: - v1 - ^.spec.x - unhandled - ERROR - unhandled changes found :'
                      ' - Format: "", + Format: "int32",', result.stdout)
        self.assertIn("STALE accepted line", result.stdout)

    def test_every_finding_blocks_until_accepted(self):
        # crdify does not escape names or quoted text, so no severity marker is trusted.
        lines = ('- v1 - ^.spec.x - description - ERROR - description changed : "a" -> "b - WARNING - c"',
                 '- v1 - ^.spec.a - WARNING - b - enum - ERROR - allowed enum values removed : ["a"]',
                 WARNING)
        result = self.run_with_findings(*lines)
        self.assertExit(result, 1)
        for line in lines:
            self.assertIn(f"BLOCKING: {line}\n", result.stdout)
        self.assertIn("3 finding(s) above", result.stdout)
        self.accept("3.4.0", "".join(f"{line}\n" for line in lines))
        result = self.run_with_findings(*lines)
        self.assertExit(result, 0)
        for line in lines:
            self.assertIn(f"accepted: {line}\n", result.stdout)

    def test_served_version_finding_is_a_finding(self):
        # crdify names a served-version result "v1 -> v2", with spaces in the version field.
        served = '- v1 -> v2 - ^.spec.x - enum - ERROR - allowed enum values removed : ["a"]'
        self.accept("3.4.0", REMOVAL + "\n")
        result = self.run_with_findings(REMOVAL, served)
        self.assertExit(result, 1)
        self.assertIn(f"accepted: {REMOVAL}\n", result.stdout)
        self.assertIn(f"BLOCKING: {served}\n", result.stdout)
        self.assertIn("1 finding(s) above", result.stdout)

    def test_property_with_a_space_is_a_finding(self):
        # crdify does not promise space-free property names, so a finding cannot rely on it.
        spaced = '- v1 - ^.spec.my key - enum - ERROR - allowed enum values removed : ["a"]'
        result = self.run_with_findings(REMOVAL, spaced)
        self.assertExit(result, 1)
        self.assertIn(f"BLOCKING: {REMOVAL}\n", result.stdout)
        self.assertIn(f"BLOCKING: {spaced}\n", result.stdout)
        self.assertIn("2 finding(s) above", result.stdout)

    def test_findings_after_exit_0_block_and_show_crdify_output(self):
        # A Warn validation would report a finding with exit 0; it blocks like any other.
        self.standard_files()
        self.output.write_text(WARNING + "\n")
        result = self.run_stub(exit_code=0)
        self.assertExit(result, 1)
        self.assertIn(f"    {WARNING}\n", result.stdout)
        self.assertIn(f"BLOCKING: {WARNING}\n", result.stdout)

    def test_crdify_log_line_on_a_clean_run_passes(self):
        self.standard_files()
        self.errors.write_text("2026/12/11 00:09:32 failed to close config file\n")
        result = self.run_stub(exit_code=0)
        self.assertExit(result, 0)
        self.assertIn("CRD is compatible with 3.3.5.", result.stdout)
        self.assertIn("failed to close config file", result.stderr)

    def test_crdify_log_line_stays_out_of_findings(self):
        self.errors.write_text("2026/12/11 00:09:32 some log line\n")
        result = self.run_with_findings(REMOVAL)
        self.assertExit(result, 1)
        self.assertIn(f"BLOCKING: {REMOVAL}\n", result.stdout)
        self.assertIn("some log line", result.stderr)

    def test_line_without_leading_whitespace_stays_in_its_finding(self):
        # A property name with a newline in it puts the rest of the finding on the next line.
        result = self.run_with_findings("- v1 - ^.a - WARNING - b",
                                        'c - enum - ERROR - allowed enum values removed : ["a"]')
        self.assertExit(result, 1)
        self.assertIn('BLOCKING: - v1 - ^.a - WARNING - b c - enum - ERROR - allowed enum values'
                      ' removed : ["a"]\n', result.stdout)
        self.assertIn("1 finding(s) above", result.stdout)

    def test_marker_in_a_diff_line_does_not_start_a_finding(self):
        lines = list(self.unhandled('""', '"byte"'))
        lines[3:3] = ['- \tDescription: "a - ERROR - b",', '+ \tDescription: "c",']
        result = self.run_with_findings(*lines)
        self.assertExit(result, 1)
        self.assertIn('BLOCKING: - v1 - ^.spec.x - unhandled - ERROR - unhandled changes found :'
                      ' - Format: "", - Description: "a - ERROR - b", + Description: "c",'
                      ' + Format: "byte",\n', result.stdout)
        self.assertIn("1 finding(s) above", result.stdout)

    def test_relative_install_dir(self):
        self.standard_files()
        result = self.run_stub("--install-dir", "install", cwd=self.root)
        self.assertExit(result, 0)
        self.assertEqual(self.log_text().count("ARGS"), 2)

    def test_crdify_failures_are_environment_errors(self):
        for code, stderr, stdout in ((2, "panic: something", ""),
                                     (1, '2026/12/11 00:09:32 loading config: unknown enforcement: "Bogus"', ""),
                                     # A report with no finding line in it: crdify's format changed.
                                     (1, "", "  - v1 - ^.spec.x - enum - ERROR - removed"),
                                     (0, "", "  - v1 - ^.spec.x - enum - WARNING - removed")):
            with self.subTest(code=code, stderr=stderr, stdout=stdout):
                self.standard_files()
                self.errors.write_text(stderr + "\n" if stderr else "")
                self.output.write_text(stdout + "\n" if stdout else "")
                result = self.run_stub(exit_code=code)
                self.assertExit(result, 2)
                self.assertIn(stderr or stdout, result.stderr)

    def test_missing_namespaced_baseline_skips_pair(self):
        self.files("install.yaml", "install-namespaced.yaml",
                   "apicurio-registry-operator-3.3.5.yaml")
        self.assertExit(self.run_stub(), 0)
        self.assertEqual(self.log_text().count("ARGS"), 1)

    def test_no_break_space_in_crdify_diff_is_a_space(self):
        # go-cmp randomly writes U+00A0 after the diff markers.
        self.accept("3.4.0", '- v1 - ^.spec.x - unhandled - ERROR - unhandled changes found :'
                    ' - Format: "", + Format: "byte",\n')
        result = self.run_with_findings(*self.unhandled('""', '"byte"'))
        self.assertExit(result, 0)
        self.output.write_text("\n".join(self.unhandled('""', '"byte"'))
                               .replace("- \t", "-\u00a0\t").replace("+ \t", "+\u00a0\t"))
        result = self.run_stub(exit_code=1)
        self.assertExit(result, 0)
        self.assertNotIn("\u00a0", result.stdout)

    def test_accepted_file_name_must_be_a_release_version(self):
        for name in ("3.4.0-RC1", "3.4", "next"):
            with self.subTest(name=name):
                self.accept(name, REMOVAL + "\n")
                result = self.run_with_findings(REMOVAL)
                self.assertExit(result, 2)
                self.assertIn(f"crd-compat-accepted-{name}.txt: name must be", result.stderr)
                (self.install / f"crd-compat-accepted-{name}.txt").unlink()

    def test_missing_namespaced_install_file_is_environment_error(self):
        self.files("install.yaml", "apicurio-registry-operator-3.3.5.yaml",
                   "apicurio-registry-operator-namespaced-3.3.5.yaml")
        result = self.run_stub()
        self.assertExit(result, 2)
        self.assertIn("Missing", result.stderr)
        self.assertIn("install-namespaced.yaml", result.stderr)

    def test_missing_baseline_is_environment_error(self):
        self.files("install.yaml")
        self.assertExit(self.run_stub(), 2)
        self.assertEqual(self.log_text(), "")

    def test_missing_crdify_binary_is_environment_error(self):
        self.standard_files()
        result = run_script(self.root / "nonexistent", "--install-dir", str(self.install))
        self.assertExit(result, 2)


def mappings(node):
    """Every mapping in a parsed workflow, at any depth."""
    if isinstance(node, dict):
        yield node
        children = node.values()
    elif isinstance(node, list):
        children = node
    else:
        return
    for child in children:
        yield from mappings(child)


def yq_json(path):
    # yq, as in test_catalog_automation.py: Verify passes it as YQ.
    yq = os.environ.get("YQ") or "yq"
    if not shutil.which(yq):
        raise AssertionError(f"{yq} not found: this test needs mikefarah yq v4 (operator/scripts/README.md)")
    return json.loads(subprocess.check_output([yq, "-o=json", ".", str(path)], text=True))


class OlmVersionTest(unittest.TestCase):
    """crdify-config.yaml follows the OLM v1 version the operator workflows install."""

    def test_config_sets_no_validation_to_warn(self):
        # crd-compat.sh blocks on every finding, so a Warn finding would block too. crdify reads
        # the config through encoding/json, which matches keys without regard to case.
        values = [v for m in mappings(yq_json(CONFIG))
                  for k, v in m.items() if k.lower() in ("enforcement", "unhandledenforcement")]
        self.assertIn("Error", values)
        self.assertEqual([v for v in values if v not in ("Error", "None")], [])

    def test_workflows_install_the_olm_v1_version_the_config_follows(self):
        marker = re.findall(r"^# olm-v1-version: (\S+)$", CONFIG.read_text(), re.M)
        self.assertEqual(len(marker), 1, "crdify-config.yaml needs one '# olm-v1-version: X.Y.Z' line")
        for name in ("operator.yaml", "release-operator.yaml"):
            with self.subTest(workflow=name):
                workflow = yq_json(WORKFLOWS / name)
                maps = list(mappings(workflow))
                # Every env key at any level, so a job- or step-level env cannot differ either.
                pinned = [str(m["OLM_V1_VERSION"]) for m in maps if "OLM_V1_VERSION" in m]
                self.assertTrue(pinned, f"{name} does not set env OLM_V1_VERSION")
                self.assertEqual(set(pinned), set(marker))
                # Every setup-minikube call that may install OLM v1 passes the pinned version.
                calls = [m.get("with") or {} for m in maps
                         if re.search(r"(^|/)setup-minikube(@|$)", str(m.get("uses", "")))]
                olm = [w for w in calls if str(w.get("olm-v1-enable", "false")).lower() != "false"]
                self.assertTrue(olm, f"{name} has no setup-minikube call that installs OLM v1")
                for call in olm:
                    self.assertRegex(str(call.get("olm-v1-version", "")),
                                     r"^\$\{\{\s*env\.OLM_V1_VERSION\s*\}\}$", call)


@unittest.skipUnless(os.environ.get("CRDIFY_REAL"),
                     "set CRDIFY_REAL to a crdify binary to run (operator/scripts/README.md)")
class RealCrdifyTest(unittest.TestCase):
    """The real crdify and crdify-config.yaml against committed release files.

    Verdicts were observed with the crdify version operator.yaml pins. The gate itself
    (main against the last release) is the "Check CRD compatibility" step of operator.yaml.
    """

    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.install = Path(temp.name)

    def release(self, version):
        path = INSTALL / f"apicurio-registry-operator-{version}.yaml"
        self.assertTrue(path.is_file(), f"fixture {path.name} is no longer in operator/install")
        return path.read_text()

    def pair(self, baseline, new_text, baseline_text=None):
        (self.install / f"apicurio-registry-operator-{baseline}.yaml").write_text(
            self.release(baseline) if baseline_text is None else baseline_text)
        (self.install / "install.yaml").write_text(new_text)
        return run_script(os.environ["CRDIFY_REAL"], "--install-dir", str(self.install))

    def edited(self, version, old, new):
        text = self.release(version)
        edited = text.replace(old, new, 1)
        self.assertNotEqual(edited, text, "fixture edit did not apply")
        return edited

    def test_real_field_removal_release_is_rejected(self):
        result = self.pair("3.3.1", self.release("3.3.2"))
        self.assertEqual(result.returncode, 1, result.stdout + result.stderr)
        self.assertIn(f"BLOCKING: {REMOVAL}", result.stdout)
        self.assertIn("21 finding(s) above", result.stdout)

    def test_real_compatible_release_passes(self):
        result = self.pair("3.3.4", self.release("3.3.5"))
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)

    def test_real_description_change_is_rejected(self):
        # OLM v1 before 1.4.0 (the version CI pins) rejects description-only changes.
        result = self.pair("3.3.5", self.edited(
            "3.3.5", "description: Configure GitOps storage",
            "description: Configure GITOPS storage"))
        self.assertEqual(result.returncode, 1, result.stdout + result.stderr)
        self.assertIn("BLOCKING: - v1 - ^.spec.app.storage.gitops - description - ERROR -",
                      result.stdout)

    def test_real_enum_addition_passes(self):
        # OLM v1 1.3.0, the version CI pins, allows new enum values.
        result = self.pair("3.3.5", self.edited(
            "3.3.5", "                        - reencrypt\n",
            "                        - reencrypt\n                        - other\n"))
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        self.assertIn("CRD is compatible with 3.3.5.", result.stdout)

    def test_real_enum_addition_with_larger_max_length_passes(self):
        # OLM v1 1.3.0 accepts several compatible kinds of change on one property.
        enum = "                        - reencrypt\n"
        result = self.pair("3.3.5",
                           self.edited("3.3.5", enum, enum + "                        - other\n"
                                       "                        maxLength: 32\n"),
                           self.edited("3.3.5", enum, enum + "                        maxLength: 16\n"))
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        self.assertIn("CRD is compatible with 3.3.5.", result.stdout)

    def test_real_enum_addition_does_not_hide_a_smaller_max_length(self):
        enum = "                        - reencrypt\n"
        result = self.pair("3.3.5",
                           self.edited("3.3.5", enum, enum + "                        - other\n"
                                       "                        maxLength: 16\n"),
                           self.edited("3.3.5", enum, enum + "                        maxLength: 32\n"))
        self.assertEqual(result.returncode, 1, result.stdout + result.stderr)
        self.assertIn("BLOCKING: - v1 - ^.spec.app.ingress.tlsTermination - maxLength - ERROR -"
                      " maximum decreased : 32 -> 16", result.stdout)

    def test_real_enum_removal_is_rejected(self):
        result = self.pair("3.3.5", self.edited(
            "3.3.5", "                        - reencrypt\n", ""))
        self.assertEqual(result.returncode, 1, result.stdout + result.stderr)
        self.assertIn("BLOCKING: - v1 - ^.spec.app.ingress.tlsTermination - enum - ERROR -"
                      ' allowed enum values removed : ["reencrypt"]', result.stdout)

    def test_real_storage_version_removal_is_rejected(self):
        # The cluster stores v1, so OLM v1 rejects a CRD that drops it.
        result = self.pair("3.3.5", self.edited("3.3.5", "  - name: v1\n", "  - name: v2\n"))
        self.assertEqual(result.returncode, 1, result.stdout + result.stderr)
        self.assertIn("BLOCKING: - storedVersionRemoval - ERROR - stored versions removed : [v1]",
                      result.stdout)

    def test_real_description_with_a_warning_marker_is_rejected(self):
        result = self.pair("3.3.5", self.edited(
            "3.3.5", "description: Configure GitOps storage",
            "description: Configure GitOps storage - WARNING - deprecated"))
        self.assertEqual(result.returncode, 1, result.stdout + result.stderr)
        self.assertIn('BLOCKING: - v1 - ^.spec.app.storage.gitops - description - ERROR - description'
                      ' changed : "Configure GitOps storage type (read-only, experimental).', result.stdout)
        self.assertIn('-> "Configure GitOps storage - WARNING - deprecated type (read-only,'
                      ' experimental).', result.stdout)
        self.assertIn("1 finding(s) above", result.stdout)

    def test_real_unhandled_change_carries_its_diff(self):
        result = self.pair("3.3.5", self.edited(
            "3.3.5", "                        - reencrypt\n",
            "                        - reencrypt\n                        format: byte\n"))
        self.assertEqual(result.returncode, 1, result.stdout + result.stderr)
        self.assertIn("BLOCKING: - v1 - ^.spec.app.ingress.tlsTermination - unhandled - ERROR -"
                      ' unhandled changes found : - Format: "", + Format: "byte",', result.stdout)


if __name__ == "__main__":
    unittest.main()
