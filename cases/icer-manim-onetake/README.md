# Icer · 让推力接住每一次漂移

用户选择「跟随同一艘船」的核心画面，并要求 Manim 动画风。
影片为 30 秒、1920×1080、30 fps，采用深色画布、矢量数学公式、几何构造与同一台跟随相机。
整段没有场景硬切，船体与冰道一直存在。声轨为原创程序合成，没有配音。

预览：打开 `comp.html?play`。视频：`Icer-连续几何动画.mp4`。

| 时间 | 画面与含义 | 延续对象 |
| --- | --- | --- |
| 0–3.45 s | 几何船体描画；真实控制器从第 0 tick 驶到第 83 tick，世界速度与船头分离 | 同一船体、船头矢量和世界速度 |
| 3.45–4.35 s | 暂停观察侧滑角 β；速度留在世界坐标系 | 船体与 β 弧 |
| 4.35–8.85 s | 相机拉远，投影 Q、预瞄 P 和 17 处整船冰面足迹依次展开 | 原船体、同一冰道与弦线 |
| 8.85–11.65 s | 35 个实际方向候选从船上辐射，收束为最佳 W 船头方向；展示速度与侧滑反馈公式 | 船体与选中的推力矢量 |
| 11.65–15.65 s | 最多 28 个预测船头角组成扇面，横向冲量进入累计阶梯曲线 | 推力矢量、预测角与 tick 轴 |
| 15.65–18.15 s | 在相同位置展开角速度曲线；真实无按键预测与 A/D 反馈预测对照 | 船体、预测扇面与轴 |
| 18.15–19.25 s | 计算图的位置沿连续弧线收成 W/A/S/D；镜头回到驾驶距离 | 原船体与计算节点 |
| 19.25–25.1 s | 真实第 83–346 tick 连续回放；按键、轨迹与每 tick 状态同步 | 同一船体、冰面与全部驶过轨迹 |
| 25.1–26.9 s | 从终点拉远到完整路线，字标在上方描画 | 终点船体与完整轨迹 |
| 26.9–30 s | 同一画面静止收尾 | 字标、轨迹和终点船体 |

## 真实数据

`capture.py` 使用项目 `index.html` 的公开 `iceBoatLab` 接口，在 `oscillation_map.json` 上运行当前控制器。
影片的船体轨迹由真实状态插值，公式与图表取自控制器的求解数据。
采集禁用墙钟物理推进，只通过 `autoTick()` 前进。
仿真从起点运行 346 tick 到终点，整船离冰 0 tick。
这一结果仅描述本次水平冰面仿真，不代表所有地图或服务器行为的保证。

第 83 tick 的累计占空请求为 85.4449239808523%，图中显示为 85.4%。
这是转向预测的累计 W 请求，不是整段行驶的 W 按键比例，也不是该 tick 最终连续推力。
实际回放仍使用真实离散按键，并保留按键组合、裸转向推力、世界速度、float32 船头与角速度更新。

## 复现

```powershell
python -X utf8 cases/icer-manim-onetake/capture.py
python -X utf8 cases/icer-manim-onetake/prepare.py
python -X utf8 C:/Users/Adreno/.agents/skills/onetake/scripts/look.py apply cases/icer-manim-onetake/look.json cases/icer-manim-onetake/comp.html --cjk cases/icer-manim-onetake/assets/NotoSansSC.ttf
python -X utf8 cases/icer-manim-onetake/score.py
python -X utf8 cases/icer-manim-onetake/qa.py
python -X utf8 C:/Users/Adreno/.agents/skills/onetake/scripts/render.py cases/icer-manim-onetake/comp.html --out cases/icer-manim-onetake/Icer-连续几何动画.mp4 --sfx cases/icer-manim-onetake/score.wav --workers 8 --gap 8 --samples-max 16
```

检查结果保存在 `qa.json`、`verification.txt` 与视频旁的 `.render.json`。
`qa.py` 检查整段离散物理回放、累计求解数值、非顺序 seek 的确定性、可见几何的有限坐标、601 个时刻的船体构图。
使用 onetake 的 `probe.py` / `verify_promo.py` 检查转场连续性、动画速度、构图、休止与音量。
所有帧为时间的纯函数；渲染使用 180° 快门，在多个时间点采样并在线性光中平均。

## 素材许可

数学 SVG 由 Matplotlib mathtext 创建。字体和 motion.js / 合成音效函数的许可位于 `assets/`。
onetake 为 Patrick 编写，采用 PolyForm Noncommercial 1.0.0；本项目保留对应许可文件。
声轨没有外部采样或下载歌曲。
