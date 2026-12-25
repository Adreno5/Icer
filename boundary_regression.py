"""Check the exported hairpin course against the actual boat hull footprint."""

import argparse
import json
from pathlib import Path

from playwright.sync_api import sync_playwright


ROOT = Path(__file__).parent
COURSE = ROOT / "boundary_map.json"


def run():
    parser = argparse.ArgumentParser()
    parser.add_argument("--output", type=Path)
    parser.add_argument("--html", type=Path, default=ROOT / "index.html")
    parser.add_argument("--course", type=Path, default=COURSE)
    parser.add_argument("--diagnostic", action="store_true")
    parser.add_argument("--headless", action="store_true")
    args = parser.parse_args()
    data = json.loads(args.course.read_text(encoding="utf-8"))
    with sync_playwright() as pw:
        test_url = args.html.resolve().as_uri() + "#codex-boundary-regression"
        browser = pw.chromium.launch(channel="msedge", headless=True) if args.headless else pw.chromium.connect_over_cdp("http://127.0.0.1:9222")
        context = browser.new_context() if args.headless else browser.contexts[0]
        page = next((tab for tab in context.pages if tab.url == test_url), None) or context.new_page()
        page.goto(test_url)
        page.reload()
        page.bring_to_front()
        page.evaluate("document.getElementById('rate').value = ''")
        page.evaluate("data => iceBoatLab.importData(data)", data)
        page.locator("#auto-run").click()
        samples = []
        while len(samples) < 2500:
            chunk = page.evaluate("""count => {
              const out = [];
              for (let i = 0; i < count && iceBoatLab.getView().playing; i++) {
                const state = iceBoatLab.autoTick();
                const view = iceBoatLab.getView();
                const keys = iceBoatLab.exportData().sequence.at(-1);
                out.push({
                  tick: state.tick, x: state.x, z: state.z, vx: state.vx, vz: state.vz,
                  speed: Math.hypot(state.vx, state.vz),
                  yaw: state.yaw, omega: state.omega,
                  s: view.route.progress, error: view.route.projection.distance,
                  curvature: view.route.projection.curvature,
                  targetS: view.route.p.s,
                  debug: view.route.debug,
                  targetYaw: view.route.debug.targetYaw,
                  onIce: iceBoatLab.hullOnIce(state.x, state.z),
                  friction: IceBoatPhysics26_2.frictionAt(state.x, state.z, iceBoatLab.terrainAt),
                  keys: ['w','a','s','d'].filter(key => keys?.[key]).join('').toUpperCase(),
                  playing: view.playing
                });
              }
              return out;
            }""", 25)
            samples.extend(chunk)
            if not chunk or not chunk[-1]["playing"]:
                break
        page.evaluate("document.getElementById('rate').value = '1'")

    bad = [sample for sample in samples if not sample["onIce"]]
    last = samples[-1]
    s_ticks = 0
    s_run = 0
    max_s_run = 0
    for sample in samples:
        if "S" in sample["keys"]:
            s_ticks += 1
            s_run += 1
            max_s_run = max(max_s_run, s_run)
        else:
            s_run = 0
    total_yaw = sum(abs(b["yaw"] - a["yaw"]) for a, b in zip(samples, samples[1:]))
    max_omega = max(abs(sample["omega"]) for sample in samples)
    turn_runs = []
    turn_run = 0
    turn_sign = 0
    for before, after in zip(samples, samples[1:]):
        delta = after["yaw"] - before["yaw"]
        sign = (delta > 0) - (delta < 0)
        if sign and turn_sign and sign != turn_sign:
            turn_runs.append(abs(turn_run))
            turn_run = 0
        if sign:
            turn_sign = sign
            turn_run += delta
    turn_runs.append(abs(turn_run))
    max_turn_run = max(turn_runs)
    tight_hairpin = [sample for sample in samples if 480 <= sample["s"] <= 550]
    tight_hairpin_yaw = sum(
        abs(after["yaw"] - before["yaw"])
        for before, after in zip(tight_hairpin, tight_hairpin[1:])
    )
    if args.output:
        args.output.write_text(json.dumps(samples, ensure_ascii=False), encoding="utf-8")
    print(json.dumps({
        "ticks": last["tick"],
        "finished": not last["playing"],
        "progress": round(last["s"], 2),
        "peakSpeed": round(max(sample["speed"] for sample in samples), 3),
        "maxError": round(max(sample["error"] for sample in samples), 3),
        "offIceTicks": len(bad),
        "sTicks": s_ticks,
        "maxSRun": max_s_run,
        "totalYawDegrees": round(total_yaw, 1),
        "maxOneWayTurn": round(max_turn_run, 1),
        "maxOmega": round(max_omega, 2),
        "firstOffIce": bad[0] if bad else None,
        "tightHairpin": {
            "ticks": len(tight_hairpin),
            "minSpeed": round(min(sample["speed"] for sample in tight_hairpin), 3),
            "yawDegrees": round(tight_hairpin_yaw, 1),
            "apexZ": round(min(sample["z"] for sample in tight_hairpin), 2),
        } if args.course.resolve().name == "hairpin_map.json" and tight_hairpin else None,
        "hairpin": [
            {key: round(item[key], 3) if isinstance(item[key], float) else item[key]
             for key in ("tick", "x", "z", "speed", "yaw", "omega", "s", "keys", "onIce")}
            for item in samples if 915 <= item["s"] <= 935 and item["tick"] % 5 == 0
        ],
    }, ensure_ascii=False))
    if args.diagnostic:
        return
    assert not last["playing"], "course did not finish"
    assert last["tick"] < 1847, "slower than the exported run"
    assert all(a["targetS"] <= b["targetS"] + 1e-9 for a, b in zip(samples, samples[1:])), "p moved backward"
    assert not bad, f"boat hull left the ice for {len(bad)} ticks, first at tick {bad[0]['tick']}"
    assert max_s_run <= 10, f"S was held for {max_s_run} ticks"
    if args.course.resolve().name == "oscillation_map.json":
        assert last["tick"] < 400, "the supplied course slowed excessively"
        assert max(sample["error"] for sample in samples) < 2, "the supplied course overshot the path"
        assert total_yaw < 1600 and max_turn_run < 250, "the bow resumed its excessive turning"
    if args.course.resolve().name == "hairpin_map.json":
        assert tight_hairpin, "the tight hairpin was not reached"
        assert len(tight_hairpin) < 100, "the tight hairpin stalled"
        assert min(sample["speed"] for sample in tight_hairpin) > .25, "the tight hairpin lost too much speed"
        assert tight_hairpin_yaw < 360, "the bow oscillated through the tight hairpin"
        assert min(sample["z"] for sample in tight_hairpin) > -384, "the boat missed the inside line"
    if args.course.resolve().name == "boundary_map.json":
        assert max_turn_run < 300, "the bow spun through a corner"
        assert s_ticks < 135, "S remained too frequent on the boundary course"
    if args.course.resolve().name == "lookahead_map.json":
        assert last["tick"] < 800, "painted turns became too slow"
        assert max(sample["error"] for sample in samples) < 3.5, "p reached the painted turns too late"
        assert s_ticks < 150, "S remained too frequent on the painted turns"


if __name__ == "__main__":
    run()
