#!/bin/sh
# The SDK's specs, which stand in for the API on this machine and call no one else, run in CI and
# before each release. Every variable shaped like a credential is taken from the environment before
# a spec runs, and a spec holds that none is left.
set -eu
cd "$(dirname "$0")/.."

for name in $(env | sed -n 's/^\([A-Za-z_][A-Za-z0-9_]*\)=.*/\1/p'); do
  case $(printf '%s' "$name" | tr '[:lower:]' '[:upper:]') in
    XIPDRIVE_* | *TOKEN* | *SECRET* | *PASSWORD* | *CREDENTIAL* | *AUTH* | *APIKEY* | *API_KEY* | *_KEY | *_KEYS | *COOKIE* | *PRIVATE*)
      unset "$name"
      ;;
  esac
done

mvn --batch-mode --no-transfer-progress test
