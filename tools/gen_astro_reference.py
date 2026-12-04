#!/usr/bin/env python3
"""Writes app/src/test/resources/astro_reference.tsv from the JPL DE421 ephemeris through Skyfield.

DE421 is an ephemeris independent of the Meeus and NOAA series the app implements, so the unit tests compare two
different methods. This is a development tool: Skyfield and the ephemeris file are never part of the app.

  python3 tools/gen_astro_reference.py --ephemeris <de421.bsp> --out app/src/test/resources/astro_reference.tsv

Row kinds (tab separated, '#' lines are comments):
  sun    place, lat, lon, local date, utc offset minutes, sunrise HH:MM local, sunset HH:MM local, state, source, fetched
  moon   place, lat, lon, utc instant, illuminated fraction, waxing 1/0, source, fetched
  phase  utc instant, event, source, fetched
The horizon for sunrise and sunset is the -0.8333 degree convention (refraction and the solar radius).
"""
import argparse
import datetime as dt

from skyfield import almanac
from skyfield.api import Loader, wgs84

SOURCE = "JPL-DE421"

# place, lat, lon, date, utc offset minutes on that date
SUN_CASES = [
    ("London", 51.51, -0.13, "2026-06-21", 60),
    ("London", 51.51, -0.13, "2026-12-21", 0),
    ("New York", 40.71, -74.01, "2026-03-20", -240),
    ("Sydney", -33.87, 151.21, "2026-12-21", 660),
    ("Sydney", -33.87, 151.21, "2026-06-21", 600),
    ("Ushuaia", -54.80, -68.30, "2026-06-21", -180),
    ("Ushuaia", -54.80, -68.30, "2026-12-21", -180),
    ("Cape Town", -33.92, 18.42, "2026-09-22", 120),
    ("Quito", -0.18, -78.47, "2026-03-20", -300),
    ("Singapore", 1.35, 103.82, "2026-12-21", 480),
    ("Mumbai", 19.08, 72.88, "2026-06-21", 330),
    ("Tokyo", 35.68, 139.69, "2026-09-22", 540),
    ("Reykjavik", 64.15, -21.94, "2026-05-15", 0),
    ("Reykjavik", 64.15, -21.94, "2026-12-21", 0),
    ("Helsinki", 60.17, 24.94, "2026-12-21", 120),
    ("Anchorage", 61.22, -149.90, "2026-06-21", -480),
    ("Tromso", 69.65, 18.96, "2026-12-21", 60),
    ("Tromso", 69.65, 18.96, "2026-06-21", 120),
    ("Tromso", 69.65, 18.96, "2026-02-15", 60),
    ("Utqiagvik", 71.29, -156.79, "2026-12-21", -540),
    ("Utqiagvik", 71.29, -156.79, "2026-03-21", -480),
    ("McMurdo", -77.85, 166.67, "2026-12-21", 780),
    ("McMurdo", -77.85, 166.67, "2026-06-21", 720),
]

MOON_PLACES = [("London", 51.51, -0.13), ("Sydney", -33.87, 151.21), ("Quito", -0.18, -78.47), ("Reykjavik", 64.15, -21.94)]
MOON_TIMES = [
    "2026-01-03T20:00", "2026-01-10T03:00", "2026-01-18T22:00", "2026-02-02T01:00", "2026-02-10T18:00",
    "2026-02-27T21:00", "2026-03-06T12:00", "2026-03-15T05:00", "2026-04-01T23:00", "2026-04-09T16:00",
    "2026-05-04T02:00", "2026-05-12T20:00", "2026-06-07T09:00", "2026-06-23T14:00", "2026-07-10T22:00",
    "2026-08-02T04:00", "2026-09-14T19:00", "2026-10-21T01:00",
]


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--ephemeris", required=True)
    ap.add_argument("--out", required=True)
    a = ap.parse_args()
    load = Loader(str(__import__("pathlib").Path(a.ephemeris).parent))
    eph = load(__import__("pathlib").Path(a.ephemeris).name)
    ts = load.timescale()
    fetched = dt.date.today().isoformat()
    rows = [
        "# Reference values for the sun and moon tests, from the JPL DE421 ephemeris through Skyfield (tools/gen_astro_reference.py).",
        f"# source JPL-DE421, fetched {fetched}. sun: place, lat, lon, date, utc offset min, sunrise, sunset, state, source, fetched.",
    ]
    for place, lat, lon, date, off in SUN_CASES:
        y, m, d = map(int, date.split("-"))
        t0 = ts.utc(y, m, d, 0, -off)
        t1 = ts.utc(y, m, d, 0, -off + 1440)
        topos = wgs84.latlon(lat, lon)
        f = almanac.sunrise_sunset(eph, topos)
        times, events = almanac.find_discrete(t0, t1, f)
        rise = next((t for t, e in zip(times, events) if e == 1), None)
        sset = next((t for t, e in zip(times, events) if e == 0), None)
        if rise is None and sset is None:
            up = bool(f(ts.tt_jd((t0.tt + t1.tt) / 2)))
            state, r, s = ("polar_day" if up else "polar_night"), "-", "-"
        else:
            assert rise is not None and sset is not None, (place, date)
            state = "normal"

            def hm(t):
                minutes = round((t.tt - t0.tt) * 1440)
                return f"{minutes // 60:02d}:{minutes % 60:02d}"

            r, s = hm(rise), hm(sset)
        rows.append("\t".join(["sun", place, f"{lat}", f"{lon}", date, str(off), r, s, state, SOURCE, fetched]))
    waxing_seen = set()
    for i, stamp in enumerate(MOON_TIMES):
        place, lat, lon = MOON_PLACES[i % len(MOON_PLACES)]
        when = dt.datetime.fromisoformat(stamp)
        t = ts.utc(when.year, when.month, when.day, when.hour, when.minute)
        illum = float(almanac.fraction_illuminated(eph, "moon", t))
        waxing = 1 if almanac.moon_phase(eph, t).degrees < 180 else 0
        waxing_seen.add(waxing)
        rows.append("\t".join(["moon", place, f"{lat}", f"{lon}", stamp + ":00Z", f"{illum:.4f}", str(waxing), SOURCE, fetched]))
    t0 = ts.utc(2026, 1, 1)
    t1 = ts.utc(2026, 5, 1)
    times, phases = almanac.find_discrete(t0, t1, almanac.moon_phases(eph))
    names = ["new", "first_quarter", "full", "last_quarter"]
    for t, p in zip(times, phases):
        iso = t.utc_datetime().strftime("%Y-%m-%dT%H:%M:%SZ")
        rows.append("\t".join(["phase", iso, names[int(p)], SOURCE, fetched]))
    with open(a.out, "w", newline="\n") as fh:
        fh.write("\n".join(rows) + "\n")
    print(f"rows={len(rows)} waxing_kinds={sorted(waxing_seen)}")


if __name__ == "__main__":
    main()
