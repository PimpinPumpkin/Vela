#!/usr/bin/env python3
"""
A local MCP server (stdio) that gives an AI agent Vela's and Gearslip's adb developer commands,
the car screen's picture and taps, and filtered logcat, for drive tests and debugging
(SPEC 14.2, Developer commands). No dependencies past Python 3 and adb on PATH.

    claude mcp add vela-dev -- python3 /path/to/Vela/scripts/devtools-mcp.py

Every tool takes an optional `serial` (else ANDROID_SERIAL, else adb's only device). Nothing here
reaches the network. The car screen picture and some log tags show where the phone is: read
CLAUDE.md, Location hygiene, before keeping or sharing either.
"""
import base64
import json
import os
import re
import subprocess
import sys

VERSION = "1"
VELA_ACTION = "app.vela.DEV"
GEARSLIP_ACTION = "app.seb3thehacker.gearslip.DEV"


def adb(serial, *args, binary=False, timeout=30):
    cmd = ["adb"]
    s = serial or os.environ.get("ANDROID_SERIAL")
    if s:
        cmd += ["-s", s]
    cmd += list(args)
    p = subprocess.run(cmd, capture_output=True, timeout=timeout)
    if p.returncode != 0:
        raise RuntimeError((p.stderr or p.stdout).decode("utf-8", "replace").strip() or "adb failed")
    return p.stdout if binary else p.stdout.decode("utf-8", "replace")


def quote(text):
    """Single quotes for the phone's shell, each ' inside written as '\\''."""
    return "'" + text.replace("'", "'\\''") + "'"


def broadcast(serial, action, package, cmd, arg):
    line = f"am broadcast -a {action} -p {quote(package)} --es cmd {quote(cmd)}"
    if arg:
        line += f" --es arg {quote(arg)}"
    out = adb(serial, "shell", line)
    m = re.search(r'data="(.*)"\s*$', out, re.S)
    if not m:
        return None
    return m.group(1)


def vela_command(a):
    package = a.get("package") or "app.vela"
    ans = broadcast(a.get("serial"), VELA_ACTION, package, a.get("command") or "help", a.get("argument") or "")
    if ans is None:
        return (f"No answer from {package}. Run vela_dial with key devCommands and value 1 "
                f"(once per boot), and check that the app is installed and its map has been opened.")
    return ans


def gearslip_command(a):
    package = a.get("package") or "app.seb3thehacker.gearslip.dev"
    ans = broadcast(a.get("serial"), GEARSLIP_ACTION, package, a.get("command") or "help", a.get("argument") or "")
    if ans is None:
        return (f"No answer from {package}. These commands are in Gearslip's debug builds only "
                f"(docs/DEBUGGING.md in its repository).")
    return ans


def vela_dial(a):
    key = a.get("key", "")
    if not re.fullmatch(r"[A-Za-z0-9_.]+", key):
        return "A dial key is letters, digits, dots and underscores."
    prop = f"debug.vela.tune.{key}"
    if "value" in a and a["value"] is not None:
        value = str(a["value"])
        adb(a.get("serial"), "shell", f"setprop {prop} {quote(value)}")
    now = adb(a.get("serial"), "shell", f"getprop {prop}").strip()
    return f"{prop} = {now or '(unset)'}"


def car_displays(serial):
    """(SurfaceFlinger id, logical display id, name) of each display that is not the phone's own."""
    sf = adb(serial, "shell", "dumpsys SurfaceFlinger --display-id")
    sf_ids = {}
    for line in sf.splitlines():
        m = re.match(r'Display (\d+) .*displayName="([^"]*)"', line)
        if m:
            sf_ids[m.group(2)] = m.group(1)
    disp = adb(serial, "shell", "dumpsys display")
    out = []
    for m in re.finditer(r'mDisplayId=(\d+).*?mBaseDisplayInfo=DisplayInfo\{"([^"]*)"', disp, re.S):
        logical, name = m.group(1), m.group(2)
        if logical == "0":
            continue
        out.append((sf_ids.get(name), logical, name))
    return out


def pick_car(serial, name):
    found = car_displays(serial)
    want = name or "gearslip-projection"
    for sf_id, logical, n in found:
        if n == want:
            return sf_id, logical, n
    names = ", ".join(n for _, _, n in found) or "none"
    raise RuntimeError(f"No display named {want}. Displays other than the phone's: {names}.")


def car_screenshot(a):
    sf_id, logical, name = pick_car(a.get("serial"), a.get("display"))
    # SurfaceFlinger lists a virtual display on newer Android only; older ones take the logical id.
    which = sf_id or logical
    png = adb(a.get("serial"), "exec-out", "screencap", "-p", "-d", which, binary=True)
    if not png.startswith(b"\x89PNG"):
        raise RuntimeError(f"screencap gave no picture for {name} (display {which}).")
    return {"image": base64.b64encode(png).decode("ascii"), "note": f"{name} (display {which})"}


def car_tap(a):
    _, logical, name = pick_car(a.get("serial"), a.get("display"))
    x, y = int(a["x"]), int(a["y"])
    adb(a.get("serial"), "shell", f"input -d {logical} tap {x} {y}")
    return f"tapped {x},{y} on {name} (display {logical})"


