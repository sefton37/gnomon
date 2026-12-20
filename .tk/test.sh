#!/usr/bin/env bash
# The Runway green gate for Gnomon (spec S31 / K1): every check a landing must pass, in order, stopping at the first failure.
# Each line is a make target, so the same command runs by hand, in a lane and here.
set -euo pipefail
cd "$(dirname "$0")/.."

make test-count
make guard-test
make apk-facts
make zt-manifest
make play-manifest-check
make i18n-check
make e2e-store
