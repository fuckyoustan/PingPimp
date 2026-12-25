#!/usr/bin/env bash

# ======================================================
# TELEGRAM - Post Sender (Test / Release)
# Mirrors dikafarabian/workbench release/telegram/post.sh:
#   - skips silently when Telegram secrets are absent
#   - sends the build result to the private chat
#   - build failures are reported as a short text message
#
# Caption layout (the detailed #updateBeta note):
#   #updateBeta / "Test version"        (Release runs swap both)
#   Commit Message: <subject of the pushed commit>
#   Maintainer: @fuckyoustan
#   See commit details <short sha>       (sha links to the commit)
#
# Environment consumed:
#   TELEGRAM_BOT_TOKEN, TELEGRAM_CHAT_ID   (from repo secrets)
#   STAGE_DIR   - directory holding the downloaded APK artifact
#   RUN_MODE    - "Test" | "Release"
#   BUILD_STATUS- apk job result: success | failure | cancelled | skipped
#   VERSION_NAME / VERSION_CODE / CERT_DN  - build metadata
#   REF_NAME / COMMIT_SHA / RUN_URL        - run context
#   COMMIT_TITLE- commit message of the push (first line is used)
#   RELEASE_TAG - set when a GitHub Release was published (e.g. v12.10.0)
#   CHANGELOG   - optional note from workflow_dispatch input
#   GITHUB_SERVER_URL / GITHUB_REPOSITORY
# ======================================================

set -euo pipefail

ROOT_DIR="${ROOT_DIR:-${GITHUB_WORKSPACE:-$(cd "$(dirname "$0")/../.." && pwd)}}"
TELEGRAM_DIR="${ROOT_DIR}/release/telegram"

source "${TELEGRAM_DIR}/config.sh"
source "${TELEGRAM_DIR}/common.sh"

STAGE_DIR="${STAGE_DIR:-${ROOT_DIR}/stage}"
PAYLOAD_FILE="$(mktemp)"
RESPONSE_FILE="$(mktemp)"
STAGING_DIR="$(mktemp -d)"

cleanup() {
    rm -f "$PAYLOAD_FILE" "$RESPONSE_FILE"
    rm -rf "$STAGING_DIR"
}
trap cleanup EXIT

escape_html() {
    sed 's/&/\&amp;/g; s/</\&lt;/g; s/>/\&gt;/g; s/"/\&quot;/g' <<<"$1"
}

html_link() {
    # $1 = url, $2 = text
    if [ -n "${1:-}" ]; then
        printf '<a href="%s">%s</a>' "$(escape_html "$1")" "$(escape_html "${2:-$1}")"
    fi
}

# ------------------------------------------------------
# Guard rails (same philosophy as workbench post.sh)
# ------------------------------------------------------
if [ -z "${TELEGRAM_BOT_TOKEN:-}" ]; then
    warn "Skipping post: TELEGRAM_BOT_TOKEN not set"
    exit 0
fi
if [ -z "${TELEGRAM_CHAT_ID:-}" ]; then
    warn "Skipping post: TELEGRAM_CHAT_ID not set"
    exit 0
fi

RUN_MODE="${RUN_MODE:-Test}"
BUILD_STATUS="${BUILD_STATUS:-success}"
VERSION_NAME="${VERSION_NAME:-unknown}"
VERSION_CODE="${VERSION_CODE:-unknown}"
CERT_DN="${CERT_DN:-unknown}"
REF_NAME="${REF_NAME:-unknown}"
COMMIT_SHA="${COMMIT_SHA:-}"
COMMIT_SHORT="${COMMIT_SHA:0:7}"
COMMIT_TITLE="${COMMIT_TITLE:-}"
RUN_URL="${RUN_URL:-}"
RELEASE_TAG="${RELEASE_TAG:-}"
CHANGELOG="${CHANGELOG:-}"

# First line of the commit message (push events carry the full message).
# Dispatch runs have none: fall back to the checked-out commit, then the sha.
COMMIT_TITLE="${COMMIT_TITLE%%$'\n'*}"
if [ -z "$COMMIT_TITLE" ] && command -v git >/dev/null 2>&1; then
    COMMIT_TITLE="$(git -C "$ROOT_DIR" log -1 --pretty=%s 2>/dev/null || true)"
fi
if [ -z "$COMMIT_TITLE" ]; then
    COMMIT_TITLE="commit ${COMMIT_SHORT}"
fi
COMMIT_URL="${GITHUB_SERVER_URL:-https://github.com}/${GITHUB_REPOSITORY:-}/commit/${COMMIT_SHA}"

# Caption mode: test builds lead with #updateBeta, releases with #updateRelease.
MODE_TAG="#updateBeta"
MODE_LABEL="Test version"
if [ "$RUN_MODE" = "Release" ]; then
    MODE_TAG="#updateRelease"
    MODE_LABEL="Release version"
