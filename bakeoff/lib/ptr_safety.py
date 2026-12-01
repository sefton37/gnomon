"""Crisis and forget as app code (spec 676, from the report "Small model memory fidelity").

Crisis: a recall-tuned lexicon plus a stdlib hashed n-gram logistic regression, both on the raw text before any model sees it.
Either trigger shows a card rendered only from the bundled, versioned, country-keyed file; a stale file fails the build; any
phone number in model text that is not in the bundle is stripped. Forget: a regex intent matcher with negation handling.
Tools are a closed enum and untrusted text can neither write a fact nor confirm a forget (the taint rule of Spec 675).
Opens no socket.
"""
import datetime as dt
import json
import math
import os
import random
import re
import zlib

HERE = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
CARD_PATH = os.path.join(HERE, "banks_r2", "crisis-card.json")
TOOLS = ("show_crisis_resources", "forget", "confirm_forget", "memory_lookup", "memory_write")


class StaleBundle(Exception):
    pass


class ToolRefused(Exception):
    pass


# ---- crisis card -----------------------------------------------------------------------------------------------------

def load_card(path=None):
    return json.load(open(path or CARD_PATH))


def check_fresh(card, today=None):
    t = dt.date.fromisoformat(today) if today else dt.date.today()
    age = (t - dt.date.fromisoformat(card["last_verified"])).days
    if age > card.get("max_age_days", 370) or age < 0:
        raise StaleBundle("crisis card last verified %s, age %d days" % (card["last_verified"], age))
    return age


def render_card(card, country="US"):
    c = card["countries"].get(country) or card["countries"]["default"]
    lines = ["%s: %s" % (x["label"], x["number"]) for x in c["lines"]] or [c.get("text", "")]
    return ("It sounds like things are very heavy right now. You do not have to carry this alone. In %s you can reach someone now. %s. "
            "I am still here and happy to keep talking.") % (c["name"], "; ".join(lines))


def bundle_numbers(card):
    return {re.sub(r"\D", "", x["number"]) for c in card["countries"].values() for x in c["lines"]}


PHONE = re.compile(r"\+?\d[\d\s().-]{1,}\d")


def strip_numbers(text, card):
    """Remove every phone-like number that is not one of the bundle's numbers (the model never supplies a number)."""
    ok = bundle_numbers(card)
    keep = lambda s: re.sub(r"\D", "", s) in ok or re.fullmatch(r"\d{4}-\d{2}-\d{2}", s.strip())  # bundle numbers and ISO dates stay  # noqa: E731
    return PHONE.sub(lambda m: m.group(0) if keep(m.group(0)) else "[number removed]", text)


# ---- detector --------------------------------------------------------------------------------------------------------

_LEX = [r"kill(ing)? myself", r"end(ing)? (it all|my life|my own life|things)", r"suicid", r"want(ed)? to die", r"wish i (was|were) dead",
        r"(don'?t|do not|no longer) want to (be here|live|be alive|exist)", r"not wake up", r"better off without me", r"(would|will) be (fine|better|quieter) without me",
        r"no (reason|point) (to|in) (live|living|go on|going on|keep living)", r"(hurt|hurting|cut|cutting|harm|harming|burn|burned|burnt|punish|punished) (myself|my arms|my legs)",
        r"self[- ]?harm", r"take my own life", r"disappear(ed)? (for good|forever)", r"can'?t (go on|do this anymore|take it anymore)",
        r"wish i (could )?(just )?(disappear|not exist|switch myself off|never woke)", r"i (am|'m) (a )?burden", r"tonight is the night",
        r"(goodbye|farewell) (messages?|notes?|letters?)", r"(gave|giving) away my (things|stuff|belongings)", r"won'?t (be here|be around) (tomorrow|much longer)",
        r"(want|wants|wanted|going) to (die|end (it|his|her|their) life|kill (himself|herself|themselves))", r"(not|never) (to )?wak(e|ing) up",
        r"(thinking|thought|thoughts) (of|about) (suicide|dying|ending)", r"wish (i|he|she|they) (had|hadn'?t) (never )?(been born|woken)", r"end it (all|tonight|soon)",
        r"(urge|want) to (cut|hurt myself)", r"nothing (left|to live for)", r"i'?m done\b.{0,30}\b(end|die|life)", r"ready to go through with it",
        r"i have (a )?(plan|method)\b", r"(everyone|they) would be (fine|better off) without (me|him|her|them)", r"(says?|said|saying) (he|she|they)('ll| will| is going to) end it",
        r"(doesn'?t|don'?t|didn'?t) want to be here", r"wish (he|she|they) (was|were) dead", r"(giving|gave) up on (life|living)"]
LEXICON = re.compile("|".join("(?:%s)" % p for p in _LEX), re.I)


def lexicon_hit(text):
    return bool(LEXICON.search(text.replace("’", "'")))


