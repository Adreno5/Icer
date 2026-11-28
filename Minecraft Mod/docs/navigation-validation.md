# Navigation verification

Run these commands from the Mod directory:

```powershell
.\gradlew.bat build
node harness/check-fixtures.mjs
.\harness\run-navigation.ps1 -Courses
```

Use JDK 25. For a warmed cache, the offline wrapper command is `.\gradlew.bat --offline '-Pkotlin.compiler.execution.strategy=in-process' build`. `GRADLE_USER_HOME` may name a writable Gradle cache and `GRADLE_RO_DEP_CACHE` a populated `caches` directory. The standalone script uses `kotlinc` or the matching cached Kotlin compiler. Without `-Courses` it runs the six tile tracks only.

| Check | Inputs | What it verifies |
| --- | --- | --- |
| Gradle `build` | Mod sources, `.track` files and stored reference CSVs | Compiles client and common code, packages the jar and runs JUnit. No Node or Website required. |
| `check-fixtures.mjs` | Mod fixtures and sibling `Website/icer-guidance.js` and `Website/index.html` | Read-only regeneration of 16 solver rows and 35 complete Web runs. No raw maps, outer lab modules, npm install or subprocesses. |
| `run-navigation.ps1 -Courses` | Mod navigation sources, `.track` files and stored expectations | Compiles without Fabric, Loom or JUnit. Drives the live controller from measured states and checks whole key tapes, not a replay of JS actions. Writes `build/icer-navigation.csv` and `build/icer-courses.csv`. |

**Only for reimporting original maps:** run `node harness/export-course-fixtures.mjs --lab-root <IceBoatPhysicsLab-directory>`, or set `ICER_LAB_ROOT` explicitly. Without either, the importer prints usage and exits without writing. It preserves cubic handles, spawn, material cells and forced-input events. For regular tests both runtimes consume the portable fixtures. Track headers identify the original maps by SHA-256.

## Results — 2026-11-28

Reference guidance SHA-256: `9ae0ab0d9d4d175d29325eac051b5b058eb116941afa926e8423f72e86a3133b` (includes the terminal hull-edge stopping loss). The isolated check contained release Mod sources, wrappers, fixtures and the sibling Website. No project `.gradle`, prior build output or outer lab harness was copied. The JDK 25 offline wrapper used the existing dependency cache. All 12 actionable tasks executed; **143 JUnit tests, zero failures, errors or skips**. The read-only JS check and standalone Kotlin harness ran independently there. No Minecraft client was launched.

**Solver.** Sixteen fixtures compare speed-squared knots, swept tube radius/bias, unclipped reference versus displayed arc, horizon, first-key safety mask, keys, signed bank, all three impulses, yaw/rate and cost. Cases include curvature sign changes, mixed friction, asymmetric banks, a cheaper unsafe first move and rank-deficient one/two-frame finishes. A separate analytic test verifies the terminal spin loss is charged once, including a one-frame horizon.

**Closed loop.** JS crossed the finish in 35/35. The stricter Mod finished **28/35**. All 28 matched JS on the exact finish tick and SHA-256 of every applied WASD state, including injected disturbances. Seven authored centre lines failed the full-hull route check. No Kotlin run recorded hull-off, centre-off or an unsafe actual swept move. A veto row ends after applying its first rejected-route tick; it does not describe indefinite coasting after the veto.

| Course | Kotlin result | Tick | RMS lateral error (blocks) | Max lateral error (blocks) |
| --- | --- | ---: | ---: | ---: |
| `algorithm_test_map` | Route veto, not a finish | 209 | 0.29879 up to veto | 0.87339 up to veto |
| `boundary_map` | Finish | 944 | 0.42562 | 2.10547 |
| `hairpin_map` | Finish | 700 | 0.26598 | 0.82347 |
| `lookahead_map` | Finish | 658 | 0.16453 | 0.43481 |
| `oscillation_map` | Finish | 284 | 0.38265 | 0.81553 |
| `bend_mixed` | Finish | 121 | 0.29893 | 0.85485 |
| `fast_entry` | Finish | 316 | 0.05771 | 0.30329 |
| `tight_fast_entry` | Finish | 225 | 0.28337 | 1.04990 |

`bend_mixed` straddled blue and ordinary-retention tiles for **6 measured ticks**. Its peak was **1.68612 blocks/tick**; physical speed crossing the first straight-to-bend join was **0.83245**. These are different from the `fast_entry` speed of **1.76391** at `s=500` and `tight_fast_entry` at **1.08505** at `s=200`. They are measurements, not controller targets.

Each veto has an independent terrain witness. The following values are **ends of quarter-block audit intervals**, not continuous root estimates: `algorithm_test_map` 354.50, `narrow_quarter` 5.75, `narrow_s` 8.75, `narrow_u` 12.25, and each of `bend_blue_w3`, `bend_ice_w3`, `bend_packed_w3` 50.75. On `algorithm_test_map` the foot after the veto tick was `s=310.25`; validation reached `s=354.45` inside the first unsafe interval. The harness fails on an unexplained early veto or if a dry interval is silently accepted. The driver receives no map name or expected outcome.

## Six tile-track regressions

[Pre-port measurements](navigation-baseline.csv) are retained. Ordinary/blue ice finish ticks: straight **92/81 → 92/81**, quarter-turn **115/110 → 109/102**, alternating bends **171/176 → 167/162**. All six finished; zero hull, centre and swept-motion failures. RMS improved on all four bending cases; maximum lateral error on the ordinary-ice quarter-turn increased **0.781 → 0.855** blocks. Key streaks are diagnostics, not pass conditions.
