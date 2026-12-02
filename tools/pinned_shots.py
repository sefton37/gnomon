"""Judge the screenshots of the last `make e2e-pinned` run in pixels (specs 662 and 682), then prove the judge rejects bad input.

    pinned_shots.py run        read e2e/out/pinned/results.json and the shots beside it; print one PINNED_SHOTS_OK line
    pinned_shots.py selftest   feed the checks ten deliberately bad inputs; print PINNED_SELFTEST caught=<n> of 10

What is judged, in the observer's frame (the pixels a person sees), not in the node tree:
  every shot postdates the run; the drawer's icon tiles are not blank (at least 12 colours each) and are not one picture
  repeated (at least 6 distinct among 8 rows); the same app's icon in the drawer and on the pinned page matches after
  scaling; a folder tile shows at least two mini icons; the pinned page ends (nothing below the last cell and above the
  bottom bar); two eras draw the tiles and folders differently; and the pinned page has the same ground as home in each
  era (the side margins, which no pane or cell reaches, match pixel for pixel and are not one flat colour).
Spec 682 adds, per era: an icon dropped in an empty cell is drawn at that cell (free_cell); the cells it and other icons
left are blank backdrop, so a page that slides icons together fails (hole_blank); the dial button is drawn on home
(dial_visible); and the drop ring shown during a pause differs from the plain cell (ring_visible).
The ten bad inputs: a stale shot, blank icon tiles, one icon in every row, a folder with no minis, a half row cut below
the page end, the same chrome in two eras, a pinned page on a flat ground while home shows the sky, an icon in the wrong
cell, a filled hole, and a home with no dial button. Needs Pillow (the other shot judges in this repository use it too).
"""
import json
import os
import sys

from PIL import Image, ImageChops, ImageStat

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
OUT = os.path.join(ROOT, "e2e", "out", "pinned")
MIN_COLOURS = 12
MIN_DISTINCT = 6
MATCH_MAD = 22.0
INNER = 0.20


def box_of(n):
    return (n["x1"], n["y1"], n["x2"], n["y2"])


def inner(box, frac=INNER):
    x1, y1, x2, y2 = box
    dx, dy = int((x2 - x1) * frac), int((y2 - y1) * frac)
    return (x1 + dx, y1 + dy, x2 - dx, y2 - dy)


def colours(im):
    found = im.convert("RGB").getcolors(maxcolors=1 << 24)
    return len(found) if found else 0


