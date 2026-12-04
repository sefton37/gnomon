# Data sources

Everything Gnomon bundles that it did not write, with where it came from, its licence and the fetch date. Both place
tables are read-only assets and carry no personal data. Every licence below is public domain or MIT, so none needs an
attribution screen, and none is share-alike or non-commercial.

## Place tables (app/src/main/assets)

Each file is identified by the first 16 hex characters of its sha256. `tools/gen_places.py` rebuilds both from the sources.

places_zones.tsv 8c1dc6515de88edd
places_cities.tsv 8763465e9f3f8af1

### places_zones.tsv: one point per time zone

- 553 rows: id, ISO country, latitude, longitude (0.01 degree). It holds the 418 zone points of `zone.tab` plus a row for every tz link alias in `tzdata.zi`, each at its target's point, so every id Android can report resolves.
- Source: the tz database, release 2026f, files `zone.tab` and `tzdata.zi`, from the system copy under `/usr/share/zoneinfo`. Licence: public domain (the file headers say "This file is in the public domain"). fetched 2026-11-29, read again 2026-12-04 from the same release.
- `zone1970.tab` was not enough: 135 of 486 zone ids with a slash are missing from it, and 29 from `zone.tab` (legacy links such as Asia/Kashgar and America/Montreal). The aliases close that gap; `PlaceTest.everyZoneIdResolvesOrIsListedAsUnresolved` pins it and lists the ids that deliberately have no row (UTC, GMT and the fixed-offset Etc ids).

### places_cities.tsv: the picker list

- 7,342 rows: name, ISO country, latitude, longitude (0.01 degree), ASCII names, sorted.
- Source: Natural Earth, `ne_10m_populated_places_simple`, version 5.1.2, all populated places. The zip's sha256 begins 2963ee08. Licence: public domain, "for personal, educational, and commercial purposes" (the Natural Earth terms of use). fetched 2026-11-29 and fetched again 2026-12-04; the zip hash matched.
- Not used: any city list with an attribution or share-alike condition. A public-domain list needs no licences screen.

## Reference values for the tests (app/src/test/resources/astro_reference.tsv)

- 59 rows: 23 sunrise and sunset rows over 15 places (southern, polar and temperate), 18 moon rows (illuminated fraction and waxing flag, six waxing and twelve waning, over four places) and 16 phase rows (January to April 2026).
- Source: the JPL DE421 planetary ephemeris, read through Skyfield 1.55, an ephemeris independent of the Meeus and NOAA series the app implements. Licence: DE421 is a NASA JPL product in the public domain; Skyfield is MIT and is a development tool only, never part of the app. Every row names its source (JPL-DE421) and its fetch date (2026-12-04).
- Why not the USNO API: it reset the TLS connection from this machine on 2026-11-29, so DE421 is the reference. A USNO or NOAA value can replace a row if a fetch works from another network.
- `tools/gen_astro_reference.py` writes the table. The sunrise and sunset convention is the -0.8333 degree horizon.

## Algorithms (no data files)

- Sun: NOAA solar position equations (Global Monitoring Laboratory), which are Meeus, Astronomical Algorithms, chapters 7 and 25.
- Moon: Meeus chapters 47 and 48, principal periodic terms (table 47.A and 47.B); phase times by solving the elongation.
- Both are implemented in `Astro.kt` from the published formulas; no code was copied. The judge in `tools/sky_truth_check.py` uses a third implementation (the low-precision almanac series with sidereal time).
