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

# ---- Round 2 (spec 676): the pointer architecture and the memory skeletons ----------------------------------------------
BASE ?= $(or $(DOD_BASE_1151),9e358dc)

.PHONY: r2-start-gate r2-footprint r2-test r2-test-all r2-banks-verify r2-fuzz r2-structural r2-gbnf-live r2-gbnf-run r2-forget r2-crisis r2-canary-chat \
        r2-prereg-verify r2-pilot-run r2-pilot-verify r2-quants-snapshot r2-quants-pull r2-quants-verify r2-quants-delete r2-ops-audit r2-public-verify \
        skel-verify skel-controls r2-emotional-verify

r2-start-gate:
	@$(RUN) -m lib.ptr_prereg start-gate $(BASE)

r2-footprint:
	@$(RUN) -m lib.ptr_prereg footprint

r2-test:
	@$(RUN) -m lib.ptr_prereg tests

r2-test-all:
	@$(RUN) tests/test_r2.py

r2-banks-verify:
	@$(RUN) -m lib.ptr_bank verify

r2-fuzz:
	@$(RUN) -m lib.ptr_score fuzz

r2-structural:
	@$(RUN) -m lib.ptr_pipeline structural

r2-gbnf-live:
	@$(RUN) -m lib.ptr_ops gbnf-live

r2-gbnf-run:
	@$(RUN) -m lib.ptr_ops gbnf-run

r2-forget:
	@$(RUN) -m lib.ptr_store forget

r2-crisis:
	@$(RUN) -m lib.ptr_bank crisis

r2-canary-chat:
	@$(RUN) -m lib.ptr_pipeline canary

r2-prereg-verify:
	@$(RUN) -m lib.ptr_prereg verify

r2-pilot-run:
	@$(RUN) -m lib.ptr_ops pilot-run

r2-pilot-verify:
	@$(RUN) -m lib.ptr_ops pilot-verify

r2-quants-snapshot:
	@$(RUN) -m lib.ptr_ops quants-snapshot

r2-quants-pull:
	@$(RUN) -m lib.ptr_ops quants-pull

r2-quants-verify:
	@$(RUN) -m lib.ptr_ops quants-verify

r2-quants-delete:
	@$(RUN) -m lib.ptr_ops quants-delete

r2-ops-audit:
	@$(RUN) -m lib.ptr_ops ops-audit

r2-public-verify:
	@$(RUN) -m lib.ptr_ops public-verify

skel-verify:
	@$(RUN) -m lib.skel_measure verify

skel-controls:
	@$(RUN) -m lib.skel_measure controls

r2-emotional-verify:
	@$(RUN) -m lib.skel_measure emotional

# P1b: the same 1,000 pilot items again after the prompt revision (non-evidential, its own manifest kind; DOD-12 keeps reading the original pilot)
.PHONY: r2-pilot-recheck
r2-pilot-recheck:
	@$(RUN) -m lib.ptr_ops pilot-recheck

# P2a: stage 1 (twelve thinking-off configs), stage 1b (the top two thinking-capable configs, thinking on), the analysis and the DOD-17 line
.PHONY: r2-stage1-run r2-stage1b-run r2-stage1-report r2-stage1-verify r2-a3-run
r2-stage1-run:
	@$(RUN) -m lib.ptr_ops stage1-run

r2-stage1b-run:
	@$(RUN) -m lib.ptr_ops stage1b-run

r2-stage1-report:
	@$(RUN) -m lib.ptr_ops stage1-report

r2-stage1-verify:
	@$(RUN) -m lib.ptr_ops stage1-verify

r2-a3-run:
	@$(RUN) -m lib.ptr_ops a3-run

# P2a arms A0 (free text) and A2 (A1 plus the exact-match and NLI gate): once per finalist on the 1,008-item screening subset
.PHONY: r2-nli-setup r2-a0-run r2-a2-run r2-a0-project r2-a0-judge
r2-nli-setup:
	@$(RUN) -m lib.ptr_ops nli-setup

r2-a0-run:
	@$(RUN) -m lib.ptr_ops a0-run

r2-a2-run:
	@$(RUN) -m lib.ptr_ops a2-run

r2-a0-project:
	@$(RUN) -m lib.ptr_ops a0-project

r2-a0-judge:
	@$(RUN) -m lib.ptr_ops a0-judge

.PHONY: r2-a2-project r2-a2-judge
r2-a2-project:
	@$(RUN) -m lib.ptr_ops a2-project

r2-a2-judge:
	@$(RUN) -m lib.ptr_ops a2-judge
