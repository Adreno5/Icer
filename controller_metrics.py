"""Deterministic whole-tick metrics for the single-file ice boat controller.

Examples:
    python controller_metrics.py --output .controller-validation/final.json
    python controller_metrics.py --html .controller-validation/original-index.html \
        --output .controller-validation/baseline.json

Key share uses the sum of W, A, S and D held ticks, so simultaneous W+D
counts as two key presses. Tick duty is reported separately. These are
observations, not a license to meet key quotas at the expense of hull safety.
"""

import argparse
import json
import math
from pathlib import Path

from playwright.sync_api import sync_playwright

from controller_regression import CASES, narrow_fixture, p


ROOT = Path(__file__).resolve().parent
COURSES = (
    "algorithm_test_map", "boundary_map", "hairpin_map", "lookahead_map",
    "oscillation_map",
)


TICK_CHUNK = r"""count => {
  const out = [];
  for (let i = 0; i < count && iceBoatLab.getView().playing; i++) {
    const before = iceBoatLab.getView();
    const debug = before.route.debug;
    const state = iceBoatLab.autoTick();
    const view = iceBoatLab.getView();
    const p = view.route.projection;
    const keys = iceBoatLab.exportData().sequence.at(-1);
    out.push({
      tick: state.tick, x: state.x, z: state.z, yaw: state.yaw,
      vx: state.vx, vz: state.vz, friction: state.friction,
      omega: state.omega, speed: Math.hypot(state.vx, state.vz),
      progress: view.route.progress, error: p.distance,
      crossTrackError: (state.x-p.x)*(-p.tz)+(state.z-p.z)*p.tx,
      onIce: iceBoatLab.hullOnIce(state.x, state.z),
      routeHullOnIce: iceBoatLab.hullOnIce(p.x, p.z),
      routeCenterGround: iceBoatLab.terrainAt(Math.floor(p.x), Math.floor(p.z)) === 'ground',
      centerGround: iceBoatLab.terrainAt(Math.floor(state.x), Math.floor(state.z)) === 'ground',
      targetS: before.route.p.s, targetYaw: debug.targetYaw,
      pathYaw: Math.atan2(-before.route.projection.tx, before.route.projection.tz)*180/Math.PI,
      brakeWeight: debug.brakeWeight, duty: debug.duty ?? before.route.demand,
      keys: ['w','a','s','d'].filter(key => keys?.[key]).join('').toUpperCase(),
      playing: view.playing
    });
  }
  return out;
}"""


REPLAY_CHECK = r"""samples => {
  const exported = iceBoatLab.exportData();
  let state = {...exported.sequenceStart}, phase = exported.sequenceStartPhase;
  let units = 0, ticks = 0;
  let firstMismatch = null;
  for (const row of exported.sequence) {
    const keys = Object.fromEntries(['w','a','s','d'].map(key=>[key,Boolean(row[key])]));
    for (let unit=0; unit<row.units; unit++) {
      units++;
      phase = (phase+1)%5;
      if (!phase) {
        state = IceBoatPhysics26_2.step(state,keys,iceBoatLab.terrainAt);
        const sample = samples[ticks++];
        for (const key of ['tick','x','z','vx','vz','yaw','omega','friction']) {
          if (!sample || state[key] !== sample[key]) {
            if (!firstMismatch) firstMismatch = {tick:ticks,key,replay:state[key],actual:sample?.[key]};
          }
        }
      }
    }
  }
  const final = iceBoatLab.getState();
  const finalMatches = ['tick','x','z','vx','vz','yaw','omega','friction'].every(key=>state[key]===final[key]);
  return {units,ticks,phase,finalMatches,firstMismatch};
}"""


def angle_delta(new, old):
    return (new - old + 180) % 360 - 180


def sign_switches(values):
    """Count reversals of nonzero signs, including across neutral ticks."""
    last = 0
    count = 0
    for value in values:
        sign = (value > 1e-9) - (value < -1e-9)
        if sign and last and sign != last:
            count += 1
        if sign:
            last = sign
    return count


