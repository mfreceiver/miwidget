package com.mar.miwidget.ui.half

import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import com.mar.miwidget.data.ErrorKind
import com.mar.miwidget.data.Failure
import com.mar.miwidget.data.PanelStatus
import com.mar.miwidget.data.QuotaCell
import com.mar.miwidget.data.QuotaPanel
import com.mar.miwidget.data.QuotaItemKey
import com.mar.miwidget.data.QuotaItemRow
import com.mar.miwidget.data.QuotaItemSpec
import com.mar.miwidget.ui.Tone
import com.mar.miwidget.ui.strip.QuotaBarSize
import com.mar.miwidget.ui.strip.StripText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.ZoneId

class HalfContentTest {
    private val zone = ZoneId.of("Asia/Taipei")
    private val now = 1_700_000_000_000L
    private val providers = listOf(
        QuotaItemSpec("codex-1/1w", "codex-1", "1w"),
        QuotaItemSpec("glm/5h", "GLM", "5h"),
        QuotaItemSpec("ag-mfe/gemini/5h", "Gemini", "5h"),
    )
    private val panel = QuotaPanel(
        status = PanelStatus.Ready,
        queriedAt = now - 45 * 60_000L,
        cells = providers.zip(listOf(61.0, 43.0, 35.0)).map { (provider, used) ->
            QuotaCell(provider, QuotaItemRow(QuotaItemKey(provider.id.substringBefore('/'), window = provider.window), usedPct = used))
        },
        providedCount = 3,
        ageStale = true,
        changedCount = 1,
    )

    @Test
    fun `45分钟前查询保留两个读数`() {
        val text = halfQuotaText(panel, now, zone)
        assertEquals(listOf("codex-1 1w", "GLM 5h"), text.lines.map { it.name })
        assertEquals(listOf("61%", "43%"), text.lines.map { it.value })
        assertEquals("45 分钟前查询", text.status?.text)
        assertEquals(Tone.SEC, text.status?.tone)
    }

    @Test
    fun `公交入口带OpenOnly`() {
        for (busy in listOf(false, true)) {
            val extras = StripText.busOpenOnly(busy).parameters().asMap().mapKeys { it.key.name }
            assertEquals(mapOf("target" to "BUS", "open_intent" to "OpenOnly", "no_autofetch" to true), extras)
        }
    }

    @Test
    fun `额度失败显示旧值`() {
        val failed = panel.copy(failure = Failure(ErrorKind.NET, at = now))
        val text = halfQuotaText(failed, now, zone)
        assertEquals(listOf("61%", "43%"), text.lines.map { it.value })
        assertEquals("刷新失败 · 仍显旧值", text.status?.text)
        assertEquals(Tone.AMBER, text.status?.tone)

        val busy = halfQuotaText(failed.copy(busy = true), now, zone)
        assertEquals(text.lines, busy.lines)
        assertEquals("正在刷新", busy.status?.text)
        assertEquals(Tone.SEC, busy.status?.tone)
        assertEquals("上次中断 · 仍显旧值", halfQuotaText(
            panel.copy(failure = Failure(interrupted = true)), now, zone,
        ).status?.text)

        val noCache = failed.copy(status = PanelStatus.NoSnapshot, cells = emptyList(), providedCount = 0)
        assertEquals("刷新失败 · 网络异常", halfQuotaText(noCache, now, zone).status?.text)
    }

    @Test
    fun `额度首读 停用 未配置 与上游未提供可区分`() {
        val expected = mapOf(
            PanelStatus.Reading to "读取额度中…",
            PanelStatus.Ready to null,
            PanelStatus.ChooseTrip to "点此查询额度",
            PanelStatus.NoTrips to "点此查询额度",
            PanelStatus.NoLines to "点此查询额度",
            PanelStatus.NoSnapshot to "点此查询额度",
            PanelStatus.Disabled to "尚未启用额度项",
            PanelStatus.Unconfigured to "额度未配置",
        )
        assertEquals(PanelStatus.entries.toSet(), expected.keys)
        expected.forEach { (status, empty) ->
            assertEquals(empty, StripText.quotaEmpty(panel.copy(status = status)).title)
            if (status != PanelStatus.Ready) {
                val text = halfQuotaText(panel.copy(status = status), now, zone)
                assertEquals(emptyList<Any>(), text.lines)
                assertNull(text.status)
            }
        }

        val noData = halfQuotaText(panel.copy(providedCount = 0, changedCount = 0,
            cells = providers.map { QuotaCell(it) }), now, zone)
        assertEquals(listOf("未提供", "未提供"), noData.lines.map { it.value })
        assertNull(noData.status)
    }

