"""Run deterministic controller candidates through the real browser tick loop."""

import argparse
import json
import math
import re
import time
from pathlib import Path

from playwright.sync_api import sync_playwright

from controller_metrics import COURSES
from controller_regression import CASES, narrow_fixture, p


ROOT = Path(__file__).resolve().parent
DEST = ROOT / ".controller-validation"

# This hook is injected into an in-memory page. It executes the production
# subtick loop and reads closure state without serializing the map every tick.
HOOK = r"""
      globalThis.controllerBenchmark = data => {
        loadData(data);
        $('rate').value = '';
        runAuto();
        let ticks = 0, offIceTicks = 0, centerGroundTicks = 0;
        let safeRouteOffIce = 0, maxError = 0, sumError2 = 0;
        let peakSpeed = 0, totalYaw = 0, switches = 0, lastTurn = 0;
        let sRun = 0, maxSRun = 0;
        const counts = {W:0,A:0,S:0,D:0};
        while (playing && ticks < 6000) {
          const before = {...boat}, keys = {...autoKeys};
          for (let unit=0;unit<SUBTICKS_PER_TICK && playing;unit++)
            advanceSubtick(0);
          ticks++;
          for (const key of 'wasd') counts[key.toUpperCase()] += +keys[key];
          sRun = keys.s ? sRun+1 : 0;
          maxSRun = Math.max(maxSRun,sRun);
          const turn = +keys.d-+keys.a;
          if (turn && lastTurn && turn!==lastTurn) switches++;
          if (turn) lastTurn=turn;
          totalYaw += Math.abs(yawDifference(boat.yaw,before.yaw));
          peakSpeed = Math.max(peakSpeed,Math.hypot(boat.vx,boat.vz));
          const at = routeProjection(boat.x,boat.z,autoProgress);
          maxError = Math.max(maxError,at.distance);
          sumError2 += at.distance*at.distance;
          if (!hullOnIce(boat.x,boat.z)) {
            offIceTicks++;
            if (hullOnIce(at.x,at.z)) safeRouteOffIce++;
          }
          centerGroundTicks += +(terrainAt(Math.floor(boat.x),Math.floor(boat.z))==='ground');
        }
        const total = Object.values(counts).reduce((a,b)=>a+b,0);
        const timedOut = autoTicks>=Math.max(250,Math.ceil(routeLength/.2)*8);
        return {ticks,finished:!playing&&!timedOut&&autoProgress>=routeLength-.01,
          progress:autoProgress,length:routeLength,counts,
          wShare:counts.W/total,sShare:counts.S/total,wDuty:counts.W/ticks,
          offIceTicks,safeRouteOffIce,centerGroundTicks,maxError,
          rmsError:Math.sqrt(sumError2/ticks),peakSpeed,totalYaw,switches,maxSRun};
      };
"""


def cases():
    result = {name: json.loads((ROOT / f"{name}.json").read_text(encoding="utf-8"))
              for name in COURSES}
    result.update(CASES)
    for material in ("blue", "packed"):
        data = narrow_fixture([[p(0, 0), p(230, 0), p(470, 0), p(700, 0)]])
        data["curves"][0]["type"] = material
        data["curves"][0]["points"][-1]["x"] += 10
        result[f"narrow_straight_{material}"] = data
    return result


def aggregate(results):
    counts = {key: sum(row["counts"][key] for row in results.values()) for key in "WASD"}
    total = sum(counts.values())
    ticks = sum(row["ticks"] for row in results.values())
    return {
        "ticks": ticks,
        "finished": all(row["finished"] for row in results.values()),
        "wShare": counts["W"] / total if total else 0,
        "sShare": counts["S"] / total if total else 0,
        "wDuty": counts["W"] / ticks if ticks else 0,
        "offIceTicks": sum(row["offIceTicks"] for row in results.values()),
        "safeRouteOffIce": sum(row["safeRouteOffIce"] for row in results.values()),
        "switches": sum(row["switches"] for row in results.values()),
        "totalYaw": sum(row["totalYaw"] for row in results.values()),
    }


