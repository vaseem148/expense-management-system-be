#!/usr/bin/env bash
# What GitHub runs, on your computer: the format, a compiler for which every warning is an error, all tests, and the contract.
#
#   bash scripts/check.sh
#
# It needs a JDK 25. The tests start a PostgreSQL of their own, unless TEST_DATABASE_URL names one whose user may create databases.
set -euo pipefail
cd "$(dirname "$0")/.."

./gradlew spotlessCheck test

if command -v npx > /dev/null; then
  REDOCLY_TELEMETRY=off npx --yes @redocly/cli@2.98.0 lint
else
  echo "There is no Node on this computer, so the contract was not linted. GitHub does it."
fi
