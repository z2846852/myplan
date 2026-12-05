#!/usr/bin/env bash
# Publish an earlier commit only when main has moved by data-only changes.
set -euo pipefail
built="${1:?built revision}"
tip="${2:?main revision}"
git merge-base --is-ancestor "$built" "$tip" &&
    git diff --quiet "$built" "$tip" -- . ':(exclude,top)data/**'
