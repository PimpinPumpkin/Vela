#!/usr/bin/env python3
"""The issue bot. Run by .github/workflows/issue-triage.yml and issue-close-incomplete.yml.

Plain text matching (no model, no outside service, nothing but the GitHub API):

  related   On a new issue, compares it with every earlier issue, open and closed, by the words they
            share, and comments with the closest few. Rare words count for more than common ones.
  version   On a new bug report or feature request, reads the "Vela version" field. A field with no
            exact build in it, or a bug report naming a build older than the current stable, gets
            the `incomplete` label and a comment saying the issue closes in 7 days without a fix.
            An edit that fixes the field takes the label off again, with no second comment.
  close     Daily: closes an open issue whose `incomplete` label this bot added 7 or more days ago,
            when neither the field nor a reply from the reporter since names a good build.
  reopen    A reply from the reporter that names a good build reopens an issue the daily pass
            closed, without the label. A reply with no build in it changes nothing.

The maintainer's, collaborators' and bots' own issues are left alone, and so are pull requests,
issues with a label in SPARE_LABELS, and an `incomplete` label someone else added.

    GH_TOKEN=... python3 scripts/issue-triage.py                  # the event in $GITHUB_EVENT_PATH
    GH_TOKEN=... python3 scripts/issue-triage.py --dry-run 123    # print what #123 would get
    GH_TOKEN=... python3 scripts/issue-triage.py --close-incomplete [--dry-run]
"""
import functools
import json
import math
import os
import re
import sys
import urllib.error
import urllib.request
from datetime import datetime, timedelta, timezone

REPO = os.environ.get("GITHUB_REPOSITORY", "PimpinPumpkin/Vela")
TOKEN = os.environ.get("GH_TOKEN", "")
MAX_RELATED = 3
# Below this similarity a match is more likely a coincidence of common words than the same topic.
MIN_SCORE = 0.31
# A stable this new may not have reached the reporter yet, so nothing is flagged against it.
STABLE_GRACE = timedelta(days=3)
# How long an `incomplete` label stands, with no word from the reporter, before the issue closes.
CLOSE_AFTER = timedelta(days=7)
BOT = "github-actions[bot]"
LABEL = "incomplete"
# The forms' own labels: issues that carry a "Vela version" field.
VERSION_FORMS = {"bug", "enhancement"}
# The maintainer has taken the issue up or wants it kept: never closed by the bot.
SPARE_LABELS = {"pinned", "planned", "fixed on canary", "added", "help wanted"}

MISSING_NOTE = (
    "This issue does not give an exact Vela version. Please edit it and put in the number from "
    "Settings > About, such as 0.5.3244. Without it, this issue closes in 7 days.")
OLD_NOTE = (
    "This report names a build older than the current stable ({tag}). Please update, check "
    "whether it still happens, and edit the version above. Without that, this issue closes in "
    "7 days.")
CLOSE_MISSING = (
    "Closing for now: the exact Vela version is still missing. Reply with it and this reopens.")
CLOSE_OLD = (
    "Closing for now: this report still names a build older than {tag}. Update, check whether it "
    "still happens, and reply with the version you are on; this reopens.")
CLOSING = "Closing for now:"

STOP = set("""
a an and are as at be been but by can cannot could did do does doesn dont for from get gets had
has have how i if in into is isn it its just like make me my need needs no not of on one only or
our out please should show shows so some than that the their them then there these they this to
too up use used using vela want was we were what when where which while will with without work
working works would you your app add added adding support option feature request bug issue
""".split())


def api(path, method="GET", body=None):
    req = urllib.request.Request(
        "https://api.github.com" + path,
        method=method,
        data=json.dumps(body).encode() if body is not None else None,
        headers={
            "Authorization": f"Bearer {TOKEN}",
            "Accept": "application/vnd.github+json",
            "X-GitHub-Api-Version": "2022-11-28",
            "User-Agent": "vela-issue-triage",
        },
    )
    with urllib.request.urlopen(req, timeout=30) as r:
        raw = r.read()
        return json.loads(raw) if raw else None


