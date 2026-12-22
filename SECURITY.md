# Security Policy

## Reporting a Vulnerability

Security is important to us. Security vulnerabilities or suspected security vulnerabilities
should be reported to the Apicurio Registry maintainers **privately**, so we can fix them
before they are disclosed publicly and minimize the risk to current users.

**Please do not open public GitHub issues for security vulnerabilities.**

There are two private reporting channels:

1. **Preferred — GitHub Private Vulnerability Reporting.** On the
   [Security tab](https://github.com/Apicurio/apicurio-registry/security/advisories), click
   **"Report a vulnerability."** This opens a private advisory visible only to the
   maintainers and you, and keeps the whole coordination — investigation, fix, CVE, and the
   published advisory — in one place.
2. **Alternative — email.** If you prefer email or don't have a GitHub account, write to
   [cncf-apicurio-registry-security@lists.cncf.io](mailto:cncf-apicurio-registry-security@lists.cncf.io)
   with the details.

Please include as much detail as you can — affected version(s), configuration, and a
minimal reproducer if possible. We follow coordinated disclosure, will keep you updated as
we investigate, and are glad to credit you unless you'd prefer otherwise.

For non-security issues, please use
[GitHub issues](https://github.com/Apicurio/apicurio-registry/issues) instead.

## Supported Versions

| Version | Supported |
|---|---|
| 3.3 (LTS) | Yes, until six months after the next LTS version (3.7) is released |
| Latest minor version (non-LTS) | Yes, until the next minor version is released |
| 3.2 and earlier | No. Upgrade to 3.3, the current LTS version |

Depending on the severity of the vulnerability, the project provides the fix as a patch release
of the supported versions or in the next minor release. See the
[versioning and support policy](docs/modules/ROOT/pages/getting-started/assembly-versioning-support-policy.adoc)
for details.

## Published Security Advisories

Published security advisories are available on the
[GitHub Security Advisories page](https://github.com/Apicurio/apicurio-registry/security/advisories).
