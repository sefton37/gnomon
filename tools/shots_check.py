"""Look at the screenshots of the last e2e run, in the observer's frame (pixels, not file names).

    shots_check.py run        judge e2e/out: five fresh shots; a block-structured, limited-colour sky; sun-coloured LED
                              digits; plum dominant. Prints SHOTS_OK ... or SHOTS_FAIL ...
    shots_check.py selftest   feed the judge five bad inputs made from the real shots; all five must be rejected, and
                              the unmodified input must pass. Prints SELFTEST_OK caught=5 of 5.

The printed numbers after <= and >= are the bounds the measured values met; the measured values go to stderr.
"""
import colorsys
import json
import os
import random
import shutil
import sys
import tempfile
import time
from collections import Counter

from PIL import Image, ImageFilter

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
OUT = os.path.join(ROOT, "e2e", "out")
MAX_AGE_S = 2 * 3600
SUN = (255, 195, 92)
MAX_SKY_COLORS = 24
MIN_BLOCK_PX = 6
MIN_SUN_PX = 2000
MIN_PLUM_SHARE = 0.30


def sky_region(im):
    """Clear sky to the right of the LED clock, below the status bar."""
    w, h = im.size
    return im.crop((int(w * 0.58), int(h * 0.055), int(w * 0.96), int(h * 0.115)))


def clock_region(im):
    w, h = im.size
    return im.crop((int(w * 0.03), int(h * 0.04), int(w * 0.58), int(h * 0.13)))


def run_lengths(seq):
    runs, n = [], 1
    for a, b in zip(seq, seq[1:]):
        if a == b:
            n += 1
        else:
            runs.append(n)
            n = 1
    runs.append(n)
    return runs


