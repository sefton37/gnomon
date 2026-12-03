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
