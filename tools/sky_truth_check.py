"""Judge the sky screenshots of the last `make e2e-sky` run in the observer's frame (pixels), against an independent
sun and moon.

    sky_truth_check.py run        judge e2e/out/sky: for every shot, the sun disc, the sky band, the moon's lit side and
                                  lit fraction, and the absence of sun or moon where they are below the horizon.
                                  Prints SKY_OK scenarios=8 ..., or SKY_FAIL lines.
    sky_truth_check.py selftest   feed the judge six bad inputs made from the real shots; all six must be rejected, and
                                  the unmodified input must pass. Prints SELFTEST_OK caught=6 of 6.

The astronomy below is a THIRD implementation, written on purpose with different formulas from the app (which uses the
NOAA equation-of-time route for the sun and the full Meeus lunar series) and from the unit-test reference (JPL DE421):
the sun by the low-precision almanac series with sidereal time, the moon by the six-term almanac series. It is the
tool's own statement of where the sun and moon are, not a read of the app's tables. Standard library plus Pillow.
"""
import copy
import datetime as dt
import json
import math
import os
import sys
import time

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
OUT = os.path.join(ROOT, "e2e", "out", "sky")
ASSETS = os.path.join(ROOT, "app", "src", "main", "assets")
MAX_AGE_S = 2 * 3600
RAD = math.pi / 180.0
HORIZON = -0.833

# The sky scene, written out again: the view faces the equator, screen x is azimuth around the full circle with the
# equator-facing direction in the middle, the horizon is 70 percent down and 90 degrees is 12 percent down.
HORIZON_FRAC = 0.70
ZENITH_FRAC = 0.12


# ---------------------------------------------------------------- astronomy (independent)

def jd_of(ms):
    return ms / 86400000.0 + 2440587.5


def norm(a):
    return a % 360.0


def sun_equatorial(jd):
    n = jd - 2451545.0
    mean_long = norm(280.460 + 0.9856474 * n)
    g = norm(357.528 + 0.9856003 * n) * RAD
    lam = (mean_long + 1.915 * math.sin(g) + 0.020 * math.sin(2 * g)) * RAD
    eps = (23.439 - 0.0000004 * n) * RAD
    ra = math.atan2(math.cos(eps) * math.sin(lam), math.cos(lam))
    dec = math.asin(math.sin(eps) * math.sin(lam))
    return ra, dec, lam


def gmst_deg(jd):
    return norm(280.46061837 + 360.98564736629 * (jd - 2451545.0))


def horizontal(lat, lon, ra, dec, jd):
    """Azimuth (from north, clockwise) and elevation in degrees for an equatorial position."""
    h = (gmst_deg(jd) + lon) * RAD - ra
    phi = lat * RAD
    sin_el = math.sin(phi) * math.sin(dec) + math.cos(phi) * math.cos(dec) * math.cos(h)
    el = math.asin(max(-1.0, min(1.0, sin_el)))
    # from-north azimuth through the east-north-up vector, so no formula is shared with the app
    east = -math.cos(dec) * math.sin(h)
    north = math.sin(dec) * math.cos(phi) - math.cos(dec) * math.cos(h) * math.sin(phi)
    return norm(math.degrees(math.atan2(east, north))), math.degrees(el)


def sun_altaz(ms, lat, lon):
    jd = jd_of(ms)
    ra, dec, _ = sun_equatorial(jd)
    return horizontal(lat, lon, ra, dec, jd)


