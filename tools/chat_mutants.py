"""Mutation check for chat and memory: break the code seven ways in a scratch copy; the chat unit tests must fail every time.

An unmodified copy is run first and must pass, so a failure is never just a broken build. A mutant only counts as killed when
Gradle reports failing tests; a compile error is BROKEN and counts as survived. The scratch copy skips the llama.cpp sources,
the native build output and the model asset pack (the unit tests need none of them) and is removed at the end.
Pattern from tools/mutants.py in this repository.
"""
import os
import re
import shutil
import subprocess
import sys
import tempfile

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
D = os.path.join("app", "src", "main", "java", "ai", "talkingrock", "gnomon") + os.sep
TESTS = ["TurnBudgetTest", "RecallQueryTest", "ToolRouterTest", "SourceChipsTest", "ModelStateTest", "ChatTemplateTest",
         "ProfilePolicyTest", "SessionWindowTest", "ChatFuzzTest"]
MUTANTS = [
    ("answer reserve removed from the budget", D + "chat/TurnBudget.kt",
     "val limit = CONTEXT_TOKENS - Budget.ANSWER", "val limit = CONTEXT_TOKENS"),
    ("the newest exchange is dropped first", D + "chat/TurnBudget.kt",
     "exchanges.isNotEmpty() -> exchanges.removeAt(0)", "exchanges.isNotEmpty() -> exchanges.removeAt(exchanges.lastIndex)"),
    ("recall words are no longer quoted", D + "chat/RecallQuery.kt",
     'words.joinToString(" OR ") { "\\"$it\\"" }', 'words.joinToString(" OR ") { it }'),
    ("chips made from every hit, not the prompt", D + "chat/ChatEngine.kt",
     "sourcesFor(turn.usedMemories)", "sourcesFor(memories)"),
    ("held-back count quoted off by one", D + "chat/ToolRouter.kt",
     "s.count(R.plurals.tool_held_back, facts.heldBackCount, facts.heldBackCount)",
     "s.count(R.plurals.tool_held_back, facts.heldBackCount + 1, facts.heldBackCount + 1)"),
    ("profile cap raised from forty to forty-one", D + "memory/ProfilePolicy.kt",
     "const val MAX_FACTS = 40", "const val MAX_FACTS = 41"),
    ("the model answers while it is not ready", D + "chat/ChatEngine.kt",
     "if (!state.canAnswer || model == null) {", "if (model == null) {"),
]
SKIP_NAMES = {".gradle", "build", ".git", "out", "__pycache__", ".idea", ".cxx", ".kotlin", "vendor", "bakeoff"}


def copy_project(dst):
    def ignore(d, names):
        gone = [n for n in names if n in SKIP_NAMES]
        if os.path.basename(d) == "modelpack":
            gone += [n for n in names if n == "src"]
        return gone
    shutil.copytree(ROOT, dst, ignore=ignore, symlinks=True)
    os.makedirs(os.path.join(dst, "modelpack", "src", "main"), exist_ok=True)


def run_tests(proj):
    cmd = ["./gradlew", *os.environ.get("GNOMON_GRADLE_FLAGS", "").split(), "testDebugUnitTest"]
    for t in TESTS:
        cmd += ["--tests", "ai.talkingrock.gnomon." + t]
    p = subprocess.run(cmd, cwd=proj, capture_output=True, text=True, timeout=1500)
    out = p.stdout + p.stderr
    failing = bool(re.search(r"\d+ tests? completed, \d+ failed|There were failing tests", out))
    compile_error = "Compilation error" in out or re.search(r"^e: ", out, re.M) is not None
    return p.returncode, failing, compile_error


def main():
    work = tempfile.mkdtemp(prefix="gnomon-chat-mutants.")
    killed = 0
    try:
        proj = os.path.join(work, "p")
        copy_project(proj)
        rc, _, _ = run_tests(proj)
        if rc != 0:
            print("MUTANTS_CHAT baseline copy does not pass its own tests", file=sys.stderr)
            return 2
        for label, rel, old, new in MUTANTS:
            target = os.path.join(proj, rel)
            original = open(target).read()
            if original.count(old) != 1:
                raise SystemExit("mutant '%s' does not apply exactly once (%d)" % (label, original.count(old)))
            open(target, "w").write(original.replace(old, new))
            try:
                rc, failing, compile_error = run_tests(proj)
            finally:
                open(target, "w").write(original)
            dead = rc != 0 and failing and not compile_error
            killed += dead
            state = "killed" if dead else ("BROKEN (compile error)" if compile_error else "SURVIVED")
            print("  %s: %s" % (label, state), file=sys.stderr, flush=True)
    finally:
        shutil.rmtree(work, ignore_errors=True)
    print("MUTANTS_CHAT killed=%d survived=%d" % (killed, len(MUTANTS) - killed))
    return 0 if killed == len(MUTANTS) else 1


if __name__ == "__main__":
    sys.exit(main())
