#!/usr/bin/env python3
"""Fill the llama.cpp submodule in a worktree that does not have it yet, so a native build can configure.

A fresh `git worktree add` (a lane, or the Runway's integration tree) leaves app/src/main/cpp/vendor/llama.cpp as an empty
directory, and CMake stops at "does not contain a CMakeLists.txt". The pinned commit is already in the repo's shared git
store (<common git dir>/modules/<path>) from the main checkout, so it is checked out from there with no network. Only when
that store is missing does it fall back to the submodule's own URL. The checkout is always the commit the gitlink pins.

    ensure_llama.py          exit 0 when the submodule is in place, 1 when it could not be filled
"""
import os
import subprocess
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
PATH = "app/src/main/cpp/vendor/llama.cpp"
MARKER = os.path.join(ROOT, PATH, "CMakeLists.txt")


def git(*args, cfg=()):
    cmd = ["git", *[a for c in cfg for a in ("-c", c)], *args]
    return subprocess.run(cmd, cwd=ROOT, capture_output=True, text=True)


def shared_store():
    """The submodule repository the main checkout already holds, or None."""
    common = git("rev-parse", "--path-format=absolute", "--git-common-dir").stdout.strip()
    store = os.path.join(common, "modules", PATH)
    return store if common and os.path.isfile(os.path.join(store, "HEAD")) else None


def main():
    if os.path.isfile(MARKER):
        return 0
    store = shared_store()
    cfg = (f"submodule.{PATH}.url={store}", "protocol.file.allow=always") if store else ()
    print(f"ensure_llama: {PATH} is empty; checking it out from {store or 'its configured URL'}", file=sys.stderr)
    p = git("submodule", "update", "--init", "--checkout", "--", PATH, cfg=cfg)
    if p.returncode != 0 or not os.path.isfile(MARKER):
        sys.stderr.write(p.stdout + p.stderr)
        print(f"ensure_llama: could not fill {PATH}; run `git submodule update --init` with network access", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
