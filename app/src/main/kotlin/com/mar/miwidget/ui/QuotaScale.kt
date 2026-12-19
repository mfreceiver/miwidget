package com.mar.miwidget.ui

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * 额度格色标——照搬 miscreen `ui/day/QuotaScale.kt` 的「用量区色彩 VI」（R2，2026-10-16 批准），
 * 真值是 OKLCH 分段映射 + 色域二分的 101 个 sRGB 定值，亮暗两主题同值。
 *
 * 静止态禁止插值 / 运行时色彩转换，取值必须是 101 个定值之一；仅刷新后的 1s 过渡帧允许在相邻两个
 * 表值之间插值（Float 重载），过渡终点回到表值。
 *
 * - 用量填充：整数已用百分比查表；≥100 → 终态紫墨 [TERMINAL_COLOR]；
 * - 时间进度（外框 / 刻线芯）：整数已过百分比查同一张表，**永不紫墨**（100 = #960330 深红）；
 * - 填充区文字前景：0–91 近黑 [FILL_INK]、92 起白（对实际填充取更高对比者，黄档禁白字）。
 *
 * 0–50 传统绿克制、50–75 转暖、75–99 黄橙朱红深红加速；不要求亮度单调。桌面 Glance 组件暂不使用本表。
 */
object QuotaScale {
    /** 耗竭终态紫墨（used ≥ 100），亮暗同值。 */
    const val TERMINAL_COLOR: Int = 0xFF30213F.toInt()

    /** 填充区配对前景：近黑。 */
    const val FILL_INK: Int = 0xFF050505.toInt()

    /** 填充区配对前景从此百分比起改用白。 */
    const val FILL_WHITE_FROM: Int = 92

    /** 旧值（stale / 整包过期）的填充灰：与 4×1 位图条的 `Tone.SEC` 同值，深浅轨道上均可辨，配近黑前景。 */
    const val MUTED_FILL: Int = 0xFF787E8C.toInt()

    private val SCALE_COLORS = intArrayOf(
        0xFF008A23.toInt(), 0xFF008A23.toInt(), 0xFF008A22.toInt(), 0xFF008A21.toInt(), 0xFF008A21.toInt(), 0xFF008B20.toInt(),
        0xFF008B1F.toInt(), 0xFF008B1F.toInt(), 0xFF008B1E.toInt(), 0xFF008B1D.toInt(), 0xFF008B1C.toInt(), 0xFF008C1C.toInt(),
        0xFF008C1B.toInt(), 0xFF018C1A.toInt(), 0xFF028C1A.toInt(), 0xFF048C1A.toInt(), 0xFF068C1A.toInt(), 0xFF078C19.toInt(),
        0xFF098C19.toInt(), 0xFF0B8C19.toInt(), 0xFF0C8C19.toInt(), 0xFF0E8D19.toInt(), 0xFF0F8D18.toInt(), 0xFF108D18.toInt(),
        0xFF128D18.toInt(), 0xFF138D18.toInt(), 0xFF158D17.toInt(), 0xFF168D17.toInt(), 0xFF188E17.toInt(), 0xFF198E17.toInt(),
        0xFF1B8E16.toInt(), 0xFF1C8E16.toInt(), 0xFF1D8E16.toInt(), 0xFF1F8F15.toInt(), 0xFF208F15.toInt(), 0xFF218F15.toInt(),
        0xFF228F15.toInt(), 0xFF238F14.toInt(), 0xFF259014.toInt(), 0xFF269014.toInt(), 0xFF279013.toInt(), 0xFF289013.toInt(),
        0xFF299013.toInt(), 0xFF2A9113.toInt(), 0xFF2B9112.toInt(), 0xFF2C9112.toInt(), 0xFF2D9112.toInt(), 0xFF2E9111.toInt(),
        0xFF2F9211.toInt(), 0xFF2F9211.toInt(), 0xFF309210.toInt(), 0xFF3E950B.toInt(), 0xFF4A9705.toInt(), 0xFF549A00.toInt(),
        0xFF5E9D00.toInt(), 0xFF689F00.toInt(), 0xFF71A200.toInt(), 0xFF7AA400.toInt(), 0xFF82A700.toInt(), 0xFF8AAA00.toInt(),
        0xFF92AC00.toInt(), 0xFF99AE00.toInt(), 0xFFA0B000.toInt(), 0xFFA6B200.toInt(), 0xFFADB400.toInt(), 0xFFB3B600.toInt(),
        0xFFBAB800.toInt(), 0xFFC0BA00.toInt(), 0xFFC7BC00.toInt(), 0xFFCDBE00.toInt(), 0xFFD4C000.toInt(), 0xFFDBC100.toInt(),
        0xFFE1C200.toInt(), 0xFFE8C300.toInt(), 0xFFEFC302.toInt(), 0xFFF5C40D.toInt(), 0xFFF7BD00.toInt(), 0xFFF8B600.toInt(),
        0xFFF9AF00.toInt(), 0xFFFAA800.toInt(), 0xFFFBA100.toInt(), 0xFFFA9800.toInt(), 0xFFF98F00.toInt(), 0xFFF98500.toInt(),
        0xFFF97B00.toInt(), 0xFFF97000.toInt(), 0xFFF86600.toInt(), 0xFFF75A00.toInt(), 0xFFF74B00.toInt(), 0xFFF43E10.toInt(),
        0xFFF12E1D.toInt(), 0xFFE92822.toInt(), 0xFFE12126.toInt(), 0xFFD91B2A.toInt(), 0xFFD1132C.toInt(), 0xFFC9092E.toInt(),
        0xFFBE042F.toInt(), 0xFFB3002F.toInt(), 0xFFA70030.toInt(), 0xFF9C002F.toInt(), 0xFF960330.toInt(),
    )

