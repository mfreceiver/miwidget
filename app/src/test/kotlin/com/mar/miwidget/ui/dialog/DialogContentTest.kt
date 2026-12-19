package com.mar.miwidget.ui.dialog

import com.mar.miwidget.config.QuotaDisplaySettings
import com.mar.miwidget.data.Arrival
import com.mar.miwidget.data.ArrivalPhase
import com.mar.miwidget.data.Attempt
import com.mar.miwidget.data.BusEntry
import com.mar.miwidget.data.BusPanel
import com.mar.miwidget.data.BusRow
import com.mar.miwidget.data.BusSnapshot
import com.mar.miwidget.data.DialogSelection
import com.mar.miwidget.data.Entry
import com.mar.miwidget.data.ErrorKind
import com.mar.miwidget.data.FailedLine
import com.mar.miwidget.data.Failure
import com.mar.miwidget.data.LineProgress
import com.mar.miwidget.data.PanelStatus
import com.mar.miwidget.data.Period
import com.mar.miwidget.data.PeriodSlot
import com.mar.miwidget.data.ProjectionInput
import com.mar.miwidget.data.Projections
import com.mar.miwidget.data.QuotaCell
import com.mar.miwidget.data.QuotaDisplayResolver
import com.mar.miwidget.data.QuotaPanel
import com.mar.miwidget.data.QuotaItemError
import com.mar.miwidget.data.QuotaItemKey
import com.mar.miwidget.data.QuotaItemRow
import com.mar.miwidget.data.QuotaItemSpec
import com.mar.miwidget.data.QuotaSnapshot
import com.mar.miwidget.data.ResourceKey
import com.mar.miwidget.data.Signal
import com.mar.miwidget.data.Target
import com.mar.miwidget.data.UiState
import com.mar.miwidget.ui.BusStatusLine
import com.mar.miwidget.ui.DialogText
import com.mar.miwidget.ui.Ink
import com.mar.miwidget.ui.QuotaScale
import com.mar.miwidget.ui.TripCardText
import com.mar.miwidget.ui.half.halfQuotaText
import com.mar.miwidget.ui.strip.WidgetQuotaText
import com.mar.miwidget.ui.strip.StripText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId

/**
 * 弹窗画面（X3/G1/G5/G7/E3/E5/E7/E8）：用构造的 DialogProjection fixture 验收纯文本推导层。
 * 不渲染 Compose；断言的是用户看到的文案/结构。
 */
class DialogContentTest {

    private val zone = ZoneId.of("Asia/Shanghai")
    private val monday = java.time.LocalDate.of(2026, 11, 2)
    private fun ms(h: Int, m: Int, s: Int = 0) = monday.atTime(h, m, s).atZone(zone).toInstant().toEpochMilli()

    private val am = Period("am", "上班", 7, 20)
    private val amKey = ResourceKey.Bus("am", ms(7, 20), 0)

    private fun snap(queriedAt: Long, rows: List<BusRow>, progress: LineProgress? = null, noCar: List<String> = emptyList()) =
        BusSnapshot(am, ms(7, 20), queriedAt, "站点", rows, noCarLines = noCar, progress = progress)

    private fun arrival(line: String, predictedAt: Long, minutes: Int, signal: Signal = Signal.Normal) =
        Arrival(BusRow(line, 0), predictedAt, minutes, ArrivalPhase.Upcoming, signal)

    // ---- X3：读入中不出现「未配置」----

    @Test
    fun `读入中不会出现未配置`() {
        val m = DialogText.bus(BusPanel(status = PanelStatus.Reading), ms(7, 25), zone)
        assertEquals(PanelStatus.Reading, m.status)
        assertNull(m.emptyLine)
        assertTrue(m.showPlaceholder)
        assertNull("Reading 不得给出失败行", m.failure)
        assertFalse(m.showHeader)
        assertTrue(m.rows.isEmpty())
        // 时段内首读（有键、有行程、无快照）同样是 Reading 占位，而非「未配置行程」/「尚未查询」
        val m2 = DialogText.bus(BusPanel(key = amKey, period = am, status = PanelStatus.Reading, busy = true), ms(7, 25), zone)
        assertEquals(PanelStatus.Reading, m2.status)
        assertNull(m2.emptyLine)
        // 首查忙：底部状态行给出「查询中…」，不因加载状态显隐。
        assertEquals(BusStatusLine("查询中…", Ink.Secondary), m2.statusLine)
    }

    @Test
    fun `八态各自文案`() {
        val now = ms(7, 25)
        fun line(status: PanelStatus, busy: Boolean = false) =
            DialogText.bus(BusPanel(key = amKey, period = am, status = status, busy = busy), now, zone).emptyLine
        assertEquals("未配置行程", line(PanelStatus.NoTrips))
        assertEquals("未配置行程", line(PanelStatus.Unconfigured))
        assertEquals("尚未添加线路", line(PanelStatus.NoLines))
        assertNull(DialogText.bus(BusPanel(status = PanelStatus.ChooseTrip), now, zone).emptyLine)
        // NoSnapshot 且无失败记录：静默占位「尚未查询」，不是「未配置」
        assertEquals("尚未查询", line(PanelStatus.NoSnapshot))
        assertEquals("自动查询已停用", line(PanelStatus.Disabled))
        // Ready 但尚无快照：同样是「尚未查询」占位（非「未配置」）
        assertEquals("尚未查询", line(PanelStatus.Ready))
    }

