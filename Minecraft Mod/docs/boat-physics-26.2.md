# Minecraft 26.2 Boat Dynamics

Source inspected: Loom's local `minecraft-common-043a8b3edf-26.2-sources.jar`,
`net/minecraft/world/entity/vehicle/boat/AbstractBoat.java` and
`net/minecraft/world/level/block/Blocks.java`.

## Vanilla Tick Order

For a locally controlled boat, `tick()` calls `getStatus()`, `floatBoat()`,
`controlBoat()`, and then `move(MoverType.SELF, deltaMovement)`.
Turneler's mixin runs at the start of `controlBoat`: its measured velocity and
`deltaRotation` have ALREADY received this tick's damping. The first predicted
step must not damp those values a second time.

On land, `floatBoat()` sets `invFriction = landFriction`, then multiplies X/Z
velocity and `deltaRotation` by `invFriction`. The subsequent player-specific
`landFriction /= 2` does not alter the already copied `invFriction` for this tick.
`getStatus()` samples the ground friction again on the next tick.

In `controlBoat()`:

- A subtracts 1 degree/tick from `deltaRotation`; D adds 1. Both cancel.
- Yaw then increases by `deltaRotation`. Releasing keys does not erase rotation.
- W adds 0.04 forward acceleration; S subtracts 0.005.
- A or D alone adds 0.005 forward acceleration, but only with neither W nor S.
- Thrust is added along `(-sin(yaw), cos(yaw))`, using the NEW yaw.
- Existing X/Z momentum is never rotated to the new yaw.

A/D thus provide signed angular acceleration, not steering angle or increasing
angular acceleration (jerk). Ice drift requires a bow/velocity slip angle: W
adds a vector which gradually redirects old momentum. S is much weaker than W.

## Ice Retention

`Blocks.java` assigns `.friction(0.98F)` to regular, packed, and frosted ice;
blue ice uses `.friction(0.989F)`. These are retention multipliers: larger means
less speed and rotation loss. Whether a column carries ice at all is a boolean owned by the route
gate, not a graded perception weight, and neither substitutes for the friction values.

`getGroundFriction()` averages the friction of collision shapes intersecting
the hull-bottom slice from `minY - 0.001` to `minY`, counting each contacted block once
rather than weighting by overlap area. Turneler now uses that slice
and shape intersection rather than a broad height-only contact test. Vanilla
also excludes lily pads; this ice pilot deliberately does not introduce a
block-ID exception for that non-ice case.

## Current behavior: local centre line and tick feedback

`IcerPathGenerator` explores connected, full-hull, collision-clear cross sections. It first tries a single forward trace,
then the configured finer stride and beam if needed. It fits connected cubics through measured stations, adding anchors
and shortening handles when the corridor requires it, and rejects unsweepable fits. Stride, beam, lateral probe range
and route horizon bound the amount of search, not the controller's speed or throttle. The worker has no checkpoint or
map-name input. `IcerController` reads the measured boat state every tick while the worker refreshes the route.

Before publishing, `IcerRouteAverager` computes pointwise arithmetic means over a real 20-tick
window (configurable with `history_ticks`, 1 disables it). `BoatPilot` records the raw route in use
on each boat-control tick, including ticks when the worker has not returned a new result, and sends
an immutable history snapshot to the worker. The fresh route occupies the current planning tick;
only the preceding 19 ticks contribute history. Entries expire by tick number, not solve count.
Disabling, dismounting, teleporting, blocked movement and tuning/horizon changes clear the history.

Historical routes are projected onto the fresh route's starting position and sampled at equal
forward arc distances. Opposing tangents, offsets outside the measured common hull corridor and
connectors across a divider are excluded. Samples past an old horizon's endpoint contribute nothing, rather than being
clamped to the endpoint. Non-ice historical points are excluded. For each point the averager counts
distinct contributing ticks in this window. A full window makes the point stable; connected cubics
between stable points form a frozen prefix. Later worker results retain these points and handles
exactly, splitting only the first remaining cubic to trim travelled geometry. The mutable tail joins
the frozen end tangent and continues toward the fresh horizon; its means still use only raw history.
A lone mature starting point is also retained until passed. If earlier points are missing valid
contributions, mature knots farther ahead remain fixed individually until the stable prefix reaches
them. If no safe new tail can retain those knots, the still-safe old suffix is kept for this refresh.
Missing ticks or repeated solves cannot
make a point mature early, and expired raw samples do not unfreeze existing geometry.

