package com.mar.miwidget.data

import com.mar.miwidget.config.TripConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * UiSchedule：只保留时段几何（[UiSchedule.slotOn]，无时窗 → end == start）与键可用性判定（[UiSchedule.isSelectableSlot]）。
 */
class ScheduleTest {

    private val zone: ZoneId = ZoneId.of("Asia/Shanghai")
    private val monday = LocalDate.of(2026, 11, 2) // 周一

    private fun ms(date: LocalDate, h: Int, m: Int, s: Int = 0, millis: Long = 0): Long =
        ZonedDateTime.of(date.atTime(h, m, s), zone).toInstant().toEpochMilli() + millis

    @Test
    fun `slotOn 定时行程取当日时点 且 end 等于 start`() {
        val slot = UiSchedule.slotOn(monday, TestPeriods.COMMUTE_AM, zone)
        assertEquals(TestPeriods.COMMUTE_AM, slot.period)
        assertEquals(ms(monday, 7, 20), slot.start)
        assertEquals(slot.start, slot.end)
        assertEquals(slot, UiSchedule.slotOn(monday, TestPeriods.COMMUTE_AM, zone, ms(monday, 23, 0))) // 与 now 无关
    }

    @Test
    fun `未定时行程 slotOn 以选定时刻为 start 且 end 相等`() {
        val untimed = Period("u", "手动", null, null)
        val now = ms(monday, 10, 5)
        val slot = UiSchedule.slotOn(monday, untimed, zone, now)
        assertEquals(now, slot.start)
        assertEquals(now, slot.end)
    }

    @Test
    fun `isSelectableSlot 只要求起点为正`() {
        val period = TestPeriods.COMMUTE_AM
        val now = ms(monday, 7, 25)
        assertTrue(UiSchedule.isSelectableSlot(period, 1L, now, zone))
        assertTrue(UiSchedule.isSelectableSlot(period, ms(monday, 7, 20), now, zone))
        // 时窗已取消：起点在"窗口"之外（很久以前 / 未来）同样可选
        assertTrue(UiSchedule.isSelectableSlot(period, now - 26 * 3600_000L, now, zone))
        assertTrue(UiSchedule.isSelectableSlot(period, now + 24 * 3600_000L, now, zone))
        // 未定时行程也一样
        assertTrue(UiSchedule.isSelectableSlot(Period("u", "手动"), now, now, zone))
        // 只有非正起点（未持久化 / 非法键）不可选
        assertFalse(UiSchedule.isSelectableSlot(period, 0L, now, zone))
        assertFalse(UiSchedule.isSelectableSlot(period, -1L, now, zone))
    }

    @Test
    fun `toPeriod 保留时点标注或置空`() {
        assertEquals(TestPeriods.COMMUTE_AM, TestPeriods.trips[0].toPeriod())
        assertEquals(false, TripConfig(id = "u", name = "手动").toPeriod().timed)
    }
}
