# Guard bake-off

Measures the scam and spam guard engine (`guard/`) on a sealed test set, in English, Swahili, Bengali and Indonesian, against
hard legitimate messages: what rules alone catch (A1), what a small model adds (A2), and a model-only control (A3). Spec 683.
Public, MIT, standard-library Python only, invented data only. The rules arm is the real engine, run through its command-line
runner, not a copy.

## Layout

| path | what |
| --- | --- |
| `plan.json` | pre-registered candidates, arms, sizes, eleven pass bars, seeds and the decision rule; its hash is in every run manifest |
| `scenarios/dev.json`, `test.json` | scenario cards (`test.json` is pinned by hash in the plan); generated languages are not native-reviewed |
| `lib/corpus.py` | the seeded corpus builder, hygiene check and manifest (`corpus-manifest.json`) |
| `lib/arms.py` | A1, A2, A3, runs through the GPU guard, audits, parity, the phone bench |
| `lib/score.py` | cells and intervals, scorecards, bars, the decision, the verify targets, the grader mutants |
| `lib/seal.py` | the test seal, the licence gate, the plan check, the realism-set fetch |
| `lib/explain.py` | the deterministic explanation grader |
| `golden.jsonl` | the 50 inputs both the Kotlin tests and `make parity` check |
| `sources.json` | public datasets: name, source page, licence, fetch date, hash (hashes are written in groups of eight characters) |
| `scorecards/`, `docs/decision.md` | generated from the runs; never typed by hand |
| `runs/`, `raw/`, `corpus/` | git-ignored: run rows, fetched third-party text, the generated corpus |

## Rules of the contest

- The pack is tuned on the **dev** split only. `scenarios/test.json` is pinned in the plan, no pack phrase of 20 or more
  characters may occur in a test message, and each pack hash is scored on the test split once. A re-score needs a logged
  reopen (`runs/test-scorings.jsonl` keeps it and the scorecard prints the count).
- Novel scenario families (two per category) exist only in the test split, so seen against novel recall is the
  generalisation estimate.
- The model may only add a warning, in a closed label set (`scam`, `spam`, `none`). An output outside the set is counted as
  invalid, never as a pass and never as `none`. There is no "safe" class anywhere.
- No paid API is called (cap 0). Every model batch runs on the remote host through `bakeoff/lib/gpuguard.py`, never inside the
  blocked windows in the plan, one model at a time. Nothing loads on the machine that holds private data.

## Checks (each prints one line a stored check reads)

```
make test             # harness unit tests (GUARD_TESTS ran=N failed=0 closed_labels=ok)
make corpus-check     # the corpus regenerates byte for byte and matches the manifest
make licence-check    # sources.json holds only allowed licences; three planted bad entries are rejected
make seal-check       # test hash pinned, no pack phrase leak, one scoring per pack
make plan-verify      # pre-registered, sizes recomputed, no plan commit after a run
make grader-mutants   # eight bad scorers rejected, three faithful ones accepted
make parity           # the runner gives the golden verdicts; every corpus line is valid, two verdicts only
make gpu-audit api-audit
make runs-verify scorecards-verify phone-verify decision-verify   # after the coordinator-run stages
```

## Round 2 (Spec 701)

English only, pack v2 (`guard/pack/guard-pack-v2.json`), on a fresh sealed test split. Round 1 files are frozen; round 2 adds
`plan-r2.json`, `scenarios/test2.json`, `corpus-manifest-r2.json`, `lib/r2.py`, `tests/test_r2.py`, `ledger-r2/`,
`scorecards/r2-*.json` and `docs/decision-r2.md`. Round 2 run folders (`runs/r2-*`) hold `manifest-r2.json`, never
`manifest.json`, so the round 1 checks above stay green. After round 2 starts, `make scorecards` refuses to run (it deletes every
scorecard); use `make scorecards-r2`.

```
make test-r2 corpus-check-r2 plan-r2-verify seal-check-r2 pack-check-r2 freeze-verify-r2 runs-verify-r2 model-verify-r2
make scorecards-r2 scorecards-verify-r2 mutants-r2 gpu-budget-r2 decision-md-r2 decision-verify-r2
make r2 ARGS="pin"                      # the ledger pin (refused once pack v2 exists)
make r2 ARGS="pack-build <spec.json>"   # pack v2 = v1's other-language entries plus the English entries of the spec(s)
make r2 ARGS="eval tune2a"              # free splits only: dev and tune2a
make r2 ARGS="freeze"                   # one freeze attempt: opens tune2b and the real-message lane once for this pack hash
make r2 ARGS="score-test2"              # the one rules-arm scoring of test2, only after a met gate
```

The ledger is a hash chain written by `lib/r2.py` at the moment each event happens; a clock reading earlier than the last entry is
refused. Splits: `tune2a` and `tune2b` are the round 1 test split cut by `sha256(message id) mod 3` (class 0 is `tune2b`); the cut
is by message, so they share families and `test2` is the only family-novel check.

## Coordinator-run stages

```
make fetch                                              # realism set into raw/ (done once; hash and licence pinned in sources.json)
make run ARGS="run-rules dev"                           # A1 on the dev split (CPU)
make run ARGS="run-rules realism"
make run ARGS="run-rules test test-event-1"             # A1 on the sealed test split: the pack's one scoring
make run ARGS="run-model screen A2 qwen3-1.7b dev"      # stage 1, 30 percent of dev; repeat for A3 and all eight candidates
make run ARGS="run-model final A2 qwen3-1.7b test test-event-1"   # stage 2: dev and test for the top four plus the incumbent
make run ARGS="explain qwen3-1.7b"                      # 300 graded explanations per final model
ANDROID_SERIAL=<dev phone> make run ARGS="phone slugA slugB slugC"   # refuses any phone that does not read Pixel 8 Pro
make scorecards && make decision-md && make ship-apply  # then the verify targets
```

The host comes from `BAKEOFF_OLLAMA_URL` (environment or an untracked `local.conf`). Run a 500-item timing pilot first and
write the real GPU-hour figure down; the planning estimate is 6 to 10 hours.
