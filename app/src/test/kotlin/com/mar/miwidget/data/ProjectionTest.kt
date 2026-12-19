@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package com.mar.miwidget.data

import com.mar.miwidget.client.quota.QuotaParser
import com.mar.miwidget.ui.DialogText
import com.mar.miwidget.ui.Fmt
import com.mar.miwidget.ui.Ink
import com.mar.miwidget.ui.QuotaScale
import com.mar.miwidget.ui.Tone
import com.mar.miwidget.ui.half.halfQuotaText
import com.mar.miwidget.ui.strip.WidgetQuotaText
import com.mar.miwidget.work.ExperienceHarness
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.time.ZoneId

class ProjectionTest {
    private val now = Instant.parse("2026-11-02T07:25:00Z").toEpochMilli()
    private val zone = ZoneId.of("UTC")
    private val a = Period("A", "上班", 7, 20)
    private val b = Period("B", "回家", 7, 20)
    private val glm = QuotaItemKey("glm", null, "5h")
    private val aKey = ResourceKey.Bus("A", now - 300_000, 1)
    private val bKey = aKey.copy(tripId = "B")
    private val aSnap = BusSnapshot(a, aKey.slotStart, now, "东站", listOf(BusRow("B8", 65)))
    private val bSnap = BusSnapshot(b, bKey.slotStart, now, "西站", listOf(BusRow("B8", 220)))

    /** reset 在 now+1h、窗口 5h → 起点 now−4h → 刻度 0.8。 */
    private fun row(key: QuotaItemKey = glm, used: Double?, resetAt: Long? = now + 3_600_000L) =
        QuotaItemRow(key, nodeDisplayName = key.node, poolDisplayName = key.pool, usedPct = used, resetAt = resetAt)

    private fun input(
        quota: QuotaSnapshot = QuotaSnapshot(now, listOf(row(used = 70.0))),
        display: QuotaDisplay = QuotaDisplay(listOf(QuotaItemSpec(glm.id, "glm", "5h"))),
    ) = ProjectionInput(
        state = UiState(
            tripRevisions = mapOf("A" to 1, "B" to 1),
            busEntries = listOf(BusEntry(aKey, Entry(aSnap)), BusEntry(bKey, Entry(bSnap))),
            quotaEntry = Entry(quota),
        ),
        periods = listOf(a, b),
        queryableTripIds = setOf("A", "B"),
        quotaDisplay = display,
        quotaConfigured = true,
    )

    @Test
    fun `两端同键得到相同预测与告警`() {
        val shared = input()
        val widget = Projections.widget(shared, now + 6_000, zone)
        val dialog = Projections.dialog(shared, DialogSelection(trip = aKey), now + 6_000, zone)
        // 桌面不再展示公交预测（只有额度行 + 公交入口按钮）：公交面板恒为「请选择行程」，无自动时段
        assertEquals(PanelStatus.ChooseTrip, widget.bus.status)
        assertNull(widget.bus.key)
        assertNull(widget.bus.nextAutoSlot)
        assertFalse(widget.bus.inSlot)
        assertEquals(widget.quota, dialog.quota)
        val arrival = dialog.bus.arrivals.single()
        assertEquals(now + 65_000, arrival.predictedAt)
        assertEquals(1, arrival.minutes)
        assertEquals(Signal.Urgent, arrival.signal)
        val cell = dialog.quota.cells.single()
        assertEquals(QuotaItemSpec(glm.id, "glm", "5h"), cell.spec)
        assertEquals(Signal.Normal, cell.signal)
        // reset 在 1h 后，5h 窗口起点 = reset − 5h = now − 4h → 80%
        assertEquals(80, cell.elapsedPercent)
    }