def all_issues():
    out, page = [], 1
    while True:
        batch = api(f"/repos/{REPO}/issues?state=all&per_page=100&page={page}")
        out += [i for i in batch if "pull_request" not in i]
        if len(batch) < 100:
            return out
        page += 1


def timeline(number):
    """Every event on an issue, oldest first: labels, comments, closes."""
    out, page = [], 1
    while True:
        batch = api(f"/repos/{REPO}/issues/{number}/timeline?per_page=100&page={page}")
        out += batch
        if len(batch) < 100:
            return out
        page += 1


def section(body, heading):
    """The text under one `### heading` of an issue form."""
    m = re.search(rf"^### {re.escape(heading)}\s*\n(.*?)(?=^### |\Z)", body or "", re.S | re.M)
    text = m.group(1).strip() if m else ""
    return "" if text == "_No response_" else text


def words(issue):
    """The issue's title, plus the start of what the reporter wrote, as a set of word stems."""
    body = issue.get("body") or ""
    main = section(body, "What happened") or section(body, "What you want")
    text = f"{issue['title']} {' '.join(main.split()[:60])}".lower()
    out = set()
    for w in re.findall(r"[a-z][a-z0-9]{2,}", text):
        w = re.sub(r"(ing|ed|es|s)$", "", w) if len(w) > 4 else w
        if w not in STOP:
            out.add(w)
    return out


def related(new, others):
    docs = {i["number"]: words(i) for i in others}
    mine = words(new)
    n = len(docs) + 1
    df = {}
    for ws in list(docs.values()) + [mine]:
        for w in ws:
            df[w] = df.get(w, 0) + 1
    idf = {w: math.log(n / c) for w, c in df.items()}
    norm = lambda ws: math.sqrt(sum(idf[w] ** 2 for w in ws)) or 1.0
    scored = []
    for i in others:
        shared = mine & docs[i["number"]]
        if len(shared) < 2:
            continue
        score = sum(idf[w] ** 2 for w in shared) / (norm(mine) * norm(docs[i["number"]]))
        if score >= MIN_SCORE:
            scored.append((score, i))
    return [i for _, i in sorted(scored, key=lambda s: -s[0])[:MAX_RELATED]]


def state(issue):
    if issue["state"] == "open":
        return "open"
    return {"not_planned": "closed as not planned", "duplicate": "closed as a duplicate"}.get(
        issue.get("state_reason"), "closed")


# 0.5.3244, v0.5.3244 or 0.5.3244-canary. The run number has three digits or more and ends the
# number, so 0.5x and 0.5.24.25 name no build.
EXACT = re.compile(r"(?<![\d.])0\.\d+\.(\d{3,})(?!\.?\d)")
# The version code Settings > About shows as "(build 52442)": (2000 + run) * 10 plus a chip digit.
CODE = re.compile(r"(?<![\d.])(\d{5})(?!\.?\d)")


def build(text):
    """The run number of the exact build a version names, or None for "latest", "canary", a date
    or an empty field. The run number orders builds across minors (SPEC 15)."""
    m = EXACT.search(text or "")
    if m:
        return int(m.group(1))
    m = CODE.search(text or "")
    if m and int(m.group(1)) >= 20000:
        return int(m.group(1)) // 10 - 2000
    return None


def when(stamp):
    return datetime.fromisoformat(stamp.replace("Z", "+00:00"))


def names(issue):
    return {l["name"] for l in issue.get("labels", [])}


def from_team(issue):
    """The maintainer's, a collaborator's or a bot's own issue."""
    user = issue.get("user") or {}
    # VoivoNavi fork: the upstream maintainer counts as team even though the fork
    # owner differs (GITHUB_REPOSITORY points at the fork in CI).
    return (user.get("type") == "Bot" or user.get("login") in (REPO.split("/")[0], "PimpinPumpkin")
            or issue.get("author_association") in ("OWNER", "MEMBER", "COLLABORATOR"))


@functools.lru_cache(maxsize=None)
def latest_stable():
    # releases/latest is the newest release that is not a prerelease, which is the stable.
    return api(f"/repos/{REPO}/releases/latest")


