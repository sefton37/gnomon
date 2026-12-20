"""No hard-coded user-facing text in the UI code.

    i18n_check.py run       scan app/src/main/java: prints I18N_LITERALS hits=<n> allowed=<n> control=<0|1>
    i18n_check.py selftest  feed the scanner three bad inputs; prints I18N_SELFTEST caught=<n> of 3

Two scans. The call-site scan finds a string literal in the arguments of a text-drawing call (BasicText, PixelText,
PixelButton, Pane and the row helpers) or in a contentDescription assignment, in any Kotlin file. The whole-file scan
finds any string literal at all in the UI files (the screens and the pixel widgets). Test tags are excepted: a literal
inside testTag(...) is an identifier for tests, not text. Every other literal that is meant to stay, such as the chevron
symbol, is listed in tools/i18n_allow.txt as <file>|<literal>, and the entry covers that file and that literal only.

The scanner is checked two ways: a planted literal in a scratch tree must be found (control=1), and the selftest must
see three deliberately bad inputs flagged. Comments are removed before scanning. No Android code runs here.
"""
import os
import sys
import tempfile

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SRC = os.path.join(ROOT, "app", "src", "main", "java")
ALLOW = os.path.join(ROOT, "tools", "i18n_allow.txt")

# Text-drawing calls whose arguments must not hold a literal.
CALLS = {"BasicText", "Text", "PixelText", "PixelButton", "Pane", "SetupRow", "SystemLabel"}
# Calls that take a test tag as a positional argument: name and the zero-based index of that argument.
TAG_ARG = {"PixelButton": 1, "SetupRow": 2}
# Files where no string literal at all may appear outside the allow-list.
UI_FILES = {"HomeScreen.kt", "DrawerScreen.kt", "EraScreen.kt", "PixelUi.kt", "Copy.kt", "LedClock.kt", "HeldBackScreen.kt", "LearnedScreen.kt", "PinnedPage.kt",
            "ChatScreen.kt", "KnowsScreen.kt", "LicencesScreen.kt", "HealthScreen.kt", "PlayScreen.kt"}


def _string_end(src, i):
    """[src][i] is a double quote that opens a string. Return (end index after the closing quote, raw text, lines)."""
    n = len(src)
    if src.startswith('"""', i):
        j = src.find('"""', i + 3)
        j = n if j < 0 else j + 3
        return j, src[i + 3:j - 3], src.count("\n", i, j)
    j = i + 1
    while j < n:
        c = src[j]
        if c == "\\":
            j += 2
        elif c == "$" and src.startswith("${", j):
            depth, j = 1, j + 2
            while j < n and depth:
                if src[j] == '"':
                    j = _string_end(src, j)[0]
                    continue
                depth += (src[j] == "{") - (src[j] == "}")
                j += 1
        elif c == '"':
            return j + 1, src[i + 1:j], src.count("\n", i, j)
        else:
            j += 1
    return n, src[i + 1:], src.count("\n", i, n)


def tokens(src):
    """(kind, value, line) with kinds 'str', 'id' and 'p' (one punctuation character). Comments and chars are dropped."""
    out, i, n, line = [], 0, len(src), 1
    while i < n:
        c = src[i]
        if c == "\n":
            line += 1
            i += 1
        elif src.startswith("//", i):
            j = src.find("\n", i)
            i = n if j < 0 else j
        elif src.startswith("/*", i):
            depth, j = 1, i + 2
            while j < n and depth:
                if src.startswith("/*", j):
                    depth, j = depth + 1, j + 2
                elif src.startswith("*/", j):
                    depth, j = depth - 1, j + 2
                else:
                    j += 1
            line += src.count("\n", i, j)
            i = j
        elif c == '"':
            j, raw, lines = _string_end(src, i)
            out.append(("str", raw, line))
            line += lines
            i = j
        elif c == "'":
            # A character literal: 'x', an escape such as '\n' or '\'' (four characters), or 'ሴ' (eight).
            i += 8 if src.startswith("'\\u", i) else 4 if src.startswith("'\\", i) else 3
        elif c.isalpha() or c == "_":
            j = i
            while j < n and (src[j].isalnum() or src[j] == "_"):
                j += 1
            out.append(("id", src[i:j], line))
            i = j
        elif c.isspace():
            i += 1
        else:
            out.append(("p", c, line))
            i += 1
    return out


def _close(toks, open_idx):
    """Index of the token that closes the parenthesis at [open_idx] (or the end)."""
    depth = 0
    for k in range(open_idx, len(toks)):
        if toks[k][0] == "p":
            depth += (toks[k][1] == "(") - (toks[k][1] == ")")
            if depth == 0:
                return k
    return len(toks) - 1


