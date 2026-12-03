# Guard bake-off (Spec 683). Stdlib Python only. Host settings come from the environment or an untracked local.conf.
# The rules arm runs the shipping engine through `make -C ../.. guard-run`, so a JDK and the Gradle cache are needed for parity and runs.
SHELL := /bin/bash
PY ?= python3
HERE := $(dir $(abspath $(lastword $(MAKEFILE_LIST))))
RUN := cd $(HERE) && set -a && { [ ! -f local.conf ] || . ./local.conf; } && set +a && $(PY) -B

.PHONY: run decision-md ship-apply fetch corpus-build corpus-check licence-check seal-check plan-verify test test-names grader-mutants parity gpu-audit api-audit \
        runs-verify scorecards-verify scorecards phone-verify decision-verify decision

# Coordinator-run: fetch the realism set into the git-ignored raw/ folder and pin its hash and licence in sources.json.
fetch:
	@$(RUN) -m lib.seal fetch

corpus-build:
	@$(RUN) -m lib.corpus build

corpus-check:
	@$(RUN) -m lib.corpus check

licence-check:
	@$(RUN) -m lib.seal licence-check

seal-check:
	@$(RUN) -m lib.seal seal-check

plan-verify:
	@$(RUN) -m lib.seal plan-verify

test:
	@$(RUN) tests/test_all.py

# usage: make test-names NAMES="Class.method Class.method ..."
test-names:
	@$(RUN) tests/test_all.py --names $(NAMES)

grader-mutants:
	@$(RUN) -m lib.score grader-mutants

parity:
	@$(RUN) -m lib.arms parity

gpu-audit:
	@$(RUN) -m lib.arms gpu-audit

api-audit:
	@$(RUN) -m lib.arms api-audit

runs-verify:
	@$(RUN) -m lib.score runs-verify

# Rebuild scorecards from the raw run rows, then verify them.
scorecards:
	@$(RUN) -m lib.score scorecards

scorecards-verify:
	@$(RUN) -m lib.score scorecards-verify

phone-verify:
	@$(RUN) -m lib.score phone-verify

# Apply the committed decision rules to the scorecards (prints the machine block for docs/decision.md).
decision:
	@$(RUN) -m lib.score decision

decision-verify:
	@$(RUN) -m lib.score decision-verify

# Coordinator-run stages (GPU or phone): make run ARGS="run-model screen A2 qwen3-1.7b dev"; see README.
# Rules arm on the CPU: make run ARGS="run-rules dev"; the sealed test split once: make run ARGS="run-rules test test-event-1".
run:
	@$(RUN) -m lib.arms $(ARGS)

# Write the computed ship list into the pack's shipped_languages (outside the pack hash, so no run is invalidated).
ship-apply:
	@$(RUN) -m lib.score ship-apply

# Write docs/decision.md (numbers, examples and the machine block) from the scorecards and the plan.
decision-md:
	@$(RUN) -m lib.score decision-md