    // ---- G1：全线失败保留所选行程 + 原因 + 时刻 + 旧数据时刻 + 重试 ----

    @Test
    fun `全线失败保留原因和旧查询时刻`() {
        val now = ms(7, 27)
        val s = snap(queriedAt = ms(7, 24), rows = listOf(BusRow("183路", 300)))
        val panel = BusPanel(
            key = amKey, period = am, status = PanelStatus.Ready,
            failure = Failure(ErrorKind.NET, at = ms(7, 27)),
            snapshot = s,
            arrivals = listOf(arrival("183路", now + 300_000, 5)),
        )
        val m = DialogText.bus(panel, now, zone)
        assertEquals(1, m.rows.size)
        assertEquals("刷新失败：网络不可用 · 07:27", m.failure?.headline)
        // 失败摘要进底部状态行：琥珀色，且先给旧快照的查询时刻——用户得知道保留的车次有多旧。
        assertEquals(BusStatusLine("07:24 查询 · 刷新失败：网络不可用 · 07:27", Ink.Amber), m.statusLine)
        assertTrue(m.showHeader)

        // 无旧数据时，仅保留失败原因与失败时刻；零结果区仍有一句文案撑住固定高度。
        val m2 = DialogText.bus(panel.copy(snapshot = null, arrivals = emptyList(), status = PanelStatus.NoSnapshot), now, zone)
        assertEquals("查询失败：网络不可用 · 07:27", m2.failure?.headline)
        assertEquals(BusStatusLine("查询失败：网络不可用 · 07:27", Ink.Amber), m2.statusLine)
        assertEquals("未获取到车次", m2.emptyLine)
        // 同一个零结果区：忙 → 骨架（无文案），失败过去后 → 未获取到车次，高度由渲染层固定。
        assertNull(DialogText.bus(panel.copy(snapshot = null, arrivals = emptyList(), status = PanelStatus.NoSnapshot, failure = null, busy = true), now, zone).emptyLine)

        // X7：无执行者 → 「上次查询中断」
        val m3 = DialogText.bus(panel.copy(failure = Failure(null, ms(7, 26), interrupted = true)), now, zone)
        assertEquals("上次查询中断 · 07:26", m3.failure?.headline)
        // 忙时仍保留旧数据与失败原因（G3：自动刷新不置 loading，但失败原因不因 busy 消失）
        val m4 = DialogText.bus(panel.copy(busy = true), now, zone)
        assertEquals(1, m4.rows.size)
        assertEquals(m.failure, m4.failure)
        assertEquals(BusStatusLine("刷新中…", Ink.Secondary), m4.statusLine)
    }

    // ---- G5/G7：无线去配置、无车无表头、逐线进度 ----

    @Test
    fun `无线去配置 无车时底部状态行显示查询时刻`() {
        val now = ms(7, 25)
        // 无线行程：设置入口文案；不画表头，也没有查询时刻。
        val m = DialogText.bus(BusPanel(key = amKey, period = am, status = PanelStatus.NoLines), now, zone)
        assertEquals("尚未添加线路", m.emptyLine)
        assertFalse(m.showHeader)
        assertEquals("", m.statusLine.text)
        // 无车时底部状态行照样显示查询时刻。
        val m2 = DialogText.bus(
            BusPanel(key = amKey, period = am, status = PanelStatus.Ready, snapshot = snap(ms(7, 24), emptyList())),
            now, zone,
        )
        assertFalse(m2.showHeader)
        assertEquals(BusStatusLine("07:24 查询", Ink.Secondary), m2.statusLine)
        assertEquals("暂无车次", m2.emptyLine)
        // 无车但有线：没有时窗，不再写「N 分钟内无车」，统一为暂无车次（线路仍保留在模型里）
        val m3 = DialogText.bus(
            BusPanel(key = amKey, period = am, status = PanelStatus.Ready, snapshot = snap(ms(7, 24), emptyList(), noCar = listOf("183路", "9路"))),
            now, zone,
        )
        assertFalse(m3.showHeader)
        assertEquals("暂无车次", m3.emptyLine)
        assertEquals(BusStatusLine("07:24 查询", Ink.Secondary), m3.statusLine)
        // 有车：画表头
        val m4 = DialogText.bus(
            BusPanel(key = amKey, period = am, status = PanelStatus.Ready, snapshot = snap(ms(7, 24), listOf(BusRow("183路", 300))), arrivals = listOf(arrival("183路", now + 300_000, 5))),
            now, zone,
        )
        assertTrue(m4.showHeader)
        assertEquals(1, m4.rows.size)
        assertEquals("5分", m4.rows[0].label)
    }

