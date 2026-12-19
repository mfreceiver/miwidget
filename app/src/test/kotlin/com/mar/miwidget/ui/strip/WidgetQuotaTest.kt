package com.mar.miwidget.ui.strip

import com.mar.miwidget.data.ErrorKind
import com.mar.miwidget.data.Failure
import com.mar.miwidget.data.PanelStatus
import com.mar.miwidget.data.QuotaCell
import com.mar.miwidget.data.QuotaItemError
import com.mar.miwidget.data.QuotaItemKey
import com.mar.miwidget.data.QuotaItemRow
import com.mar.miwidget.data.QuotaItemSpec
import com.mar.miwidget.data.QuotaPanel
import com.mar.miwidget.data.Signal
import com.mar.miwidget.ui.Palette
import com.mar.miwidget.ui.Tone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneId

/** 桌面额度行（2×1 右栏）文本：自 2×2 的 SquareTextTest 迁入的有效用例。 */
class WidgetQuotaTest {
    private val zone = ZoneId.of("Asia/Taipei")
    private val now = Instant.parse("2026-11-25T23:27:00Z").toEpochMilli()

    @Test
    fun `额度按显示顺序截取 元信息只显示重置时间 旧值为灰无内环`() {
        // 上游标记 stale（Muted）：读数仍显示、灰色、无内环；不保留任何「上次」文案
        val staleRow = QuotaItemRow(QuotaItemKey("ag-mfe", "gemini", "1w"), usedPct = 43.0, stale = true)
        val entries = listOf(
            QuotaCell(QuotaItemSpec("ag-mfe/gemini/1w", "ag-mfe Gemini", "1w"), staleRow, signal = Signal.Muted),
            QuotaCell(
                QuotaItemSpec("glm/5h", "GLM", "5h"),
                QuotaItemRow(QuotaItemKey("glm", window = "5h"), usedPct = 70.0, resetAt = now + 60_000),
                elapsedPercent = 11,
            ),
            QuotaCell(QuotaItemSpec("ag-mfe/3p/1w", "3p", "1w")),
            QuotaCell(QuotaItemSpec("codex-1/1w", "codex-1", "1w"), QuotaItemRow(QuotaItemKey("codex-1", window = "1w"), usedPct = 1.0)),
        )
        val panel = QuotaPanel(status = PanelStatus.Ready, cells = entries)
        val lines = WidgetQuotaText.quotaLines(panel, 3, now, zone)
        assertEquals(listOf("ag-mfe Gemini 1w", "GLM 5h", "3p 1w"), lines.map { it.name })
        assertEquals("43%", lines[0].value)
        assertEquals(0.43f, lines[0].used)
        assertNull(lines[0].elapsed)
        assertEquals(Tone.SEC, lines[0].tone)
        assertNull(lines[0].meta)
        assertEquals(Tone.BLUE, lines[1].tone)
        assertEquals(0.11f, lines[1].elapsed)
        assertEquals("07:28 重置", lines[1].meta)
        assertEquals("未提供", lines[2].value)
        assertNull(lines[2].used)
        assertNull(lines[2].meta)
        assertEquals(Tone.SEC, lines[2].tone)
        // 2×1 右栏只取前 2 行；非 Ready 不出行
        assertEquals(listOf("ag-mfe Gemini 1w", "GLM 5h"), WidgetQuotaText.quotaLines(panel, 2, now, zone).map { it.name })
        assertTrue(WidgetQuotaText.quotaLines(panel.copy(status = PanelStatus.Reading), 3, now, zone).isEmpty())
        assertTrue(WidgetQuotaText.quotaLines(panel.copy(status = PanelStatus.NoSnapshot), 3, now, zone).isEmpty())
    }

    @Test
    fun `额度正常读数为蓝 真错误为红且丢弃残留数值`() {
        val spec = QuotaItemSpec("glm/5h", "GLM", "5h")
        val row = QuotaItemRow(QuotaItemKey("glm", window = "5h"), usedPct = 20.0, resetAt = now + 60_000L)
        val normal = WidgetQuotaText.quotaLine(QuotaCell(spec, row), now, zone)
        assertEquals(Tone.BLUE, normal.tone)
        assertEquals(0.2f, normal.used)
        assertEquals("20%", normal.value)
        assertEquals("07:28 重置", normal.meta)
        assertEquals("07:28", normal.resetHint)
        assertEquals(Tone.AMBER, WidgetQuotaText.quotaLine(
            QuotaCell(spec, row.copy(usedPct = 75.0), Signal.Warning), now, zone,
        ).tone)
        assertEquals(Tone.RED, WidgetQuotaText.quotaLine(
            QuotaCell(spec, row.copy(usedPct = 90.0), Signal.Critical), now, zone,
        ).tone)

        for (error in listOf(QuotaItemError.TIMEOUT, QuotaItemError.AUTH, QuotaItemError.FAILED)) {
            val cell = QuotaCell(spec, row.copy(error = error), Signal.Muted)
            val line = WidgetQuotaText.quotaLine(cell, now, zone)
            assertEquals(Tone.RED, line.tone)
            assertEquals(error.phrase, line.value)
            assertNull(line.used)
            assertNull(line.elapsed)
            assertNull(line.meta)
        }
    }

    @Test
    fun `额度重置元信息与弹窗同规则 跨天带日期 一天以上为天数 到点隐藏`() {
        val spec = QuotaItemSpec("glm/5h", "GLM", "5h")
        fun meta(resetAt: Long, used: Double? = 20.0) = WidgetQuotaText.quotaLine(
            QuotaCell(spec, QuotaItemRow(QuotaItemKey("glm", window = "5h"), usedPct = used, resetAt = resetAt)),
            now, zone,
        ).meta
        // now = 2026-11-26 07:27（Asia/Taipei）
        assertEquals("07:28 重置", meta(now + 60_000L))
        assertEquals("23:00 重置", meta(now + (23 - 7) * 3600_000L - 27 * 60_000L))
        // 24h 内跨天：带日期，而不是 0.8.x 的「11-27 重置」
        assertEquals("11-27 03:27 重置", meta(now + 20 * 3600_000L))
        assertEquals("11-27 03:27", WidgetQuotaText.quotaLine(
            QuotaCell(spec, QuotaItemRow(QuotaItemKey("glm", window = "5h"), usedPct = 20.0, resetAt = now + 20 * 3600_000L)),
            now, zone,
        ).resetHint)
        assertEquals("1天 重置", meta(now + 30 * 3600_000L))
        // 到点即隐藏（旧版会继续挂着一个过去的时刻直到下次拉数据）
        assertNull(meta(now))
        assertNull(meta(now - 60_000L))
        // 无读数仍不出重置元信息
        assertNull(meta(now + 60_000L, used = null))
    }

    @Test
    fun `失败面板统一用琥珀描边 刷新中与正常态用默认描边`() {
        val failed = QuotaPanel(status = PanelStatus.NoSnapshot, failure = Failure(ErrorKind.AUTH, now))
        assertEquals(Palette.amber, quotaPanelEdge(failed))
        val ordinaryFailure = failed.copy(failure = Failure(ErrorKind.NET, now))
        assertEquals(Palette.amber, quotaPanelEdge(ordinaryFailure))
        assertEquals(Palette.panelEdge, quotaPanelEdge(failed.copy(busy = true)))
        assertEquals(Palette.panelEdge, quotaPanelEdge(failed.copy(failure = null)))
    }
}
