#!/usr/bin/env bash
set -euo pipefail

INDEXHTML_PATH="${REGISTRY_INDEXHTML_PATH:-/opt/app-root/src/index.html}"
echo "Updating base href in index.html file at: ${INDEXHTML_PATH}"

CONTEXT_PATH="${REGISTRY_CONTEXT_PATH:-/}"

if [ ! -f "${INDEXHTML_PATH}" ]; then
    echo "Error reading index.html: ${INDEXHTML_PATH} not found" >&2
    exit 1
fi

shopt -s nocasematch
tmp_file=$(mktemp)
trap 'rm -f "${tmp_file}"' EXIT

pattern='(.*)<base[[:space:]]+href="[^"]*"([^>]*)>(.*)'
replaced=false
while IFS= read -r line || [ -n "${line}" ]; do
    if [ "${replaced}" = false ] && [[ "${line}" =~ $pattern ]]; then
        printf '%s<base href="%s"%s>%s\n' \
            "${BASH_REMATCH[1]}" "${CONTEXT_PATH}" "${BASH_REMATCH[2]}" "${BASH_REMATCH[3]}"
        replaced=true
    else
        printf '%s\n' "${line}"
    fi
done < "${INDEXHTML_PATH}" > "${tmp_file}"

cat "${tmp_file}" > "${INDEXHTML_PATH}"
echo "Successfully updated the base href value."