def _tag_indices(toks):
    """Token indices that hold a test tag and so are not text: everything inside testTag(...), and the tag argument
    of the two helpers that take one positionally (PixelButton's second argument, SetupRow's third)."""
    skip = set()
    for k, (kind, val, _) in enumerate(toks):
        if kind != "id" or k + 1 >= len(toks) or toks[k + 1][1] != "(":
            continue
        if val == "testTag":
            skip.update(range(k, _close(toks, k + 1) + 1))
        elif val in TAG_ARG:
            end, depth, arg = _close(toks, k + 1), 0, 0
            for j in range(k + 2, end):
                t = toks[j]
                if t[0] == "p" and t[1] in "([{":
                    depth += 1
                elif t[0] == "p" and t[1] in ")]}":
                    depth -= 1
                elif t[0] == "p" and t[1] == "," and depth == 0:
                    arg += 1
                if arg == TAG_ARG[val] and t[0] == "str":
                    skip.add(j)
    return skip


def _literals(toks, lo, hi, skip):
    """String tokens in toks[lo:hi] that are not test tags, as (literal, line)."""
    return [(toks[k][1], toks[k][2]) for k in range(lo, hi) if toks[k][0] == "str" and toks[k][1].strip() and k not in skip]


def scan_file(path, name):
    """Every offending literal in one Kotlin file as a set of (line, literal)."""
    with open(path, encoding="utf-8") as fh:
        toks = tokens(fh.read())
    skip = _tag_indices(toks)
    hits = set()
    if name in UI_FILES:
        hits.update((line, val) for val, line in _literals(toks, 0, len(toks), skip))
    for k, (kind, val, _) in enumerate(toks):
        if kind == "id" and val in CALLS and k + 1 < len(toks) and toks[k + 1][1] == "(":
            hits.update((line, v) for v, line in _literals(toks, k + 2, _close(toks, k + 1), skip))
        if kind == "id" and val == "contentDescription" and k + 2 < len(toks) and toks[k + 1][1] == "=" and toks[k + 2][0] == "str":
            if toks[k + 2][1].strip():
                hits.add((toks[k + 2][2], toks[k + 2][1]))
    return hits


def load_allow(path=ALLOW):
    allow = set()
    if os.path.isfile(path):
        for raw in open(path, encoding="utf-8"):
            raw = raw.rstrip("\n")
            if raw.strip() and not raw.lstrip().startswith("#") and "|" in raw:
                f, lit = raw.split("|", 1)
                allow.add((f.strip(), lit))
    return allow


def scan(root, allow):
    """(offending (file, line, literal) list, number of allow-listed occurrences)."""
    hits, allowed = [], 0
    for base, _, files in os.walk(root):
        for f in sorted(files):
            if not f.endswith(".kt"):
                continue
            for line, lit in sorted(scan_file(os.path.join(base, f), f)):
                if (f, lit) in allow:
                    allowed += 1
                else:
                    hits.append((f, line, lit))
    return hits, allowed


def _write(root, name, text):
    with open(os.path.join(root, name), "w", encoding="utf-8") as fh:
        fh.write(text)


def control(allow):
    """A planted literal in a scratch tree must be found: proves the scanner is not blind."""
    with tempfile.TemporaryDirectory(prefix="gnomon-i18n-control.") as d:
        _write(d, "Planted.kt", 'fun f() { BasicText("planted words that nobody translates") }\n')
        return 1 if len(scan(d, allow)[0]) == 1 else 0


def run():
    allow = load_allow()
    hits, allowed = scan(SRC, allow)
    for f, line, lit in hits:
        print("LITERAL %s:%d %r" % (f, line, lit), file=sys.stderr)
    ctl = control(allow)
    print("I18N_LITERALS hits=%d allowed=%d control=%d" % (len(hits), allowed, ctl))
    return 0 if not hits and ctl == 1 else 1


def selftest():
    caught = 0
    # 1. A literal in a text call, in a file that is not a UI file.
    with tempfile.TemporaryDirectory(prefix="gnomon-i18n-self.") as d:
        _write(d, "Other.kt", 'fun f() { PixelButton("Go", "tag", {}) }\n')
        caught += 1 if len(scan(d, set())[0]) == 1 else 0
    # 2. A bare literal in a UI file, outside any call, but a test tag and a comment beside it are not flagged.
    with tempfile.TemporaryDirectory(prefix="gnomon-i18n-self.") as d:
        _write(d, "HomeScreen.kt", '// "in a comment"\nval t = Modifier.testTag("led_clock")\nval x = "Plain words"\n')
        hits = scan(d, set())[0]
        caught += 1 if len(hits) == 1 and hits[0][2] == "Plain words" else 0
    # 3. An allow-list entry covers its own file and literal only: the same literal elsewhere is still a hit.
    with tempfile.TemporaryDirectory(prefix="gnomon-i18n-self.") as d:
        _write(d, "HomeScreen.kt", 'val a = ">"\n')
        _write(d, "DrawerScreen.kt", 'val b = ">"\nval c = "{x}"\n')
        hits, allowed = scan(d, {("HomeScreen.kt", ">")})
        caught += 1 if allowed == 1 and sorted(h[2] for h in hits) == sorted([">", "{x}"]) else 0
    print("I18N_SELFTEST caught=%d of 3" % caught)
    return 0 if caught == 3 else 1


if __name__ == "__main__":
    cmd = sys.argv[1:]
    sys.exit(run() if cmd == ["run"] else selftest() if cmd == ["selftest"] else 2)
