# IceBoatPhysicsLab · Icer

打开 `index.html`，导入地图 JSON 后选择「自动」，即可按实际 tick 回放冰船。实验场包含可编辑路线、世界材料和输入录制；不需要启动 Minecraft。三维工作台的「实验 → 对照地图」提供「单格跑酷」等多层与极细冰面样例，求解器会并行尝试平衡、推进、精细和极速四档并选择最快且可逐刻回放的一档。`github/Website/index.html` 是另一个独立网页入口。

## 改控制器

- [`github/Minecraft Mod/`](github/Minecraft%20Mod/) 是单独版本化的 Icer 发布仓。本仓通过 Git 子模块固定对应版本；新检出可用 `git submodule update --init` 取回它。
- 网页求解源是 [`Website/icer-guidance.js`](github/Minecraft%20Mod/Website/icer-guidance.js)。修改它后，在实验场根目录运行 `python sync_icer_guidance.py`；`--check` 只检查三份 HTML 的内联核心和原版物理常量是否一致。
- [算法说明](github/Agents/skills/icer/SKILL.md)列出弯速、制动、贴线及转向余量的推导。Minecraft 的 Kotlin 实现和移植对照测试位于[发布仓的 Mod 目录](github/Minecraft%20Mod/Minecraft%20Mod/)。

## 复现验证

从本目录运行：

```powershell
python sync_icer_guidance.py --check
node "github/Minecraft Mod/Website/test-guidance.cjs"
node --test harness/icer-harness.test.mjs harness/final-report.test.mjs harness/live-path.test.mjs
node harness/icer-harness.mjs --case all --output harness/tmp/recheck.json
```

数据 Harness 不依赖浏览器或第三方包；驱动网页注册的正式自动驾驶入口，而不是另写一套模拟算法。初始地图、扰动、基线输入和终点判据不变，每个场景独立再跑并逐 tick 回放实际 WASD。默认验收要求五张主图**分别**更快、更贴线且整船离冰不增加；其他场景的逐项取舍另列，不以汇总数字掩盖。详见 [Harness 用法](harness/README.md) 与 [逐图实测](harness/reports/final/REPORT.md)。也可以直接查看[两张实测图：五主图对照与宽 U 弯航迹](harness/figures/README.md)。

另可用 `python controller_regression.py --headless` 运行 Edge/Playwright 实际页面测试。Mod 的离线构建与纯 Kotlin 验证分别为 `./gradlew --offline build` 和 `./harness/run-navigation.ps1 -Courses`，在其 Mod 目录运行。