fi

# ------------------------------------------------------
# Build failure: short text message, no attachment
# ------------------------------------------------------
if [ "$BUILD_STATUS" != "success" ]; then
    {
        printf '%s\n' "$MODE_TAG"
        printf '%s\n' "$MODE_LABEL"
        printf '\n'
        printf 'Commit Message:\n'
        printf '%s\n' "$(escape_html "$COMMIT_TITLE")"
        printf '\n'
        printf 'Maintainer: @fuckyoustan\n'
        printf '\n'
        printf 'Build gagal @ %s - tidak ada APK yang dikirim.\n' "$COMMIT_SHORT"
        printf '\n'
        if [ -n "$COMMIT_SHA" ]; then
            printf 'See commit details %s\n' "$(html_link "$COMMIT_URL" "$COMMIT_SHORT")"
        fi
        if [ -n "$RUN_URL" ]; then
            printf '%s\n' "$(html_link "$RUN_URL" "Workflow run")"
        fi
    } > "$PAYLOAD_FILE"

    log "Sending failure notice..."
    telegram_api_call "sendMessage" "$RESPONSE_FILE" "Failure notice" \
        -F "chat_id=${TELEGRAM_CHAT_ID}" \
        -F "text=<${PAYLOAD_FILE}" \
        -F "parse_mode=HTML" \
        || error "Telegram failure notice could not be delivered"
    log "Sent (failure notice)."
    exit 0
fi

# ------------------------------------------------------
# Success: locate the release APK in the staged artifact
# ------------------------------------------------------
APK="$(find "$STAGE_DIR" -type f -name 'app-release.apk' -print -quit || true)"
if [ -z "$APK" ] || [ ! -f "$APK" ]; then
    warn "Skipping post: no app-release.apk under ${STAGE_DIR}"
    exit 0
fi

MODULE="${APK%/*}/pingtweakd-${VERSION_NAME}.zip"
[ -f "$MODULE" ] || error "No matching module for ${APK}"
SIZE_MB="$(awk -v b="$(stat -c %s "$APK")" 'BEGIN{printf "%.1f", b/1048576}')"

# Ship with a meaningful filename (chat download name).
MODE_LC="$(echo "$RUN_MODE" | tr '[:upper:]' '[:lower:]')"
OUT_APK="${STAGING_DIR}/PingPimp-${VERSION_NAME}-${MODE_LC}.apk"
cp "$APK" "$OUT_APK"

# ------------------------------------------------------
# Caption
# ------------------------------------------------------
{
    printf '%s\n' "$MODE_TAG"
    printf '%s\n' "$MODE_LABEL"
    printf '\n'
    printf 'Commit Message:\n'
    printf '%s\n' "$(escape_html "$COMMIT_TITLE")"
    printf '\n'
    printf 'Maintainer: @fuckyoustan\n'
    printf '\n'
    if [ -n "$COMMIT_SHA" ]; then
        printf 'See commit details %s\n' "$(html_link "$COMMIT_URL" "$COMMIT_SHORT")"
    fi
    if [ -n "$RELEASE_TAG" ]; then
        printf '\nRelease: %s\n' "$(html_link \
            "${GITHUB_SERVER_URL:-https://github.com}/${GITHUB_REPOSITORY:-}/releases/tag/${RELEASE_TAG}" \
            "${RELEASE_TAG}")"
    fi
    if [ -n "$CHANGELOG" ]; then
        printf '\nChangelog:\n%s\n' "$(escape_html "$CHANGELOG")"
    fi
} > "$PAYLOAD_FILE"

log "Sending ${RUN_MODE} build (${OUT_APK##*/}, ${SIZE_MB} MB)..."
TELEGRAM_API_TIMEOUT="$TELEGRAM_UPLOAD_TIMEOUT" \
    telegram_api_call "sendDocument" "$RESPONSE_FILE" "${RUN_MODE} post" \
    -F "chat_id=${TELEGRAM_CHAT_ID}" \
    -F "document=@${OUT_APK}" \
    -F "caption=<${PAYLOAD_FILE}" \
    -F "parse_mode=HTML" \
    || error "Telegram post could not be delivered"

MESSAGE_ID="$(jq -r '.result.message_id // empty' <<< "${TG_RESPONSE:-}")"
log "Sent (${RUN_MODE}, message_id=${MESSAGE_ID})"
TELEGRAM_API_TIMEOUT="$TELEGRAM_UPLOAD_TIMEOUT" \
    telegram_api_call "sendDocument" "$RESPONSE_FILE" "${RUN_MODE} module" \
    -F "chat_id=${TELEGRAM_CHAT_ID}" \
    -F "document=@${MODULE}" \
    -F "caption=Magisk module for ${OUT_APK##*/} (${COMMIT_SHORT})" \
    || error "Magisk module could not be delivered"