def summarize(samples, view):
    ticks = len(samples)
    tick_limit = max(250, math.ceil(view["route"]["length"] / .2) * 8)
    timed_out = view["route"]["ticks"] >= tick_limit
    counts = {key: sum(key in item["keys"] for item in samples) for key in "WASD"}
    key_total = sum(counts.values())
    yaw_steps = [angle_delta(b["yaw"], a["yaw"]) for a, b in zip(samples, samples[1:])]
    target_steps = [angle_delta(b["targetYaw"], a["targetYaw"])
                    for a, b in zip(samples, samples[1:])
                    if a.get("targetYaw") is not None and b.get("targetYaw") is not None]
    # Remove the local route heading change so this measures feedback target
    # chatter as well as the overall target movement through each corner.
    target_residuals = [
        angle_delta(angle_delta(b["targetYaw"], b["pathYaw"]),
                    angle_delta(a["targetYaw"], a["pathYaw"]))
        for a, b in zip(samples, samples[1:])
        if a.get("targetYaw") is not None and b.get("targetYaw") is not None
    ]
    side_signs = [int("D" in item["keys"]) - int("A" in item["keys"]) for item in samples]
    off_ice = [item for item in samples if not item["onIce"]]
    s_run = max_s_run = 0
    for sample in samples:
        s_run = s_run + 1 if "S" in sample["keys"] else 0
        max_s_run = max(max_s_run, s_run)
    return {
        "ticks": ticks,
        "finished": not view["playing"] and not timed_out and view["route"]["progress"] >= view["route"]["length"] - .01,
        "tickLimit": tick_limit, "timedOut": timed_out,
        "progress": view["route"]["progress"], "length": view["route"]["length"],
        "keyCounts": counts, "totalKeyPresses": key_total,
        "keyShares": {key: value / key_total if key_total else 0 for key, value in counts.items()},
        "tickDuty": {key: value / ticks if ticks else 0 for key, value in counts.items()},
        "offIceTicks": len(off_ice),
        "offIceWithSafeRouteCenter": sum(item["routeHullOnIce"] for item in off_ice),
        "offIceWithDryRouteCenter": sum(item["routeCenterGround"] for item in off_ice),
        "offIceWithRouteHullGap": sum(not item["routeCenterGround"] and not item["routeHullOnIce"] for item in off_ice),
        "centerGroundTicks": sum(item["centerGround"] for item in samples),
        "firstOffIce": {key: off_ice[0][key] for key in ("tick", "x", "z", "error", "keys")} if off_ice else None,
        "maxError": max((item["error"] for item in samples), default=0),
        "rmsError": math.sqrt(sum(item["error"] ** 2 for item in samples) / max(1, ticks)),
        "maxCrossTrackError": max((abs(item["crossTrackError"]) for item in samples), default=0),
        "rmsCrossTrackError": math.sqrt(sum(item["crossTrackError"] ** 2 for item in samples) / max(1, ticks)),
        "peakSpeed": max((item["speed"] for item in samples), default=0),
        "peakOmega": max((abs(item["omega"]) for item in samples), default=0),
        "totalYawDegrees": sum(abs(step) for step in yaw_steps),
        "yawSignSwitches": sign_switches(yaw_steps),
        "steeringSignSwitches": sign_switches(side_signs),
        "steeringAdjacentReversals": sum(a * b < 0 for a, b in zip(side_signs, side_signs[1:])),
        "targetYawVariation": sum(abs(step) for step in target_steps),
        "targetYawDeltaRms": math.sqrt(sum(step ** 2 for step in target_steps) / max(1, len(target_steps))),
        "targetYawResidualVariation": sum(abs(step) for step in target_residuals),
        "targetYawResidualDeltaRms": math.sqrt(sum(step ** 2 for step in target_residuals) / max(1, len(target_residuals))),
        "targetRegressions": sum(b["targetS"] < a["targetS"] - 1e-9 for a, b in zip(samples, samples[1:])),
        "maxSRun": max_s_run,
    }


def aggregate(results):
    counts = {key: sum(item["keyCounts"][key] for item in results.values()) for key in "WASD"}
    total = sum(counts.values())
    ticks = sum(item["ticks"] for item in results.values())
    return {
        "cases": len(results), "allFinished": all(item["finished"] for item in results.values()),
        "ticks": ticks, "keyCounts": counts, "totalKeyPresses": total,
        "keyShares": {key: value / total if total else 0 for key, value in counts.items()},
        "tickDuty": {key: value / ticks if ticks else 0 for key, value in counts.items()},
        "offIceTicks": sum(item["offIceTicks"] for item in results.values()),
        "offIceWithSafeRouteCenter": sum(item["offIceWithSafeRouteCenter"] for item in results.values()),
        "offIceWithDryRouteCenter": sum(item["offIceWithDryRouteCenter"] for item in results.values()),
        "totalYawDegrees": sum(item["totalYawDegrees"] for item in results.values()),
        "steeringSignSwitches": sum(item["steeringSignSwitches"] for item in results.values()),
        "targetYawResidualVariation": sum(item["targetYawResidualVariation"] for item in results.values()),
    }


