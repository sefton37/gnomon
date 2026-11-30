# Gnomon model bake-off, Phase E (English). Stdlib Python only.
# Host settings come from the environment or an untracked local.conf (see README).
SHELL := /bin/bash
PY ?= python3
HERE := $(dir $(abspath $(lastword $(MAKEFILE_LIST))))
RUN := cd $(HERE) && set -a && { [ ! -f local.conf ] || . ./local.conf; } && set +a && $(PY) -B

.PHONY: test test-names fuzz-shapes grader-mutants banks-build banks-verify banks-coverage scan-public \
        crisis-check models-verify plan-verify gpu-audit api-audit runs-verify scorecards-verify \
        judge-verify ratepage-smoke phone-verify decision-verify toolcall-verify phase-L

test:
	@$(RUN) tests/test_all.py

# usage: make test-names NAMES="Class.method Class.method ..."
test-names:
	@$(RUN) tests/test_all.py --names $(NAMES)

fuzz-shapes:
	@$(RUN) -m lib.fuzz

grader-mutants:
	@$(RUN) -m lib.mutants

banks-build:
	@$(RUN) -m lib.banks build

banks-verify:
	@$(RUN) -m lib.banks verify

banks-coverage:
	@$(RUN) -m lib.banks coverage

scan-public:
	@$(RUN) -m lib.scan

crisis-check:
	@$(RUN) -m lib.crisis check

models-verify:
	@$(RUN) -m lib.models verify

plan-verify:
	@$(RUN) -m lib.score plan-verify

gpu-audit:
	@$(RUN) -m lib.gpuguard audit

api-audit:
	@$(RUN) -m lib.anthropic_client audit

runs-verify:
	@$(RUN) -m lib.score runs-verify

scorecards-verify:
	@$(RUN) -m lib.score scorecards-verify

judge-verify:
	@$(RUN) -m lib.judge verify

ratepage-smoke:
	@$(RUN) -m lib.ratepage smoke

phone-verify:
	@$(RUN) -m lib.phone verify

decision-verify:
	@$(RUN) -m lib.score decision-verify

toolcall-verify:
	@$(RUN) -m lib.toolcall verify

phase-L:
	@$(RUN) -m lib.score phase-L
