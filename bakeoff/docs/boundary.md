# Privacy boundary

This harness is public. The owner's real conversation patterns are not, and never enter this repository.

## What is public

- Code, plan, banks built from invented lives, a hand-set generic mood-cycle profile, scorecards and the decision record.
- Banks are seeded skeletons over a frozen pool of invented user turns. Names come from a syllable generator checked against a
  blocklist, so no real person appears.

## What is private

- Anything derived from the owner's own conversation history: the abstract pattern profile, the labels behind it, the
  profile-driven cycle bank and the results of running it. These live in a separate private tree outside this repository
  (mode 700, git-ignored), together with the tools that make them.
- The profile holds only enum labels and numbers: a first-order transition matrix over twelve states, dwell histograms, trigger
  classes and return-to-practical shapes. Cells under five observations are merged. No text, no quotes, no dates, no names.
  It is still information about a person, which is why it never leaves the private tree: only aggregate scores built from
  running the private cycle bank are public.

## How the boundary is enforced

1. Static: no file that reads the history imports a network module; the one local-model client never reads it. The public
   tree never names the private tree or the history store. A planted control file must be flagged.
2. Runtime: the history opens read-only and a content-query hash is the same before and after (the store is a WAL database, so
   a file hash is not used). The local client refuses any host except this machine. A private bank run with the API backend, or
   against a non-local host, exits nonzero.
3. Output: an 8-token overlap scan of every user and assistant message against every public bank, doc, scorecard, logged API
   payload and the profile must find zero hits, with a planted control that is flagged.
4. GPU audit: every batch is logged; a private batch aimed at a remote host is refused and counted, with a planted control.

## Where the GPU work runs

Public-bank batches (candidates, simulator, judge, label check) run on a shared GPU host named by `BAKEOFF_OLLAMA_URL`, after a
state-page check (schema 1, available, model server running, heartbeat at most 30 seconds old). The batch pauses when the host is
busy and never falls back to the local machine mid-batch. Private batches run on the local machine only.

## Host settings

The GPU host address is never committed. Set `BAKEOFF_OLLAMA_URL` (and optionally `BAKEOFF_GATE_URL`, `BAKEOFF_GATE_PORT`,
`BAKEOFF_RATE_HOST`) in the environment or in the untracked file `local.conf` beside the Makefile.

## API key

Read at runtime from the environment variable `GNOMON_BAKEOFF_ANTHROPIC_KEY` or from a private file outside the repo. It is never
printed, logged, placed on a command line, written to the ledger or committed. Without a key the harness is local-only.
