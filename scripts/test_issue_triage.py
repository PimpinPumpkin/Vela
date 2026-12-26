"""Tests for the issue bot in issue-triage.py: python3 scripts/test_issue_triage.py"""
import contextlib
import importlib.util
import io
import json
import os
import sys
import tempfile
import unittest
from datetime import datetime, timedelta, timezone
from pathlib import Path
from unittest import mock

HERE = Path(__file__).resolve().parent
spec = importlib.util.spec_from_file_location("issue_triage", HERE / "issue-triage.py")
it = importlib.util.module_from_spec(spec)
spec.loader.exec_module(it)

NOW = datetime(2026, 12, 11, 12, 0, tzinfo=timezone.utc)


def stamp(days_ago):
    return (NOW - timedelta(days=days_ago)).strftime("%Y-%m-%dT%H:%M:%SZ")


def body(version):
    return f"### Vela version\n\n{version}\n\n### What happened\n\nThe map is blank.\n"


def issue(number=1, version="0.5.3229", labels=("bug",), login="someone", assoc="NONE",
          created=1, state="open", **extra):
    return dict(number=number, title="Map is blank", body=body(version), state=state,
                labels=[{"name": n} for n in labels], created_at=stamp(created),
                user={"login": login, "type": "User"}, author_association=assoc, **extra)


def labeled(days_ago, by=it.BOT):
    return {"event": "labeled", "label": {"name": "incomplete"}, "actor": {"login": by},
            "created_at": stamp(days_ago)}


def commented(days_ago, by, text="ok"):
    return {"event": "commented", "actor": {"login": by}, "body": text,
            "created_at": stamp(days_ago)}


def closed(days_ago, by=it.BOT):
    return {"event": "closed", "actor": {"login": by}, "created_at": stamp(days_ago)}


class FakeApi:
    """Answers the bot's GitHub calls from canned replies and records every call."""

    def __init__(self, stable=("v0.5.3229", 10), issues=(), timelines=None):
        self.stable = {"tag_name": stable[0], "published_at": stamp(stable[1])}
        self.issues = list(issues)
        self.timelines = timelines or {}
        self.calls = []

    def __call__(self, path, method="GET", body=None):
        self.calls.append((method, path, body))
        if path.endswith("/releases/latest"):
            return self.stable
        if "/timeline" in path:
            return self.timelines[int(path.split("/issues/")[1].split("/")[0])]
        if method == "GET" and "/issues?" in path:
            return self.issues
        return {}

    def writes(self):
        return [(m, p.split("/issues/")[-1], b) for m, p, b in self.calls if m != "GET"]


class Base(unittest.TestCase):
    def use(self, fake):
        old = it.api
        it.api = fake
        it.latest_stable.cache_clear()
        self.addCleanup(setattr, it, "api", old)
        self.addCleanup(it.latest_stable.cache_clear)
        return fake

    def quiet(self, fn, *args, **kw):
        with contextlib.redirect_stdout(io.StringIO()) as out:
            fn(*args, **kw)
        return out.getvalue()


class TestBuild(unittest.TestCase):
    def test_exact_builds(self):
        cases = {
            "0.5.3229": 3229,
            "v0.5.3229": 3229,
            "Vela 0.5.3228-canary (build 52280)": 3228,
            "version 0.5.3244 app.vela": 3244,
            "0.4.955": 955,
            "0.4.1099, 0.4.955": 1099,
            "Latest nightly 0.5.3244": 3244,
            "52442": 3244,
            "build 52442": 3244,
        }
        for text, run in cases.items():
            self.assertEqual(it.build(text), run, text)

    def test_no_build(self):
        for text in ["", "latest", "Latest", "latest nightly", "Latest Canary", "canary", "stable",
                     "newest", "Newest Version Canary", "all", "2026-12-10", "12/10/2026",
                     "Latest as of oct 10 26", "20261210", "0.5x", "0.5.24.25", ".0.0.3",
                     "0 4.1904", "0.5", "3244", "Pixel 8, Android 15"]:
            self.assertIsNone(it.build(text), text)

    def test_no_response_is_empty(self):
        self.assertIsNone(it.build(it.section(body("_No response_"), "Vela version")))