def version_problem(issue):
    """Why a new issue's "Vela version" field falls short: "missing" when it names no exact build,
    "old" when a bug report names a build older than the current stable, else None."""
    kinds = names(issue) & VERSION_FORMS
    if not kinds or from_team(issue):
        return None
    mine = build(section(issue.get("body"), "Vela version"))
    if mine is None:
        return "missing"
    if "bug" not in kinds:
        return None
    stable = latest_stable()
    if when(issue["created_at"]) - when(stable["published_at"]) < STABLE_GRACE:
        return None
    theirs = build(stable["tag_name"])
    return "old" if theirs and mine < theirs else None


def last(events, kind, label=None):
    """The newest event of a kind ("labeled", "closed"), for one label if given."""
    hits = [e for e in events if e.get("event") == kind
            and (label is None or (e.get("label") or {}).get("name") == label)]
    return hits[-1] if hits else None


def actor(event):
    return ((event or {}).get("actor") or {}).get("login")


def flagged_stable(events):
    """The stable tag the bot's first note held the report against, when it named one."""
    for e in events:
        if e.get("event") == "commented" and actor(e) == BOT:
            m = re.search(r"older than the current stable \((v?0\.\d+\.\d+)\)",
                          e.get("body") or "")
            if m:
                return m.group(1)
    return None


def still_wrong(issue, events, replied=None):
    """Why an issue the bot labeled is still incomplete ("missing", "old"), or None once the
    reporter has fixed the field or [replied] with a build. A bug report flagged as old must reach
    the stable it was held against, even if a newer one has come out since."""
    mine = build(section(issue.get("body"), "Vela version"))
    if replied is not None and (mine is None or replied > mine):
        mine = replied
    if mine is None:
        return "missing"
    tag = flagged_stable(events)
    return "old" if tag and mine < build(tag) else None


def clear(issue, events, dry):
    """Takes the bot's label off and reopens the issue if the bot closed it. Says what it did."""
    number = issue["number"]
    done = []
    if issue["state"] == "closed":
        if actor(last(events, "closed")) != BOT:
            return "closed by someone else, left alone"
        done.append("reopened")
        if not dry:
            api(f"/repos/{REPO}/issues/{number}", "PATCH", {"state": "open"})
    done.append(f"removed {LABEL}")
    if not dry:
        try:
            api(f"/repos/{REPO}/issues/{number}/labels/{LABEL}", "DELETE")
        except urllib.error.HTTPError as e:
            if e.code != 404:
                raise
    return ", ".join(done)


def on_opened(new, dry):
    number = new["number"]
    notes = []
    problem = version_problem(new)
    if problem == "missing":
        notes.append(MISSING_NOTE)
    elif problem == "old":
        notes.append(OLD_NOTE.format(tag=latest_stable()["tag_name"]))
    hits = related(new, [i for i in all_issues() if i["number"] < number])
    if hits:
        lines = "\n".join(f"- #{i['number']} {i['title']} ({state(i)})" for i in hits)
        notes.append(
            "Earlier issues that share wording with this one. If one of them is the same thing, "
            "say so here and add any new detail there.\n\n" + lines)

    if dry:
        label = f"\n[label {LABEL}: {problem}]" if problem else ""
        print(f"#{number} {new['title']}{label}\n"
              + ("\n\n".join(notes) if notes else "(nothing to add)"))
        return
    # The note goes first: a label without it would close an issue whose reporter was never told.
    if notes:
        body = "\n\n".join(notes) + "\n\n<sub>Automatic note from matching text.</sub>"
        api(f"/repos/{REPO}/issues/{number}/comments", "POST", {"body": body})
    if problem:
        api(f"/repos/{REPO}/issues/{number}/labels", "POST", {"labels": [LABEL]})
    print(f"#{number}: {len(hits)} related, version={problem or 'ok'}")


def on_edited(issue, dry):
    """A reporter who fixed the field gets the label taken off. Nothing is posted either way."""
    number = issue["number"]
    if LABEL not in names(issue) or build(section(issue.get("body"), "Vela version")) is None:
        print(f"#{number}: nothing to do")
        return
    events = timeline(number)
    if actor(last(events, "labeled", LABEL)) != BOT:
        print(f"#{number}: {LABEL} was not added by the bot, left alone")
        return
    problem = still_wrong(issue, events)
    print(f"#{number}: " + (f"still {problem}" if problem else clear(issue, events, dry)))


