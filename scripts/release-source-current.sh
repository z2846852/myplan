#!/usr/bin/env bash
# Permit non-build documentation/data changes, matching the APK workflow paths.
set -euo pipefail
built="${1:?built revision}"
tip="${2:?main revision}"
git merge-base --is-ancestor "$built" "$tip" &&
    git diff --quiet "$built" "$tip" -- app vendor scripts ':(top,glob)*.gradle' gradle.properties .github/workflows/build.yml
