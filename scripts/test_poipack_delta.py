#!/usr/bin/env python3
"""Tests for poipack_delta.py: a delta applied the way the phone applies it gives the new pack.

    python3 -m unittest discover -s scripts -p 'test_*.py'

Fixture: two tiny packs with made-up rows, repeated rows and NULLs included.
"""
import os
import sqlite3
import subprocess
import sys
import tempfile
import unittest

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import poipack_delta as pd  # noqa: E402

SCRIPT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "poipack_delta.py")

SCHEMA = """
CREATE TABLE poi (id TEXT, name TEXT, lat REAL, lng REAL, category TEXT, address TEXT, phone TEXT, website TEXT, hours TEXT);
CREATE TABLE streetname (sid INTEGER, street TEXT, street_norm TEXT);
CREATE TABLE addr (hn TEXT, sid INTEGER, city TEXT, lat REAL, lng REAL);
CREATE TABLE streetpt (sid INTEGER, lat REAL, lng REAL);
CREATE INDEX streetpt_sid ON streetpt (sid);
"""


def pack(path, poi, streetname, addr, streetpt):
    db = sqlite3.connect(path)
    db.executescript(SCHEMA)
    db.executemany("INSERT INTO poi VALUES (?,?,?,?,?,?,?,?,?)", poi)
    db.executemany("INSERT INTO streetname VALUES (?,?,?)", streetname)
    db.executemany("INSERT INTO addr VALUES (?,?,?,?,?)", addr)
    db.executemany("INSERT INTO streetpt VALUES (?,?,?)", streetpt)
    db.commit()
    db.close()


def rows(path, table):
    db = sqlite3.connect(path)
    out = sorted(db.execute(f"SELECT {pd.TABLES[table]} FROM {table}").fetchall(), key=repr)
    db.close()
    return out


class PoipackDeltaTest(unittest.TestCase):
    def setUp(self):
        self.dir = tempfile.TemporaryDirectory()
        d = self.dir.name
        self.old, self.new, self.out = (os.path.join(d, n) for n in ("old.db", "new.db", "delta.db"))
        poi = [("a", "Cafe", 1.0, 2.0, "cafe", None, None, None, None), ("b", "Shop", 1.1, 2.1, "shop", "1 Main", None, None, None)]
        pack(self.old,
             poi,
             [(1, "Main St", "main st"), (2, "Oak Ave", "oak ave")],
             [("1", 1, "Town", 1.0, 2.0), ("1", 1, "Town", 1.0, 2.0), ("2", 2, None, 1.2, 2.2)],
             # A point two ways share is stored twice; one is dropped next bake, another appears twice.
             [(1, 1.0, 2.0), (1, 1.0, 2.0), (2, 1.5, 2.5), (3, 1.7, 2.7)])
        pack(self.new,
             poi[:1] + [("c", "Bakery", 1.3, 2.3, "bakery", None, "555", None, "Mo-Fr")],
             [(1, "Main St", "main st"), (3, "Elm Rd", "elm rd")],
             [("1", 1, "Town", 1.0, 2.0), ("2", 2, None, 1.2, 2.2), ("3", 3, None, 1.3, 2.3)],
             [(1, 1.0, 2.0), (2, 1.5, 2.5), (4, 1.9, 2.9), (4, 1.9, 2.9), (3, 1.7, 2.7)])

    def tearDown(self):
        self.dir.cleanup()

    def test_phone_apply_reproduces_new_pack(self):
        r = subprocess.run([sys.executable, SCRIPT, self.old, self.new, self.out], capture_output=True, text=True)
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        pd.apply_like_phone(self.old, self.out)
        for table in pd.TABLES:
            self.assertEqual(rows(self.old, table), rows(self.new, table), table)

    def test_repeated_rows_carry_their_count(self):
        pd.build(self.old, self.new, self.out)
        db = sqlite3.connect(self.out)
        # The repeated new point goes in twice; the point that lost a copy is deleted and put back once.
        self.assertEqual(db.execute("SELECT COUNT(*) FROM ins_streetpt WHERE sid = 4").fetchone()[0], 2)
        self.assertEqual(db.execute("SELECT COUNT(*) FROM del_streetpt WHERE sid = 1").fetchone()[0], 1)
        self.assertEqual(db.execute("SELECT COUNT(*) FROM ins_streetpt WHERE sid = 1").fetchone()[0], 1)
        # Unchanged rows stay out of the delta.
        self.assertEqual(db.execute("SELECT COUNT(*) FROM del_streetpt WHERE sid IN (2, 3)").fetchone()[0], 0)
        db.close()

    def test_plain_except_delta_misses_repeated_rows(self):
        # A plain EXCEPT delta, the old producer's output, loses the second copy of sid 4.
        db = sqlite3.connect(self.out)
        db.execute("ATTACH ? AS old", (self.old,))
        db.execute("ATTACH ? AS new", (self.new,))
        for table, cols in pd.TABLES.items():
            db.execute(f"CREATE TABLE del_{table} AS SELECT {cols} FROM old.{table} EXCEPT SELECT {cols} FROM new.{table}")
            db.execute(f"CREATE TABLE ins_{table} AS SELECT {cols} FROM new.{table} EXCEPT SELECT {cols} FROM old.{table}")
        db.commit()
        db.close()
        trial = os.path.join(self.dir.name, "trial.db")
        with open(self.old, "rb") as s, open(trial, "wb") as t:
            t.write(s.read())
        pd.apply_like_phone(trial, self.out)
        self.assertEqual(pd.mismatches(trial, self.new), ["addr", "streetpt"])


if __name__ == "__main__":
    unittest.main()
