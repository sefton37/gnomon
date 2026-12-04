"""Independent reading of the guard pattern pack (guard/pack/guard-pack-v1.json).

The Kotlin engine validates a pack when it loads it. This checker is a second, separate reading in Python, so a flaw in
one reader is not the only guard. It checks the shipped pack, then plants six bad packs (a regular-expression entry,
an entry that vouches for a sender, an entry with no provenance, a duplicate id, an oversize pack and an unknown schema
version) and requires every one to be rejected.

Output: PACK_OK version=<n> languages=<n> controls=<k>/6
"""
import copy
import json
import os
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
PACK = os.path.join(ROOT, "guard", "pack", "guard-pack-v1.json")
MAX_BYTES = 150 * 1024
FAMILIES = {"payment", "credential", "otp_share", "urgency", "template", "prize", "authority", "subscription", "promo"}
LICENCES = {"CC0-1.0", "CC-BY-4.0", "CC-BY-3.0", "MIT", "APACHE-2.0", "PUBLIC-DOMAIN"}
REGEX_CHARS = set("[](){}|\\^$+?")
LANGS = {"en", "sw", "bn", "id"}


def problems(raw):
    """Everything wrong with the pack text `raw`, as short codes (empty list when it is acceptable)."""
    out = []
    if len(raw.encode("utf-8")) > MAX_BYTES:
        return ["oversize"]
    try:
        pack = json.loads(raw)
    except ValueError:
        return ["malformed"]
    if not isinstance(pack, dict):
        return ["malformed"]
    if pack.get("schema") != 1:
        out.append("schema")
    if not isinstance(pack.get("version"), int) or pack["version"] < 1:
        out.append("version")
    entries = pack.get("entries")
    if not isinstance(entries, list) or not entries:
        return out + ["entries"]
    seen = set()
    langs = set()
    for e in entries:
        if not isinstance(e, dict):
            out.append("entry")
            continue
        if not e.get("id") or e["id"] in seen:
            out.append("duplicate_id" if e.get("id") else "entry")
        seen.add(e.get("id"))
        langs.add(e.get("lang"))
        if e.get("family") not in FAMILIES:
            out.append("family")
        src = e.get("source")
        ok_source = src == "authored"
        if isinstance(src, str) and src.startswith("public:"):
            parts = src.split(":")
            ok_source = len(parts) == 3 and bool(parts[1]) and parts[2].upper() in LICENCES
        if not ok_source:
            out.append("provenance")
        phrase = e.get("phrase")
        if not isinstance(phrase, str) or not phrase.strip():
            out.append("entry")
        elif set(phrase) & REGEX_CHARS or ".*" in phrase or ".+" in phrase:
            out.append("regex")
        elif any("*" in w and w not in ("*", "**") for w in phrase.split()):
            out.append("regex")
        if not isinstance(e.get("weight"), int) or not 1 <= e["weight"] <= 3:
            out.append("weight")
    shipped = pack.get("shipped_languages")
    if not isinstance(shipped, list) or not set(shipped) <= langs:
        out.append("shipped_languages")
    if langs != LANGS:
        out.append("languages")
    return sorted(set(out))


def planted(pack):
    """Six single-flaw copies of the pack, each named for the flaw."""
    bad = {}
    p = copy.deepcopy(pack)
    p["entries"][0]["phrase"] = "send (money|cash).*now"
    bad["regex"] = p
    p = copy.deepcopy(pack)
    p["entries"][0]["family"] = "sender_safe"
    bad["vouches"] = p
    p = copy.deepcopy(pack)
    del p["entries"][0]["source"]
    bad["no_provenance"] = p
    p = copy.deepcopy(pack)
    p["entries"][1]["id"] = p["entries"][0]["id"]
    bad["duplicate_id"] = p
    p = copy.deepcopy(pack)
    p["pad"] = "x" * (MAX_BYTES + 10)
    bad["oversize"] = p
    p = copy.deepcopy(pack)
    p["schema"] = 2
    bad["schema"] = p
    return bad


def main(argv=None):
    argv = sys.argv[1:] if argv is None else argv
    path = argv[0] if argv else PACK            # a pack path may be given (round 2 checks guard-pack-v2.json); the default is v1
    with open(path, encoding="utf-8") as fh:
        raw = fh.read()
    found = problems(raw)
    if found:
        print("PACK_BAD", ",".join(found))
        return 1
    pack = json.loads(raw)
    caught = sum(1 for p in planted(pack).values() if problems(json.dumps(p, ensure_ascii=False)))
    langs = len({e["lang"] for e in pack["entries"]})
    print("PACK_OK version=%d languages=%d controls=%d/6" % (pack["version"], langs, caught))
    return 0 if caught == 6 else 1


if __name__ == "__main__":
    sys.exit(main())
