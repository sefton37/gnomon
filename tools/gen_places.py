#!/usr/bin/env python3
"""Builds the two bundled place tables from public-domain sources.

  places_zones.tsv   zone id, country, latitude, longitude: the IANA zone.tab point for every zone, plus a row for
                     every tz link alias (from tzdata.zi) so every id Android can report resolves to its target's point.
  places_cities.tsv  name, ISO country, latitude, longitude: every Natural Earth populated place (ASCII names).

Sources (both public domain): the tz database (zone.tab and tzdata.zi, release in the file header) and Natural Earth
ne_10m_populated_places_simple, version 5.1.2. Coordinates are rounded to 0.01 degree. Standard library only.

  python3 tools/gen_places.py --zoneinfo /usr/share/zoneinfo --naturalearth <ne zip> --out app/src/main/assets
"""
import argparse
import io
import struct
import zipfile
from pathlib import Path


def iso6709(text):
    """+DDMM+DDDMM or +DDMMSS+DDDMMSS to (lat, lon) in decimal degrees."""
    split = max(text.rfind("+"), text.rfind("-"))
    lat_s, lon_s = text[:split], text[split:]

    def one(s, deg_digits):
        sign = -1.0 if s[0] == "-" else 1.0
        body = s[1:]
        deg = int(body[:deg_digits])
        minutes = int(body[deg_digits:deg_digits + 2])
        seconds = int(body[deg_digits + 2:]) if len(body) > deg_digits + 2 else 0
        return sign * (deg + minutes / 60.0 + seconds / 3600.0)

    return one(lat_s, 2), one(lon_s, 3)


def zones(zoneinfo):
    rows = {}
    header = ""
    for line in (zoneinfo / "tzdata.zi").read_text().splitlines()[:1]:
        header = line.lstrip("# ").strip()
    for line in (zoneinfo / "zone.tab").read_text().splitlines():
        if not line or line.startswith("#"):
            continue
        cc, coords, tz = line.split("\t")[:3]
        lat, lon = iso6709(coords)
        rows[tz] = (cc, lat, lon)
    for line in (zoneinfo / "tzdata.zi").read_text().splitlines():
        parts = line.split()
        if len(parts) == 3 and parts[0] == "L":
            target, alias = parts[1], parts[2]
            if alias not in rows and target in rows:
                rows[alias] = rows[target]
    return header, rows


def dbf_records(blob):
    nrec, hlen, rlen = struct.unpack("<IHH", blob[4:12])
    fields = []
    pos = 32
    while blob[pos] != 0x0D:
        name = blob[pos:pos + 11].split(b"\0")[0].decode("ascii")
        length = blob[pos + 16]
        fields.append((name, length))
        pos += 32
    for i in range(nrec):
        rec = blob[hlen + i * rlen: hlen + (i + 1) * rlen]
        if rec[:1] == b"*":
            continue
        out, off = {}, 1
        for name, length in fields:
            out[name] = rec[off:off + length].decode("utf-8", "replace").strip()
            off += length
        yield out


def cities(zip_path):
    with zipfile.ZipFile(zip_path) as z:
        blob = z.read("ne_10m_populated_places_simple.dbf")
    rows = []
    for r in dbf_records(blob):
        name = r["nameascii"] or r["name"]
        name = "".join(ch for ch in name if 32 <= ord(ch) < 127 and ch != "\t").strip()
        if not name or name.startswith("#"):
            continue
        rows.append((name, r["iso_a2"] or "--", round(float(r["latitude"]), 2), round(float(r["longitude"]), 2)))
    rows.sort()
    return rows


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--zoneinfo", default="/usr/share/zoneinfo")
    ap.add_argument("--naturalearth", required=True)
    ap.add_argument("--out", required=True)
    a = ap.parse_args()
    out = Path(a.out)
    out.mkdir(parents=True, exist_ok=True)
    header, zrows = zones(Path(a.zoneinfo))
    with open(out / "places_zones.tsv", "w", newline="\n") as f:
        f.write(f"# IANA zone points: zone.tab plus tz link aliases, tz database {header}, public domain. id, country, lat, lon\n")
        for tz in sorted(zrows):
            cc, lat, lon = zrows[tz]
            f.write(f"{tz}\t{cc}\t{lat:.2f}\t{lon:.2f}\n")
    crows = cities(a.naturalearth)
    with open(out / "places_cities.tsv", "w", newline="\n") as f:
        for name, cc, lat, lon in crows:
            f.write(f"{name}\t{cc}\t{lat:.2f}\t{lon:.2f}\n")
    print(f"zones={len(zrows)} cities={len(crows)}")


if __name__ == "__main__":
    main()