def moon_equatorial(jd):
    """The six-term almanac series for the moon: about a third of a degree, enough to place a disc to a cell."""
    t = (jd - 2451545.0) / 36525.0
    lam = (218.32 + 481267.881 * t + 6.29 * math.sin((135.0 + 477198.87 * t) * RAD) - 1.27 * math.sin((259.3 - 413335.36 * t) * RAD)
           + 0.66 * math.sin((235.7 + 890534.22 * t) * RAD) + 0.21 * math.sin((269.9 + 954397.74 * t) * RAD)
           - 0.19 * math.sin((357.5 + 35999.05 * t) * RAD) - 0.11 * math.sin((186.5 + 966404.03 * t) * RAD))
    bet = (5.13 * math.sin((93.3 + 483202.02 * t) * RAD) + 0.28 * math.sin((228.2 + 960400.89 * t) * RAD)
           - 0.28 * math.sin((318.3 + 6003.15 * t) * RAD) - 0.17 * math.sin((217.6 - 407332.21 * t) * RAD))
    par = (0.9508 + 0.0518 * math.cos((135.0 + 477198.87 * t) * RAD) + 0.0095 * math.cos((259.3 - 413335.36 * t) * RAD)
           + 0.0078 * math.cos((235.7 + 890534.22 * t) * RAD) + 0.0028 * math.cos((269.9 + 954397.74 * t) * RAD))
    l, b = lam * RAD, bet * RAD
    x, y, z = math.cos(b) * math.cos(l), math.cos(b) * math.sin(l), math.sin(b)
    eps = 23.4393 * RAD
    xe, ye, ze = x, y * math.cos(eps) - z * math.sin(eps), y * math.sin(eps) + z * math.cos(eps)
    return math.atan2(ye, xe), math.asin(ze), norm(lam), par


def moon_altaz(ms, lat, lon):
    jd = jd_of(ms)
    ra, dec, _, par = moon_equatorial(jd)
    az, el = horizontal(lat, lon, ra, dec, jd)
    return az, el - par * math.cos(el * RAD)


def moon_phase_info(ms):
    """(illuminated fraction, waxing) from the elongation of the two series."""
    jd = jd_of(ms)
    _, _, lam_sun = sun_equatorial(jd)
    _, _, lam_moon, _ = moon_equatorial(jd)
    elong = norm(lam_moon - math.degrees(lam_sun))
    return (1.0 - math.cos(elong * RAD)) / 2.0, elong < 180.0


def unit(az, el):
    a, e = az * RAD, el * RAD
    return (math.cos(e) * math.sin(a), math.cos(e) * math.cos(a), math.sin(e))


def sun_direction_from_moon(ms, lat, lon):
    """Angle (radians, from screen-up clockwise toward screen-right, right = increasing azimuth) of the sun as seen
    from the moon, from plain vector geometry in the local horizon frame."""
    saz, sel = sun_altaz(ms, lat, lon)
    maz, mel = moon_altaz(ms, lat, lon)
    s = unit(saz, sel)
    a, e = maz * RAD, mel * RAD
    right = (math.cos(a), -math.sin(a), 0.0)
    up = (-math.sin(e) * math.sin(a), -math.sin(e) * math.cos(a), math.cos(e))
    dx = sum(si * ri for si, ri in zip(s, right))
    dy = sum(si * ui for si, ui in zip(s, up))
    return math.atan2(dx, dy)


def local_midnight_ms(year, month, day, offset_min):
    base = dt.datetime(year, month, day, tzinfo=dt.timezone.utc)
    return int(base.timestamp() * 1000) - offset_min * 60000


def sun_event_ms(lat, lon, year, month, day, offset_min, rising):
    """Sunrise or sunset of the local date by scanning the elevation each minute and bisecting the crossing."""
    start = local_midnight_ms(year, month, day, offset_min)

    def f(ms):
        return sun_altaz(ms, lat, lon)[1] - HORIZON

    prev = f(start)
    for m in range(1, 1441):
        cur = f(start + m * 60000)
        if (prev < 0 <= cur) if rising else (prev >= 0 > cur):
            lo, hi = start + (m - 1) * 60000, start + m * 60000
            for _ in range(30):
                mid = (lo + hi) // 2
                if (f(mid) >= 0) == (cur >= 0):
                    hi = mid
                else:
                    lo = mid
            return hi
        prev = cur
    return None


