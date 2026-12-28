"""Shared adapter helpers: polite HTTP (net.py), ArcGIS FeatureServer paging, GeoJSON points, row writer."""
import json, os, sys, urllib.parse
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from net import get, getjson

def clean(s): return " ".join(str(s or "").replace("\t", " ").replace("\n", " ").split())[:80]

def row(lat, lng, kind, refresh, source, cc, name, url):
    return "\t".join([f"{float(lat):.5f}", f"{float(lng):.5f}", kind, str(max(5, int(refresh))), source[:20], cc[:2], clean(name), url])

def write_rows(outdir, source, rows):
    os.makedirs(outdir, exist_ok=True)
    with open(os.path.join(outdir, source + ".tsv"), "w", encoding="utf-8", newline="\n") as f:
        f.write("\n".join(rows) + ("\n" if rows else ""))
    return len(rows)

def arcgis_features(layer_url, where="1=1", fields="*", page=1000, geometry=True, cache=None):
    """Yield (attributes, geometry) for every feature of an ArcGIS FeatureServer/MapServer layer, output in WGS84."""
    off = 0; out = []
    while True:
        q = {"where": where, "outFields": fields, "f": "json", "outSR": "4326", "resultOffset": off, "resultRecordCount": page,
             "returnGeometry": "true" if geometry else "false"}
        j = getjson(layer_url.rstrip("/") + "/query?" + urllib.parse.urlencode(q), cache=(cache + f".{off}") if cache else None)
        fs = j.get("features", [])
        out += [(f.get("attributes", {}), f.get("geometry") or {}) for f in fs]
        if not j.get("exceededTransferLimit") or not fs: break
        off += len(fs)
    return out

def geojson_points(j):
    for f in j.get("features", []):
        g = f.get("geometry") or {}
        if g.get("type") == "Point": yield f.get("properties") or {}, g["coordinates"][1], g["coordinates"][0]
