# Icer 纯数据 Harness

从仓库根目录运行。Node 只用内置模块，不启动浏览器，不依赖 Python、TF 或网络。正式三页结果见 [最终报告](reports/final/REPORT.md)；[机器清单](reports/final/summary.json) 将每份成品绑定到其页面和文件 SHA-256。保留/提交范围见 [FILES.md](FILES.md)。浏览器 `quarter` 由真实 Edge/Playwright 单独验收，见[按页面指纹绑定的实测回执](data/browser-quarter.json)；它不是 Node 测量，页面换版不沿用。

## 重跑

```powershell
# 重跑已确认的成品。若网页作者更新，改传作者给出的新根页 SHA，不要从待测页自取作凭证。
$binding = (Get-Content -Raw harness/reports/final/summary.json | ConvertFrom-Json).binding
node harness/final-report.mjs --run --expect-root-sha256 $binding.expectedRootSha256 --expect-website-sha256 $binding.expectedWebsiteSha256

# 快速迭代：不写正式目录。单选下面任一对的任一端会自动带上另一端。
node harness/icer-harness.mjs --list
node harness/icer-harness.mjs --html index.html --case primary --compare
node harness/icer-harness.mjs --html index.html --case equivalence --compare
$out = Join-Path 'harness/tmp' 'local-run.json'
node harness/icer-harness.mjs --html index.html --case all --output $out
node harness/icer-harness.mjs --html index.html --case bend_kick_left --replay $out
node harness/icer-harness.mjs --html index.html --strict-pareto --compare
```

`--case` 可重复或逗号分隔：`primary` 5 图、`legacy` 12 图、`generated` 18 图，共 **35** 图；还有 `equivalence`、`transforms`、`disturbance` 子集。`--compare` 打印逐图、配对和汇总指标的原版值、实测值、绝对差、百分比、角色；不传也会写入 JSON。零基线的百分比为 `null`。`--compare OTHER.json` 追加对照，不替换验收基线。`--output` 仅接受 Harness 目录内的 JSON，不可覆盖输入、基线、fixtures、原始快照或正式报告。

`final-report.mjs --init` 仅用于**尚未测量**的交付：只写 `PENDING`，不能重置已有成品。`--run` 一次读取三页和共享 `icer-guidance.js`，先校验确认的根 HTML 原始字节和两独立网页共用的发行 SHA，核对每页内联 JS（含权重）和根页物理常量，再对冻结字节各自运行全套。保存前复核输入未变。三页的同名地图还要逐一比对 fixture、初态、tape、逐 tick WASD 与整条状态流。三页既不复用物理结果，也不读取临时候选 JSON。真实失败照实写入；错指纹、不同步或测量期间换版不会替换成品。`summary.json` 最后写入，记录三个逐页 JSON 的字节 SHA。

## 哪些是门槛

| 范围 | 默认验收 |
|---|---|
| 五主图 | 各图 tick 严格减少、RMS 横偏严格降低（排除 1e-9 格噪声）、离冰不增加；另查五图总时间、按 tick 加权 RMS 和总离冰。单图退步不可由别图抵扣。 |
| 全部 35 图 | 真正完赛，时钟完整，原生按键开环回放与独立闭环重复一致。船底不全在冰、全干、船心在干地、路线垂足有完整冰面而船离冰分别不多于原版。没有原生安全选项时单独记账。满 W 直道可持平。 |
| 同坐标 tiles / stroke | `straight_blue_w6` 和 `bend_blue_w8` 各与其 `_tiles` 版本逐格同地形。完整初态、tick 数、导出 tape、解码后**每 tick 的实际 WASD**、**每 tick 八字段连续编码的 SHA-256** 均须完全相等；不以原版差距抵扣。 |
| 镜像 / 平移 | 单元格与整船接触相同，镜像交换 A/D。对 65 处路线/投影、64 tick 边缘混合接触和 64 tick 纯冰转向做物理对照。平移允许数值舍入；镜像按实际接触摩擦差、float32 角速度舍入和三角查表量化限制误差。历史变形 SHA 只供定位，不作相等门槛。 |
| 宽 U | 物理船位相对路线的峰值横偏 ≤ 1.375 格、RMS ≤ 0.6875 格，全程整船在冰上。旧 `apexZ < 18` 只报告。 |
| 高速 / 急入弯 | 验证过 500 / 200 格弧长时比此前峰值实际减速，每 tick 导出 WASD 经原生 step 重现，并核对世界速度冲量（≤ 1e-10）与整船安全。常规快弯保留直道峰速 > 2.5、峰值横偏 ≤ 0.5；急弯距离 < 3.1。`sqrt(.04*R)` 是稳态参照（R=100/40），历史 1.8 与最长 S 连按不是门槛。 |

