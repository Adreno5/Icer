# Icer 优化前后对照

数据为**网页实验场**的完整物理 tick 回放，不是 Minecraft 客户端的实车录像。35 个测试场景中，22 个更快、8 个用时相同、5 个更慢；五张主图逐图同时改善完赛用时和横向误差。

![五张主图的逐图用时和横向误差](01-five-tracks.png)

![同一宽 U 弯的两条航迹及横向误差，对照共同的路线弧长](02-wide-u.png)

宽 U 弯对应 `wide_u_cut`。左图按相同比例绘制世界 X/Z 坐标，淡绿色为实际冰面；右图的阴影是路线中间两个弯曲段。三角形和圆圈分别标出两版各自最大的横偏，不一定出现在同一位置。RMS 是所有实际 tick 的横偏均方根；统计五图时按每版各自的实测 tick 数加权。

## 复现

在实验场根目录运行 `python harness/plot-comparison.py`。需要 Node、Python、Matplotlib、NumPy 和中文字体。生成器仅重绘本目录的两张 PNG，不覆盖已签名的[逐图报告](../reports/final/REPORT.md)。

[数据提取](../chart-data.mjs)核对[原始基线](../baselines/original.json)、[最终报告](../reports/final/lab.json)与[报告清单](../reports/final/summary.json)。宽 U 弯两组轨迹均从已保存的起点和按键带，用同一个原版物理步进函数重放，并逐版核对状态流 SHA-256、最大横偏和 RMS 后才出图。
