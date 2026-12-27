#!/usr/bin/env python3
# How evenly the map was drawn in a trace of scripts/jitter/zoom_trace.sh.
#   python3 scripts/jitter/zoom_frames.py [--app app.vela] [--hz 120] a.pb b.pb ...
# Give the screen's rate for a map drawn slowly: the step guessed from its gaps can be wrong.
# "Shown" is when the screen's compositor took each new picture of the map; the gaps between them
# are what the eye sees. A gap over 100 ms is the pause between two pinches and is left out. "Work"
# is the render thread's processor time for one picture. Needs the perfetto pip package.
import os
import sys
import numpy as np
from perfetto.trace_processor import TraceProcessor

args = sys.argv[1:]
app = "app.vela"
if args[0] == "--app":
    app = args[1]
    args = args[2:]
hz_given = 0.0
if args[0] == "--hz":
    hz_given = float(args[1])
    args = args[2:]
for f in args:
    tp = TraceProcessor(trace=f)
    q = lambda s: list(tp.query(s))
    tracks = q(f"""select t.id, t.name, count(*) n from counter_track t join counter c on c.track_id = t.id
        where t.name like 'BufferTX%SurfaceView%{app}/%' group by t.id order by n desc""")
    if tracks:
        rows = q(f"select ts, value from counter where track_id = {tracks[0].id} order by ts")
        shown = np.array([b.ts for a, b in zip(rows, rows[1:]) if b.value < a.value]) / 1e6
    else:  # a phone that keeps ftrace from the shell: the compositor's own frame events
        shown = np.array([r.ts for r in q(f"""select distinct ts from frame_slice where name = 'PresentFenceSignaled'
            and layer_name like '%SurfaceView%{app}/%' order by ts""")]) / 1e6
    if len(shown) < 10:
        print(f"{f}: no map surface in the trace")
        continue
    gaps = np.diff(shown)
    gaps = gaps[gaps < 100]
    hz = q("select value from counter c join counter_track t on c.track_id = t.id where t.name like 'VSYNC-app%' limit 1")
    # Each picture ends with a swap on the thread that draws the map.
    swaps = q(f"""select s.ts, s.dur, tt.utid from slice s join thread_track tt on s.track_id = tt.id join thread t using (utid)
        join process p using (upid) where p.name = '{app}' and s.name like 'eglSwapBuffers%' and t.name != 'RenderThread' order by s.ts""")
    work = np.array([])
    if swaps:
        utid = max({r.utid for r in swaps}, key=lambda u: sum(r.utid == u for r in swaps))
        ends = np.array([r.ts + r.dur for r in swaps if r.utid == utid])
        run = np.zeros(len(ends) + 1)
        for r in q(f"select ts, dur from sched where utid = {utid} order by ts"):
            run[np.searchsorted(ends, r.ts + r.dur // 2)] += r.dur / 1e6
        work = run[1:-1]
    p = lambda a, x: np.percentile(a, x) if len(a) else float("nan")
    # The screen's own step: the shortest gap there is much of.
    step = 1000 / hz_given if hz_given else 1000 / 120 if p(gaps, 5) < 12 else 1000 / 60
    n = np.maximum(1, np.round(gaps / step))
    print(f"{f}: {len(gaps)} pictures, {1000 / gaps.mean():.0f} a second at a {step:.1f} ms step | "
          f"on the next step {np.mean(n == 1):.0%}, one late {np.mean(n == 2):.0%}, two {np.mean(n == 3):.0%}, more {np.mean(n > 3):.1%} | "
          f"changes of pace {np.mean(np.diff(n) != 0):.0%} | gap p50 {p(gaps, 50):.1f} p90 {p(gaps, 90):.1f} p99 {p(gaps, 99):.1f} ms | "
          f"work p50 {p(work, 50):.1f} p90 {p(work, 90):.1f} p99 {p(work, 99):.1f} ms")
    # phone_session.sh reads the threads' and the clocks' counters on both sides of the pinches.
    base = f[:-3]
    if not (os.path.exists(base + ".t0") and os.path.exists(base + ".t1")):
        continue
    def counters(name):
        cpu, clock, up, pid = {}, {}, 0.0, ""
        for c in map(str.split, open(name)):
            if c and c[0] == "clock":
                clock[c[1], int(c[2])] = int(c[3])
            elif c and c[0] == "up":
                up, pid = float(c[1]), c[2]
            elif len(c) >= 4:
                cpu[c[0]] = (int(c[1]) / 1e6, " ".join(c[3:]))
        return cpu, clock, up, pid
    (a, ca, ua, pid), (b, cb, ub, _) = counters(base + ".t0"), counters(base + ".t1")
    spent = sorted(((v[0] - a.get(t, (0,))[0], v[1]) for t, v in b.items() if t != pid and v[1] != "RenderThread"), reverse=True)
    if spent and ub > ua:
        ms = spent[0][0]
        print(f"    busiest thread but the main one ({spent[0][1]}): {ms:.0f} ms, {ms / (ub - ua) / 10:.0f}% of a core, {ms / len(shown):.1f} ms a picture")
    for k in sorted({k for k, _ in cb}, key=int):
        d = {h: cb[c, h] - ca.get((c, h), 0) for c, h in cb if c == k}
        if sum(d.values()) and max(d):
            print(f"    cores from {k}: {sum(h * v for h, v in d.items()) / sum(d.values()) / 1000:.0f} MHz on average, of {max(d) / 1000:.0f}")
