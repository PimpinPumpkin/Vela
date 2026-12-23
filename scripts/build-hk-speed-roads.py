#!/usr/bin/env python3
"""Bakes the shapes of the road pieces in Hong Kong's speed feed (HongKongSpeeds.kt, SPEC 6.3).

  build-hk-speed-roads.py <road network .kmz> <irnAvgSpeed-all.xml> <hk_speed_roads.txt>

Both files are the Transport Department's, from data.gov.hk: the road network's centerlines (KMZ, about
124 MB) and one reply of the speed feed, whose segment numbers are the network's ROUTE_ID. A line of the
output is "number M|U encoded-polyline", M for a numbered route; shapes are simplified to 3 m.
"""
import math
import re
import sys
import zipfile


def simplify(p, tol):
    if len(p) < 3:
        return p
    (x0, y0), (x1, y1) = p[0], p[-1]
    k = math.cos(math.radians(22.35))
    dx, dy = (x1 - x0) * k, y1 - y0
    n = dx * dx + dy * dy
    best = at = 0
    for i in range(1, len(p) - 1):
        ax, ay = (p[i][0] - x0) * k, p[i][1] - y0
        u = 0 if n == 0 else max(0, min(1, (ax * dx + ay * dy) / n))
        d = math.hypot(ax - u * dx, ay - u * dy) * 111320
        if d > best:
            best, at = d, i
    return [p[0], p[-1]] if best <= tol else simplify(p[: at + 1], tol)[:-1] + simplify(p[at:], tol)


def encode(v):
    v = ~(v << 1) if v < 0 else v << 1
    out = ""
    while v >= 32:
        out += chr((32 | (v & 31)) + 63)
        v >>= 5
    return out + chr(v + 63)


def placemarks(kmz):
    buf = ""
    with zipfile.ZipFile(kmz) as z, z.open("doc.kml") as f:
        while chunk := f.read(1 << 22):
            buf += chunk.decode("utf8", "replace")
            while (i := buf.find("<Placemark")) >= 0 and (j := buf.find("</Placemark>", i)) >= 0:
                yield buf[i:j]
                buf = buf[j + 12:]


def main(kmz, feed, out):
    sys.setrecursionlimit(9999)
    ids = set(re.findall(r"<segment_id>(\d+)<", open(feed, encoding="utf8").read()))
    roads = {}
    for p in placemarks(kmz):
        d = dict(re.findall(r"<td>([A-Z_a-z0-9 ]+)</td>\s*<td>([^<]*)</td>", p)) or dict(re.findall(r'<SimpleData name="([^"]+)">([^<]*)<', p))
        number = d.get("ROUTE_ID")
        if number in ids:
            lines = [[tuple(float(v) for v in q.split(",")[:2]) for q in m.split()] for m in re.findall(r"<coordinates>([^<]*)<", p)]
            roads[number] = ("M" if re.match(r"\d", d.get("ROUTE_NUM", "")) else "U", lines)
    rows = []
    for number, (kind, lines) in sorted(roads.items(), key=lambda r: int(r[0])):
        for line in lines:
            a = b = 0
            text = ""
            for x, y in simplify(line, 3):
                lat, lng = round(y * 1e5), round(x * 1e5)
                text += encode(lat - a) + encode(lng - b)
                a, b = lat, lng
            rows.append(f"{number} {kind} {text}")
    with open(out, "w", encoding="ascii", newline="\n") as f:
        f.write("\n".join(rows) + "\n")
    print(f"{len(roads)} of {len(ids)} pieces, {len(rows)} lines")


if __name__ == "__main__":
    main(*sys.argv[1:4])
