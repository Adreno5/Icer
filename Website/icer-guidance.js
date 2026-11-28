/* Icer horizontal guidance. All lengths are blocks, angles in the API are degrees,
 * time is the game's input tick. The caller owns geometry, contact and actuators. */
(() => {
  'use strict';
  const deg = 180 / Math.PI;
  const clamp = (v, low, high) => Math.min(high, Math.max(low, v));
  const angleOf = (x, z) => Math.atan2(-x, z) * deg;
  const difference = (a, b) => Math.atan2(Math.sin((a - b) / deg), Math.cos((a - b) / deg)) * deg;

  // Work backwards in arc length: v_in² = v_out² + 2 a ds. Budget lateral
  // acceleration first. The remaining W component can point against the velocity
  // after the bow turns. Passive drag contributes to deceleration once.
  function build(length, at, model, frictionAt) {
    const count = Math.max(1, Math.ceil(length / model.halfWidth));
    const spacing = length / count;
    const k = new Float64Array(count + 1),
      f = new Float64Array(count + 1),
      limit = new Float64Array(count + 1);
    for (let i = 0; i <= count; ++i) {
      const p = at(i * spacing);
      k[i] = p.curvature;
      f[i] = frictionAt(p.x, p.z);
      limit[i] = k[i] === 0 ? Infinity : model.forward / Math.abs(k[i]);
    }
    // A change of signed curvature changes the required slip thrust. While the
    // bow slews from the old lateral component to its new normal, only its
    // projected W impulse is available. Integrate that fraction over the
    // actuator's rest-to-rest yaw manoeuvre; steady bends retain all of W.
    for (let i = 1; i <= count; ++i) {
      if (!k[i] || k[i - 1] / k[i] >= 1) continue;
      const previous = (k[i - 1] + (i > 1 ? k[i - 2] : k[i - 1])) / 2;
      const from = Math.asin(clamp(previous / k[i], -1, 1)),
        angle = Math.PI / 2 - from;
      if (!angle) continue;
      const steps = Math.ceil(2 * Math.sqrt((angle * deg) / model.yawStep));
      let total = 0;
      for (let t = 0; t < steps; ++t) {
        const u = t / steps;
        const phase = u < 1 / 2 ? 2 * u * u : 1 - 2 * (1 - u) ** 2;
        total += Math.max(0, Math.sin(from + phase * angle));
      }
      limit[i] *= total / steps;
    }
    let toConstraint = 0;
    for (let i = count - 1; i >= 0; --i) {
      const v2 = limit[i + 1];
      if (!Number.isFinite(v2)) continue;
      const side = Math.min(model.forward, Math.abs(k[i + 1]) * v2);
      const budget = Math.sqrt((model.forward - side) * (model.forward + side));
      // At a binding lateral limit W points normal to the line. Its backwards
      // component builds only as fast as the bow can rotate away from that normal.
      const phase = Math.min(Math.PI / 2, ((model.yawStep / deg) * toConstraint ** 2) / 2);
      const brake = Math.min(budget, Math.max(model.reverse, model.forward * Math.sin(phase)));
      const drag = (1 - f[i]) * Math.sqrt(v2);
      const bound = v2 + 2 * spacing * (brake + drag);
      if (limit[i] < bound) toConstraint = 0;
      else toConstraint += (2 * spacing) / (Math.sqrt(v2) + Math.sqrt(bound));
      limit[i] = Math.min(limit[i], bound);
    }
    return { length, at, count, spacing, k, f, limit, room: new Array(count + 1) };
  }

  function sample(profile, values, s) {
    const u = profile.spacing ? clamp(s / profile.spacing, 0, profile.count) : 0;
    const i = Math.floor(u),
      j = Math.min(i + 1, profile.count),
      t = u - i;
    if (t === 0 || values[i] === values[j]) return values[i];
    if (!Number.isFinite(values[i]) || !Number.isFinite(values[j])) return Infinity;
    return values[i] + (values[j] - values[i]) * t;
  }

  // Measure only the tracking tube within one radius on either side. Geometry is
  // cached per route/profile revision; material names and stroke widths never enter.
  function roomAt(profile, s, m, safeChord) {
    const i = profile.spacing ? clamp(Math.round(s / profile.spacing), 0, profile.count) : 0;
    if (profile.room[i]) return profile.room[i];
    const p = profile.at(i * profile.spacing),
      h = m.halfWidth;
    const margins = [h, h];
    if (safeChord(p, p))
      for (const [j, sign] of [-1, 1].entries()) {
        const reaches = (d) => safeChord(p, { x: p.x - sign * p.tz * d, z: p.z + sign * p.tx * d });
        if (reaches(h)) continue;
        let low = 0,
          high = h;
        // At a one-tick resolution the smallest nonzero impulse is also a displacement.
        const resolution = Math.min(...[m.forward, m.reverse, m.bare].filter((v) => v > 0));
        while (high - low > resolution) {
          const mid = (low + high) / 2;
          if (reaches(mid)) low = mid;
          else high = mid;
        }
        margins[j] = low;
      }
    return (profile.room[i] = { radius: (margins[0] + margins[1]) / 2, offset: (margins[1] - margins[0]) / 2 });
  }
  // A forward reachable reference. Free drift is propagated separately: each
  // candidate only has to explain the displacement left over after damping.
  function reference(profile, state, foot, m, retention, n, safeChord) {
    const frames = [];
    let s = foot.s,
      v = Math.max(0, state.vx * foot.tx + state.vz * foot.tz);
    let px = state.x,
      pz = state.z,
      vx = state.vx,
      vz = state.vz,
      sweep = 0,
      p = foot;
    for (let i = 0; i < n; ++i) {
      const f = i ? sample(profile, profile.f, s) : retention;
      if (i) {
        v *= f;
        vx *= f;
        vz *= f;
      }
      const side = Math.min(
        m.forward,
        (s >= profile.length ? 0 : Math.abs(sample(profile, profile.k, s))) * v * v
      );
      const full = v + Math.sqrt((m.forward - side) * (m.forward + side));
      v = s + full > profile.length ? full : Math.min(full, Math.sqrt(sample(profile, profile.limit, s + full)));
      s += v;
      p = profile.at(Math.min(s, profile.length));
      const beyond = Math.max(0, s - profile.length); // The finish plane does not specify a stop.
      px += vx;
      pz += vz;
      const tailX = beyond * p.tx,
        tailZ = beyond * p.tz;
      let rx = p.x - px + tailX,
        rz = p.z - pz + tailZ;
      const maxRate = m.yawStep / (1 - f);
      const rate = beyond ? 0 : clamp(v * p.curvature * deg, -maxRate, maxRate);
      sweep += Math.abs(rate / deg);
      const tube = roomAt(profile, s, m, safeChord);
      const room = tube.radius - Math.abs(tube.offset);
      rx -= p.tz * tube.offset;
      rz += p.tx * tube.offset;
      const normalWeight = (m.halfWidth ** 2 + m.forward ** 2) / (room ** 2 + m.forward ** 2);
      frames.push({
        tx: p.tx,
        tz: p.tz,
        f,
        v,
        rate,
        rx,
        rz,
        desiredT: v - vx * p.tx - vz * p.tz,
        desiredN: vx * p.tz - vz * p.tx,
        normalWeight,
      });
      if (s >= profile.length) break;
    }
    const turn = Math.sin(Math.min(Math.PI / 2, sweep));
    for (const r of frames) {
      const freeCross = r.rz * r.tx - r.rx * r.tz;
      // Normal error is measured in hull radii. Allow timing slack in the
      // tangent direction in proportion to the predicted lateral excursion.
      const excursion = Math.hypot(freeCross, ((r.v * frames.length) / 2) * turn);
      r.weight = m.halfWidth ** 2 / (m.halfWidth ** 2 + excursion ** 2);
    }
    return { frames, p };
  }

  // A 2-variable box-constrained least-squares minimum is either the
  // interior stationary point or a minimum on one of the four box edges.
  function fitBox(h11, h12, h22, b1, b2, lo, hi, out) {
    if (!h11 || !h22) {
      out[0] = h11 ? clamp(b1 / h11, lo, hi) : 0;
      out[1] = h22 ? clamp(b2 / h22, lo, hi) : 0;
      return;
    }
    const det = h11 * h22 - h12 * h12;
    if (det > Number.EPSILON * h11 * h22) {
      const a = (b1 * h22 - b2 * h12) / det,
        b = (b2 * h11 - b1 * h12) / det;
      if (lo <= a && a <= hi && lo <= b && b <= hi) {
        out[0] = a;
        out[1] = b;
        return;
      }
    }
    let best = Infinity;
    function edge(a, b) {
      const cost = a * (h11 * a - 2 * b1) + b * (h22 * b - 2 * b2 + 2 * h12 * a);
      if (cost < best) {
        best = cost;
        out[0] = a;
        out[1] = b;
      }
    }
    for (const bound of [lo, hi]) {
      edge(bound, h22 ? clamp((b2 - h12 * bound) / h22, lo, hi) : 0);
      edge(h11 ? clamp((b1 - h12 * bound) / h11, lo, hi) : 0, bound);
    }
  }

  function decide(profile, state, foot, m, retention, safeChord, capture = false, firstStep = null) {
    // Time to slew through a half turn under a bang and equal counter-bang.
    // Thrust has three phases: real input, early hold, late hold. A short route may end before all three.
    const horizon = Math.ceil(2 * Math.sqrt((Math.PI * deg) / m.yawStep));
    const { frames, p } = reference(profile, state, foot, m, retention, horizon, safeChord);
    const n = frames.length,
      split = Math.ceil(n / 2);
    const supported = safeChord(state, state);
    const safety = new Map(),
      byKey = capture ? new Map() : null;
    const vx = new Float64Array(3),
      vz = new Float64Array(3),
      x = new Float64Array(3),
      z = new Float64Array(3);
    const norm = new Float64Array(3),
      tang = new Float64Array(3),
      b = new Float64Array(3);
    const vt = new Float64Array(3),
      vn = new Float64Array(3);
    const fit = new Float64Array(2);
    let best;
    // Enumerate every integer duration, starting with neutral. For the same
    // yaw history, positions are affine in the three thrust amplitudes, so no
    // combinations of future key strings or arbitrary cost multipliers are needed.
    for (let index = 0; index <= 2 * n; ++index) {
      const bank = (index % 2 ? -1 : 1) * Math.ceil(index / 2),
        count = Math.abs(bank);
      let yaw = state.yaw,
        omega = state.omega,
        turn,
        nextYaw,
        nextOmega,
        hx0,
        hz0,
        targetYaw,
        lastYaw;
      let h00 = 0,
        h01 = 0,
        h02 = 0,
        h11 = 0,
        h12 = 0,
        h22 = 0,
        constant = 0;
      vx.fill(0);
      vz.fill(0);
      x.fill(0);
      z.fill(0);
      b.fill(0);
      const bankEnd = Math.min(count, n - 1);
      for (let i = 0; i < n; ++i) {
        const r = frames[i];
        if (i) omega *= r.f;
        const rateError = (r.rate - omega) / m.yawStep;
        const steer =
          i < count
            ? Math.sign(bank)
            : Math.sign(rateError) * Math.min(1, Math.floor(Math.abs(rateError) + 1 / 2));
        omega += steer * m.yawStep;
        yaw += omega;
        const hx = -Math.sin(yaw / deg),
          hz = Math.cos(yaw / deg);
        if (!i) {
          turn = steer;
          nextOmega = omega;
          nextYaw = yaw;
          hx0 = hx;
          hz0 = hz;
        }
        if (i === bankEnd) targetYaw = yaw;
        lastYaw = yaw;
        const active = !i ? 0 : i < split ? 1 : 2;
        // Penalize the one-tick velocity error as well as position: a stopped boat beside a returning curve is not tracking it.
        const rt = r.rx * r.tx + r.rz * r.tz,
          rn = (r.rz * r.tx - r.rx * r.tz) * Math.sqrt(r.normalWeight);
        for (let j = 0; j < 3; ++j) {
          vx[j] = vx[j] * r.f + (j === active ? hx : 0);
          vz[j] = vz[j] * r.f + (j === active ? hz : 0);
          x[j] += vx[j];
          z[j] += vz[j];
          norm[j] = (z[j] * r.tx - x[j] * r.tz) * Math.sqrt(r.normalWeight);
          tang[j] = x[j] * r.tx + z[j] * r.tz;
          vt[j] = vx[j] * r.tx + vz[j] * r.tz;
          vn[j] = vz[j] * r.tx - vx[j] * r.tz;
          b[j] += norm[j] * rn + r.weight * tang[j] * rt + (vn[j] * r.desiredN + r.weight * vt[j] * r.desiredT);
        }
        const w = r.weight;
        h00 += norm[0] ** 2 + w * tang[0] ** 2;
        h11 += norm[1] ** 2 + w * tang[1] ** 2;
        h22 += norm[2] ** 2 + w * tang[2] ** 2;
        h01 += norm[0] * norm[1] + w * tang[0] * tang[1];
        h02 += norm[0] * norm[2] + w * tang[0] * tang[2];
        h12 += norm[1] * norm[2] + w * tang[1] * tang[2];
        constant += rn * rn + w * rt * rt;
        h00 += vn[0] ** 2 + w * vt[0] ** 2;
        h11 += vn[1] ** 2 + w * vt[1] ** 2;
        h22 += vn[2] ** 2 + w * vt[2] ** 2;
        h01 += vn[0] * vn[1] + w * vt[0] * vt[1];
        h02 += vn[0] * vn[2] + w * vt[0] * vt[2];
        h12 += vn[1] * vn[2] + w * vt[1] * vt[2];
        constant += r.desiredN * r.desiredN + w * r.desiredT * r.desiredT;
        // The last optimised tick is not the end of steering inertia. In the undamped
        // actuator model, arresting a relative yaw rate takes omega^2/(2*alpha)
        // degrees; convert that remaining turn to hull-edge travel before squaring.
        if (i === n - 1) {
          const residual = omega - r.rate;
          const spinArc = m.halfWidth * residual ** 2 / (2 * m.yawStep * deg);
          constant += spinArc ** 2;
        }
      }
      const impulses = [turn ? m.bare : 0, m.forward, -m.reverse];
      for (let key = 0; key < impulses.length; ++key) {
        const a0 = impulses[key],
          b1 = b[1] - h01 * a0,
          b2 = b[2] - h02 * a0;
        fitBox(h11, h12, h22, b1, b2, -m.reverse, m.forward, fit);
        const [a1, a2] = fit;
        const cost = Math.max(
          0,
          constant +
            a0 * (a0 * h00 - 2 * b[0]) +
            a1 * (a1 * h11 - 2 * b1) +
            a2 * (a2 * h22 - 2 * b2 + 2 * h12 * a1)
        );
        const keyId = (turn + 1) * impulses.length + key;
        if (!safety.has(keyId)) {
          // The adapter can provide the exact float32/LUT tick for the imminent
          // hull sweep. Forecast arithmetic never substitutes for the executed tick.
          const next = firstStep
            ? firstStep({ w: key === 1, a: turn < 0, s: key === 2, d: turn > 0 })
            : { x: state.x + state.vx + a0 * hx0, z: state.z + state.vz + a0 * hz0 };
          safety.set(keyId, safeChord(supported ? state : next, next));
        }
        const safe = safety.get(keyId);
        const w = key === 1,
          reverse = key === 2;
        if (byKey && (!byKey.has(keyId) || cost < byKey.get(keyId).cost))
          byKey.set(keyId, {
            w,
            s: reverse,
            turn,
            parallel: a0 * (hx0 * foot.tx + hz0 * foot.tz),
            cost,
            safe,
          });
        if (!best || (safe !== best.safe ? safe : cost < best.cost))
          best = { safe, cost, w, s: reverse, turn, a0, a1, a2, nextYaw, nextOmega, targetYaw, lastYaw, bank };
      }
    }
    // Draw a hull-safe chord to a point on the *same* route, not a shortcut
    // goal. Refinement stops at one hull radius, the profile's spatial resolution.
    let preview = p;
    if (!safeChord(state, p)) {
      let low = foot.s,
        high = p.s;
      while (high - low > m.halfWidth) {
        const middle = (low + high) / 2;
        if (safeChord(state, profile.at(middle))) low = middle;
        else high = middle;
      }
      preview = profile.at(low);
    }
    const keys = { w: best.w, a: best.turn < 0, s: best.s, d: best.turn > 0 };
    const hx = -Math.sin(best.targetYaw / deg),
      hz = Math.cos(best.targetYaw / deg);
    const steeringSide = best.a1 * (foot.tx * hz - foot.tz * hx),
      requestedParallel = best.a1 * (foot.tx * hx + foot.tz * hz);
    const duty =
      (Number(best.w) +
        (split - 1) * clamp(best.a1 / m.forward, 0, 1) +
        (n - split) * clamp(best.a2 / m.forward, 0, 1)) /
      n;
    const debug = {
      targetYaw: best.targetYaw,
      yawError: difference(best.targetYaw, state.yaw),
      brakeError: difference(best.targetYaw, best.lastYaw),
      referenceOmega: frames[0].rate,
      steeringSide,
      targetSide: steeringSide,
      targetAlong: requestedParallel,
      requestedParallel,
      leadTicks: n,
      lookahead: preview.s - foot.s,
      targetS: preview.s,
      duty,
      useW: keys.w,
    };
    const visual = capture
      ? {
          evaluations: [...byKey.values()],
          chosen: best,
          fx: hx * best.a1,
          fz: hz * best.a1,
          action: { turn: best.turn, nextYaw: best.nextYaw, omega: best.nextOmega },
        }
      : null;
    return { keys, demand: duty, p: preview, debug, visual };
  }
  globalThis.IcerGuidance = Object.freeze({ build, decide });
})();
