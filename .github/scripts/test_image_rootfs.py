import contextlib
import io
import os
import subprocess
import tempfile
import unittest

from image_rootfs import build_probes, final_stage_env, java_executable, probe_dockerfile

MICRO_JAVA_DOCKERFILE = """\
FROM registry.access.redhat.com/ubi10/ubi@sha256:aaa AS rootfs
FROM registry.access.redhat.com/ubi10/openjdk-25-runtime@sha256:bbb AS launcher
FROM registry.access.redhat.com/ubi10/ubi-micro@sha256:ccc AS micro

FROM rootfs AS builder
COPY --from=micro / /mnt/rootfs
RUN dnf install -y --installroot /mnt/rootfs java-25-openjdk-headless
COPY --from=launcher /opt/jboss/container /mnt/rootfs/opt/jboss/container

FROM scratch
COPY --from=builder /mnt/rootfs/ /

ENV LANG="C.utf8" \\
    JAVA_HOME="/usr/lib/jvm/java-25-openjdk" \\
    JAVA_VERSION="25"

ENV APP_URL="${docker.app.file}" \\
    JAVA_OPTIONS="-Dquarkus.http.host=0.0.0.0 -Dx=y"

ADD "$APP_URL" /deployments
USER 1001
"""


class ProbeDockerfileTest(unittest.TestCase):

    def test_keeps_earlier_stages_and_ships_only_the_rootfs(self):
        probe = probe_dockerfile(MICRO_JAVA_DOCKERFILE)
        self.assertTrue(probe.startswith("FROM registry.access.redhat.com/ubi10/ubi@sha256:aaa AS rootfs\n"))
        self.assertTrue(probe.endswith("FROM scratch\nCOPY --from=builder /mnt/rootfs/ /\n"))
        self.assertNotIn("APP_URL", probe)
        self.assertNotIn("USER 1001", probe)

    def test_named_final_stage_and_extra_copy_flags(self):
        text = ("FROM node AS web-builder\nRUN npm ci\n"
                "FROM ubi AS builder\nRUN dnf install -y --installroot /mnt/rootfs nginx\n"
                "FROM scratch AS runtime\nCOPY --chown=0:0 --from=builder /mnt/rootfs/ /\n"
                "COPY --from=web-builder /dist /app\n")
        self.assertTrue(probe_dockerfile(text).endswith(
            "FROM scratch\nCOPY --chown=0:0 --from=builder /mnt/rootfs/ /\n"))

    def test_regular_final_image_is_the_probe(self):
        text = ("FROM registry.access.redhat.com/ubi10/openjdk-25-runtime@sha256:ddd\n"
                "ADD app /deployments\n")
        self.assertEqual("FROM registry.access.redhat.com/ubi10/openjdk-25-runtime@sha256:ddd\n",
                         probe_dockerfile(text))

    def test_scratch_without_rootfs_copy_is_rejected(self):
        with self.assertRaises(ValueError):
            probe_dockerfile("FROM ubi AS builder\nFROM scratch\nCOPY app /app\n")


class FinalStageEnvTest(unittest.TestCase):

    def test_reads_continued_and_quoted_env(self):
        env = final_stage_env(MICRO_JAVA_DOCKERFILE)
        self.assertEqual("/usr/lib/jvm/java-25-openjdk", env["JAVA_HOME"])
        self.assertEqual("25", env["JAVA_VERSION"])
        self.assertEqual("-Dquarkus.http.host=0.0.0.0 -Dx=y", env["JAVA_OPTIONS"])

    def test_ignores_env_of_earlier_stages(self):
        text = "FROM a AS builder\nENV JAVA_HOME=/wrong\nFROM scratch\nCOPY --from=a /mnt/rootfs/ /\n"
        self.assertEqual({}, final_stage_env(text))


class JavaExecutableTest(unittest.TestCase):

    def test_uses_java_home(self):
        self.assertEqual("/usr/lib/jvm/java-25-openjdk/bin/java", java_executable(MICRO_JAVA_DOCKERFILE))

    def test_falls_back_to_path(self):
        self.assertEqual("java", java_executable("FROM openjdk-25-runtime\n"))


class BuildProbesTest(unittest.TestCase):

    def setUp(self):
        self.dir = tempfile.mkdtemp()

    def _dockerfile(self, name, text):
        path = os.path.join(self.dir, name)
        with open(path, "w", encoding="utf-8") as handle:
            handle.write(text)
        return path

    def test_builds_each_distinct_probe_once_and_maps_every_dockerfile(self):
        first = self._dockerfile("Dockerfile.jvm", MICRO_JAVA_DOCKERFILE)
        second = self._dockerfile("Dockerfile.mutable.jvm", MICRO_JAVA_DOCKERFILE + "COPY build.sh /x\n")
        builds = []

        def run(cmd, **kwargs):
            builds.append(cmd)
            return subprocess.CompletedProcess(cmd, 0, "", "")

        tags = build_probes("docker", [first, second], run=run)
        self.assertEqual(1, len(builds))
        self.assertEqual(["docker", "build", "-q", "-t"], builds[0][:4])
        self.assertEqual(self.dir, builds[0][-1])
        self.assertEqual(tags[first], tags[second])
        self.assertTrue(tags[first].startswith("apicurio-rootfs-probe:"))

    def test_failed_build_prints_engine_output_and_maps_to_none(self):
        path = self._dockerfile("Dockerfile", MICRO_JAVA_DOCKERFILE)
        run = lambda cmd, **kwargs: subprocess.CompletedProcess(cmd, 1, "", "dnf: no match for java-99\n")
        stderr = io.StringIO()
        with contextlib.redirect_stderr(stderr):
            self.assertEqual({path: None}, build_probes("docker", [path], run=run))
        self.assertIn("dnf: no match for java-99", stderr.getvalue())

    def test_unprobeable_dockerfile_maps_to_none(self):
        path = self._dockerfile("Dockerfile", "FROM scratch\nCOPY app /app\n")
        stderr = io.StringIO()
        with contextlib.redirect_stderr(stderr):
            self.assertEqual({path: None}, build_probes("docker", [path], run=None))
        self.assertIn("copies no root file system", stderr.getvalue())


if __name__ == "__main__":
    unittest.main()
