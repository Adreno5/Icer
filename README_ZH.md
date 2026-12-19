# Icer

[English](README.md) · [模组安装与设置](Minecraft%20Mod/README.md) · [驾驶算法](Agents/skills/icer/SKILL.md)

Icer 用 W、A、S、D 驾驶 Minecraft 冰船。绿色线告诉船赛道往哪走，蓝色线显示按当前计划会滑到哪里。两条线在宽弯里分开是正常的。船可以借用两边的冰面，减少为了追线而反复修正方向的次数。

## 在游戏中使用 Turneler

[Turneler](Minecraft%20Mod) 是 Minecraft Java 版 **26.3** 的 Fabric 客户端模组。需要 Java 25、Fabric Loader 0.19.5 或更新版本、匹配游戏版本的 Fabric API 和 Fabric Language Kotlin。

1. 从仓库根目录进入 `Minecraft Mod`。在 Windows PowerShell 运行 `.\gradlew.bat build`，在 Linux 或 macOS 运行 `./gradlew build`。
2. 把生成的 `build/libs/turneler-1.0.0.jar` 放入游戏的 `mods` 文件夹。文件名带 `sources` 的是源码包。
3. 进入世界，按 **右 Shift** 查看自动驾驶开关。新配置默认开启。把船头对准想走的方向，再坐到驾驶位。按 **Esc** 保存设置。

按 **右 Shift → 调校 → 路线搜索 → 优先低阻力冰面** 调整蓝冰偏好。默认 18，0 关闭，最高 60。船会比较实际能保留的速度和换道距离。路线和船心避开同高泥地，船沿仍可擦过泥地。找不到安全按键时会松键，船仍会滑行。

3D 小地图通常从船侧略向下看。低速时拉近，速度上来后看得更远。有落差时会把落点带进画面，弯道被遮住时才抬高。地图还能显示搜索中的候选位置。详见[调校说明](Minecraft%20Mod/docs/tuning.md)。

## 在 3D 工作台生成赛道

下载完整的 [Website](Website) 目录。Windows 上需要 Python 3.10 或更新版本、WebView2 Runtime、JDK 26 和已安装的 Minecraft Java 26.3 客户端。在该目录运行以下命令，之后可以双击 [Icer3D.cmd](Website/Icer3D.cmd)。

```powershell
python -m pip install pywebview pythonnet
python Icer3D/window.py --minecraft "D:\Minecraft\.minecraft"
```

程序默认在上述路径寻找本机安装。其他位置可设置环境变量 `ICER_MINECRAFT`，也可用 `ICER_JAVA` 指定 java.exe。窗口会读取本机模型和纹理，关闭右键菜单和滑动手势。游戏素材只保存在本地缓存中。

1. 选择「多层跑酷」或「方形冰岛」，每段可穷举 81 或 729 组按键。点击「随机生成地图」。多层跑酷使用单格宽落点，冰岛先保留大间隙，再缩短部分间隙。
2. 生成过程默认以 10 倍速回放。拖动时间轴可查看尝试过的输入、落点、淘汰和回退。点「让 Icer 开船」观察寻路与逐刻驾驶。
3. 「实验」里可测试蓝冰、蜘蛛网、单格障碍、水流、气泡柱和无法通过的断路。也可批量盲测并导出成绩。
4. 切到「平面编辑器」可导入 [lookahead_map.json](Website/lookahead_map.json)。网页入口统一为 [index.html](Website/index.html)。

## 测试范围

工作台只把地形、起点和终点交给驾驶求解器，生成时找到的按键不会传入。网页能看到终点，模组只看附近地形和来向。连续小平台、复杂岔路和冰岛群仍可能使模组选错方向、停滞或滑落。网页通关率与游戏内表现应分开看。

## 宽道和窄道有什么区别

沿路线左右各测最多 8 格，取整船都能压在冰上且不会撞到障碍的较短距离。留出 1.5 格修正空间后，余量越大，偏离参考线的扣分越少。窄道和借墙转弯附近保留原力度。船底有一部分仍压着冰就可能通过窄段，实际移动仍检查整段支撑和碰撞。

- [Icer 技能](Agents/skills/icer) 介绍找路、按键搜索和验证步骤。
- [26.2 冰船物理技能](Agents/skills/Minecraft26.2-IceBoat-Physics-Engineer) 介绍阻尼、转向与推力。
- [模组物理说明](Minecraft%20Mod/docs/boat-physics-26.2.md) 说明模型依据和适用范围。水面、台阶、实体和服务器纠正都可能改变实际轨迹。

## 验证

在仓库根目录使用 Node.js 26 运行 `node --test --test-isolation=none Website/harness/*.test.mjs Website/test-guidance.cjs`。网页测试覆盖手绘和自动找路、狭窄冰道、碰撞、宽道用时与按键回放。

模组构建包含 JUnit 测试。查看 `Minecraft Mod/build/icer/combined.csv` 可对比三种冰面、手绘和自动路线、保留与拆除掉头墙的 12 种组合。每秒按 20 刻换算。两套测试均可在游戏外运行。

运行 `node Website/harness/parkour-blind.mjs 20000 10 9 2 drops,mixed,islands report.json` 可重复网页测试并保留失败记录。[模组说明](Minecraft%20Mod/README.md) 中有同图测试和独立游戏验证的命令。改动网页后在 Website 里执行 `python Icer3D/bundle.py` 和 `python Icer3D/bundle.py --check`。

## 许可证

项目采用 [MIT](LICENSE)。随网页提供的 TensorFlow.js 使用 [Apache 2.0](Website/vendor/TENSORFLOWJS_LICENSE.txt)。 Three.js 采用 [MIT](Website/Icer3D/vendor/THREE-LICENSE.txt)。仓库不包含从 Minecraft 客户端提取的素材。
