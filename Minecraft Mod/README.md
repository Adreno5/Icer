# Turneler

A client-side Fabric mod for Minecraft 26.2 that drives boats along connected ice.
Press **Right Shift** to open settings and **Esc** to close them.

## Current behavior

- One autopilot traces a local centre line through ice that supports the entire boat hull. There is no mode selector or external model service.
- A daemon worker scans the terrain and fits connected cubic Bezier segments. Before publishing, it aligns forward arc distances and takes pointwise arithmetic means over the last 20 actual ticks of raw routes. Held routes count once per tick; already averaged output is never added to history. The controller reads measured, post-damping velocity and yaw rate every tick, then applies simultaneous W/A/S/D input.
- Points that receive a full window of contributing ticks become fixed. Later refreshes retain the stable prefix and its cubic handles, trim travelled geometry and replace only the unsteady tail. Old horizons stop contributing beyond their endpoints, so averaging does not pull the new horizon backwards. The retained prefix and new tail are checked against full-hull ice and swept collisions; unsafe mean tails use fresh points or retain just the safe prefix. An invalid stable prefix is discarded. Width and friction are sampled again on the output curve.
- On a held route, the projected foot stays on its connected branch, moving only within the arc permitted by the last observed displacement. First acquisition or reset still uses a global nearest-point query.
- The controller builds a speed envelope from `v²κ`, sampled steering impulse, the W thrust circle and passive drag. Each post-damping tick it tries both steering directions and all hold durations, fitting position and one-tick velocity residuals with one real WASD action and two bounded future impulses. Only the first action is applied. No map tags, drawing modes, speed classes, throttle cadence or key quotas enter the decision.
- The current hull, connector and forward arc are checked through the greater of the reference endpoint and one reachable tick, limited by the line end. The actual next hull sweep is not clipped there. A short positive arc can be used; an exhausted route cannot. Losing the route inhibits W and clears the target. A finish plane on continuing ice is not a speed limit.
- The green world line shows the route; a white preview point and amber tangent arrow show the current target. Route visibility and drawing through terrain are configurable.
- A compact status overlay shows operating status, speed and actual keys. It can be positioned with sliders, by dragging, or with arrow keys in the placement view.
- Settings persist in `config/turneler.json`. Legacy mode fields are ignored; existing enabled, route horizon and display settings survive migration. Obsolete fields disappear when settings are saved.
- Water, vertical motion, entity collisions and server corrections are outside the horizontal diagnostic model. Route checks reject blocked motion instead of simulating wall sliding.

## Settings

The native Minecraft screen uses iOS-style grouped surfaces, segmented navigation, animated switches, restrained blue controls and a blurred backdrop. Esc closes settings; changes and saving happen quietly. The last page, tuning category and each page's scroll position are remembered across reopening and game restarts.

- **Driving**: autopilot and route horizon (24–72 blocks).
- **Tuning**: four route-search controls and two route-history controls. No safety-distance, minimum-length or speed sliders. Each parameter has a bounded range, a tooltip and a default. Restore defaults applies to the current category, or to all tuning on the category index.
- **Display**: route preview, drawing through terrain, status overlay visibility and position. Esc exits the placement view back to settings.

The tuning registry is `IcerParameter` in `navigation/IcerSettings.kt`; the JSON `parameters` object exposes the same keys as the UI. Only effective route controls are shown or saved. Old minimum route length, validation distance/ticks, scoring weights, controller gains, painted-road controls and pulse periods are ignored on load and removed on save. Display, driving, retained settings and valid screen history survive migration. `history_ticks` defaults to 20 (1 disables averaging); `history_spacing` defaults to one block. Vanilla thrust, hull size and angular acceleration are not adjustable.

## Development

Requires JDK 25 or newer. Use the Gradle wrapper from the repository root:

```text
./gradlew build
./gradlew test
./gradlew runClient
```

Add `--offline` when dependencies are cached and network access is unavailable. The mod jar is `build/libs/turneler-1.0.0.jar`; development state in `run/` is ignored by Git.

The same Kotlin tile-track replay backs the standalone harness and JUnit. From this Mod directory run `./harness/run-navigation.ps1` on Windows with JDK 25 and either `kotlinc` (JVM 25 target) or the matching cached Gradle Kotlin compiler. It compiles production navigation sources without Fabric, Loom or JUnit, writes `build/icer-navigation.csv`, and exits nonzero on a failed finish, hull contact, sweep or lateral-error check. Gradle also compiles client integration and tests legacy configuration; its equivalent replay writes `build/icer-regression.csv`. WASD shares, duties and longest S streak are diagnostics, not acceptance targets.

With `-Courses`, the standalone harness also drives the original exported cubic routes and material cells under `harness/courses/`; no Node process, external checkout or Minecraft instance is needed. `build/icer-courses.csv` distinguishes a finish from a live route veto. An unsafe authored centre line is not repaired or counted as a finish in this fixed-route test. `node harness/check-fixtures.mjs` checks solver and course goldens using only this Mod and its sibling `Website`. Only the optional raw-map importer needs an external lab (`--lab-root <directory>` or `ICER_LAB_ROOT`); ordinary builds and the Kotlin replays never import it. See [verification](docs/navigation-validation.md) for the comparison and reproduction steps.

See [boat physics notes](docs/boat-physics-26.2.md) and [tuning reference](docs/tuning.md).
