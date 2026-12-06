#!/usr/bin/env bash
set -euo pipefail
guard="$(cd "$(dirname "$0")" && pwd)/release-source-current.sh"
scratch="$(mktemp -d)"
trap 'rm -rf "$scratch"' EXIT
cd "$scratch"
git init -q
git config user.name Test
git config user.email test@example.invalid
mkdir -p app data/requirements
echo v1 > app/source.txt
git add .; git commit -qm base
base="$(git rev-parse HEAD)"
bash "$guard" "$base" HEAD
echo idea > data/requirements/inbox.json
git add .; git commit -qm data
bash "$guard" "$base" HEAD
echo readme > README.md
echo rules > AGENTS.md
mkdir -p docs
echo note > docs/notes.md
git add .; git commit -qm documentation
bash "$guard" "$base" HEAD
echo v2 > app/source.txt
git add .; git commit -qm code
if bash "$guard" "$base" HEAD; then echo "incorrectly accepted changed app source" >&2; exit 1; fi
code_tip="$(git rev-parse HEAD)"
git checkout --detach "$base" -q
mkdir -p data/requirements
echo different > data/requirements/inbox.json
git add .; git commit -qm divergent
if bash "$guard" "$code_tip" HEAD; then echo "incorrectly accepted a divergent branch" >&2; exit 1; fi
