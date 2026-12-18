#!/usr/bin/env python3
"""Fail if a production container image does not offer post-quantum hybrid TLS key exchange.

Registry implements no RSA/ECC itself: its TLS key exchange is whatever the runtime
that its images ship negotiates. Since OpenJDK 25.0.5 (JEP 527) the JVM offers the
hybrid ML-KEM group X25519MLKEM768 by default, and the UBI 10 system crypto
policy does the same for OpenSSL 3.5 (used by the UI's nginx). This check keeps
an image change from silently dropping back to quantum-vulnerable key exchange
(see issue #11597).

The images install their JDK and nginx with dnf into a ubi-micro root file system,
so the check inspects that root file system (see image_rootfs.py): it runs the
shipped JVM, and reads the shipped OpenSSL crypto policy.

Usage: check_base_image_pqc.py [--engine docker|podman]
Run from the repository root.
"""

import argparse
import os
import subprocess
import sys
import tempfile

from image_rootfs import (JAVA_DOCKERFILE_GLOBS, OPENSSL_DOCKERFILE_GLOBS, build_probes,
                          find_dockerfiles, java_executable)

HYBRID_GROUP = "X25519MLKEM768"

CRYPTO_POLICY_FILE = "/etc/crypto-policies/back-ends/opensslcnf.config"

_PRINT_GROUPS_JAVA = """\
public class PrintGroups {
    public static void main(String[] args) throws Exception {
        String[] groups = javax.net.ssl.SSLContext.getDefault().getDefaultSSLParameters().getNamedGroups();
        System.out.println(String.join(",", groups == null ? new String[0] : groups));
    }
}
"""


def jvm_groups(engine, image, source_dir, java="java", run=subprocess.run):
    """Return the JVM's default TLS named groups in `image`, or None after printing why."""
    result = run(
        [engine, "run", "--rm", "-v", f"{source_dir}:/pqc:ro,z",
         "--entrypoint", java, image, "/pqc/PrintGroups.java"],
        capture_output=True, text=True, check=False)
    if result.returncode != 0:
        print(f"ERROR: `{engine} run` failed for {image} (exit {result.returncode}):\n"
              f"{((result.stderr or '') + (result.stdout or '')).strip()}", file=sys.stderr)
        return None
    lines = (result.stdout or "").strip().splitlines()
    return lines[-1].split(",") if lines else []


def openssl_policy_groups(engine, image, run=subprocess.run):
    """Return the groups the system crypto policy enables for OpenSSL in `image`, or None."""
    result = run(
        [engine, "run", "--rm", "--entrypoint", "cat", image, CRYPTO_POLICY_FILE],
        capture_output=True, text=True, check=False)
    if result.returncode != 0:
        print(f"ERROR: could not read {CRYPTO_POLICY_FILE} in {image} (exit {result.returncode}):\n"
              f"{((result.stderr or '') + (result.stdout or '')).strip()}", file=sys.stderr)
        return None
    return parse_policy_groups(result.stdout or "")


def parse_policy_groups(policy_text):
    """Parse the Groups line of an OpenSSL crypto-policy back end, dropping '?' and '*' markers."""
    for line in policy_text.splitlines():
        key, sep, value = line.partition("=")
        if sep and key.strip() == "Groups":
            return [g.strip().lstrip("?*") for g in value.replace("/", ":").split(":") if g.strip()]
    return []


def offers_hybrid(groups):
    return groups is not None and HYBRID_GROUP in groups


def main():
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--engine", default="docker")
    args = parser.parse_args()

    java_dockerfiles = find_dockerfiles(JAVA_DOCKERFILE_GLOBS)
    openssl_dockerfiles = find_dockerfiles(OPENSSL_DOCKERFILE_GLOBS)
    if not java_dockerfiles or not openssl_dockerfiles:
        print("No production Dockerfiles found; check the Dockerfile globs.", file=sys.stderr)
        return 1
    probes = build_probes(args.engine, java_dockerfiles + openssl_dockerfiles)

    checks = []
    with tempfile.TemporaryDirectory() as source_dir:
        with open(os.path.join(source_dir, "PrintGroups.java"), "w", encoding="utf-8") as handle:
            handle.write(_PRINT_GROUPS_JAVA)
        os.chmod(source_dir, 0o755)
        for path in java_dockerfiles:
            with open(path, encoding="utf-8") as handle:
                java = java_executable(handle.read())
            image = probes[path]
            checks.append((path, jvm_groups(args.engine, image, source_dir, java) if image else None))
    for path in openssl_dockerfiles:
        image = probes[path]
        checks.append((path, openssl_policy_groups(args.engine, image) if image else None))

    failures = 0
    for path, groups in checks:
        status = "ok" if offers_hybrid(groups) else "MISSING"
        print(f"{status}: {path} groups={','.join(groups or [])}")
        if status != "ok":
            failures += 1

    if failures:
        print(f"{failures} production image(s) do not offer {HYBRID_GROUP} TLS key exchange. "
              "Ship a JDK 25.0.5+/27+ (JEP 527), or OpenSSL 3.5+ with a crypto policy "
              "enabling ML-KEM hybrids.", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