def run():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--html", type=Path, default=ROOT / "index.html")
    parser.add_argument("--output", type=Path)
    parser.add_argument("--traces", type=Path, help="Optional directory for full tick traces")
    parser.add_argument("--case", action="append", help="Run a named map or synthetic case; repeatable")
    parser.add_argument("--max-ticks", type=int, default=6000)
    parser.add_argument("--verify", action="store_true", help="Assert deterministic repeats, exact serialized-key replay and narrow straight acceleration")
    parser.add_argument("--baseline", type=Path, help="Compare full-course stability and key shares with a recorded baseline")
    args = parser.parse_args()
    cases = {name: json.loads((ROOT / (name + ".json")).read_text(encoding="utf-8")) for name in COURSES}
    cases.update(CASES)
    for material in ("blue", "packed"):
        data = narrow_fixture([[p(0, 0), p(230, 0), p(470, 0), p(700, 0)]])
        for curve in data["curves"]:
            curve["type"] = material
            # Continue the ice after the finish plane. Stopping autoplay is
            # an arrival condition, and a full-speed last tick can advance
            # beyond the endpoint without being an unintended lateral exit.
            curve["points"] = [dict(point) for point in curve["points"]]
            curve["points"][-1]["x"] += 10
        cases["narrow_straight_" + material] = data
    if args.case:
        cases = {name: cases[name] for name in args.case}
    results = {}
    with sync_playwright() as pw:
        browser = pw.chromium.launch(channel="msedge", headless=True)
        context = browser.new_context()
        page = context.new_page()
        page.goto(args.html.resolve().as_uri() + "#codex-controller-metrics")
        page.evaluate("document.getElementById('rate').value = ''")
        for name, data in cases.items():
            page.evaluate("data => iceBoatLab.importData(data)", data)
            page.locator("#auto-run").click()
            samples = []
            while len(samples) < args.max_ticks:
                chunk = page.evaluate(TICK_CHUNK, min(128, args.max_ticks - len(samples)))
                if not chunk:
                    break
                samples.extend(chunk)
                if not chunk[-1]["playing"]:
                    break
            result = summarize(samples, page.evaluate("iceBoatLab.getView()"))
            if args.verify:
                replay = page.evaluate(REPLAY_CHECK, samples)
                assert replay["finalMatches"] and replay["firstMismatch"] is None, f"{name}: serialized replay mismatch: {replay}"
                assert replay["ticks"] == len(samples) and replay["phase"] == 0, f"{name}: sequence timing mismatch: {replay}"
                page.evaluate("data => iceBoatLab.importData(data)", data)
                page.locator("#auto-run").click()
                repeated = []
                while len(repeated) < args.max_ticks:
                    chunk = page.evaluate(TICK_CHUNK, min(128, args.max_ticks - len(repeated)))
                    if not chunk:
                        break
                    repeated.extend(chunk)
                    if not chunk[-1]["playing"]:
                        break
                fields = ("tick", "x", "z", "vx", "vz", "yaw", "omega", "friction", "keys")
                assert len(repeated) == len(samples), f"{name}: repeated tick count changed"
                assert all(all(a[key] == b[key] for key in fields) for a, b in zip(samples, repeated)), f"{name}: repeat changed applied keys or physical state"
                result["verification"] = {"deterministicRepeat": True, "serializedReplay": replay}
                if name.startswith("narrow_straight_"):
                    assert result["finished"] and not result["offIceTicks"], f"{name}: narrow straight did not finish safely"
                    assert result["tickDuty"]["W"] > .98 and result["keyShares"]["S"] == 0, f"{name}: narrow straight acceleration was throttled"
                    min_peak = 3.4 if name.endswith("blue") else 1.85
                    assert result["peakSpeed"] > min_peak, f"{name}: failed to approach physical terminal speed"
            results[name] = result
            print(f"{name}: finish={result['finished']} ticks={result['ticks']} "
                  f"W={result['keyShares']['W']:.1%} S={result['keyShares']['S']:.1%} "
                  f"W-duty={result['tickDuty']['W']:.1%} hull-off={result['offIceTicks']} "
                  f"error={result['maxError']:.3f} yaw={result['totalYawDegrees']:.1f} "
                  f"AD-switches={result['steeringSignSwitches']}", flush=True)
            if args.traces:
                args.traces.mkdir(parents=True, exist_ok=True)
                (args.traces / (name + ".json")).write_text(json.dumps(samples, ensure_ascii=False), encoding="utf-8")
            if args.output:
                args.output.parent.mkdir(parents=True, exist_ok=True)
                args.output.write_text(json.dumps({
                    "html": str(args.html.resolve()), "metrics": results,
                    "aggregate": aggregate(results),
                    "primaryCoursesAggregate": aggregate({name: result for name, result in results.items() if name in COURSES}),
                }, ensure_ascii=False, indent=2), encoding="utf-8")
        browser.close()
    if args.verify:
        assert all(item["finished"] for item in results.values()), "a case stopped before completion"
        if set(COURSES).issubset(results):
            main = aggregate({name: results[name] for name in COURSES})
            assert main["keyShares"]["W"] > .6, "main courses: W is not above 60% of all keys"
            assert main["keyShares"]["S"] < .2, "main courses: S is not below 20% of all keys"
    if args.baseline:
        baseline = json.loads(args.baseline.read_text(encoding="utf-8"))["metrics"]
        common = {name: result for name, result in results.items() if name in baseline}
        before = aggregate({name: baseline[name] for name in common})
        after = aggregate(common)
        assert after["steeringSignSwitches"] < before["steeringSignSwitches"], "A/D switching did not improve"
        assert after["totalYawDegrees"] < before["totalYawDegrees"], "total bow rotation did not improve"
        for name in common:
            assert common[name]["offIceTicks"] <= baseline[name]["offIceTicks"], f"{name}: hull departures increased"
        print(f"comparison: W={after['keyShares']['W']:.1%}, S={after['keyShares']['S']:.1%}, "
              f"A/D switches {before['steeringSignSwitches']} -> {after['steeringSignSwitches']}, "
              f"yaw {before['totalYawDegrees']:.1f} -> {after['totalYawDegrees']:.1f}")
    return results


if __name__ == "__main__":
    run()
