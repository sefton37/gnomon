"""Look at the screenshots of the last e2e-i18n run, in the observer's frame (pixels, not file names). Spec 659.

    i18n_shots.py run        judge e2e/out/i18n: fresh shots; the mirrored home puts the pane tab on the opposite side;
                             the clock and the sky are the same as the left-to-right run's; pseudolocale text never
                             reaches the screen edge; the clock is never blank in any digit system.
                             Prints I18N_SHOTS_OK ... or I18N_SHOTS_FAIL ...
    i18n_shots.py selftest   feed the judge six bad inputs made from the real shots; all six must be rejected, and the
                             unmodified input must pass. Prints I18N_SELFTEST caught=6 of 6.

Measured values go to stderr.
"""
import json
import os
import shutil
import sys
import tempfile
import time

from PIL import Image, ImageOps

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
OUT = os.path.join(ROOT, "e2e", "out", "i18n")
MAX_AGE_S = 2 * 3600
SUN = (255, 195, 92)
EMBER = (240, 106, 44)
MIN_SAME = 0.97        # share of identical pixels in the clock crop between the two runs of one minute
MIN_SKY_SAME = 0.99    # share of identical pixels in the sky crops
MIN_DIGIT_PX = 1500    # lit clock pixels a drawn clock must have, in any digit system
EDGE_BRIGHT_MAX = 20   # bright pixels allowed in the edge strips: nothing is clipped at the screen edge


def load(directory, shots, kind):
    return [Image.open(os.path.join(directory, s["file"])).convert("RGB") for s in shots if s["kind"] == kind]


def crop(im, x1, y1, x2, y2):
    w, h = im.size
    return im.crop((int(w * x1), int(h * y1), int(w * x2), int(h * y2)))


def same_share(a, b):
    if a.size != b.size:
        return 0.0
    pa, pb = list(a.getdata()), list(b.getdata())
    return sum(1 for p, q in zip(pa, pb) if p == q) / len(pa)


def near(p, c, tol=8):
    return all(abs(p[i] - c[i]) <= tol for i in range(3))


def tab_centre(im):
    """Horizontal centre (as a share of the width) of the top edge of the Gnomon pane's tab: the first dense row of
    ember pixels below the clock that is narrower than the pane itself."""
    w, h = im.size
    px = im.load()
    for y in range(int(h * 0.15), int(h * 0.30)):
        xs = [x for x in range(w) if near(px[x, y], EMBER)]
        if len(xs) >= 10:
            if len(xs) > w * 0.5:
                return None  # the pane's own border, not a tab: the tab was not found above it
            return sum(xs) / len(xs) / w
    return None


def lit(im, region):
    return sum(1 for p in crop(im, *region).getdata() if p == SUN)


def bright_edge(im):
    """Bright (text-coloured) pixels in the strips at the left and right screen edges, below the status bar."""
    w, h = im.size
    n = 0
    for x0, x1 in ((0, int(w * 0.012)), (int(w * 0.988), w)):
        for p in im.crop((x0, int(h * 0.08), x1, int(h * 0.92))).getdata():
            n += 1 if sum(p) / 3 > 170 else 0
    return n


def judge(directory):
    """(ok, detail line fields as a dict, why)."""
    path = os.path.join(directory, "results.json")
    if not os.path.exists(path) or time.time() - os.path.getmtime(path) > MAX_AGE_S:
        return False, {}, "stale or missing results.json: run make e2e-i18n"
    data = json.load(open(path))
    shots = data["shots"]
    if not shots:
        return False, {}, "no shots"
    fresh = all(os.path.exists(os.path.join(directory, s["file"])) and os.path.getmtime(os.path.join(directory, s["file"])) >= data["run_started"]
                for s in shots)
    f = {"shots": len(shots), "mtime_after_run": "yes" if fresh else "no"}
    try:
        en, xb = load(directory, shots, "en_home")[0], load(directory, shots, "xb_home")[0]
        # (image, "n" when it has no sky: the drawer and the picker)
        xa = [(im, "h") for im in load(directory, shots, "xa_home")] + [(im, "n") for im in load(directory, shots, "xa_drawer")] \
            + [(im, "n") for im in load(directory, shots, "xa_era")] + [(im, "h") for im in load(directory, shots, "large_text")] \
            + [(xb, "h")]
        digits = load(directory, shots, "digits")
    except (IndexError, FileNotFoundError):
        return False, f, "a required shot is missing"
    en_tab, xb_tab = tab_centre(en), tab_centre(xb)
    print("tab centre en=%s xb=%s" % (en_tab, xb_tab), file=sys.stderr)
    f["mirrored"] = "yes" if en_tab is not None and xb_tab is not None and en_tab < 0.45 and xb_tab > 0.55 else "no"
    # The digits only: the day-period mark and the date line beside them are locale text and read differently in ar-XB.
    clock_box = (0.03, 0.06, 0.40, 0.118)
    clock_same = same_share(crop(en, *clock_box), crop(xb, *clock_box))
    print("clock same share %.3f" % clock_same, file=sys.stderr)
    f["clock_ltr"] = "yes" if clock_same >= MIN_SAME and lit(en, clock_box) > MIN_DIGIT_PX else "no"
    sky_same = min(same_share(crop(en, 0.58, 0.055, 0.96, 0.115), crop(xb, 0.58, 0.055, 0.96, 0.115)),
                   same_share(crop(en, 0.0, 0.72, 1.0, 0.88), crop(xb, 0.0, 0.72, 1.0, 0.88)))
    print("sky same share %.3f" % sky_same, file=sys.stderr)
    f["sky_equal"] = "yes" if sky_same >= MIN_SKY_SAME else "no"
    # The home sky holds white stars that can sit on the edge strips; the English home shot has the same stars, so what
    # counts is the excess over it. The drawer and the picker have no sky.
    star_edge = bright_edge(en)
    edges = [max(0, bright_edge(im) - (star_edge if kind != "n" else 0)) for im, kind in xa]
    print("edge bright pixels (excess over the sky's own stars, %d) %s" % (star_edge, edges), file=sys.stderr)
    f["expanded_unclipped"] = "yes" if max(edges) <= EDGE_BRIGHT_MAX else "no"
    lits = [lit(im, (0.03, 0.04, 0.70, 0.13)) for im in digits]
    print("digit clock lit pixels %s" % lits, file=sys.stderr)
    drawn = bool(digits) and min(lits) >= MIN_DIGIT_PX
    ok = fresh and all(v == "yes" for k, v in f.items() if k != "shots") and drawn
    return ok, f, "" if ok else ("a digit shot has a blank clock" if not drawn else "see detail")


