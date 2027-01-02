#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
# Disposable Compose volumes; test fixtures create their own databases and roles.
project="slickflow-agent-verify-${RANDOM}-$$"
cleanup() { docker compose -p "$project" down --volumes --remove-orphans; }
trap cleanup EXIT
docker compose -p "$project" run --rm build mvn -B -pl agent-service -am verify