def pair_instant(lat_a, lon_a, lat_b, lon_b, start_ms, days=180):
    """The whole hour in the window at which the moon stands highest for the lower of the two places, with the moon
    between a fifth and four fifths lit and its lit side clearly left or right in both. Two places a hemisphere and a
    long way apart rarely share the moon, so this is the best moment the window offers. None if there is none."""
    best, best_ms = None, None
    for h in range(days * 24):
        ms = start_ms + h * 3600000
        frac, _ = moon_phase_info(ms)
        if not 0.2 <= frac <= 0.8:
            continue
        els = [moon_altaz(ms, la, lo)[1] for la, lo in ((lat_a, lon_a), (lat_b, lon_b))]
        sides = [abs(math.sin(sun_direction_from_moon(ms, la, lo))) for la, lo in ((lat_a, lon_a), (lat_b, lon_b))]
        if min(els) >= 8.0 and min(sides) >= 0.5 and (best is None or min(els) > best):
            best, best_ms = min(els), ms
    return best_ms


# ---------------------------------------------------------------- the bundled tables (read as data, not as code)

def _rows(name):
    with open(os.path.join(ASSETS, name)) as fh:
        for line in fh:
            if line.strip() and not line.startswith("#"):
                parts = line.rstrip("\n").split("\t")
                if len(parts) == 4:
                    yield parts[0], float(parts[2]), float(parts[3])


def zone_point(zone):
    return next(((lat, lon) for zid, lat, lon in _rows("places_zones.tsv") if zid == zone), None)


def city_point(name):
    return next(((lat, lon) for cid, lat, lon in _rows("places_cities.tsv") if cid == name), None)


# ---------------------------------------------------------------- the judge

SUN_RGB = (255, 227, 161)
MOON_RGB = (246, 230, 204)


def rgb(v):
    return (v >> 16, (v >> 8) & 255, v & 255)


# The sky colours of the default (16-bit) era, written out here: night, glow and day stops, and which stops each band uses.
N = [rgb(c) for c in (0x0B0612, 0x140A1E, 0x24123A, 0x3A1A40)]
G = [rgb(c) for c in (0x24123A, 0x5A2350, 0xC2452E, 0xF06A2C, 0xFFC35C)]
D = [rgb(c) for c in (0x3B3F8F, 0x6A6FC4, 0xAAA6DC, 0xF6C98C)]
BAND_COLOURS = {
    "night": set(N),
    "astronomical": {N[1], N[2], N[3], G[1]},
    "nautical": {N[2], N[3], G[1], G[2]},
    "civil": set(G),
    "golden": {D[0], D[1], G[3], G[4]},
    "day": set(D),
}
UNION = set().union(*BAND_COLOURS.values())


def band_of(elev):
    for limit, name in ((-18.0, "night"), (-12.0, "astronomical"), (-6.0, "nautical"), (HORIZON, "civil"), (6.0, "golden")):
        if elev < limit:
            return name
    return "day"