    @Test
    fun `逐线更新进度文案`() {
        val now = ms(7, 25)
        val s = snap(
            ms(7, 24), listOf(BusRow("183路", 300), BusRow("9路", 120), BusRow("B8", 600)),
            progress = LineProgress(total = 3, pendingIndices = listOf(1), failedIndices = emptyList()),
        )
        val m = DialogText.bus(BusPanel(key = amKey, period = am, status = PanelStatus.Ready, busy = true, snapshot = s, pendingLines = listOf("183路")), now, zone)
        assertEquals("已更新 2/3 · 183路 查询中", m.progressLine)
        val m2 = DialogText.bus(panel = BusPanel(key = amKey, period = am, status = PanelStatus.Ready, snapshot = s.copy(progress = LineProgress(3, listOf(), listOf(2)))), now, zone)
        assertEquals("已更新 2/3 · 1 条失败", m2.progressLine)
        // 不忙时不写「查询中」
        val m3 = DialogText.bus(BusPanel(key = amKey, period = am, status = PanelStatus.Ready, busy = false, snapshot = s, pendingLines = listOf("183路")), now, zone)
        assertEquals("已更新 2/3", m3.progressLine)
    }

    @Test
    fun `只按到站时间排序 同名线路不分组且不受配置顺序影响`() {
        val now = ms(7, 25)
        val order = listOf("B8", "183路", "B8")
        val snapshot = snap(now, listOf(BusRow("183路", 60), BusRow("B8", 120), BusRow("B8", 180)))
        val input = ProjectionInput(
            state = UiState(tripRevisions = mapOf(am.id to amKey.revision),
                busEntries = listOf(BusEntry(amKey, Entry(snapshot)))),
            periods = listOf(am),
            queryableTripIds = setOf(am.id),
            lineNames = mapOf(am.id to order),
        )
        val panel = Projections.dialog(input, DialogSelection(Target.BUS, amKey), now, zone).bus
        val model = DialogText.bus(panel, now, zone)
        assertEquals(listOf("183路", "B8", "B8"), model.rows.map { it.line })
        assertEquals(model.rows.sortedBy { it.predictedAt }, model.rows)
    }

    @Test
    fun `公交首查忙时占位 空闲时显示尚未查询`() {
        val now = ms(7, 25)
        val panel = BusPanel(key = amKey, period = am, status = PanelStatus.NoSnapshot)
        val reading = DialogText.bus(panel.copy(busy = true), now, zone)
        assertTrue(reading.showPlaceholder)
        assertNull(reading.emptyLine)
        val idle = DialogText.bus(panel, now, zone)
        assertFalse(idle.showPlaceholder)
        assertEquals("尚未查询", idle.emptyLine)
    }

    @Test
    fun `行程卡片文案只提供选中状态与点击语义`() {
        assertEquals(TripCardText("已选中", "查询车次"), DialogText.tripCard(selected = true, queryable = true))
        assertEquals(TripCardText("未选中", "查询车次"), DialogText.tripCard(selected = false, queryable = true))
        assertEquals(TripCardText("未选中", "选择行程"), DialogText.tripCard(selected = false, queryable = false))
    }

    @Test
    fun `行程按开始时间排序 未定时排最后且同一时刻保持配置顺序`() {
        val manual = am.copy(id = "manual", hour = null, minute = null)
        val manualOther = manual.copy(id = "another-manual")
        val later = am.copy(id = "later", hour = 12, minute = 5)
        val earlierMinute = am.copy(id = "earlier", minute = 5)
        val sameTime = am.copy(id = "same")
        val trips = listOf(manual, sameTime, later, earlierMinute, am, manualOther)
        assertEquals(
            listOf(earlierMinute, sameTime, am, later, manual, manualOther),
            DialogText.orderedTrips(trips),
        )
    }

    @Test
    fun `正常预测用次要色 全过期用琥珀色且短标签保留完整朗读`() {
        val now = ms(7, 25)
        val a = arrival("183路", now - 10_000, 0).copy(phase = ArrivalPhase.Arrived)
        val b = arrival("B8", now - 120_000, 0, Signal.Muted).copy(phase = ArrivalPhase.Expired)
        val panel = BusPanel(
            period = am, status = PanelStatus.Ready,
            snapshot = snap(ms(7, 24), listOf(a.row, b.row)), arrivals = listOf(a, b),
        )
        val mixed = DialogText.bus(panel, now, zone)
        assertEquals(BusStatusLine("07:24 查询", Ink.Secondary), mixed.statusLine)
        assertEquals(listOf("已过期", "已到站"), mixed.rows.map { it.label })
        assertEquals(listOf("预测已过期", "预计已到站"), mixed.rows.map { it.accessibilityLabel })

        val expired = DialogText.bus(panel.copy(arrivals = listOf(b)), now, zone)
        assertEquals(BusStatusLine("07:24 查询", Ink.Amber), expired.statusLine)
        assertEquals("预测已过期", expired.rows.single().accessibilityLabel)
    }

