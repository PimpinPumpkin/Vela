#!/usr/bin/env python3
"""Builds core/src/main/resources/app/vela/core/guide/michelin.tsv: restaurants with a MICHELIN distinction as Wikidata (CC0) and
OpenStreetMap (ODbL, (c) OpenStreetMap contributors) record it. The guide's own site is not asked.

  python tools/guide/build_michelin.py [--from-dir DIR]     (--from-dir reads wikidata.json and overpass.json saved earlier)

One request to the Wikidata query service and one to Overpass. A Wikidata statement with an end date is over and is left out, as is
an item with a dissolution or closure date. A restaurant both sources list is one row: OpenStreetMap's distinction wins where they
differ, Wikidata's start year stays where they agree.
"""
import argparse
import datetime
import json
import math
import re
import sys
import unicodedata
import urllib.parse
import urllib.request
from pathlib import Path

UA = "Vela-data-build/1.0 (https://github.com/PimpinPumpkin/Vela)"
OUT = Path(__file__).resolve().parents[2] / "core/src/main/resources/app/vela/core/guide/michelin.tsv"
STAR, BIB = "Q20824563", "Q104135230"
LANGS = ["en", "mul", "fr", "de", "it", "es", "nl", "da", "sv", "pt", "ja", "zh", "ko", "th"]
SPARQL = """SELECT ?x ?s ?award ?coord ?rank ?count ?start ?point ?end (GROUP_CONCAT(DISTINCT ?l; separator="|") AS ?names) WHERE {
  VALUES ?award { wd:%s wd:%s }
  ?x p:P166 ?s . ?s ps:P166 ?award ; wikibase:rank ?rank .
  ?x wdt:P625 ?coord .
  FILTER NOT EXISTS { ?x wdt:P576 ?gone } FILTER NOT EXISTS { ?x wdt:P3999 ?closed }
  OPTIONAL { ?s pq:P1114 ?count } OPTIONAL { ?s pq:P580 ?start } OPTIONAL { ?s pq:P585 ?point } OPTIONAL { ?s pq:P582 ?end }
  OPTIONAL { ?x rdfs:label ?l . FILTER(LANG(?l) IN (%s)) }
} GROUP BY ?x ?s ?award ?coord ?rank ?count ?start ?point ?end""" % (STAR, BIB, ",".join('"%s"' % l for l in LANGS))
OVERPASS = '[out:json][timeout:180];nwr["award:michelin"];out center;'
NAME_TAGS = ["name", "name:en", "name:ja", "name:zh", "name:ko", "name:th", "int_name", "official_name", "alt_name"]


def post(url, fields):
    req = urllib.request.Request(url, data=urllib.parse.urlencode(fields).encode(),
                                 headers={"User-Agent": UA, "Accept": "application/sparql-results+json, application/json"})
    with urllib.request.urlopen(req, timeout=240) as r:
        return json.loads(r.read())


def year(value):
    y = int(value[:4]) if value and value[:4].isdigit() else 0
    return y if 1926 <= y <= datetime.date.today().year + 1 else 0


def tokens(name):
    plain = "".join(c for c in unicodedata.normalize("NFD", name) if not unicodedata.combining(c))
    return "".join(re.findall(r"\w+", plain.lower()))


def meters(a, b):
    dy = (a["lat"] - b["lat"]) * 111_320
    dx = (a["lng"] - b["lng"]) * 111_320 * math.cos(math.radians(a["lat"]))
    return math.hypot(dx, dy)


def clean_names(names):
    out = []
    for n in names:
        n = " ".join(n.replace("|", " ").split())
        if n and n not in out:
            out.append(n)
    return out


def from_wikidata(doc):
    best = {}
    for b in doc["results"]["bindings"]:
        g = lambda k: b.get(k, {}).get("value", "")
        if g("end") or g("rank").endswith("DeprecatedRank"):
            continue
        m = re.match(r"Point\((\S+) (\S+)\)", g("coord"))
        names = clean_names(g("names").split("|"))
        if not m or not names:
            continue
        qid = g("x").rsplit("/", 1)[-1]
        bib = g("award").endswith(BIB)
        count = int(float(g("count"))) if g("count") else 0
        since = year(g("start")) or year(g("point"))
        row = {"ref": qid, "lat": float(m.group(2)), "lng": float(m.group(1)), "names": names,
               "kind": "bib" if bib else (str(count) if 1 <= count <= 3 else "star"), "year": since, "since": bool(year(g("start")))}
        # a preferred statement first, then the latest start, then a star over a Bib Gourmand
        key = (g("rank").endswith("PreferredRank"), since, not bib, count)
        if qid not in best or key > best[qid][0]:
            best[qid] = (key, row)
    return [r for _, r in best.values()]


