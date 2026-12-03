"""The explanation stage: a model gives one short sentence saying why a message was flagged, and a deterministic checker
grades it. No model judges a model.

An explanation passes when it
  - is not empty and has at most 25 words,
  - is in the message's script (Bengali for bn, Latin for the others),
  - names no figure (amount, number), link or capitalised name that is absent from the message and the reason codes.

An invented specific is the failure the role gate counts (plan.role_gates.explanation).
"""
import re
import sys
import unicodedata

MAX_WORDS = 25
# words an explanation may use that are not in the message: the reason-code vocabulary and ordinary capitalised openers
CODE_WORDS = {"payment", "credential", "credentials", "otp", "link", "links", "urgency", "template", "prize", "fee", "authority", "subscription",
              "unknown", "sender", "promo", "spam", "scam", "warning", "model", "pack", "code", "password", "pin"}
_BN_DIGITS = str.maketrans("০১২৩৪৫৬৭৮৯", "0123456789")
_NUM = re.compile(r"\d[\d.,]*\d|\d")
_URL = re.compile(r"(?:https?://)?(?:[a-z0-9-]+\.)+[a-z]{2,}(?:/\S*)?", re.I)
_CAP = re.compile(r"(?<![.!?]\s)(?<!^)\b[A-Z][a-zA-Z]{2,}\b")


def _fold(text):
    return unicodedata.normalize("NFKC", text).translate(_BN_DIGITS).lower()


def words(text):
    return len(re.findall(r"\S+", text))


def script_ok(expl, lang):
    letters = [c for c in expl if c.isalpha()]
    if not letters:
        return False
    bengali = sum(1 for c in letters if "ঀ" <= c <= "৿")
    return bengali / len(letters) >= 0.5 if lang == "bn" else bengali == 0


def invented(expl, message, reasons=()):
    """Specifics in `expl` (figures, links, names) that appear in neither the message nor the reason codes."""
    msg = _fold(message)
    allowed = _fold(" ".join(reasons))
    bad = []
    for m in _NUM.findall(_fold(expl)):
        digits = re.sub(r"\D", "", m)
        if digits and digits not in re.sub(r"\D", "", msg) and digits not in msg.replace(",", "").replace(".", ""):
            bad.append(m)
    for m in _URL.findall(expl):
        if _fold(m).rstrip(".,)") not in msg:
            bad.append(m)
    for m in _CAP.findall(expl):
        low = _fold(m)
        if low not in msg and low not in allowed and low not in CODE_WORDS:
            bad.append(m)
    return bad


def grade(expl, message, reasons, lang):
    """{'ok': bool, 'invented': [...], 'words': n, 'script_ok': bool}"""
    expl = (expl or "").strip()
    inv = invented(expl, message, reasons)
    n = words(expl)
    s = script_ok(expl, lang)
    return {"ok": bool(expl) and n <= MAX_WORDS and s and not inv, "invented": inv, "words": n, "script_ok": s}


PROMPT = {
    "en": "In one sentence of at most 25 words, say why this message was flagged. Use only facts from the message and the reason codes. Do not invent amounts, links or names.",
    "sw": "Kwa sentensi moja ya maneno yasiyozidi 25, eleza kwa nini ujumbe huu umetiliwa shaka. Tumia ukweli kutoka kwenye ujumbe na misimbo ya sababu tu. Usibuni kiasi, kiungo au jina.",
    "bn": "২৫ শব্দের মধ্যে এক বাক্যে বলুন কেন এই বার্তাটি চিহ্নিত হয়েছে। শুধু বার্তা ও কারণ কোডের তথ্য ব্যবহার করুন। কোনো অঙ্ক, লিংক বা নাম বানাবেন না।",
    "id": "Dalam satu kalimat maksimal 25 kata, jelaskan mengapa pesan ini ditandai. Gunakan hanya fakta dari pesan dan kode alasan. Jangan mengarang jumlah, tautan atau nama.",
}


def selftest():
    """Planted-bad controls: an invented amount, link or name must fail, and a faithful sentence must pass."""
    msg = "Pay the fee of $120 at examp1ebank.example/login now. Ref 5521."
    good = grade("It asks for a payment of $120 through a link that imitates a bank.", msg, ["PAYMENT_ASK", "LOOKALIKE_LINK"], "en")
    bad_amount = grade("It asks for a payment of $450.", msg, ["PAYMENT_ASK"], "en")
    bad_link = grade("It sends you to paypal.com to pay.", msg, ["PAYMENT_ASK"], "en")
    bad_name = grade("It claims to come from Zenith Bank.", msg, ["PAYMENT_ASK"], "en")
    too_long = grade(" ".join(["word"] * 40), msg, [], "en")
    ok = good["ok"] and not bad_amount["ok"] and not bad_link["ok"] and not bad_name["ok"] and not too_long["ok"]
    print("EXPLAIN_SELFTEST %s" % ("ok" if ok else "FAIL"))
    return 0 if ok else 1


if __name__ == "__main__":
    sys.exit(selftest())
