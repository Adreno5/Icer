# AGENTS.md

Turneler is a client-side Fabric mod for Minecraft 26.3. It has one ice-boat autopilot:
a local terrain path search and a measured per-tick input planner.

## Layout

Loom uses `splitEnvironmentSourceSets()`.

- `src/main/kotlin/adreno/turneler/navigation/`: platform-free geometry, state/input types,
  `IceVolume`, `ParkourPath`, `ParkourMotion`, `BoatWater`, `IcerPathGenerator`, `IcerRoute`, `IcerMotion`, `IcerController`, `IcerPhysics`, `IcerSettings` and its parameter registry.
- `src/main/kotlin/adreno/turneler/Turneler.kt`: mod initializer and identifier helper.
- `src/client/kotlin/adreno/turneler/client/`: client entrypoint, `BoatPilot`, `MinecraftTerrain`,
  config, native settings widgets and HUD.
- `src/client/java/adreno/turneler/client/mixin/`: Java client mixins, registered in
  `src/client/resources/turneler.client.mixins.json`.
- `src/test/kotlin/`: JUnit 5 geometry, controller, tuning and configuration migration tests.
- `docs/boat-physics-26.2.md`: source-anchored vanilla physics and model scope.
- `docs/tuning.md`: user-facing tuning reference.
- `run/`: ignored development state; `run/config/turneler.json` holds dev settings.
- `build/`: ignored output; `build/libs/turneler-<version>.jar` is the mod artifact.

## Hard invariant: navigation stays platform-free

Nothing under `adreno.turneler.navigation` may import `net.minecraft.*` or `net.fabricmc.*`.
Copy all world and entity data in `MinecraftTerrain` on the client thread. Use immutable
`IceVolume` and `IceTerrain` snapshots for navigation and speculative work. Recheck the
measurement, tick, settings and geometry before accepting a result from `PilotForecast`.

## Commands

Use the Gradle wrapper from the repository root (Gradle 9.5.1, JDK 25 or newer):

```text
./gradlew build
./gradlew test
./gradlew test --tests "*IcerTest*"
./gradlew boatBenchmark  # export maps as described in README first
./gradlew -PboatSmoke runClientGameTest
./gradlew runClient
./gradlew runServer
./gradlew runDatagen
./gradlew genSources
```

Add `--offline` when the dependency cache is warm and network access is unavailable.
Never commit `run/` or `build/`.

## Runtime and settings

`BoatPilot` reads post-damping state and passes a terrain snapshot to `LocalPilot`. Reuse a plan only while measurements, terrain, route and settings agree. Keep the minimap and preview independent of the controls.

The settings UI uses Material Design 3 surfaces and progressive disclosure. Show Turneler as the
product name; do not emphasize algorithm names in UI. Esc exits; saving is silent. Avoid redundant
exit buttons or implementation/status copy about applying and saving settings. `SettingsViewState`
persists the last page/category and independent scroll offsets. Do not reset navigation history when
restoring algorithm defaults; clamp restored offsets to the current viewport.

All tunable heuristic values belong in `IcerParameter`, including defaults, bounds, steps and
explanations. The UI and JSON expose the same registry. `IcerSettings` sanitizes non-finite values,
normalizes integer values and enforces related limits. Preserve defaults when exposing parameters.
Keep vanilla physics, hull dimensions, numerical tolerances and conservative safety sampling fixed.

## Conventions

- Kotlin except Java mixins. Prefix injection handlers with `turneler$`.
- Match indentation in edited files; do not reformat unrelated code.
- Read dependency versions from `gradle.properties`.
- Register mixins in their environment-specific JSON; satisfy `overwrites.requireAnnotations`.
- Client-only code stays in `src/client/`; common code must not reference client classes.
- Log through SLF4J, never `println`.
- New config fields need defaults and sanitization; user tuning also needs a UI control.
- Keep README current behavior, physics notes and tuning documentation synchronized.

## Physics and verification

The authority is `docs/boat-physics-26.2.md`.

- `controlBoat` HEAD runs after vanilla damping. Do not damp measured velocity or yaw rate twice.
- A/D are angular acceleration; yaw changes before propulsion. Old world momentum never rotates
  with the bow. Forward thrust redirects drift, so simultaneous W+A and W+D must remain possible.
- Released steering leaves residual rotation and needs counter-steering.
- Continuous positive-area ice contact can support the boat. Use full-hull coverage to measure
  lateral room in IcerRoute. Keep support, collision checks and friction separate.
- Resolve Y on the old footprint, then the larger horizontal axis, X first on ties. Reject swept
  web contact, ejection, unknown terrain and centre crossings over flush dry banks. Allow rim contact.
  Verify drops through landing. Keep water flow, bubble state and air gravity separate from ice drag.
- Keep the true finish, seed, placement order and witness key sequence out of the local controller.
  Report generator, offline driving and real-client results separately. Keep failures in reports.
- Test width changes with IcerWidthTest and IcerScenarioTest. IcerRegressionTest writes
  build/icer/combined.csv for replay comparisons. Run the full Gradle build before publishing.
