#!/usr/bin/env bash
set -euo pipefail
umask 077
key="$RUNNER_TEMP/mydev-signing.p12"
[[ -n "${SECRET_KEY:-}" && -n "${SECRET_PASSWORD:-}" ]] || { echo "::error::Configure MYDEV_KEYSTORE_B64 and MYDEV_KEY_PASSWORD"; exit 1; }
printf '%s' "$SECRET_KEY" | base64 --decode > "$key"
keytool -list -keystore "$key" -storetype PKCS12 -storepass:env SECRET_PASSWORD -alias mydev >/dev/null
printf 'DEV_KEYSTORE=%s\nDEV_KEY_PASSWORD=%s\n' "$key" "$SECRET_PASSWORD" >> "$GITHUB_ENV"
