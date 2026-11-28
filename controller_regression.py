"""Deterministic browser checks for the single-file boat controller."""

import json
import sys
from pathlib import Path

from playwright.sync_api import sync_playwright


HTML = Path(sys.argv[sys.argv.index("--html") + 1]).resolve() if "--html" in sys.argv else Path(__file__).with_name("index.html")
TEST_URL = HTML.as_uri() + "#codex-controller-regression"


def fixture(points, bounds):
    x0, x1, z0, z1 = bounds
    return {
        "version": 3,
        "subtickResolution": 0.2,
        "subtickPhase": 0,
        "sequenceStartPhase": 0,
        "tiles": [
            {"x": x, "z": z, "type": "blue"}
            for x in range(x0, x1 + 1)
            for z in range(z0, z1 + 1)
        ],
        "curves": [],
        "routes": [{"points": curve} for curve in points],
        "spawn": {"x": points[0][0]["x"], "z": points[0][0]["z"], "yaw": 0},
        "sequence": [],
    }


def p(x, z):
    return {"x": x, "z": z}


def narrow_fixture(points):
    result = fixture(points, (0, -1, 0, -1))
    result["curves"] = [{"points": curve, "width": 3, "type": "blue"} for curve in points]
    return result


def strip_fixture(points, width=16):
    result = fixture(points, (0, -1, 0, -1))
    result["curves"] = [{"points": curve, "width": width, "type": "blue"} for curve in points]
    return result


CASES = {
    "straight": fixture([[p(0, 0), p(20, 0), p(40, 0), p(60, 0)]], (-5, 65, -8, 8)),
    "long_straight": strip_fixture([[p(0, 0), p(230, 0), p(470, 0), p(700, 0)]]),
    "fast_entry": strip_fixture([
        [p(0, 0), p(167, 0), p(333, 0), p(500, 0)],
        [p(500, 0), p(555.228, 0), p(600, 44.772), p(600, 100)],
    ]),
    "tight_fast_entry": strip_fixture([
        [p(0, 0), p(67, 0), p(133, 0), p(200, 0)],
        [p(200, 0), p(220, 0), p(240, 20), p(240, 40)],
        [p(240, 40), p(240, 60), p(240, 80), p(240, 100)],
    ], width=8),
    "quarter": fixture([[p(0, 0), p(0, 5.522), p(4.478, 10), p(10, 10)]], (-8, 18, -8, 18)),
    "s_bend": fixture([
        [p(0, 0), p(0, 10), p(5, 15), p(15, 15)],
        [p(15, 15), p(25, 15), p(30, 20), p(30, 30)],
    ], (-8, 38, -8, 38)),
    "narrow_quarter": narrow_fixture([[p(0, 0), p(0, 5.522), p(4.478, 10), p(10, 10)]]),
    "narrow_s": narrow_fixture([
        [p(0, 0), p(0, 10), p(5, 15), p(15, 15)],
        [p(15, 15), p(25, 15), p(30, 20), p(30, 30)],
    ]),
    "narrow_u": narrow_fixture([
        [p(0, 0), p(0, 11), p(9, 20), p(20, 20)],
        [p(20, 20), p(31, 20), p(40, 11), p(40, 0)],
    ]),
    "wide_u_cut": strip_fixture([
        [p(0, -50), p(0, -35), p(0, -15), p(0, 0)],
        [p(0, 0), p(0, 14), p(5, 20), p(15, 20)],
        [p(15, 20), p(25, 20), p(30, 14), p(30, 0)],
        [p(30, 0), p(30, -15), p(30, -30), p(30, -50)],
    ], width=12),
}


