#!/usr/bin/env bash
# Fetches MCphone host JAR and MCphone Modern UI JAR for a target into platforms/<target>/libs/.
set -euo pipefail

TARGET="${1:?Usage: fetch-deps.sh <target>}"
REPO_ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
LIBS_DIR="${REPO_ROOT}/platforms/${TARGET}/libs"
mkdir -p "$LIBS_DIR"

AUTH_ARGS=()
if [ -n "${GH_TOKEN:-}" ]; then
  AUTH_ARGS=(-H "Authorization: Bearer ${GH_TOKEN}")
fi

download_asset() {
  local repo="$1"
  local regex="$2"
  local label="$3"

  local api_url="https://api.github.com/repos/${repo}/releases/latest"
  local json
  if ! json=$(curl -fsSL -H "Accept: application/vnd.github+json" "${AUTH_ARGS[@]}" "$api_url"); then
    echo "::error::Failed to query latest release of ${repo}" >&2
    return 1
  fi

  local match
  match=$(printf '%s' "$json" | jq -r --arg re "$regex" '
    .assets[]?
    | select(.name | test($re))
    | "\(.name)\t\(.browser_download_url)"
  ' | head -n 1 || true)

  if [ -z "$match" ]; then
    echo "::error::No ${label} asset matching /${regex}/ found in ${repo} latest release" >&2
    return 1
  fi

  local name url
  IFS=$'\t' read -r name url <<< "$match"
  echo "Downloading ${name} from ${repo}..."
  curl -fsSL -L "${AUTH_ARGS[@]}" -o "${LIBS_DIR}/${name}" "$url"
  ls -lh "${LIBS_DIR}/${name}"
}

ESCAPED_TARGET="${TARGET//./\\.}"
MC_VER=$(jq -r --arg t "$TARGET" '.targets[] | select(.id == $t) | .minecraft' "${REPO_ROOT}/targets.json")
LOADER=$(jq -r --arg t "$TARGET" '.targets[] | select(.id == $t) | .loader' "${REPO_ROOT}/targets.json")
MODERNUI_KEY="${MC_VER}-${LOADER}"
ESCAPED_MODERNUI_KEY="${MODERNUI_KEY//./\\.}"

# 1. MCphone host jar
existing_mcphone=$(find "$LIBS_DIR" -maxdepth 1 -type f -name 'mcphone-*.jar' ! -name 'mcphone-modern-ui-*.jar' | head -n 1 || true)
if [ -n "$existing_mcphone" ]; then
  echo "Reusing cached MCphone jar: $existing_mcphone"
else
  download_asset "Beijingdragon233/mcphone_fabric" "^mcphone-[0-9].*-${ESCAPED_TARGET}\\.jar$" "MCphone"
fi

# 2. MCphone Modern UI jar
existing_modernui=$(find "$LIBS_DIR" -maxdepth 1 -type f -name 'mcphone-modern-ui-*.jar' | head -n 1 || true)
if [ -n "$existing_modernui" ]; then
  echo "Reusing cached Modern UI jar: $existing_modernui"
else
  download_asset "Beijingdragon233/mcphone-modern-ui" "^mcphone-modern-ui-${ESCAPED_MODERNUI_KEY}-.*\\.jar$" "MCphone Modern UI"
fi
