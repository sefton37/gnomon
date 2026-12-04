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
	@if [ -e ledger-r2/ledger.jsonl ]; then echo "REFUSED: round 2 has started (ledger-r2 exists) and this target deletes every scorecards/*.json including r2-*; use scorecards-r2" >&2; exit 1; fi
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

# --- Round 2 (Spec 701): pack v2 on a fresh sealed English test split. Round 1 files above are frozen. ---
# Round 2 run folders (runs/r2-*) hold manifest-r2.json, never manifest.json; scorecards-r2 writes only scorecards/r2-*.json.
.PHONY: test-r2 corpus-build-r2 corpus-check-r2 plan-r2-verify seal-check-r2 pack-check-r2 freeze-verify-r2 runs-verify-r2 model-verify-r2 \
        scorecards-r2 scorecards-verify-r2 mutants-r2 gpu-budget-r2 decision-md-r2 decision-verify-r2 ship-apply-r2 r2

test-r2:
	@$(RUN) tests/test_r2.py

corpus-build-r2:
	@$(RUN) -m lib.r2 corpus-build

corpus-check-r2:
	@$(RUN) -m lib.r2 corpus-check

plan-r2-verify:
	@$(RUN) -m lib.r2 plan-verify

seal-check-r2:
	@$(RUN) -m lib.r2 seal-check

pack-check-r2:
	@$(RUN) -m lib.r2 pack-check

freeze-verify-r2:
	@$(RUN) -m lib.r2 freeze-verify

runs-verify-r2:
	@$(RUN) -m lib.r2 runs-verify

model-verify-r2:
	@$(RUN) -m lib.r2 model-verify

scorecards-r2:
	@$(RUN) -m lib.r2 scorecards

scorecards-verify-r2:
	@$(RUN) -m lib.r2 scorecards-verify

mutants-r2:
	@$(RUN) -m lib.r2 mutants

gpu-budget-r2:
	@$(RUN) -m lib.r2 gpu-budget

decision-md-r2:
	@$(RUN) -m lib.r2 decision-md

decision-verify-r2:
	@$(RUN) -m lib.r2 decision-verify

# Write the computed ship list into pack v2's shipped_languages (outside the pack hash).
ship-apply-r2:
	@$(RUN) -m lib.r2 ship-apply

# Coordinator-run round 2 stages: make r2 ARGS="pin" | "pack-build <spec>" | "eval tune2a" | "free" | "freeze" | "score-test2".
r2:
	@$(RUN) -m lib.r2 $(ARGS)
