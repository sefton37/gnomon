"""Remember which exact sources the app unit suite last passed on, so one chain of checks runs it once, not once per check.

Why: `make test-count` and every `make test-names` clear the results and run the whole Gradle unit suite. A story with ten such
checks chained together ran the suite ten times (about 19 s each on a warm tree) and blew the Runway's 300 s cap. Running the same
suite on the same bytes ten times proves nothing the first run did not.

check   exit 0 when a passing run is stamped for the CURRENT sources and its result files are still on disk, else exit 1
write   stamp the current sources (called only after Gradle passed)
clear   drop the stamp (called before every real run, so a failed or interrupted run never leaves a stale stamp)

The stamp also records the result files themselves (names, sizes, timestamps). Several targets run a slice of the suite into the same
results folder (the fuzz and rank targets); that rewrites those files, so the stamp stops matching and the next check reruns everything.

The fingerprint is the path and content hash of every tracked or untracked-but-not-ignored file, minus the vendored llama.cpp
tree (a pinned submodule, filled by tools/ensure_llama.py) and the build outputs. Any edit, including a mutant, changes it.
"""
import glob
import hashlib
import os
import subprocess
import sys

STAMP = "app/build/test-results/unit-suite.stamp"
RESULTS = "app/build/test-results/testDebugUnitTest/*.xml"
SKIP_PREFIXES = ("app/src/main/cpp/vendor/",)


def fingerprint():
    out = subprocess.run(
        ["git", "ls-files", "-z", "--cached", "--others", "--exclude-standard"],
        check=True, capture_output=True,
    ).stdout.decode("utf-8", "surrogateescape")
    h = hashlib.sha256()
    for path in sorted(set(p for p in out.split("\0") if p)):
        if path.startswith(SKIP_PREFIXES):
            continue
        h.update(path.encode("utf-8", "surrogateescape") + b"\0")
        if os.path.isfile(path) and not os.path.islink(path):
            with open(path, "rb") as f:
                h.update(hashlib.sha256(f.read()).digest())
        else:  # deleted-but-tracked, a symlink or a gitlink: the name alone is the fact
            h.update(b"-")
    return h.hexdigest()


def results_signature():
    h = hashlib.sha256()
    for path in sorted(glob.glob(RESULTS)):
        st = os.stat(path)
        h.update(("%s %d %d\n" % (path, st.st_size, st.st_mtime_ns)).encode())
    return h.hexdigest()


def current():
    return fingerprint() + " " + results_signature()


def main(argv):
    cmd = argv[0] if argv else ""
    if cmd == "clear":
        if os.path.exists(STAMP):
            os.remove(STAMP)
        return 0
    if cmd == "write":
        os.makedirs(os.path.dirname(STAMP), exist_ok=True)
        with open(STAMP, "w") as f:
            f.write(current() + "\n")
        return 0
    if cmd == "check":
        if not os.path.isfile(STAMP) or not glob.glob(RESULTS):
            return 1
        with open(STAMP) as f:
            return 0 if f.read().strip() == current() else 1
    print(__doc__)
    return 2


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
