#!/usr/bin/env bash
set -euo pipefail

CONFIG_OUTPUT_PATH="${REGISTRY_CONFIG_OUTPUT_PATH:-/opt/app-root/src/config.js}"
echo "Generating application config at: ${CONFIG_OUTPUT_PATH}"

REGISTRY_API_URL="${REGISTRY_API_URL:-http://localhost:8080/apis/registry/v3}"

json_escape() {
    local s="$1"
    s="${s//\\/\\\\}"
    s="${s//\"/\\\"}"
    s="${s//$'\n'/\\n}"
    s="${s//$'\r'/\\r}"
    s="${s//$'\t'/\\t}"
    printf '%s' "$s"
}

json_bool() {
    if [ "$1" = "true" ]; then
        printf 'true'
    else
        printf 'false'
    fi
}

join_entries() {
    local indent="$1"
    shift
    local count="$#"
    if [ "$count" -eq 0 ]; then
        printf '{}'
        return
    fi
    printf '{\n'
    local i=0
    local entry
    for entry in "$@"; do
        i=$((i + 1))
        if [ "$i" -lt "$count" ]; then
            printf '%s    %s,\n' "$indent" "$entry"
        else
            printf '%s    %s\n' "$indent" "$entry"
        fi
    done
    printf '%s}' "$indent"
}

add_str() {
    local -n arr="$1"
    local key="$2"
    local val="${3:-}"
    if [ -n "$val" ]; then
        arr+=("\"${key}\": \"$(json_escape "$val")\"")
    fi
}

add_bool() {
    local -n arr="$1"
    local key="$2"
    local val="${3:-}"
    if [ -n "$val" ]; then
        arr+=("\"${key}\": $(json_bool "$val")")
    fi
}

# Configure UI elements
ui_entries=()
add_str ui_entries "contextPath" "${REGISTRY_CONTEXT_PATH:-}"
add_str ui_entries "navPrefixPath" "${REGISTRY_NAV_PREFIX_PATH:-}"
add_str ui_entries "oaiDocsUrl" "${REGISTRY_DOCS_URL:-}"
add_str ui_entries "editorsUrl" "${REGISTRY_EDITORS_URL:-}"

# Configure auth
auth_entries=()
add_str auth_entries "type" "${REGISTRY_AUTH_TYPE:-}"
add_bool auth_entries "rbacEnabled" "${REGISTRY_AUTH_RBAC_ENABLED:-}"
add_bool auth_entries "obacEnabled" "${REGISTRY_AUTH_OBAC_ENABLED:-}"

if [ "${REGISTRY_AUTH_TYPE:-}" = "oidc" ]; then
    oidc_entries=()
    add_str oidc_entries "url" "${REGISTRY_AUTH_URL:-}"
    add_str oidc_entries "redirectUri" "${REGISTRY_AUTH_REDIRECT_URL:-}"
    add_str oidc_entries "clientId" "${REGISTRY_AUTH_CLIENT_ID:-}"
    add_str oidc_entries "scope" "${REGISTRY_AUTH_CLIENT_SCOPES:-}"
    add_str oidc_entries "logoutUrl" "${REGISTRY_AUTH_LOGOUT_URL:-}"
    add_bool oidc_entries "loadUserInfo" "${REGISTRY_AUTH_LOAD_USER_INFO:-}"
    add_str oidc_entries "tokenType" "${REGISTRY_AUTH_TOKEN_TYPE:-}"
    add_str oidc_entries "logTokens" "${REGISTRY_AUTH_LOG_TOKENS:-}"
    add_bool oidc_entries "useNonce" "${REGISTRY_AUTH_USE_NONCE:-}"
    auth_entries+=("\"options\": $(join_entries '        ' "${oidc_entries[@]}")")
fi

# Configure features
feature_entries=()
add_bool feature_entries "readOnly" "${REGISTRY_FEATURE_READ_ONLY:-}"
add_bool feature_entries "breadcrumbs" "${REGISTRY_FEATURE_BREADCRUMBS:-}"
add_bool feature_entries "roleManagement" "${REGISTRY_FEATURE_ROLE_MANAGEMENT:-}"
add_bool feature_entries "settings" "${REGISTRY_FEATURE_SETTINGS:-}"
add_bool feature_entries "agents" "${REGISTRY_FEATURE_AGENTS:-}"
add_bool feature_entries "deleteGroup" "${REGISTRY_DELETE_GROUP_ENABLED:-}"
add_bool feature_entries "deleteArtifact" "${REGISTRY_DELETE_ARTIFACT_ENABLED:-}"
add_bool feature_entries "deleteVersion" "${REGISTRY_DELETE_VERSION_ENABLED:-}"

cat > "${CONFIG_OUTPUT_PATH}" <<EOF

const ApicurioRegistryConfig = {
    "artifacts": {
        "url": "$(json_escape "${REGISTRY_API_URL}")"
    },
    "ui": $(join_entries '    ' "${ui_entries[@]}"),
    "auth": $(join_entries '    ' "${auth_entries[@]}"),
    "features": $(join_entries '    ' "${feature_entries[@]}")
};
EOF

echo "Config successfully written to file."