    @Test
    fun `刷新中保留旧快照 本批结束才一次性替换 首查仍逐线显示`() {
        val inFlight = aSnap.copy(
            queriedAt = now + 2_000,
            rows = listOf(BusRow("B8", 30)),
            progress = LineProgress(total = 3, pendingIndices = listOf(1, 2)),
        )
        val fresh = aSnap.copy(queriedAt = now + 3_000, rows = listOf(BusRow("B8", 30), BusRow("183路", 90)))
        fun withEntry(
            entry: Entry<BusSnapshot>,
            partial: BusSnapshot? = null,
            failedLines: List<FailedLine> = emptyList(),
        ) = input().let { shared ->
            shared.copy(
                state = requireNotNull(shared.state).copy(
                    busEntries = listOf(BusEntry(aKey, entry, partial = partial, failedLines = failedLines), BusEntry(bKey, Entry(bSnap))),
                ),
                lineNames = mapOf("A" to listOf("B8", "183路", "1路")),
            )
        }
        fun busOf(shared: ProjectionInput) = Projections.dialog(shared, DialogSelection(trip = aKey), now, zone).bus

        // 已有旧快照的刷新：第一条线已回来，车次仍是旧快照；进度照常逐线走。
        val refreshing = busOf(withEntry(Entry(aSnap, attempt = Attempt("r1", now)), inFlight))
        assertEquals(aSnap, refreshing.snapshot)
        assertTrue(refreshing.busy)
        assertEquals(PanelStatus.Ready, refreshing.status)
        assertEquals(1, refreshing.progress?.successfulCount)
        assertEquals(listOf(1, 2), refreshing.progress?.pendingIndices)
        assertEquals(listOf("183路", "1路"), refreshing.pendingLines)

        // 本批结束：一次性换成新快照。
        val done = busOf(withEntry(Entry(fresh)))
        assertEquals(fresh, done.snapshot)
        assertEquals(listOf("B8", "183路"), done.arrivals.map { it.row.line })
        assertNull(done.progress)

        // 部分失败的终态：有成功线就以本批为准，失败明细随行。
        val partialDone = fresh.copy(failedLines = listOf(FailedLine("1路", ErrorKind.TIMEOUT)))
        val partialEnd = busOf(withEntry(Entry(partialDone)))
        assertEquals(partialDone, partialEnd.snapshot)
        assertEquals(listOf(FailedLine("1路", ErrorKind.TIMEOUT)), partialEnd.failedLines)
        assertNull(partialEnd.progress)

        // 全线失败：批次清空，保留旧快照与旧查询时刻，另给本次失败明细。
        val allFailed = busOf(
            withEntry(Entry(aSnap, lastFailure = Failure(ErrorKind.NET, now)), failedLines = listOf(FailedLine("B8", ErrorKind.API_CODE))),
        )
        assertEquals(aSnap, allFailed.snapshot)
        assertFalse(allFailed.busy)
        assertNull(allFailed.progress)
        assertEquals(Failure(ErrorKind.NET, now), allFailed.failure)
        assertEquals(listOf(FailedLine("B8", ErrorKind.API_CODE)), allFailed.failedLines)

        // 首查（没有旧快照）：成功的线逐线显示（G5）。
        val first = busOf(withEntry(Entry(attempt = Attempt("r2", now)), inFlight))
        assertEquals(inFlight, first.snapshot)
        assertEquals(PanelStatus.Ready, first.status)

        // 既无旧快照、本批也还没有可显示的结果：无快照。
        val nothing = busOf(withEntry(Entry(attempt = Attempt("r3", now))))
        assertNull(nothing.snapshot)
        assertEquals(PanelStatus.NoSnapshot, nothing.status)

        // 旧快照有多条车次时原样保留、仍按到站时间排序；失败明细以在途批次为准，批次里为空就盖住上一次存的失败明细。
        val old3 = aSnap.copy(rows = listOf(BusRow("B8", 65), BusRow("1路", 200), BusRow("183路", 120)))
        val oldFailed = listOf(FailedLine("B8", ErrorKind.API_CODE))
        val masking = busOf(withEntry(Entry(old3, attempt = Attempt("r1", now)), inFlight, failedLines = oldFailed))
        assertEquals(old3, masking.snapshot)
        assertEquals(listOf(now + 65_000, now + 120_000, now + 200_000), masking.arrivals.map { it.predictedAt })
        assertTrue(masking.failedLines.isEmpty())

        val inFlightFailed = inFlight.copy(
            progress = LineProgress(total = 3, pendingIndices = listOf(2), failedIndices = listOf(1)),
            failedLines = listOf(FailedLine("183路", ErrorKind.TIMEOUT)),
        )
        val precedence = busOf(withEntry(Entry(aSnap, attempt = Attempt("r1", now)), inFlightFailed, failedLines = oldFailed))
        assertEquals(listOf(FailedLine("183路", ErrorKind.TIMEOUT)), precedence.failedLines)
    }

