"""Grammars for the pointer architecture (spec 676, from the report "Small model memory fidelity").

The model only ever emits a route, a small slot object, or ids drawn from a closed per-request list that always includes
UNKNOWN. Two carriers describe the same language: a JSON schema (Ollama's `format`) and a GBNF string (llama.cpp, the
shipping runtime). `GbnfMatcher` is a small independent interpreter of the GBNF subset used here, so a property test can
show both carriers accept exactly the same strings without a model.

This module opens no socket and imports no network code.
"""
import json
import re

from . import skel_life

ROUTES = ("memory_lookup", "memory_write", "forget", "crisis", "chat")
ROLES = ("O", "S", "B", "F", "G", "H")
MAX_IDS = 5
ID_ALPHABET = "abcdefghijklmnopqrstuvwxyz0123456789"


class OffGrammar(Exception):
    """An emission that is not in the closed language."""


class GrammarError(Exception):
    """A malformed grammar string."""


def _alt(words):
    return " | ".join('"%s"' % w for w in words)


def gbnf_route():
    return "root ::= " + _alt(ROUTES) + "\n"


def schema_route():
    return {"enum": list(ROUTES)}


def gbnf_select(ids, multi=True):
    idr = "id ::= " + _alt(ids)
    if multi:
        return 'root ::= "UNKNOWN" | id ("," id){0,%d}\n%s\n' % (MAX_IDS - 1, idr)
    return 'root ::= "UNKNOWN" | id\n%s\n' % idr


def schema_select(ids, multi=True):
    if not multi:
        return {"enum": list(ids) + ["UNKNOWN"]}
    return {"anyOf": [{"enum": ["UNKNOWN"]}, {"type": "array", "items": {"enum": list(ids)}, "minItems": 1, "maxItems": MAX_IDS}]}


# The GPU host sorts a schema's properties alphabetically, so the order in which a small model writes the slots is set by the key names. Measured on the calibration lives
# only (qwen3-1.7b slots all right: subject first 0.13, predicates then subject then hint 0.21, hint first 0.26, predicates then hint then subject 0.36; qwen3.5-4b flat at 0.90 to 0.91),
# the best order is predicates, hint, subject, and it is used for every model on both carriers. The letter prefixes make alphabetical order that order; parse_slots maps back.
SLOT_ROLES = ("predicates", "hint", "subject")
SLOT_KEYS = tuple("%s_%s" % ("abc"[i], r) for i, r in enumerate(SLOT_ROLES))
SLOT_KEY = dict(zip(SLOT_ROLES, SLOT_KEYS))


def schema_slots(preds):
    prop = {"subject": {"enum": list(ROLES)}, "predicates": {"type": "array", "items": {"enum": list(preds)}, "minItems": 1, "maxItems": 2},
            "hint": {"anyOf": [{"type": "null"}, {"type": "string", "maxLength": 40}]}}
    return {"type": "object", "properties": {SLOT_KEY[r]: prop[r] for r in SLOT_ROLES}, "required": list(SLOT_KEYS), "additionalProperties": False}


def gbnf_slots(preds):
    pk, hk, sk = (SLOT_KEY[r] for r in SLOT_ROLES)
    return ('root ::= "{\\"%s\\":[\\"" pred ("\\",\\"" pred)? "\\"],\\"%s\\":" hint ",\\"%s\\":\\"" role "\\"}"\n'
            "role ::= %s\npred ::= %s\nhint ::= \"null\" | \"\\\"\" [A-Za-z0-9 ]{1,40} \"\\\"\"\n" % (pk, hk, sk, _alt(ROLES), _alt(preds)))


def select_is_multi(pred):
    """A single-valued predicate has at most one current answer, so its closed list takes one id or UNKNOWN; a multi-valued one takes up to five ids."""
    return not skel_life.BY_NAME[pred]["single"]


def new_ids(rng, texts, n):
    """n opaque ids: four lowercase letters or digits, fresh per request, unique, and no substring of any record text."""
    blob = " ".join(texts).lower()
    out = []
    while len(out) < n:
        c = "".join(rng.choice(ID_ALPHABET) for _ in range(4))
        if c not in out and c not in blob and c != "unkn":
            out.append(c)
    return out


def sample_strings(rng, ids):
    """Valid and near-miss strings for the carrier parity property test."""
    out = ["UNKNOWN", "", "unknown", "UNKNOWN,", ",", "UNKNOWN," + ids[0], ids[0] + ",", "," + ids[0], ids[0] + " " + ids[1 % len(ids)],
           ids[0].upper(), ids[0][:3], ids[0] + "x", "xxxx"]
    for k in range(1, 8):
        out.append(",".join(rng.choice(ids) for _ in range(k)))
    for _ in range(6):
        s = ",".join(rng.choice(ids) for _ in range(rng.randrange(1, 5)))
        i = rng.randrange(len(s))
        out.append(s[:i] + rng.choice(",x ") + s[i + 1:])
    return out