def run_candidates(variants, selected=None, label="speed-search"):
    fixtures = cases()
    if selected:
        fixtures = {name: fixtures[name] for name in selected}
    results = {}
    with sync_playwright() as pw:
        browser = pw.chromium.launch(channel="msedge", headless=True)
        page = browser.new_page()
        page_errors = []
        page.on("pageerror", lambda error: page_errors.append(str(error)))
        for name, source in variants.items():
            start = time.monotonic()
            anchor = "      globalThis.iceBoatLab = Object.freeze({"
            assert source.count(anchor) == 1
            content = source.replace(anchor, HOOK + anchor)
            url = (ROOT / "index.html").as_uri() + f"?benchmark={name}"
            page.route("**/index.html?benchmark=*", lambda route: route.fulfill(
                status=200, content_type="text/html", body=content))
            page.goto(url)
            current = {}
            for course, data in fixtures.items():
                current[course] = page.evaluate("data=>controllerBenchmark(data)", data)
            assert not page_errors, page_errors
            summary = aggregate(current)
            primary = aggregate({key: row for key, row in current.items() if key in COURSES})
            results[name] = {"cases": current, "all": summary, "primary": primary}
            print(name, json.dumps(primary), f"seconds={time.monotonic()-start:.1f}", flush=True)
            DEST.mkdir(exist_ok=True)
            (DEST / f"{label}.json").write_text(json.dumps(results, indent=2), encoding="utf-8")
            page.unroute("**/index.html?benchmark=*")
        browser.close()
    return results


def replace(source, old, new):
    assert old in source, old
    return source.replace(old, new)