def geometry(width, height):
    cell = max(1, int(width / 90.0 + 0.5))
    return cell, -(-width // cell), -(-height // cell)


def expected_cell(cols, rows, az, el, southern):
    eq = 0.0 if southern else 180.0
    rel = ((az - eq + 540.0) % 360.0) - 180.0
    return (rel + 180.0) / 360.0 * cols, rows * HORIZON_FRAC - el / 90.0 * (rows * (HORIZON_FRAC - ZENITH_FRAC))


def cell_grid(im):
    w, h = im.size
    cell, cols, rows = geometry(w, h)
    px = im.convert("RGB").load()
    return [[px[min(w - 1, c * cell + cell // 2), min(h - 1, r * cell + cell // 2)] for c in range(cols)] for r in range(rows)], cell, cols, rows


def components(mask, min_size):
    """4-connected components of a boolean grid, each a list of (row, col), largest first, at least min_size cells."""
    rows, cols = len(mask), len(mask[0])
    seen = [[False] * cols for _ in range(rows)]
    out = []
    for r in range(rows):
        for c in range(cols):
            if mask[r][c] and not seen[r][c]:
                stack, comp = [(r, c)], []
                seen[r][c] = True
                while stack:
                    y, x = stack.pop()
                    comp.append((y, x))
                    for yy, xx in ((y + 1, x), (y - 1, x), (y, x + 1), (y, x - 1)):
                        if 0 <= yy < rows and 0 <= xx < cols and mask[yy][xx] and not seen[yy][xx]:
                            seen[yy][xx] = True
                            stack.append((yy, xx))
                if len(comp) >= min_size:
                    out.append(comp)
    return sorted(out, key=len, reverse=True)


def bbox(comp):
    ys = [p[0] for p in comp]
    xs = [p[1] for p in comp]
    return min(ys), max(ys), min(xs), max(xs)


def sky_band(grid, rows, cols, skip):
    """The band whose colour set best explains the sky colours between the top panes and the ridges."""
    counts = {}
    total = 0
    for r in range(int(rows * 0.10), int(rows * 0.62)):
        for c in range(cols):
            if any((r - sr) ** 2 + (c - sc) ** 2 <= (2 * sd) ** 2 for sr, sc, sd in skip):
                continue
            colour = grid[r][c]
            if colour in UNION:
                counts[colour] = counts.get(colour, 0) + 1
                total += 1
    if total < 500:
        return None, 0.0
    best, best_score = None, -1.0
    for name, colours in BAND_COLOURS.items():
        cover = sum(counts.get(c, 0) for c in colours) / total
        fill = sum(1 for c in colours if counts.get(c, 0) / total >= 0.01) / len(colours)
        if cover * fill > best_score:
            best, best_score = name, cover * fill
    return best, best_score


def judge_shot(shot, folder, started, now):
    """(failures, measurements) for one entry of results.json."""
    fails, meas = [], {}
    tag = shot["file"]
    from PIL import Image
    pinned = os.path.join(folder, shot["pinned_file"])
    if not os.path.exists(pinned):
        return ["%s: pinned shot missing" % tag], meas
    age = now - os.path.getmtime(pinned)
    if os.path.getmtime(pinned) < started - 5 or age > MAX_AGE_S:
        return ["%s: stale file (age %ds, run started %ds before now)" % (tag, age, now - started)], meas
    grid, cell, cols, rows = cell_grid(Image.open(pinned))
    r_disc = max(3, cols // 14)
    ms = shot["utc_ms"]
    place = shot["place"]
    suns = components([[p == SUN_RGB for p in row] for row in grid], 12)
    moons = components([[p == MOON_RGB for p in row] for row in grid], 12)

    if shot["kind"] == "fallback":
        # The first phase's clock mapping: the zone has no table row, so nothing is invented.
        minute = (ms // 60000 - 300) % 1440
        frac = min(1.0, max(0.0, (minute - 300) / 960.0))
        ex, ey = cols * (0.12 + 0.76 * frac), rows * 0.17
        if not suns:
            return ["%s: no sun disc in the clock sky" % tag], meas
        y0, y1, x0, x1 = bbox(suns[0])
        meas["fallback_dx"] = abs((x0 + x1 + 1) / 2.0 - ex)
        if meas["fallback_dx"] > 1.6 or abs((y0 + y1 + 1) / 2.0 - ey) > 1.6:
            fails.append("%s: the clock-sky sun is not at the first phase's position" % tag)
        return fails, meas

    lat, lon = place["lat"], place["lon"]
    southern = lat < 0
    saz, sel = sun_altaz(ms, lat, lon)
    maz, mel = moon_altaz(ms, lat, lon)
    illum, _ = moon_phase_info(ms)
    meas.update(sun_el=sel, moon_el=mel, illum=illum)

    # Sun disc: where it must be, or absent.
    if sel > 3.0:
        if not suns:
            fails.append("%s: no sun disc, but the sun is %.1f degrees up" % (tag, sel))
        else:
            ex, ey = expected_cell(cols, rows, saz, sel, southern)
            y0, y1, x0, x1 = bbox(suns[0])
            dx = abs((x0 + x1 + 1) / 2.0 - ex)
            meas["sun_dx"] = dx
            if dx > 1.6:
                fails.append("%s: sun column off by %.1f cells" % (tag, dx))
            if sel >= 14.0:
                dy = abs(y0 - (ey - r_disc))
                meas["sun_dy"] = dy
                if dy > 1.6:
                    fails.append("%s: sun row off by %.1f cells" % (tag, dy))
            # A picked place must beat the zone: the sun is not where the zone's own point would put it.
            if shot["scenario"] in (6, 7):
                zp = zone_point(shot["zone"])
                zaz, zel = sun_altaz(ms, zp[0], zp[1])
                zx, _ = expected_cell(cols, rows, zaz, zel, zp[0] < 0)
                if abs((x0 + x1 + 1) / 2.0 - zx) < 3.0:
                    fails.append("%s: the sun sits where the time zone's point would put it" % tag)
    elif sel < -3.0 and suns:
        fails.append("%s: a sun disc is drawn with the sun %.1f degrees below the horizon" % (tag, -sel))

    # Sky band from the solar elevation.
    skip = [(c[0], c[1], r_disc) for c in [((bbox(m)[0] + bbox(m)[1]) // 2, (bbox(m)[2] + bbox(m)[3]) // 2) for m in suns[:1] + moons[:1]]]
    skip = [(r, c, r_disc) for r, c, _ in skip]
    band, score = sky_band(grid, rows, cols, skip)
    meas["band"] = band
    if band != band_of(sel):
        fails.append("%s: sky band reads %s, the sun's elevation %.1f says %s" % (tag, band, sel, band_of(sel)))

    # Moon: absent below the horizon; above, its lit side and (when clear of the ridges) its lit fraction.
    if mel > 3.0:
        if not moons:
            fails.append("%s: no moon, but it is %.1f degrees up" % (tag, mel))
        else:
            mx, my = expected_cell(cols, rows, maz, mel, southern)
            y0, y1, x0, x1 = bbox(moons[0])
            lit = len(moons[0])
            disc = sum(1 for dy in range(-r_disc, r_disc + 1) for dx in range(-r_disc, r_disc + 1) if dx * dx + dy * dy <= r_disc * r_disc)
            # The disc is whole only when clear of the ridges, so the lit fraction is judged there.
            if mel >= 22.0:
                meas["moon_fraction"] = lit / disc
                if abs(lit / disc - illum) > 0.12:
                    fails.append("%s: moon lit fraction %.2f, expected %.2f" % (tag, lit / disc, illum))
            # The lit part sits toward the sun's side of the disc's expected centre (the sun's direction from the moon).
            side = math.sin(sun_direction_from_moon(ms, lat, lon))
            if abs(side) >= 0.4 and illum < 0.9:
                shift = sum(p[1] for p in moons[0]) / lit + 0.5 - (int(mx) + 0.5)
                meas["moon_shift"] = shift
                if shift * side <= 0:
                    fails.append("%s: moon lit side is wrong (shift %.1f cells, the sun is to the %s)" % (tag, shift, "right" if side > 0 else "left"))
    elif mel < -3.0 and moons:
        fails.append("%s: a moon is drawn with the moon %.1f degrees below the horizon" % (tag, -mel))
    return fails, meas


def judge(folder, now=None):
    """(summary line or None, failure lines) for a results folder."""
    now = time.time() if now is None else now
    path = os.path.join(folder, "results.json")
    if not os.path.exists(path):
        return None, ["no results.json: run make e2e-sky first"]
    with open(path) as fh:
        data = json.load(fh)
    fails, sun_dx, scenarios = [], [], set()
    for shot in data["shots"]:
        f, meas = judge_shot(shot, folder, data["run_started"], now)
        fails += f
        scenarios.add(shot["scenario"])
        if "sun_dx" in meas:
            sun_dx.append(meas["sun_dx"])
        print("  %s %s" % (shot["file"], {k: (round(v, 2) if isinstance(v, float) else v) for k, v in meas.items()}), file=sys.stderr)
    if len(scenarios) != 8:
        fails.append("scenarios present: %s, expected all eight" % sorted(scenarios))
    line = None
    if not fails:
        line = "SKY_OK scenarios=%d shots=%d sun_max_dx_cells=%.2f" % (len(scenarios), len(data["shots"]), max(sun_dx) if sun_dx else 0.0)
    return line, fails


# ---------------------------------------------------------------- self test: six bad inputs

def selftest():
    import shutil
    import tempfile
    from PIL import Image, ImageDraw, ImageOps
    if not os.path.exists(os.path.join(OUT, "results.json")):
        print("SELFTEST_FAIL no e2e results to build the bad inputs from", file=sys.stderr)
        return 1
    with open(os.path.join(OUT, "results.json")) as fh:
        data = json.load(fh)
    line, fails = judge(OUT)
    if fails:
        print("SELFTEST_FAIL the unmodified shots do not pass: %s" % fails[:2], file=sys.stderr)
        return 1

    def by_file(name):
        return next(s for s in data["shots"] if s["file"] == name)

    work = tempfile.mkdtemp(prefix="sky-selftest.")
    caught = 0

    def make(mutate):
        d = os.path.join(work, "case%d" % make.n)
        make.n += 1
        shutil.copytree(OUT, d)
        with open(os.path.join(d, "results.json")) as fh:
            res = json.load(fh)
        mutate(d, res)
        with open(os.path.join(d, "results.json"), "w") as fh:
            json.dump(res, fh)
        return judge(d)[1]
    make.n = 0

    def pinned(d, name):
        return os.path.join(d, by_file(name)["pinned_file"])

    def mirror(name):
        def f(d, res):
            p = pinned(d, name)
            ImageOps.mirror(Image.open(p).convert("RGB")).save(p)
        return f

    def full_moon(d, res):
        p = pinned(d, "s2-chicago-sunset-after.png")
        im = Image.open(p).convert("RGB")
        s = by_file("s2-chicago-sunset-after.png")
        w, h = im.size
        cell, cols, rows = geometry(w, h)
        az, el = moon_altaz(s["utc_ms"], s["place"]["lat"], s["place"]["lon"])
        mx, my = expected_cell(cols, rows, az, el, s["place"]["lat"] < 0)
        r = max(3, cols // 14)
        ImageDraw.Draw(im).ellipse([(mx - r) * cell, (my - r) * cell, (mx + r + 1) * cell, (my + r + 1) * cell], fill=MOON_RGB)
        im.save(p)

    def stale(d, res):
        p = pinned(d, "s1-chicago-noon.png")
        old = time.time() - 4 * 3600
        os.utime(p, (old, old))

    def wrong_scenario(d, res):
        shutil.copyfile(pinned(d, "s1-chicago-noon.png"), pinned(d, "s2-chicago-sunset-before.png"))

    def day_as_night(d, res):
        shutil.copyfile(pinned(d, "s1-chicago-noon.png"), pinned(d, "s5-polar-night.png"))

    cases = [
        ("sun mirrored", mirror("s2-chicago-sunset-before.png")),
        ("moon side flipped", mirror("s4-moon-sydney.png")),
        ("moon fraction wrong", full_moon),
        ("a stale file", stale),
        ("a wrong-scenario shot", wrong_scenario),
        ("a day sky filed as night", day_as_night),
    ]
    for label, mutate in cases:
        bad = make(mutate)
        caught += 1 if bad else 0
        print("  %s: %s" % (label, ("rejected: " + bad[0]) if bad else "ACCEPTED"), file=sys.stderr)
    shutil.rmtree(work, ignore_errors=True)
    print("SELFTEST_OK caught=%d of %d" % (caught, len(cases)) if caught == len(cases) else "SELFTEST_FAIL caught=%d of %d" % (caught, len(cases)))
    return 0 if caught == len(cases) else 1


def main(argv):
    if argv == ["run"]:
        line, fails = judge(OUT)
        for f in fails:
            print("SKY_FAIL", f)
        if line:
            print(line)
        return 0 if line else 1
    if argv == ["selftest"]:
        return selftest()
    return 2


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
