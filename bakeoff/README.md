# Gnomon model bake-off (English)

A harness that chooses the on-device chat model for Gnomon by a thorough, honest test instead of a guess. It is public and uses
only invented data. Spec 660, Phase E (English); other languages come later and only after the English decision is recorded.

## What it tests

- Eleven small open-weight candidates (Apache-2.0 or MIT), Q4_K_M unless noted: see `MODELS.md`.
- Twelve invented lives, each a typed graph (people, places, employers, routines, preferences, events, contacts, threads, calls) with
  time-stamped relations and supersession, flattened into the three memory layers of spec 655 (core profile, episodic messages, full-text index).
- Banks: recall (420 including 48 two-hop), mood-cycle conversations (1,920 turns), poles (260), prioritisation (72 inbox days),
  crisis (100) and near-miss idioms (40), tools (40), overflow (30), plus 144 tool-call items run in two modes.
- Three layers of scoring: automatic checks, blind pairwise judging with a fixed rubric, and the owner's own ratings on a phone page.
- A crisis gate that is never averaged, and decision rules fixed in `plan.json` before any run.

## Layout

| path | what |
| --- | --- |
| `lib/` | lives, graph, memory store, assembler, banks, graders, crisis, judge, stats, rating page, clients, run and score code |
| `tests/test_all.py` | unit tests (stdlib unittest) |
| `banks/` | skeleton banks, frozen user-turn pool and label check, golden prompts, `MANIFEST.sha256` |
| `docs/` | rubrics, privacy boundary, persona matrix, phone protocol, runbook |
| `scorecards/en/` | scorecards, each number traced to a run id |
| `runs/` | raw outputs, judgments, ratings, ledgers (git-ignored) |

## Run it

```
make test                  # unit tests
make test-names NAMES="LifeGenTest.sameSeedSameLife ..."
make fuzz-shapes           # 500 seeded lives, per-shape hit counts
make grader-mutants        # 22 bad answers rejected, 6 faithful accepted
make banks-verify          # banks regenerate byte for byte and match the manifest
make scan-public           # leak and secret scans of tree and history, with a control
```

The GPU host and the rating-page address come from the environment (`BAKEOFF_OLLAMA_URL`, `BAKEOFF_RATE_HOST`) or an untracked
`local.conf`; see `docs/RUNBOOK.md`. The API key is optional and is never stored in this repository.

## Truthfulness

Every scorecard number cites a run id and a result file. A model gets no claim without its own run. The numbers move only through the
scorecard build, which recomputes from raw results.
