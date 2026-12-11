#!/usr/bin/env bash
set -euo pipefail

# Compares the CRD in install.yaml and install-namespaced.yaml against the latest
# released install files, with crdify (the library behind OLM v1's CRD
# upgrade-safety preflight). Fails on any change OLM v1 would reject, unless the
# exact crdify line is accepted for a release that has not shipped yet, and on
# accepted lines that match no finding. See operator/scripts/README.md.
# Exit codes: 0 compatible, 1 unaccepted breaking change or stale accepted line,
# 2 usage or environment error.
SCRIPTS=$(cd "$(dirname "$0")" && pwd)
INSTALL_DIR=$SCRIPTS/../install
CRDIFY=${CRDIFY:-crdify}
CONFIG=$SCRIPTS/crdify-config.yaml

case $# in
    0) ;;
    2) [ "$1" = --install-dir ] || { echo "Usage: [CRDIFY=<crdify binary>] $0 [--install-dir DIR]" >&2; exit 2; }
       INSTALL_DIR=$2 ;;
    *) echo "Usage: [CRDIFY=<crdify binary>] $0 [--install-dir DIR]" >&2; exit 2 ;;
esac

[ -d "$INSTALL_DIR" ] || { echo "Install directory not found: $INSTALL_DIR" >&2; exit 2; }
INSTALL_DIR=$(cd "$INSTALL_DIR" && pwd)
[ -f "$INSTALL_DIR/install.yaml" ] || { echo "Missing $INSTALL_DIR/install.yaml" >&2; exit 2; }
command -v "$CRDIFY" >/dev/null 2>&1 || { echo "crdify not found: $CRDIFY (see operator/scripts/README.md)" >&2; exit 2; }

# latest_version <prefix>: highest X.Y.Z among released <prefix>X.Y.Z.yaml files, empty if none.
# Pre-release names (X.Y.Z-RC1) are ignored: sort -V would rank them above X.Y.Z.
latest_version() {
    local file
    for file in "$INSTALL_DIR/$1"[0-9]*.yaml; do
        [ -e "$file" ] || continue
        basename "$file" .yaml
    done | sed "s/^$1//" | { grep -E '^[0-9]+\.[0-9]+\.[0-9]+$' || true; } | sort -V | tail -n 1
}

# newer <a> <b>: true if version a is higher than version b
newer() {
    [ "$1" != "$2" ] && [ "$(printf '%s\n%s\n' "$1" "$2" | sort -V | tail -n 1)" = "$1" ]
}

CLUSTER=$(latest_version apicurio-registry-operator-)
NAMESPACED=$(latest_version apicurio-registry-operator-namespaced-)
[ -n "$CLUSTER" ] || { echo "No released install file found in $INSTALL_DIR" >&2; exit 2; }
[ -z "$NAMESPACED" ] || [ -f "$INSTALL_DIR/install-namespaced.yaml" ] || {
    echo "Missing $INSTALL_DIR/install-namespaced.yaml" >&2; exit 2; }
# Accepted files are keyed to one baseline, so both comparisons must start from the same release.
[ -z "$NAMESPACED" ] || [ "$NAMESPACED" = "$CLUSTER" ] || {
    echo "Latest released install files differ: apicurio-registry-operator-$CLUSTER.yaml and apicurio-registry-operator-namespaced-$NAMESPACED.yaml" >&2
    exit 2; }

WORK=$(mktemp -d)
trap 'rm -rf "$WORK"' EXIT