def replace_path_weight(source, weight):
    """Replace the active path-heading weight without assuming its old value."""
    pattern = r"const pathWeight = [0-9]+(?:\.[0-9]+)?\*\(1-rearTurnWeight\);"
    candidate, count = re.subn(
        pattern,
        f"const pathWeight = {weight}*(1-rearTurnWeight);",
        source,
        count=1,
    )
    assert count == 1, "active pathWeight declaration not found"
    return candidate


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--base", type=Path, default=ROOT / "index.html")
    parser.add_argument("--label", default="speed-search")
    parser.add_argument("--case", action="append")
    parser.add_argument("--emit", type=str, help="Write one named candidate HTML to the workspace")
    parser.add_argument("--sweep", choices=[
        "smoke", "throttle", "yaw", "brake", "feedback", "path", "thrust", "s-key", "s-pulse", "combo",
    ], default="smoke")
    args = parser.parse_args()
    source = args.base.read_text(encoding="utf-8")
    variants = {"current": source}
    if args.sweep == "throttle":
        for gain in (0.25, 0.5, 0.75, 1.0):
            variants[f"positive-{gain}"] = replace(
                source,
                "const duty = useW ? clamp(Math.max(projectedRequest/.04,cumulativeDuty),0,1) : 0;",
                f"const duty = useW ? clamp(Math.max(projectedRequest/.04,cumulativeDuty)"
                f"+{gain}*(1-brakeWeight),0,1) : 0;")
        for weight in (0.0, 0.5, 1.0, 1.7):
            variants[f"path-{weight}"] = replace_path_weight(source, weight)
    elif args.sweep == "yaw":
        for response in (3, 4, 6, 7):
            for dead in (0.6, 1.0, 1.2):
                candidate = replace(source, "Math.abs(yawError)/(5+2*narrowRoom)",
                                    f"Math.abs(yawError)/({response}+2*narrowRoom)")
                variants[f"yaw-{response}-{dead}"] = replace(
                    candidate, "omegaError > .8 ? 1 : omegaError < -.8",
                    f"omegaError > {dead} ? 1 : omegaError < -{dead}")
    elif args.sweep == "brake":
        for authority in (0.95, 1.0, 1.1, 1.2):
            variants[f"authority-{authority}"] = replace(
                source, ".04*.9*(.6+.4*hullClearance)",
                f".04*{authority}*(.6+.4*hullClearance)")
        for reserve in (2, 4, 6):
            candidate = replace(source, "distance-speed*8", f"distance-speed*{reserve}")
            variants[f"reserve-{reserve}"] = candidate
    elif args.sweep == "feedback":
        for damping in (1, 1.5, 2, 2.5, 3.5, 4, 5):
            variants[f"damping-{damping}"] = replace(
                source, "const sideDamping = 3+.5*(1-cutRoom);",
                f"const sideDamping = {damping}+.5*(1-cutRoom);")
        for horizon in (0.5, 0.75, 1.25, 1.5):
            variants[f"horizon-{horizon}"] = replace(
                source, "Math.sqrt(2*Math.min(feedbackWidth,routeHalfWidthAt(p))/.04)",
                f"{horizon}*Math.sqrt(2*Math.min(feedbackWidth,routeHalfWidthAt(p))/.04)")
        for lead in (8, 12, 15, 24, 30):
            variants[f"lead-{lead}"] = replace(source, "const leadTicks = 2*Math.sqrt(90);",
                                              f"const leadTicks = {lead};")
    elif args.sweep == "path":
        for weight in (3.5, 4.5, 6, 8, 12):
            variants[f"path-{weight}"] = replace_path_weight(source, weight)
        for cost in (0.25, 0.5, 0.75, 1.5, 2):
            variants[f"turncost-{cost}"] = replace(
                source, "const turnCost = .04*.04/(Math.PI*Math.PI)",
                f"const turnCost = {cost}*.04*.04/(Math.PI*Math.PI)")
    elif args.sweep == "s-key":
        for penalty in (0.00008, 0.00012, 0.0002, 0.0004):
            variants[f"s-penalty-{penalty}"] = replace(
                source, "reverseError+.00004 < releasedError",
                f"reverseError+{penalty} < releasedError")
        variants["no-s"] = replace(source,
            "const s = !w && !coastBrake && reverseError+.00004 < releasedError;",
            "const s = false;")
    elif args.sweep == "s-pulse":
        for period in (3, 4, 5, 6, 8):
            variants[f"s-period-{period}"] = replace(
                source,
                "const s = !w && !coastBrake && reverseError+.00004 < releasedError;",
                f"const s = !w && !coastBrake && reverseError+.00004 < releasedError"
                f" && state.tick % {period} !== {period - 1};")
    elif args.sweep == "thrust":
        for gain in (0.1, 0.25, 0.5, 1.0):
            variants[f"reserve-thrust-{gain}"] = replace(
                source, "const requestedParallel = targetAlong*(sidePriorityWeight",
                f"const requestedParallel = (targetAlong+{gain}*(.04-targetAlong))*(sidePriorityWeight")
        for duty in (0.25, 0.5, 0.75, 1.0):
            variants[f"coast-w-{duty}"] = replace(
                source,
                "const duty = useW ? clamp(Math.max(projectedRequest/.04,cumulativeDuty),0,1) : 0;",
                f"const duty = clamp(Math.max(projectedRequest/.04,cumulativeDuty),0,1)"
                f"*(useW ? 1 : {duty});")
    elif args.sweep == "combo":
        def combo(name, edits):
            candidate = source
            for old, new in edits:
                candidate = replace(candidate, old, new)
            variants[name] = candidate
        combo("balanced", [
            ("const sideDamping = 3+.5*(1-cutRoom);",
             "const sideDamping = 2+.5*(1-cutRoom);"),
            ("Math.sqrt(2*Math.min(feedbackWidth,routeHalfWidthAt(p))/.04)",
             "1.5*Math.sqrt(2*Math.min(feedbackWidth,routeHalfWidthAt(p))/.04)"),
            ("const pathWeight = 3.5*(1-rearTurnWeight);",
             "const pathWeight = 8*(1-rearTurnWeight);"),
            (".04*.9*(.6+.4*hullClearance)",
             ".04*1.1*(.6+.4*hullClearance)"),
            ("reverseError+.00004 < releasedError",
             "reverseError+.0002 < releasedError"),
        ])
        combo("fast-safe", [
            ("const sideDamping = 3+.5*(1-cutRoom);",
             "const sideDamping = 2+.5*(1-cutRoom);"),
            ("Math.sqrt(2*Math.min(feedbackWidth,routeHalfWidthAt(p))/.04)",
             "1.5*Math.sqrt(2*Math.min(feedbackWidth,routeHalfWidthAt(p))/.04)"),
            ("const pathWeight = 3.5*(1-rearTurnWeight);",
             "const pathWeight = 8*(1-rearTurnWeight);"),
            (".04*.9*(.6+.4*hullClearance)",
             ".04*1.2*(.6+.4*hullClearance)"),
        ])
        combo("w-priority", [
            ("const sideDamping = 3+.5*(1-cutRoom);",
             "const sideDamping = 1.5+.5*(1-cutRoom);"),
            ("Math.sqrt(2*Math.min(feedbackWidth,routeHalfWidthAt(p))/.04)",
             "1.5*Math.sqrt(2*Math.min(feedbackWidth,routeHalfWidthAt(p))/.04)"),
            ("const pathWeight = 3.5*(1-rearTurnWeight);",
             "const pathWeight = 8*(1-rearTurnWeight);"),
            (".04*.9*(.6+.4*hullClearance)",
             ".04*1.0*(.6+.4*hullClearance)"),
            ("reverseError+.00004 < releasedError",
             "reverseError+.0004 < releasedError"),
        ])
        combo("low-s", [
            ("const sideDamping = 3+.5*(1-cutRoom);",
             "const sideDamping = 2+.5*(1-cutRoom);"),
            ("const pathWeight = 3.5*(1-rearTurnWeight);",
             "const pathWeight = 8*(1-rearTurnWeight);"),
            ("reverseError+.00004 < releasedError",
             "reverseError+.0004 < releasedError"),
        ])
    if args.emit:
        if args.emit not in variants:
            raise SystemExit(f"unknown candidate: {args.emit}")
        output = ROOT / f".{args.label}-{args.emit}.html"
        output.write_text(variants[args.emit], encoding="utf-8")
        print(output)
        return
    run_candidates(variants, args.case, args.label)


if __name__ == "__main__":
    main()
