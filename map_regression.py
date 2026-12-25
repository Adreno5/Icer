"""Replay the exported mixed-corner course in a dedicated Edge test tab."""

import argparse
import json
import math
from pathlib import Path

from playwright.sync_api import sync_playwright


DEFAULT_MAP = Path(__file__).with_name("algorithm_test_map.json")
DEFAULT_REFERENCE = Path(__file__).with_name("human_reference_map.json")


def point(curve, t):
    q = 1 - t
    return (
        q**3 * curve[0]["x"] + 3 * q*q*t * curve[1]["x"]
        + 3 * q*t*t * curve[2]["x"] + t**3 * curve[3]["x"],
        q**3 * curve[0]["z"] + 3 * q*q*t * curve[1]["z"]
        + 3 * q*t*t * curve[2]["z"] + t**3 * curve[3]["z"],
    )


def segment_ends(routes):
    ends = []
    distance = 0
    for route in routes:
        curve = route["points"]
        previous = point(curve, 0)
        for step in range(1, 1001):
            current = point(curve, step / 1000)
            distance += math.dist(previous, current)
            previous = current
        ends.append(distance)
    return ends


def run():
    parser = argparse.ArgumentParser()
    parser.add_argument("--map", type=Path, default=DEFAULT_MAP)
    parser.add_argument("--reference", type=Path, default=DEFAULT_REFERENCE)
    parser.add_argument("--ticks", type=int, default=3500)
    parser.add_argument("--output", type=Path)
    parser.add_argument("--html", type=Path, default=Path(__file__).with_name("index.html"))
    args = parser.parse_args()
    test_url = args.html.resolve().as_uri() + "#codex-map-regression"
    data = json.loads(args.map.read_text(encoding="utf-8"))
    reference = json.loads(args.reference.read_text(encoding="utf-8"))
    if data["tiles"] != reference["tiles"] or data["curves"] != reference["curves"]:
        raise ValueError("The algorithm and human exports use different ice surfaces")
    ends = segment_ends(data["routes"])
    with sync_playwright() as pw:
        browser = pw.chromium.connect_over_cdp("http://127.0.0.1:9222")
        context = browser.contexts[0]
        page = next((tab for tab in context.pages if tab.url == test_url), None) or context.new_page()
        page.goto(test_url)
        page.reload()
        page.bring_to_front()
        # The test drives whole ticks; rendering still runs in the visible tab.
        page.evaluate("document.getElementById('rate').value = ''")
        page.evaluate("data => iceBoatLab.importData(data)", data)
        human = page.evaluate("""trace => trace.map((point, index) => {
          const previous = trace[Math.max(0,index-1)];
          const p = iceBoatLab.projectRoute(point.x,point.z);
          return {tick:index, s:p.s, error:p.distance,
            speed:Math.hypot(point.x-previous.x,point.z-previous.z),
            ground:iceBoatLab.terrainAt(Math.floor(point.x),Math.floor(point.z)) === 'ground'};
        })""", reference["trace"])
        page.locator("#auto-run").click()
        samples = []
        while len(samples) < args.ticks:
            chunk = page.evaluate("""count => {
              const result = [];
              for (let i = 0; i < count && iceBoatLab.getView().playing; i++) {
                const state = iceBoatLab.autoTick();
                const view = iceBoatLab.getView();
                const p = view.route.projection;
                const keys = iceBoatLab.exportData().sequence.at(-1);
                result.push({
                  tick: state.tick, x: state.x, z: state.z,
                  speed: Math.hypot(state.vx,state.vz), omega: state.omega, yaw: state.yaw,
                  friction: state.friction, ground: iceBoatLab.terrainAt(Math.floor(state.x),Math.floor(state.z)) === 'ground',
                  s: view.route.progress, error: p.distance, curvature: p.curvature,
                  targetS: view.route.p.s,
                  pathYaw: Math.atan2(-p.tx,p.tz)*180/Math.PI,
                  side: (state.x-p.x)*(-p.tz)+(state.z-p.z)*p.tx,
                  sideSpeed: state.vx*(-p.tz)+state.vz*p.tx,
                  playing: view.playing,
                  keys: ['w','a','s','d'].filter(key => keys?.[key]).join('').toUpperCase(),
                  targetYaw: view.route.debug.targetYaw,
                  targetAlong: view.route.debug.targetAlong,
                  targetSide: view.route.debug.targetSide,
                  steeringSide: view.route.debug.steeringSide,
                  lookahead: view.route.debug.lookahead,
                  shortcut: view.route.debug.shortcut,
                  useW: view.route.debug.useW
                });
              }
              return result;
            }""", min(25, args.ticks - len(samples)))
            if not chunk:
                break
            samples.extend(chunk)
            if len(samples) % 100 < len(chunk) or not chunk[-1]["playing"]:
                last = chunk[-1]
                print(f"tick {last['tick']:4d}  s {last['s']:7.1f}/{ends[-1]:.1f}  "
                      f"error {last['error']:5.2f}  speed {last['speed']:4.2f}  "
                      f"omega {last['omega']:6.2f}", flush=True)
            if not chunk[-1]["playing"]:
                break
        page.evaluate("document.getElementById('rate').value = '1'")

    print("segment ends:", [round(end, 2) for end in ends])
    print(f"human: ticks={len(human)-1} max_error={max(item['error'] for item in human):.3f} "
          f"peak_speed={max(item['speed'] for item in human):.3f} "
          f"ground_ticks={sum(item['ground'] for item in human)} "
          f"final_progress={human[-1]['s']:.1f}")
    for index, end in enumerate(ends):
        start = ends[index - 1] if index else 0
        local = [item for item in samples if start <= item["s"] < end or
                 index == len(ends) - 1 and item["s"] == end]
        if not local:
            print(f"segment {index}: not reached")
            continue
        print(f"segment {index}: ticks={len(local)} max_error={max(item['error'] for item in local):.3f} "
              f"peak_speed={max(item['speed'] for item in local):.3f} "
              f"min_friction={min(item['friction'] for item in local):.3f} "
              f"ground_ticks={sum(item['ground'] for item in local)} "
              f"peak_omega={max(abs(item['omega']) for item in local):.2f} "
              f"progress={local[-1]['s']:.1f}")
        human_local = [item for item in human if start <= item["s"] < end or
                       index == len(ends) - 1 and item["s"] == end]
        if human_local:
            print(f"          human_ticks={len(human_local)} "
                  f"human_max_error={max(item['error'] for item in human_local):.3f} "
                  f"human_peak_speed={max(item['speed'] for item in human_local):.3f} "
                  f"human_ground_ticks={sum(item['ground'] for item in human_local)}")
    if args.output:
        args.output.write_text(json.dumps(samples, ensure_ascii=False), encoding="utf-8")
    if samples:
        last = samples[-1]
        assert all(next_item["targetS"] + 1e-9 >= item["targetS"]
                   for item, next_item in zip(samples, samples[1:])), "lookahead p moved backward"
        print(f"final: tick={last['tick']} progress={last['s']:.2f}/{ends[-1]:.2f} "
              f"error={last['error']:.3f} playing={last['playing']}")
        straight = [item for item in samples if ends[1] <= item["s"] < ends[2]]
        straight_yaw_range = max(item["yaw"] for item in straight) - min(item["yaw"] for item in straight)
        print(f"old_algorithm_ticks={data['boat']['tick']} "
              f"human_ticks={reference['boat']['tick']} "
              f"second_straight_yaw_range={straight_yaw_range:.1f}")
        assert not last["playing"] and last["s"] >= ends[-1] - .01
        assert last["tick"] < data["boat"]["tick"], "slower than the exported algorithm run"
        assert straight_yaw_range < 90, "large rotation on the near-straight segment"
        assert max(item["error"] for item in samples) < 8, "left the 16-block course corridor"


if __name__ == "__main__":
    run()
