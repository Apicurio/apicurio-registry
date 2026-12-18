#!/usr/bin/env python3
"""Fail if a production container base image ships a JDK vulnerable to CVE-2026-114938.

CVE-2026-114938 ("Java4Shell") is a memory corruption bug in the HotSpot Base64
intrinsic. It was fixed in the out-of-band OpenJDK builds 17.0.21.1, 21.0.13.1
and 25.0.5.1 (see https://quarkus.io/blog/java4shell/). The registry images rely
on the base image for that fix rather than on the -XX:-UseBASE64Intrinsics
workaround, so this check keeps a base image downgrade, or a forgotten pin on a
path Renovate ignores, from silently reintroducing the vulnerable JDK.

Usage: check_base_image_jdk.py [--engine docker|podman]
Run from the repository root.
"""

import argparse
import glob
import re
import subprocess
import sys

# Production Dockerfiles whose images we publish. Examples and perf harnesses are
# deliberately excluded: they are not shipped.
DOCKERFILE_GLOBS = [
    "distro/docker/src/main/docker/Dockerfile*",
    "mcp/src/main/docker/Dockerfile*",
    "operator/controller/src/main/docker/Dockerfile*",
    "support-chat/src/main/docker/Dockerfile*",
    "console-plugin/Dockerfile*",
]

# First fixed build per JDK feature release.
MINIMUM_FIXED = {
    17: (17, 0, 21, 1),
    21: (21, 0, 13, 1),
    25: (25, 0, 5, 1),
}

_FROM_RE = re.compile(r"^\s*FROM\s+(?:--\S+\s+)*(\S+)", re.IGNORECASE)
_VERSION_RE = re.compile(r'version "([0-9][0-9.]*)"')


def find_jdk_images(dockerfile_text):
    """Return the OpenJDK base images referenced by FROM lines in a Dockerfile."""
    images = []
    for line in dockerfile_text.splitlines():
        match = _FROM_RE.match(line)
        if match and "openjdk" in match.group(1):
            images.append(match.group(1))
    return images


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


def java_version(engine, image, run=subprocess.run):
    """Return the JDK version in `image`, or None after printing why it could not be read.

    The engine's own output is printed on failure so CI shows whether a pull failed
    because of a bad digest, registry connectivity or authentication.
    """
    result = run(
        [engine, "run", "--rm", "--pull=always", "--entrypoint", "java", image, "-version"],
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

    images = {}
    for pattern in DOCKERFILE_GLOBS:
        for path in sorted(glob.glob(pattern)):
            with open(path, encoding="utf-8") as handle:
                for image in find_jdk_images(handle.read()):
                    images.setdefault(image, []).append(path)

    if not images:
        print("No OpenJDK base images found; check DOCKERFILE_GLOBS.", file=sys.stderr)
        return 1

    failures = 0
    for image, paths in sorted(images.items()):
        version = java_version(args.engine, image)
        if version is None:
            print(f"UNKNOWN: {image} ({', '.join(paths)})")
            failures += 1
            continue
        status = "ok" if is_fixed(version) else "VULNERABLE"
        print(f"{status}: {'.'.join(map(str, version))} {image} ({', '.join(paths)})")
        if status != "ok":
            failures += 1

    if failures:
        print(f"{failures} base image(s) are vulnerable to CVE-2026-114938 or could not be "
              "checked. Update the pinned digest to a fixed build, or see the errors above.",
              file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
