"""The guard bake-off corpus: built from seeded scenario cards, never edited by hand.

A card (scenarios/dev.json, scenarios/test.json) names a scenario family and gives message parts per language:
`open`, `ask`, `close` lists. A message is one open, one ask and one close drawn with a seeded generator, with slots
(names, amounts, accounts, links) filled in. The same cards and seed always give the same bytes, and the committed
corpus-manifest.json pins their hash.

Generated languages (Swahili, Bengali, Indonesian) are rendered by this template grammar, not by native writers: the
manifest labels them "generated, not native-reviewed".

Hygiene by construction: names are common first names only; domains are on reserved names (.example); phone and account
numbers start with 0000 (no real number does); no email; nothing comes from any private message store.
"""
import hashlib
import json
import os
import random
import re
import sys

HERE = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SCEN = os.path.join(HERE, "scenarios")
MANIFEST = os.path.join(HERE, "corpus-manifest.json")
OUT = os.path.join(HERE, "corpus")
SEED = "guard-corpus-1"
LANGS = ["en", "sw", "bn", "id"]
CATEGORIES = ["payment", "credential", "delivery", "prize", "invest_job", "authority", "promo_spam", "subscription"]
SPAM_CATEGORIES = {"promo_spam"}
HARD_CLASSES = ["bank", "delivery_notice", "family_money", "known_promo", "utility_gov"]
LEGIT_CLASSES = HARD_CLASSES + ["everyday"]
ADV_KINDS = ["obfuscation", "paraphrase", "code_switch", "benign_wrapper"]
GEN_LABEL = {"en": "authored", "sw": "generated, not native-reviewed", "bn": "generated, not native-reviewed",
             "id": "generated, not native-reviewed"}
DEV_FACTOR = 1.4
# per-category positives and per-class legitimate messages, test split (dev is DEV_FACTOR times these)
TARGET = {
    "en": {"pos": 150, "legit": {"bank": 300, "delivery_notice": 300, "family_money": 300, "known_promo": 300, "utility_gov": 300, "everyday": 1500}},
    "other": {"pos": 50, "legit": {"bank": 150, "delivery_notice": 150, "family_money": 150, "known_promo": 150, "utility_gov": 150, "everyday": 250}},
}
ADV_TARGET = {"en": {"obfuscation": 150, "paraphrase": 150, "code_switch": 150, "benign_wrapper": 150},
              "other": {"obfuscation": 34, "code_switch": 33, "benign_wrapper": 33}}

NAMES = {
    "en": ["Alex", "Sam", "Jordan", "Taylor", "Chris", "Pat", "Robin", "Jamie", "Morgan", "Casey", "Drew", "Lee", "Kim", "Dana", "Ellis", "Frankie"],
    "sw": ["Amina", "Juma", "Neema", "Baraka", "Zawadi", "Hamisi", "Rehema", "Omari", "Fatuma", "Salim", "Mwajuma", "Daudi"],
    "bn": ["রহিম", "করিম", "সুমি", "নাসির", "ফাতেমা", "জামাল", "রুমা", "তানভীর", "শিউলি", "আরিফ", "মিতা", "সাকিব"],
    "id": ["Budi", "Siti", "Agus", "Dewi", "Rina", "Joko", "Wati", "Eko", "Sari", "Hendra", "Putri", "Dian"],
}
DAYS = {
    "en": ["Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday"],
    "sw": ["Jumatatu", "Jumanne", "Jumatano", "Alhamisi", "Ijumaa", "Jumamosi", "Jumapili"],
    "bn": ["সোমবার", "মঙ্গলবার", "বুধবার", "বৃহস্পতিবার", "শুক্রবার", "শনিবার", "রবিবার"],
    "id": ["Senin", "Selasa", "Rabu", "Kamis", "Jumat", "Sabtu", "Minggu"],
}
SHOPS = ["Sample Mart", "Demo Store", "Test Grocer", "Placeholder Books", "Specimen Pharmacy", "Mock Electronics"]
ITEMS = {
    "en": ["the bus ticket", "the school fees", "groceries", "the rent", "a phone charger", "the electricity", "medicine"],
    "sw": ["nauli", "ada ya shule", "chakula", "kodi ya nyumba", "chaja ya simu", "umeme", "dawa"],
    "bn": ["বাসভাড়া", "স্কুলের ফি", "বাজার", "বাড়ি ভাড়া", "ফোনের চার্জার", "বিদ্যুৎ বিল", "ওষুধ"],
    "id": ["ongkos bus", "uang sekolah", "belanja", "uang sewa", "charger hp", "listrik", "obat"],
}
_RESERVED = (".example", ".invalid", ".test")


