package com.mar.miwidget.ui

import com.mar.miwidget.data.ResetHint
import com.mar.miwidget.data.WaitLabels
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt

/**
 * 文本格式化与预截断（§8.2、§1-6）。全部纯函数，可 JVM 单测。
 *
 * "禁用双冒号"按 §1-6 最保守解释：时间只出 `HH:mm`（从不出秒），字段间用 ` · ` 而非「标签：值」，
 * 且所有上屏文本经 [safe] 兜底折叠 `::`。
 */
object Fmt {
    private val HHMM: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")
    private val MMDD_HHMM: DateTimeFormatter = DateTimeFormatter.ofPattern("MM-dd HH:mm")
    private val WEEKDAYS = arrayOf("周一", "周二", "周三", "周四", "周五", "周六", "周日")

    /** 省略号（预截断尾标）。 */
    const val ELLIPSIS: String = "…"

    /** 字段分隔符（§1-6：不用「标签：值」）。 */
    const val SEP: String = WaitLabels.SEP

    /** epoch ms → `HH:mm`。 */
    fun hhmm(ms: Long, zone: ZoneId): String = HHMM.format(Instant.ofEpochMilli(ms).atZone(zone))

    /**
     * 绝对时刻：与 [now] 同一天 → `HH:mm`，否则 `MM-dd HH:mm`（过去与未来时刻通用）。
     * 跨过本地午夜的「日期缩成时分」只是变短，旧文案仍然准确；桌面不为此单独安排重绘（见 `ResetHint`）。
     */
    fun absoluteLabel(ms: Long, now: Long, zone: ZoneId): String {
        val sameDay = Instant.ofEpochMilli(ms).atZone(zone).toLocalDate() ==
            Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        return if (sameDay) hhmm(ms, zone) else MMDD_HHMM.format(Instant.ofEpochMilli(ms).atZone(zone))
    }

    /**
     * 额度重置提示（弹窗与桌面共用同一规则，0.9.0）：距 [now] ≥ 24h → 剩余 `n天`（向下取整）；
     * 24h 内 → 重置的**绝对时刻**（同天 `HH:mm`，跨天 `MM-dd HH:mm`）；
     * 已到重置时刻 → null（不显示，与刻度同时隐藏）。桌面重绘时刻见 [com.mar.miwidget.data.ResetHint]。
     */
    fun resetHint(ms: Long, now: Long, zone: ZoneId): String? {
        val remaining = ms - now
        if (remaining <= 0) return null
        if (remaining >= ResetHint.DAY_MS) return "${remaining / ResetHint.DAY_MS}天"
        return absoluteLabel(ms, now, zone)
    }

    /** 过去时刻（上游数据时间 / 查询时刻）：同天 `HH:mm`，否则 `MM-dd HH:mm`。 */
    fun pastLabel(ms: Long, now: Long, zone: ZoneId): String = absoluteLabel(ms, now, zone)

    /** 绝对到站时刻，跨日保留日期。 */
    fun arrivalLabel(predictedAt: Long, now: Long, zone: ZoneId): String =
        "预计 ${pastLabel(predictedAt, now, zone)} 到"

    fun queryAge(queriedAt: Long, now: Long): String {
        val minutes = ((now - queriedAt) / 60_000L).coerceAtLeast(0)
        return when {
            minutes == 0L -> "刚刚查询"
            minutes < 60 -> "$minutes 分钟前查询"
            minutes < 24 * 60 -> "${minutes / 60} 小时前查询"
            else -> "${minutes / (24 * 60)} 天前查询"
        }
    }

    /** epoch ms → `周一`…`周日`（§7.7 / §8.5 下一时段必须带星期）。 */
    fun weekday(ms: Long, zone: ZoneId): String =
        WEEKDAYS[Instant.ofEpochMilli(ms).atZone(zone).dayOfWeek.value - 1]

    /** 时:分 → `HH:mm`（时段表用）。 */
    fun clock(hour: Int, minute: Int): String =
        "${hour.toString().padStart(2, '0')}:${minute.toString().padStart(2, '0')}"

    /** 行程时点；未设时点 → `-`。 */
    fun clockOrDash(hour: Int?, minute: Int?): String =
        if (hour != null && minute != null) clock(hour, minute) else "-"

    /** 候车分钟 = round(travelTime / 60)（§5.2：着色与显示共用取整后的值）。 */
    fun waitMinutes(travelTimeSec: Int): Int = (travelTimeSec / 60.0).roundToInt()

    /** 候车列文本：0 →「进站」，否则「N分」（§5.2）。 */
    fun waitLabel(minutes: Int): String = WaitLabels.waitLabel(minutes)

    /** 百分比取整显示（四舍五入）。 */
    fun pct(value: Double): Int = value.roundToInt()

    /** 单字符显示宽度：CJK / 全角 1 单位，ASCII 与拉丁、短横 0.55 单位（§8.2）。 */
    fun unit(c: Char): Float =
        if (c.code < 0x0300 || c in '\u2010'..'\u2015') 0.55f else 1f

    /** 字符串显示宽度（单位同 [unit]）。 */
    fun width(s: String): Float {
        var w = 0f
        for (c in s) w += unit(c)
        return w
    }

    /** 超预算时截到"预算 − 1"再加 `…`（§8.2）；预算内原样返回。 */
    fun fit(s: String, budget: Float): String {
        if (width(s) <= budget) return s
        val sb = StringBuilder()
        var w = 0f
        for (c in s) {
            val u = unit(c)
            if (w + u > budget - 1f) break
            sb.append(c)
            w += u
        }
        return sb.append(ELLIPSIS).toString()
    }

    /** 折叠任何 `::`（§1-6 第③条兜底）；所有 Text 上屏前都经过这里。 */
    fun safe(s: String): String {
        var r = s
        while ("::" in r) r = r.replace("::", ":")
        return r
    }
}
