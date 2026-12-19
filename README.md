# Icer

[简体中文](README_ZH.md) · [Turneler setup and controls](Minecraft%20Mod/README.md) · [Driving algorithm](Agents/skills/icer/SKILL.md)

Icer steers a Minecraft ice boat with W, A, S and D. The green line shows the route. The blue line shows where momentum and the planned inputs will take the boat. On a wide bend the boat can use the ice on either side to avoid unnecessary steering corrections.

## Run Turneler in Minecraft

[Turneler](Minecraft%20Mod) is a client-side Fabric mod for **Minecraft Java Edition 26.3**. Use Java 25, Fabric Loader 0.19.5 or newer, Fabric API for 26.3 and Fabric Language Kotlin.

1. Open `Minecraft Mod` in a terminal. Run `.\gradlew.bat build` in Windows PowerShell or `./gradlew build` on Linux or macOS.
2. Copy `build/libs/turneler-1.0.0.jar` into the game's `mods` folder. The JAR marked `sources` contains source code.
3. In a world, press **Right Shift** to check the autopilot switch. Fresh configurations enable it by default. Point the boat down the track and take the driver's seat. **Esc** saves settings.

Use **Right Shift → 调校 → 路线搜索 → 优先低阻力冰面** to adjust the preference for low-drag ice. It defaults to 18 and goes up to 60. Set it to 0 to disable it. The planner weighs retained speed against the cost of changing lanes. The hull rim may brush a flush dirt bank while the route and boat centre stay clear. The boat keeps coasting if the pilot releases the keys.

The 3D minimap usually looks slightly down from the side. It moves closer at low speed, looks further ahead at speed and tilts up when the next bend is hard to see. It also shows positions explored during planning. See the [tuning guide](Minecraft%20Mod/docs/tuning.md).

## Generate a course in the 3D workbench

Download the whole [Website](Website) directory. On Windows, use Python 3.10 or newer, WebView2 Runtime, JDK 26 and a local Minecraft Java 26.3 installation. Run these commands in that directory. You can then launch [Icer3D.cmd](Website/Icer3D.cmd) directly.

```powershell
python -m pip install pywebview pythonnet
python Icer3D/window.py --minecraft "D:\Minecraft\.minecraft"
```

The path above is the default. Set `ICER_MINECRAFT` for a different installation or `ICER_JAVA` for a specific Java executable. The window disables browser gestures and the context menu. It reads the models and textures from the local client and stores them in a local cache.

1. Select narrow drops (多层跑酷) or square islands (方形冰岛). Each leg tests 81 or 729 input combinations. Click 随机生成地图 to generate a course. The island generator starts with impassable gaps and shortens some of them.
2. Generation replays at 10× by default. Scrub the timeline to inspect attempts, landing sites, rejected moves and backtracking. Choose 让 Icer 开船 to watch planning and driving.
3. Open 实验 for blue ice, webs, posts, water, bubble columns, negative controls and blind batch tests.
4. The same [index.html](Website/index.html) includes the flat editor (平面编辑器). Import [lookahead_map.json](Website/lookahead_map.json) to try a drawn course.

## What the tests measure

The browser driver receives terrain, spawn and finish. The generator keeps its proof inputs private. The mod only knows the local terrain and approach direction. It can still miss the intended exit, stall or slide off a chain of short platforms or a maze of islands. Report browser replay and in-game performance separately.

## How track width changes steering

The planner checks up to eight blocks on either side of the route. It takes the shorter distance over which the entire hull stays on ice and clear of obstacles. After reserving 1.5 blocks for corrections, more room means a smaller penalty for leaving the line. Narrow sections and approaches to wall turns keep the original weights. Partial ice contact can still support a narrow crossing. The planner checks support and collisions throughout each move.

- The [Icer skill](Agents/skills/icer) covers routing, input search and verification.
- The [26.2 physics skill](Agents/skills/Minecraft26.2-IceBoat-Physics-Engineer) explains drag, steering and thrust.
- The [physics notes](Minecraft%20Mod/docs/boat-physics-26.2.md) describe the model and its limits. Water, steps, entities and server corrections can change the actual trajectory.

## Verify a checkout

With Node.js 26, run `node --test --test-isolation=none Website/harness/*.test.mjs Website/test-guidance.cjs` from the repository root. The tests cover drawn and generated routes, narrow ice, collisions, wide-track times and input replay.

The Gradle build includes JUnit tests. Inspect `Minecraft Mod/build/icer/combined.csv` for 12 combinations of ice type, route source and presence of a wall at the turnaround. Times assume 20 ticks per second. Both suites run outside the game.

Run `node Website/harness/parkour-blind.mjs 20000 10 9 2 drops,mixed,islands report.json` for a reproducible batch including failures. The [mod guide](Minecraft%20Mod/README.md) covers the offline local pilot benchmark and the opt-in client tests. After changing the workbench, run `python Icer3D/bundle.py` and `python Icer3D/bundle.py --check` inside Website.

## License

The project uses the [MIT license](LICENSE). The bundled TensorFlow.js files use [Apache 2.0](Website/vendor/TENSORFLOWJS_LICENSE.txt). Three.js uses the [MIT license](Website/Icer3D/vendor/THREE-LICENSE.txt). Extracted Minecraft assets stay on the local machine.
