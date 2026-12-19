package com.mar.miwidget.data

import java.time.Instant
import java.time.ZoneId

/**
 * 窗口刻度的单一来源（额度自适应-架构设计 §4）：已过比例 0..1，无法确定 → null（不画刻度）。
 * 到达或超过重置时刻时隐藏刻度。重置前按以下顺序处理：
 * 1. 有起点有重置且起点 < 重置 → `(now - 起点) / (重置 - 起点)` 夹到 [0, 1]，任何窗口名都适用；
 * 2. 否则只有重置时刻且窗口名已知 → 起点由重置时刻倒推：`5h` −5 小时、`1w` −7 天、
 *    `1mo` 同一时刻减一个日历月（`resetAt.atZone(zone).minusMonths(1)`，不做 30 天近似）；
 * 3. 其他（未知窗口名、两者都缺、起止倒置且窗口未知）→ null。
 */
object WindowScale {
    private const val HOUR_MS = 3_600_000L
    private const val DAY_MS = 86_400_000L

    fun elapsedFraction(window: String, startedAt: Long?, resetAt: Long?, now: Long, zone: ZoneId): Double? {
        val reset = resetAt ?: return null
        if (now >= reset) return null
        val start = startedAt?.takeIf { it < reset } ?: startFromReset(window, reset, zone) ?: return null
        if (now <= start) return 0.0
        return (now - start).toDouble() / (reset - start)
    }

    /** 仅精确窗口键可倒推，允许上游用不同大小写定义独立窗口。 */
    private fun startFromReset(window: String, resetAt: Long, zone: ZoneId): Long? = when (window) {
        "5h" -> resetAt - 5 * HOUR_MS
        "1w" -> resetAt - 7 * DAY_MS
        "1mo" -> Instant.ofEpochMilli(resetAt).atZone(zone).minusMonths(1).toInstant().toEpochMilli()
        else -> null
    }
}
