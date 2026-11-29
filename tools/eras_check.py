"""Look at the era screenshots of the last `make e2e-eras` run, in the observer's frame (pixels, not file names).

    eras_check.py run        judge e2e/out/eras: for every era, on a clear-sky crop of its home screenshots, the
                             grid cell, colour membership in the era's exact palette, and the era's own signature;
                             then across eras, pairwise difference and nearest-signature classification.
                             Prints one ERA_OK line per era, or ERA_FAIL lines.
    eras_check.py selftest   feed the judge six bad inputs made from the real shots; all six must be rejected, and the
                             unmodified input must pass. Prints SELFTEST_OK caught=6 of 6.

The palettes below are written out here on purpose: the judge is an independent statement of what each era must look
like, not a read of the app's own tables. Measured values go to stderr.
"""
import colorsys
import json
import os
import random
import shutil
import sys
import tempfile
import time
import warnings
from collections import Counter

from PIL import Image, ImageFilter

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
OUT = os.path.join(ROOT, "e2e", "out", "eras")
MAX_AGE_S = 2 * 3600
ERA_IDS = ["phosphor70", "home4", "console8", "field16"]
CROP = (0.0, 0.76, 1.0, 0.89)  # clear sky and ground below the panes, above the prompt bar (fractions of the screen)
MIN_MEMBERSHIP = 0.985
MIN_MULTIPLE_SHARE = 0.90
MIN_PAIR_DIFF = 0.40
MIN_SUN_PX = 2000  # LED-digit pixels in the era's own sun colour, the first phase's bound
warnings.filterwarnings("ignore", category=DeprecationWarning)


def h(*values):
    return {(v >> 16, (v >> 8) & 255, v & 255) for v in values}


