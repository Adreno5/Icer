package adreno.turneler.navigation

import kotlin.math.round

/** Search budgets and preferences only. Hull, impulses and contact tolerances are fixed. */
enum class IcerParameter(
    val group: String, val label: String, val description: String,
    val default: Double, val minimum: Double, val maximum: Double, val step: Double,
    val unit: String = "",
) {
    PATH_NODE_BUDGET("路线搜索", "搜索节点上限", "每次最多检查多少个半格位置。复杂路口可以调高，耗时也会增加。", 8192.0, 512.0, 65536.0, 1.0),
    FORWARD_PREFERENCE("路线搜索", "岔路直行偏好", "有多条通路时，优先沿实际来向继续走。遇到死路仍会提前转弯。", 0.65, 0.0, 1.0, 0.05),
    ICE_PREFERENCE("路线搜索", "优先低阻力冰面", "比较船底实际接触的冰面。数值越大越愿意换到滑行损耗更小的路线，设为 0 关闭。", 18.0, 0.0, 60.0, 1.0),
    PASSAGE_COST("路线跟踪", "提前绕障", "预判照现在的速度滑到窄口会偏多少，提前向安全侧转向。", 6.0, 0.0, 24.0, 0.5),
    BANK_COST("路线搜索", "靠岸代价", "越大越偏好远离冰面边缘的路线。", 8.0, 0.0, 24.0, 0.5),
    PARTIAL_COST("路线搜索", "探出冰面代价", "提高船底探出冰道路面的路线代价。只有预演过落冰的路线才允许腾空。", 2.0, 0.0, 10.0, 0.1),
    DROP_DEPTH("路线搜索", "向下找冰", "在断口附近向下扫描多少格。设为 0 只看当前冰面。", 12.0, 0.0, 32.0, 1.0, " 格"),
    LANDING_TICKS("按键规划", "落地检查", "落冰后继续试算多少刻，防止刚碰到冰就滑进坑里。", 4.0, 1.0, 10.0, 1.0, " 刻"),
    SMOOTH_PASSES("路线搜索", "平滑次数", "让相邻路段衔接更平顺。每次都检查能否安全通过。", 6.0, 0.0, 16.0, 1.0),
    CURVATURE_SPAN("弯道制动", "弯道采样半径", "用前后多远的路线估算弯度。数值大时对局部锯齿更宽容。", 4.0, 0.5, 8.0, 0.5, " 格"),
    BRAKE_RESERVE("弯道制动", "制动推力比例", "估算入弯前能用来减速的推力比例。调低会更早准备。", 0.85, 0.1, 1.0, 0.05),
    WALL_REACH("弯道制动", "探墙距离", "沿路线方向寻找能全程压冰到达的阻挡面，供借墙减速时参考。", 48.0, 4.0, 72.0, 1.0, " 格"),
    BRAKE_WEIGHT("弯道制动", "制动余量", "提高超过可行入弯速度的代价，给转向留出时间。", 14.0, 0.0, 40.0, 0.5),
    BRAKE_SQUARED("弯道制动", "高速入弯代价", "速度超过弯道建议值越多，制动倾向越强。", 24.0, 0.0, 60.0, 0.5),
    PLAN_TICKS("按键规划", "前瞻长度", "每次最多向前试算多少刻。游戏每秒运行 20 刻。", 54.0, 3.0, 54.0, 1.0, " 刻"),
    BEAM_WIDTH("按键规划", "保留方案数", "每轮保留多少种驾驶方案。较高时更容易找到反打时机。", 72.0, 4.0, 72.0, 1.0),
    HEADING_BINS("按键规划", "方向分组数", "将一整圈分为几组。分组越多，越能区分接近的船头朝向。", 24.0, 4.0, 72.0, 1.0),
    HEADING_QUOTA("按键规划", "每组优先名额", "每个方向优先保留几个方案。剩余名额按总分分配。", 5.0, 1.0, 72.0, 1.0),
    PLAN_REUSE("按键规划", "连续执行上限", "实测与预期完全相符时一份计划最多执行多少刻。出现偏差立即重算。", 9.0, 1.0, 9.0, 1.0, " 刻"),
    AIM_TICKS("按键规划", "转向预判", "估算保持惯性滑行后，船头还需要朝哪个方向发力。", 13.0, 1.0, 27.0, 1.0, " 刻"),
    YAW_LEAD("按键规划", "余转预判", "用剩余转速预估船头朝向，帮助提前反打。", 5.0, 0.0, 12.0, 1.0, " 刻"),
    OFFSET_COST("路线跟踪", "累计偏移代价", "离开引导线越久，扣分越多。", 0.2, 0.0, 2.0, 0.01),
    WALL_OFFSET_COST("路线跟踪", "借墙偏移代价", "有可达阻挡面时的偏移代价，调低允许更灵活的走线。", 0.012, 0.0, 0.5, 0.001),
    DRAG_COST("路线跟踪", "低滑度代价", "减少经过速度损失大的地面。引导线本身也不够滑时，按本刻移动距离计算，最多按一格算。", 2.5, 0.0, 10.0, 0.1),
    DRAG_THRESHOLD("路线跟踪", "滑度门槛", "接触地面的速度保留比例低于此值时，计入低滑度代价。", 0.97, 0.0, 1.0, 0.001),
    ALONG_WEIGHT("路线跟踪", "出口速度收益", "鼓励船在转弯后沿路线方向加速。", 5.0, 0.0, 15.0, 0.1),
    DISTANCE_COST("路线跟踪", "末端偏移代价", "降低试算结束时偏离路线的距离。", 0.8, 0.0, 4.0, 0.05),
    MISS_COST("路线跟踪", "惯性偏移代价", "抑制继续滑行后预计出现的横向偏差。", 0.8, 0.0, 4.0, 0.05),
    DRIFT_COST("路线跟踪", "横漂代价", "减少侧向滑动速度。", 1.4, 0.0, 6.0, 0.1),
    AIM_WEIGHT("路线跟踪", "船头方向收益", "鼓励先把船头转向下一次需要发力的方向。", 1.6, 0.0, 6.0, 0.1),
    AIM_SOFTENING("路线跟踪", "小偏差缓冲", "预计落点接近目标时，调大可减少为小偏差转头的倾向。", 0.2, 0.01, 2.0, 0.01, " 格²"),
    SPIN_COST("路线跟踪", "余转代价", "减少留到下一段的角速度。", 0.008, 0.0, 0.05, 0.001),
    ARRIVAL_COST("路线跟踪", "过线偏移代价", "在接近终点时兼顾通过时间和横向偏移。", 2.0, 0.0, 8.0, 0.1);

    val key = name.lowercase(java.util.Locale.ROOT)
    fun sanitize(value: Double?): Double {
        val finite = value?.takeIf { it.isFinite() }?.coerceIn(minimum, maximum) ?: default
        return if (step == 1.0) round(finite) else finite
    }
}

class IcerSettings(values: Map<String, Double> = emptyMap()) {
    private val entries = DoubleArray(IcerParameter.entries.size) { index ->
        val param = IcerParameter.entries[index]
        param.sanitize(values[param.key])
    }.apply {
        val reuse = IcerParameter.PLAN_REUSE.ordinal
        this[reuse] = minOf(this[reuse], this[IcerParameter.PLAN_TICKS.ordinal])
    }

    operator fun get(parameter: IcerParameter) = entries[parameter.ordinal]
    fun int(parameter: IcerParameter) = this[parameter].toInt()
    fun toMap() = IcerParameter.entries.associate { it.key to this[it] }

    companion object { val DEFAULT = IcerSettings() }
}
