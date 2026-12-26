"""Tests for scripts/app-release.sh against a stand-in for gh: python3 scripts/test_app_release.py

The stand-in keeps the repositories' releases in a JSON file, answers the calls the script makes
the way gh does (HTTP 404 and 409 on stderr, "release not found"), and logs every call.
"""
import json
import os
import shutil
import subprocess
import tempfile
import textwrap
import unittest
from pathlib import Path

HERE = Path(__file__).resolve().parent
SCRIPT = HERE / "app-release.sh"
MAIN = "Owner/Vela"
NIGHTLY = "Owner/vela-nightly"
CANARY = "Owner/vela-canary"

FAKE_GH = textwrap.dedent(r'''
    #!/usr/bin/env python3
    import base64, json, os, sys
    state_path, log_path = os.environ["FAKE_GH_STATE"], os.environ["FAKE_GH_LOG"]
    state = json.load(open(state_path))
    args = sys.argv[1:]
    with open(log_path, "a") as f:
        f.write(json.dumps({"args": args, "token": os.environ.get("GH_TOKEN", "")}) + "\n")

    def save():
        json.dump(state, open(state_path, "w"))

    def opt(name, default=None):
        return args[args.index(name) + 1] if name in args else default

    def fields():
        out = {}
        for i, a in enumerate(args):
            if a in ("-f", "-F"):
                k, v = args[i + 1].split("=", 1)
                out[k] = v
        return out

    def repo(name):
        return state["repos"].setdefault(name, {"head": None, "releases": {}, "latest": None})

    def fail(msg):
        sys.stderr.write(msg + "\n")
        sys.exit(1)

    if args[0] == "api":
        rest_args, path = args[1:], None
        while rest_args:
            a = rest_args.pop(0)
            if a in ("-X", "-f", "-F", "--jq", "-H"):
                rest_args.pop(0)
            elif not a.startswith("-") and path is None:
                path = a
        if path == "graphql":
            f = fields()
            for line in state["apps"].get(f["owner"] + "/" + f["name"], []):
                print("\t".join(line))
            sys.exit(0)
        parts = path.split("?")[0].split("/")
        r = repo(parts[1] + "/" + parts[2])
        rest = "/".join(parts[3:])
        if rest == "commits":
            if r["head"] is None:
                fail("gh: Git Repository is empty. (HTTP 409)")
            print(r["head"])
        elif rest == "contents/README.md" and opt("-X") == "PUT":
            r["readme"] = base64.b64decode(fields()["content"]).decode()
            r["head"] = "a" * 40
            save()
            print(r["head"])
        elif rest == "releases/latest":
            rel = r["releases"].get(r["latest"] or "")
            if rel is None:
                fail("gh: Not Found (HTTP 404)")
            print(r["latest"])
            print(rel["notes"])
        else:
            fail("fake gh: unknown api path " + path)
        sys.exit(0)

    assert args[0] == "release", args
    verb, tag = args[1], args[2]
    r = repo(opt("--repo"))
    rel = r["releases"].get(tag)
    files = [a for a in args[3:] if a.endswith(".apk") and not a.startswith("-")]
    if verb == "view":
        if rel is None:
            fail("release not found")
        print("true" if rel.get("draft") else "false")
        if "assets" in opt("--json", ""):
            for name in rel["assets"]:
                print(name)
    elif verb == "create":
        if rel is not None:
            fail("a release with this tag already exists")
        r["releases"][tag] = {"title": opt("--title"), "notes": opt("--notes"), "target": opt("--target"),
                              "prerelease": "--prerelease" in args,
                              "assets": sorted(os.path.basename(f) for f in files)}
        if "--latest" in args:
            r["latest"] = tag
    elif verb == "delete":
        if rel is None:
            fail("release not found")
        del r["releases"][tag]
    elif verb == "upload":
        rel["assets"] = sorted(set(rel["assets"]) | {os.path.basename(f) for f in files})
    elif verb == "delete-asset":
        rel["assets"].remove(args[3])
    elif verb == "edit":
        for k in ("--title", "--notes"):
            if k in args:
                rel[k[2:]] = opt(k)
        if "--prerelease=false" in args:
            rel["prerelease"] = False
        if "--latest" in args:
            r["latest"] = tag
    elif verb == "download":
        if rel is None:
            fail("release not found")
        for name in rel["assets"]:
            open(os.path.join(opt("-D"), name), "w").write("apk " + tag)
    else:
        fail("fake gh: unknown release verb " + verb)
    save()
''').lstrip()