The output interpolates new mean points with connected cubics; shorter handles are tried if necessary.
Both the retained prefix and new tail must pass full-hull ice and swept collision checks. An unsafe
mean tail falls back to fresh tail points, then to just the safe stable prefix if the join still fails.
An invalid stable prefix is discarded; without a stable prefix an unsafe mean uses the fresh safe curve.
Width/friction is measured again from current terrain, including along frozen geometry. History never
contains already averaged curves, which would introduce recursive lag. The average sample interval is
`history_spacing` (default 1 block). Setting `history_ticks` to 1 disables both averaging and freezing.

## Measured-tick guidance

Route distances are blocks, velocities are blocks/tick, curvature is signed radians/block; the turn actuator uses degrees/tick².

- **Progress.** First acquisition, route replacement and explicit reset use the global nearest foot. On the same route, walk from the previous foot no farther than twice the observed displacement in either arc direction. Stop at the first local minimum and refine inside its winning interval. A stationary boat keeps its foot; reversing may decrease progress. Global geometry queries and the rendering marker do not advance tracking.
- **Speed envelope.** Sample signed cubic curvature and contact retention at most one hull radius apart. The squared-speed limit is `W / |κ|` (unlimited on a straight). At an increase or reversal of required side thrust, integrate the available lateral W component over the discrete rest-to-rest yaw manoeuvre. Work backwards: reserve `min(W, |κ| v²)` for lateral thrust. Braking cannot exceed either the remaining W circle or the backwards component the bow has had time to develop; passive drag `(1−F)v` is added once. A finish plane on continuing ice does not request a stop.
- **Reference and banks.** Advance a reachable reference under the envelope. Frame zero consumes measured, already-damped world velocity and spin; later frames damp once. Subtract free world drift. Probe the hull-safe tube up to one hull radius on each side, using swept contact and collision. Unequal margins give a finite offset toward the wider side; the narrower margin sets normal-error weight. The window is the discrete rest-to-rest half-turn time (27 ticks with the vanilla actuator), shortened at the route end. Enumerate neutral and each signed integer steering duration; after the hold, steer toward the reference rate.
- **Thrust fit.** Each rotated bow contributes to one of three unit responses: this tick, the rest of the first half, the second half. The normal equations account for both position and one-tick velocity residuals, so sitting beside a returning bend does not satisfy the reference. Fix the first impulse to release/bare turn, W or S. Solve the two remaining amplitudes in `[-S,W]` by the interior stationary point and four constrained edges; absent columns of a one- or two-frame window are zero. For each bank, **only on the last frame**, add the squared hull-edge distance needed to arrest excess spin: `arc = halfWidth × (rate − referenceRate)² / (2 × yawStep × (180/π))`; `arc²` goes into the constant term, not the normal matrix or the thrust bounds. At the terminal frame, the remaining relative yaw rate is converted into hull-edge arc length using the available counter-steering acceleration; its square accounts for spin that would outlive the window. Only the first physical key set is applied.
- **Live safety.** Require a finite, connected route with positive arc remaining and sweep the current hull to its projected foot. Validate the line through `min(length, max(referenceEnd, s + reach))`, where `reach` is the largest displacement among the nine actual next key states. The first move must also pass its own full-hull sweep, even beyond a route endpoint or sideways off the line. All candidates blocked, an invalidated connector/arc or an exhausted route clears the target and inhibits W. Releasing the keys cannot cancel existing momentum. A clipped or held display point is not a control goal.

`IcerPhysics.moveAfterDamping` is shared by the actual action gate and both Kotlin replays: vanilla float yaw/rate, sine-table lookup, **float multiplication of heading by thrust**, then promotion to double and addition to world velocity. The continuous columns in the fit are not a second plant. The horizontal replay does not model water, vertical movement, entity impacts, wall sliding or server corrections.
