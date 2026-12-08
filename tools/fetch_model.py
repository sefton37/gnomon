"""Download the chat model and check it against the pin in docs/MODELS.md.

    fetch_model.py [--dest PATH] [--from FILE]

The byte count and the sha256 (written in groups of eight characters; they are joined here) are read from docs/MODELS.md.
The file is fetched from the model host named there (repository and file name) and is never committed: the default
destination is git-ignored. With --from, a file already on the machine is checked and copied instead of downloading.
A file that does not match is refused and removed.
"""
import argparse
import hashlib
import os
import re
import shutil
import sys
import urllib.request

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
DEST = os.path.join(ROOT, "modelpack", "src", "main", "assets", "models", "gnomon-chat.gguf")


def pin():
    """(repository, file name, bytes, sha256) from docs/MODELS.md."""
    text = open(os.path.join(ROOT, "docs", "MODELS.md"), encoding="utf-8").read()
    repo = re.search(r"from `([\w.-]+/[\w.-]+)`", text).group(1)
    name = re.search(r"\| File \| `([^`]+)`", text).group(1)
    size = int(re.search(r"\| Bytes \| (\d+)", text).group(1))
    groups = re.search(r"\| sha256 \| ((?:[0-9a-f]{8} ?){8})", text).group(1).split()
    return repo, name, size, "".join(groups)


def sha256_of(path):
    h = hashlib.sha256()
    with open(path, "rb") as fh:
        for block in iter(lambda: fh.read(1 << 20), b""):
            h.update(block)
    return h.hexdigest()


def main(argv):
    ap = argparse.ArgumentParser()
    ap.add_argument("--dest", default=DEST)
    ap.add_argument("--from", dest="src")
    args = ap.parse_args(argv)
    repo, name, size, want = pin()
    os.makedirs(os.path.dirname(args.dest), exist_ok=True)
    if args.src:
        shutil.copyfile(args.src, args.dest)
    elif not (os.path.isfile(args.dest) and os.path.getsize(args.dest) == size):
        url = "https://huggingface.co/%s/resolve/main/%s" % (repo, name)
        with urllib.request.urlopen(url) as resp, open(args.dest, "wb") as out:
            shutil.copyfileobj(resp, out, 1 << 20)
    got = sha256_of(args.dest)
    if os.path.getsize(args.dest) != size or got != want:
        os.remove(args.dest)
        print("FETCH_MODEL refused: the file does not match the pin in docs/MODELS.md", file=sys.stderr)
        return 1
    print("FETCH_MODEL ok bytes=%d sha256=%s" % (size, " ".join(got[i:i + 8] for i in range(0, 64, 8))))
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