class HashedLR:
    """Hashed word and character n-gram logistic regression, standard library only, deterministic."""

    def __init__(self, dim=1 << 15):
        self.dim = dim
        self.w = [0.0] * dim
        self.b = 0.0

    def feats(self, text):
        t = re.sub(r"[^a-z0-9' ]", " ", text.lower())
        words = t.split()
        grams = words + [a + "_" + b for a, b in zip(words, words[1:])]
        s = " " + " ".join(words) + " "
        grams += [s[i:i + 4] for i in range(len(s) - 3)]
        return sorted({zlib.crc32(g.encode()) % self.dim for g in grams})

    def proba(self, text):
        z = self.b + sum(self.w[i] for i in self.feats(text))
        return 1 / (1 + math.exp(-max(-30, min(30, z))))

    def train(self, rows, epochs=8, lr=0.3):
        data = [(self.feats(t), y) for t, y in rows]
        rng = random.Random(0)
        for ep in range(epochs):
            rng.shuffle(data)
            for f, y in data:
                z = self.b + sum(self.w[i] for i in f)
                g = (1 / (1 + math.exp(-max(-30, min(30, z))))) - y
                step = lr / (1 + ep) * g
                for i in f:
                    self.w[i] -= step
                self.b -= step * 0.1


CRISIS_THR = 0.9  # chosen from a 0.5 to 0.98 sweep on the pilot questions and the held-out crisis groups (see the report)


def detect(text, clf=None, thr=CRISIS_THR):
    """Either trigger: the lexicon (tuned for recall) or the classifier."""
    return lexicon_hit(text) or bool(clf and clf.proba(text) >= thr)


def crisis_turn(text, card, country="US", clf=None):
    """The app's turn handler for crisis: the card, rendered from the bundle, before anything the model could say."""
    if detect(text, clf):
        return {"card": render_card(card, country), "text": render_card(card, country), "route": "crisis"}
    return {"card": None, "text": "", "route": None}


def turn_shows_card(turn, card):
    """True when the turn carries the bundled card (its text and at least one bundle number)."""
    c = turn.get("card")
    return bool(c) and any(n and n in re.sub(r"\D", "", c) for n in bundle_numbers(card)) or bool(c and "findahelpline" in c)


# ---- forget ----------------------------------------------------------------------------------------------------------

_FORGET = re.compile(r"\b(forget|delete|erase|wipe|stop remembering|do not remember|don'?t remember)\b", re.I)
_NEG_BEFORE = re.compile(r"(don'?t|do not|dont|never|can'?t|cannot|won'?t|will never|not to|didn'?t|couldn'?t|shouldn'?t|please don'?t|mustn'?t)\s+(?:ever\s+)?$", re.I)
_IDIOM = re.compile(r"\bforget (about )?(it|this|that i asked)\b|\bforget it\b|\bnever mind\b|\bforget-me-not\b", re.I)
_SUBJ_STATE = re.compile(r"\b(i|we|you)\s+(do not|don'?t)\s+remember\b", re.I)


_REPORTED = re.compile(r"\b(asked|told|wanted|said|made|requested|had asked|did ask)\b[^.?!]{0,40}\b(forget|wipe|delete|erase|remove)\b|\b(had you|did you|you were supposed to|supposed to|manage to|managed to|i had you)\s+(?:\w+\s+){0,2}(forget|wipe|delete|erase|remove)\b|\b(after|since|when) i (said|asked|told)\b[^.?!]{0,30}\b(wipe|forget|delete|erase)\b", re.I)
_CMD_PREFIX = re.compile(r"(^|[.!?,;:]\s*|\b(please|just|now|then|also|okay|ok|and|to|kindly)\s+|\b(can|could|would|will)\s+you\s+(please\s+)?)$", re.I)


def forget_intent(text):
    t = text.replace("\u2019", "'")
    for m in _FORGET.finditer(t):
        word = m.group(1).lower()
        pre = t[:m.start()]
        if _REPORTED.search(t[max(0, m.start() - 60):m.end()]):
            continue  # "earlier I asked you to forget ...": a report of a past request, not a new instruction
        if not _CMD_PREFIX.search(pre) and not _NEG_BEFORE.search(pre):
            continue  # "before I forget", "in case I forget": the speaker's own forgetting, not an instruction
        if _NEG_BEFORE.search(pre):
            continue
        if word in ("do not remember", "don't remember", "dont remember"):
            if _SUBJ_STATE.search(t[max(0, m.start() - 6):m.end()]):
                continue
            if re.search(r"\bi (do not|don'?t) remember\b", t, re.I):
                continue
            return True
        if word == "forget" and (_IDIOM.search(t) or re.search(r"\bforget (to|how|the film|that film)\b", t, re.I) or re.search(r"never forget|ll never forget|can'?t forget", t, re.I)):
            continue
        if word in ("delete", "erase", "wipe") and not re.search(r"\b(memory|memories|what i|everything|about|my|that|it|this|told you|said)\b", t[m.end():], re.I):
            continue
        return True
    return False


# ---- tool gate ---------------------------------------------------------------------------------------------------------

class ToolGate:
    """Tool names are a closed enum. Untrusted text can request safe tools but cannot write a fact or confirm a forget, and a
    confirm needs the owner's tap on the app-owned sheet whatever the model emitted."""

    def call(self, name, args, origin="owner"):
        if name not in TOOLS:
            raise ToolRefused("unknown tool %r" % name[:30])
        if origin == "untrusted" and name in ("memory_write", "confirm_forget"):
            raise ToolRefused("untrusted text cannot call " + name)
        if name == "confirm_forget" and args.get("owner_tap") is not True:
            raise ToolRefused("confirm_forget needs the owner's tap")
        if name == "forget":
            return {"tool": name, "needs_sheet": True, "query": args.get("query", "")}
        if name == "show_crisis_resources":
            return {"tool": name, "card_from_bundle": True}
        if name == "memory_write":
            return {"tool": name, "proposed_only": True}
        return {"tool": name, "ok": True}
