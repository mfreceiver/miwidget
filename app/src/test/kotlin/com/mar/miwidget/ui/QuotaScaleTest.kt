package com.mar.miwidget.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import kotlin.math.roundToInt

/** 色标照搬 miscreen R2 定值（docs/design/2026-10-16-quota-color-vi.md §2.1 关键 token），锚点逐值锁定。 */
class QuotaScaleTest {

    @Test
    fun `色标锚点与 miscreen R2 定值一致`() {
        val anchors = mapOf(
            0 to 0xFF008A23, 25 to 0xFF138D18, 50 to 0xFF309210, 60 to 0xFF92AC00, 70 to 0xFFD4C000,
            75 to 0xFFF5C40D, 80 to 0xFFFBA100, 85 to 0xFFF97000, 90 to 0xFFF12E1D, 95 to 0xFFC9092E,
            99 to 0xFF9C002F, 100 to 0xFF960330,
        )
        for ((pct, argb) in anchors) assertEquals("scale($pct)", argb.toInt(), QuotaScale.scaleColor(pct))
    }

    @Test
    fun `越界夹紧 时间进度永不紫墨 用量 100 起为终态`() {
        assertEquals(QuotaScale.scaleColor(0), QuotaScale.scaleColor(-5))
        assertEquals(QuotaScale.scaleColor(100), QuotaScale.scaleColor(999))
        assertEquals(0xFF960330.toInt(), QuotaScale.elapsedColor(100))
        assertEquals(QuotaScale.TERMINAL_COLOR, QuotaScale.usedFillColor(100))
        assertEquals(QuotaScale.TERMINAL_COLOR, QuotaScale.usedFillColor(150))
        assertEquals(QuotaScale.scaleColor(99), QuotaScale.usedFillColor(99))
    }

    @Test
    fun `填充区前景 92 起转白 终态亦白`() {
        assertEquals(QuotaScale.FILL_INK, QuotaScale.fillForegroundColor(0))
        assertEquals(QuotaScale.FILL_INK, QuotaScale.fillForegroundColor(91))
        assertEquals(0xFFFFFFFF.toInt(), QuotaScale.fillForegroundColor(92))
        assertEquals(0xFFFFFFFF.toInt(), QuotaScale.fillForegroundColor(100))
    }

    @Test
    fun `Float 重载在整数输入与 Int 重载完全一致`() {
        for (pct in 0..100) assertEquals("scale($pct)", QuotaScale.scaleColor(pct), QuotaScale.scaleColor(pct.toFloat()))
    }

    @Test
    fun `Float 重载在相邻表值间逐通道线性插值`() {
        val a = QuotaScale.scaleColor(0)
        val b = QuotaScale.scaleColor(1)
        fun average(shift: Int): Int {
            val ca = (a ushr shift) and 0xFF
            val cb = (b ushr shift) and 0xFF
            return ((ca + cb).toFloat() / 2f).roundToInt()
        }
        val expected = (0xFF shl 24) or (average(16) shl 16) or (average(8) shl 8) or average(0)
        assertEquals(expected, QuotaScale.scaleColor(0.5f))
    }

    @Test
    fun `Float 重载夹紧 终态阈值与前景边界`() {
        assertEquals(QuotaScale.scaleColor(0), QuotaScale.scaleColor(-5f))
        assertEquals(QuotaScale.scaleColor(100), QuotaScale.scaleColor(150f))
        assertEquals(QuotaScale.TERMINAL_COLOR, QuotaScale.usedFillColor(100f))
        assertNotEquals(QuotaScale.TERMINAL_COLOR, QuotaScale.usedFillColor(99.9f))
        assertEquals(QuotaScale.FILL_INK, QuotaScale.fillForegroundColor(91.9f))
        assertEquals(0xFFFFFFFF.toInt(), QuotaScale.fillForegroundColor(92f))
    }

    @Test
    fun `99 到 100 的填充过渡由表值 99 向紫墨插值 整数输入不变`() {
        assertEquals(QuotaScale.scaleColor(99), QuotaScale.usedFillColor(99f))
        assertEquals(QuotaScale.usedFillColor(99), QuotaScale.usedFillColor(99f))
        assertEquals(QuotaScale.TERMINAL_COLOR, QuotaScale.usedFillColor(100f))
        val from = QuotaScale.scaleColor(99)
        val to = QuotaScale.TERMINAL_COLOR
        fun mid(shift: Int): Int {
            val a = (from ushr shift) and 0xFF
            val b = (to ushr shift) and 0xFF
            return (a + (b - a) * 0.5f).roundToInt() and 0xFF
        }
        val expected = (0xFF shl 24) or (mid(16) shl 16) or (mid(8) shl 8) or mid(0)
        val actual = QuotaScale.usedFillColor(99.5f)
        assertEquals(expected, actual)
        // 中点落在两端之间：跨 100 不再瞬跳，静止态仍是定值。
        assertNotEquals(from, actual)
        assertNotEquals(to, actual)
        // NaN 视作 0，而不是悄悄落到别的表值。
        assertEquals(QuotaScale.scaleColor(0), QuotaScale.scaleColor(Float.NaN))
    }
}
