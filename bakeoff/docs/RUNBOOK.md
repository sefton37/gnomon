# Runbook

## Settings (never committed)

Put these in the environment or in `bakeoff/local.conf` (untracked, git-ignored):

```
BAKEOFF_OLLAMA_URL=<base URL of the GPU host's Ollama>
BAKEOFF_GATE_PORT=<port of the host's state page>      # optional; the page is at /state
BAKEOFF_RATE_HOST=<address the rating page binds to>
GNOMON_BAKEOFF_USD_CAP=150                              # optional hard spend cap
```

The API key is read from the environment variable `GNOMON_BAKEOFF_ANTHROPIC_KEY` or from a private file outside the repo. Without a key the
harness runs local-only and the scorecard says the API judge is absent.

## Rules for GPU batches

- A batch on the shared host first reads the state page and runs only when schema is 1, state is available, the model server is running and
  the heartbeat is at most 30 seconds old. A busy host pauses the batch; there is no fallback to the local machine.
- Private work (anything built from the owner's own history) runs on the local machine only, never in the evening digest window
  (17:00 to 22:59 America/Chicago), under the shared GPU lock, one model at a time.
- Every batch is logged in `runs/gpu-batches.jsonl`; `make gpu-audit` reads it.

## Order

1. `make test`, `make fuzz-shapes`, `make grader-mutants`, `make banks-verify`, `make crisis-check`, `make scan-public`
2. `python -m lib.models fetch`, then `python -m lib.models pull` (asks the GPU host to pull each candidate over HTTP), `make models-verify`
3. `python -m lib.pipeline screen`, `pick`, `final`, `quants`, `toolcall`, `judge`, `pairs`
4. Start the rating page (`python -m lib.ratepage serve`), the owner rates 80 pairs on a phone
5. `python -m lib.decision build`, then the verify targets: `make plan-verify runs-verify scorecards-verify judge-verify decision-verify`

## Phase L

`make phase-L` refuses until `docs/decision-E.md` holds a line starting with DECIDED.
