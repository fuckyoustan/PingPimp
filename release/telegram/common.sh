#!/usr/bin/env bash

# ======================================================
# TELEGRAM - API Helper
# Mirrors dikafarabian/workbench release/telegram/common.sh:
# one curl call, exponential-backoff retries on transient
# errors, hard fail on non-retryable ones.
# ======================================================

log()  { echo "[post] $*"; }
warn() { echo "::warning::[post] $*"; }
error(){ echo "::error::[post] $*"; exit 1; }

# telegram_api_call <method> <response_file> <label> [curl args...]
# Sets TG_RESPONSE on success.
telegram_api_call() {
    local method="$1" response_file="$2" label="$3"; shift 3
    local err_file http_code curl_err attempt=1 sleep_secs
    err_file="$(mktemp)"

    while [ "$attempt" -le "$TELEGRAM_MAX_RETRIES" ]; do
        http_code=$(curl -s -o "$response_file" -w "%{http_code}" \
            --max-time "$TELEGRAM_API_TIMEOUT" \
            -X POST "${TELEGRAM_API_BASE}/bot${TELEGRAM_BOT_TOKEN}/${method}" \
            "$@" 2>"$err_file") || http_code="000"

        TG_RESPONSE=$(cat "$response_file" 2>/dev/null || echo "")

        if [ "$http_code" = "200" ] && jq -e '.ok == true' <<< "$TG_RESPONSE" > /dev/null 2>&1; then
            rm -f "$err_file"
            return 0
        fi

        curl_err=$(cat "$err_file" 2>/dev/null || echo "")
        case "$http_code" in
            000|429|500|502|503|504)
                warn "${label} failed: HTTP ${http_code} - will retry. ${curl_err}"
                ;;
            *)
                warn "${label} FAILED: HTTP ${http_code} (non-retryable). Response: ${TG_RESPONSE}"
                rm -f "$err_file"
                return 1
                ;;
        esac

        if [ "$attempt" -lt "$TELEGRAM_MAX_RETRIES" ]; then
            sleep_secs=$(( 2 ** attempt ))
            log "Retrying in ${sleep_secs}s..."
            sleep "$sleep_secs"
        fi
        attempt=$(( attempt + 1 ))
    done

    rm -f "$err_file"
    return 1
}