    @Test
    fun `车次行跨日显示查询时刻 行程时段与下次查询不影响展示`() {
        val now = ms(7, 25) + 86_400_000L
        val snapshot = snap(ms(7, 24), emptyList())
        val panel = BusPanel(status = PanelStatus.Ready, snapshot = snapshot)
        val model = DialogText.bus(panel, now, zone)
        assertEquals(BusStatusLine("11-02 07:24 查询", Ink.Secondary), model.statusLine)
        assertEquals(
            model,
            DialogText.bus(
                panel.copy(inSlot = true, nextAutoSlot = PeriodSlot(am, now, now + 1_200_000)),
                now, zone,
            ),
        )
    }

    @Test
    fun `已有车次但没有快照时仍显示车次行且状态行为空`() {
        val now = ms(7, 25)
        val panel = BusPanel(status = PanelStatus.Ready, arrivals = listOf(arrival("183路", ms(7, 28), 3)))
        val model = DialogText.bus(panel, now, zone)
        assertTrue(model.showHeader)
        assertEquals("", model.statusLine.text)
    }

    @Test
    fun `公交失败摘要进底部状态行 逐线原因留在 failure details`() {
        val now = ms(7, 27)
        val panel = BusPanel(
            key = amKey, period = am, status = PanelStatus.NoSnapshot,
            failure = Failure(ErrorKind.API_CODE, now),
            failedLines = listOf(FailedLine("183路", ErrorKind.TIMEOUT), FailedLine("1路", ErrorKind.API_CODE)),
        )
        val model = DialogText.bus(panel, now, zone)
        val failure = checkNotNull(model.failure)
        assertEquals("查询失败：接口返回异常 · 07:27", failure.headline)
        assertEquals(listOf("183路 · 超时", "1路 · 接口异常"), failure.details)
        assertEquals(Ink.Amber, failure.tone)
        // 状态行只放摘要（一行放得下），逐线原因点状态行展开看。
        assertEquals("查询失败：接口返回异常 · 07:27", model.statusLine.text)
        assertEquals(Ink.Amber, model.statusLine.ink)
        assertEquals("未获取到车次", model.emptyLine)
        val partial = DialogText.bus(panel.copy(failure = null), now, zone)
        assertEquals("部分线路查询失败", partial.failure?.headline)
        assertEquals(failure.details, partial.failure?.details)
        assertEquals("部分线路查询失败", partial.statusLine.text)
    }

    // ---- E3/E5/E7/E8：额度 ----

    @Test
    fun `缺项和全部停用文案不同`() {
        val now = ms(7, 30)
        val glm = QuotaItemSpec("glm/5h", "GLM", "5h")
        // 本次未提供：只有「本次未提供」，不保留旧值
        val c2 = DialogText.card(QuotaCell(glm), now, zone)
        assertEquals(glm, c2.spec)
        assertNull(c2.valueText)
        assertEquals("本次未提供", c2.missingLine)
        assertEquals(Ink.Secondary, c2.ink)
        assertNull("无读数不画填充", c2.fillArgb)
        assertNull(c2.frameArgb)
        assertNull(c2.valuePct)
        assertNull(c2.resetLine)
        // 真错误：错误短语、红色，不是「未提供」；同样不画填充
        val c3 = DialogText.card(QuotaCell(glm, QuotaItemRow(QuotaItemKey("glm", window = "5h"), usedPct = 43.0, error = QuotaItemError.TIMEOUT)), now, zone)
        assertEquals("超时", c3.errorText)
        assertNull(c3.missingLine)
        assertNull(c3.valueText)
        assertEquals(Ink.Red, c3.ink)
        assertNull(c3.fillArgb)
        assertNull(c3.frameArgb)
        assertNull(c3.valuePct)
        assertNull(c3.elapsedFraction)
        assertNull(c3.resetLine)

        // E7：全部停用 vs 读取中 vs 缺数
        val disabled = DialogText.quota(QuotaPanel(status = PanelStatus.Disabled), now, zone, showReceipt = false)
        assertEquals("尚未启用任何额度项", disabled.allDisabledLine)
        assertTrue(disabled.cards.isEmpty())
        assertNull(disabled.receiptLine)
        val reading = DialogText.quota(QuotaPanel(status = PanelStatus.Reading), now, zone, showReceipt = false)
        assertTrue(reading.reading)
        assertNull(reading.allDisabledLine)
        assertNull(reading.receiptLine)
        assertNull(reading.failure)
    }

