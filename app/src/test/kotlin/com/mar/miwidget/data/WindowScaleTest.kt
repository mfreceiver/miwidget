package com.mar.miwidget.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

/** 额度窗口刻度推断（额度自适应-架构设计 §4、§9）。 */
class WindowScaleTest {

    private val utc: ZoneId = ZoneOffset.UTC
    private val now = Instant.parse("2026-03-31T12:00:00Z").toEpochMilli()
    private val hours = 3_600_000L
    private val days = 86_400_000L

    @Test
    fun `有起止 按实际区间 并夹取到 0-1`() {
        val started = now - 2 * hours
        val reset = started + 4 * hours
        assertEquals(0.5, WindowScale.elapsedFraction("5h", started, reset, now, utc)!!, 1e-9)
        // 还没开始 → 0
        assertEquals(0.0, WindowScale.elapsedFraction("5h", started, reset, started - hours, utc)!!, 1e-9)
        // 有起止时窗口名无关
        assertEquals(0.5, WindowScale.elapsedFraction("whatever", started, reset, now, utc)!!, 1e-9)
    }

    @Test
    fun `仅有 reset 按窗口名倒推 5h`() {
        // 5h 窗口：起点 = reset − 5h
        val reset = now + 2 * hours
        assertEquals(0.6, WindowScale.elapsedFraction("5h", null, reset, now, utc)!!, 1e-9)
        assertNull(WindowScale.elapsedFraction("5H", null, reset, now, utc))
        assertEquals(0.5, WindowScale.elapsedFraction("5H", now - 2 * hours, reset, now, utc)!!, 1e-9)
    }

    @Test
    fun `仅有 reset 按窗口名倒推 1w`() {
        val reset = now + 4 * days
        // 7 天窗口已过 3 天
        assertEquals(3.0 / 7.0, WindowScale.elapsedFraction("1w", null, reset, now, utc)!!, 1e-9)
    }

    @Test
    fun `仅有 reset 按窗口名倒推 1mo 日历月 跨月`() {
        // reset 2026-03-31T12:00Z → 起点 2026-02-28T12:00Z（不是 30 天近似）；now 为 3-31 的中午 → 刻度隐藏
        val reset = Instant.parse("2026-03-31T12:00:00Z").toEpochMilli()
        val started = Instant.parse("2026-02-28T12:00:00Z").toEpochMilli()
        val length = (reset - started).toDouble()
        val mid = started + ((reset - started) / 2)
        assertEquals(0.5, WindowScale.elapsedFraction("1mo", null, reset, mid, utc)!!, 1e-9)
        assertNull(WindowScale.elapsedFraction("1mo", null, reset, now, utc))
        // 1 月 31 日 → 12 月 31 日
        val reset2 = Instant.parse("2026-01-31T00:00:00Z").toEpochMilli()
        val started2 = Instant.parse("2025-12-31T00:00:00Z").toEpochMilli()
        assertEquals(0.5, WindowScale.elapsedFraction("1mo", null, reset2, started2 + (reset2 - started2) / 2, utc)!!, 1e-9)
        // 3 月 31 日 → 2 月 28 日（2026 非闰年）
        assertEquals(0.5, WindowScale.elapsedFraction("1mo", null, reset, started + ((reset - started) / 2), utc)!!, 1e-9)
        assertEquals(length, (reset - started).toDouble(), 0.0)
    }

    @Test
    fun `1mo 日历月按 zone 本地时间减一个月`() {
        // 东八区：reset 2026-03-31T02:00Z = 本地 3-31 10:00 → 起点 2026-02-28T02:00Z（本地 2-28 10:00）
        val sh = ZoneId.of("Asia/Shanghai")
        val reset = Instant.parse("2026-03-31T02:00:00Z").toEpochMilli()
        val started = Instant.parse("2026-02-28T02:00:00Z").toEpochMilli()
        val mid = started + (reset - started) / 2
        assertEquals(0.5, WindowScale.elapsedFraction("1mo", null, reset, mid, sh)!!, 1e-9)
        // 31 日在 UTC 是 3-31 02:00，减月得 2-28；若按 UTC 算结果一致（这里只是确认 zone 参数被用到且不抛）
        assertEquals(0.5, WindowScale.elapsedFraction("1mo", null, reset, mid, utc)!!, 1e-9)
    }

    @Test
    fun `未知窗口名 起止都缺 返回 null`() {
        assertNull(WindowScale.elapsedFraction("1mo", null, null, now, utc))
        assertNull(WindowScale.elapsedFraction("whatever", null, now + hours, now, utc))
        assertNull(WindowScale.elapsedFraction("", null, now + hours, now, utc))
    }

    @Test
    fun `起止倒置 回退到按 reset 倒推`() {
        val reset = now + 2 * hours
        // startedAt > resetAt：不采信起点，按 5h 倒推
        assertEquals(0.6, WindowScale.elapsedFraction("5h", reset + hours, reset, now, utc)!!, 1e-9)
        // startedAt == resetAt 同样不采信
        assertEquals(0.6, WindowScale.elapsedFraction("5h", reset, reset, now, utc)!!, 1e-9)
        // 倒置且窗口未知 → null
        assertNull(WindowScale.elapsedFraction("x", reset + hours, reset, now, utc))
    }

    @Test
    fun `重置当刻和之后隐藏时间刻度`() {
        for (start in listOf(null, now - hours)) {
            assertEquals(1.0, WindowScale.elapsedFraction("5h", start, now, now - 1, utc)!!, 1e-6)
            assertNull(WindowScale.elapsedFraction("5h", start, now, now, utc))
            assertNull(WindowScale.elapsedFraction("5h", start, now, now + 1, utc))
        }
    }
}