def release(notes, assets=("vela-maps-all.apk", "vela-maps-arm64.apk"), prerelease=False, target=None):
    return {"title": "t", "notes": notes, "target": target, "prerelease": prerelease, "assets": list(assets)}


class AppRelease(unittest.TestCase):
    def setUp(self):
        self.dir = Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, self.dir)
        bin_dir = self.dir / "bin"
        bin_dir.mkdir()
        (bin_dir / "gh").write_text(FAKE_GH)
        (bin_dir / "gh").chmod(0o755)
        self.state_path = self.dir / "state.json"
        self.log_path = self.dir / "log.jsonl"
        self.log_path.write_text("")
        self.env = dict(os.environ, PATH=f"{bin_dir}:{os.environ['PATH']}", MAIN_REPO=MAIN,
                        FAKE_GH_STATE=str(self.state_path), FAKE_GH_LOG=str(self.log_path),
                        GH_TOKEN="workflow-token", RELEASE_REPOS_TOKEN="repos-token", GH_RETRY_TRIES="1")
        for k in ("WANT_TAG", "WHATS_NEW", "APP_RELEASE_DRY_RUN", "NIGHTLY_REPO", "CANARY_REPO", "GITHUB_REPOSITORY"):
            self.env.pop(k, None)
        self.state = {"repos": {}, "apps": {}}
        self.work = self.dir / "work"
        self.work.mkdir()

    def save(self):
        self.state_path.write_text(json.dumps(self.state))

    def load(self):
        return json.loads(self.state_path.read_text())

    def calls(self):
        return [json.loads(line) for line in self.log_path.read_text().splitlines()]

    def run_script(self, *args, ok=True, **env):
        self.save()
        p = subprocess.run(["bash", str(SCRIPT), *args], cwd=self.work, env=dict(self.env, **env),
                           capture_output=True, text=True)
        if ok:
            self.assertEqual(p.returncode, 0, p.stderr)
        return p

    def apks(self, *names):
        for n in names:
            (self.work / n).write_text("apk")
        return list(names)

    def notes(self, text):
        path = self.work / "notes.md"
        path.write_text(text)
        return str(path)


class TestNightly(AppRelease):
    sha = "3e4bef74266d60d336381fcb8626b417392baedb"

    def test_an_empty_repository_gets_the_readme_then_the_release(self):
        files = self.apks("vela-maps-all.apk", "vela-maps-arm64.apk")
        self.run_script("nightly", "0.5.3400", self.sha, self.notes("Nightly build.\n\n- A fix"), *files)
        repo = self.load()["repos"][NIGHTLY]
        self.assertIn("https://github.com/Owner/Vela", repo["readme"])
        rel = repo["releases"]["v0.5.3400"]
        self.assertEqual(rel["target"], "a" * 40, "tagged on the repository's own first commit")
        self.assertEqual(rel["title"], "Vela 0.5.3400 nightly")
        self.assertTrue(rel["notes"].startswith("Nightly build.\n\n- A fix"))
        self.assertTrue(rel["notes"].endswith("\n\ncommit: " + self.sha))
        self.assertFalse(rel["prerelease"])
        self.assertEqual(repo["latest"], "v0.5.3400")
        self.assertEqual(rel["assets"], files)
        self.assertEqual({c["token"] for c in self.calls()}, {"repos-token"},
                         "every call to the release repositories uses their own token")

    def test_a_repository_with_a_commit_is_not_written_to_first(self):
        self.state["repos"][NIGHTLY] = {"head": "b" * 40, "releases": {}, "latest": None}
        self.run_script("nightly", "0.5.3401", self.sha, self.notes("n"), *self.apks("vela-maps-v0.5.3401.apk"))
        self.assertFalse(any("contents/README.md" in " ".join(c["args"]) for c in self.calls()))
        self.assertEqual(self.load()["repos"][NIGHTLY]["releases"]["v0.5.3401"]["target"], "b" * 40)

    def test_no_release_named_v0_5_0_and_no_short_commit(self):
        f = self.apks("x.apk")
        self.assertNotEqual(self.run_script("nightly", "0.5.0", self.sha, self.notes("n"), *f, ok=False).returncode, 0)
        self.assertNotEqual(self.run_script("nightly", "0.5.3402", "3e4bef7", self.notes("n"), *f, ok=False).returncode, 0)
        self.assertEqual(self.calls(), [])

    def test_dry_run_reads_and_writes_nothing(self):
        p = self.run_script("--dry-run", "nightly", "0.5.3403", self.sha, self.notes("n"), *self.apks("x.apk"))
        self.assertIn("dry run:", p.stderr)
        self.assertIn("release create v0.5.3403", p.stderr)
        verbs = {c["args"][1] for c in self.calls() if c["args"][0] == "release"}
        self.assertEqual(verbs, set())
        self.assertEqual(self.load()["repos"].get(NIGHTLY, {}).get("releases", {}), {})
        self.assertIsNone(self.load()["repos"].get(NIGHTLY, {}).get("readme"))
        self.assertTrue(any("commits" in " ".join(c["args"]) for c in self.calls()), "the reads are made")