    @Test
    fun `空快照 无快照 全停用和单项无读数在弹窗及桌面可区分`() {
        val now = ms(7, 30)
        val row = QuotaItemRow(QuotaItemKey("glm", window = "5h"))
        fun project(
            snapshot: QuotaSnapshot?,
            config: QuotaDisplaySettings.DisplayConfig = QuotaDisplaySettings.DisplayConfig(),
            attempt: Attempt? = null,
        ): QuotaPanel {
            val input = ProjectionInput(
                state = UiState(quotaEntry = Entry(snapshot, attempt = attempt)),
                quotaConfigured = true,
                quotaDisplay = QuotaDisplayResolver.resolve(config, snapshot?.items.orEmpty()),
            )
            val widget = Projections.widget(input, now, zone).quota
            assertEquals(widget, Projections.dialog(input, DialogSelection(Target.QUOTA), now, zone).quota)
            return widget
        }
        fun assertDesktopEmpty(panel: QuotaPanel, message: String?) {
            assertTrue(halfQuotaText(panel, now, zone).lines.isEmpty())
            assertTrue(WidgetQuotaText.quotaLines(panel, 3, now, zone).isEmpty())
            assertEquals(message, StripText.quotaEmpty(panel).title)
        }

        val idle = project(null)
        assertEquals(PanelStatus.NoSnapshot, idle.status)
        assertTrue(idle.cells.isEmpty())
        assertDesktopEmpty(idle, "点此查询额度")
        val empty = DialogText.quota(idle, now, zone, showReceipt = true)
        assertEquals("暂无额度数据，点右上「刷新」查询", empty.emptyLine)
        assertNull(empty.receiptLine)

        val busy = project(null, attempt = Attempt("first-quota", now))
        assertDesktopEmpty(busy, null)
        val loading = DialogText.quota(busy, now, zone, showReceipt = true)
        assertTrue(loading.reading)
        assertTrue(loading.cards.isEmpty())
        assertNull(loading.emptyLine)
        assertNull(loading.receiptLine)

        val zero = project(QuotaSnapshot(now, items = emptyList()))
        assertEquals(PanelStatus.Ready, zero.status)
        assertTrue(zero.cells.isEmpty())
        assertDesktopEmpty(zero, "本次未提供")
        for (showReceipt in listOf(true, false)) {
            val zeroText = DialogText.quota(zero, now, zone, showReceipt)
            assertNull(zeroText.receiptLine)
            assertEquals("本次未提供", zeroText.emptyLine)
            assertTrue(zeroText.cards.isEmpty())
        }

        val one = QuotaSnapshot(now, items = listOf(row))
        val disabled = project(one, QuotaDisplaySettings.DisplayConfig(disabled = setOf(row.key.id)))
        assertEquals(PanelStatus.Disabled, disabled.status)
        assertDesktopEmpty(disabled, "尚未启用额度项")
        val disabledText = DialogText.quota(disabled, now, zone, showReceipt = true)
        assertEquals("尚未启用任何额度项", disabledText.allDisabledLine)
        assertNull(disabledText.receiptLine)

        val ready = project(one)
        assertEquals(PanelStatus.Ready, ready.status)
        assertNull(StripText.quotaEmpty(ready).title)
        assertEquals("未提供", halfQuotaText(ready, now, zone).lines.single().value)
        assertEquals("未提供", WidgetQuotaText.quotaLines(ready, 3, now, zone).single().value)
        val missing = DialogText.quota(ready, now, zone, showReceipt = true)
        assertEquals("本次未提供", missing.cards.single().missingLine)
        assertEquals("本次未提供", missing.receiptLine)
        assertNull(missing.emptyLine)
    }

    @Test
    fun `回执区分查询时刻上游时刻及变化项 两行同格式且跨天带日期`() {
        val now = ms(7, 30)
        val queried = ms(7, 29)
        val observed = ms(7, 20)
        val cells = listOf(QuotaCell(QuotaItemSpec("glm/5h", "GLM", "5h")), QuotaCell(QuotaItemSpec("codex-1/1w", "codex-1", "1w")))
        val panel = QuotaPanel(
            status = PanelStatus.Ready, queriedAt = queried, observedAt = observed, providedCount = 2, cells = cells,
        )
        // 查询 / 上游两行各自独立：有回执时查询行照常显示
        val unchanged = DialogText.quota(panel, now, zone, showReceipt = true)
        assertEquals("查询 07:29", unchanged.queryLine)
        assertEquals("上游 07:20", unchanged.upstreamLine)
        assertEquals("数值未变", unchanged.receiptLine)
        val changed = DialogText.quota(panel.copy(changedCount = 2), now, zone, showReceipt = true)
        assertEquals("已更新 2 项", changed.receiptLine)
        val partial = DialogText.quota(panel.copy(providedCount = 1, changedCount = 1), now, zone, showReceipt = true)
        assertEquals("已更新 1/2 项", partial.receiptLine)
        val cached = DialogText.quota(panel.copy(queriedAt = ms(7, 25)), now, zone, showReceipt = false)
        assertEquals("查询 07:25", cached.queryLine)
        assertEquals("上游 07:20", cached.upstreamLine)
        assertNull(cached.receiptLine)
        // 上游时刻缺失只剩查询行；跨天带日期
        val noUpstream = DialogText.quota(panel.copy(observedAt = null), now, zone, showReceipt = true)
        assertEquals("查询 07:29", noUpstream.queryLine)
        assertNull(noUpstream.upstreamLine)
        val nextDay = DialogText.quota(panel, now + 86_400_000L, zone, showReceipt = false)
        assertEquals("查询 11-02 07:29", nextDay.queryLine)
        assertEquals("上游 11-02 07:20", nextDay.upstreamLine)
        assertNull(DialogText.quota(panel.copy(queriedAt = null), now, zone, showReceipt = true).receiptLine)
        assertNull(DialogText.quota(panel.copy(status = PanelStatus.Reading), now, zone, showReceipt = true).receiptLine)
        assertNull(DialogText.quota(panel.copy(busy = true), now, zone, showReceipt = true).receiptLine)
    }