def run():
    with sync_playwright() as pw:
        headless = "--headless" in sys.argv
        browser = pw.chromium.launch(channel="msedge", headless=True) if headless else pw.chromium.connect_over_cdp("http://127.0.0.1:9222")
        context = browser.new_context() if headless else browser.contexts[0]
        page = next((tab for tab in context.pages if tab.url == TEST_URL), None) or context.new_page()
        page.goto(TEST_URL)
        page.reload()
        # Keep rendering visible while scripted ticks are the only physics clock.
        page.evaluate("document.getElementById('rate').value = ''")
        failures = []
        chosen = sys.argv[sys.argv.index("--case") + 1] if "--case" in sys.argv else None
        for name, data in CASES.items():
            if chosen and name != chosen:
                continue
            page.evaluate("data => iceBoatLab.importData(data)", data)
            if name == "quarter":
                page.bring_to_front()
                # Start and sample in one JS turn, before RAF can consume the ease.
                # At fixed physics time only the visible arc position may advance.
                page.evaluate("""async () => {
                  document.getElementById('auto-run').click();
                  const lab=iceBoatLab, boat=lab.getState(), initial=lab.getView().route;
                  const goal=initial.p.s, start=initial.displayP.s, fixed=JSON.stringify(boat);
                  if (!(goal>0 && start<goal)) throw Error('quarter: missing forward ease');
                  let last=start;
                  const deadline=performance.now()+1500;
                  for (;;) {
                    const r=lab.getView().route, d=r.displayP;
                    if (JSON.stringify(lab.getState())!==fixed || r.p.s!==goal ||
                        (initial.solverP && JSON.stringify(initial.solverP)!==JSON.stringify(r.solverP))) throw Error('render changed decision/physics');
                    if (![d.x,d.z,d.s].every(Number.isFinite) || d.s<last-1e-9 || d.s>goal+1e-9) throw Error('invalid eased arc');
                    const q=lab.sampleRoute(d.s);
                    if (Math.hypot(q.x-d.x,q.z-d.z)>1e-7) throw Error('eased marker left its arc');
                    if (typeof lab.safeChord==='function') {
                      const safe=lab.safeChord(boat,d);
                      if (!safe || ('displayChordSafe' in r && safe!==r.displayChordSafe)) throw Error('unsafe quarter display frame');
                    }
                    if (d.s>start && d.s<goal) return;
                    if (performance.now()>=deadline || d.s===goal) throw Error('no interior animation frame');
                    last=d.s; await new Promise((resolve,reject)=>{const timer=setTimeout(()=>reject(Error('RAF timeout')),1500);
                      requestAnimationFrame(()=>{clearTimeout(timer);resolve();});});
                  }
                }""")
            else:
                page.locator("#auto-run").click()
            result = page.evaluate("""name => {
              const samples = [];
              let w = 0, a = 0, s = 0, d = 0, sRun = 0, maxSRun = 0, peakSpeed = 0, peakOmega = 0, offIceTicks = 0, centerGroundTicks = 0, minFriction = 1, bendEntrySpeed = null;
              const brakeCase = name === 'fast_entry' || name === 'tight_fast_entry';
              const entryS = name === 'tight_fast_entry' ? 200 : 500;
              let approachPeak = 0, lastPhysicalS = 0, keySteps = 0, keyStepMismatches = 0, maxImpulseResidual = 0;
              let squaredCross = 0, maxCross = 0, hullOff = 0, crossTicks = 0;
              let turningW = 0, turningSideImpulse = 0;
              let targetRegressions = 0, unsafeOldRetreats = 0, unsafeReport = 0, chordClaimErrors = 0;
              let lastTarget = iceBoatLab.getView().route.p;
              for (let i = 0; i < 700; i++) {
                const before = iceBoatLab.getView();
                if (!before.playing) break;
                const oldState = iceBoatLab.getState();
                const state = iceBoatLab.autoTick();
                const current = iceBoatLab.getView(), route = current.route, target = route.p;
                const retreat = target.s+1e-9 < lastTarget.s;
                if (retreat) targetRegressions++;
                if (current.playing && typeof iceBoatLab.safeChord === 'function') {
                  const actual = iceBoatLab.safeChord(state,target);
                  if (route.targetChordSafe !== actual || (route.targetHeld && !actual)) chordClaimErrors++;
                  const d=route.displayP;
                  if (![d?.x,d?.z,d?.s].every(Number.isFinite) || d.s < -1e-8 || d.s > route.length+1e-8 || d.s > target.s+1e-8) throw Error('displayP arc range');
                  const visible=iceBoatLab.safeChord(state,d);
                  if ('displayChordSafe' in route && visible!==route.displayChordSafe) chordClaimErrors++;
                  if (!visible && iceBoatLab.hullOnIce(state.x,state.z) && (actual || iceBoatLab.safeChord(state,route.projection))) unsafeReport++;
                  if (!actual && iceBoatLab.hullOnIce(state.x,state.z) && iceBoatLab.safeChord(state,route.projection)) unsafeReport++;
                  if (retreat) {
                    const oldSafe = iceBoatLab.safeChord(state,lastTarget);
                    if (!oldSafe) unsafeOldRetreats++;
                    if (route.safeRetreat && (oldSafe || route.lastSafeRetreat?.newChordSafe !== actual)) chordClaimErrors++;
                  }
                }
                lastTarget = target;
                const keys = iceBoatLab.exportData().sequence.at(-1);
                w += Number(keys?.w); a += Number(keys?.a); s += Number(keys?.s); d += Number(keys?.d);
                sRun = keys?.s ? sRun + 1 : 0;
                maxSRun = Math.max(maxSRun, sRun);
                if (keys?.w && (keys?.a || keys?.d) && Math.abs(before.route.debug.yawError) > 8) {
                  const normalX = -before.route.projection.tz;
                  const normalZ = before.route.projection.tx;
                  const friction = IceBoatPhysics26_2.frictionAt(oldState.x,oldState.z,iceBoatLab.terrainAt);
                  const sideImpulse = ((state.vx-oldState.vx*friction)*normalX
                    +(state.vz-oldState.vz*friction)*normalZ)*Math.sign(before.route.debug.steeringSide);
                  if (sideImpulse > 0) { turningW++; turningSideImpulse += sideImpulse; }
                }
                peakSpeed = Math.max(peakSpeed, Math.hypot(state.vx,state.vz));
                peakOmega = Math.max(peakOmega, Math.abs(state.omega));
                minFriction = Math.min(minFriction, state.friction);
                if (name === 'wide_u_cut' || brakeCase) {
                  const foot = iceBoatLab.projectRoute(state.x, state.z);
                  const cross = (state.x-foot.x)*(-foot.tz) + (state.z-foot.z)*foot.tx;
                  if (!Number.isFinite(cross) || !Number.isFinite(foot.s)) throw Error('nonfinite physical projection');
                  squaredCross += cross*cross; maxCross = Math.max(maxCross, Math.abs(cross)); crossTicks++;
                  hullOff += Number(!iceBoatLab.hullOnIce(state.x,state.z));
                  const speed = Math.hypot(state.vx,state.vz);
                  if (brakeCase && foot.s < entryS && bendEntrySpeed === null) approachPeak = Math.max(approachPeak,speed);
                  if (brakeCase && lastPhysicalS < entryS && foot.s >= entryS && bendEntrySpeed === null) bendEntrySpeed = speed;
                  lastPhysicalS = foot.s;
                  if (brakeCase) {
                    if (!keys || !['w','a','s','d'].every(k=>typeof keys[k] === 'boolean')) throw Error('missing applied keys');
                    const predicted = IceBoatPhysics26_2.step(oldState,keys,iceBoatLab.terrainAt);
                    const matches = ['tick','x','z','vx','vz','yaw','omega','friction'].every(k=>Number.isFinite(state[k]) && predicted[k] === state[k]);
                    keySteps++; keyStepMismatches += Number(!matches);
                    const f = Math.fround, angle = f(state.yaw*f(Math.PI/180));
                    let thrust = keys.a !== keys.d && !keys.w && !keys.s ? f(.005) : 0;
                    if (keys.w) thrust = f(thrust + f(.04));
                    if (keys.s) thrust = f(thrust - f(.005));
                    const residual = Math.hypot(state.vx-oldState.vx*state.friction-IceBoatPhysics26_2.mcSin(-angle)*thrust,
                      state.vz-oldState.vz*state.friction-IceBoatPhysics26_2.mcCos(angle)*thrust);
                    if (!Number.isFinite(residual)) throw Error('nonfinite applied-key impulse');
                    maxImpulseResidual = Math.max(maxImpulseResidual,residual);
                  }
                }
                offIceTicks += Number(state.friction < .98);
                centerGroundTicks += Number(iceBoatLab.terrainAt(Math.floor(state.x),Math.floor(state.z)) === 'ground');
                if (i % 2 === 0 || !iceBoatLab.getView().playing) {
                  const view = iceBoatLab.getView();
                  const p = view.route.projection;
                  const fx = state.x + state.vx*10, fz = state.z + state.vz*10;
                  const fp = iceBoatLab.projectRoute(fx,fz);
                  samples.push({tick: state.tick, x: +state.x.toFixed(2), z: +state.z.toFixed(2), speed: +Math.hypot(state.vx,state.vz).toFixed(2), friction: +state.friction.toFixed(3), yaw: +state.yaw.toFixed(1), omega: +state.omega.toFixed(1), error: +p?.distance.toFixed(2), side: +((state.x-p.x)*(-p.tz)+(state.z-p.z)*p.tx).toFixed(2), sideSpeed: +(state.vx*(-p.tz)+state.vz*p.tx).toFixed(2), progress: +view.route.progress.toFixed(2), curvature: +p?.curvature.toFixed(3), duty: +view.route.demand.toFixed(2), lookahead: +view.route.debug.lookahead?.toFixed(2), brakeWeight: +view.route.debug.brakeWeight?.toFixed(2), keys: [keys?.w?'W':'',keys?.a?'A':'',keys?.s?'S':'',keys?.d?'D':''].join(''), targetYaw: +view.route.debug.targetYaw?.toFixed(1), targetAlong: +view.route.debug.targetAlong?.toFixed(3), steeringSide: +view.route.debug.steeringSide?.toFixed(3), useW: view.route.debug.useW, brakeError: +view.route.debug.brakeError?.toFixed(1)});
                }
              }
              const state = iceBoatLab.getState(), view = iceBoatLab.getView();
              return {ticks: state.tick, playing: view.playing, maxError: view.route.maxError, targetRegressions, unsafeOldRetreats, unsafeReport, chordClaimErrors,
                progress: view.route.progress, length: view.route.length, peakSpeed, peakOmega,
                w, a, s, d, maxSRun, turningW, turningSideImpulse,
                offIceTicks, centerGroundTicks, minFriction, bendEntrySpeed, approachPeak, keySteps, keyStepMismatches, maxImpulseResidual,
                crossTicks, maxCross, rmsCross: crossTicks ? Math.sqrt(squaredCross/crossTicks) : null, hullOff, samples, final: state};
            }""", name)
            summary = {key: val for key, val in result.items() if key not in ("samples", "final")}
            print(name, json.dumps(summary, ensure_ascii=False))
            if "--verbose" in sys.argv:
                for sample in result["samples"]:
                    print("  ", json.dumps(sample, ensure_ascii=False))
            if "--worst" in sys.argv:
                for sample in sorted(result["samples"], key=lambda item: item["error"], reverse=True)[:8]:
                    print("  ", json.dumps(sample, ensure_ascii=False))
            if result["playing"] or result["progress"] < result["length"] - .01:
                failures.append(f"{name}: did not finish")
            if result["unsafeReport"] or result["chordClaimErrors"]:
                failures.append(f"{name}: unsafe displayed chord with viable fallback={result['unsafeReport']}, false safety claims={result['chordClaimErrors']}")
            if name == "straight" and result["peakSpeed"] <= 1.75:
                failures.append(f"{name}: failed to hold W")
            if name == "quarter" and (result["turningW"] < 3 or result["turningSideImpulse"] <= .03):
                failures.append(f"{name}: W did not build lateral impulse before reaching the target yaw")
            if name == "long_straight" and (result["peakSpeed"] <= 3.4 or result["w"] < result["ticks"] - 2):
                failures.append(f"{name}: did not accelerate freely")
            if name == "fast_entry" and (result["peakSpeed"] <= 2.5 or result["maxCross"] > .5 or result["centerGroundTicks"]):
                failures.append(f"{name}: braking or bend tracking failed")
            if name in ("fast_entry", "tight_fast_entry"):
                # These fixtures have nominal quarter-turn radii of 100 and 40 blocks.
                # S is bow-relative: count no keys by quota, check the measured motion.
                speed_cap = (.04 * (100 if name == "fast_entry" else 40)) ** .5
                entry = result["bendEntrySpeed"]
                print(f"{name}: turn-in={entry}, steady-turn reference={speed_cap:.4f}, historical fast-entry preference=1.8 (not limits)")
                if (entry is None or not (entry < result["approachPeak"])
                        or result["keySteps"] != result["ticks"] or result["keyStepMismatches"]
                        or result["maxImpulseResidual"] > 1e-10 or result["hullOff"]):
                    failures.append(f"{name}: entry={entry}, approach={result['approachPeak']}, steady={speed_cap}, "
                                    f"step mismatches={result['keyStepMismatches']}, impulse residual={result['maxImpulseResidual']}, hull off={result['hullOff']}")
            if name == "tight_fast_entry" and (result["maxError"] >= 3.1 or result["centerGroundTicks"]):
                failures.append(f"{name}: overshot the outside of the bend")
            # The broad ice box permits the requested inside cut; keep the
            # hull on blue ice while bounding its distance from the route.
            if name == "s_bend" and (result["maxError"] >= 1.5 or result["offIceTicks"]):
                failures.append(f"{name}: maxError {result['maxError']:.3f}, offIce {result['offIceTicks']}")
            if name.startswith("narrow_") and (result["maxError"] >= .7 or result["centerGroundTicks"]):
                failures.append(f"{name}: maxError {result['maxError']:.3f}, ground {result['centerGroundTicks']}")
            if name == "wide_u_cut":
                apex = min((sample for sample in result["samples"] if sample["z"] > 10),
                           key=lambda sample: abs(sample["x"] - 15), default=None)
                if apex:
                    print(f"{name}: historical apex_z={apex['z']:.2f}, apex_speed={apex['speed']:.2f}")
                # Peak lateral offset <= one hull width; RMS <= one hull radius.
                if (result["crossTicks"] != result["ticks"] or not result["crossTicks"]
                        or not (result["maxCross"] <= 1.375 and result["rmsCross"] <= .6875)
                        or result["hullOff"] or result["centerGroundTicks"]):
                    failures.append(f"{name}: centerline peak={result['maxCross']}, RMS={result['rmsCross']}, hull off={result['hullOff']}")
        page.evaluate("document.getElementById('rate').value = '1'")
        assert not failures, "; ".join(failures)


if __name__ == "__main__":
    run()
