"""Tests for the Cronet pin bump in cronet-bump.py: python3 scripts/test_cronet_bump.py"""
import contextlib
import hashlib
import importlib.util
import io
import json
import os
import shutil
import tempfile
import unittest
import zipfile
from pathlib import Path

HERE = Path(__file__).resolve().parent
spec = importlib.util.spec_from_file_location("cronet_bump", HERE / "cronet-bump.py")
cb = importlib.util.module_from_spec(spec)
spec.loader.exec_module(cb)

UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/{}.0.0.0 Safari/537.36"


def elf(cls, machine, size):
    # e_ident (16 bytes: magic, class, little-endian, version, padding), e_type 3 (shared object), e_machine.
    head = b"\x7fELF" + bytes([cls, 1, 1]) + bytes(9) + (3).to_bytes(2, "little") + machine.to_bytes(2, "little")
    return head + bytes(size - len(head))


class Scratch(unittest.TestCase):
    def setUp(self):
        self.dir = Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, self.dir)


class TestBump(Scratch):
    def checkout(self, pin, claim):
        # A copy of the repository's own gradle.properties with the pin set, and a calibration.json.
        text = (HERE.parent / "gradle.properties").read_text()
        text = cb.PIN.sub(f"vela.cronetVersion={pin}", text)
        (self.dir / "gradle.properties").write_text(text)
        (self.dir / "calibration.json").write_text(json.dumps({"userAgent": UA.format(claim)}))
        return text

    def pin(self):
        return cb.PIN.findall((self.dir / "gradle.properties").read_text())

    def test_new_major_the_claim_names(self):
        before = self.checkout("155.0.8059.16", 159)
        s = cb.bump("159.0.8154.58", self.dir)
        self.assertEqual(s, "Google requests now run on the Cronet from Chrome 159, the same Chrome Vela "
                            "presents itself as, instead of 155")
        self.assertEqual(self.pin(), ["159.0.8154.58"])
        after = (self.dir / "gradle.properties").read_text()
        self.assertEqual(after, before.replace("vela.cronetVersion=155.0.8059.16", "vela.cronetVersion=159.0.8154.58"))

    def test_a_major_ahead_of_the_claim_still_moves(self):
        self.checkout("159.0.8154.58", 159)
        s = cb.bump("160.0.8200.10", self.dir)
        self.assertEqual(s, "Google requests now run on the Cronet from Chrome 160 instead of 159")
        self.assertEqual(self.pin(), ["160.0.8200.10"])

    def test_a_newer_build_of_the_same_major(self):
        self.checkout("159.0.8154.58", 159)
        s = cb.bump("159.0.8154.89", self.dir)
        self.assertEqual(s, "Google requests now run on Chrome 159's newest Cronet build, 159.0.8154.89, "
                            "instead of 159.0.8154.58")

    def test_numbers_compare_as_numbers(self):
        self.checkout("159.0.8154.9", 159)
        self.assertIsNotNone(cb.bump("159.0.8154.10", self.dir))

    def test_same_or_older_changes_nothing(self):
        before = self.checkout("159.0.8154.58", 159)
        for v in ("159.0.8154.58", "159.0.8154.33", "158.0.8127.36"):
            self.assertIsNone(cb.bump(v, self.dir), v)
        self.assertEqual((self.dir / "gradle.properties").read_text(), before)

    def test_no_claim_words_it_plainly(self):
        self.checkout("158.0.8127.36", 159)
        (self.dir / "calibration.json").unlink()
        self.assertEqual(cb.bump("159.0.8154.58", self.dir),
                         "Google requests now run on the Cronet from Chrome 159 instead of 158")

    def test_refuses_a_bad_version_or_pin(self):
        self.checkout("159.0.8154.58", 159)
        for v in ("160", "160.0.1", "160.0.1.2-beta", ""):
            with self.assertRaises(ValueError):
                cb.bump(v, self.dir)
        (self.dir / "gradle.properties").write_text("org.gradle.parallel=true\n")
        with self.assertRaises(ValueError):
            cb.bump("160.0.8200.10", self.dir)

    def test_command_prints_only_a_subject(self):
        self.checkout("159.0.8154.58", 159)
        for v, want in (("159.0.8154.58", ""), ("160.0.8200.10", "Google requests now run on the Cronet "
                                                                  "from Chrome 160 instead of 159\n")):
            out = io.StringIO()
            with contextlib.redirect_stdout(out):
                self.assertEqual(cb.main(["bump", v, "--root", str(self.dir)]), 0)
            self.assertEqual(out.getvalue(), want)