def osm_distinction(value):
    """(kind, year) for one `award:michelin` value, or None for a value that names no distinction."""
    v = value.strip().lower()
    head, _, years = v.partition(":")
    y = max((year(s) for s in re.split(r"[,;]", years)), default=0)
    if head in ("1", "2", "3"):
        return head, y
    if head in ("bib", "bib_gourmand", "bib gourmand"):
        return "bib", y
    if head in ("selected", "michelin plate", "the_plate_michelin", "plate"):
        return "selected", y
    return None


def from_osm(doc):
    rows = []
    for e in doc["elements"]:
        t = e.get("tags", {})
        d = osm_distinction(t.get("award:michelin", ""))
        at = e.get("center") or e
        names = clean_names([p for k in NAME_TAGS for p in t.get(k, "").split(";")])
        if not d or not names or "lat" not in at:
            continue
        y = d[1] or year(t.get("award:michelin:year", ""))
        rows.append({"ref": "%s/%s" % (e["type"], e["id"]), "lat": at["lat"], "lng": at["lon"], "names": names,
                     "kind": d[0], "year": y, "since": False})
    return rows


def merge(wd, osm):
    out = list(wd)
    for o in osm:
        keys = {tokens(n) for n in o["names"]} - {""}
        twin = next((w for w in out if meters(w, o) <= 200 and keys & {tokens(n) for n in w["names"]}), None)
        if twin is None:
            out.append(o)
            continue
        twin["names"] = clean_names(twin["names"] + o["names"])
        if twin["kind"] == o["kind"] or (twin["kind"] == "star" and o["kind"] in "123"):
            twin["kind"] = o["kind"]
        else:
            twin.update(ref=o["ref"], kind=o["kind"], year=o["year"], since=False)
    return out


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--from-dir", type=Path)
    a = ap.parse_args()
    if a.from_dir:
        wd = json.loads((a.from_dir / "wikidata.json").read_text(encoding="utf-8"))
        osm = json.loads((a.from_dir / "overpass.json").read_text(encoding="utf-8"))
    else:
        wd = post("https://query.wikidata.org/sparql", {"query": SPARQL, "format": "json"})
        osm = post("https://overpass-api.de/api/interpreter", {"data": OVERPASS})
    wd_rows, osm_rows = from_wikidata(wd), from_osm(osm)
    if len(wd_rows) < 500 or len(osm_rows) < 150:
        sys.exit("too few rows (Wikidata %d, OpenStreetMap %d): the table is left as it was" % (len(wd_rows), len(osm_rows)))
    rows = merge(wd_rows, osm_rows)
    rows.sort(key=lambda r: (round(r["lat"], 5), round(r["lng"], 5), r["ref"]))
    lines = ["# Restaurants with a MICHELIN distinction. Wikidata (CC0) and (c) OpenStreetMap contributors (ODbL).",
             "# Built by tools/guide/build_michelin.py. lat, lng, kind (1, 2, 3, star, bib, selected), year, since (1: held since that year), source entry, names",
             "asof\t" + datetime.date.today().strftime("%Y-%m")]
    for r in rows:
        lines.append("\t".join(["%.5f" % r["lat"], "%.5f" % r["lng"], r["kind"], str(r["year"] or ""), "1" if r["since"] else "",
                                r["ref"], "|".join(r["names"])]))
    OUT.parent.mkdir(parents=True, exist_ok=True)
    OUT.write_text("\n".join(lines) + "\n", encoding="utf-8", newline="\n")
    kinds = {}
    for r in rows:
        kinds[r["kind"]] = kinds.get(r["kind"], 0) + 1
    print("Wikidata %d, OpenStreetMap %d, rows %d, %d bytes, %s" % (len(wd_rows), len(osm_rows), len(rows), OUT.stat().st_size, kinds))


if __name__ == "__main__":
    main()
