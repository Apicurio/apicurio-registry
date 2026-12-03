#!/usr/bin/env python3
"""Fail if a production container image does not offer post-quantum hybrid TLS key exchange.

Registry implements no RSA/ECC itself: its TLS key exchange is whatever the base
image's runtime negotiates. Since OpenJDK 25.0.5 (JEP 527) the JVM offers the
hybrid ML-KEM group X25519MLKEM768 by default, and the UBI 10 system crypto
policy does the same for OpenSSL 3.5 (used by the UI's nginx). This check keeps
a base image change from silently dropping back to quantum-vulnerable key
exchange (see issue #11597).

Usage: check_base_image_pqc.py [--engine docker|podman]
Run from the repository root.
"""

import argparse
import glob
import os
import subprocess
import sys
import tempfile

from check_base_image_jdk import DOCKERFILE_GLOBS, find_jdk_images

HYBRID_GROUP = "X25519MLKEM768"

# Production images whose TLS is provided by the system OpenSSL rather than a JVM.
OPENSSL_DOCKERFILE_GLOBS = [
    "ui/Dockerfile",
]
CRYPTO_POLICY_FILE = "/etc/crypto-policies/back-ends/opensslcnf.config"

_PRINT_GROUPS_JAVA = """\
public class PrintGroups {
    public static void main(String[] args) throws Exception {
        String[] groups = javax.net.ssl.SSLContext.getDefault().getDefaultSSLParameters().getNamedGroups();
        System.out.println(String.join(",", groups == null ? new String[0] : groups));
    }
}
"""


def find_from_images(dockerfile_text):
    """Return every image referenced by a FROM line (last stage last)."""
    images = []
    for line in dockerfile_text.splitlines():
        parts = line.split()
        if len(parts) >= 2 and parts[0].upper() == "FROM":
            args = [p for p in parts[1:] if not p.startswith("--")]
            if args:
                images.append(args[0])
    return images


def jvm_groups(engine, image, source_dir, run=subprocess.run):
    """Return the JVM's default TLS named groups in `image`, or None after printing why."""
    result = run(
        [engine, "run", "--rm", "--pull=always", "-v", f"{source_dir}:/pqc:ro,z",
         "--entrypoint", "java", image, "/pqc/PrintGroups.java"],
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
        [engine, "run", "--rm", "--pull=always", "--entrypoint", "cat", image, CRYPTO_POLICY_FILE],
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


def _images(globs, finder):
    images = {}
    for pattern in globs:
        for path in sorted(glob.glob(pattern)):
            with open(path, encoding="utf-8") as handle:
                for image in finder(handle.read()):
                    images.setdefault(image, []).append(path)
    return images


def main():
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--engine", default="docker")
    args = parser.parse_args()

    jdk_images = _images(DOCKERFILE_GLOBS, find_jdk_images)
    # The final stage is the one that ships.
    openssl_images = _images(OPENSSL_DOCKERFILE_GLOBS, lambda text: find_from_images(text)[-1:])
    if not jdk_images or not openssl_images:
        print("No base images found; check the Dockerfile globs.", file=sys.stderr)
        return 1

    failures = 0
    with tempfile.TemporaryDirectory() as source_dir:
        with open(os.path.join(source_dir, "PrintGroups.java"), "w", encoding="utf-8") as handle:
            handle.write(_PRINT_GROUPS_JAVA)
        os.chmod(source_dir, 0o755)
        checks = [(image, paths, jvm_groups(args.engine, image, source_dir))
                  for image, paths in sorted(jdk_images.items())]
    checks += [(image, paths, openssl_policy_groups(args.engine, image))
               for image, paths in sorted(openssl_images.items())]

    for image, paths, groups in checks:
        status = "ok" if offers_hybrid(groups) else "MISSING"
        print(f"{status}: {image} ({', '.join(paths)}) groups={','.join(groups or [])}")
        if status != "ok":
            failures += 1

    if failures:
        print(f"{failures} production image(s) do not offer {HYBRID_GROUP} TLS key exchange. "
              "Use a base image whose JDK is 25.0.5+/27+ (JEP 527) or whose OpenSSL is 3.5+ "
              "with a crypto policy enabling ML-KEM hybrids.", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
