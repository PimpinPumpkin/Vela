#!/usr/bin/env python3
"""osmium OPL on stdin -> the gzipped station table OsmStations reads (SPEC 8, Stations from OSM).

    osmium tags-filter region.osm.pbf nwr/public_transport=station nwr/railway=station,halt \\
        nwr/station=subway,light_rail,monorail,funicular r/public_transport=stop_area \\
        -o stations.osm.pbf
    osmium add-locations-to-ways stations.osm.pbf -f opl -o - \\
        | python3 scripts/osm_stations.py out.bin [--overrides tools/osm-stations-overrides.tsv]

The filter keeps each station object, and each stop area relation with its members and their
nodes. Stop area groups are not read: they join the separately named stations of an interchange
(Bank and Monument; King's Cross, St Pancras and the Underground's King's Cross St Pancras).

One row per station object that rail, metro, light rail, monorail, a funicular or a tram calls at
(a bus or ferry station is left out):

    id  complex  kinds  lat  lon  name  names  refs  hull

- id: the OSM object, n123, w45 or r6.
- complex: the id of the first station of a stop area it shares with other stations, empty when
  it shares none, or "-" for a station the override file splits off (the app then joins it to no
  other station by name either). Stations of one complex are one map icon.
- kinds: letters for what calls there: R train, S subway, L light rail, M monorail, F funicular,
  T tram.
- lat, lon: the node, or the middle of the area, at 5 decimals.
- name: `name`.
- names: the other names, `|` between them: alt_name, official_name, short_name, loc_name,
  int_name, uic_name and every name:<language>, each once, none equal to `name`.
- refs: the codes a transit feed's stop ids can carry, `|` between them: uic:<7 digits> from
  uic_ref and ref:ibnr, dhid:<country>:<district>:<place> from ref:IFOPT, naptan:<code> from
  naptan:AtcoCode (the fourth character read as G, so a NaPTAN stop area code and its access
  points compare), and id:<value> from railway:ref, ref:crs and every gtfs key.
- hull: the convex hull of the station's own geometry and its stop areas' platforms and stop
  positions (entrances left out), as an encoded polyline at 5 decimals. Empty for a lone node.

A stop area with no station object in it, but with a rail, metro or tram platform or stop and a
name, is written as a station of its own (id r<relation>): a tram or light rail stop that OSM
maps without a station object.

The rows follow `pin` lines from the override file: `pin<TAB><feed stop id><TAB><osm id>` puts
one Transitous stop in one station whatever the rules say. Override actions (one per line, tab
separated, # starts a comment):

    drop  <osm id>                    not a station
    name  <osm id>  <name>            the name to show
    join  <osm id>  <osm id>          one complex
    split <osm id>                    a complex of its own, joined to no other station
    pin   <feed stop id>  <osm id>    this stop (or every stop under this parent) is this station's

Prints the station count.
"""
import argparse
import gzip
import re
import sys

ESC = re.compile(r"%([0-9a-fA-F]+)%")
NODE_LOC = re.compile(r"n(-?\d+)x([-\d.]+)y([-\d.]+)")

OTHER_NAME_KEYS = ("alt_name", "official_name", "short_name", "loc_name", "int_name", "uic_name")
RAIL_KINDS = ("train", "subway", "light_rail", "monorail", "funicular", "tram")
KIND_LETTER = {"train": "R", "subway": "S", "light_rail": "L", "monorail": "M", "funicular": "F", "tram": "T"}
ENTRANCE_ROLES = {"entrance", "exit", "entrance_exit", "subway_entrance"}


def unesc(s):
    return ESC.sub(lambda m: chr(int(m.group(1), 16)), s)


def parse(line):
    """One OPL line: (kind letter, id, tags, point or None, way coordinates, members)."""
    fields = line.rstrip("\n").split(" ")
    oid = fields[0]
    tags, x, y, coords, members = {}, None, None, [], []
    for tok in fields[1:]:
        if not tok:
            continue
        c, rest = tok[0], tok[1:]
        if c == "T" and rest:
            for kv in rest.split(","):
                if "=" in kv:
                    k, v = kv.split("=", 1)
                    tags[unesc(k)] = unesc(v)
        elif c == "x" and rest:
            x = float(rest)
        elif c == "y" and rest:
            y = float(rest)
        elif c == "N" and rest:
            for nd in rest.split(","):
                m = NODE_LOC.match(nd)
                if m:
                    coords.append((float(m.group(2)), float(m.group(3))))
        elif c == "M" and rest:
            for mb in rest.split(","):
                ref, _, role = mb.partition("@")
                members.append((ref, unesc(role)))
    point = (x, y) if x is not None and y is not None else None
    return oid[0], oid, tags, point, coords, members


