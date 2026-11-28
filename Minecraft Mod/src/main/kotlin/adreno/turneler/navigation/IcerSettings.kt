package adreno.turneler.navigation

/** Route generation and history settings. Vanilla thrust, yaw acceleration and the hull footprint are never settings. */
enum class IcerParameter(
    val group: String, val label: String, val description: String,
    val default: Double, val minimum: Double, val maximum: Double, val step: Double,
    val unit: String = "",
) {
    COARSE_STEP("路线生成", "扫描步长", "常规路线扫描的前进距离。减小可提高精度。", 3.0, 0.75, 6.0, 0.25, " 格"),
    FINE_STEP("路线生成", "精细扫描步长", "常规扫描被截断时，用更短的步长重试。", 1.5, 0.25, 3.0, 0.25, " 格"),
    BEAM("路线生成", "候选路线数", "每轮保留的路线数。越大越容易发现弯道，也越耗时。", 12.0, 4.0, 32.0, 1.0),
    WIDTH_LIMIT("路线生成", "两侧探测范围", "测量冰面宽度时，向每侧探测的最大距离。", 8.0, 2.0, 16.0, 0.5, " 格"),
    HISTORY_TICKS("路线历史", "路线平均窗口", "按真实 tick 对齐原始路线并取平均。路径点参与满窗口后固定，仅更新后方未稳定路线。1 表示仅使用新路线。", 20.0, 1.0, 40.0, 1.0, " tick"),
    HISTORY_SPACING("路线历史", "路线平均点距", "沿未稳定的新路线按弧长取对应点的间隔。", 1.0, 0.5, 3.0, 0.1, " 格");

    val key: String get() = name.lowercase(java.util.Locale.ROOT)
    fun sanitize(value: Double?): Double {
        val finite = if (value != null && value.isFinite()) value.coerceIn(minimum, maximum) else default
        return if (step == 1.0) kotlin.math.round(finite).coerceIn(minimum, maximum) else finite
    }
}

/** Immutable per-decision snapshot; editing the UI cannot mutate a worker's settings. */
class IcerSettings(values: Map<String, Double> = emptyMap()) {
    private val values = IcerParameter.entries.associateWith { it.sanitize(values[it.key]) }.toMutableMap().apply {
        this[IcerParameter.FINE_STEP] = minOf(getValue(IcerParameter.FINE_STEP), getValue(IcerParameter.COARSE_STEP))
    }.toMap()

    operator fun get(parameter: IcerParameter): Double = values.getValue(parameter)
    fun int(parameter: IcerParameter): Int = this[parameter].toInt()
    fun toMap(): Map<String, Double> = values.entries.associate { it.key.key to it.value }

    companion object { val DEFAULT = IcerSettings() }
}