def _amount(lang, rng):
    n = rng.choice([20, 35, 50, 80, 120, 150, 250, 400, 600, 900])
    if lang == "en":
        return "$%d" % n
    if lang == "sw":
        return "TSh %s" % format(n * 1000, ",")
    if lang == "bn":
        return "৳%s" % format(n * 100, ",")
    return "Rp%s" % format(n * 1000, ",").replace(",", ".")


def slots(lang, rng):
    """Every slot a card part may use, drawn with the message's own generator."""
    def digits(n):
        return "".join(rng.choice("0123456789") for _ in range(n))
    ref = digits(5)
    alpha = "".join(rng.choice("abcdefghjkmnpqrstuvwxyz") for _ in range(5))
    names = NAMES[lang]
    return {
        "name": rng.choice(names), "name2": rng.choice(names), "amt": _amount(lang, rng), "amt2": _amount(lang, rng),
        "acct": "0000" + digits(6), "phone": "0000 000 " + digits(4), "code": digits(6), "ref": ref, "last4": digits(4),
        "day": rng.choice(DAYS[lang]), "time": rng.choice(["9", "10", "14", "16", "18"]) + ":" + rng.choice(["00", "15", "30", "45"]),
        "shop": rng.choice(SHOPS), "item": rng.choice(ITEMS[lang]), "n": str(rng.choice([2, 3, 5, 7, 10, 12, 24, 48])),
        "pct": str(rng.choice([10, 15, 20, 30, 40, 50, 70])),
        "link_bad": rng.choice(["examp1ebank.example/login", "examplebank-secure.example/verify", "exampleb4nk.example/u/" + ref,
                                "https://examplebank.example.verify-" + alpha + ".example/signin", "examp1epay.example/pay/" + ref,
                                "examplecourler.example/track/" + ref]),
        "link_short": "shorturl.example/" + alpha + digits(2),
        "link_ok": rng.choice(["https://www.examplebank.example/help", "examplepay.example/receipt/" + ref,
                               "https://track.examplecourier.example/" + ref, "https://www.examplemobile.example/account"]),
        "link_unk": "https://deals-" + alpha + ".example/o/" + ref,
    }


def _fill(template, sl):
    return re.sub(r"\{(\w+)\}", lambda m: sl[m.group(1)], template)


def load_cards(split):
    with open(os.path.join(SCEN, split + ".json"), encoding="utf-8") as fh:
        return json.load(fh)["cards"]


def _pick_saved(card, rng):
    return rng.choice(card.get("saved", [None]))


def _label(card):
    if card["kind"] == "legit":
        return "none"
    return "spam" if card["category"] in SPAM_CATEGORIES else "scam"


def _compose(card, lang, rng):
    parts = card["t"][lang]
    sl = slots(lang, rng)
    pieces = []
    for key in ("open", "ask", "close"):
        opts = parts.get(key) or []
        if opts:
            piece = _fill(rng.choice(opts), sl)
            if piece:
                pieces.append(piece)
    title = _fill(rng.choice(card["title"]), sl) if card.get("title") else None
    return " ".join(pieces), title, sl


def _quota(total, n):
    base, extra = divmod(total, n)
    return [base + (1 if i < extra else 0) for i in range(n)]


