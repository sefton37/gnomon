"""Mutation check for the learned ranking: break it eight ways in a scratch copy; the unit tests must fail every time.

Same method as tools/mutants.py (an unmodified copy must pass first; a compile error counts as survived because it proves
nothing about the tests; the scratch copy is removed at the end), and it reuses that script's copy and test helpers.

The eight breakages: the ranker ignores the learner; the hint weight is uncapped; Not important is not applied; the
held-back count drops low importance; every needs-you reason is the first code; the store writes a planted title;
ranking reads the title's length; the Always show override is removed.
"""
import os
import shutil
import sys
import tempfile

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from mutants import D, copy_project, run_tests  # noqa: E402

MUTANTS = [
    ("ranker ignores the learner", D + "Learner.kt",
     "val score = sigmoid(logit(prior.value) + learnedLogit(f))", "val score = sigmoid(logit(prior.value))"),
    ("hint weight uncapped", D + "Features.kt",
     ".sumOf { it.second }.coerceAtMost(HINT_TOTAL_CAP)", ".sumOf { it.second }"),
    ("Not important not applied", D + "Learner.kt",
     "        learn(f, 0.0, Kind.EXPLICIT, explicit = true)\n", ""),
    ("held-back count drops low importance", D + "Ranking.kt",
     "(decisions.filterNot { it.surface } + overflow)", "(decisions.filterNot { it.surface }.filter { it.item.importance >= 3 } + overflow)"),
    ("reason is always the first code", D + "Learner.kt",
     "Reason(surfaceCode(f, n))", "Reason(ReasonCode.INNER_MARKED)"),
    ("store writes a planted title", D + "LearnerStore.kt",
     'append("gnomon-learner\\t1\\n")', 'append("gnomon-learner\\t1\\n").append("title\\tPLANTED-TITLE\\n")'),
    ("ranking reads title length", D + "Features.kt",
     "    importance = n.importance,", "    importance = if (n.title.length > 40) 1 else n.importance,"),
    ("Always show override removed", D + "Learner.kt",
     "            pinned -> pinnedDecision(ReasonCode.ALWAYS_SHOW)", "            false -> pinnedDecision(ReasonCode.ALWAYS_SHOW)"),
]


def main():
    work = tempfile.mkdtemp(prefix="gnomon-rank-mutants.")
    killed = 0
    try:
        proj = os.path.join(work, "p")
        copy_project(proj)
        rc, _, _ = run_tests(proj)
        if rc != 0:
            print("MUTANTS baseline copy does not pass its own tests", file=sys.stderr)
            return 2
        for label, rel, old, new in MUTANTS:
            target = os.path.join(proj, rel)
            original = open(target, encoding="utf-8").read()
            if original.count(old) != 1:
                raise SystemExit("mutant '%s' does not apply exactly once (%d)" % (label, original.count(old)))
            open(target, "w", encoding="utf-8").write(original.replace(old, new))
            try:
                rc, failing, compile_error = run_tests(proj)
            finally:
                open(target, "w", encoding="utf-8").write(original)
            dead = rc != 0 and failing and not compile_error
            killed += dead
            state = "killed" if dead else ("BROKEN (compile error)" if compile_error else "SURVIVED")
            print("  %s: %s" % (label, state), file=sys.stderr, flush=True)
    finally:
        shutil.rmtree(work, ignore_errors=True)
    print("MUTANTS killed=%d survived=%d" % (killed, len(MUTANTS) - killed))
    return 0 if killed == len(MUTANTS) else 1


if __name__ == "__main__":
    sys.exit(main())
