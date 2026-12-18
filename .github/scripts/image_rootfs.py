"""Build and inspect the root file system that a production image ships.

The production images are assembled on ubi-micro: a builder stage installs the runtime packages
(the JDK, nginx) into /mnt/rootfs with dnf, and the final stage is FROM scratch plus
COPY --from=builder /mnt/rootfs/ /. The packages they ship are therefore not those of any base
image named in a FROM line (the openjdk runtime image is used only for its launcher scripts),
and are only known after a build.

A probe image reproduces that root file system without the application artifacts: it keeps every
stage before the final one and replaces the final stage by FROM scratch and the same rootfs COPY.
BuildKit builds only the stages the probe depends on, so application build stages are skipped.
A Dockerfile whose final stage is FROM a regular image ships that image, which becomes the probe.
"""

import glob
import hashlib
import os
import re
import subprocess
import sys
import tempfile
from concurrent.futures import ThreadPoolExecutor

# Production Dockerfiles whose images we publish. Examples and perf harnesses are
# deliberately excluded: they are not shipped.
JAVA_DOCKERFILE_GLOBS = [
    "distro/docker/src/main/docker/Dockerfile*",
    "mcp/src/main/docker/Dockerfile*",
    "operator/controller/src/main/docker/Dockerfile*",
    "support-chat/src/main/docker/Dockerfile*",
    "console-plugin/Dockerfile*",
]

# Production images whose TLS is provided by the system OpenSSL rather than a JVM.
OPENSSL_DOCKERFILE_GLOBS = [
    "ui/Dockerfile",
]

_FROM_RE = re.compile(r"^\s*FROM\s+(?:--\S+\s+)*(\S+)", re.IGNORECASE)
_ROOTFS_COPY_RE = re.compile(r"^\s*COPY\s+(?:--\S+\s+)*--from=\S+\s+\S+\s+/\s*$", re.IGNORECASE)
_ENV_PAIR_RE = re.compile(r'([A-Za-z_][A-Za-z0-9_]*)=("(?:[^"\\]|\\.)*"|\S+)')


def _final_stage_start(lines):
    starts = [i for i, line in enumerate(lines) if _FROM_RE.match(line)]
    if not starts:
        raise ValueError("no FROM line")
    return starts[-1]


def probe_dockerfile(dockerfile_text):
    """Return a Dockerfile that builds the root file system the final stage ships, without
    the application artifacts."""
    lines = dockerfile_text.splitlines()
    start = _final_stage_start(lines)
    base = _FROM_RE.match(lines[start]).group(1)
    if base.lower() != "scratch":
        return "\n".join(lines[:start + 1]) + "\n"
    for line in lines[start + 1:]:
        if _ROOTFS_COPY_RE.match(line):
            return "\n".join(lines[:start] + ["FROM scratch", line.strip()]) + "\n"
    raise ValueError("final stage is FROM scratch but copies no root file system from another stage")


def final_stage_env(dockerfile_text):
    """Return the ENV variables set in the final stage."""
    lines = dockerfile_text.splitlines()
    env = {}
    statement = None
    for line in lines[_final_stage_start(lines) + 1:]:
        stripped = line.strip()
        if statement is None:
            if not re.match(r"ENV\s", stripped, re.IGNORECASE):
                continue
            statement = stripped[3:]
        else:
            statement += " " + stripped
        if statement.endswith("\\"):
            statement = statement[:-1]
            continue
        for key, value in _ENV_PAIR_RE.findall(statement):
            env[key] = value[1:-1] if value.startswith('"') else value
        statement = None
    return env


def java_executable(dockerfile_text):
    """Return the java launcher of the image: $JAVA_HOME/bin/java, or java on the PATH."""
    java_home = final_stage_env(dockerfile_text).get("JAVA_HOME")
    return f"{java_home}/bin/java" if java_home else "java"


def find_dockerfiles(patterns):
    return sorted({path for pattern in patterns for path in glob.glob(pattern)})


def _probe_spec(dockerfile_path):
    with open(dockerfile_path, encoding="utf-8") as handle:
        probe = probe_dockerfile(handle.read())
    context = os.path.dirname(dockerfile_path) or "."
    digest = hashlib.sha256((context + "\n" + probe).encode("utf-8")).hexdigest()[:16]
    return f"apicurio-rootfs-probe:{digest}", probe, context


def build_probes(engine, dockerfile_paths, run=subprocess.run, workers=4):
    """Build the probe image of every Dockerfile, each distinct probe once and in parallel.
    Return {dockerfile_path: tag or None}."""
    specs = {}
    for path in dockerfile_paths:
        try:
            specs[path] = _probe_spec(path)
        except ValueError as error:
            print(f"ERROR: {path}: {error}", file=sys.stderr)
            specs[path] = None
    unique = {spec[0]: (spec, path) for path, spec in specs.items() if spec}
    with ThreadPoolExecutor(max_workers=workers) as pool:
        built = dict(zip(unique, pool.map(
            lambda item: _build(engine, *item[0], item[1], run), unique.values())))
    return {path: (built[spec[0]] if spec else None) for path, spec in specs.items()}


def _build(engine, tag, probe, context, dockerfile_path, run):
    with tempfile.NamedTemporaryFile("w", suffix=".Dockerfile", delete=False) as handle:
        handle.write(probe)
        probe_path = handle.name
    try:
        result = run([engine, "build", "-q", "-t", tag, "-f", probe_path, context],
                     capture_output=True, text=True, check=False)
    finally:
        os.unlink(probe_path)
    if result.returncode != 0:
        print(f"ERROR: building the root file system of {dockerfile_path} failed "
              f"(exit {result.returncode}):\n"
              f"{((result.stderr or '') + (result.stdout or '')).strip()}", file=sys.stderr)
        return None
    return tag