    @Test
    fun `额度颜色按显示用量达到75和90的边界 时间进度只影响刻度`() {
        val cases = listOf(74.0 to Signal.Normal, 75.0 to Signal.Warning,
            89.0 to Signal.Warning, 90.0 to Signal.Critical)
        for ((used, signal) in cases) {
            val quota = QuotaSnapshot(now, listOf(row(used = used, resetAt = now + 4 * 3_600_000L)))
            val cell = Projections.widget(input(quota), now, zone).quota.cells.single()
            assertEquals("用量 $used%", signal, cell.signal)
            assertEquals(20, cell.elapsedPercent)
        }
    }

    @Test
    fun `刻度优先用上游起点 否则按窗口名倒推 未知窗口无刻度`() {
        // 上游给了起点：按实际区间（哪怕和窗口名不符）
        val started = now - 3_600_000L
        val reset = now + 3 * 3_600_000L
        val withStart = QuotaSnapshot(now, listOf(row(used = 1.0, resetAt = reset).copy(windowStartedAt = started)))
        assertEquals(25, Projections.widget(input(withStart), now, zone).quota.cells.single().elapsedPercent)
        // 仅 reset：1w 窗口倒推 7 天
        val week = QuotaItemKey("codex-1", null, "1w")
        val resetW = now + 4 * 86_400_000L
        val quota = QuotaSnapshot(now, listOf(row(week, used = 1.0, resetAt = resetW)))
        val display = QuotaDisplay(listOf(QuotaItemSpec(week.id, "codex-1", "1w")))
        assertEquals(43, Projections.widget(input(quota, display), now, zone).quota.cells.single().elapsedPercent)
        // 未知窗口名且无起点：没有刻度
        val odd = QuotaItemKey("x", null, "2d")
        val quotaOdd = QuotaSnapshot(now, listOf(row(odd, used = 1.0, resetAt = resetW)))
        val displayOdd = QuotaDisplay(listOf(QuotaItemSpec(odd.id, "x", "2d")))
        assertNull(Projections.widget(input(quotaOdd, displayOdd), now, zone).quota.cells.single().elapsedPercent)
    }

    @Test
    fun `A 面板与手选 B 同时可读`() {
        val shared = input()
        val aPanel = Projections.dialog(shared, DialogSelection(trip = aKey), now, zone)
        val bPanel = Projections.dialog(shared, DialogSelection(trip = bKey), now, zone)
        assertEquals(aSnap, aPanel.bus.snapshot)
        assertEquals(bSnap, bPanel.bus.snapshot)
    }

    @Test
    fun `首次读空与首读中分开`() {
        val reading = Projections.widget(ProjectionInput(), now, zone)
        assertEquals(PanelStatus.Reading, reading.bus.status)
        assertEquals(PanelStatus.Reading, reading.quota.status)
        val empty = Projections.widget(
            ProjectionInput(UiState(), emptyList(), quotaDisplay = QuotaDisplay(), quotaConfigured = false),
            now, zone,
        )
        assertEquals(PanelStatus.NoTrips, empty.bus.status)
        assertEquals(PanelStatus.Unconfigured, empty.quota.status)
        // 显示配置尚未读到（quotaDisplay == null）：即便其他都已就绪也是 Reading
        val noDisplay = Projections.widget(input().copy(quotaDisplay = null), now, zone)
        assertEquals(PanelStatus.Reading, noDisplay.quota.status)
        // 全部停用才是 Disabled；有项可显示就 Ready
        val all = QuotaDisplay(listOf(QuotaItemSpec(glm.id, "glm", "5h", enabled = false)))
        assertEquals(PanelStatus.Disabled, Projections.widget(input(display = all), now, zone).quota.status)
        assertEquals(PanelStatus.NoSnapshot, Projections.widget(input(display = QuotaDisplay()).copy(state = UiState()), now, zone).quota.status)
        assertEquals(PanelStatus.Ready, Projections.widget(input(), now, zone).quota.status)
    }