class TestVersionProblem(Base):
    def test_missing_on_bug_and_feature(self):
        self.use(FakeApi())
        self.assertEqual(it.version_problem(issue(version="latest nightly")), "missing")
        self.assertEqual(it.version_problem(issue(version="_No response_")), "missing")
        self.assertEqual(
            it.version_problem(issue(version="canary", labels=("enhancement",))), "missing")

    def test_old_bug_only(self):
        self.use(FakeApi(stable=("v0.5.3229", 10)))
        self.assertEqual(it.version_problem(issue(version="0.5.3222")), "old")
        self.assertIsNone(it.version_problem(issue(version="0.5.3229")))
        self.assertIsNone(it.version_problem(issue(version="52442")))
        self.assertIsNone(it.version_problem(issue(version="0.5.3222", labels=("enhancement",))))

    def test_new_stable_has_grace(self):
        self.use(FakeApi(stable=("v0.5.3229", 2)))
        self.assertIsNone(it.version_problem(issue(version="0.5.3222")))

    def test_team_and_other_kinds_left_alone(self):
        fake = self.use(FakeApi())
        self.assertIsNone(it.version_problem(issue(version="latest", login="PimpinPumpkin")))
        self.assertIsNone(it.version_problem(issue(version="latest", assoc="COLLABORATOR")))
        self.assertIsNone(it.version_problem(issue(version="latest", labels=("question",))))
        self.assertEqual(fake.calls, [])


class TestOpened(Base):
    def test_missing_comments_once_then_labels(self):
        fake = self.use(FakeApi(issues=[]))
        self.quiet(it.on_opened, issue(number=50, version="latest"), False)
        writes = fake.writes()
        self.assertEqual(writes[1], ("POST", "50/labels", {"labels": ["incomplete"]}))
        self.assertEqual(len(writes), 2)
        self.assertIn(it.MISSING_NOTE, writes[0][2]["body"])

    def test_old_names_the_stable(self):
        fake = self.use(FakeApi(issues=[]))
        self.quiet(it.on_opened, issue(number=50, version="0.5.3100"), False)
        self.assertIn("older than the current stable (v0.5.3229)", fake.writes()[0][2]["body"])

    def test_exact_current_gets_nothing(self):
        fake = self.use(FakeApi(issues=[]))
        self.quiet(it.on_opened, issue(number=50, version="0.5.3244"), False)
        self.assertEqual(fake.writes(), [])


class TestEdited(Base):
    def test_fixed_field_drops_label_without_comment(self):
        fake = self.use(FakeApi(timelines={7: [labeled(1), commented(1, it.BOT, it.MISSING_NOTE)]}))
        self.quiet(it.on_edited, issue(number=7, version="0.5.3244", labels=("bug", "incomplete")),
                   False)
        self.assertEqual(fake.writes(), [("DELETE", "7/labels/incomplete", None)])

    def test_still_missing_costs_no_call(self):
        fake = self.use(FakeApi())
        self.quiet(it.on_edited, issue(number=7, version="newest", labels=("bug", "incomplete")),
                   False)
        self.assertEqual(fake.calls, [])

    def test_still_older_than_flagged_stable(self):
        note = it.OLD_NOTE.format(tag="v0.5.3229")
        fake = self.use(FakeApi(timelines={7: [labeled(1), commented(1, it.BOT, note)]}))
        self.quiet(it.on_edited, issue(number=7, version="0.5.3225", labels=("bug", "incomplete")),
                   False)
        self.assertEqual(fake.writes(), [])

    def test_maintainers_label_stays(self):
        fake = self.use(FakeApi(timelines={7: [labeled(1, by="PimpinPumpkin")]}))
        self.quiet(it.on_edited, issue(number=7, version="0.5.3244", labels=("bug", "incomplete")),
                   False)
        self.assertEqual(fake.writes(), [])

    def test_fixed_after_close_reopens(self):
        fake = self.use(FakeApi(timelines={7: [labeled(9), closed(1)]}))
        self.quiet(it.on_edited, issue(number=7, version="0.5.3244", state="closed",
                                       labels=("bug", "incomplete")), False)
        self.assertEqual(fake.writes(), [("PATCH", "7", {"state": "open"}),
                                         ("DELETE", "7/labels/incomplete", None)])


