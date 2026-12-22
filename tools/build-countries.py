#!/usr/bin/env python3
"""Builds core/src/main/resources/app/vela/core/data/countries.tsv, the facts a country's page shows (SPEC 5.13).

    python3 tools/build-countries.py

Source: Wikidata, which is in the public domain (CC0). One row for each ISO 3166 code: code, English name, capital, its latitude
and longitude, currencies, languages, calling code, area in km2, population. A value Wikidata does not have stays empty.
"""
import collections, json, pathlib, sys, urllib.parse, urllib.request

OUT = pathlib.Path(__file__).resolve().parent.parent / "core/src/main/resources/app/vela/core/data/countries.tsv"
# Only the best ranked statements that still hold and are about the whole country: not a former currency, not a regional language.
def said(prop, value):
    return ("?c p:%s ?s. ?s a wikibase:BestRank. FILTER NOT EXISTS { ?s pq:P582 [] } FILTER NOT EXISTS { ?s pq:P518 [] } "
            "FILTER NOT EXISTS { ?s pq:P3005 [] } FILTER NOT EXISTS { ?s pq:P1001 [] } ?s %s" % (prop, value))


NAMED = "?x. ?x rdfs:label ?v. FILTER(LANG(?v)='en')"
PARTS = {
    "name": "?c rdfs:label ?v. FILTER(LANG(?v)='en')",
    "capital": said("P36", "ps:P36 ?x. ?x rdfs:label ?a. FILTER(LANG(?a)='en') ?x wdt:P625 ?b. BIND(CONCAT(STR(?a),'|',STR(?b)) AS ?v)"),
    "currency": said("P38", "ps:P38 " + NAMED),
    "language": said("P37", "ps:P37 " + NAMED),
    "calling": said("P474", "ps:P474 ?v"),
    "area": said("P2046", "psn:P2046/wikibase:quantityAmount ?v"),
    "population": said("P1082", "ps:P1082 ?v"),
}
# Where nothing is left of that, the statements Wikidata itself puts first (Germany's capital has a qualifier).
LOOSE = {
    "capital": "?c wdt:P36 ?x. ?x rdfs:label ?a. FILTER(LANG(?a)='en') ?x wdt:P625 ?b. BIND(CONCAT(STR(?a),'|',STR(?b)) AS ?v)",
    "currency": "?c wdt:P38 " + NAMED,
    "language": "?c wdt:P37 " + NAMED,
    "calling": "?c wdt:P474 ?v",
    "area": "?c p:P2046/psn:P2046/wikibase:quantityAmount ?v",
    "population": "?c wdt:P1082 ?v",
}
# A country with more than one capital, or a disputed one: the seat of its government.
SEAT = {"BO": "La Paz", "SZ": "Mbabane", "LK": "Colombo", "YE": "Sana", "ZA": "Pretoria", "BJ": "Porto-Novo"}
# Where Wikidata lists many regional languages instead, or none.
LANGUAGE = {"US": "English", "TW": "Mandarin Chinese", "UY": "Spanish", "GP": "French", "MQ": "French"}
# The code belongs to the whole kingdom there, with the islands' currencies.
CURRENCY = {"NL": "euro"}
NAME = {"NL": "Netherlands", "CN": "China", "IE": "Ireland"}
# Codes of countries that are gone, and of islands that belong to another code.
SKIP = {"AC", "AN", "CP", "CQ", "DD", "PC", "SU", "TA", "YU"}


def ask(what):
    q = "SELECT ?iso ?v WHERE { ?c wdt:P297 ?iso. %s }" % what
    req = urllib.request.Request("https://query.wikidata.org/sparql?format=json&query=" + urllib.parse.quote(q),
                                 headers={"User-Agent": "Vela-tools (build-countries.py)"})
    rows = collections.defaultdict(list)
    for b in json.load(urllib.request.urlopen(req, timeout=90))["results"]["bindings"]:
        if b["v"]["value"] not in rows[b["iso"]["value"]]:
            rows[b["iso"]["value"]].append(b["v"]["value"])
    return rows


def main():
    d = {p: ask(q) for p, q in PARTS.items()}
    more = {p: ask(q) for p, q in LOOSE.items()}
    lines = []
    for iso in sorted(set(d["name"]) - SKIP):
        def of(part):
            return d[part].get(iso) or more[part].get(iso) or []
        caps = sorted(set(d["capital"].get(iso, []) + more["capital"].get(iso, [])))
        cap = [c for c in caps if c.startswith(SEAT[iso])] if iso in SEAT else caps
        name, point = cap[0].split("|") if cap else ("", "")
        lng, lat = point[6:-1].split() if point else ("", "")
        # Square meters. Several figures are normal (with and without water or islands): the smallest that is no part of the country.
        sizes = [float(x) for x in of("area")]
        area = min((x for x in sizes + [float(x) for x in more["area"].get(iso, [])] if x >= 0.625 * max(sizes)), default=0) / 1e6
        people = max((float(x) for x in of("population")), default=0)
        lines.append("\t".join([
            iso, NAME.get(iso) or min(d["name"][iso], key=len), name, lat and "%.2f" % float(lat), lng and "%.2f" % float(lng),
            CURRENCY.get(iso) or ", ".join(sorted(x for x in of("currency") if x.isascii())[:3]), LANGUAGE.get(iso) or ", ".join(sorted(of("language"))[:4]),
            (of("calling") or [""])[0], str(round(area)), str(round(people)) if people else "",
        ]))
    if len(lines) < 240:
        sys.exit("only %d countries came back, the table is left as it was" % len(lines))
    OUT.write_text("\n".join(lines) + "\n", encoding="utf-8", newline="\n")
    print(len(lines), "countries")


if __name__ == "__main__":
    main()
