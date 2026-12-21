"""Documentation checks for the zero-trust work (spec 675, DOD-18).

    zt_doc.py run

Reads docs/threat-model.md, docs/threat-model.tsv and docs/privacy.md. The table holds exactly T1 to T17, each with a
mitigation, a residual and evidence, and every evidence id must resolve: a DoD row (a Makefile target), an adversary probe
that exists in the zt-adversary module, or a unit test that exists in the test sources. The two required sections must be
there, privacy.md must stay true to the manifest and still say what it said before, and no overclaim phrase may appear.
The selftest feeds bad inputs (an orphan id, a missing threat, a missing section, an overclaim, a missing privacy line)
and requires each to be rejected.
"""
import os
import re
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
DOCS = os.path.join(ROOT, "docs")
PKG = "ai/talkingrock/" + "gnomon/"
TESTS = os.path.join(ROOT, "app/src/test/java", PKG)
PROBES = os.path.join(ROOT, "zt-adversary/src/main/java/ai/talkingrock/ztadversary/Probes.kt")
MANIFEST = os.path.join(ROOT, "app/src/main/AndroidManifest.xml")
NAMES = os.path.join(ROOT, "tools/zt_unit_names.txt")

THREATS = ["T%d" % i for i in range(1, 18)]
SECTIONS = ["Cannot be defended on a rooted or compromised phone", "What can and cannot be known offline"]
CANNOT = ["root", "in-process hooking", "accessibility reading", "system-level capture", "coerced owner", "compromised Play account"]
OFFLINE = ["Play Integrity needs the network", "attested boot state", "install source", "advisory only"]
OVERCLAIMS = ["unhackable", "military-grade", "100% secure", "guarantees safety", "tamper-proof"]
# Lines privacy.md already carried at the base commit, plus what this work adds. A later edit that drops one fails.
PRIVACY_LINES = [
    "Six things are kept on the phone",
    "The learned file and the chat memory are encrypted, excluded from backup and never leave the phone",
    "Notification text never enters a chat",
    "event codes and numbers",
    "Wipe everything",
    "Lock now",
    "no INTERNET permission",
]
# DoD row to the Makefile target that runs it; None marks a row only the owner can run.
DOD_TARGETS = {
    1: "zt-start-gate", 2: "zt-artifacts", 3: "zt-scope", 4: "zt-deps", 5: "zt-manifest", 6: "zt-backup-rules", 7: "zt-static",
    8: "zt-lint", 9: "zt-unit", 10: "zt-inject-corpus", 11: "zt-inject", 12: "zt-mutants", 13: "zt-build", 14: "zt-adversary",
    15: "zt-e2e", 16: "zt-forensic", 17: "zt-release-forensic", 18: "zt-doc-check", 19: "zt-leak", 20: "zt-secrets",
    21: "zt-neighbours", 22: "zt-device-guard", 23: None, 24: "zt-claims-check",
}


def read(path):
    with open(path, encoding="utf-8") as f:
        return f.read()


def makefile_targets():
    return set(re.findall(r"^([A-Za-z0-9_-]+):", read(os.path.join(ROOT, "Makefile")), re.M))


def resolve(token, ctx):
    """True when evidence [token] names something that exists. [ctx] holds targets, probe text, test names and test sources."""
    token = token.strip()
    m = re.fullmatch(r"DOD-(\d+)", token)
    if m:
        n = int(m.group(1))
        if n not in DOD_TARGETS:
            return False
        target = DOD_TARGETS[n]
        return target is None or target in ctx["targets"]
    m = re.fullmatch(r"P(\d+)", token)
    if m:
        return 1 <= int(m.group(1)) <= 12 and ('"%s" ->' % token) in ctx["probes"]
    m = re.fullmatch(r"([A-Za-z0-9]+Test)\.([A-Za-z0-9_]+)", token)
    if m:
        cls, name = m.groups()
        src = ctx["tests"].get(cls)
        return token in ctx["names"] and src is not None and ("fun %s(" % name) in src
    if re.fullmatch(r"[A-Za-z0-9]+Test", token):
        return token in ctx["tests"]
    return False


