#!/usr/bin/env python3
"""Builds core/src/main/resources/app/vela/core/incident/autobahn_cells.tsv: for each German motorway, the 0.1 degree cells it
passes. The motorway company's service answers one motorway at a time, so Vela needs to know which ones a map view meets.

  python tools/incident/build_autobahn.py

The cells come from the service's own points along each motorway (roadworks, closures, warnings, truck parking and charging
stations), each cell widened by one. About 500 requests; rerun it when a motorway opens.
"""
import json
import math
import time
import urllib.parse
import urllib.request
from pathlib import Path

UA = "Vela-data-build/1.0 (https://github.com/PimpinPumpkin/Vela)"
BASE = "https://verkehr.autobahn.de/o/autobahn"
OUT = Path(__file__).resolve().parents[2] / "core/src/main/resources/app/vela/core/incident/autobahn_cells.tsv"
SERVICES = ["roadworks", "warning", "closure", "parking_lorry", "electric_charging_station"]
CELL = 0.1


def get(path):
    req = urllib.request.Request(BASE + path, headers={"User-Agent": UA})
    for attempt in range(3):
        try:
            with urllib.request.urlopen(req, timeout=60) as r:
                return json.loads(r.read())
        except urllib.error.HTTPError as e:
            if e.code in (404, 204):
                return {}
            raise
        except (OSError, ValueError):
            if attempt == 2:
                raise
            time.sleep(5)


def points(item):
    c = item.get("coordinate") or {}
    if "lat" in c:
        yield float(c["lat"]), float(c["long"])
    for lng, lat in (item.get("geometry") or {}).get("coordinates", []):
        yield float(lat), float(lng)


def main():
    lines = ["# German motorways and the %s degree cells (latitude index, longitude index) each passes, widened by one." % CELL,
             "# From https://verkehr.autobahn.de (Die Autobahn GmbH des Bundes). Built by tools/incident/build_autobahn.py."]
    roads = [r.strip() for r in get("/")["roads"] if r.strip() and "/" not in r]
    total = 0
    for road in roads:
        cells = set()
        for service in SERVICES:
            doc = get("/%s/services/%s" % (urllib.parse.quote(road), service))
            for item in doc.get(service, []):
                for lat, lng in points(item):
                    a, b = math.floor(lat / CELL), math.floor(lng / CELL)
                    cells.update((a + i, b + j) for i in (-1, 0, 1) for j in (-1, 0, 1))
            time.sleep(0.2)
        if cells:
            total += len(cells)
            lines.append(road + "\t" + " ".join("%d,%d" % c for c in sorted(cells)))
        print(road, len(cells), flush=True)
    if len(lines) < 60:
        raise SystemExit("too few motorways: the table is left as it was")
    OUT.parent.mkdir(parents=True, exist_ok=True)
    OUT.write_text("\n".join(lines) + "\n", encoding="utf-8", newline="\n")
    print("motorways %d, cells %d, %d bytes" % (len(lines) - 2, total, OUT.stat().st_size))


if __name__ == "__main__":
    main()