# extract_crd <install file> <output>: the file's only CustomResourceDefinition document.
# crdify reads just the first YAML document of a file, so it gets the CRD on its own.
extract_crd() {
    local count
    count=$(awk -v out="$2" '
        /^---/ { flush(); next }
        { doc = doc $0 "\n" }
        /^kind: CustomResourceDefinition[[:space:]]*$/ { crd = 1 }
        function flush() { if (crd) { n++; printf "%s", doc > out }; doc = ""; crd = 0 }
        END { flush(); print n + 0 }' "$1")
    [ "$count" -eq 1 ] || { echo "Expected exactly one CustomResourceDefinition in $1, found $count" >&2; exit 2; }
}

# add_stored_version <baseline CRD> <release file>: a released install file has no status, so crdify's
# stored-version check would see none, while a cluster that ran the release has its storage
# version in status.storedVersions, and OLM v1 rejects a CRD that drops it. The awk reads the
# layout of the generated install files; any other layout is an environment error.
add_stored_version() {
    local storage
    storage=$(awk '
        /^[[:space:]]*#/ { next }
        /^status:/ { status = 1 }
        /^[^ #]/ { versions = 0 }
        /^  [^ -]/ { versions = /^  versions:/ }
        versions && /^  - / { name = ""; stored = 0 }
        versions && /^(  - |    )name:/ { name = $0; sub(/^ *-? *name: */, "", name); sub(/[[:space:]]*$/, "", name) }
        versions && /^(  - |    )storage: true[[:space:]]*$/ { stored = 1 }
        versions && stored && name != "" { n++; found = name; stored = 0 }
        END { if (n != 1 || status) exit 1; print found }' "$1") || {
        echo "Expected no status and one spec.versions entry with storage: true, in the layout of the generated install files, in the CRD of $(basename "$2")" >&2
        exit 2; }
    printf 'status:\n  storedVersions:\n  - %s\n' "$storage" >>"$1"
}

# Accepted breaks live in crd-compat-accepted-<X.Y.Z>.txt, named after the release that
# ships them. They apply while the baseline is older than that release, so a maintenance
# release synced to main keeps them; once X.Y.Z is the baseline, the change has shipped.
for file in "$INSTALL_DIR"/crd-compat-accepted-*.txt; do
    # A broken symlink fails -e; -L lets it reach "Cannot read" instead of being skipped.
    [ -e "$file" ] || [ -L "$file" ] || continue
    version=$(basename "$file" .txt | sed 's/^crd-compat-accepted-//')
    grep -Eq '^[0-9]+\.[0-9]+\.[0-9]+$' <<<"$version" || {
        echo "$(basename "$file"): name must be crd-compat-accepted-X.Y.Z.txt, a release version" >&2; exit 2; }
    if newer "$version" "$CLUSTER"; then
        # A failing cat (directory, broken symlink, no permission) is an environment error.
        cat "$file" >"$WORK/accepted-file" || { echo "Cannot read $file" >&2; exit 2; }
        # The echo ends a file that lacks a final newline, so it cannot join the next file;
        # the blank line it may add is dropped below.
        echo >>"$WORK/accepted-file"
        # One line per finding; drop surrounding whitespace (CRLF too), comments, blank lines.
        sed -e 's/^[[:space:]]*//' -e 's/[[:space:]]*$//' -e '/^#/d' -e '/^$/d' "$WORK/accepted-file" >>"$WORK/accepted"
    else
        echo "Note: $(basename "$file") shipped in $version and is no longer read; it can be deleted."
    fi
done
touch "$WORK/accepted" "$WORK/findings"

# check <baseline file> <new file>: appends crdify's findings to $WORK/findings
check() {
    local rc=0
    echo "Checking CRD compatibility: $(basename "$1") -> $(basename "$2")"
    extract_crd "$1" "$WORK/old.yaml"
    add_stored_version "$WORK/old.yaml" "$1"
    extract_crd "$2" "$WORK/new.yaml"
    "$CRDIFY" --config "$CONFIG" --output plaintext "file://$WORK/old.yaml" "file://$WORK/new.yaml" >"$WORK/raw" 2>"$WORK/err" || rc=$?
    # go-cmp, which renders crdify's diffs, randomly writes a no-break space (U+00A0) after
    # the -/+ markers to keep its output from being parsed. Make it a plain space.
    LC_ALL=C sed $'s/\xc2\xa0/ /g' "$WORK/raw" >"$WORK/out"
    # One line per finding. crdify starts each finding with "- " and a name; go-cmp puts
    # whitespace after the -/+ of a diff line (its root line, the only one at depth 0, never
    # changes, as crdify diffs two schemas), so a diff line never starts a finding. An
    # "unhandled" finding names only the property, with the change as a diff below it; its
    # changed (-/+) lines are joined into the line, and so is any other line that does not
    # start with whitespace, such as the rest of a name with a newline in it. go-cmp's
    # unchanged lines start with whitespace and are left out. README.md says what an accepted
    # line still covers.
    LC_ALL=C awk '
        function emit() { if (head != "") print head diff; head = ""; diff = "" }
        /^- [^[:space:]]/ { emit(); head = $0; next }
        head != "" && /^[^[:space:]]/ { line = $0; gsub(/[[:space:]]+/, " ", line); diff = diff " " line }
        END { emit() }' "$WORK/out" | sed 's/[[:space:]]*$//' >"$WORK/pair"
    # crdify prints its report on stdout and exits 1 when it has findings; its own errors are
    # timestamped log lines on stderr, also with exit 1. Any other exit code, exit 1 without a
    # finding, or a report with no finding in it, is a crdify failure and never a pass.
    if [ "$rc" -gt 1 ] || { [ ! -s "$WORK/pair" ] && { [ "$rc" -eq 1 ] || [ -s "$WORK/out" ]; }; }; then
        echo "crdify failed (exit $rc), or its report has no finding this script recognizes:" >&2
        cat "$WORK/err" "$WORK/out" >&2
        exit 2
    fi
    [ ! -s "$WORK/err" ] || cat "$WORK/err" >&2
    # Full output for context.
    [ ! -s "$WORK/pair" ] || sed 's/^/    /' "$WORK/out"
    cat "$WORK/pair" >>"$WORK/findings"
}

check "$INSTALL_DIR/apicurio-registry-operator-$CLUSTER.yaml" "$INSTALL_DIR/install.yaml"
if [ -n "$NAMESPACED" ]; then
    check "$INSTALL_DIR/apicurio-registry-operator-namespaced-$NAMESPACED.yaml" "$INSTALL_DIR/install-namespaced.yaml"
else
    echo "No released namespaced install file found, skipping install-namespaced.yaml"
fi

# Both install files carry the same CRD, so the same finding is reported once.
blocking=0
stale=0
while IFS= read -r line; do
    # Every finding blocks: crdify-config.yaml sets no validation to Warn, and a finding's
    # severity cannot be read reliably anyway: crdify writes names and values raw (%v) or with
    # Go quoting (%q), and neither escapes " - ERROR - " or " - WARNING - ".
    if grep -Fxq -- "$line" "$WORK/accepted"; then
        echo "  accepted: $line"
    else
        echo "  BLOCKING: $line"
        blocking=$((blocking + 1))
    fi
done < <(sort -u "$WORK/findings")
while IFS= read -r line; do
    if ! grep -Fxq -- "$line" "$WORK/findings"; then
        echo "  STALE accepted line, matches no finding: $line"
        stale=$((stale + 1))
    fi
done < <(sort -u "$WORK/accepted")

if [ "$blocking" -gt 0 ]; then
    cat <<EOF

$blocking finding(s) above would make OLM v1 reject the upgrade from the last release.
Prefer an additive change, or a new CRD version with conversion. If the break is deliberate,
add each BLOCKING line (without the "BLOCKING: " prefix) to
operator/install/crd-compat-accepted-<X.Y.Z>.txt, where X.Y.Z is the release that will ship
it, and document the manual upgrade step for OLM v1 users in the upgrade guide.
EOF
fi
if [ "$stale" -gt 0 ]; then
    cat <<EOF

$stale accepted line(s) match no finding. Remove them, so they cannot accept the same break
again unnoticed.
EOF
fi
[ "$blocking" -eq 0 ] && [ "$stale" -eq 0 ] || exit 1
echo "CRD is compatible with $CLUSTER."