class TestComment(Base):
    def test_reporter_reply_reopens_bot_close(self):
        fake = self.use(FakeApi(timelines={7: [labeled(9), closed(1)]}))
        i = issue(number=7, version="latest", state="closed", labels=("bug", "incomplete"))
        self.quiet(it.on_comment, i, {"user": {"login": "someone"}, "body": "It's 0.5.3244"}, False)
        self.assertEqual(fake.writes(), [("PATCH", "7", {"state": "open"}),
                                         ("DELETE", "7/labels/incomplete", None)])

    def test_reply_without_a_build_stays_closed(self):
        fake = self.use(FakeApi(timelines={7: [labeled(9), closed(1)]}))
        i = issue(number=7, version="latest", state="closed", labels=("bug", "incomplete"))
        self.quiet(it.on_comment, i, {"user": {"login": "someone"}, "body": "I'm on the latest"}, False)
        self.assertEqual(fake.calls, [])

    def test_reply_still_older_than_the_flagged_stable_stays_closed(self):
        note = it.OLD_NOTE.format(tag="v0.5.3229")
        fake = self.use(FakeApi(timelines={7: [labeled(9), commented(9, it.BOT, note), closed(1)]}))
        i = issue(number=7, version="0.5.3100", state="closed", labels=("bug", "incomplete"))
        self.quiet(it.on_comment, i, {"user": {"login": "someone"}, "body": "now 0.5.3200"}, False)
        self.assertEqual(fake.writes(), [])

    def test_maintainer_close_stands(self):
        fake = self.use(FakeApi(timelines={7: [labeled(9), closed(1, by="PimpinPumpkin")]}))
        i = issue(number=7, version="latest", state="closed", labels=("bug", "incomplete"))
        self.quiet(it.on_comment, i, {"user": {"login": "someone"}, "body": "0.5.3244"}, False)
        self.assertEqual(fake.writes(), [])

    def test_someone_else_or_open_issue(self):
        fake = self.use(FakeApi())
        i = issue(number=7, version="latest", state="closed", labels=("bug", "incomplete"))
        self.quiet(it.on_comment, i, {"user": {"login": "passerby"}}, False)
        self.quiet(it.on_comment, dict(i, state="open"), {"user": {"login": "someone"}}, False)
        self.assertEqual(fake.calls, [])