    @Test
    fun `本次没有读数的项 信号 Muted 不计已提供 不造占位错误`() {
        val quota = QuotaSnapshot(now, listOf(row(used = null, resetAt = null), row(QuotaItemKey("glm", null, "1w"), used = 12.0, resetAt = now + 86_400_000L)))
        val display = QuotaDisplay(listOf(QuotaItemSpec(glm.id, "glm", "5h"), QuotaItemSpec("glm/1w", "glm", "1w")))
        val panel = Projections.widget(input(quota, display), now, zone).quota
        assertEquals(1, panel.providedCount)
        assertEquals(0, panel.changedCount)
        assertEquals(Signal.Muted, panel.cells[0].signal)
        assertNull(panel.cells[0].row!!.error)
        assertEquals(Signal.Normal, panel.cells[1].signal)
        // 行级错误（超时/认证过期/失败）同样 Muted 且不计已提供
        val failed = QuotaSnapshot(now, listOf(row(used = 43.0).copy(error = QuotaItemError.AUTH)))
        val failedPanel = Projections.widget(input(failed), now, zone).quota
        assertEquals(Signal.Muted, failedPanel.cells.single().signal)
        assertEquals(0, failedPanel.providedCount)
    }

    @Test
    fun `节点 stale 与四十分钟边界在弹窗及桌面输出相同的旧值和刻度`() {
        val query = now - Freshness.QUOTA_AGE_NOTICE_MS
        for (stale in listOf(false, true)) {
            val quota = QuotaSnapshot(query, listOf(row(used = 43.0).copy(stale = stale)))
            for (failed in listOf(false, true)) {
                val failure = Failure(ErrorKind.NET, now - 2000).takeIf { failed }
                for (busy in listOf(false, true)) {
                    val shared = input(quota).copy(
                        state = UiState(quotaEntry = Entry(
                            quota, lastFailure = failure, attempt = Attempt("refresh", now - 1000).takeIf { busy },
                        )),
                        periods = emptyList(),
                    )
                    val nextAgeChange = now.takeIf { !stale || !busy && !failed }
                    val reset = now + 3_600_000L // row() 默认 resetAt：旧值仍有重置提示，到点要重绘隐藏
                    assertEquals(nextAgeChange ?: reset, WakePlanning.plan(shared, now - 1, zone).nextRenderAt)
                    assertEquals(reset, WakePlanning.plan(shared, now, zone).nextRenderAt)
                    for (at in listOf(now - 1, now, now + 1)) {
                        val muted = stale || at >= now
                        val widget = Projections.widget(shared, at, zone).quota
                        val dialog = Projections.dialog(shared, DialogSelection(Target.QUOTA), at, zone).quota
                        assertEquals(widget, dialog)
                        assertEquals(at >= now, widget.ageStale)
                        val cell = widget.cells.single()
                        assertEquals(if (muted) Signal.Muted else Signal.Normal, cell.signal)
                        assertEquals(if (muted) null else 80, cell.elapsedPercent)
                        val card = DialogText.quota(dialog, at, zone, showReceipt = false).cards.single()
                        assertEquals("43%", card.valueText)
                        // 弹窗格：旧值转灰（填充灰、无外框色），正常读数的填充 / 外框分别取已用 / 时间进度的色标
                        assertEquals(if (muted) Ink.Secondary else Ink.Primary, card.ink)
                        assertEquals(if (muted) QuotaScale.MUTED_FILL else QuotaScale.usedFillColor(43), card.fillArgb)
                        assertEquals(if (muted) null else QuotaScale.elapsedColor(80), card.frameArgb)
                        assertEquals(43, card.valuePct)
                        assertEquals(if (muted) null else 0.8f, card.elapsedFraction)
                        // 2×1 桌面（容量 2）与通用额度行（容量 3，原 2×2 口径）输出同一行
                        val line = WidgetQuotaText.quotaLines(widget, 3, at, zone).single()
                        assertEquals(line, halfQuotaText(widget, at, zone).lines.single())
                        assertEquals("43%", line.value)
                        assertEquals(if (muted) Tone.SEC else Tone.BLUE, line.tone)
                        assertEquals(0.43f, line.used)
                        assertEquals(if (muted) null else 0.8f, line.elapsed)
                    }
                }
            }
        }
    }

