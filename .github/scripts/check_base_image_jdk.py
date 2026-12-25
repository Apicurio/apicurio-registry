#!/usr/bin/env python3
"""Fail if a production container image ships a JDK vulnerable to CVE-2026-114938.

CVE-2026-114938 ("Java4Shell") is a memory corruption bug in the HotSpot Base64
intrinsic. It was fixed in the out-of-band OpenJDK builds 17.0.21.1, 21.0.13.1
and 25.0.5.1 (see https://quarkus.io/blog/java4shell/). The registry images rely
on the shipped JDK for that fix rather than on the -XX:-UseBASE64Intrinsics
workaround, so this check keeps a JDK downgrade, or a forgotten pin on a path
Renovate ignores, from silently reintroducing the vulnerable JDK.

The images install their JDK with dnf into a ubi-micro root file system, so the
version is read from that root file system (see image_rootfs.py), not from the
openjdk image that the Dockerfiles use only for its launcher scripts.

Usage: check_base_image_jdk.py [--engine docker|podman]
Run from the repository root.
"""

import argparse
import re
import subprocess
import sys

from image_rootfs import JAVA_DOCKERFILE_GLOBS, build_probes, find_dockerfiles, java_executable

# First fixed build per JDK feature release.
MINIMUM_FIXED = {
    17: (17, 0, 21, 1),
    21: (21, 0, 13, 1),
    25: (25, 0, 5, 1),
}

_VERSION_RE = re.compile(r'version "([0-9][0-9.]*)"')


def parse_java_version(version_output):
    """Parse `java -version` output into a tuple of ints, e.g. (21, 0, 13, 1)."""
    match = _VERSION_RE.search(version_output)
    if not match:
        raise ValueError("no version found in: " + version_output.strip())
    return tuple(int(part) for part in match.group(1).split("."))


def is_fixed(version):
    """Return True if the JDK version includes the CVE-2026-114938 fix.

    Feature releases without a known fixed build are treated as vulnerable (JDK 27,
    for example, is affected), so moving a base image to a new JDK fails loudly
    until its first fixed build is added to MINIMUM_FIXED.
    """
    minimum = MINIMUM_FIXED.get(version[0])
    return minimum is not None and _pad(version) >= _pad(minimum)


def _pad(version):
    return tuple(version) + (0,) * (4 - len(version))


def java_version(engine, image, java="java", run=subprocess.run):
    """Return the JDK version in `image`, or None after printing why it could not be read.

    The engine's own output is printed on failure so CI shows why the JDK could not be run.
    """
    result = run(
        [engine, "run", "--rm", "--entrypoint", java, image, "-version"],
        capture_output=True, text=True, check=False)
    output = (result.stderr or "") + (result.stdout or "")
    if result.returncode != 0:
        print(f"ERROR: `{engine} run` failed for {image} (exit {result.returncode}):\n"
              f"{output.strip()}", file=sys.stderr)
        return None
    try:
        return parse_java_version(output)
    except ValueError as error:
        print(f"ERROR: {image}: {error}", file=sys.stderr)
        return None


def main():
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--engine", default="docker")
    args = parser.parse_args()

    dockerfiles = find_dockerfiles(JAVA_DOCKERFILE_GLOBS)
    if not dockerfiles:
        print("No production Dockerfiles found; check JAVA_DOCKERFILE_GLOBS.", file=sys.stderr)
        return 1

    failures = 0
    for path, image in build_probes(args.engine, dockerfiles).items():
        with open(path, encoding="utf-8") as handle:
            java = java_executable(handle.read())
        version = java_version(args.engine, image, java) if image else None
        if version is None:
            print(f"UNKNOWN: {path}")
            failures += 1
            continue
        status = "ok" if is_fixed(version) else "VULNERABLE"
        print(f"{status}: {'.'.join(map(str, version))} {path}")
        if status != "ok":
            failures += 1

    if failures:
        print(f"{failures} production image(s) ship a JDK vulnerable to CVE-2026-114938 or could "
              "not be checked. Install a fixed JDK build, or see the errors above.",
              file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
