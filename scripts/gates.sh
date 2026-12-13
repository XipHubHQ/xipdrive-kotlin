#!/bin/sh
# The repository's gate, run before every push and by CI on each pull request: the SDK as
# openapi.json generates it, failing on any drift, then compiled with its specs and quickstart,
# packed with its sources and Javadoc, and found to follow no redirect. scripts/test.sh runs the
# specs. It takes openapi-generator, jq and Maven from the PATH.
set -eu
cd "$(dirname "$0")/.."
# The scan for keys before each push, .githooks/pre-push, is turned on in each clone that runs the gate.
if git rev-parse --is-inside-work-tree >/dev/null 2>&1; then git config core.hooksPath .githooks || true; fi

sh scripts/generate.sh

# What the generator writes, by the list it wrote now and the one the commit holds: a generated file
# that differs from the commit, is new to it or is gone from it fails the gate.
generated=$({
  cat .openapi-generator/FILES
  git show HEAD:./.openapi-generator/FILES 2>/dev/null || true
} | grep -E '^src/main/kotlin/([A-Za-z0-9_]+/)*[A-Za-z0-9_]+\.kt$' | sort -u)
changed=$(git status --porcelain --untracked-files=all -- \
  src/main/kotlin/com/xiphub/xipdrive/sdk/kotlin/ApiVersion.kt .openapi-generator $generated)
if [ -n "$changed" ]; then
  echo "The SDK differs from what openapi.json generates: run scripts/generate.sh and commit it." >&2
  echo "$changed" >&2
  exit 1
fi

mvn --batch-mode --no-transfer-progress -DskipTests verify

if grep -rnE 'follow(Ssl)?Redirects\(true\)' src/main/kotlin; then
  echo "a client is set to follow a redirect, which could take the key elsewhere." >&2
  exit 1
fi
echo "Gates: GREEN"