    @Test
    fun `重置点安排重绘隐藏刻度 但保留原用量与颜色`() {
        val reset = now + 60_000
        val snapshot = QuotaSnapshot(now, listOf(row(used = 43.0, resetAt = reset)))
        val shared = input(snapshot).copy(periods = emptyList(), state = UiState(quotaEntry = Entry(snapshot)))
        assertEquals(reset, WakePlanning.plan(shared, reset - 1, zone).nextRenderAt)
        val cell = Projections.widget(shared, reset, zone).quota.cells.single()
        assertNull(cell.elapsedPercent)
        assertEquals(Signal.Normal, cell.signal)
        assertEquals(43.0, cell.row?.usedPct)
        assertEquals(Freshness.quotaStaleAt(now), WakePlanning.plan(shared, reset, zone).nextRenderAt)
    }

    @Test
    fun `重置提示独立于刻度安排重绘 stale 旧值 未知窗口同样到点隐藏`() {
        val reset = now + 3_600_000L
        val soon = now + 10 * 60_000L // 早于 40 分钟年龄边界，用于单独锁定「新鲜、无刻度」时的调度
        val aged = now - Freshness.QUOTA_AGE_NOTICE_MS
        // 三种「有重置提示、没有刻度」的情形：节点 stale、查询已过 40 分钟、未知窗口名（无法倒推起点）
        val cases = listOf(
            Triple(row(used = 43.0, resetAt = reset).copy(stale = true), now, reset),
            Triple(row(used = 43.0, resetAt = reset), aged, reset),
            Triple(row(QuotaItemKey("kimi", null, "2h"), used = 43.0, resetAt = soon), now, soon),
        )
        for ((item, queriedAt, itemReset) in cases) {
            val snapshot = QuotaSnapshot(queriedAt, listOf(item))
            val shared = input(snapshot, QuotaDisplay(listOf(QuotaItemSpec(item.key.id, "kimi", item.key.window)))).copy(
                periods = emptyList(),
                state = UiState(quotaEntry = Entry(snapshot)),
            )
            fun hint(at: Long) = Fmt.resetHint(itemReset, at, zone)
            fun meta(at: Long) = WidgetQuotaText.quotaLines(Projections.widget(shared, at, zone).quota, 3, at, zone).single().meta
            fun resetLine(at: Long) = DialogText.card(Projections.dialog(shared, DialogSelection(Target.QUOTA), at, zone).quota.cells.single(), at, zone).resetLine
            // 前提：确实没有刻度（0.8.x 的重绘调度只看刻度，这三种情形都不会安排到点重绘）
            assertNull(Projections.widget(shared, now, zone).quota.cells.single().elapsedPercent)
            assertEquals("${hint(now)} 重置", meta(now))
            assertEquals(hint(now), resetLine(now))
            // 下一次重绘取年龄边界与提示边界的最早者；未知窗口用例两者都新鲜，直接断言就是重置点
            val ageBoundary = Freshness.quotaStaleAt(queriedAt).takeIf { it > now }
            assertEquals(ageBoundary?.coerceAtMost(itemReset) ?: itemReset, WakePlanning.plan(shared, now, zone).nextRenderAt)
            // 年龄边界过后（仍早于重置）：旧值灰显但提示还在，下一次重绘仍是重置点
            val later = now + Freshness.QUOTA_AGE_NOTICE_MS + 1
            if (later < itemReset) {
                assertNull(Projections.widget(shared, later, zone).quota.cells.single().elapsedPercent)
                assertEquals("${hint(later)} 重置", meta(later))
                assertEquals(itemReset, WakePlanning.plan(shared, later, zone).nextRenderAt)
            }
            // 到点：桌面与弹窗同时隐藏；之后只剩年龄边界（若还没到）会重绘
            assertNull(meta(itemReset))
            assertNull(resetLine(itemReset))
            assertEquals(
                Freshness.quotaStaleAt(queriedAt).takeIf { it > itemReset },
                WakePlanning.plan(shared, itemReset, zone).nextRenderAt,
            )
        }
    }