`acceptancePassed` 是默认验收；`paretoPassed` 是严格逐指标对照；`passed` 是所选模式的退出结论。`--strict-pareto` 才额外阻断有明确好坏方向的时间、速度、横偏、峰值、接触、操舵等退步。全图按键数、历史偏好、可行的目标回缩次数不作为单向优化目标。所有统计均保留，不删困难图。

## 怎么测

- VM 执行目标 HTML 的真实内联几何、控制器、物理 `step` 和注册的 `auto-run` 处理器。只替代展示环境，不替代决策、地形或动力学；未知外部脚本报错。模拟时间 `tick / 20`。有效进度速度 = 净弧长进度 / 全部物理 tick，不把横滑累计为进度。RMS/峰值按船位在路线投影的法向分量计算，另记到路线的欧氏距离。整船按 1.375 格方形接触的所有单元格计量，不用摩擦或船心代替。
- `p` 是决定的可视目的地，`displayP` 是本帧点，允许安全滞后。独立的扫掠检测计算船底沿“当前船位→目标/显示点”的整段接触。检查显示点有限、在目标与路线弧长内且位于曲线上；分开记录已有干地、没有安全垂足、有可行替代却显示危险点和虚假安全声明。旧弦不安全时回缩是正确行为，核查 `lastSafeRetreat`，不要求目标永远单调。额外查询不应改变下一 tick 的按键或状态。Node 不冒充真实 RAF；已有浏览器 `quarter` 回归另外要求固定物理 tick 下出现安全前进的中间帧，三页命令另列在最终报告。
- 扰动在 tick 24–26 和 53–54 以公开 `lab.step` 实际注入。tape 保存原生初态、每段子步数和 WASD 位（1/2/4/8），另列注入时刻；开环回放不用控制器。状态 SHA 顺序为 `tick,x,z,vx,vz,yaw,omega,friction`，每项 IEEE float64 little-endian，零统一编码。单 tick 差异也会改变整条摘要。非有限值（含 JSON 化后的 `null`）、时钟不动、提前停止、超出 tick 上限或独立 worker 的墙钟超时均失败。

## 原版复现与自测

唯一基线：[original.json](baselines/original.json)，固定 35 图、8,581 tick。五主图 1,324 / 981 / 725 / 736 / 357 tick，合计 4,123 tick（206.15 秒），加权 RMS 1.31013，船底不全在冰 322 tick，其中全干 296 tick。原版在新贴线门槛下的不合格项照实保留；原版基线不是放宽新验收的理由。

```powershell
node harness/restore-baseline.mjs
$original = Join-Path 'harness' (Get-Content -Raw harness/baselines/original.json | ConvertFrom-Json).snapshot
node harness/icer-harness.mjs --html $original --replay harness/baselines/original.json
node --test harness/icer-harness.test.mjs harness/final-report.test.mjs
node harness/check-browser-oracle.mjs
```

恢复助手只读外层仓 `27fcd32:index.html`，先验 LF blob `5b546081da56b6a6aa89cce3c2865ca5334f268af4fd1d2242a18193d88e44a0`，再重建原工作区 CRLF 字节并核对快照 `3de901bf3e31f8b89166cb4c933cbbb7ac715a19c4f23c6d3428b6b61349ffe0`。手动取 blob 可试 `git show --output=<temp.html> 27fcd32:index.html`，务必核对文件非空及其 SHA；不要用旧 PowerShell 的 `>` 重定向文本。日常基准不调用 Git。可选的浏览器历史归档交叉核验读仓库已有原版记录：17 图、6,253 tick 的八字段和 WASD、68 个汇总指标，**不是**本版浏览器动画成绩。