class TestLastNightly(AppRelease):
    def test_nothing_when_the_repository_has_no_release(self):
        self.assertEqual(self.run_script("last-nightly").stdout, "")

    def test_the_tag_and_the_commit_line(self):
        sha = "072f9b1870a274429af22fdec74dd67a5a7aadc5"
        self.state["repos"][NIGHTLY] = {"head": "a" * 40, "latest": "v0.5.3400",
                                        "releases": {"v0.5.3400": release(f"Nightly build.\r\n\r\n- x\r\n\r\ncommit: {sha}\r\n")}}
        self.assertEqual(self.run_script("last-nightly").stdout, f"v0.5.3400\t{sha}\n")


class TestCanary(AppRelease):
    sha = "072f9b1870a274429af22fdec74dd67a5a7aadc5"

    def test_updated_in_place_and_a_file_no_longer_made_removed(self):
        self.state["repos"][CANARY] = {"head": "c" * 40, "latest": "canary", "releases": {
            "canary": release("old", assets=["vela-maps-canary-all.apk", "vela-maps-canary-arm64.apk", "vela-maps-canary-mips.apk"])}}
        files = self.apks("vela-maps-canary-all.apk", "vela-maps-canary-arm64.apk")
        notes = "Canary branch.\n\nversionName: 0.5.3410-canary\nversionCode: 54100\n\nLatest change: x"
        self.run_script("canary", "0.5.3410-canary", self.sha, self.notes(notes), *files)
        verbs = [c["args"][1] for c in self.calls() if c["args"][0] == "release"]
        self.assertEqual(verbs, ["view", "upload", "delete-asset", "edit"], "files first, the notes last, nothing made again")
        rel = self.load()["repos"][CANARY]["releases"]["canary"]
        self.assertEqual(rel["assets"], files)
        self.assertEqual(rel["title"], "Vela 0.5.3410-canary")
        self.assertEqual(rel["notes"], notes + "\n\ncommit: " + self.sha)

    def test_made_when_there_is_none(self):
        self.run_script("canary", "0.5.3411-canary", self.sha, self.notes("Canary branch."), *self.apks("vela-maps-canary.apk"))
        repo = self.load()["repos"][CANARY]
        self.assertIn("canary", repo["readme"])
        self.assertEqual(repo["releases"]["canary"]["target"], "a" * 40)
        self.assertEqual(repo["latest"], "canary")


