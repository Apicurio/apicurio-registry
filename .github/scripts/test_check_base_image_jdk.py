import contextlib
import io
import subprocess
import unittest

from check_base_image_jdk import find_jdk_images, is_fixed, java_version, parse_java_version


class FindJdkImagesTest(unittest.TestCase):

    def test_returns_only_openjdk_from_lines(self):
        text = (
            "FROM registry.access.redhat.com/ubi9/nodejs-20:latest AS web\n"
            "FROM --platform=linux/amd64 registry.access.redhat.com/ubi9/openjdk-21:latest AS java\n"
            "  from registry.access.redhat.com/ubi10/openjdk-21-runtime@sha256:abc\n"
            "# FROM registry.access.redhat.com/ubi9/openjdk-17-runtime:1.24\n"
        )
        self.assertEqual(
            ["registry.access.redhat.com/ubi9/openjdk-21:latest",
             "registry.access.redhat.com/ubi10/openjdk-21-runtime@sha256:abc"],
            find_jdk_images(text))


class ParseJavaVersionTest(unittest.TestCase):

    def test_parses_fixed_build_with_fourth_component(self):
        output = 'openjdk version "21.0.13.1" 2026-11-17 LTS\nOpenJDK Runtime Environment'
        self.assertEqual((21, 0, 13, 1), parse_java_version(output))

    def test_parses_three_component_version(self):
        self.assertEqual((21, 0, 11), parse_java_version('openjdk version "21.0.11" 2026-04-21 LTS'))

    def test_rejects_output_without_version(self):
        with self.assertRaises(ValueError):
            parse_java_version("exec: java: not found")


class IsFixedTest(unittest.TestCase):

    def test_first_fixed_builds_pass(self):
        self.assertTrue(is_fixed((17, 0, 21, 1)))
        self.assertTrue(is_fixed((21, 0, 13, 1)))
        self.assertTrue(is_fixed((25, 0, 5, 1)))

    def test_build_just_before_fix_fails(self):
        self.assertFalse(is_fixed((21, 0, 13)))
        self.assertFalse(is_fixed((17, 0, 21)))
        self.assertFalse(is_fixed((25, 0, 5)))

    def test_older_and_newer_updates(self):
        self.assertFalse(is_fixed((21, 0, 11)))
        self.assertTrue(is_fixed((21, 0, 14)))

    def test_feature_release_without_known_fix_fails(self):
        self.assertFalse(is_fixed((11, 0, 30)))
        self.assertFalse(is_fixed((27, 0, 1)))


class JavaVersionTest(unittest.TestCase):

    @staticmethod
    def _runner(returncode, stdout="", stderr=""):
        return lambda *args, **kwargs: subprocess.CompletedProcess(args, returncode, stdout, stderr)

    def test_returns_version_on_success(self):
        run = self._runner(0, stderr='openjdk version "21.0.13.1" 2026-11-17 LTS\n')
        self.assertEqual((21, 0, 13, 1), java_version("docker", "img", run=run))

    def test_failed_pull_prints_engine_output_and_returns_none(self):
        run = self._runner(125, stderr="Error response from daemon: manifest unknown\n")
        stderr = io.StringIO()
        with contextlib.redirect_stderr(stderr):
            self.assertIsNone(java_version("docker", "img@sha256:bad", run=run))
        self.assertIn("img@sha256:bad (exit 125)", stderr.getvalue())
        self.assertIn("manifest unknown", stderr.getvalue())

    def test_unparseable_output_prints_reason_and_returns_none(self):
        run = self._runner(0, stdout="something unexpected\n")
        stderr = io.StringIO()
        with contextlib.redirect_stderr(stderr):
            self.assertIsNone(java_version("docker", "img", run=run))
        self.assertIn("no version found in: something unexpected", stderr.getvalue())


if __name__ == "__main__":
    unittest.main()
