#!/usr/bin/env bash
set -euo pipefail
sdk="${ANDROID_HOME:-$ANDROID_SDK_ROOT}"
apksigner="$(find "$sdk/build-tools" -maxdepth 2 -type f -name apksigner | sort -V | tail -1)"
[[ -n "$apksigner" ]] || { echo "::error::apksigner not found"; exit 1; }
cp app/build/outputs/apk/release/app-release.apk MyDev-release.apk
"$apksigner" verify --verbose --print-certs MyDev-release.apk > "$RUNNER_TEMP/mydev-current-cert.txt"
current="$(grep 'certificate SHA-256 digest:' "$RUNNER_TEMP/mydev-current-cert.txt" | sort)"
[[ -n "$current" ]]
expected='b537d88efcbb9002844b974912d83a4a09e9e677d83826f236cda37be032aa7d'
actual="$(printf '%s\n' "$current" | awk '{print tolower($NF)}')"
[[ "$actual" == "$expected" ]] || { echo "::error::APK certificate does not match the old My Dev release"; exit 1; }
# Only compare against fixed-signature releases; legacy debug assets are not upgrade bases.
previous="$(gh api --paginate "repos/$GH_REPO/releases?per_page=100" --jq '.[] | select(.draft==false) | select(any(.assets[]; .name=="MyDev-release.apk")) | .tag_name' | sed -n '1p')"
if [[ -n "$previous" ]]; then
    tmp="$(mktemp -d)"
    gh release download "$previous" --repo "$GH_REPO" --pattern MyDev-release.apk --dir "$tmp"
    "$apksigner" verify --print-certs "$tmp/MyDev-release.apk" > "$RUNNER_TEMP/mydev-previous-cert.txt"
    old="$(grep 'certificate SHA-256 digest:' "$RUNNER_TEMP/mydev-previous-cert.txt" | sort)"
    [[ -n "$old" && "$old" == "$current" ]] || { echo "::error::APK signer changed; refusing publication"; exit 1; }
fi