class TestPromote(AppRelease):
    def setUp(self):
        super().setUp()
        git = lambda *a: subprocess.run(["git", *a], cwd=self.work, check=True, capture_output=True, text=True).stdout.strip()
        git("init", "-q")
        git("config", "user.email", "t@example.org")
        git("config", "user.name", "t")
        (self.work / "a.kt").write_text("1")
        git("add", "a.kt")
        git("commit", "-qm", "First")
        git("tag", "v0.5.3300")
        (self.work / "a.kt").write_text("2")
        git("commit", "-qam", "Turns read the street name")
        self.head = git("rev-parse", "HEAD")
        self.state["apps"][MAIN] = [["v0.5.3301", "true", "2026-12-14T10:30:00Z"],
                                    ["v0.5.3300", "false", "2026-12-07T10:30:00Z"]]

    def nightly_repo(self, notes):
        self.state["repos"][NIGHTLY] = {"head": "a" * 40, "latest": "v0.5.3400",
                                        "releases": {"v0.5.3400": release(notes)}}

    def test_a_nightly_from_the_nightly_repository_is_published_here(self):
        self.nightly_repo(f"Nightly build.\n\ncommit: {self.head}")
        self.run_script("promote", WHATS_NEW="- Street names on turns")
        rel = self.load()["repos"][MAIN]["releases"]["v0.5.3400"]
        self.assertEqual(rel["target"], self.head, "tagged here on the commit it was built from")
        self.assertEqual(rel["title"], "Vela 0.5.3400")
        self.assertFalse(rel["prerelease"])
        self.assertEqual(self.load()["repos"][MAIN]["latest"], "v0.5.3400")
        self.assertEqual(rel["assets"], ["vela-maps-all.apk", "vela-maps-arm64.apk"])
        self.assertTrue(rel["notes"].startswith("What's new in 0.5.3400\n\n- Street names on turns\n\nEverything since 0.5.3300"))
        self.assertIn("- Turns read the street name", rel["notes"])
        self.assertIn("https://github.com/Owner/Vela/compare/v0.5.3300...v0.5.3400", rel["notes"])
        self.assertNotIn("commit:", rel["notes"], "older builds would show that line in their notes")
        tokens = {(c["args"][0], c["args"][1], c["token"]) for c in self.calls()}
        self.assertIn(("release", "download", "repos-token"), tokens)
        self.assertIn(("release", "create", "workflow-token"), tokens)

    def test_a_nightly_cut_here_before_the_move_is_flipped_in_place(self):
        self.state["repos"][MAIN] = {"head": self.head, "latest": "v0.5.3300", "releases": {
            "v0.5.3301": release("Nightly build.", prerelease=True, target=self.head),
            "v0.5.3300": release("old stable", target=self.head)}}
        self.run_script("promote")
        verbs = [c["args"][1] for c in self.calls() if c["args"][0] == "release"]
        self.assertEqual(verbs, ["edit"])
        rel = self.load()["repos"][MAIN]["releases"]["v0.5.3301"]
        self.assertFalse(rel["prerelease"])
        self.assertEqual(rel["title"], "Vela 0.5.3301")

    def test_the_tag_asked_for_must_be_the_newest_nightly(self):
        self.nightly_repo(f"commit: {self.head}")
        p = self.run_script("promote", ok=False, WANT_TAG="v0.5.3301")
        self.assertNotEqual(p.returncode, 0)
        self.assertIn("not the v0.5.3301", p.stderr)
        self.assertIn("already the stable", self.run_script("promote", WANT_TAG="v0.5.3300").stdout)
        self.assertFalse(any(c["args"][:2] in (["release", "create"], ["release", "edit"]) for c in self.calls()))

    def test_a_nightly_that_names_no_commit_is_not_promoted(self):
        self.nightly_repo("Nightly build.")
        p = self.run_script("promote", ok=False)
        self.assertNotEqual(p.returncode, 0)
        self.assertIn("names no commit", p.stderr)

    def test_nothing_newer_than_the_stable_does_nothing(self):
        self.state["apps"][MAIN] = [["v0.5.3400", "false", "2026-12-21T16:00:00Z"]]
        self.nightly_repo(f"commit: {self.head}")
        self.assertIn("Nothing to do", self.run_script("promote").stdout)

    def test_dry_run_publishes_nothing(self):
        self.nightly_repo(f"commit: {self.head}")
        p = self.run_script("--dry-run", "promote")
        self.assertIn("dry run:", p.stderr)
        self.assertNotIn("v0.5.3400", self.load()["repos"].get(MAIN, {}).get("releases", {}))


if __name__ == "__main__":
    unittest.main()