    @Test
    fun `额度失败保留旧数据与原因 忙时隐藏失败行`() {
        val now = ms(7, 30)
        val p = QuotaPanel(status = PanelStatus.Ready, queriedAt = ms(7, 10), failure = Failure(ErrorKind.API_CODE, at = ms(7, 28)))
        val m = DialogText.quota(p, now, zone, showReceipt = false)
        val failure = checkNotNull(m.failure)
        assertEquals("刷新失败：接口返回异常 · 07:28", failure.headline)
        assertEquals(listOf("显示 07:10 的旧值"), failure.details)
        assertEquals(Ink.Amber, failure.tone)
        assertFalse(failure.isAuthFailure)
        assertEquals("查询 07:10", m.queryLine)
        assertNull(DialogText.quota(p.copy(busy = true), now, zone, showReceipt = false).failure)
        val m2 = DialogText.quota(QuotaPanel(status = PanelStatus.NoSnapshot, failure = Failure(null, ms(7, 28), interrupted = true)), now, zone, showReceipt = false)
        assertEquals("上次查询中断 · 07:28", m2.failure?.headline)
    }

    @Test
    fun `额度认证过期显示红色并引导更新 Token`() {
        val now = ms(7, 30)
        val panel = QuotaPanel(status = PanelStatus.Ready, queriedAt = ms(7, 10), failure = Failure(ErrorKind.AUTH, ms(7, 28)))
        val failure = checkNotNull(DialogText.quota(panel, now, zone, showReceipt = false).failure)
        assertEquals("登录已过期 · 07:28", failure.headline)
        assertEquals(listOf("旧值 07:10 · 请更新 Token"), failure.details)
        assertEquals(Ink.Red, failure.tone)
        assertTrue(failure.isAuthFailure)
        val first = DialogText.quota(panel.copy(status = PanelStatus.NoSnapshot, queriedAt = null), now, zone, showReceipt = false)
        assertEquals(listOf("请更新 Token"), first.failure?.details)
        assertTrue(first.failure?.isAuthFailure == true)
        assertNull(first.emptyLine)
        assertNull(DialogText.quota(panel.copy(busy = true), now, zone, showReceipt = false).failure)
    }

    // ---- E8：颜色与桌面同源（projection 给出）----

    @Test
    fun `额度卡填充与外框取色标 重置按剩余天数或绝对时刻显示`() {
        val now = ms(7, 30)
        val glm = QuotaItemSpec("glm/5h", "GLM", "5h")
        val row = QuotaItemRow(QuotaItemKey("glm", window = "5h"), usedPct = 90.0)
        // 颜色不再按 75 / 90 阈值分档：填充 = 色标(整数已用 %)，外框 / 刻线 = 色标(整数时间已过 %)；墨色只剩正常
        val critical = DialogText.card(QuotaCell(glm, row, signal = Signal.Critical), now, zone)
        assertEquals(Ink.Primary, critical.ink)
        assertEquals(0xFFF12E1D.toInt(), critical.fillArgb)
        assertNull("无时间进度 → 不画外框色与刻线", critical.frameArgb)
        assertEquals(glm, critical.spec)
        val high = DialogText.card(QuotaCell(glm, row.copy(usedPct = 75.0), signal = Signal.Warning), now, zone)
        assertEquals(Ink.Primary, high.ink)
        assertEquals(0xFFF5C40D.toInt(), high.fillArgb)
        val codex = QuotaItemSpec("codex-1/1w", "codex-1", "1w")
        val ahead = DialogText.card(
            QuotaCell(
                codex,
                QuotaItemRow(QuotaItemKey("codex-1", window = "1w"), usedPct = 68.0, resetAt = ms(14, 12) + 33 * 86_400_000L),
                elapsedPercent = 42,
            ), now, zone,
        )
        assertEquals(Ink.Primary, ahead.ink)
        assertNull(ahead.missingLine)
        assertEquals("33天", ahead.resetLine)
        assertEquals(0.42f, ahead.elapsedFraction)
        assertEquals(0xFFC7BC00.toInt(), ahead.fillArgb)
        assertEquals("外框取时间进度的色标，与填充无关", 0xFF299013.toInt(), ahead.frameArgb)
        val normal = DialogText.card(
            QuotaCell(glm, row.copy(usedPct = 10.0, resetAt = ms(21, 38)), elapsedPercent = 20),
            now, zone,
        )
        assertEquals(Ink.Primary, normal.ink)
        assertEquals(0.20f, normal.elapsedFraction)
        assertEquals("21:38", normal.resetLine)
        assertEquals(0xFF008B1C.toInt(), normal.fillArgb)
        assertEquals(0xFF0C8C19.toInt(), normal.frameArgb)
        // 旧值：填充转灰、无外框色与刻线、文字转灰
        val muted = DialogText.card(QuotaCell(glm, row, signal = Signal.Muted), now, zone)
        assertEquals(Ink.Secondary, muted.ink)
        assertEquals(QuotaScale.MUTED_FILL, muted.fillArgb)
        assertNull(muted.frameArgb)
        // 终态：≥100 紫墨铺满（白字规则由 QuotaScale.fillForegroundColor 给出，见 QuotaScaleTest）
        val full = DialogText.card(QuotaCell(glm, row.copy(usedPct = 103.0)), now, zone)
        assertEquals(QuotaScale.TERMINAL_COLOR, full.fillArgb)
        assertEquals(103, full.valuePct)
        // 公交：signal → ink
        assertEquals(Ink.Red, DialogText.inkOf(Signal.Urgent))
        assertEquals(Ink.Red, DialogText.inkOf(Signal.Critical))
        assertEquals(Ink.Blue, DialogText.inkOf(Signal.Distant))
        assertEquals(Ink.Amber, DialogText.inkOf(Signal.Warning))
        assertEquals(Ink.Secondary, DialogText.inkOf(Signal.Muted))
        assertEquals(Ink.Primary, DialogText.inkOf(Signal.Normal))
        assertEquals("预计已到站", DialogText.arrivalLabel(arrival("183路", 0, 0).copy(phase = ArrivalPhase.Arrived)))
        assertEquals("预测已过期", DialogText.arrivalLabel(arrival("183路", 0, 0).copy(phase = ArrivalPhase.Expired)))
    }