def line(f):
    return "shots=%d mtime_after_run=%s mirrored=%s clock_ltr=%s sky_equal=%s expanded_unclipped=%s" % (
        f.get("shots", 0), f.get("mtime_after_run", "no"), f.get("mirrored", "no"), f.get("clock_ltr", "no"),
        f.get("sky_equal", "no"), f.get("expanded_unclipped", "no"))


def run():
    ok, f, why = judge(OUT)
    if not ok:
        print("I18N_SHOTS_FAIL " + line(f) + " " + why)
        return 1
    print("I18N_SHOTS_OK " + line(f))
    return 0


def make_bad(kind, src, dst):
    """Copy the run directory and damage it in one way."""
    shutil.copytree(src, dst)
    res = json.load(open(os.path.join(dst, "results.json")))
    now = time.time()

    def path_of(k):
        return os.path.join(dst, next(s["file"] for s in res["shots"] if s["kind"] == k))

    if kind == "stale":
        for s in res["shots"]:
            os.utime(os.path.join(dst, s["file"]), (now - 7200, now - 7200))
    elif kind == "not_mirrored":
        shutil.copyfile(path_of("en_home"), path_of("xb_home"))
    elif kind == "clock_mirrored":
        ImageOps.mirror(Image.open(path_of("en_home")).convert("RGB")).save(path_of("xb_home"))
    elif kind == "sky_differs":
        im = Image.open(path_of("xb_home")).convert("RGB")
        w, h = im.size
        im.paste((90, 20, 120), (int(w * 0.58), int(h * 0.055), int(w * 0.96), int(h * 0.115)))
        im.save(path_of("xb_home"))
    elif kind == "clipped_text":
        im = Image.open(path_of("xa_home")).convert("RGB")
        w, h = im.size
        im.paste((255, 255, 255), (int(w * 0.99), int(h * 0.3), w, int(h * 0.5)))
        im.save(path_of("xa_home"))
    elif kind == "blank_digits":
        for s in res["shots"]:
            if s["kind"] == "digits":
                im = Image.open(os.path.join(dst, s["file"])).convert("RGB")
                px = im.load()
                for y in range(im.height // 6):
                    for x in range(im.width):
                        if px[x, y] == SUN:
                            px[x, y] = (20, 10, 18)
                im.save(os.path.join(dst, s["file"]))
                break
    # Keep the damaged copy's results file fresh so only the damage is under test (except the stale case).
    if kind != "stale":
        for s in res["shots"]:
            os.utime(os.path.join(dst, s["file"]), (now + 1, now + 1))
    os.utime(os.path.join(dst, "results.json"), (now, now))
    res["run_started"] = now - 5 if kind != "stale" else res["run_started"]
    json.dump(res, open(os.path.join(dst, "results.json"), "w"))
    return dst


def selftest():
    if not os.path.exists(os.path.join(OUT, "results.json")):
        print("I18N_SELFTEST_FAIL no e2e output to damage: run make e2e-i18n")
        return 1
    work = tempfile.mkdtemp(prefix="gnomon-i18n-shots.")
    try:
        control = os.path.join(work, "control")
        shutil.copytree(OUT, control)
        res = json.load(open(os.path.join(control, "results.json")))
        res["run_started"] = time.time() - 5
        json.dump(res, open(os.path.join(control, "results.json"), "w"))
        now = time.time()
        for s in res["shots"]:
            os.utime(os.path.join(control, s["file"]), (now, now))
        control_ok, _, why = judge(control)
        caught = 0
        for kind in ("stale", "not_mirrored", "clock_mirrored", "sky_differs", "clipped_text", "blank_digits"):
            bad = make_bad(kind, OUT, os.path.join(work, kind))
            rejected = not judge(bad)[0]
            print("  %s: %s" % (kind, "rejected" if rejected else "ACCEPTED"), file=sys.stderr)
            caught += rejected
        if not control_ok:
            print("I18N_SELFTEST_FAIL the unmodified input was rejected: " + why)
            return 1
        print("I18N_SELFTEST caught=%d of 6" % caught)
        return 0 if caught == 6 else 1
    finally:
        shutil.rmtree(work, ignore_errors=True)


if __name__ == "__main__":
    sys.exit(run() if sys.argv[1:] == ["run"] else selftest() if sys.argv[1:] == ["selftest"] else 2)