def kinds_of(t):
    """The letters of what calls at a station, from its tags; empty for a bus or ferry station."""
    out = set()
    st, rw = t.get("station"), t.get("railway")
    for k in RAIL_KINDS:
        if t.get(k) == "yes" or st == k:
            out.add(KIND_LETTER[k])
    if not out and rw in ("station", "halt", "stop", "tram_stop", "platform"):
        out.add("T" if rw == "tram_stop" or st == "tram" else "R")
    return out


def stop_kinds(t):
    """What calls at a platform or stop position, from its own tags only: a tram stop, or a
    `<mode>=yes`. A bare railway=platform says nothing."""
    out = {KIND_LETTER[k] for k in RAIL_KINDS if t.get(k) == "yes"}
    if t.get("railway") == "tram_stop":
        out.add("T")
    elif not out and t.get("railway") in ("stop", "halt"):
        out.add("R")
    return out


def is_station(t):
    if t.get("amenity") in ("bus_station", "ferry_terminal") and t.get("railway") is None:
        return False
    if t.get("railway") in ("station", "halt"):
        return True
    if t.get("station") in ("subway", "light_rail", "monorail", "funicular", "train"):
        return True
    return t.get("public_transport") == "station" and bool(kinds_of(t) - {"R"} or t.get("train") == "yes")


def is_rail_stop(t):
    """A platform or stop position of a rail, metro or tram line (not a bus)."""
    if t.get("railway") in ("platform", "stop", "tram_stop", "halt"):
        return True
    if t.get("public_transport") in ("platform", "stop_position"):
        return any(t.get(k) == "yes" for k in RAIL_KINDS)
    return False


def naptan(code):
    code = code.strip().upper()
    if len(code) > 4 and code[:3].isdigit() and code[3] in "0G":
        code = code[:3] + "G" + code[4:]
    return code


def refs_of(t):
    out = []
    for key in ("uic_ref", "ref:ibnr", "ref:uic"):
        for v in t.get(key, "").split(";"):
            d = v.strip().lstrip("0")
            if d.isdigit() and len(d) == 7:
                out.append("uic:" + d)
    for v in t.get("ref:IFOPT", "").split(";"):
        parts = v.strip().lower().split(":")
        if len(parts) >= 3 and len(parts[0]) == 2 and parts[1].isdigit() and parts[2].isdigit():
            out.append("dhid:" + ":".join(parts[:3]))
    for v in t.get("naptan:AtcoCode", "").split(";"):
        if len(v.strip()) >= 6:
            out.append("naptan:" + naptan(v))
    for key, val in t.items():
        if key in ("railway:ref", "ref:crs") or key.startswith("gtfs") or key.startswith("ref:gtfs"):
            for v in val.split(";"):
                v = v.strip()
                if len(v) >= 3 and "|" not in v and "\t" not in v:
                    out.append("id:" + v)
    seen, uniq = set(), []
    for r in out:
        if r not in seen:
            seen.add(r)
            uniq.append(r)
    return uniq


def other_names(t, name):
    out, seen = [], {name}
    keys = list(OTHER_NAME_KEYS) + sorted(k for k in t if k.startswith("name:"))
    for k in keys:
        for v in t.get(k, "").split(";"):
            v = clean(v)
            if v and v not in seen:
                seen.add(v)
                out.append(v)
    return out


def clean(s):
    return " ".join(s.replace("|", " ").replace("\t", " ").split())


def hull(points):
    """Andrew's monotone chain; points are (lon, lat)."""
    pts = sorted(set((round(x, 5), round(y, 5)) for x, y in points))
    if len(pts) <= 2:
        return pts

    def cross(o, a, b):
        return (a[0] - o[0]) * (b[1] - o[1]) - (a[1] - o[1]) * (b[0] - o[0])

    lower, upper = [], []
    for p in pts:
        while len(lower) >= 2 and cross(lower[-2], lower[-1], p) <= 0:
            lower.pop()
        lower.append(p)
    for p in reversed(pts):
        while len(upper) >= 2 and cross(upper[-2], upper[-1], p) <= 0:
            upper.pop()
        upper.append(p)
    return lower[:-1] + upper[:-1]


def encode(points):
    """Google's polyline encoding of (lon, lat) points, lat first, at 5 decimals."""
    out, plat, plon = [], 0, 0
    for lon, lat in points:
        ilat, ilon = int(round(lat * 1e5)), int(round(lon * 1e5))
        for v in (ilat - plat, ilon - plon):
            v = ~(v << 1) if v < 0 else v << 1
            while v >= 0x20:
                out.append(chr((0x20 | (v & 0x1f)) + 63))
                v >>= 5
            out.append(chr(v + 63))
        plat, plon = ilat, ilon
    return "".join(out)


def centroid(coords):
    """The middle of a ring or a line: the mean of its distinct points."""
    pts = list(dict.fromkeys(coords))
    return (sum(p[0] for p in pts) / len(pts), sum(p[1] for p in pts) / len(pts))