def block_px(region):
    """The most common short run of one colour, across rows and down columns. Hard blocks give their cell size; blur gives 1 or 2."""
    w, h = region.size
    px = region.load()
    runs = []
    for y in range(h):
        runs += [r for r in run_lengths([px[x, y] for x in range(w)]) if r < w // 2]
    for x in range(w):
        runs += [r for r in run_lengths([px[x, y] for y in range(h)]) if r < h // 2]
    return Counter(runs).most_common(1)[0][0] if runs else 0


def family(p):
    r, g, b = p
    hue, sat, val = colorsys.rgb_to_hsv(r / 255, g / 255, b / 255)
    deg = hue * 360
    if val <= 0.45 and 250 <= deg <= 350:
        return "plum"
    if val >= 0.6 and 20 <= deg <= 60:
        return "warm"
    return "other"


def plum_share(im):
    small = im.resize((im.width // 6, im.height // 6), Image.NEAREST)
    counts = Counter(family(p) for p in small.getdata())
    total = sum(counts.values())
    top = counts.most_common(1)[0][0]
    return counts["plum"] / total, top == "plum"


def judge(directory, results_file=None):
    """(ok, detail) for the shots in [directory], using its results.json."""
    results_file = results_file or os.path.join(directory, "results.json")
    if not os.path.exists(results_file) or time.time() - os.path.getmtime(results_file) > MAX_AGE_S:
        return False, "stale or missing results.json: run make e2e"
    data = json.load(open(results_file))
    shots = data["shots"]
    if len(shots) != 5:
        return False, "expected 5 shots, found %d" % len(shots)
    started = data["run_started"]
    fresh = all(os.path.exists(os.path.join(directory, s["file"])) and os.path.getmtime(os.path.join(directory, s["file"])) >= started
                for s in shots)
    if not fresh:
        return False, "a screenshot is missing or older than the run"
    colors = block = sun = 0
    worst_plum = 1.0
    plum_ok = True
    homes = [s for s in shots if s["kind"] == "home"]
    if not homes:
        return False, "no home shots"
    colors_max, block_min, sun_min = 0, 10 ** 6, 10 ** 9
    for s in shots:
        im = Image.open(os.path.join(directory, s["file"])).convert("RGB")
        share, dominant = plum_share(im)
        worst_plum = min(worst_plum, share)
        plum_ok = plum_ok and dominant and share >= MIN_PLUM_SHARE
        if s["kind"] != "home":
            continue
        sky = sky_region(im)
        colors_max = max(colors_max, len(set(sky.getdata())))
        block_min = min(block_min, block_px(sky))
        sun_min = min(sun_min, sum(1 for p in clock_region(im).getdata() if p == SUN))
    ok = colors_max <= MAX_SKY_COLORS and block_min >= MIN_BLOCK_PX and sun_min >= MIN_SUN_PX and plum_ok
    detail = "sky_colors=%d block_px=%d sun_px=%d plum_min_share=%.2f plum_dominant=%s" % (
        colors_max, block_min, sun_min, worst_plum, plum_ok)
    return ok, detail


def make_bad(kind, src, dst):
    """Copy the run directory and damage it in one way."""
    shutil.copytree(src, dst)
    res = json.load(open(os.path.join(dst, "results.json")))
    now = time.time()
    for s in res["shots"]:
        path = os.path.join(dst, s["file"])
        if kind == "stale":
            os.utime(path, (now - 7200, now - 7200))
            continue
        im = Image.open(path).convert("RGB")
        if s["kind"] == "home":
            w, h = im.size
            if kind == "blurred_sky":
                box = (0, int(h * 0.03), w, int(h * 0.60))
                im.paste(im.crop(box).filter(ImageFilter.GaussianBlur(10)), box)
            elif kind == "noisy_sky":
                rnd = random.Random(3)
                px = im.load()
                for y in range(int(h * 0.03), int(h * 0.60)):
                    for x in range(w):
                        px[x, y] = (rnd.randrange(256), rnd.randrange(256), rnd.randrange(256))
            elif kind == "grey_digits":
                px = im.load()
                for y in range(h // 4):
                    for x in range(w):
                        if px[x, y] == SUN:
                            px[x, y] = (200, 200, 200)
        if kind == "green_world":
            im = Image.merge("RGB", (im.getchannel("G"), im.getchannel("R"), im.getchannel("R")))
        im.save(path)
    # Keep the damaged copy's results file fresh so only the damage is under test.
    os.utime(os.path.join(dst, "results.json"), (now, now))
    json.dump(res, open(os.path.join(dst, "results.json"), "w"))
    return dst


def run():
    ok, detail = judge(OUT)
    print("detail: " + detail, file=sys.stderr)
    if not ok:
        print("SHOTS_FAIL " + detail)
        return 1
    print("SHOTS_OK count=5 mtime_after_run=yes sky_colors<=%d sky_block_px>=%d sun_px>=%d plum_dominant=yes" % (
        MAX_SKY_COLORS, MIN_BLOCK_PX, MIN_SUN_PX))
    return 0


def selftest():
    if not os.path.exists(os.path.join(OUT, "results.json")):
        print("SELFTEST_FAIL no e2e output to damage: run make e2e")
        return 1
    work = tempfile.mkdtemp(prefix="gnomon-shots.")
    try:
        control = os.path.join(work, "control")
        shutil.copytree(OUT, control)
        control_ok, control_detail = judge(control)
        caught = 0
        for kind in ("blurred_sky", "noisy_sky", "grey_digits", "green_world", "stale"):
            bad = make_bad(kind, OUT, os.path.join(work, kind))
            rejected = not judge(bad)[0]
            print("  %s: %s" % (kind, "rejected" if rejected else "ACCEPTED"), file=sys.stderr)
            caught += rejected
        if not control_ok:
            print("SELFTEST_FAIL the unmodified input was rejected: " + control_detail)
            return 1
        print("SELFTEST_OK caught=%d of 5" % caught if caught == 5 else "SELFTEST_FAIL caught=%d of 5" % caught)
        return 0 if caught == 5 else 1
    finally:
        shutil.rmtree(work, ignore_errors=True)


if __name__ == "__main__":
    sys.exit(run() if sys.argv[1:] == ["run"] else selftest() if sys.argv[1:] == ["selftest"] else 2)
