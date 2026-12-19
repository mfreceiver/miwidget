package com.mar.miwidget.data

import java.time.LocalDate
import java.time.ZoneId

/** 某一天的一次具体时段。[start]/[end] 为 epoch ms，区间左闭右开。 */
data class PeriodSlot(
    val period: Period,
    val start: Long,
    val end: Long,
)

/**
 * 公交时段表（已停用自动调度）。行程不再有时窗与自动化开关：到站提醒由前台关注（BusTrackingService）承担，
 * 桌面 / 弹窗只在用户打开或手动刷新时查询。这里仅保留时段几何（[slotOn]）供快照归属键使用。
 */
object UiSchedule {

    /**
     * [date] 当天 [period] 的具体时刻。未设时点的行程没有固定时点：以 [now]（选定时刻）作为 start。
     * 没有时窗，[PeriodSlot.end] 与 [start] 相等。
     */
    fun slotOn(
        date: LocalDate,
        period: Period,
        zone: ZoneId = ZoneId.systemDefault(),
        now: Long = System.currentTimeMillis(),
    ): PeriodSlot {
        val h = period.hour
        val m = period.minute
        val start = if (h != null && h in 0..23 && m != null && m in 0..59) {
            date.atTime(h, m).atZone(zone).toInstant().toEpochMilli()
        } else now
        return PeriodSlot(period, start, start)
    }

    /** 选择键是否仍可用：自动调度停用后只要求起点为正（持久化键合法）。 */
    internal fun isSelectableSlot(period: Period, start: Long, now: Long, zone: ZoneId): Boolean = start > 0
}
