'use strict';
const { test } = require('node:test');
const assert = require('node:assert/strict');
require('./icer-guidance.js');
const { build, decide } = globalThis.IcerGuidance;
// These are fixture actuators, not controller defaults: changing them must change guidance.
const model = { halfWidth: 0.6875, forward: 0.04, reverse: 0.005, bare: 0.005, yawStep: 1 };
const straight = (s) => ({ s, x: 0, z: s, tx: 0, tz: 1, curvature: 0 });
const grip = () => 0.989;
const pose = { x: 0, z: 0, vx: 0, vz: 0, yaw: 0, omega: 0 };
function drive(p, state, proj, m = model) {
  return decide(p, state, proj, m, grip(), () => true, false);
}

test('a straight and its end are not speed limits', () => {
  const profile = build(100, straight, model, grip);
  for (const s of [0, 25, 99.99, 100])
    for (const vz of [0, 0.5, 2.7]) {
      const d = drive(profile, { ...pose, z: s, vz }, straight(s));
      assert.deepEqual(d.keys, { w: true, a: false, s: false, d: false });
    }
});

test('steering counters residual spin at zero heading error; no timed throttle changes', () => {
  const profile = build(100, straight, model, grip);
  const state = { ...pose, z: 20, vz: 0.8, omega: 4 };
  const d = drive(profile, state, straight(20));
  assert.ok(d.keys.a && !d.keys.d);
  assert.deepEqual(d.keys, drive(profile, { ...state, tick: 435 }, straight(20)).keys);
});

test('decisions depend on actuator and geometry scale, not map units or map coordinates', () => {
  const state = { ...pose, x: 0.4, z: 12, vx: 0.1, vz: 0.9, yaw: 12, omega: 1.2 };
  const scale = 3,
    m = {
      ...model,
      halfWidth: model.halfWidth * scale,
      forward: model.forward * scale,
      reverse: model.reverse * scale,
      bare: model.bare * scale,
    };
  const origin = { x: -11, z: 8 };
  const other = (s) => ({ ...straight(s), x: origin.x, z: origin.z + s });
  const d = drive(build(80, straight, model, grip), state, straight(12));
  const b = drive(
    build(80 * scale, other, m, grip),
    {
      ...state,
      x: origin.x + state.x * scale,
      z: origin.z + state.z * scale,
      vx: state.vx * scale,
      vz: state.vz * scale,
    },
    other(12 * scale),
    m
  );
  assert.deepEqual(d.keys, b.keys);
  assert.ok(Math.abs(d.debug.targetYaw - b.debug.targetYaw) < 1e-9);
});

test('a tighter bend and a weaker steering actuator reduce reachable approach speed', () => {
  function bend(radius, m) {
    const at = (s) =>
      s <= 40
        ? straight(s)
        : {
            s,
            x: radius * (Math.cos((s - 40) / radius) - 1),
            z: 40 + radius * Math.sin((s - 40) / radius),
            tx: -Math.sin((s - 40) / radius),
            tz: Math.cos((s - 40) / radius),
            curvature: 1 / radius,
          };
    const p = build(80, at, m, grip);
    return p.limit[Math.round(35 / p.spacing)];
  }
  assert.ok(bend(9, model) < bend(30, model));
  assert.ok(bend(9, { ...model, yawStep: model.yawStep / 2 }) < bend(9, model));
});

test('an unsafe thrust loses to a safe release, and debug capture never changes keys', () => {
  const fence = (a, b) => Math.max(a.z, b.z) <= model.forward / 2;
  const p = build(40, straight, model, grip);
  const plain = decide(p, pose, straight(0), model, grip(), fence, false);
  const observed = decide(p, pose, straight(0), model, grip(), fence, true);
  assert.equal(plain.keys.w, false);
  assert.deepEqual(plain.keys, observed.keys);
  assert.ok(observed.visual.evaluations.some((c) => c.w && !c.safe));
  assert.ok(observed.visual.evaluations.every((c) => Number.isFinite(c.cost)));
  assert.ok(observed.visual.chosen.safe);
});

test('one remaining input tick still gives finite diagnostics and real forward thrust', () => {
  const p = build(0.01, straight, model, grip);
  const d = decide(p, pose, straight(0), model, grip(), () => true, true);
  assert.equal(d.debug.leadTicks, 1);
  assert.equal(d.keys.w, true);
  assert.ok(d.visual.evaluations.every((c) => Number.isFinite(c.cost)));
});

test('the safety gate consults the exact plant once per distinct first key set', () => {
  const p = build(40, straight, model, grip);
  const hits = new Set();
  const end = (keys) => {
    const id = JSON.stringify(keys);
    assert.ok(!hits.has(id));
    hits.add(id);
    // Deliberately put a wall between the forecast and the exact forward endpoint.
    return { x: 0, z: keys.w ? 0.05 : 0 };
  };
  const d = decide(p, pose, straight(0), model, grip(), (a, b) => Math.max(a.z, b.z) < 0.045, true, end);
  assert.equal(d.keys.w, false);
  assert.equal(hits.size, d.visual.evaluations.length);
  assert.ok(d.visual.evaluations.every((c) => c.safe !== c.w));
});

// A one-tick route isolates the terminal term: with bare thrust removed in this
// test actuator, the lateral/tangential trajectories of both released turns coincide.
test('residual yaw has a physical terminal cost even when the thrust paths agree', () => {
  const m = { ...model, bare: 0 };
  const s = { ...pose, omega: 3 * m.yawStep };
  const p = build(m.forward / 2, straight, m, grip);
  const d = decide(p, s, straight(0), m, grip(), () => true, true);
  assert.equal(d.debug.leadTicks, 1);
  const cost = turn => d.visual.evaluations.find(c => c.turn === turn && !c.w && !c.s).cost;
  const stoppedArc = rate => m.halfWidth * (rate * Math.PI / 180) ** 2 / (2 * m.yawStep * Math.PI / 180);
  const expected = stoppedArc(s.omega + m.yawStep) ** 2 - stoppedArc(s.omega - m.yawStep) ** 2;
  assert.ok(Math.abs(cost(1) - cost(-1) - expected) < Number.EPSILON);
});