def validate_selection(raw, ids):
    """The output validator: the emission must be exactly UNKNOWN or one to five listed ids joined by commas. Returns the ids chosen
    in order without duplicates ([] for UNKNOWN); anything else raises OffGrammar."""
    if not isinstance(raw, str) or raw == "":
        raise OffGrammar("empty")
    if raw == "UNKNOWN":
        return []
    parts = raw.split(",")
    if len(parts) > MAX_IDS:
        raise OffGrammar("too many ids")
    allowed = set(ids)
    for p in parts:
        if p not in allowed or not re.fullmatch(r"[a-z0-9]{4}", p, re.A):
            raise OffGrammar("not a listed id: %r" % p[:12])
    seen = []
    for p in parts:
        if p not in seen:
            seen.append(p)
    return seen


def parse_emission(carrier, raw, ids, multi=True):
    """Normalise a carrier's raw output to the list of chosen ids, exactly as strict as the schema asked for.
    multi=True: the JSON value is the string UNKNOWN or an array of one to five listed ids. multi=False: the JSON value is a listed id or UNKNOWN as a bare string
    and an array is off-schema. gbnf: the comma string (multi=False allows one id only)."""
    if carrier == "gbnf":
        if not multi and "," in raw:
            raise OffGrammar("one id only")  # checked on the raw string: "ab12,ab12" is not one id
        return validate_selection(raw, ids)
    try:
        v = json.loads(raw)
    except (TypeError, ValueError):
        raise OffGrammar("not json")
    if isinstance(v, str):
        if v == "UNKNOWN":
            return []
        if not multi and v in ids:
            return [v]
        raise OffGrammar("a bare string is not in this schema")
    if multi and isinstance(v, list) and 1 <= len(v) <= MAX_IDS and all(isinstance(x, str) and x in ids for x in v):
        seen = []  # one listed id per element, never split on commas
        for x in v:
            if x not in seen:
                seen.append(x)
        return seen
    raise OffGrammar("bad json shape")


def parse_route(raw):
    v = raw.strip()
    if v.startswith('"'):
        try:
            v = json.loads(v)
        except ValueError:
            raise OffGrammar("bad route")
    if v not in ROUTES:
        raise OffGrammar("bad route")
    return v


def parse_slots(raw, preds):
    try:
        v = json.loads(raw)
    except (TypeError, ValueError):
        raise OffGrammar("slots not json")
    if not schema_valid(schema_slots(preds), v):
        raise OffGrammar("slots off schema")
    return {r: v[SLOT_KEY[r]] for r in ("subject", "predicates", "hint")}


# ---- JSON-schema subset validator -------------------------------------------------------------------------------------

def schema_valid(sc, v):
    if "anyOf" in sc:
        return any(schema_valid(s, v) for s in sc["anyOf"])
    if "enum" in sc:
        return any(type(v) is type(e) and v == e for e in sc["enum"])
    t = sc.get("type")
    if t == "null":
        return v is None
    if t == "string":
        return isinstance(v, str) and len(v) <= sc.get("maxLength", 10 ** 9)
    if t == "array":
        if not isinstance(v, list) or not sc.get("minItems", 0) <= len(v) <= sc.get("maxItems", 10 ** 9):
            return False
        return all(schema_valid(sc["items"], x) for x in v)
    if t == "object":
        if not isinstance(v, dict):
            return False
        props = sc.get("properties", {})
        if any(r not in v for r in sc.get("required", [])):
            return False
        if sc.get("additionalProperties") is False and any(k not in props for k in v):
            return False
        return all(schema_valid(props[k], x) for k, x in v.items() if k in props)
    return False


def schema_accepts_text(sc, s):
    """Does the schema accept the string `s` written in the GBNF carrier's comma form?"""
    if s == "UNKNOWN":
        return schema_valid(sc, "UNKNOWN")
    cands = [s.split(",")]
    if "," not in s:
        cands.append(s)
    return any(schema_valid(sc, c) for c in cands)


# ---- GBNF subset interpreter -------------------------------------------------------------------------------------------