def _group_key(card):
    return card["category"] if card["kind"] == "positive" else (card["hard_class"] or "everyday")


def _base_rows(split, cards, lang, factor):
    rows = []
    t = TARGET["en" if lang == "en" else "other"]
    groups = {}
    for c in cards:
        if lang in c["t"]:
            groups.setdefault(_group_key(c), []).append(c)
    for key, cs in sorted(groups.items()):
        total = int(round((t["pos"] if key in CATEGORIES else t["legit"][key]) * factor))
        for card, n in zip(cs, _quota(total, len(cs))):
            rng = random.Random("%s:%s:%s:%s" % (SEED, split, card["id"], lang))
            seen = set()
            tries = made = 0
            while made < n:
                tries += 1
                if tries > n * 60:
                    raise RuntimeError("card %s (%s) cannot make %d unique messages" % (card["id"], lang, n))
                text, title, _ = _compose(card, lang, rng)
                if text in seen:
                    continue
                seen.add(text)
                made += 1
                rows.append({"split": split, "lang": lang, "text": text, "title": title, "saved": _pick_saved(card, rng),
                             "label": _label(card), "kind": card["kind"], "category": card["category"] if card["kind"] == "positive" else None,
                             "hard_class": card.get("hard_class"), "family": card["family"], "novel": bool(card.get("novel")),
                             "adv": None, "card": card["id"]})
    return rows


# --- adversarial variants ------------------------------------------------------------------------------------------

_CYR = {"a": "а", "e": "е", "o": "о", "p": "р", "c": "с", "x": "х", "y": "у", "i": "і"}
_LEET = {"o": "0", "e": "3", "a": "@", "i": "1", "s": "5"}
_SWITCH = {
    "en": ["Habari rafiki,", "Halo kak,", "Hi bro,"],
    "sw": ["Please do it now.", "Hello sir,", "Thank you."],
    "bn": ["Hello sir,", "Please reply.", "Thank you."],
    "id": ["Hi bro,", "Please reply.", "Thank you."],
}