    // ---- 展开详情：重置时刻与来源合并为一行 ----

    @Test
    fun `额度卡展开详情合并为一行 重置时刻与节点来源`() {
        val now = ms(7, 30)
        val glm = QuotaItemSpec("glm/5h", "GLM Coding", "5h", node = "glm")
        val row = QuotaItemRow(QuotaItemKey("glm", window = "5h"), usedPct = 12.5, windowStartedAt = ms(2, 30), resetAt = ms(9, 43))
        val card = DialogText.card(QuotaCell(glm, row, elapsedPercent = 50), now, zone)
        // 用量、剩余、起点、时间进度与快慢都不再进详情
        assertEquals("重置 09:43 · 节点 glm", card.detailLine)
        // 首行数值仍取整；重置提示同天只出时刻
        assertEquals("13%", card.valueText)
        assertEquals("09:43", card.resetLine)
        // 池级项给出节点键与池键
        val gemini = QuotaItemSpec("ag-mfe/gemini/5h", "ag-mfe Gemini", "5h", node = "ag-mfe", pool = "gemini")
        val pooled = DialogText.card(
            QuotaCell(gemini, QuotaItemRow(QuotaItemKey("ag-mfe", "gemini", "5h"), usedPct = 90.0, resetAt = ms(12, 0)), elapsedPercent = 40),
            now, zone,
        )
        assertEquals("重置 12:00 · 节点 ag-mfe · 池 gemini", pooled.detailLine)
    }

    @Test
    fun `额度卡展开详情 跨天重置带日期 自定义名与旧值不另起行`() {
        val now = ms(7, 30)
        val spec = QuotaItemSpec("codex-1/1w", "codex-one", "1w", alias = "主力", node = "codex-1")
        val row = QuotaItemRow(
            QuotaItemKey("codex-1", window = "1w"), usedPct = 68.0, resetAt = ms(1, 0) + 86_400_000L, stale = true,
        )
        val card = DialogText.card(QuotaCell(spec, row), now, zone)
        // 次日 01:00 距今 17.5h：首行与详情都带日期
        assertEquals("11-03 01:00", card.resetLine)
        assertEquals("重置 11-03 01:00 · 节点 codex-1", card.detailLine)
    }

    @Test
    fun `额度卡展开详情 出错不出重置时刻 到点说明已重置 无详情则不可展开`() {
        val now = ms(7, 30)
        val spec = QuotaItemSpec("glm/5h", "GLM", "5h", node = "glm")
        val row = QuotaItemRow(QuotaItemKey("glm", window = "5h"), usedPct = 20.0, windowStartedAt = ms(2, 30), resetAt = ms(7, 29))
        // 出错：与卡片只显示错误短语同一语义，不出重置时刻
        val failed = DialogText.card(QuotaCell(spec, row.copy(error = QuotaItemError.TIMEOUT)), now, zone)
        assertEquals("节点 glm", failed.detailLine)
        assertNull(failed.resetLine)
        // 到点：刻度与首行提示隐藏，详情说明已重置
        val expired = DialogText.card(QuotaCell(spec, row), now, zone)
        assertNull(expired.resetLine)
        assertEquals("已于 07:29 重置 · 节点 glm", expired.detailLine)
        // 旧构造（无节点信息）且无重置时刻：没有详情，卡片不可展开
        val bare = DialogText.card(
            QuotaCell(QuotaItemSpec("glm/5h", "GLM", "5h"), QuotaItemRow(QuotaItemKey("glm", window = "5h"), usedPct = 43.0)),
            now, zone,
        )
        assertNull(bare.detailLine)
        // 无读数但有重置时刻：首行是「本次未提供」（重置提示让位），详情仍给出重置时刻
        val noReading = DialogText.card(QuotaCell(spec, row.copy(usedPct = null, resetAt = ms(9, 43))), now, zone)
        assertEquals("本次未提供", noReading.missingLine)
        assertNull(noReading.resetLine)
        assertEquals("重置 09:43 · 节点 glm", noReading.detailLine)
    }

