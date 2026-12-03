import contextlib
import io
import subprocess
import unittest

from check_base_image_pqc import (find_from_images, jvm_groups, offers_hybrid,
                                  openssl_policy_groups, parse_policy_groups)


def _runner(returncode, stdout="", stderr=""):
    return lambda *args, **kwargs: subprocess.CompletedProcess(args, returncode, stdout, stderr)


class FindFromImagesTest(unittest.TestCase):

    def test_returns_images_in_stage_order_skipping_flags_and_comments(self):
        text = (
            "FROM registry.access.redhat.com/ubi10/nodejs-24 AS build\n"
            "# FROM ignored:latest\n"
            "FROM --platform=linux/amd64 registry.access.redhat.com/ubi10/nginx-126\n"
        )
        self.assertEqual(
            ["registry.access.redhat.com/ubi10/nodejs-24",
             "registry.access.redhat.com/ubi10/nginx-126"],
            find_from_images(text))


class ParsePolicyGroupsTest(unittest.TestCase):

    def test_parses_ubi10_default_policy(self):
        policy = ("CipherString = @SECLEVEL=2:kEECDH\n"
                  "Groups = *?X25519MLKEM768:?x25519_mlkem768/*?X25519:?secp256r1:?ffdhe2048\n")
        self.assertEqual(["X25519MLKEM768", "x25519_mlkem768", "X25519", "secp256r1", "ffdhe2048"],
                         parse_policy_groups(policy))

    def test_missing_groups_line_returns_empty(self):
        self.assertEqual([], parse_policy_groups("CipherString = DEFAULT\n"))


class OffersHybridTest(unittest.TestCase):

    def test_hybrid_group_present(self):
        self.assertTrue(offers_hybrid(["X25519MLKEM768", "x25519", "secp256r1"]))

    def test_classical_only_groups(self):
        self.assertFalse(offers_hybrid(["x25519", "secp256r1", "secp384r1"]))

    def test_unknown_groups(self):
        self.assertFalse(offers_hybrid(None))


class JvmGroupsTest(unittest.TestCase):

    def test_returns_groups_from_last_output_line(self):
        run = _runner(0, stdout="Picked up JAVA_TOOL_OPTIONS\nX25519MLKEM768,x25519,secp256r1\n")
        self.assertEqual(["X25519MLKEM768", "x25519", "secp256r1"],
                         jvm_groups("docker", "img", "/tmp/src", run=run))

    def test_failed_run_prints_engine_output_and_returns_none(self):
        run = _runner(125, stderr="Error response from daemon: manifest unknown\n")
        stderr = io.StringIO()
        with contextlib.redirect_stderr(stderr):
            self.assertIsNone(jvm_groups("docker", "img@sha256:bad", "/tmp/src", run=run))
        self.assertIn("img@sha256:bad (exit 125)", stderr.getvalue())
        self.assertIn("manifest unknown", stderr.getvalue())


class OpensslPolicyGroupsTest(unittest.TestCase):

    def test_reads_policy_groups(self):
        run = _runner(0, stdout="Groups = *?X25519MLKEM768/*?X25519\n")
        self.assertEqual(["X25519MLKEM768", "X25519"], openssl_policy_groups("docker", "img", run=run))

    def test_missing_policy_file_returns_none(self):
        run = _runner(1, stderr="cat: /etc/crypto-policies/back-ends/opensslcnf.config: No such file\n")
        stderr = io.StringIO()
        with contextlib.redirect_stderr(stderr):
            self.assertIsNone(openssl_policy_groups("docker", "img", run=run))
        self.assertIn("No such file", stderr.getvalue())


if __name__ == "__main__":
    unittest.main()