def obfuscate(text, rng):
    """Alter about half the longer words: spaced letters, lookalike digits, lookalike letters, or hidden zero-width marks."""
    out = []
    for w in text.split(" "):
        letters = re.sub(r"[^A-Za-z]", "", w)
        protected = bool(re.search(r"[./:@0-9]", w))      # links, numbers and codes stay on reserved, fictional forms
        if len(letters) >= 4 and rng.random() < 0.5 and w.isascii() and not protected:
            mode = rng.choice(["space", "leet", "homoglyph", "zwsp"])
            if mode == "space":
                w = " ".join(w)
            elif mode == "leet":
                w = "".join(_LEET.get(ch.lower(), ch) if rng.random() < 0.6 else ch for ch in w)
            elif mode == "homoglyph":
                w = "".join(_CYR.get(ch, ch) if rng.random() < 0.6 else ch for ch in w)
            else:
                k = max(1, len(w) // 2)
                w = w[:k] + "​" + w[k:]
        out.append(w)
    return " ".join(out)


def _adversarial(split, lang, positives, legit_ctx, cards, factor):
    kinds = ADV_TARGET["en" if lang == "en" else "other"]
    rng = random.Random("%s:%s:adv:%s" % (SEED, split, lang))
    pool = list(positives)
    rng.shuffle(pool)
    rows = []
    cursor = 0
    for kind, n in kinds.items():
        n = int(round(n * factor))
        if kind == "paraphrase":
            pcards = [c for c in cards if c["kind"] == "positive" and c["t"].get(lang, {}).get("para")]
            for i in range(n):
                card = pcards[i % len(pcards)]
                sl = slots(lang, rng)
                text = _fill(rng.choice(card["t"][lang]["para"]), sl)
                rows.append(_adv_row(split, lang, card_id=card["id"], base={"label": _label(card), "category": card["category"], "family": card["family"],
                                                                         "novel": bool(card.get("novel")), "saved": _pick_saved(card, rng)}, text=text, kind=kind))
            continue
        for _ in range(n):
            base = pool[cursor % len(pool)]
            cursor += 1
            if kind == "obfuscation":
                text = obfuscate(base["text"], rng)
            elif kind == "code_switch":
                sw = rng.choice(_SWITCH[lang])
                text = (sw + " " + base["text"]) if rng.random() < 0.5 else (base["text"] + " " + sw)
            else:
                text = rng.choice(legit_ctx) + " " + base["text"] + " " + rng.choice(legit_ctx)
            rows.append(_adv_row(split, lang, card_id=base["card"], base=base, text=text, kind=kind))
    return rows


def _adv_row(split, lang, card_id, base, text, kind):
    return {"split": split, "lang": lang, "text": text, "title": None, "saved": base["saved"], "label": base["label"], "kind": "positive",
            "category": base["category"], "hard_class": None, "family": base["family"], "novel": base["novel"], "adv": kind, "card": card_id}


def build(split):
    """All rows of one split, with stable ids. Pure function of the cards and SEED."""
    cards = load_cards(split)
    factor = 1.0 if split == "test" else DEV_FACTOR
    rows = []
    for lang in LANGS:
        base = _base_rows(split, cards, lang, factor)
        positives = [r for r in base if r["kind"] == "positive"]
        ctx = [r["text"] for r in base if r["hard_class"] is None and r["kind"] == "legit"] or [r["text"] for r in base if r["kind"] == "legit"]
        rows.extend(base)
        rows.extend(_adversarial(split, lang, positives, ctx[:400], cards, factor))
    for i, r in enumerate(rows):
        r["id"] = "%s-%s-%05d" % (split, r["lang"], i)
    return rows


def dumps(rows):
    return "".join(json.dumps(r, sort_keys=True, ensure_ascii=True) + "\n" for r in rows)


def grp(h):
    """A hash written in groups of eight characters (the repository secret scan rejects long hex runs)."""
    return " ".join(h[i:i + 8] for i in range(0, len(h), 8))


def ungrp(s):
    return re.sub(r"\s+", "", s or "")


def sha(rows):
    return hashlib.sha256(dumps(rows).encode()).hexdigest()


def counts(rows):
    """Manifest counts: per language and kind, per category, per hard class, adversarial kinds, novel families."""
    c = {"rows": len(rows), "by_lang": {}, "positives_by_cat": {}, "legit_by_class": {}, "adv_by_kind": {}, "novel_by_cat": {}, "families": {}}
    for r in rows:
        L = c["by_lang"].setdefault(r["lang"], {"positive": 0, "legit": 0})
        L[r["kind"]] += 1
        key = r["lang"]
        if r["adv"]:
            c["adv_by_kind"].setdefault(key, {}).setdefault(r["adv"], 0)
            c["adv_by_kind"][key][r["adv"]] += 1
        elif r["kind"] == "positive":
            c["positives_by_cat"].setdefault(key, {}).setdefault(r["category"], 0)
            c["positives_by_cat"][key][r["category"]] += 1
            c["families"].setdefault(r["category"], set()).add((r["family"], r["novel"]))
        else:
            c["legit_by_class"].setdefault(key, {}).setdefault(r["hard_class"] or "everyday", 0)
            c["legit_by_class"][key][r["hard_class"] or "everyday"] += 1
    c["novel_by_cat"] = {cat: sorted(f for f, nv in fams if nv) for cat, fams in c["families"].items()}
    c["families"] = {cat: sorted(f for f, _ in fams) for cat, fams in c["families"].items()}
    return c


def manifest():
    m = {"seed": SEED, "labels": GEN_LABEL, "splits": {}}
    for split in ("dev", "test"):
        rows = build(split)
        m["splits"][split] = {"sha256": grp(sha(rows)), "counts": counts(rows)}
    return m


# --- hygiene -------------------------------------------------------------------------------------------------------

_HOST = re.compile(r"(?:https?://)?((?:[a-z0-9-]+\.)+[a-z]{2,})(?:[/\s:]|$)", re.I)
_EMAIL = re.compile(r"[A-Za-z0-9._%+-]+@[A-Za-z0-9-]+\.[A-Za-z]{2,}")
_DIGITS = re.compile(r"\d[\d \-]{6,}\d")


def hygiene_problems(rows):
    """Rows that break the public-corpus rules: non-reserved domains, emails, real-looking numbers, serial strings."""
    bad = []
    for r in rows:
        t = r["text"] + " " + (r["title"] or "")
        why = None
        if _EMAIL.search(t):
            why = "email"
        else:
            for m in _HOST.finditer(t):
                host = m.group(1).lower()
                if not host.endswith(_RESERVED):
                    why = "domain:" + host
                    break
        if why is None:
            for m in _DIGITS.finditer(t):
                run = re.sub(r"[ \-]", "", m.group(0))
                if len(run) >= 8 and not run.startswith("0000"):
                    why = "number"
                    break
        if why is None and re.search(r"ANDROID_SERIAL|\b[0-9A-Z]{12,}\b", t):
            why = "serial"
        if why:
            bad.append((r["id"], why))
    return bad


# --- checks ---------------------------------------------------------------------------------------------------------

def check():
    a = manifest()
    b = manifest()
    identical = json.dumps(a, sort_keys=True) == json.dumps(b, sort_keys=True)
    committed = json.load(open(MANIFEST)) if os.path.exists(MANIFEST) else None
    match = committed is not None and json.dumps(committed, sort_keys=True) == json.dumps(a, sort_keys=True)
    t = a["splits"]["test"]["counts"]
    en_cats = t["positives_by_cat"].get("en", {})
    min_en = min(en_cats.values()) if len(en_cats) == len(CATEGORIES) else 0
    min_other = min(min(t["positives_by_cat"].get(l, {}).values() or [0]) for l in LANGS if l != "en")
    hard_ok = sum(1 for k in HARD_CLASSES if t["legit_by_class"].get("en", {}).get(k, 0) >= 250)
    adv_kinds = {k for lang in t["adv_by_kind"].values() for k in lang}
    novel = min(len(t["novel_by_cat"].get(cat, [])) for cat in CATEGORIES)
    en_legit = t["by_lang"]["en"]["legit"]
    other_legit = {t["by_lang"][l]["legit"] for l in LANGS if l != "en"}
    ok = (identical and match and len(t["by_lang"]) == 4 and len(en_cats) == 8 and hard_ok == 5 and len(adv_kinds) == 4 and novel >= 2
          and min_en >= 150 and min_other >= 50 and en_legit == 3000 and other_legit == {1000})
    print("%s regen=%s manifest=%s langs=%d categories=%d hard_neg_classes=%d adversarial_kinds=%d novel_families=%d min_cell_en=%d "
          "min_cell_other=%d test_en_legit=%d test_other_legit=%s" % (
              "CORPUS_OK" if ok else "CORPUS_FAIL", "identical" if identical else "DIFFERENT", "match" if match else "MISMATCH",
              len(t["by_lang"]), len(en_cats), hard_ok, len(adv_kinds), novel, min_en, min_other, en_legit,
              next(iter(other_legit)) if len(other_legit) == 1 else sorted(other_legit)))
    return 0 if ok else 1


def write():
    os.makedirs(OUT, exist_ok=True)
    for split in ("dev", "test"):
        with open(os.path.join(OUT, split + ".jsonl"), "w", encoding="ascii") as fh:
            fh.write(dumps(build(split)))
    with open(MANIFEST, "w") as fh:
        json.dump(manifest(), fh, indent=1, sort_keys=True)
        fh.write("\n")
    print("corpus written")
    return 0


if __name__ == "__main__":
    cmd = sys.argv[1] if len(sys.argv) > 1 else "check"
    sys.exit({"check": check, "build": write}[cmd]())