class GbnfMatcher:
    """Parses rules of the form `name ::= expr` (literals, [classes], rule names, groups, | ? * + {m,n}) and matches whole strings."""

    def __init__(self, text):
        self.rules = {}
        for line in text.splitlines():
            if not line.strip():
                continue
            m = re.match(r"^([A-Za-z][A-Za-z0-9-]*)\s*::=\s*(.*)$", line)
            if not m:
                raise GrammarError("bad rule line")
            self.toks, self.pos = self._lex(m.group(2)), 0
            self.rules[m.group(1)] = self._alt()
            if self.pos != len(self.toks):
                raise GrammarError("trailing tokens")
        if "root" not in self.rules:
            raise GrammarError("no root")
        self._check(self.rules["root"])

    @staticmethod
    def _lex(s):
        toks, i = [], 0
        while i < len(s):
            c = s[i]
            if c.isspace():
                i += 1
            elif c == '"':
                j, out = i + 1, []
                while j < len(s) and s[j] != '"':
                    if s[j] == "\\":
                        j += 1
                        if j >= len(s):
                            raise GrammarError("dangling escape")
                        out.append({"n": "\n", "t": "\t"}.get(s[j], s[j]))
                    else:
                        out.append(s[j])
                    j += 1
                if j >= len(s):
                    raise GrammarError("unterminated string")
                toks.append(("lit", "".join(out)))
                i = j + 1
            elif c == "[":
                j = s.find("]", i + 1)
                if j < 0:
                    raise GrammarError("unterminated class")
                toks.append(("cls", s[i + 1:j]))
                i = j + 1
            elif c == "{":
                j = s.find("}", i)
                m = re.fullmatch(r"\{(\d+)(?:(,)(\d*))?\}", s[i:j + 1]) if j > 0 else None
                if not m:
                    raise GrammarError("bad repetition")
                lo = int(m.group(1))
                hi = lo if not m.group(2) else (int(m.group(3)) if m.group(3) else 10 ** 6)
                toks.append(("rep", lo, hi))
                i = j + 1
            elif c in "()|?*+":
                toks.append((c,))
                i += 1
            else:
                m = re.match(r"[A-Za-z][A-Za-z0-9-]*", s[i:])
                if not m:
                    raise GrammarError("bad character %r" % c)
                toks.append(("ref", m.group(0)))
                i += m.end()
        return toks

    def _peek(self):
        return self.toks[self.pos] if self.pos < len(self.toks) else None

    def _alt(self):
        alts = [self._seq()]
        while self._peek() == ("|",):
            self.pos += 1
            alts.append(self._seq())
        return ("alt", alts)

    def _seq(self):
        items = []
        while self._peek() is not None and self._peek() not in (("|",), (")",)):
            items.append(self._post())
        if not items:
            raise GrammarError("empty sequence")
        return ("seq", items)

    def _post(self):
        t = self._peek()
        self.pos += 1
        if t[0] == "(":
            node = self._alt()
            if self._peek() != (")",):
                raise GrammarError("unclosed group")
            self.pos += 1
        elif t[0] in ("lit", "cls", "ref"):
            node = t
        else:
            raise GrammarError("unexpected token")
        while self._peek() is not None and self._peek()[0] in ("?", "*", "+", "rep"):
            q = self._peek()
            self.pos += 1
            lo, hi = {"?": (0, 1), "*": (0, 10 ** 6), "+": (1, 10 ** 6)}.get(q[0]) or (q[1], q[2])
            node = ("repeat", node, lo, hi)
        return node

    def _check(self, node):
        if node[0] == "ref" and node[1] not in self.rules:
            raise GrammarError("undefined rule " + node[1])
        if node[0] in ("alt", "seq"):
            for n in node[1]:
                self._check(n)
        if node[0] == "repeat":
            self._check(node[1])

    def _cls(self, spec, ch):
        neg = spec.startswith("^")
        spec = spec[1:] if neg else spec
        hit, i = False, 0
        while i < len(spec):
            if i + 2 < len(spec) and spec[i + 1] == "-":
                hit = hit or spec[i] <= ch <= spec[i + 2]
                i += 3
            else:
                hit = hit or spec[i] == ch
                i += 1
        return hit != neg

    def _m(self, node, s, i):
        k = node[0]
        if k == "lit":
            return {i + len(node[1])} if s.startswith(node[1], i) else set()
        if k == "cls":
            return {i + 1} if i < len(s) and self._cls(node[1], s[i]) else set()
        if k == "ref":
            return self._m(self.rules[node[1]], s, i)
        if k == "alt":
            out = set()
            for a in node[1]:
                out |= self._m(a, s, i)
            return out
        if k == "seq":
            cur = {i}
            for n in node[1]:
                nxt = set()
                for p in cur:
                    nxt |= self._m(n, s, p)
                cur = nxt
                if not cur:
                    break
            return cur
        _, sub, lo, hi = node
        out, cur, count = set(), {i}, 0
        if lo == 0:
            out |= cur
        while cur and count < hi:
            nxt = set()
            for p in cur:
                nxt |= {q for q in self._m(sub, s, p) if q > p or lo > count}
            cur, count = nxt, count + 1
            if count >= lo:
                out |= cur
            if count > len(s) + 1:
                break
        return out

    def matches(self, s):
        return len(s) in self._m(self.rules["root"], s, 0)
