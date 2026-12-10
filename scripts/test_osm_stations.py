#!/usr/bin/env python3
"""Tests for osm_stations.py: which OSM objects become station rows, and what each row holds.

    python3 -m unittest discover -s scripts -p 'test_*.py'

Fixture: made-up stations in central London, in osmium's OPL text.
"""
import gzip
import os
import subprocess
import sys
import tempfile
import unittest

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import osm_stations as st  # noqa: E402

OPL = """\
n1 v1 Tname=London%20%Example,railway=station,public_transport=station,train=yes,uic_ref=7012345,naptan:AtcoCode=9100EXMPL,railway:ref=EXM,name:fr=Londres%20%Example,alt_name=Example x-0.1000 y51.5000
n2 v1 Tname=Example,railway=station,station=subway,public_transport=station,naptan:AtcoCode=940GZZLUEXM,ref:IFOPT=gb:12345:678:1 x-0.1010 y51.5005
n3 v1 Trailway=platform,public_transport=platform,train=yes x-0.1005 y51.4995
n4 v1 Trailway=tram_stop,public_transport=stop_position,tram=yes x-0.1100 y51.5100
n5 v1 Trailway=tram_stop,public_transport=stop_position,tram=yes x-0.1102 y51.5101
n6 v1 Tname=Example%20%Coach%20%Station,amenity=bus_station,public_transport=station,bus=yes x-0.1200 y51.5200
n7 v1 Tname=Other%20%Halt,railway=halt x-0.1300 y51.5300
n8 v1 Trailway=subway_entrance x-0.0900 y51.4900
r10 v1 Tpublic_transport=stop_area,name=Example Mn1@,n2@,n3@platform,n8@entrance
r11 v1 Tpublic_transport=stop_area,name=Example%20%Tram Mn4@stop,n5@stop
r12 v1 Tpublic_transport=stop_area,name=Other Mn7@
r13 v1 Tpublic_transport=stop_area_group,name=Interchange Mr10@,r12@
"""


def bake(overrides=None):
    with tempfile.TemporaryDirectory() as d:
        out = os.path.join(d, "t.bin")
        args = [sys.executable, os.path.join(os.path.dirname(os.path.abspath(__file__)), "osm_stations.py"), out]
        if overrides is not None:
            path = os.path.join(d, "o.tsv")
            with open(path, "w") as f:
                f.write(overrides)
            args += ["--overrides", path]
        count = subprocess.run(args, input=OPL, capture_output=True, text=True, check=True).stdout.strip()
        with gzip.open(out, "rt") as f:
            lines = f.read().splitlines()
    pins = [line.split("\t") for line in lines if line.startswith("pin\t")]
    rows = {r[0]: r for r in (line.split("\t") for line in lines if not line.startswith("pin\t"))}
    return int(count), rows, pins


class OsmStationsTest(unittest.TestCase):
    def test_rows(self):
        count, rows, _ = bake()
        # Two station objects, the tram stop area with no station in it, the halt. Not the coach station.
        self.assertEqual(count, 4)
        self.assertEqual(set(rows), {"n1", "n2", "n7", "r11"})
        main = rows["n1"]
        self.assertEqual(main[2], "R")
        self.assertEqual(main[5], "London Example")
        self.assertEqual(main[6].split("|"), ["Example", "Londres Example"])
        self.assertEqual(main[7].split("|"), ["uic:7012345", "naptan:910GEXMPL", "id:EXM"])
        self.assertEqual(rows["n2"][2], "S")
        self.assertEqual(rows["n2"][7].split("|"), ["dhid:gb:12345:678", "naptan:940GZZLUEXM"])
        self.assertEqual(rows["r11"][2], "T")
        self.assertEqual(rows["r11"][5], "Example Tram")

    def test_a_shared_stop_area_is_one_complex_and_a_stop_area_group_is_not(self):
        _, rows, _ = bake()
        self.assertEqual(rows["n1"][1], "n1")
        self.assertEqual(rows["n2"][1], "n1")
        self.assertEqual(rows["n7"][1], "")

    def test_the_outline_holds_the_platforms_and_leaves_out_entrances(self):
        _, rows, _ = bake()
        # The station's node and its platform; the entrance is left out.
        self.assertEqual(sorted(decode(rows["n1"][8])), [(51.4995, -0.1005), (51.5, -0.1)])
        self.assertEqual(sorted(decode(rows["r11"][8])), [(51.51, -0.11), (51.5101, -0.1102)])
        self.assertEqual(rows["n7"][8], "")

    def test_overrides(self):
        _, rows, pins = bake("drop\tn7\nname\tn1\tLondon Example Central\nsplit\tn2\npin\tgb-x_STOP1\tn1\n")
        self.assertNotIn("n7", rows)
        self.assertEqual(rows["n1"][5], "London Example Central")
        self.assertEqual(rows["n2"][1], "-")
        self.assertEqual(rows["n1"][1], "")
        self.assertEqual(pins, [["pin", "gb-x_STOP1", "n1"]])

    def test_naptan_codes_read_the_fourth_character_as_g(self):
        self.assertEqual(st.naptan("9100LIVST"), "910GLIVST")
        self.assertEqual(st.naptan("940GZZLULVT"), "940GZZLULVT")


def decode(s):
    """Google's polyline at 5 decimals -> [(lat, lon)]."""
    out, i, lat, lon = [], 0, 0, 0
    while i < len(s):
        vals = []
        for _ in range(2):
            shift = result = 0
            while True:
                b = ord(s[i]) - 63
                i += 1
                result |= (b & 0x1f) << shift
                shift += 5
                if b < 0x20:
                    break
            vals.append(~(result >> 1) if result & 1 else result >> 1)
        lat += vals[0]
        lon += vals[1]
        out.append((round(lat / 1e5, 5), round(lon / 1e5, 5)))
    return out


if __name__ == "__main__":
    unittest.main()