class TestClose(Base):
    def run_close(self, issues, timelines, dry=False):
        fake = self.use(FakeApi(issues=issues, timelines=timelines))
        out = self.quiet(it.close_incomplete, dry, now=NOW)
        return fake, out

    def test_closes_after_seven_quiet_days(self):
        i = issue(number=3, version="latest", labels=("bug", "incomplete"), created=8)
        fake, _ = self.run_close([i], {3: [labeled(8), commented(8, it.BOT, it.MISSING_NOTE),
                                           commented(5, "PimpinPumpkin")]})
        self.assertEqual(fake.writes(), [
            ("POST", "3/comments", {"body": it.CLOSE_MISSING}),
            ("PATCH", "3", {"state": "closed", "state_reason": "not_planned"})])
        self.assertEqual(len(fake.calls), 4)  # list, timeline, comment, close

    def test_old_close_names_the_flagged_stable(self):
        i = issue(number=3, version="0.5.3100", labels=("bug", "incomplete"), created=8)
        note = it.OLD_NOTE.format(tag="v0.5.3229")
        fake, _ = self.run_close([i], {3: [labeled(8), commented(8, it.BOT, note)]})
        self.assertIn("older than v0.5.3229", fake.writes()[0][2]["body"])

    def test_reply_with_a_build_takes_the_label_off(self):
        i = issue(number=3, version="latest", labels=("bug", "incomplete"), created=9)
        fake, _ = self.run_close([i], {3: [labeled(9), commented(4, "someone", "0.5.3244")]})
        self.assertEqual(fake.writes(), [("DELETE", "3/labels/incomplete", None)])

    def test_reply_without_a_build_still_closes(self):
        i = issue(number=3, version="latest", labels=("bug", "incomplete"), created=9)
        fake, _ = self.run_close([i], {3: [labeled(9), commented(4, "someone", "latest nightly")]})
        self.assertEqual(fake.writes()[-1],
                         ("PATCH", "3", {"state": "closed", "state_reason": "not_planned"}))

    def test_too_soon(self):
        young = issue(number=4, version="latest", labels=("bug", "incomplete"), created=3)
        relabeled = issue(number=5, version="latest", labels=("bug", "incomplete"), created=20)
        fake, _ = self.run_close([young, relabeled], {5: [labeled(6)]})
        self.assertEqual(fake.writes(), [])
        self.assertEqual(sum("/timeline" in p for _, p, _ in fake.calls), 1)  # none for #4

    def test_spared(self):
        old = dict(version="latest", created=30)
        issues = [
            issue(number=10, labels=("bug", "incomplete", "pinned"), **old),
            issue(number=11, labels=("bug", "incomplete"), login="PimpinPumpkin", assoc="OWNER",
                  **old),
            issue(number=12, labels=("incomplete",), pull_request={"url": "x"}, **old),
            issue(number=13, labels=("bug", "incomplete"), **old),
        ]
        fake, _ = self.run_close(issues, {13: [labeled(20, by="PimpinPumpkin")]})
        self.assertEqual(fake.writes(), [])
        self.assertEqual(sum("/timeline" in p for _, p, _ in fake.calls), 1)  # only #13

    def test_fixed_field_heals_instead(self):
        i = issue(number=3, version="0.5.3244", labels=("bug", "incomplete"), created=9)
        fake, _ = self.run_close([i], {3: [labeled(9), commented(9, it.BOT, it.MISSING_NOTE)]})
        self.assertEqual(fake.writes(), [("DELETE", "3/labels/incomplete", None)])

    def test_no_second_closing_comment(self):
        i = issue(number=3, version="latest", labels=("bug", "incomplete"), created=9)
        fake, _ = self.run_close([i], {3: [labeled(9), commented(1, it.BOT, it.CLOSE_MISSING)]})
        self.assertEqual(fake.writes(),
                         [("PATCH", "3", {"state": "closed", "state_reason": "not_planned"})])

    def test_dry_run_writes_nothing(self):
        i = issue(number=3, version="latest", labels=("bug", "incomplete"), created=9)
        fake, out = self.run_close([i], {3: [labeled(9)]}, dry=True)
        self.assertEqual(fake.writes(), [])
        self.assertIn("#3: closing (missing)", out)


class TestEvents(Base):
    def run_event(self, name, payload):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        path = Path(tmp.name) / "event.json"
        path.write_text(json.dumps(payload))
        env = {"GITHUB_EVENT_PATH": str(path), "GITHUB_EVENT_NAME": name}
        with mock.patch.dict(os.environ, env), mock.patch.object(sys, "argv", ["issue-triage.py"]):
            return self.quiet(it.main)

    def test_routes_each_event(self):
        fake = self.use(FakeApi(timelines={7: [labeled(9), closed(1)]}))
        i = issue(number=7, version="0.5.3244", state="closed", labels=("bug", "incomplete"))
        out = self.run_event("issue_comment", {"action": "created", "issue": i,
                                               "comment": {"user": {"login": "someone"}, "body": "0.5.3244"}})
        self.assertIn("#7: reopened, removed incomplete", out)
        out = self.run_event("issues", {"action": "edited", "issue": dict(i, state="open")})
        self.assertIn("#7: removed incomplete", out)
        out = self.run_event("issues", {"action": "labeled", "issue": i})
        self.assertIn("nothing to do", out)
        self.assertEqual(len(fake.writes()), 3)


if __name__ == "__main__":
    unittest.main()