def utc(y, mo, d, h=0, mi=0):
    import calendar
    return calendar.timegm((y, mo, d, h, mi, 0))


# chromiumdash fetch_releases?channel=Stable&platform=Android, as it stood on 2026-12-10.
STABLE = [{"version": v, "milestone": int(v.split(".")[0]), "time": utc(*t) * 1000} for v, t in [
    ("160.0.8195.35", (2026, 12, 9, 19, 2)), ("159.0.8154.80", (2026, 12, 9, 19, 2)),
    ("158.0.8127.125", (2026, 12, 8, 21, 27)), ("159.0.8154.58", (2026, 12, 2, 19, 16)),
    ("158.0.8127.108", (2026, 12, 2, 19, 16)), ("159.0.8154.33", (2026, 11, 24, 17, 34)),
    ("159.0.8154.18", (2026, 11, 18, 18, 58)),
]]


def assets(*versions):
    return {"assets": [{"name": f"cronet-{v}.aar", "digest": "sha256:00"} for v in versions]
            + [{"name": "notes.txt"}]}


class TestPick(unittest.TestCase):
    RELEASE = assets("159.0.8154.18", "159.0.8154.33", "159.0.8154.58", "158.0.8127.125", "160.0.8195.35")

    def test_the_newest_build_out_seven_days(self):
        got, soaking = cb.pick(self.RELEASE, STABLE, 7, utc(2026, 12, 10, 12))
        self.assertEqual(got[0], "159.0.8154.58")
        self.assertEqual(got[1], utc(2026, 12, 2, 19, 16))
        self.assertEqual([v for v, _ in soaking], ["160.0.8195.35"])

    def test_a_new_major_waits_its_week(self):
        for day, want in ((15, "159.0.8154.58"), (16, "159.0.8154.58"), (17, "160.0.8195.35")):
            self.assertEqual(cb.pick(self.RELEASE, STABLE, 7, utc(2026, 12, day, 12))[0][0], want, day)

    def test_a_day_short_is_not_soaked(self):
        got, _ = cb.pick(self.RELEASE, STABLE, 7, utc(2026, 12, 9, 19, 15))
        self.assertEqual(got[0], "159.0.8154.33")

    def test_newest_by_number_not_by_date(self):
        # 158.0.8127.125 went stable after 159.0.8154.58; both soaked, 159 is newer.
        self.assertEqual(cb.pick(self.RELEASE, STABLE, 7, utc(2026, 12, 16, 0))[0][0], "159.0.8154.58")

    def test_never_a_version_that_was_not_android_stable(self):
        release = assets("159.0.8154.58", "161.0.8250.3")  # 161 typed into a dispatch
        got, soaking = cb.pick(release, STABLE, 7, utc(2027, 3, 1))
        self.assertEqual(got[0], "159.0.8154.58")
        self.assertEqual(soaking, [])

    def test_only_what_is_on_the_release(self):
        # 159.0.8154.80 is stable but was never published.
        got, _ = cb.pick(assets("159.0.8154.58"), STABLE, 7, utc(2027, 1, 1))
        self.assertEqual(got[0], "159.0.8154.58")
        self.assertEqual(cb.pick(assets(), STABLE, 7, utc(2027, 1, 1)), (None, []))
        self.assertEqual(cb.pick([], [], 7, utc(2027, 1, 1)), (None, []))

    def test_command_prints_version_and_day(self):
        with tempfile.TemporaryDirectory() as d:
            a, s = Path(d) / "a.json", Path(d) / "s.json"
            a.write_text(json.dumps(self.RELEASE))
            s.write_text(json.dumps(STABLE))
            out, err = io.StringIO(), io.StringIO()
            with contextlib.redirect_stdout(out), contextlib.redirect_stderr(err):
                rc = cb.main(["pick", "--assets", str(a), "--stable", str(s), "--soak-days", "7",
                              "--now", str(utc(2026, 12, 10, 12))])
            self.assertEqual((rc, out.getvalue()), (0, "159.0.8154.58 2026-12-02\n"))
            self.assertIn("160.0.8195.35 has been Android stable 0.7 days", err.getvalue())
            out = io.StringIO()
            with contextlib.redirect_stdout(out), contextlib.redirect_stderr(io.StringIO()):
                rc = cb.main(["pick", "--assets", str(a), "--stable", str(s), "--soak-days", "7",
                              "--now", str(utc(2026, 11, 20))])
            self.assertEqual((rc, out.getvalue()), (0, ""))
            s.write_text("[]")
            with contextlib.redirect_stderr(io.StringIO()):
                self.assertEqual(cb.main(["pick", "--assets", str(a), "--stable", str(s), "--soak-days", "7"]), 1)


