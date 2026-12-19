# Catalog release automation

`catalog-channels.sh` is used by `make catalog-build` on a temporary template
before variable substitution. It derives the active development minor channel
from `CHANNEL` (the Maven version), retaining released history in older channels.
Changing `main` from `3.3.x` to `3.4.0-SNAPSHOT` therefore needs no catalog edit.
The development bundle belongs to `3.x` and `3.4.x`; `3.3.x` retains only releases.
The first entry in a new minor channel keeps a `replaces` edge to the preceding
release in `3.x`, without adding that older release to the new channel. OLM v1
requires this destination-channel edge when switching from an installed older
version on `3.x` to the new minor. The OpenShift release workflow likewise retains
the submitted CSV's predecessor when creating a new minor channel.

`make release-catalog-template-update` also uses the script to record a release.
`PREVIOUS_PACKAGE_VERSION` identifies the release, while `VERSION` identifies the
next development version. These can belong to different minors. Repeating the
update does not duplicate a release or create a self-replacing channel entry.

For OpenShift, `published-bundle.sh VERSION` waits for the exact version tag in
`quay.io/community-operator-pipeline-prod/apicurio-registry-3` and returns its
immutable digest reference. The release workflow refreshes upstream catalog
history after waiting and renders from that pipeline-built image. It never
substitutes the upstream Apicurio bundle if publication is delayed. The wait is
bounded to 30 attempts, 30 seconds apart, with a 20-second timeout per request;
on exhaustion the catalog step reports failure through the existing workflow
warning, while post-release processing continues. A pipeline failure or delayed
publication beyond this window still requires a retry once the bundle exists.

Run the offline regression tests with Python 3, jq, and Mike Farah yq:

```sh
python3 -m unittest discover -s operator/scripts -p 'test_catalog_automation.py' -v
```

These tests also run in Verify's required Lint and Validate job.

# CRD compatibility check

`crd-compat.sh` compares the `ApicurioRegistry3` CRD in `operator/install/install.yaml` and `install-namespaced.yaml` with the latest released install files in the same directory (the highest `apicurio-registry-operator-X.Y.Z.yaml` and `apicurio-registry-operator-namespaced-X.Y.Z.yaml`). It uses [crdify](https://github.com/kubernetes-sigs/crdify), the library behind OLM v1's CRD upgrade-safety preflight since operator-controller 1.4.0, and fails on any change that the OLM v1 version CI runs, 1.3.0, would reject on upgrade, such as removing a field, changing a type, or changing a description. Adding an enum value passes, because 1.3.0 accepts it. The version is `OLM_V1_VERSION` in the operator workflows, and the header of `crdify-config.yaml` says what to review when it changes. Which changes fail is set in `crdify-config.yaml`, with the reasons in its comments.

To run it locally, install the crdify version that `.github/workflows/operator.yaml` pins in `CRDIFY_VERSION`, then run the script:

```sh
go install sigs.k8s.io/crdify@<CRDIFY_VERSION>
bash operator/scripts/crd-compat.sh
```

The crdify binary is taken from `CRDIFY` (default `crdify` on the `PATH`). Exit code 0 means compatible, 1 means a breaking change or a stale accepted line, 2 means a usage or environment problem.

When a breaking change is deliberate (for example removing deprecated fields at a minor-version boundary), add each line reported as `BLOCKING:` to `operator/install/crd-compat-accepted-X.Y.Z.txt`, where `X.Y.Z` is the release that will ship the change. Write one line per finding, without the `BLOCKING: ` prefix; `#` starts a comment. Document the manual upgrade step for OLM v1 users in the upgrade guide in the same PR. The script reads the file while the baseline is older than `X.Y.Z`, so a maintenance release synced to `main` does not undo the acceptance. Once `X.Y.Z` is released, the file is no longer read, and the script prints a note that it can be deleted. An accepted line that matches no finding fails the check as stale.

The script compares only the `CustomResourceDefinition` document of each install file and fails if a file does not contain exactly one. A crdify "unhandled" finding names the property and puts the change in a diff below it. The script prints crdify's full output whenever it reports findings, and joins the changed (`-`/`+`) lines of the diff into the finding line, so accepting that line accepts that change and not a different one to the same property. The diff does not say where in the property the change sits, so the same change at another nested level of that property produces the same line. One exception: for an enum, crdify reports removed values and then stops, so accepting an "allowed enum values removed" line also hides values added to the same enum later. Check such an enum by hand before the release.

A released install file has no `status`, but a cluster that ran the release has the CRD's storage version in `status.storedVersions`, and OLM v1 rejects an upgrade whose CRD drops that version. The script therefore adds that status to the released CRD before calling crdify, and fails if the released CRD does not have exactly one version with `storage: true`, already has a status, or is not in the layout of the generated install files. It adds only the storage version of the last release. A cluster that ran an older release with another storage version may still list that one too, so a change of storage version needs a manual check against older releases.

Every crdify finding blocks until it is accepted. `crdify-config.yaml` sets no validation to `Warn`, so crdify reports no warnings, and the script does not read a severity from crdify's lines, because crdify writes names and values raw or with Go quoting, and neither escapes ` - ERROR - ` or ` - WARNING - `.

The check runs as the "Check CRD compatibility" step of the operator workflow's Build Operator job, which also runs the tests that use the real crdify. Verify's Lint and Validate job runs the other tests: the stub-crdify tests, and two tests that read the operator workflows and `crdify-config.yaml` with [mikefarah yq](https://github.com/mikefarah/yq) v4 (the `yq` on `PATH`, or `YQ`). To run all of them locally:

```sh
CRDIFY_REAL=$(command -v crdify) python3 -m unittest discover -s operator/scripts -p 'test_crd_compat.py' -v
```