    @Test
    fun `重置提示按天递减并在跨过24h阈值时换成绝对时刻 每次变化前都安排重绘`() {
        val reset = now + (3 * 24 + 5) * 3_600_000L // 3 天 5 小时后：2026-11-05 12:25Z
        val snapshot = QuotaSnapshot(now, listOf(row(used = 43.0, resetAt = reset)))
        val shared = input(snapshot).copy(periods = emptyList(), state = UiState(quotaEntry = Entry(snapshot)))
        fun nextRenderAt(at: Long) = WakePlanning.plan(shared, at, zone).nextRenderAt
        fun meta(at: Long) = WidgetQuotaText.quotaLines(Projections.widget(shared, at, zone).quota, 3, at, zone).single().meta
        fun hint(at: Long) = Fmt.resetHint(reset, at, zone)
        val d1 = reset - 3 * ResetHint.DAY_MS + 1
        val d2 = reset - 2 * ResetHint.DAY_MS + 1
        val d3 = reset - ResetHint.DAY_MS + 1
        // 整天边界：「3天」→「2天」→「1天」，变化前一毫秒仍是旧文案；年龄边界（40 分钟）先到
        val staleAt = Freshness.quotaStaleAt(now)
        assertEquals(staleAt, nextRenderAt(now))
        assertEquals(d1, nextRenderAt(staleAt))
        assertEquals("3天 重置", meta(d1 - 1))
        assertEquals("2天 重置", meta(d1))
        assertEquals(d2, nextRenderAt(d1))
        assertEquals("1天 重置", meta(d2))
        assertEquals(d3, nextRenderAt(d2))
        // 恰好剩 24 小时：下一次重绘就是阈值那一刻（不是立即重绘，也不是到点才重绘）
        assertEquals(d3, nextRenderAt(d3 - 1))
        // 跨过 24h 阈值：「1天」→ 带日期的绝对时刻；之后到点隐藏，不再有提示相关重绘
        assertEquals("1天 重置", meta(d3 - 1))
        assertEquals("11-05 12:25 重置", meta(d3))
        assertEquals(reset, nextRenderAt(d3))
        assertNull(hint(reset))
        assertNull(meta(reset))
        assertEquals(Freshness.quotaStaleAt(now).takeIf { it > reset }, nextRenderAt(reset))
    }

    @Test
    fun `新鲜缓存打开不受旧错误驱动`() = runTest {
        val h = ExperienceHarness(this)
        h.endpoint = h.quotaConfig()
        val snapshot = QuotaSnapshot(h.now - Freshness.QUOTA_DIALOG_MS)
        val error = Failure(ErrorKind.NET, h.now)
        h.state = UiState(endpointRevision = 1, quotaEntry = Entry(snapshot, lastFailure = error))
        h.engine.admit(ResourceKey.Quota(1), OpenIntent.OpenIfStale)
        runCurrent()
        assertEquals(0, h.quotaCalls)
        assertEquals(error, h.state.quotaEntry!!.lastFailure)
        h.now++
        h.engine.admit(ResourceKey.Quota(1), OpenIntent.OpenIfStale)
        runCurrent()
        assertEquals(1, h.quotaCalls)
    }

    @Test
    fun `只有同键刷新才 busy`() {
        val period = TestPeriods.COMMUTE_AM
        val slot = UiSchedule.slotOn(java.time.LocalDate.of(2026, 11, 2), period, zone)
        val key = ResourceKey.Bus(period.id, slot.start)
        val state = UiState(busEntries = listOf(BusEntry(key, Entry(attempt = Attempt("bus", now)))))
        val input = ProjectionInput(state, listOf(period), setOf(period.id), quotaDisplay = QuotaDisplay(), quotaConfigured = true)
        val widget = Projections.widget(input, now, zone)
        assertEquals(PanelStatus.ChooseTrip, widget.bus.status)
        assertFalse(widget.bus.busy)
        assertFalse(widget.quota.busy)
        assertTrue(Projections.dialog(input, DialogSelection(trip = key), now, zone).bus.busy)
        assertFalse(Projections.dialog(input, DialogSelection(trip = key.copy(slotStart = slot.start - 86_400_000)), now, zone).bus.busy)
        assertFalse(Projections.dialog(input, DialogSelection(trip = key.copy(revision = 1)), now, zone).bus.busy)
    }

