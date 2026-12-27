#!/usr/bin/env bash

# ======================================================
# TELEGRAM - Post Configuration
# Layout mirrors dikafarabian/workbench release/telegram.
#
# The default endpoint is the public Bot API. PingPimp module ZIPs
# (~25 MB) are far below the 50 MB sendDocument limit, so the
# local bot-api docker server used by workbench is not needed.
# Set TELEGRAM_API_BASE to a local server if that ever changes.
# ======================================================

TELEGRAM_API_BASE="${TELEGRAM_API_BASE:-https://api.telegram.org}"
TELEGRAM_API_TIMEOUT="${TELEGRAM_API_TIMEOUT:-60}"
TELEGRAM_UPLOAD_TIMEOUT="${TELEGRAM_UPLOAD_TIMEOUT:-900}"
TELEGRAM_MAX_RETRIES="${TELEGRAM_MAX_RETRIES:-3}"

TELEGRAM_CHAT_ID="${TELEGRAM_CHAT_ID:-}"