def on_comment(issue, comment, dry):
    """The reporter answered on an issue the bot closed with a build that fixes it: it reopens
    without the label. A reply with no build, or a build still too old, leaves it closed."""
    number = issue["number"]
    if ("pull_request" in issue or issue["state"] != "closed" or LABEL not in names(issue)
            or (comment.get("user") or {}).get("login") != (issue.get("user") or {}).get("login")):
        print(f"#{number}: nothing to do")
        return
    replied = build(comment.get("body"))
    if replied is None:
        print(f"#{number}: no build in the reply, left closed")
        return
    events = timeline(number)
    problem = still_wrong(issue, events, replied)
    print(f"#{number}: " + (f"still {problem}, left closed" if problem else clear(issue, events, dry)))


def close_incomplete(dry, now=None):
    """The daily pass. One list call, then one timeline call per issue old enough to close."""
    now = now or datetime.now(timezone.utc)
    for issue in api(f"/repos/{REPO}/issues?state=open&labels={LABEL}&per_page=100"):
        number = issue["number"]
        if "pull_request" in issue or from_team(issue) or names(issue) & SPARE_LABELS:
            continue
        if now - when(issue["created_at"]) < CLOSE_AFTER:
            continue
        events = timeline(number)
        labeled = last(events, "labeled", LABEL)
        if actor(labeled) != BOT:
            print(f"#{number}: {LABEL} was not added by the bot, left alone")
            continue
        since = when(labeled["created_at"])
        if now - since < CLOSE_AFTER:
            continue
        author = (issue.get("user") or {}).get("login")
        answered = [e for e in events if e.get("event") == "commented"
                    and when(e["created_at"]) > since]
        # A reply counts only when it names a build: "I'm on the latest" does not keep it open.
        replied = max((b for b in (build(e.get("body")) for e in answered if actor(e) == author)
                       if b is not None), default=None)
        problem = still_wrong(issue, events, replied)
        if not problem:
            print(f"#{number}: version given, " + clear(issue, events, dry))
            continue
        text = CLOSE_OLD.format(tag=flagged_stable(events)) if problem == "old" else CLOSE_MISSING
        # A run that commented and then failed to close does not comment twice.
        said = any(actor(e) == BOT and (e.get("body") or "").startswith(CLOSING) for e in answered)
        print(f"#{number}: closing ({problem})" + ("" if said else f": {text}"))
        if dry:
            continue
        if not said:
            api(f"/repos/{REPO}/issues/{number}/comments", "POST", {"body": text})
        api(f"/repos/{REPO}/issues/{number}", "PATCH",
            {"state": "closed", "state_reason": "not_planned"})


def main():
    args = sys.argv[1:]
    dry = "--dry-run" in args
    if "--close-incomplete" in args:
        close_incomplete(dry)
        return
    if dry:
        on_opened(api(f"/repos/{REPO}/issues/{int(args[args.index('--dry-run') + 1])}"), dry)
        return
    with open(os.environ["GITHUB_EVENT_PATH"]) as f:
        event = json.load(f)
    name, action = os.environ.get("GITHUB_EVENT_NAME"), event.get("action")
    if name == "issues" and action == "opened":
        on_opened(event["issue"], dry)
    elif name == "issues" and action == "edited":
        on_edited(event["issue"], dry)
    elif name == "issue_comment" and action == "created":
        on_comment(event["issue"], event["comment"], dry)
    else:
        print(f"{name} {action}: nothing to do")


def rate_limited(e):
    """True when GitHub refused for the token's request budget, which an Actions token shares
    with every workflow in the repository. Waiting fixes that; nothing in the repository does."""
    if e.code not in (403, 429):
        return False
    if e.headers.get("x-ratelimit-remaining") == "0" or e.headers.get("retry-after"):
        return True
    try:
        return "rate limit" in e.read().decode("utf-8", "replace").lower()
    except Exception:
        return False


if __name__ == "__main__":
    try:
        main()
    except urllib.error.HTTPError as e:
        if not rate_limited(e):
            raise
        print(f"::warning::GitHub API rate limit (HTTP {e.code}); this run did nothing more.")