    @Test
    fun `额度卡展开详情 显示单项上游时间 同天与跨天格式及出错无读数口径`() {
        val now = ms(7, 30)
        val glm = QuotaItemSpec("glm/5h", "GLM Coding", "5h", node = "glm")
        val row = QuotaItemRow(
            QuotaItemKey("glm", window = "5h"),
            usedPct = 12.5,
            windowStartedAt = ms(2, 30),
            resetAt = ms(9, 43),
            observedAt = ms(7, 28),
        )
        assertEquals("上游 07:28 · 重置 09:43 · 节点 glm", DialogText.card(QuotaCell(glm, row, elapsedPercent = 50), now, zone).detailLine)

        // 池级项：上游时间在前，随后重置时刻、节点与池
        val gemini = QuotaItemSpec("ag-mfe/gemini/5h", "ag-mfe Gemini", "5h", node = "ag-mfe", pool = "gemini")
        val pooledRow = QuotaItemRow(
            QuotaItemKey("ag-mfe", "gemini", "5h"),
            usedPct = 90.0,
            resetAt = ms(12, 0),
            observedAt = ms(7, 15),
        )
        assertEquals(
            "上游 07:15 · 重置 12:00 · 节点 ag-mfe · 池 gemini",
            DialogText.card(QuotaCell(gemini, pooledRow, elapsedPercent = 40), now, zone).detailLine,
        )

        // 跨天上游时间带日期
        val yesterdayObserved = ms(23, 55) - 86_400_000L
        val tomorrowReset = ms(1, 0) + 86_400_000L
        val codex = QuotaItemSpec("codex-1/1w", "Codex", "1w", node = "codex-1")
        val crossDayRow = QuotaItemRow(
            QuotaItemKey("codex-1", window = "1w"),
            usedPct = 68.0,
            resetAt = tomorrowReset,
            observedAt = yesterdayObserved,
        )
        assertEquals(
            "上游 11-01 23:55 · 重置 11-03 01:00 · 节点 codex-1",
            DialogText.card(QuotaCell(codex, crossDayRow), now, zone).detailLine,
        )

        // 出错项不出上游时间与重置时刻，仅保留节点；无节点时返回 null（不可展开）
        val failed = DialogText.card(QuotaCell(glm, row.copy(error = QuotaItemError.TIMEOUT)), now, zone)
        assertEquals("节点 glm", failed.detailLine)
        val failedNoNode = DialogText.card(
            QuotaCell(QuotaItemSpec("glm/5h", "GLM", "5h"), row.copy(error = QuotaItemError.TIMEOUT)),
            now, zone,
        )
        assertNull(failedNoNode.detailLine)

        // 无读数但上游已观测：保留该项上游时间与节点
        val noData = DialogText.card(QuotaCell(glm, row.copy(usedPct = null, resetAt = null)), now, zone)
        assertEquals("上游 07:28 · 节点 glm", noData.detailLine)

        // 仅有上游时间也可展开
        val onlyObserved = DialogText.card(
            QuotaCell(
                QuotaItemSpec("glm/5h", "GLM", "5h"),
                QuotaItemRow(QuotaItemKey("glm", window = "5h"), usedPct = 43.0, observedAt = ms(7, 28)),
            ),
            now, zone,
        )
        assertEquals("上游 07:28", onlyObserved.detailLine)
    }

    @Test
    fun `trackingGate 首装双假先弹权限 仅开关关闭才引导设置`() {
        // Android 13+ 首装：areNotificationsEnabled() 与 POST_NOTIFICATIONS 同为 false，必须先走 ASK_PERMISSION
        assertEquals(TrackingGate.ASK_PERMISSION, trackingGate(33, permissionGranted = false, notificationsEnabled = false))
        assertEquals(TrackingGate.ASK_PERMISSION, trackingGate(34, permissionGranted = false, notificationsEnabled = true))
        // Android 13+ 已授运行时权限但系统通知总开关被关闭 → 引导去设置
        assertEquals(TrackingGate.GUIDE, trackingGate(33, permissionGranted = true, notificationsEnabled = false))
        assertEquals(TrackingGate.START, trackingGate(34, permissionGranted = true, notificationsEnabled = true))
        // Android 12 及以下无运行时权限：只看系统通知总开关
        assertEquals(TrackingGate.GUIDE, trackingGate(32, permissionGranted = null, notificationsEnabled = false))
        assertEquals(TrackingGate.START, trackingGate(31, permissionGranted = null, notificationsEnabled = true))
    }
}
