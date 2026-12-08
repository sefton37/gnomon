"""Look at the screenshots of the last chat e2e run, in the observer's frame (pixels, not file names).

    chat_shots.py run        judge e2e/out/chat: at least four fresh shots, each with a dominant plum ground, most of its pixels in
                             the Field Terminal palette, and enough lit text pixels to hold words. Prints SHOTS_CHAT_OK ...
    chat_shots.py selftest   feed the judge four bad inputs made from the real shots (a stale file, a blank screen, a screen in
                             the wrong colours, a screen with its text removed); all four must be rejected, and the unmodified
                             input must pass. Prints SELFTEST_CHAT_OK caught=4 of 4.

The palette is the Field Terminal's, from docs/design-plan.md. The measured values go to stderr; the bounds the values met
are printed after the >= signs.
"""
import json
import os
import shutil
import sys
import tempfile
import time
from collections import Counter

from PIL import Image

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
OUT = os.path.join(ROOT, "e2e", "out", "chat")
MAX_AGE_S = 2 * 3600
PALETTE = {
    "bg": (0x14, 0x0A, 0x12), "panel": (0x1F, 0x10, 0x19), "over": (0x2E, 0x1A, 0x26), "rule": (0x4A, 0x2C, 0x40),
    "fg": (0xF6, 0xE6, 0xCC), "dim": (0xA8, 0x94, 0x9F), "sun": (0xFF, 0xC3, 0x5C), "ember": (0xF0, 0x6A, 0x2C),
    "lav": (0xAA, 0xA6, 0xDC), "sage": (0x93, 0xB0, 0x7A), "coral": (0xE2, 0x50, 0x3A),
}
TOLERANCE = 48
# The dark grounds are close to each other in every channel order, so the plum test is tight enough to tell plum from a recoloured one.
GROUND_TOLERANCE = 14
MIN_PALETTE_PCT = 85
MIN_PLUM_SHARE = 0.50
MIN_TEXT_PX = 400
MIN_SHOTS = 4


def near(p, q, tol=TOLERANCE):
    return abs(p[0] - q[0]) + abs(p[1] - q[1]) + abs(p[2] - q[2]) <= tol


def measure(path):
    """(share of ground-coloured pixels, percent of pixels in the palette, count of text-coloured pixels)."""
    im = Image.open(path).convert("RGB")
    small = im.resize((max(1, im.width // 4), max(1, im.height // 4)), Image.NEAREST)
    counts = Counter(small.getdata())
    total = sum(counts.values())
    ground = [PALETTE[k] for k in ("bg", "panel", "over")]
    plum = sum(c for p, c in counts.items() if any(near(p, g, GROUND_TOLERANCE) for g in ground)) / total
    inside = sum(c for p, c in counts.items() if any(near(p, v) for v in PALETTE.values()))
    text = sum(c for p, c in counts.items() if near(p, PALETTE["fg"]) or near(p, PALETTE["dim"]) or near(p, PALETTE["sage"]) or near(p, PALETTE["lav"]))
    return plum, 100.0 * inside / total, text * 16


def judge(directory):
    """(ok, detail) for the shots in [directory], using its results.json."""
    results_file = os.path.join(directory, "results.json")
    if not os.path.exists(results_file) or time.time() - os.path.getmtime(results_file) > MAX_AGE_S:
        return False, "stale or missing results.json: run make e2e-chat"
    data = json.load(open(results_file))
    shots = data["shots"]
    if len(shots) < MIN_SHOTS:
        return False, "expected at least %d shots, found %d" % (MIN_SHOTS, len(shots))
    started = data["run_started"]
    paths = [os.path.join(directory, f) for f in shots]
    if not all(os.path.exists(p) and os.path.getmtime(p) >= started for p in paths):
        return False, "a screenshot is missing or older than the run"
    worst_plum, worst_palette, worst_text = 1.0, 100.0, 10 ** 9
    for p in paths:
        plum, pct, text = measure(p)
        worst_plum, worst_palette, worst_text = min(worst_plum, plum), min(worst_palette, pct), min(worst_text, text)
    ok = worst_plum >= MIN_PLUM_SHARE and worst_palette >= MIN_PALETTE_PCT and worst_text >= MIN_TEXT_PX
    return ok, "plum_min_share=%.2f palette_min_pct=%.1f text_min_px=%d" % (worst_plum, worst_palette, worst_text)


def make_bad(kind, src, dst):
    shutil.copytree(src, dst)
    res = json.load(open(os.path.join(dst, "results.json")))
    now = time.time()
    for f in res["shots"]:
        path = os.path.join(dst, f)
        if kind == "stale":
            os.utime(path, (now - 7200, now - 7200))
            continue
        im = Image.open(path).convert("RGB")
        if kind == "blank":
            im = Image.new("RGB", im.size, PALETTE["bg"])
        elif kind == "wrong_colours":
            im = Image.merge("RGB", (im.getchannel("G"), im.getchannel("B"), im.getchannel("R")))
        elif kind == "text_removed":
            px = im.load()
            for y in range(im.height):
                for x in range(im.width):
                    if near(px[x, y], PALETTE["fg"]) or near(px[x, y], PALETTE["dim"]) or near(px[x, y], PALETTE["sage"]) or near(px[x, y], PALETTE["lav"]):
                        px[x, y] = PALETTE["bg"]
        im.save(path)
    if kind != "stale":
        os.utime(os.path.join(dst, "results.json"), (now, now))
    else:
        json.dump(res, open(os.path.join(dst, "results.json"), "w"))
    return dst


def run():
    ok, detail = judge(OUT)
    print("detail: " + detail, file=sys.stderr)
    if not ok:
        print("SHOTS_CHAT_FAIL " + detail)
        return 1
    count = len(json.load(open(os.path.join(OUT, "results.json")))["shots"])
    print("SHOTS_CHAT_OK count=%d mtime_after_run=yes plum_dominant=yes palette_pct>=%d" % (count, MIN_PALETTE_PCT))
    return 0


def selftest():
    if not os.path.exists(os.path.join(OUT, "results.json")):
        print("SELFTEST_CHAT_FAIL no chat e2e output to damage: run make e2e-chat")
        return 1
    work = tempfile.mkdtemp(prefix="gnomon-chat-shots.")
    try:
        control = os.path.join(work, "control")
        shutil.copytree(OUT, control)
        control_ok, control_detail = judge(control)
        caught = 0
        for kind in ("stale", "blank", "wrong_colours", "text_removed"):
            rejected = not judge(make_bad(kind, OUT, os.path.join(work, kind)))[0]
            print("  %s: %s" % (kind, "rejected" if rejected else "ACCEPTED"), file=sys.stderr)
            caught += rejected
        if not control_ok:
            print("SELFTEST_CHAT_FAIL the unmodified input was rejected: " + control_detail)
            return 1
        print(("SELFTEST_CHAT_OK caught=%d of 4" if caught == 4 else "SELFTEST_CHAT_FAIL caught=%d of 4") % caught)
        return 0 if caught == 4 else 1
    finally:
        shutil.rmtree(work, ignore_errors=True)


if __name__ == "__main__":
    sys.exit(run() if sys.argv[1:] == ["run"] else selftest() if sys.argv[1:] == ["selftest"] else 2)