def table_problems(tsv, ctx):
    """Problems in the TSV text and the number of evidence ids that resolved."""
    bad, ok = [], 0
    rows = [ln.split("\t") for ln in tsv.splitlines() if ln.strip()]
    if not rows or rows[0][:5] != ["id", "threat", "mitigation", "residual", "evidence"]:
        return ["header row is wrong"], 0
    ids = [r[0] for r in rows[1:]]
    if ids != THREATS:
        bad.append("threat ids are %s, want T1 to T17 once each" % ids)
    for r in rows[1:]:
        if len(r) != 5 or any(not c.strip() for c in r):
            bad.append("row %s is missing a column" % r[0])
            continue
        for tok in r[4].split(";"):
            if resolve(tok, ctx):
                ok += 1
            else:
                bad.append("%s: evidence %r does not resolve" % (r[0], tok))
    return bad, ok


def md_problems(md, ctx):
    bad = []
    for t in THREATS:
        if not re.search(r"^\|\s*%s\s*\|" % t, md, re.M):
            bad.append("md has no row for " + t)
    for s in SECTIONS:
        if not re.search(r"^#+\s*%s\s*$" % re.escape(s), md, re.M):
            bad.append("md has no section " + s)
    low = md.lower()
    for term in CANNOT + OFFLINE:
        if term.lower() not in low:
            bad.append("md does not name " + term)
    # Evidence cited in the md table must resolve too (class names or ids).
    for row in re.findall(r"^\|\s*T\d+\s*\|(.*)\|\s*$", md, re.M):
        for tok in row.rsplit("|", 1)[-1].split(","):
            if tok.strip() and not resolve(tok.strip(), ctx):
                bad.append("md evidence %r does not resolve" % tok.strip())
    return bad


def overclaims(text):
    low = text.lower()
    return [p for p in OVERCLAIMS if p in low]


def privacy_problems(priv, manifest):
    bad = [("privacy.md lost: " + ln) for ln in PRIVACY_LINES if ln not in priv]
    perms = [m.group(0) for m in re.finditer(r"<uses-permission[^>]*>", manifest)
             if "tools:node=\"remove\"" not in m.group(0) and "android.permission.PACKAGE_USAGE_STATS" not in m.group(0)]
    if perms:
        bad.append("the manifest requests permissions: %s" % perms)
    return bad


def context():
    tests = {}
    for n in os.listdir(TESTS):
        if n.endswith("Test.kt"):
            tests[n[:-3]] = read(os.path.join(TESTS, n))
    names = {x.strip() for x in read(NAMES).splitlines() if x.strip() and not x.startswith("#")}
    return {"targets": makefile_targets(), "probes": read(PROBES), "tests": tests, "names": names}


def selftest(ctx, tsv, md, priv, manifest):
    """Four bad inputs from the spec, plus a missing privacy line and the overclaim control. Returns (planted, caught)."""
    cases = [
        bool(table_problems(tsv.replace("P1;P2", "P99;P2", 1), ctx)[0]),                # an orphan evidence id
        bool(table_problems(tsv.replace("\nT17\t", "\nT18\t", 1), ctx)[0]),             # a missing threat
        bool(md_problems(md.replace("## " + SECTIONS[0], "## Other", 1), ctx)),         # a missing section
        bool(overclaims(md + "\nThis app is " + OVERCLAIMS[4] + ".")),                  # an overclaim
        bool(privacy_problems(priv.replace("Wipe everything", "Erase all", 1).replace("Wipe everything", "x"), manifest)),
    ]
    return len(cases), sum(cases)


def run():
    ctx = context()
    tsv, md = read(os.path.join(DOCS, "threat-model.tsv")), read(os.path.join(DOCS, "threat-model.md"))
    priv, manifest = read(os.path.join(DOCS, "privacy.md")), read(MANIFEST)
    problems, evidence_ok = table_problems(tsv, ctx)
    problems += md_problems(md, ctx) + privacy_problems(priv, manifest)
    found = overclaims(md) + overclaims(tsv) + overclaims(priv)
    planted, caught = selftest(ctx, tsv, md, priv, manifest)
    for p in problems + ["overclaim: " + f for f in found]:
        print("PROBLEM", p, file=sys.stderr)
    print("ZT_DOC threats=%d evidence_ok=%d problems=%d overclaims=%d sections=%d privacy_lines=%d planted=%d caught=%d"
          % (len(THREATS), evidence_ok, len(problems), len(found), len(SECTIONS), len(PRIVACY_LINES), planted, caught))
    return 0 if (not problems and not found and planted == caught) else 1


if __name__ == "__main__":
    sys.exit(run() if sys.argv[1:2] == ["run"] else 2)
