# Icer

[English](README.md) · [模组安装与设置](Minecraft%20Mod/README.md) · [驾驶算法](Agents/skills/icer/SKILL.md)

Icer 用 W、A、S、D 驾驶 Minecraft 冰船。绿色线告诉船赛道往哪走，蓝色线显示按当前计划会滑到哪里。两条线在宽弯里分开是正常的。船可以借用两边的冰面，减少为了追线而反复修正方向的次数。

## 在游戏中使用 Turneler

[Turneler](Minecraft%20Mod) 是 Minecraft Java 版 **26.3** 的 Fabric 客户端模组。需要 Java 25、Fabric Loader 0.19.5 或更新版本、匹配游戏版本的 Fabric API 和 Fabric Language Kotlin。

1. 从仓库根目录进入 `Minecraft Mod`。在 Windows PowerShell 运行 `.\gradlew.bat build`，在 Linux 或 macOS 运行 `./gradlew build`。
2. 把生成的 `build/libs/turneler-1.0.0.jar` 放入游戏的 `mods` 文件夹。文件名带 `sources` 的是源码包。
3. 进入世界，按 **右 Shift** 查看自动驾驶开关。新配置默认开启。把船头对准想走的方向，再坐到驾驶位。按 **Esc** 保存设置。

找不到安全输入时，模组会松键。船仍会靠惯性滑行。小地图中蓝色代表冰，灰蓝色代表冰间细缝或标线，橙色代表障碍，棋盘格代表未知地形。详见[调校说明](Minecraft%20Mod/docs/tuning.md)。

## 在浏览器里试跑

下载完整的 [Website](Website) 文件夹，保留脚本和 `vendor` 目录，打开 [index.html](Website/index.html)。导入 [lookahead_map.json](Website/lookahead_map.json)，点击「自动」沿手绘路线试跑。要让船自己找路，调整船位和朝向后点击「自动+路径」。可导出地图和按键序列再回放。

网页使用 26.2 水平物理模型。模组读取 26.3 游戏中的实际地形。两端各自实现驾驶算法，网页用时不能直接当成游戏成绩。

## 宽道和窄道有什么区别

沿路线左右各测最多 8 格，取整船都能压在冰上且不会撞到障碍的较短距离。留出 1.5 格修正空间后，余量越大，偏离参考线的扣分越少。窄道和借墙转弯附近保留原力度。船底有一部分仍压着冰就可能通过窄段，实际移动仍检查整段支撑和碰撞。

- [Icer 技能](Agents/skills/icer) 介绍找路、按键搜索和验证步骤。
- [26.2 冰船物理技能](Agents/skills/Minecraft26.2-IceBoat-Physics-Engineer) 介绍阻尼、转向与推力。
- [模组物理说明](Minecraft%20Mod/docs/boat-physics-26.2.md) 说明模型依据和适用范围。水面、台阶、实体和服务器纠正都可能改变实际轨迹。

## 验证

在仓库根目录使用 Node.js 26 运行 `node --test --test-isolation=none Website/harness/*.test.mjs`。网页测试覆盖手绘和自动找路、狭窄冰道、碰撞、宽道用时与按键回放。

模组构建包含 JUnit 测试。查看 `Minecraft Mod/build/icer/combined.csv` 可对比三种冰面、手绘和自动路线、保留与拆除掉头墙的 12 种组合。每秒按 20 刻换算。两套测试均可在游戏外运行。

## 许可证

项目采用 [MIT](LICENSE)。随网页提供的 TensorFlow.js 使用 [Apache 2.0](Website/vendor/TENSORFLOWJS_LICENSE.txt)。
