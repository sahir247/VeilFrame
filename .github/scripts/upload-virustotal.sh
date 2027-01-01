#!/usr/bin/env bash
set -euo pipefail

if [[ $# -ne 1 ]]; then
  echo "Usage: $0 <path-to-apk>" >&2
  exit 2
fi

APK_PATH="$1"
API_KEY="${VIRUSTOTAL_API_KEY:-}"

if [[ -z "$API_KEY" ]]; then
  echo "::notice::VIRUSTOTAL_API_KEY secret is not set; skipping VirusTotal upload."
  exit 0
fi

if [[ ! "$API_KEY" =~ ^[A-Za-z0-9_-]+$ ]]; then
  echo "::error::VIRUSTOTAL_API_KEY contains unexpected characters." >&2
  exit 1
fi

if [[ ! -f "$APK_PATH" ]]; then
  echo "::error::File not found for VirusTotal upload: ${APK_PATH}" >&2
  exit 1
fi

SIZE="$(stat -c%s "$APK_PATH")"
MAX_BYTES=681574400       # 650 MiB VirusTotal API v3 hard cap
LARGE_THRESHOLD=33554432  # 32 MiB direct upload limit

if (( SIZE <= 0 )); then
  echo "::error::File is empty: ${APK_PATH}" >&2
  exit 1
fi

if (( SIZE > MAX_BYTES )); then
  echo "::warning::Skipping VirusTotal upload: file is ${SIZE} bytes (> 650 MiB API limit)."
  exit 0
fi

SHA256="$(sha256sum "$APK_PATH" | awk '{print $1}')"
GUI_URL="https://www.virustotal.com/gui/file/${SHA256}"

TMP_DIR="$(mktemp -d)"
trap 'rm -rf "$TMP_DIR"' EXIT

CHECK_BODY="${TMP_DIR}/check.json"
CHECK_CODE="$(
  printf 'header = "x-apikey: %s"\nheader = "accept: application/json"\n' "$API_KEY" \
    | curl -sS -K - --max-time 30 -o "$CHECK_BODY" -w '%{http_code}' \
        "https://www.virustotal.com/api/v3/files/${SHA256}"
)"

if [[ "$CHECK_CODE" == "200" ]]; then
  echo "VirusTotal already has analysis for ${SHA256}: ${GUI_URL}"
  if [[ -n "${GITHUB_STEP_SUMMARY:-}" ]]; then
    {
      echo "### VirusTotal"
      echo "Already indexed for SHA-256 \`${SHA256}\`: [View report](${GUI_URL})"
    } >> "$GITHUB_STEP_SUMMARY"
  fi
  exit 0
fi

if [[ "$CHECK_CODE" != "404" ]]; then
  ERR_MSG="$(jq -r '.error.message // empty' "$CHECK_BODY" 2>/dev/null || true)"
  echo "::warning::VirusTotal lookup returned HTTP ${CHECK_CODE}${ERR_MSG:+: ${ERR_MSG}}"
  exit 1
fi

UPLOAD_URL="https://www.virustotal.com/api/v3/files"
if (( SIZE > LARGE_THRESHOLD )); then
  URL_BODY="${TMP_DIR}/upload_url.json"
  URL_CODE="$(
    printf 'header = "x-apikey: %s"\nheader = "accept: application/json"\n' "$API_KEY" \
      | curl -sS -K - --max-time 30 -o "$URL_BODY" -w '%{http_code}' \
          "https://www.virustotal.com/api/v3/files/upload_url"
  )"
  if [[ "$URL_CODE" != "200" ]]; then
    ERR_MSG="$(jq -r '.error.message // empty' "$URL_BODY" 2>/dev/null || true)"
    echo "::warning::VirusTotal upload_url request failed (HTTP ${URL_CODE}${ERR_MSG:+: ${ERR_MSG}})."
    exit 1
  fi
  UPLOAD_URL="$(jq -r '.data // empty' "$URL_BODY")"
  if [[ ! "$UPLOAD_URL" =~ ^https://([a-z0-9-]+\.)?virustotal\.com/ ]]; then
    echo "::error::Unexpected VirusTotal upload URL host returned by API." >&2
    exit 1
  fi
fi

UPLOAD_BODY="${TMP_DIR}/upload.json"
UPLOAD_CODE="$(
  printf 'header = "x-apikey: %s"\nheader = "accept: application/json"\n' "$API_KEY" \
    | curl -sS -K - --max-time 600 -o "$UPLOAD_BODY" -w '%{http_code}' \
        -X POST \
        -F "file=@${APK_PATH}" \
        "$UPLOAD_URL"
)"

if [[ "$UPLOAD_CODE" != "200" ]]; then
  ERR_MSG="$(jq -r '.error.message // empty' "$UPLOAD_BODY" 2>/dev/null || true)"
  echo "::warning::VirusTotal upload failed (HTTP ${UPLOAD_CODE}${ERR_MSG:+: ${ERR_MSG}})."
  exit 1
fi

ANALYSIS_ID="$(jq -r '.data.id // empty' "$UPLOAD_BODY")"
echo "Uploaded ${APK_PATH} (${SIZE} bytes, SHA-256 ${SHA256}) to VirusTotal (analysis id: ${ANALYSIS_ID:-unknown})."
echo "Report URL (populates once scanning completes): ${GUI_URL}"

if [[ -n "${GITHUB_STEP_SUMMARY:-}" ]]; then
  {
    echo "### VirusTotal"
    echo "Uploaded \`$(basename "$APK_PATH")\` (\`${SHA256}\`)."
    echo "Analysis ID: \`${ANALYSIS_ID:-unknown}\`"
    echo "Report URL (available once engines finish scanning): [View report](${GUI_URL})"
  } >> "$GITHUB_STEP_SUMMARY"
fi