def read_overrides(path):
    acts = []
    if not path:
        return acts
    for raw in open(path, encoding="utf-8"):
        line = raw.split("#", 1)[0].rstrip("\n")
        if not line.strip():
            continue
        parts = [p.strip() for p in line.split("\t") if p.strip()]
        if parts:
            acts.append(parts)
    return acts


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("out")
    ap.add_argument("--overrides")
    args = ap.parse_args()

    nodes, ways, rels = {}, {}, {}
    for line in sys.stdin:
        if not line.strip():
            continue
        kind, oid, tags, point, coords, members = parse(line)
        if kind == "n" and point:
            nodes[oid] = (tags, point)
        elif kind == "w":
            ways[oid] = (tags, coords)
        elif kind == "r":
            rels[oid] = (tags, members)

    def geom(oid):
        """The points of an object: a node's point, a way's nodes, a relation's member ways."""
        if oid in nodes:
            return [nodes[oid][1]]
        if oid in ways:
            return ways[oid][1]
        if oid in rels:
            pts = []
            for ref, _ in rels[oid][1]:
                if ref in ways:
                    pts += ways[ref][1]
            return pts
        return []

    def tags_of(oid):
        for table in (nodes, ways, rels):
            if oid in table:
                return table[oid][0]
        return {}

    stations = {}
    for table in (nodes, ways, rels):
        for oid, (tags, _) in table.items():
            name = clean(tags.get("name", ""))
            if not name or not is_station(tags) or tags.get("public_transport") in ("stop_area", "stop_area_group"):
                continue
            pts = geom(oid)
            if not pts:
                continue
            stations[oid] = {"tags": tags, "name": name, "kinds": kinds_of(tags) or {"R"},
                             "at": pts[0] if len(pts) == 1 else centroid(pts), "pts": list(pts)}

    # Pairs of stations that are one complex, joined once the overrides are read.
    pairs = []
    for rid, (tags, members) in rels.items():
        if tags.get("public_transport") != "stop_area":
            continue
        inside = [ref for ref, _ in members if ref in stations]
        stops = [ref for ref, role in members
                 if ref not in stations and role not in ENTRANCE_ROLES and is_rail_stop(tags_of(ref))]
        if not inside:
            name = clean(tags.get("name", ""))
            if not name or not stops:
                continue
            kinds = set()
            for ref in stops:
                kinds |= stop_kinds(tags_of(ref))
            pts = [p for ref in stops for p in geom(ref)]
            if not pts or not kinds:
                continue
            stations[rid] = {"tags": dict(tags), "name": name, "kinds": kinds,
                             "at": centroid(pts), "pts": pts}
            inside = [rid]
        for ref in stops:
            pts = geom(ref)
            for s in inside:
                stations[s]["pts"] += pts
        pairs += [(inside[0], s) for s in inside[1:]]

    pins, split = [], set()
    for act in read_overrides(args.overrides):
        verb = act[0]
        if verb == "drop" and len(act) >= 2:
            stations.pop(act[1], None)
        elif verb == "name" and len(act) >= 3 and act[1] in stations:
            stations[act[1]]["name"] = clean(act[2])
        elif verb == "join" and len(act) >= 3:
            pairs.append((act[1], act[2]))
        elif verb == "split" and len(act) >= 2:
            split.add(act[1])
        elif verb == "pin" and len(act) >= 3:
            pins.append((act[1], act[2]))

    up = {}

    def order(oid):
        return ("nwr".index(oid[0]), int(oid[1:]))

    def find(a):
        up.setdefault(a, a)
        while up[a] != a:
            up[a] = up[up[a]]
            a = up[a]
        return a

    for a, b in pairs:
        if a in split or b in split or a not in stations or b not in stations:
            continue
        ra, rb = find(a), find(b)
        if ra != rb:
            up[max(ra, rb, key=order)] = min(ra, rb, key=order)

    members_of = {}
    for s in stations:
        members_of.setdefault(find(s), []).append(s)

    rows = []
    for oid in sorted(stations, key=order):
        st = stations[oid]
        tags = st["tags"]
        root = find(oid)
        complex_id = "-" if oid in split else root if len(members_of.get(root, [])) > 1 else ""
        lon, lat = st["at"]
        ring = hull(st["pts"]) if len(st["pts"]) > 1 else []
        rows.append("\t".join([
            oid, complex_id, "".join(sorted(st["kinds"])), "%.5f" % lat, "%.5f" % lon, st["name"],
            "|".join(other_names(tags, st["name"])), "|".join(refs_of(tags)), encode(ring) if len(ring) > 1 else "",
        ]))
    with gzip.open(args.out, "wt", encoding="utf-8", compresslevel=9) as f:
        for stop_id, oid in pins:
            f.write("pin\t%s\t%s\n" % (stop_id, oid))
        for r in rows:
            f.write(r + "\n")
    print(len(rows))


if __name__ == "__main__":
    main()