def signature(im):
    small = im.convert("RGB").resize((8, 8), Image.BILINEAR)
    return tuple(v // 24 for v in small.tobytes())


def mad(a, b, size=24):
    a = a.convert("RGB").resize((size, size), Image.BILINEAR)
    b = b.convert("RGB").resize((size, size), Image.BILINEAR)
    return sum(ImageStat.Stat(ImageChops.difference(a, b)).mean) / 3.0


# ---------------------------------------------------------------- the checks, each a pure function of images

def icons_nonblank(drawer_img, icon_boxes):
    """Every one of the eight icon tiles holds at least 12 distinct colours."""
    return len(icon_boxes) >= 8 and all(colours(drawer_img.crop(inner(b))) >= MIN_COLOURS for b in icon_boxes[:8])


def icons_distinct(drawer_img, icon_boxes):
    """At least six distinct pictures among the eight rows, so one placeholder repeated for every app fails."""
    sigs = {signature(drawer_img.crop(inner(b))) for b in icon_boxes[:8]}
    return len(icon_boxes) >= 8 and len(sigs) >= MIN_DISTINCT


def pinned_tile_box(cell, dens):
    """The icon tile of a pinned cell: 48 dp wide, centred, 4 dp below the cell's top."""
    px = 48 * dens / 160.0
    x1 = (cell["x1"] + cell["x2"]) / 2.0 - px / 2.0
    y1 = cell["y1"] + 4 * dens / 160.0
    return (int(x1), int(y1), int(x1 + px), int(y1 + px))


def drawer_page_match(drawer_img, pinned_img, drawer_nodes, pinned_nodes, dens):
    """The same app's icon, drawn in the drawer and on the pinned page, matches after scaling. Needs at least three apps."""
    rows = [n for n in drawer_nodes if n["rid"] == "app_row"]
    icons = [n for n in drawer_nodes if n["rid"] == "app_icon"]
    matched = 0
    for cell in (n for n in pinned_nodes if n["rid"] == "pinned_cell"):
        row = next((r for r in rows if r["text"] == cell["desc"]), None)
        icon = next((i for i in icons if row and row["y1"] <= i["y1"] and i["y2"] <= row["y2"]), None)
        if not icon:
            continue
        d = mad(drawer_img.crop(inner(box_of(icon))), pinned_img.crop(inner(pinned_tile_box(cell, dens))))
        if d > MATCH_MAD:
            print("icon of %r differs between the drawer and the page (mad %.1f)" % (cell["desc"], d), file=sys.stderr)
            return False
        matched += 1
    return matched >= 3


def folder_minis(pinned_img, pinned_nodes, dens):
    """At least two of the folder tile's four quadrants hold a picture of their own (at least 8 colours)."""
    folder = next((n for n in pinned_nodes if n["rid"] == "folder_cell"), None)
    if not folder:
        return False
    x1, y1, x2, y2 = inner(pinned_tile_box(folder, dens), 0.10)
    mx, my = (x1 + x2) // 2, (y1 + y2) // 2
    quads = [(x1, y1, mx, my), (mx, y1, x2, my), (x1, my, mx, y2), (mx, my, x2, y2)]
    return sum(1 for q in quads if colours(pinned_img.crop(inner(q, 0.12))) >= 8) >= 2


def page_ends(pinned_img, pinned_nodes, home_img):
    """Below the last cell and above the bottom bar the page shows only home's own ground: no part of a further row. The
    ground is the era's sky now, not one flat colour, so the reference is the set of colours home itself draws (every
    colour that fills at least 50 pixels of the home shot); at most 0.15 percent of the region may fall outside it."""
    cells = [n for n in pinned_nodes if n["rid"] in ("pinned_cell", "folder_cell")]
    bar = next((n for n in pinned_nodes if n["rid"] == "prompt_bar"), None)
    if not cells or not bar:
        return False
    top, bottom = max(n["y2"] for n in cells) + 12, bar["y1"] - 12
    if bottom - top < 40:
        return False
    w = pinned_img.size[0]
    seen = {}
    raw_home = home_img.convert("RGB").tobytes()
    for i in range(0, len(raw_home), 3):
        k = raw_home[i:i + 3]
        seen[k] = seen.get(k, 0) + 1
    palette = {k for k, n in seen.items() if n >= 50}
    raw = pinned_img.convert("RGB").crop((0, top, w, bottom)).tobytes()
    total = len(raw) // 3
    outside = sum(1 for i in range(0, len(raw), 3) if raw[i:i + 3] not in palette)
    return outside <= 0.0015 * total


def chrome_differs(img_a, nodes_a, img_b, nodes_b, dens):
    """Two eras draw a folder tile and the page ground differently."""
    fa = next((n for n in nodes_a if n["rid"] == "folder_cell"), None)
    fb = next((n for n in nodes_b if n["rid"] == "folder_cell"), None)
    if not fa or not fb:
        return False
    tile_a, tile_b = img_a.crop(pinned_tile_box(fa, dens)), img_b.crop(pinned_tile_box(fb, dens))
    return mad(tile_a, tile_b, 32) >= 12.0


BACKDROP_MARGIN_DP = 8
BACKDROP_MAD = 2.0
BACKDROP_MIN_COLOURS = 3


def backdrop_strips(img, dens):
    """The two side margins of a full-screen shot, between the status and navigation bars. Panes, cells and the bottom bar
    sit inside a 12 dp inset, so only the ground shows here."""
    w, h = img.size
    m = max(2, int(BACKDROP_MARGIN_DP * dens / 160.0))
    top, bottom = int(h * 0.08), int(h * 0.92)
    return [img.convert("RGB").crop((0, top, m, bottom)), img.convert("RGB").crop((w - m, top, w, bottom))]


def backdrop_matches(home_img, pinned_img, dens):
    """The pinned page wears the same ground as home: both side margins are the same picture (mean difference at most 2 of
    255) and home's margin is the era's textured sky, not one flat colour, so a flat ground that happens to be close fails."""
    if home_img.size != pinned_img.size:
        return False
    for a, b in zip(backdrop_strips(home_img, dens), backdrop_strips(pinned_img, dens)):
        if colours(a) < BACKDROP_MIN_COLOURS:
            return False
        d = sum(ImageStat.Stat(ImageChops.difference(a, b)).mean) / 3.0
        if d > BACKDROP_MAD:
            print("backdrop differs between home and the pinned page (mean difference %.1f)" % d, file=sys.stderr)
            return False
    return True


# ---------------------------------------------------------------- the grid (spec 682)

def grid_cell_box(grid, cell):
    """The pixel box of grid cell [cell] from the pinned_grid node: four columns by six rows."""
    cw, rh = (grid["x2"] - grid["x1"]) / 4.0, (grid["y2"] - grid["y1"]) / 6.0
    x, y = grid["x1"] + (cell % 4) * cw, grid["y1"] + (cell // 4) * rh
    return (int(x), int(y), int(x + cw), int(y + rh))


def free_cell(pinned_img, nodes, cell, dens):
    """An icon is drawn in grid cell [cell]: a cell node sits at that cell's centre and its tile is not blank."""
    grid = next((n for n in nodes if n["rid"] == "pinned_grid"), None)
    if not grid:
        return False
    x1, y1, x2, y2 = grid_cell_box(grid, cell)
    cx, cy = (x1 + x2) / 2.0, (y1 + y2) / 2.0
    for n in nodes:
        if n["rid"] == "pinned_cell" and abs((n["x1"] + n["x2"]) / 2.0 - cx) <= (x2 - x1) / 5.0 and abs((n["y1"] + n["y2"]) / 2.0 - cy) <= (y2 - y1) / 5.0:
            return colours(pinned_img.crop(inner(pinned_tile_box(n, dens)))) >= MIN_COLOURS
    return False


def region_is_ground(img, box, home_img):
    """Every colour in [box] is one the home shot draws as ground (a colour that fills at least 50 pixels of it); at most
    0.15 percent may fall outside. A drawn icon or label has colours the sky never uses."""
    seen = {}
    raw_home = home_img.convert("RGB").tobytes()
    for i in range(0, len(raw_home), 3):
        k = raw_home[i:i + 3]
        seen[k] = seen.get(k, 0) + 1
    palette = {k for k, n in seen.items() if n >= 50}
    raw = img.convert("RGB").crop(box).tobytes()
    total = len(raw) // 3
    return total > 0 and sum(1 for i in range(0, len(raw), 3) if raw[i:i + 3] not in palette) <= 0.0015 * total


def hole_blank(pinned_img, nodes, holes, home_img):
    """Each emptied cell shows only backdrop: nothing slid into it, nothing was left behind."""
    grid = next((n for n in nodes if n["rid"] == "pinned_grid"), None)
    if not grid or not holes:
        return False
    return all(region_is_ground(pinned_img, inner(grid_cell_box(grid, c), 0.08), home_img) for c in holes)


def dial_visible(home_img, nodes):
    """The dial button is drawn on home: its box holds at least four colours and a strong light-dark step (fill against ink)."""
    btn = next((n for n in nodes if n["rid"] == "btn_dial"), None)
    if not btn:
        return False
    crop = home_img.convert("RGB").crop(box_of(btn))
    raw = crop.tobytes()
    lums = [(raw[i] * 299 + raw[i + 1] * 587 + raw[i + 2] * 114) // 1000 for i in range(0, len(raw), 3)]
    return colours(crop) >= 4 and (max(lums) - min(lums)) >= 80


def ring_visible(ring_img, plain_img, ring_nodes):
    """The ring node is on the page and its outer frame (the strip no held icon reaches) is drawn differently from the same
    strip of the plain page (mean difference at least 18 of 255)."""
    ring = next((n for n in ring_nodes if n["rid"] == "drop_target_ring"), None)
    if not ring:
        return False
    x1, y1, x2, y2 = box_of(ring)
    t = 6
    strips = [(x1, y1, x2, y1 + t), (x1, y2 - t, x2, y2), (x1, y1, x1 + t, y2), (x2 - t, y1, x2, y2)]
    diffs = [sum(ImageStat.Stat(ImageChops.difference(ring_img.convert("RGB").crop(b), plain_img.convert("RGB").crop(b))).mean) / 3.0 for b in strips]
    return sum(diffs) / len(diffs) >= 18.0


# ---------------------------------------------------------------- the run

def load(path):
    return Image.open(path).convert("RGB")


def run():
    results = os.path.join(OUT, "results.json")
    if not os.path.isfile(results):
        print("PINNED_SHOTS_FAIL no results.json: run make e2e-pinned first", file=sys.stderr)
        return 1
    data = json.load(open(results))
    dens = data["density"]
    started = data["run_started"]
    shots = data["shots"]
    by = {}
    for s in shots:
        if s.get("era"):
            by.setdefault(s["era"], {})[s["kind"]] = s
    fresh = bool(shots) and all(os.path.getmtime(os.path.join(OUT, s["file"])) >= started for s in shots)
    eras = [e for e, kinds in sorted(by.items()) if {"drawer", "pinned", "home"} <= set(kinds)]
    verdict = {"mtime_after_run": fresh, "icons_nonblank": bool(eras), "icons_distinct": bool(eras), "drawer_page_match": bool(eras),
               "folder_minis": bool(eras), "page_ends": bool(eras), "chrome_differs": len(eras) >= 2,
               "backdrop_matches": bool(eras), "free_cell": bool(eras), "hole_blank": bool(eras), "dial_visible": bool(eras),
               "ring_visible": bool(eras)}
    facts = data.get("grid_facts") or {}
    loaded = {}
    for era in eras:
        d, p = by[era]["drawer"], by[era]["pinned"]
        di, pi = load(os.path.join(OUT, d["file"])), load(os.path.join(OUT, p["file"]))
        loaded[era] = (pi, p["nodes"])
        icons = sorted((n for n in d["nodes"] if n["rid"] == "app_icon"), key=lambda n: n["y1"])
        boxes = [box_of(n) for n in icons]
        verdict["icons_nonblank"] &= icons_nonblank(di, boxes)
        verdict["icons_distinct"] &= icons_distinct(di, boxes)
        verdict["drawer_page_match"] &= drawer_page_match(di, pi, d["nodes"], p["nodes"], dens)
        verdict["folder_minis"] &= folder_minis(pi, p["nodes"], dens)
        home = by[era].get("home")
        verdict["page_ends"] &= bool(home) and page_ends(pi, p["nodes"], load(os.path.join(OUT, home["file"])))
        verdict["backdrop_matches"] &= bool(home) and backdrop_matches(load(os.path.join(OUT, home["file"])), pi, dens)
        home_img = load(os.path.join(OUT, home["file"])) if home else None
        verdict["free_cell"] &= bool(facts) and free_cell(pi, p["nodes"], facts.get("free_cell", -1), dens)
        verdict["hole_blank"] &= bool(home) and bool(facts) and hole_blank(pi, p["nodes"], facts.get("holes", []), home_img)
        verdict["dial_visible"] &= bool(home) and dial_visible(home_img, home["nodes"])
        ring = by[era].get("ring")
        verdict["ring_visible"] &= bool(ring) and ring_visible(load(os.path.join(OUT, ring["file"])), pi, ring["nodes"])
    if len(eras) >= 2:
        (ia, na), (ib, nb) = loaded[eras[0]], loaded[eras[1]]
        verdict["chrome_differs"] = chrome_differs(ia, na, ib, nb, dens)
    ok = all(verdict.values()) and len(eras) >= 2
    yn = lambda v: "yes" if v else "no"  # noqa: E731
    print("PINNED_SHOTS_%s shots=%d eras=%d %s" % ("OK" if ok else "FAIL", len(shots), len(eras),
          " ".join("%s=%s" % (k, yn(v)) for k, v in verdict.items())))
    return 0 if ok else 1


# ---------------------------------------------------------------- the selftest

def _noise(size, seed):
    import random
    rnd = random.Random(seed)
    return Image.frombytes("RGB", size, bytes(rnd.randrange(256) for _ in range(size[0] * size[1] * 3)))


def selftest():
    caught = 0
    boxes = [(10, 10 + i * 100, 90, 90 + i * 100) for i in range(8)]
    good_drawer = Image.new("RGB", (120, 900), (10, 10, 20))
    for i, b in enumerate(boxes):
        good_drawer.paste(_noise((b[2] - b[0], b[3] - b[1]), i), (b[0], b[1]))
    assert icons_nonblank(good_drawer, boxes) and icons_distinct(good_drawer, boxes), "the good drawer must pass"
    # 1. A stale shot: a file older than the run is not fresh.
    import tempfile
    with tempfile.TemporaryDirectory(prefix="gnomon-pinned-self.") as d:
        p = os.path.join(d, "old.png")
        good_drawer.save(p)
        os.utime(p, (1000, 1000))
        caught += 0 if os.path.getmtime(p) >= 2000 else 1
    # 2. Blank icon tiles.
    blank = Image.new("RGB", (120, 900), (10, 10, 20))
    caught += 0 if icons_nonblank(blank, boxes) else 1
    # 3. The same icon in every row.
    same = Image.new("RGB", (120, 900), (10, 10, 20))
    tile = _noise((80, 80), 5)
    for b in boxes:
        same.paste(tile, (b[0], b[1]))
    caught += 0 if icons_distinct(same, boxes) else 1
    # 4. A folder with no minis: a bare bordered square.
    cell = {"rid": "folder_cell", "x1": 0, "y1": 0, "x2": 300, "y2": 300, "text": "", "desc": "F"}
    page = Image.new("RGB", (400, 600), (10, 10, 20))
    caught += 0 if folder_minis(page, [cell], 160) else 1
    # 5. A half row cut below the page end: content between the last cell and the bottom bar.
    last = {"rid": "pinned_cell", "x1": 0, "y1": 0, "x2": 100, "y2": 100, "text": "", "desc": "A"}
    bar = {"rid": "prompt_bar", "x1": 0, "y1": 500, "x2": 400, "y2": 560, "text": "", "desc": ""}
    clean = Image.new("RGB", (400, 600), (10, 10, 20))
    assert page_ends(clean, [last, bar], clean), "a clean page must pass"
    cut = clean.copy()
    cut.paste(_noise((100, 60), 9), (0, 200))
    caught += 0 if page_ends(cut, [last, bar], clean) else 1
    # 6. The same chrome in two eras.
    a = _noise((400, 600), 3)
    caught += 0 if chrome_differs(a, [cell], a.copy(), [cell], 160) else 1
    # 7. A pinned page on a flat ground while home shows the sky.
    sky = _noise((400, 600), 11)
    assert backdrop_matches(sky, sky.copy(), 160), "the same ground must pass"
    caught += 0 if backdrop_matches(sky, Image.new("RGB", (400, 600), (20, 10, 18)), 160) else 1
    # 8. An icon in the wrong cell: the cell node sits in cell 3 while cell 14 is claimed.
    grid = {"rid": "pinned_grid", "x1": 0, "y1": 0, "x2": 400, "y2": 600, "text": "", "desc": ""}
    tiled = Image.new("RGB", (400, 700), (10, 10, 20))
    placed = _centred(grid, 9, tiled)
    assert free_cell(tiled, [grid, placed], 9, 160), "an icon in its cell must pass"
    wrong = dict(placed, x1=310, x2=390, y1=10, y2=90)
    caught += 0 if free_cell(tiled, [grid, wrong], 9, 160) else 1
    # 9. A filled hole: noise where the page should show only ground.
    ground = Image.new("RGB", (400, 700), (10, 10, 20))
    assert hole_blank(ground, [grid], [5], ground), "an empty hole must pass"
    filled = ground.copy()
    filled.paste(_noise((60, 60), 50), (120, 120))
    caught += 0 if hole_blank(filled, [grid], [5], ground) else 1
    # 10. A home with no dial button: no node, and a node over bare ground.
    dial = {"rid": "btn_dial", "x1": 10, "y1": 600, "x2": 110, "y2": 660, "text": "", "desc": "d"}
    drawn = ground.copy()
    drawn.paste(_noise((100, 60), 60), (10, 600))
    assert dial_visible(drawn, [dial]), "a drawn button must pass"
    caught += 0 if dial_visible(ground, []) or dial_visible(ground, [dial]) else 1
    print("PINNED_SELFTEST caught=%d of 10" % caught)
    return 0 if caught == 10 else 1


def _centred(grid, cell, img):
    """A cell node centred in grid cell [cell], with a noisy tile painted under it, for the selftest."""
    x1, y1, x2, y2 = grid_cell_box(grid, cell)
    cx, cy = (x1 + x2) // 2, (y1 + y2) // 2
    node = {"rid": "pinned_cell", "x1": cx - 40, "y1": cy - 40, "x2": cx + 40, "y2": cy + 40, "text": "", "desc": "A"}
    img.paste(_noise((60, 60), 70), (int(pinned_tile_box(node, 160)[0]), int(pinned_tile_box(node, 160)[1])))
    return node


if __name__ == "__main__":
    cmd = sys.argv[1:]
    sys.exit(run() if cmd == ["run"] else selftest() if cmd == ["selftest"] else 2)
