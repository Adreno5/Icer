# Icer

[简体中文](README_ZH.md) · [Turneler setup and controls](Minecraft%20Mod/README.md) · [Driving algorithm](Agents/skills/icer/SKILL.md)

Icer steers a Minecraft ice boat with W, A, S and D. The green line shows the route. The blue line shows where momentum and the planned inputs will take the boat. On a wide bend the boat can use the ice on either side to avoid unnecessary steering corrections.

## Run Turneler in Minecraft

[Turneler](Minecraft%20Mod) is a client-side Fabric mod for **Minecraft Java Edition 26.3**. Use Java 25, Fabric Loader 0.19.5 or newer, Fabric API for 26.3 and Fabric Language Kotlin.

1. Open `Minecraft Mod` in a terminal. Run `.\gradlew.bat build` in Windows PowerShell or `./gradlew build` on Linux or macOS.
2. Copy `build/libs/turneler-1.0.0.jar` into the game's `mods` folder. The JAR marked `sources` contains source code.
3. In a world, press **Right Shift** to check the autopilot switch. Fresh configurations enable it by default. Point the boat down the track and take the driver's seat. **Esc** saves settings.

If no safe input is available, Turneler releases the keys. The boat will still coast. The minimap shows ice in blue, seams and markings in gray-blue, obstacles in orange and unknown terrain as a checkerboard. See the [tuning guide](Minecraft%20Mod/docs/tuning.md).

## Try a course in the browser

Download the entire [Website](Website) directory, including the scripts and `vendor` folder. Open [index.html](Website/index.html), import [lookahead_map.json](Website/lookahead_map.json) and choose **自动** to follow the drawn route. To generate a route from the boat's position and heading, choose **自动+路径**. You can export the course and recorded inputs for replay.

The browser uses a horizontal model of 26.2. The mod reads terrain from 26.3. They implement the driving algorithm separately, so browser timings do not measure in-game performance.

## How track width changes steering

The planner checks up to eight blocks on either side of the route. It takes the shorter distance over which the entire hull stays on ice and clear of obstacles. After reserving 1.5 blocks for corrections, more room means a smaller penalty for leaving the line. Narrow sections and approaches to wall turns keep the original weights. Partial ice contact can still support a narrow crossing. The planner checks support and collisions throughout each move.

- The [Icer skill](Agents/skills/icer) covers routing, input search and verification.
- The [26.2 physics skill](Agents/skills/Minecraft26.2-IceBoat-Physics-Engineer) explains drag, steering and thrust.
- The [physics notes](Minecraft%20Mod/docs/boat-physics-26.2.md) describe the model and its limits. Water, steps, entities and server corrections can change the actual trajectory.

## Verify a checkout

With Node.js 26, run `node --test --test-isolation=none Website/harness/*.test.mjs` from the repository root. The tests cover drawn and generated routes, narrow ice, collisions, wide-track times and input replay.

The Gradle build includes JUnit tests. Inspect `Minecraft Mod/build/icer/combined.csv` for 12 combinations of ice type, route source and presence of a wall at the turnaround. Times assume 20 ticks per second. Both suites run outside the game.

## License

The project uses the [MIT license](LICENSE). The bundled TensorFlow.js files use [Apache 2.0](Website/vendor/TENSORFLOWJS_LICENSE.txt).