    /** 连续色标：pct 夹紧 [0,100] 后查表。 */
    fun scaleColor(pct: Int): Int = SCALE_COLORS[pct.coerceIn(0, 100)]

    /**
     * 过渡帧色标：pct 夹紧 [0,100]；落在表值上直接返回该值（整数输入与 [scaleColor] 逐位相同），
     * 其余在相邻两个表值之间按通道线性插值（alpha 固定 FF，通道四舍五入）。
     * 仅用于刷新后的 1s 过渡，静止态必须走整数重载。
     */
    fun scaleColor(pct: Float): Int {
        // NaN 视作 0：解析器会滤掉非有限值，这里只是不让 toInt 把它悄悄落到表首。
        val clamped = if (pct.isNaN()) 0f else pct.coerceIn(0f, 100f)
        val lo = floor(clamped).toInt()
        val hi = ceil(clamped).toInt()
        if (lo == hi) return SCALE_COLORS[lo]
        return lerpChannels(SCALE_COLORS[lo], SCALE_COLORS[hi], clamped - lo)
    }

    /** 用量填充色：≥100 → 终态紫墨；否则查表。 */
    fun usedFillColor(usedPct: Int): Int = if (usedPct >= 100) TERMINAL_COLOR else scaleColor(usedPct)

    /**
     * 用量填充色（过渡帧）：≥100 → 终态紫墨；≤99 按 [scaleColor] 的 Float 重载查表 / 插值；
     * 99→100 这一段由表值 99 向紫墨按通道插值，动画跨越 100 时不再瞬跳。整数输入与 Int 重载逐位相同。
     */
    fun usedFillColor(usedPct: Float): Int {
        if (usedPct >= 100f) return TERMINAL_COLOR
        if (usedPct <= 99f) return scaleColor(usedPct)
        return lerpChannels(scaleColor(99), TERMINAL_COLOR, usedPct - 99f)
    }

    /** 两个不透明 sRGB 定值之间按通道线性插值（alpha 固定 FF，通道四舍五入）；t 不夹紧，由调用方保证 [0,1]。 */
    private fun lerpChannels(from: Int, to: Int, t: Float): Int {
        fun lerp(shift: Int): Int {
            val a = (from ushr shift) and 0xFF
            val b = (to ushr shift) and 0xFF
            return (a + (b - a) * t).roundToInt() and 0xFF
        }
        return (0xFF shl 24) or (lerp(16) shl 16) or (lerp(8) shl 8) or lerp(0)
    }

    /** 时间进度色：只走 0–100 色标，永不返回终态紫墨。 */
    fun elapsedColor(elapsedPct: Int): Int = scaleColor(elapsedPct)

    /** 填充区文字前景：与实际填充配对（≥92 白，终态亦白）。 */
    fun fillForegroundColor(usedPct: Int): Int =
        if (usedPct >= FILL_WHITE_FROM) 0xFFFFFFFF.toInt() else FILL_INK

    /** 填充区文字前景（过渡帧）：墨色随动画越过 [FILL_WHITE_FROM] 切换。 */
    fun fillForegroundColor(usedPct: Float): Int =
        if (usedPct >= FILL_WHITE_FROM) 0xFFFFFFFF.toInt() else FILL_INK
}