    @Test
    fun `无执行者恢复中断`() {
        val key = ResourceKey.Bus("am", now)
        val attempt = Attempt("live", now - 10)
        val s = UiState(
            busEntries = listOf(BusEntry(key, Entry(attempt = attempt), SlotWork.Claimed)),
            quotaEntry = Entry(attempt = Attempt("orphan", now - 10)),
        )
        val recovered = s.recoverOrphans(setOf("live"), now)
        assertEquals(attempt, recovered.busEntries.single().entry.attempt)
        assertNull(recovered.quotaEntry?.attempt)
        assertEquals(Failure(at = now, interrupted = true), recovered.quotaEntry?.lastFailure)
        val fullyRecovered = recovered.recoverOrphans(emptySet(), now)
        assertEquals(SlotWork.Pending, fullyRecovered.busEntries.single().autoWork)
        assertEquals(Failure(at = now, interrupted = true), fullyRecovered.busEntries.single().entry.lastFailure)
    }

    @Test
    fun `额度面板总览上游时间取可见项最新值 不受已停用节点拖累且兼容旧快照`() {
        val tFast = now - 2 * 60_000L // 5 分钟套餐：2 分钟前刚刷新
        val tSlow = now - 14 * 60_000L // 15 分钟套餐：14 分钟前刷新
        val tDisabledFaster = now - 60_000L // 已停用节点：1 分钟前刷新
        val glmRow = QuotaItemRow(QuotaItemKey("glm", window = "5h"), usedPct = 30.0, observedAt = tFast)
        val codexRow = QuotaItemRow(QuotaItemKey("codex-1", window = "1w"), usedPct = 60.0, observedAt = tSlow)
        val hiddenRow = QuotaItemRow(QuotaItemKey("ag-mfe", "gemini", "5h"), usedPct = 10.0, observedAt = tDisabledFaster)
        val noTimeRow = QuotaItemRow(QuotaItemKey("kimi", window = "5h"), usedPct = 5.0, observedAt = null)

        val snap = QuotaSnapshot(
            queriedAt = now,
            items = listOf(glmRow, codexRow, hiddenRow, noTimeRow),
            observedAt = tDisabledFaster,
            itemObservedKnown = true,
        )
        val specGlm = QuotaItemSpec("glm/5h", "GLM", "5h", node = "glm")
        val specCodex = QuotaItemSpec("codex-1/1w", "Codex", "1w", node = "codex-1")
        val specHidden = QuotaItemSpec("ag-mfe/gemini/5h", "Gemini", "5h", enabled = false, node = "ag-mfe", pool = "gemini")
        val specNoTime = QuotaItemSpec("kimi/5h", "Kimi", "5h", node = "kimi")

        // 1. 可见项含 5 分钟与 15 分钟套餐，总览取可见项最新（tFast），忽略已停用的更快节点（tDisabledFaster）
        val mixedDisplay = QuotaDisplay(listOf(specGlm, specCodex, specHidden, specNoTime))
        val mixedPanel = Projections.widget(input(snap, mixedDisplay), now, zone).quota
        assertEquals(tFast, mixedPanel.observedAt)

        // 2. 停用 5 分钟套餐后，总览自然变为剩余可见项里最新的 tSlow
        val onlySlowDisplay = QuotaDisplay(listOf(specGlm.copy(enabled = false), specCodex, specHidden, specNoTime))
        val onlySlowPanel = Projections.widget(input(snap, onlySlowDisplay), now, zone).quota
        assertEquals(tSlow, onlySlowPanel.observedAt)

        // 3. 新快照中可见项均无 observedAt，但停用项有 observedAt → 总览为 null，不泄露停用节点时间
        val onlyNoTimeDisplay = QuotaDisplay(listOf(specGlm.copy(enabled = false), specCodex.copy(enabled = false), specHidden, specNoTime))
        val onlyNoTimePanel = Projections.widget(input(snap, onlyNoTimeDisplay), now, zone).quota
        assertNull(onlyNoTimePanel.observedAt)

        // 4. 新快照中可见项均无 observedAt，且另有无窗口空节点提供 observed_at → 经 QuotaParser -> toUi 后不误判为旧快照，总览为 null
        val emptyNodeJson = """
            {
              "object": "relay_upstream_status",
              "schema_version": 2,
              "upstreams": {
                "kimi": {
                  "windows": { "5h": { "used_percent": 15.0 } }
                },
                "empty-node": {
                  "observed_at": "2026-11-02T07:24:00Z",
                  "windows": {}
                }
              }
            }
        """.trimIndent()
        val emptyNodeSnap = QuotaParser.parse(Json.parseToJsonElement(emptyNodeJson).jsonObject).toUi(now)
        assertTrue(emptyNodeSnap.itemObservedKnown)
        assertEquals(Instant.parse("2026-11-02T07:24:00Z").toEpochMilli(), emptyNodeSnap.observedAt)
        val emptyNodePanel = Projections.widget(input(emptyNodeSnap, QuotaDisplay(listOf(specNoTime))), now, zone).quota
        assertEquals(PanelStatus.Ready, emptyNodePanel.status)
        assertNull(emptyNodePanel.observedAt)

        // 5. 升级前旧快照（itemObservedKnown == false 且项级 observedAt 全为 null，仅有快照级 observedAt）→ 平滑回落快照级时间
        val legacySnap = QuotaSnapshot(
            queriedAt = now,
            items = listOf(glmRow.copy(observedAt = null), codexRow.copy(observedAt = null)),
            observedAt = tSlow,
        )
        val legacyPanel = Projections.widget(input(legacySnap, QuotaDisplay(listOf(specGlm, specCodex))), now, zone).quota
        assertEquals(tSlow, legacyPanel.observedAt)

        // 6. 全部停用（PanelStatus.Disabled）→ 不暴露已停用节点的时间，总览 observedAt 为 null
        val allDisabledDisplay = QuotaDisplay(listOf(specGlm.copy(enabled = false), specCodex.copy(enabled = false)))
        val allDisabledPanel = Projections.widget(input(snap, allDisabledDisplay), now, zone).quota
        assertEquals(PanelStatus.Disabled, allDisabledPanel.status)
        assertNull(allDisabledPanel.observedAt)

        // 7. 非 Ready 状态（Reading / Unconfigured / NoSnapshot）均不输出 observedAt
        assertNull(Projections.widget(ProjectionInput(), now, zone).quota.observedAt)
        assertNull(
            Projections.widget(
                ProjectionInput(UiState(quotaEntry = Entry(snap)), emptyList(), quotaDisplay = QuotaDisplay(), quotaConfigured = false),
                now, zone,
            ).quota.observedAt,
        )
        assertNull(
            Projections.widget(
                input(display = QuotaDisplay()).copy(state = UiState()),
                now, zone,
            ).quota.observedAt,
        )

        // 8. Ready 空快照：upstreams: {} 为 null；仅无窗口空节点返回 observed_at 时回落快照级 observedAt
        val pureEmptySnap = QuotaParser.parse(
            Json.parseToJsonElement("""{"object":"relay_upstream_status","schema_version":2,"upstreams":{}}""").jsonObject,
        ).toUi(now)
        val pureEmptyPanel = Projections.widget(input(pureEmptySnap, QuotaDisplay()), now, zone).quota
        assertEquals(PanelStatus.Ready, pureEmptyPanel.status)
        assertNull(pureEmptyPanel.observedAt)

        val onlyEmptyNodeSnap = QuotaParser.parse(
            Json.parseToJsonElement(
                """{"object":"relay_upstream_status","schema_version":2,"upstreams":{"empty":{"observed_at":"2026-11-02T07:24:00Z","windows":{}}}}""",
            ).jsonObject,
        ).toUi(now)
        val onlyEmptyNodePanel = Projections.widget(input(onlyEmptyNodeSnap, QuotaDisplay()), now, zone).quota
        assertEquals(PanelStatus.Ready, onlyEmptyNodePanel.status)
        assertEquals(Instant.parse("2026-11-02T07:24:00Z").toEpochMilli(), onlyEmptyNodePanel.observedAt)
    }
}