class TestCheckAar(Scratch):
    V = "160.0.8200.10"

    def setUp(self):
        super().setUp()
        self.addCleanup(setattr, cb, "MIN_AAR", cb.MIN_AAR)
        self.addCleanup(setattr, cb, "MIN_LIB", cb.MIN_LIB)
        cb.MIN_AAR, cb.MIN_LIB = 1000, 1000

    def aar(self, libs=None, drop=()):
        libs = libs if libs is not None else {a: elf(c, m, 4000) for a, (c, m) in cb.ABIS.items()}
        f = self.dir / f"cronet-{self.V}.aar"
        with zipfile.ZipFile(f, "w") as z:
            for n in cb.NEEDED:
                if n not in drop:
                    z.writestr(n, "x" * 2000)
            for abi, blob in libs.items():
                z.writestr(f"jni/{abi}/libcronet.{self.V}.so", blob)
        return f, hashlib.sha256(f.read_bytes()).hexdigest()

    def check(self, f, *refs, version=None):
        with contextlib.redirect_stdout(io.StringIO()):
            return cb.check_aar(f, version or self.V, list(refs))

    def test_a_whole_aar_passes(self):
        f, sha = self.aar()
        self.assertEqual(self.check(f, "sha256:" + sha, sha.upper(), ""), [])

    def test_a_digest_that_differs_fails(self):
        f, sha = self.aar()
        errs = self.check(f, sha, "0" * 64)
        self.assertEqual(len(errs), 1)
        self.assertIn("SHA-256", errs[0])

    def test_no_digest_fails(self):
        f, _ = self.aar()
        self.assertTrue(self.check(f, "", " "))

    def test_a_missing_abi_fails(self):
        libs = {a: elf(c, m, 4000) for a, (c, m) in cb.ABIS.items() if a != "x86"}
        f, sha = self.aar(libs)
        self.assertEqual(self.check(f, sha), [f"no jni/x86/libcronet.{self.V}.so"])

    def test_a_library_for_the_wrong_chip_fails(self):
        libs = {a: elf(c, m, 4000) for a, (c, m) in cb.ABIS.items()}
        libs["arm64-v8a"] = elf(2, 62, 4000)  # an x86_64 library in the arm64 folder
        libs["armeabi-v7a"] = b"not an elf" + bytes(4000)
        f, sha = self.aar(libs)
        errs = self.check(f, sha)
        self.assertEqual(len(errs), 2)
        self.assertTrue(any("arm64-v8a" in e and "machine 62" in e for e in errs))
        self.assertTrue(any("armeabi-v7a" in e and "not ELF" in e for e in errs))

    def test_another_version_inside_fails(self):
        f, sha = self.aar()
        self.assertEqual(len(self.check(f, sha, version="160.0.8200.11")), 4)

    def test_missing_rules_or_a_small_file_fail(self):
        f, sha = self.aar(drop=("proguard.txt",))
        self.assertEqual(self.check(f, sha), ["no proguard.txt"])
        cb.MIN_AAR = 10 ** 9
        self.assertTrue(any("bytes, under" in e for e in self.check(f, sha)))

    def test_not_a_zip_fails(self):
        f = self.dir / "x.aar"
        f.write_bytes(b"<html>rate limited</html>" * 100)
        errs = self.check(f, hashlib.sha256(f.read_bytes()).hexdigest())
        self.assertTrue(errs[-1].startswith("not a zip"))


if __name__ == "__main__":
    unittest.main()