def darker(colors):
    return {(r * 3 // 5, g * 3 // 5, b * 3 // 5) for r, g, b in colors}


PHOSPHOR = h(0x000A03, 0x00FF46)
ERAS = {
    "phosphor70": {
        "columns": 48, "palette": PHOSPHOR | darker(PHOSPHOR), "sun": (0, 255, 70),
    },
    "home4": {
        "columns": 64, "sun": (255, 255, 85),
        "palette": h(0x000000, 0x0000AA, 0x00AA00, 0x00AAAA, 0xAA0000, 0xAA00AA, 0xAA5500, 0xAAAAAA,
                     0x555555, 0x5555FF, 0x55FF55, 0x55FFFF, 0xFF5555, 0xFF55FF, 0xFFFF55, 0xFFFFFF),
    },
    "console8": {
        "columns": 80, "sun": (255, 210, 58),
        "palette": h(0x0A0A28, 0x121240, 0x1C1C5C, 0x2A2A7A, 0x3A78E0, 0x5C97EC, 0x84B4F4, 0xB4D2F8, 0x2A1E5C,
                     0x6A2A74, 0xC0405A, 0xEE7A3A, 0xF8B84A, 0xD86A12, 0xFFD23A, 0xFFF2A8, 0xE8E4D0, 0xA8A4B8,
                     0xFFF8E0, 0x5A4A7A, 0x6E5C90, 0x3A2E54, 0x4A3C68, 0x8A78B8, 0x9C8CC8, 0x6A5A98, 0x7C6CAA,
                     0x2A2038, 0x362A48, 0x161024, 0x1E5A3A, 0x3E9A5E),
    },
    "field16": {
        "columns": 90, "sun": (255, 195, 92),
        "palette": h(0x0B0612, 0x140A1E, 0x24123A, 0x3A1A40, 0x3B3F8F, 0x6A6FC4, 0xAAA6DC, 0xF6C98C, 0x5A2350,
                     0xC2452E, 0xF06A2C, 0xFFC35C, 0x5A2440, 0x3A1630, 0x241020, 0x140A12, 0x1A0B16, 0x2A1222,
                     0xFFE3A1, 0xF6E6CC),
    },
}


def crop_of(im):
    w, hh = im.size
    return im.crop((int(w * CROP[0]), int(hh * CROP[1]), int(w * CROP[2]), int(hh * CROP[3])))


def cell_px(era, width):
    return int(width / ERAS[era]["columns"] + 0.5)


def membership(region, era):
    px = list(region.getdata())
    pal = ERAS[era]["palette"]
    return sum(1 for p in px if p in pal) / len(px)


def multiple_share(region, cell):
    """Of the horizontal runs of one colour (not touching the right edge), the share whose length is a whole number of
    cells. Hard blocks give nearly all; blur, noise and non-integer scaling give few."""
    w, hh = region.size
    px = region.load()
    good = total = 0
    for y in range(0, hh, 5):
        n = 1
        for x in range(1, w):
            if px[x, y] == px[x - 1, y]:
                n += 1
            else:
                total += 1
                good += (n % cell == 0)
                n = 1
    return good / max(total, 1)


def tile_colours(im, era, tiles_wide=8):
    """Most colours seen in any whole 8 by 8 logical-pixel tile inside the crop (the screen is tiled from its corner)."""
    w, hh = im.size
    cell = cell_px(era, w)
    t = tiles_wide * cell
    y0, y1 = int(hh * CROP[1]), int(hh * CROP[3])
    px = im.load()
    worst = 0
    for ty in range(((y0 + t - 1) // t) * t, y1 - t + 1, t):
        for tx in range(0, w - t + 1, t):
            seen = {px[x, y] for y in range(ty, ty + t, max(cell // 3, 1)) for x in range(tx, tx + t, max(cell // 3, 1))}
            worst = max(worst, len(seen))
    return worst


def hue_deg(p):
    r, g, b = p
    return colorsys.rgb_to_hsv(r / 255, g / 255, b / 255)[0] * 360


def clock_region(im):
    w, hh = im.size
    return im.crop((int(w * 0.03), int(hh * 0.04), int(w * 0.58), int(hh * 0.13)))


def plum_share(im):
    small = im.resize((im.width // 6, im.height // 6), Image.NEAREST)
    cnt = Counter()
    for r, g, b in small.getdata():
        hue, sat, val = colorsys.rgb_to_hsv(r / 255, g / 255, b / 255)
        deg = hue * 360
        cnt["plum" if val <= 0.45 and 250 <= deg <= 350 else "warm" if val >= 0.6 and 20 <= deg <= 60 else "other"] += 1
    total = sum(cnt.values())
    return cnt["plum"] / total, cnt.most_common(1)[0][0] == "plum"


def judge_shot(im, era):
    """(ok, detail, numbers) for one home screenshot claimed to be in [era]."""
    region = crop_of(im)
    cell = cell_px(era, im.width)
    mem = membership(region, era)
    mult = multiple_share(region, cell)
    ok = mem >= MIN_MEMBERSHIP and mult >= MIN_MULTIPLE_SHARE
    extra = ""
    if era == "console8":
        worst = tile_colours(im, era)
        ok = ok and worst <= 4
        extra = " tile_colours<=%d" % worst
    if era == "phosphor70":
        px = list(region.getdata())
        dark = sum(1 for p in px if sum(p) <= 40) / len(px)
        lit = [p for p in px if sum(p) > 40]
        hue_ok = all(128 <= hue_deg(p) <= 144 for p in lit)
        ok = ok and dark >= 0.45 and hue_ok
        extra = " black_share=%.2f green_hue=%s" % (dark, hue_ok)
    if era == "field16":
        share, dominant = plum_share(im)
        ok = ok and dominant and share >= 0.30
        extra = " plum_share=%.2f" % share
    sun = sum(1 for p in clock_region(im).getdata() if p == ERAS[era]["sun"])
    ok = ok and sun >= MIN_SUN_PX
    detail = "membership=%.3f multiple_share=%.2f cell=%d sun_px=%d%s" % (mem, mult, cell, sun, extra)
    return ok, detail


def classify(im):
    region = crop_of(im)
    return max(ERA_IDS, key=lambda e: membership(region, e))


def common_grid(im):
    return im.resize((90, 200), Image.NEAREST)


def pair_diff(a, b):
    pa, pb = list(common_grid(a).getdata()), list(common_grid(b).getdata())
    return sum(1 for x, y in zip(pa, pb) if x != y) / len(pa)


def judge(directory):
    """(ok, lines) for the run in [directory]."""
    results = os.path.join(directory, "results.json")
    if not os.path.exists(results) or time.time() - os.path.getmtime(results) > MAX_AGE_S:
        return False, ["stale or missing results.json: run make e2e-eras"]
    data = json.load(open(results))
    started = data["run_started"]
    shots = data["shots"]
    lines, ok_all = [], True
    images = {}
    for era in ERA_IDS:
        mine = [s for s in shots if s["era"] == era and s["kind"] in ("home", "home_noaccess")]
        if len(mine) != 2:
            return False, ["%s: expected 2 home shots, found %d" % (era, len(mine))]
        for s in mine:
            path = os.path.join(directory, s["file"])
            if not os.path.exists(path) or os.path.getmtime(path) < started:
                return False, ["%s: a screenshot is missing or older than the run" % era]
        ok_era, details = True, []
        for s in mine:
            im = Image.open(os.path.join(directory, s["file"])).convert("RGB")
            images[(era, s["kind"])] = im
            ok, detail = judge_shot(im, era)
            klass = classify(im)
            if klass != era:
                ok = False
                detail += " classified_as=" + klass
            ok_era = ok_era and ok
            details.append("%s: %s" % (s["kind"], detail))
        ok_all = ok_all and ok_era
        lines.append((ok_era, era, len(mine), details))
    # Across eras: every pair of the no-restart home shots differs by at least 40 percent on a common grid.
    worst = 1.0
    for i, a in enumerate(ERA_IDS):
        for b in ERA_IDS[i + 1:]:
            worst = min(worst, pair_diff(images[(a, "home")], images[(b, "home")]))
    pair_ok = worst >= MIN_PAIR_DIFF
    ok_all = ok_all and pair_ok
    out = []
    for ok_era, era, n, details in lines:
        for d in details:
            print("detail: %s %s" % (era, d), file=sys.stderr)
        out.append(("ERA_OK era=%s shots=%d membership_min=%.2f cross_era_min_diff=%.2f" % (
            era, n, MIN_MEMBERSHIP, worst)) if ok_era and pair_ok else "ERA_FAIL era=%s %s pair_diff_min=%.2f" % (era, "; ".join(details), worst))
    return ok_all, out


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
        if s["kind"] not in ("home", "home_noaccess"):
            continue
        im = Image.open(path).convert("RGB")
        w, hh = im.size
        if kind == "blurred":
            im = im.filter(ImageFilter.GaussianBlur(9))
        elif kind == "noisy":
            rnd = random.Random(3)
            px = im.load()
            for y in range(int(hh * 0.74), int(hh * 0.91)):
                for x in range(w):
                    px[x, y] = (rnd.randrange(256), rnd.randrange(256), rnd.randrange(256))
        elif kind == "channel_swap":
            im = Image.merge("RGB", (im.getchannel("G"), im.getchannel("R"), im.getchannel("B")))
        elif kind == "resampled":
            im = im.resize((int(w * 0.83), int(hh * 0.83)), Image.NEAREST).resize((w, hh), Image.NEAREST)
        elif kind == "mislabelled":
            pass
        im.save(path)
    if kind == "mislabelled":
        # The 4-bit shots are replaced by copies of the 16-bit ones: two eras that look the same.
        for s in res["shots"]:
            if s["era"] == "home4" and s["kind"] in ("home", "home_noaccess"):
                shutil.copy(os.path.join(dst, "field16-" + os.path.basename(s["file"]).split("-", 1)[1]),
                            os.path.join(dst, s["file"]))
    os.utime(os.path.join(dst, "results.json"), (now, now))
    for s in res["shots"]:
        if kind != "stale":
            os.utime(os.path.join(dst, s["file"]), (now + 1, now + 1))
    json.dump(res, open(os.path.join(dst, "results.json"), "w"))
    return dst


def run():
    ok, lines = judge(OUT)
    for line in lines:
        print(line)
    return 0 if ok else 1


def selftest():
    if not os.path.exists(os.path.join(OUT, "results.json")):
        print("SELFTEST_FAIL no era e2e output to damage: run make e2e-eras")
        return 1
    work = tempfile.mkdtemp(prefix="gnomon-eras.")
    try:
        control = os.path.join(work, "control")
        shutil.copytree(OUT, control)
        control_ok, control_lines = judge(control)
        caught = 0
        for kind in ("blurred", "noisy", "channel_swap", "resampled", "mislabelled", "stale"):
            bad = make_bad(kind, OUT, os.path.join(work, kind))
            rejected = not judge(bad)[0]
            print("  %s: %s" % (kind, "rejected" if rejected else "ACCEPTED"), file=sys.stderr)
            caught += rejected
        if not control_ok:
            print("SELFTEST_FAIL the unmodified input was rejected: " + " | ".join(control_lines))
            return 1
        print("SELFTEST_OK caught=%d of 6" % caught if caught == 6 else "SELFTEST_FAIL caught=%d of 6" % caught)
        return 0 if caught == 6 else 1
    finally:
        shutil.rmtree(work, ignore_errors=True)


if __name__ == "__main__":
    sys.exit(run() if sys.argv[1:] == ["run"] else selftest() if sys.argv[1:] == ["selftest"] else 2)