def displays(a):
    found = car_displays(a.get("serial"))
    if not found:
        return "Only the phone's own display."
    return "\n".join(f"{n}: logical {l}, SurfaceFlinger {s or '?'}" for s, l, n in found)


def logcat(a):
    tags = [t for t in (a.get("tags") or ["VelaSpeak", "VelaCar", "Gearslip"]) if re.fullmatch(r"[A-Za-z0-9_]+", t)]
    lines = max(1, min(int(a.get("lines") or 80), 1000))
    spec = " ".join(f"{t}:V" for t in tags) + " *:S"
    out = adb(a.get("serial"), "shell", f"logcat -d -v time {spec}")
    return "\n".join(out.splitlines()[-lines:]) or "(nothing)"


def devices(a):
    return adb(None, "devices", "-l").strip()


TOOLS = [
    ("devices", "List the phones adb sees.", {}, devices),
    ("vela_command",
     "Run one of Vela's adb developer commands and return its answer: help, state, say <text>, route <to>, "
     "start, end, notice <json>, sim <lat,lng|off>, trip [n]. Needs the devCommands dial set to 1 once per boot.",
     {"command": {"type": "string"}, "argument": {"type": "string"},
      "package": {"type": "string", "description": "app.vela (default) or app.vela.dev"}},
     vela_command),
    ("vela_dial", "Read a Vela tuning dial (debug.vela.tune.<key>), or set it when value is given ('' clears it).",
     {"key": {"type": "string"}, "value": {"type": "string"}}, vela_dial),
    ("gearslip_command",
     "Run one of Gearslip's debug-build adb commands and return its answer: help, state, settings, get <key>, "
     "set <key> [value], log [lines].",
     {"command": {"type": "string"}, "argument": {"type": "string"}, "package": {"type": "string"}},
     gearslip_command),
    ("car_displays", "List the displays other than the phone's own, with the ids a picture and a tap need.", {}, displays),
    ("car_screenshot",
     "A picture of the car screen as the head unit gets it (Gearslip's projection display by default). "
     "It shows the map where the phone is.",
     {"display": {"type": "string", "description": "display name, default gearslip-projection"}}, car_screenshot),
    ("car_tap", "Tap the car screen at x, y in its own pixels.",
     {"x": {"type": "integer"}, "y": {"type": "integer"}, "display": {"type": "string"}}, car_tap),
    ("logcat", "The last lines of logcat for some tags (default VelaSpeak, VelaCar, Gearslip). VelaSpeak prints "
               "spoken lines with street names.",
     {"tags": {"type": "array", "items": {"type": "string"}}, "lines": {"type": "integer"}}, logcat),
]


def schema(props):
    p = dict(props)
    p["serial"] = {"type": "string", "description": "adb serial; default ANDROID_SERIAL or the only device"}
    required = [k for k in props if k in ("key", "x", "y")]
    return {"type": "object", "properties": p, "required": required}


def handle(msg):
    method = msg.get("method")
    if method == "initialize":
        return {"protocolVersion": msg.get("params", {}).get("protocolVersion", "2024-11-05"),
                "capabilities": {"tools": {}},
                "serverInfo": {"name": "vela-dev", "version": VERSION}}
    if method == "ping":
        return {}
    if method == "tools/list":
        return {"tools": [{"name": n, "description": d, "inputSchema": schema(p)} for n, d, p, _ in TOOLS]}
    if method == "tools/call":
        params = msg.get("params", {})
        name = params.get("name")
        args = params.get("arguments") or {}
        fn = next((f for n, _, _, f in TOOLS if n == name), None)
        if fn is None:
            return {"content": [{"type": "text", "text": f"No tool {name}."}], "isError": True}
        try:
            out = fn(args)
        except Exception as e:  # an adb failure is the tool's answer, not the server's death
            return {"content": [{"type": "text", "text": f"{type(e).__name__}: {e}"}], "isError": True}
        if isinstance(out, dict) and "image" in out:
            return {"content": [{"type": "image", "data": out["image"], "mimeType": "image/png"},
                                {"type": "text", "text": out["note"]}]}
        return {"content": [{"type": "text", "text": str(out)}]}
    raise LookupError(method)


def main():
    for line in sys.stdin:
        line = line.strip()
        if not line:
            continue
        try:
            msg = json.loads(line)
        except ValueError:
            continue
        if "id" not in msg:
            continue  # a notification: nothing to answer
        try:
            reply = {"jsonrpc": "2.0", "id": msg["id"], "result": handle(msg)}
        except LookupError:
            reply = {"jsonrpc": "2.0", "id": msg["id"], "error": {"code": -32601, "message": "method not found"}}
        except Exception as e:
            reply = {"jsonrpc": "2.0", "id": msg["id"], "error": {"code": -32603, "message": str(e)}}
        sys.stdout.write(json.dumps(reply) + "\n")
        sys.stdout.flush()


if __name__ == "__main__":
    main()
