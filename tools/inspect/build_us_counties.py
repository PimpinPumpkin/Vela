"""County outlines of the United States for the food inspection sources (UsCounties.kt): FIPS code, then each ring as thousandths of a degree.

Input: the Census Bureau's 1:20,000,000 cartographic boundary counties as GeoJSON (public domain), for instance
https://raw.githubusercontent.com/plotly/datasets/master/geojson-counties-fips.json
Usage: python build_us_counties.py counties.json ../../core/src/main/resources/app/vela/core/inspect/us_counties.tsv.gz
"""
import gzip, json, sys


def simplify(p, tol):
    if len(p) < 5:
        return p
    keep = {0, len(p) - 1, len(p) // 2}
    stack = [(0, len(p) // 2), (len(p) // 2, len(p) - 1)]
    while stack:
        a, b = stack.pop()
        (x1, y1), (x2, y2) = p[a], p[b]
        best, at = 0.0, -1
        for i in range(a + 1, b):
            x, y = p[i]
            dx, dy = x2 - x1, y2 - y1
            n = dx * dx + dy * dy
            t = max(0.0, min(1.0, ((x - x1) * dx + (y - y1) * dy) / n)) if n else 0.0
            d = ((x - x1 - t * dx) ** 2 + (y - y1 - t * dy) ** 2) ** 0.5
            if d > best:
                best, at = d, i
        if best > tol:
            keep.add(at)
            stack += [(a, at), (at, b)]
    return [p[i] for i in sorted(keep)]


def main(src, out):
    rows = []
    for f in json.load(open(src, encoding='latin1'))['features']:
        g = f['geometry']
        polys = g['coordinates'] if g['type'] == 'MultiPolygon' else [g['coordinates']]
        rings = []
        ys, xs = [], []
        for poly in polys:
            r = simplify([(q[0], q[1]) for q in poly[0]], 0.003)
            if len(r) < 4:
                continue
            lat = lng = 0
            text = []
            for x, y in r:
                a, o = round(y * 1000), round(x * 1000)
                text.append('%d,%d' % (a - lat, o - lng))
                lat, lng = a, o
                ys.append(a)
                xs.append(o)
            rings.append(' '.join(text))
        # the box stands apart, so that the app reads the outlines of the few counties around a place only
        if rings:
            rows.append('%s\t%d %d %d %d\t%s' % (f['id'], min(ys), min(xs), max(ys), max(xs), '|'.join(rings)))
    rows.sort()
    with open(out, 'wb') as raw:
        with gzip.GzipFile(fileobj=raw, mode='wb', compresslevel=9, mtime=0) as z:
            z.write(('\n'.join(rows) + '\n').encode())
    print(len(rows), 'counties', sum(r.count(',') for r in rows), 'points')


main(sys.argv[1], sys.argv[2])