    @Test
    fun `停用和未配置的空态描述覆盖旧额度读数`() {
        val disabled = panel.copy(status = PanelStatus.Disabled)
        val unconfigured = panel.copy(status = PanelStatus.Unconfigured)
        assertEquals("尚未启用额度项 · 管理显示项", StripText.quotaEmpty(disabled).description)
        assertEquals("额度未配置 · 点此设置", StripText.quotaEmpty(unconfigured).description)
        assertEquals("", StripText.quotaEmpty(panel.copy(status = PanelStatus.NoSnapshot, busy = true)).description)
    }

    @Test
    fun `新鲜的额度读数不占用额外状态行`() {
        val fresh = panel.copy(queriedAt = now, ageStale = false)
        assertNull(halfQuotaText(fresh.copy(providedCount = 2), now, zone).status)
        assertNull(halfQuotaText(fresh, now, zone).status)
        assertNull(halfQuotaText(fresh.copy(changedCount = 0), now, zone).status)
    }

    @Test
    fun `条高随宿主高度和状态行切换`() {
        fun layout(height: Float, status: Boolean = false) = HalfLayout(DpSize(155.dp, height.dp), status)
        assertNull(layout(57.9f).barSize)
        assertEquals(QuotaBarSize(6.5f, 4.5f), layout(58f).barSize)
        assertEquals(QuotaBarSize(6.5f, 4.5f), layout(63.9f).barSize)
        assertEquals(QuotaBarSize(8f, 5.5f), layout(64f).barSize)
        assertEquals(QuotaBarSize(4f, 2.5f), layout(58f, status = true).barSize)
        assertEquals(QuotaBarSize(6f, 4f), layout(64f, status = true).barSize)
        assertEquals(11f to 12.5f, layout(70f).let { it.nameFont to it.valueFont })
        assertEquals(10f to 11.5f, layout(64f, status = true).let { it.nameFont to it.valueFont })
        assertEquals(10f to 11f, layout(58f).let { it.nameFont to it.valueFont })
    }

    @Test
    fun `76dp起状态行保留常规边距条高和字号`() {
        val compact = HalfLayout(DpSize(172.dp, 75.9f.dp), hasStatus = true)
        assertEquals(2f to 1f, compact.rootPadV to compact.panelPadV)
        assertEquals(6f, compact.rootPadV + compact.railInsetV)
        assertEquals(QuotaBarSize(6f, 4f), compact.barSize)
        assertEquals(10f to 11.5f, compact.nameFont to compact.valueFont)

        for (height in listOf(76.dp, 104.dp)) {
            for (hasStatus in listOf(false, true)) {
                val layout = HalfLayout(DpSize(172.dp, height), hasStatus)
                assertEquals(4f to 3f, layout.rootPadV to layout.panelPadV)
                assertEquals(6f, layout.rootPadV + layout.railInsetV)
                assertEquals(QuotaBarSize(8f, 5.5f), layout.barSize)
                assertEquals(11f to 12.5f, layout.nameFont to layout.valueFont)
            }
        }
    }

    @Test
    fun `公交热区宽度反映在额度条宽中`() {
        val narrow = HalfLayout(DpSize(139.dp, 70.dp), hasStatus = false)
        val wide = HalfLayout(DpSize(140.dp, 70.dp), hasStatus = false)
        val standard = HalfLayout(DpSize(155.dp, 70.dp), hasStatus = false)
        assertEquals(24f to 86f, narrow.railWidth to narrow.panelWidth)
        assertEquals(28f to 83f, wide.railWidth to wide.panelWidth)
        assertEquals(10f to 11.5f, wide.nameFont to wide.valueFont)
        assertEquals(28f to 98f, standard.railWidth to standard.panelWidth)
    }
}
