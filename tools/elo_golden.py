"""Golden values for the Elo port, computed from Lithium's own formulas and constants.

    elo_golden.py check   parse the constants out of the Lithium tree, rebuild the golden cases and compare them with the
                          committed app/src/test/resources/rank/elo_golden.json; prints one GOLDEN line
    elo_golden.py write   rewrite the committed file (run after a deliberate change, then review the diff)

Source of the port: Lithium (MIT, Talking Rock, same author). ui/training/Elo.kt (updateElo, K=32), ai/scoring/Scorer.kt
(K0, K1, the sigmoid reading and the shrinkage) and ai/scoring/ScoringRefit.kt (the implicit step sizes). The Lithium tree
is found at $LITHIUM_DIR, or ~/dev/Lithium when unset. The constants are parsed from its sources, so a drift in Lithium
fails the check instead of silently leaving the port behind.
"""
import json
import math
import os
import re
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
GOLDEN = os.path.join(ROOT, "app", "src", "test", "resources", "rank", "elo_golden.json")
LITHIUM = os.environ.get("LITHIUM_DIR") or os.path.expanduser("~/dev/Lithium")
BASE = os.path.join("app", "src", "main", "java", "ai", "talkingrock", "lithium")
SOURCES = {
    "K0": (os.path.join(BASE, "ai", "scoring", "Scorer.kt"), r"private const val K0 = ([0-9.]+)"),
    "K1": (os.path.join(BASE, "ai", "scoring", "Scorer.kt"), r"private const val K1 = ([0-9.]+)"),
    "K": (os.path.join(BASE, "ui", "training", "Elo.kt"), r"k: Int = ([0-9]+)"),
    "IMPLICIT_CHANNEL": (os.path.join(BASE, "ai", "scoring", "ScoringRefit.kt"), r"K_IMPLICIT_CHANNEL = ([0-9]+)"),
    "IMPLICIT_APP": (os.path.join(BASE, "ai", "scoring", "ScoringRefit.kt"), r"K_IMPLICIT_APP = ([0-9]+)"),
}
ORDER = ["K0", "K1", "K", "IMPLICIT_CHANNEL", "IMPLICIT_APP"]
REFERENCE = 1200.0


def read_constants():
    out = {}
    for name, (rel, pattern) in SOURCES.items():
        path = os.path.join(LITHIUM, rel)
        with open(path, encoding="utf-8") as fh:
            m = re.search(pattern, fh.read())
        if not m:
            raise SystemExit("GOLDEN constant %s not found in %s" % (name, rel))
        out[name] = float(m.group(1))
    return out


def lithium_update(left, right, actual, k):
    """updateElo from Lithium's Elo.kt, left side only, before its rounding to an integer."""
    expected_left = 1.0 / (1.0 + 10.0 ** ((right - left) / 400.0))
    return left + k * (actual - expected_left)


def round_half_up(x):
    return int(math.floor(x + 0.5))


def sigmoid(x):
    return 1.0 / (1.0 + math.exp(-x))


def build(constants):
    ks = [constants["K"], constants["IMPLICIT_CHANNEL"], constants["IMPLICIT_APP"], 4 * constants["K"]]
    update = []
    for rating in (1000.0, 1100.0, 1184.0, 1200.0, 1250.5, 1400.0):
        for actual in (0.0, 0.5, 1.0):
            for k in ks[:3]:
                update.append({
                    "rating": rating, "actual": actual, "k": k,
                    "next": lithium_update(rating, REFERENCE, actual, k),
                    "lithium_rounded": round_half_up(lithium_update(rating, REFERENCE, actual, k)),
                })
    for rating in (800.0, 1200.0, 1600.0):
        update.append({"rating": rating, "actual": 0.0, "k": ks[3], "next": lithium_update(rating, REFERENCE, 0.0, ks[3]),
                       "lithium_rounded": round_half_up(lithium_update(rating, REFERENCE, 0.0, ks[3]))})
    k0, k1 = constants["K0"], constants["K1"]
    shrink = []
    for raw, n, k, parent in (
        (0.9, 0, k0, 0.5), (0.9, 5, k0, 0.5), (0.9, 10, k0, 0.5), (0.9, 40, k0, 0.5), (0.2, 3, k1, 0.7),
        (0.2, 5, k1, 0.7), (0.2, 50, k1, 0.7), (0.5, 7, k1, 0.3), (0.1, 2, k0, 0.85), (0.4, 8, k1, 0.66),
    ):
        shrink.append({"raw": raw, "n": n, "k": k, "parent": parent, "out": (n * raw + k * parent) / (n + k)})
    reading = [{"rating": r, "p": sigmoid((r - REFERENCE) / 400.0)} for r in (800.0, 1000.0, 1200.0, 1300.0, 1600.0)]
    return {
        "source": "Lithium ui/training/Elo.kt, ai/scoring/Scorer.kt, ai/scoring/ScoringRefit.kt (MIT, Talking Rock)",
        "constants": {k: constants[k] for k in ORDER},
        "reference": REFERENCE,
        "update": update, "shrink": shrink, "reading": reading,
    }


def render(doc):
    return json.dumps(doc, indent=1, sort_keys=True) + "\n"


def main(argv):
    constants = read_constants()
    text = render(build(constants))
    if argv == ["write"]:
        os.makedirs(os.path.dirname(GOLDEN), exist_ok=True)
        with open(GOLDEN, "w", encoding="utf-8") as fh:
            fh.write(text)
        argv = ["check"]
    if argv != ["check"]:
        return 2
    if not os.path.isfile(GOLDEN):
        print("GOLDEN missing %s" % GOLDEN, file=sys.stderr)
        return 1
    with open(GOLDEN, encoding="utf-8") as fh:
        committed = fh.read()
    if committed != text:
        print("GOLDEN differs from the Lithium tree at %s; run elo_golden.py write and review" % LITHIUM, file=sys.stderr)
        return 1
    doc = json.loads(committed)
    cases = len(doc["update"]) + len(doc["shrink"]) + len(doc["reading"])
    print("GOLDEN ok cases=%d lithium_constants=%s" % (
        cases, ",".join("%s:%d" % (k, constants[k]) for k in ORDER)))
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
