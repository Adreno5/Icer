# 自动驾驶控制器修复报告

日期：2026-10-01

已修改 index.html，并同步 icer 算法规范。真实冰船动力学、整 tick 输入和贝塞尔编辑行为保留。

## 改动

- 取消仅因道路窄就把速度压低的制动项；窄直道持续 W。
- 预弯需求考虑当前冰面自然阻尼和实际滑行距离，只有进入减速范围才收油，避免过早制动和重复扣减。
- 先合并预览曲率与侧滑反馈，再限幅；收紧内切，并加强宽阔手绘冰面的路线恢复。
- 船头目标独立于 W/滑行/S 模式；转向采用受刹停能力约束的角速度请求及中性区，保留提前反打。
- 抑制弱 S 时仍允许 A/D 校正，保留原版仅转向时的 0.005 前推力。

## 按键与稳定性

按键占比使用每个整 tick 实际按住的 W/A/S/D 次数总和作为分母；同一 tick 的 W+D 计两次。W tick 占空另行统计。没有通过按键配额强行满足比例。

|范围|W 全按键占比|S 全按键占比|W tick 占空|
|---|---:|---:|---:|
|五张主要地图|61.47%|3.11%|65.25%|
|全部 17 个场景|68.80%|2.33%|72.31%|

五张主要地图：W 占比从 41.07% 提升到 61.47%；A/D 换向 1243 → 341（减少 72.6%）；总船头转角减少 17.7%。

|场景|原用时 tick|新用时 tick|新 W 占比|原 / 新整船离冰 tick|
|---|---:|---:|---:|---:|
|algorithm_test_map|1286|1338|63.8%|333 / 321|
|boundary_map|971|990|59.9%|0 / 0|
|hairpin_map|732|725|85.9%|0 / 0|
|lookahead_map|739|725|40.6%|0 / 0|
|oscillation_map|338|346|58.6%|0 / 0|
|narrow_straight_blue|1403|279|100.0%|0 / 0|
|narrow_straight_packed|1471|399|100.0%|0 / 0|
|narrow_s|148|104|46.4%|55 / 11|
|narrow_u|163|98|68.5%|45 / 9|

窄蓝冰与浮冰直道的新 W tick 占空均为 100%，S 为 0，完整船体离冰为 0。原先 W tick 占空分别只有约 14.6% 和 24.6%。

全部 17 场景总用时减少 27.0%。主要地图总用时 4066 → 4124（增加 1.4%），保留了复杂弯道的安全余量，未把所有地图都宣称为更快。

## 验证与边界

- 现有 controller_regression.py 的十项驾驶回归全部通过，未改动其断言。
- 新增 controller_metrics.py：17 场景全部完成；每个场景重复运行的逐 tick 按键和位置、速度、yaw、omega、friction 严格相同；导出 0.2 tick 序列重放也逐 tick 严格相同。
- 主要地图中 boundary、hairpin、lookahead、oscillation 完整船体离冰均为 0。混合地图含原有干地缺口，离冰 333 → 321；其中路线中心完整船体安全而船偏离冰面的 tick 从 18 → 0。
- 极窄的 3 格弯道仍有船体边角短暂触及干地：窄 S 弯 55 → 11，窄 U 弯 45 → 9；这版减少而没有完全消除该现象。
- 预弯公式、宽度探测、预瞄连线和累计转向预报均是反馈控制近似；验证范围为本页面水平平铺冰面仿真。

复现：

```powershell
python controller_regression.py --headless
python controller_metrics.py --verify --baseline .controller-validation/baseline.json --output .controller-validation/final.json --traces .controller-validation/final-traces
```

逐 tick 证据保存在 .controller-validation/final-traces；原始源码与基线数据保存在同目录，供复核。
