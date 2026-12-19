package com.mar.miwidget.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Instant
import java.time.ZoneId

/** Fmt.resetHint（额度弹窗重置提示：剩余天数 / 绝对时刻）测试。 */
class FmtTest {

    private val zone: ZoneId = ZoneId.of("Asia/Shanghai")

    // 1_700_000_000_000 = 2023-11-15 06:13:20 +08
    private val now: Long = 1_700_000_000_000L

    @Test
    fun `resetHint 24h 内显示重置的绝对时刻 同天不带日期 跨天带日期`() {
        assertEquals("07:00", Fmt.resetHint(now + 47 * 60_000L, now, zone))
        // 同天跨小时仍只出 HH:mm
        assertEquals("23:13", Fmt.resetHint(now + 17 * 3600_000L, now, zone))
        // 跨天带日期，与「几点重置」不再有歧义
        assertEquals("11-16 02:13", Fmt.resetHint(now + 20 * 3600_000L, now, zone))
        // 已到重置时刻 → 不显示
        assertNull(Fmt.resetHint(now, now, zone))
        assertNull(Fmt.resetHint(now - 1, now, zone))
    }

    @Test
    fun `pastLabel 同天时分 跨天带日期`() {
        assertEquals("06:10", Fmt.pastLabel(now - 3 * 60_000L, now, zone))
        assertEquals("11-14 23:13", Fmt.pastLabel(now - 7 * 3600_000L, now, zone))
    }

    @Test
    fun `resetHint 24h 及以上按剩余天数显示`() {
        // 恰 24h → 1天
        assertEquals("1天", Fmt.resetHint(now + 24 * 3600_000L, now, zone))
        // 34h → 1天（向下取整）
        assertEquals("1天", Fmt.resetHint(now + 34 * 3600_000L, now, zone))
        // 远未来（如周额度重置）：+142h → 5天
        assertEquals("5天", Fmt.resetHint(now + (6 * 24 - 2) * 3600_000L, now, zone))
    }

    @Test
    fun `clockOrDash 未定时显示短横`() {
        assertEquals("-", Fmt.clockOrDash(null, null))
        assertEquals("07:05", Fmt.clockOrDash(7, 5))
    }

    @Test
    fun `额度设置连接反馈和排序手柄描述`() {
        assertEquals("连接正常", quotaConnectionSuccess(null, now, zone))
        assertEquals("连接正常 · 上游数据 06:10", quotaConnectionSuccess((now - 180_000L) / 1000L, now, zone))
        assertEquals("连接正常 · 上游数据 11-14 23:13", quotaConnectionSuccess((now - 25_200_000L) / 1000L, now, zone))
        assertEquals("长按拖动排序 GLM（glm/5h）", quotaSortHandleDescription("glm/5h", "GLM"))
    }

    @Test
    fun `跨日预计到站仍指向正确时刻`() {
        val beforeMidnight = Instant.parse("2026-11-25T15:58:00Z").toEpochMilli()
        assertEquals("预计 11-26 00:03 到", Fmt.arrivalLabel(beforeMidnight + 300_000L, beforeMidnight, zone))
    }
}
