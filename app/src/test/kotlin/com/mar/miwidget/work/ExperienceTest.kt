@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package com.mar.miwidget.work

import com.mar.miwidget.client.chelaile.BusEta
import com.mar.miwidget.client.chelaile.LineRealtime
import com.mar.miwidget.client.quota.AuthExpiredException
import com.mar.miwidget.client.quota.QuotaConfigException
import com.mar.miwidget.config.QuotaSettings.Endpoint
import com.mar.miwidget.config.QuotaDisplaySettings
import com.mar.miwidget.config.QuotaSettings.EndpointRead
import com.mar.miwidget.config.TripConfig
import com.mar.miwidget.data.*
import com.mar.miwidget.data.Target
import com.mar.miwidget.app.RenderQueue
import com.mar.miwidget.ui.DialogText
import com.mar.miwidget.ui.Ink
import com.mar.miwidget.ui.dialog.DialogCommand
import com.mar.miwidget.ui.dialog.DialogSession
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.time.Instant
import java.time.ZoneId

internal class ExperienceHarness(scope: TestScope) {
    var now = Instant.parse("2026-11-02T07:25:00Z").toEpochMilli()
    var zone: ZoneId = ZoneId.of("UTC")
    var trips: List<TripConfig> = emptyList()
    var endpoint: EndpointRead = EndpointRead.Missing()
    var state = UiState()
    var plans = mutableListOf<WakePlan>()
    var fetchScheduleChanges = mutableListOf<Boolean>()
    var displayConfig: QuotaDisplaySettings.DisplayConfig? = null
    var lineCalls = 0
    var quotaCalls = 0
    var onLine: suspend (BusLineCfg) -> LineRealtime = { lineResult() }
    var onQuota: suspend (EndpointRead.Valid) -> QuotaSnapshot = { QuotaSnapshot(0) }
    var onChanged: () -> Unit = {}
    var readTrips: () -> List<TripConfig> = { trips }
    var beforeUpdate: () -> Unit = {}
    var jitter: (Long) -> Long = { 0 }

    val engine = ExperienceEngine(
        scope = scope.backgroundScope,
        update = { transform ->
            beforeUpdate()
            transform(state).also { state = it }
        },
        readTrips = { readTrips() },
        readEndpoint = { endpoint },
        readDisplay = { displayConfig },
        queryBusLine = { lineCalls++; onLine(it) },
        queryQuota = { quotaCalls++; onQuota(it) },
        notify = { onChanged() },
        schedule = { plan, _, fetchChanged ->
            plans += plan
            fetchScheduleChanges += fetchChanged
        },
        now = { now },
        zone = { zone },
        jitter = { jitter(it) },
    )

    suspend fun setDisplay(config: QuotaDisplaySettings.DisplayConfig) {
        displayConfig = config
        engine.reloadDisplay()
    }

    fun bus(key: ResourceKey.Bus): BusEntry = state.busEntries.single { it.key == key }

    fun quotaConfig(revision: Long = 1) = EndpointRead.Valid(Endpoint("https://example.test", "token"), revision)

    fun manual(id: String = "manual", lines: Int = 1): TripConfig =
        TestPeriods.trips.first().let {
            it.copy(id = id, hour = null, minute = null, revision = 1, lines = it.lines.take(lines))
        }

    fun lineResult(seconds: Int = 120) = LineRealtime(
        lineId = "", lineName = "", direction = 1, endStationName = "", targetOrder = 1,
        realData = true, etas = listOf(BusEta(seconds, -1, null)),
    )
}

class ExperienceTest {
    @Test
    fun `公交不再自动拉取 手刷不受时窗限制 任意起点均可查询`() = runTest {
        val h = ExperienceHarness(this)
        val trip = TestPeriods.trips.first().copy(revision = 7)
        h.trips = listOf(trip)
        h.engine.reconcile()
        // 自动调度已停用：reconcile(fetch = true) 只会拉额度，不再为公交发起任何请求，也不认领自动窗口
        h.engine.reconcile(fetch = true)
        runCurrent()
        assertEquals(0, h.lineCalls)
        assertEquals(emptyList<BusEntry>(), h.state.busEntries)
        assertEquals(null, Projections.widget(h.engine.inputs.value, h.now, h.zone).bus.nextAutoSlot)

        // 以任意时刻为起点（没有时窗）手刷：全线路查询
        val key = ResourceKey.Bus(trip.id, h.now, trip.revision)
        h.engine.submit(key, OpenIntent.RefreshNow)
        runCurrent()
        assertEquals(trip.lines.size, h.lineCalls)

        // 行程版本对不上的键仍被接纳层拒绝
        h.engine.submit(key.copy(revision = 6), OpenIntent.RefreshNow)
        runCurrent()
        assertEquals(trip.lines.size, h.lineCalls)

        // 时点之外（例如次日）照样可查：没有时窗就没有"时段外"
        h.now += 26 * 3600_000L
        h.engine.submit(ResourceKey.Bus(trip.id, h.now, trip.revision), OpenIntent.RefreshNow)
        runCurrent()
        assertEquals(2 * trip.lines.size, h.lineCalls)
    }

    @Test
    fun `额度弹窗真实版本的请求通过接纳并产生同版本回执`() = runTest {
        val h = ExperienceHarness(this)
        h.endpoint = h.quotaConfig(19)
        h.setDisplay(QuotaDisplaySettings.DisplayConfig())
        h.engine.reconcile()
        val input = h.engine.inputs.value
        val (opened, commands) = DialogSession(Target.QUOTA).consumeOpen(
            input, OpenIntent.OpenIfStale, null, null, h.now, h.zone,
        )
        val request = commands.single() as DialogCommand.Request
        h.engine.submit(request.key, request.intent)
        runCurrent()
        assertEquals(1, h.quotaCalls)
        val panel = Projections.widget(h.engine.inputs.value, h.now, h.zone).quota
        assertTrue(checkNotNull(opened.quotaBaseline).completed(panel))

        h.now++
        val (refreshed, manualCommands) = opened.refresh(h.engine.inputs.value, h.now, h.zone)
        assertFalse(checkNotNull(refreshed.quotaBaseline).completed(panel))
        val manual = manualCommands.single() as DialogCommand.Request
        h.engine.submit(manual.key, manual.intent)
        runCurrent()
        assertEquals(2, h.quotaCalls)
        assertTrue(checkNotNull(refreshed.quotaBaseline).completed(
            Projections.widget(h.engine.inputs.value, h.now, h.zone).quota,
        ))
    }

    @Test
    fun `额度认证和配置失败停排 仍可手刷且换版本恢复`() = runTest {
        for ((kind, error) in listOf(
            ErrorKind.AUTH to AuthExpiredException(),
            ErrorKind.CONFIG to QuotaConfigException("bad endpoint"),
        )) {
            val h = ExperienceHarness(this)
            h.endpoint = h.quotaConfig()
            h.onQuota = { throw error }
            h.engine.reconcile(fetch = true)
            runCurrent()
            assertEquals(kind, h.state.quotaEntry?.lastFailure?.kind)
            assertNull(h.plans.last().nextFetchAt)

            // 即使曾经持久化了一个已到期的 deadline，当前版本也不能被自动唤醒。
            h.state = h.state.copy(quotaEntry = h.state.quotaEntry?.copy(nextAttemptAt = h.now))
            h.engine.reconcile(fetch = true)
            h.engine.submit(ResourceKey.Quota(1), OpenIntent.OpenIfStale)
            runCurrent()
            assertEquals(1, h.quotaCalls)
            assertNull(h.plans.last().nextFetchAt)

            h.engine.submit(ResourceKey.Quota(1), OpenIntent.RefreshNow)
            runCurrent()
            assertEquals(2, h.quotaCalls)
            h.onQuota = { QuotaSnapshot(0) }
            h.engine.changeEndpoint { h.quotaConfig(2).also { h.endpoint = it } }
            runCurrent()
            assertEquals(3, h.quotaCalls)
            assertNull(h.state.quotaEntry?.lastFailure)
            assertEquals(h.now + Freshness.QUOTA_FRESH_MS, h.plans.last().nextFetchAt)
        }
    }

    @Test
    fun `首批无缓存显示进度 零车次显示失败线路`() = runTest {
        val h = ExperienceHarness(this)
        val trip = h.manual(lines = 2)
        h.trips = listOf(trip)
        val key = ResourceKey.Bus(trip.id, h.now, trip.revision)
        val fail = CompletableDeferred<Unit>()
        val complete = CompletableDeferred<Unit>()
        h.onLine = { line ->
            if (line.line == trip.lines.first().name) {
                fail.await()
                throw IOException()
            }
            complete.await()
            h.lineResult().copy(etas = emptyList())
        }
        h.engine.submit(key, OpenIntent.RefreshNow)
        runCurrent()
        fun model() = DialogText.bus(
            Projections.dialog(h.engine.inputs.value, DialogSelection(Target.BUS, key), h.now, h.zone).bus,
            h.now, h.zone,
        )
        assertEquals("已更新 0/2 · ${trip.lines.joinToString("、") { it.name }} 查询中", model().progressLine)
        // 无快照的忙状态：底部状态行直接复用进度文案。
        assertEquals(model().progressLine, model().statusLine.text)
        assertEquals(Ink.Secondary, model().statusLine.ink)

        fail.complete(Unit)
        runCurrent()
        assertEquals("已更新 0/2 · 1 条失败 · ${trip.lines.last().name} 查询中", model().progressLine)
        val failedLines = listOf("${trip.lines.first().name} · 网络异常")
        assertEquals(failedLines, model().failure?.details)
        assertEquals(model().progressLine, model().statusLine.text)

        complete.complete(Unit)
        runCurrent()
        val terminal = model()
        assertNull(terminal.progressLine)
        assertFalse(terminal.showHeader)
        // 没有时窗：零车次不再罗列线路，统一为暂无车次（失败线路仍留在 failure.details）
        assertEquals("暂无车次", terminal.emptyLine)
        assertEquals(failedLines, terminal.failure?.details)
    }

    @Test
    fun `清凭证与旧响应交错不回魂`() = runTest {
        val h = ExperienceHarness(this)
        val old = CompletableDeferred<Unit>()
        var cancelled = false
        h.onQuota = {
            try {
                withContext(NonCancellable) { old.await() }
                QuotaSnapshot(0, listOf(QuotaItemRow(QuotaItemKey("glm", window = "5h"), usedPct = 99.0)))
            } finally {
                cancelled = !kotlin.coroutines.coroutineContext[kotlinx.coroutines.Job]!!.isActive
            }
        }
        h.engine.changeEndpoint { h.quotaConfig().also { h.endpoint = it } }
        runCurrent()
        assertEquals(1, h.quotaCalls)
        val oldId = h.state.quotaEntry!!.attempt!!.requestId
        h.engine.changeEndpoint { EndpointRead.Missing(2).also { h.endpoint = it } }
        assertEquals(2L, h.state.endpointRevision)
        assertEquals(Entry<QuotaSnapshot>(), h.state.quotaEntry)
        assertNull(h.state.quota)
        old.complete(Unit)
        runCurrent()
        assertTrue(cancelled)
        assertEquals(Entry<QuotaSnapshot>(), h.state.quotaEntry)
        h.onQuota = { QuotaSnapshot(0) }
        h.engine.changeEndpoint { h.quotaConfig(3).also { h.endpoint = it } }
        assertNotEquals(oldId, h.state.quotaEntry!!.attempt!!.requestId)
        runCurrent()
        assertNotNull(h.state.quotaEntry!!.snapshot)
    }

    @Test
    fun `A到B逆序与同键旧id迟到`() = runTest {
        val h = ExperienceHarness(this)
        h.trips = listOf(h.manual("A"), h.manual("B"))
        val a = ResourceKey.Bus("A", h.now, 1)
        val b = ResourceKey.Bus("B", h.now, 1)
        val first = CompletableDeferred<Unit>()
        h.onLine = {
            if (h.lineCalls == 1) first.await()
            h.lineResult(h.lineCalls * 60)
        }
        h.engine.admit(a, OpenIntent.RefreshNow)
        runCurrent()
        val oldId = h.bus(a).entry.attempt!!.requestId
        h.engine.admit(b, OpenIntent.RefreshNow)
        runCurrent()
        assertEquals(120, h.bus(b).entry.snapshot!!.rows.single().travelTimeSec)
        assertNull(h.bus(a).entry.snapshot)
        // Simulate a newer id persisted immediately before the older response's edit.
        val newAttempt = Attempt("newer", h.now)
        h.beforeUpdate = {
            if (h.bus(a).entry.attempt?.requestId == oldId) {
                val stored = h.bus(a)
                h.state = h.state.withBus(stored.copy(entry = Entry(attempt = newAttempt)))
            }
        }
        first.complete(Unit)
        runCurrent()
        assertEquals(newAttempt, h.bus(a).entry.attempt)
        assertNull(h.bus(a).entry.snapshot)
        assertEquals(120, h.bus(b).entry.snapshot!!.rows.single().travelTimeSec)
    }

    @Test
    fun `同键连点只建一个执行者`() = runTest {
        val h = ExperienceHarness(this)
        val key = ResourceKey.Bus("manual", h.now, 1)
        h.trips = listOf(h.manual())
        h.onLine = { awaitCancellation() }
        repeat(12) { h.engine.submit(key, OpenIntent.RefreshNow) }
        runCurrent()
        assertEquals(1, h.lineCalls)
        val attempt = h.bus(key).entry.attempt!!
        h.engine.reconcile()
        assertEquals(attempt, h.bus(key).entry.attempt)
        h.engine.cancel(key)
        h.engine.submit(key, OpenIntent.RefreshNow)
        runCurrent()
        assertEquals(2, h.lineCalls)
        assertNotEquals(attempt.requestId, h.bus(key).entry.attempt!!.requestId)
    }

    @Test
    fun `处理一次命令异常后仍接纳下一次请求`() = runTest {
        val h = ExperienceHarness(this)
        h.endpoint = h.quotaConfig()
        h.beforeUpdate = { throw IllegalStateException("test storage failure") }
        h.engine.submit(ResourceKey.Quota(1), OpenIntent.RefreshNow)
        runCurrent()
        assertEquals(0, h.quotaCalls)

        h.beforeUpdate = {}
        h.engine.submit(ResourceKey.Quota(1), OpenIntent.RefreshNow)
        runCurrent()
        assertEquals(1, h.quotaCalls)
        assertNotNull(h.state.quotaEntry?.snapshot)
    }

    @Test
    fun `两目标互不清错`() = runTest {
        val h = ExperienceHarness(this)
        h.trips = listOf(h.manual())
        h.endpoint = h.quotaConfig()
        val key = ResourceKey.Bus("manual", h.now, 1)
        h.onLine = { throw IOException() }
        h.engine.admit(key, OpenIntent.RefreshNow)
        runCurrent()
        val failure = h.bus(key).entry.lastFailure
        assertEquals(ErrorKind.NET, failure?.kind)
        h.engine.admit(ResourceKey.Quota(1), OpenIntent.RefreshNow)
        runCurrent()
        assertEquals(failure, h.bus(key).entry.lastFailure)
        h.onQuota = { throw IOException() }
        h.engine.admit(ResourceKey.Quota(1), OpenIntent.RefreshNow)
        runCurrent()
        val quotaFailure = h.state.quotaEntry!!.lastFailure
        h.onLine = { h.lineResult() }
        h.engine.admit(key, OpenIntent.RefreshNow)
        runCurrent()
        assertNull(h.bus(key).entry.lastFailure)
        assertEquals(quotaFailure, h.state.quotaEntry!!.lastFailure)
    }

    @Test
    fun `慢线未回快线已发布`() = runTest {
        val h = ExperienceHarness(this)
        val trip = h.manual(lines = 2)
        h.trips = listOf(trip)
        val slow = CompletableDeferred<Unit>()
        h.onLine = {
            if (it.lineId == trip.lines[1].lineId) slow.await()
            h.lineResult()
        }
        val key = ResourceKey.Bus(trip.id, h.now, 1)
        h.engine.admit(key, OpenIntent.RefreshNow)
        runCurrent()
        val partial = h.bus(key).partial!!
        assertEquals(listOf(1), partial.progress!!.pendingIndices)
        assertEquals(listOf(0), partial.rows.map { it.lineIndex })
        val at = partial.rows.single().arrivalTime
        h.now += 17_000
        slow.complete(Unit)
        runCurrent()
        val complete = h.bus(key)
        assertNull(complete.partial)
        assertNull(complete.entry.attempt)
        assertEquals(at, complete.entry.snapshot!!.rows.first().arrivalTime)
    }

    @Test
    fun `宿主绘制阻塞不延迟HTTP且末帧不丢`() = runTest {
        val h = ExperienceHarness(this)
        h.endpoint = h.quotaConfig()
        val allowFirstDraw = CompletableDeferred<Unit>()
        val frames = mutableListOf<UiState>()
        val queue = RenderQueue(backgroundScope) {
            frames += h.engine.inputs.value.state!!
            if (frames.size == 1) allowFirstDraw.await()
        }
        h.onChanged = queue::signal
        h.engine.reconcile()
        runCurrent()
        h.engine.admit(ResourceKey.Quota(1), OpenIntent.RefreshNow)
        runCurrent()
        assertEquals(1, h.quotaCalls)
        assertEquals(1, frames.size)
        assertNotNull(h.state.quotaEntry!!.snapshot)
        allowFirstDraw.complete(Unit)
        runCurrent()
        assertEquals(2, frames.size)
        assertEquals(h.state, frames.last())
    }

    @Test
    fun `读错保留上次值并恢复订阅`() = runTest {
        val h = ExperienceHarness(this)
        h.trips = listOf(h.manual("A"))
        val allowRetry = CompletableDeferred<Unit>()
        var subscriptions = 0
        backgroundScope.launch {
            flow {
                subscriptions++
                if (subscriptions == 2) h.trips = listOf(h.manual("B"))
                emit(Unit)
                if (subscriptions == 1) throw IOException()
            }.retryReads { allowRetry.await() }.collect { h.engine.reconcile() }
        }
        runCurrent()
        h.readTrips = { throw IOException() }
        h.engine.reconcile()
        assertEquals(listOf("A"), h.engine.inputs.value.periods!!.map { it.id })
        h.engine.admit(ResourceKey.Bus("A", h.now, 1), OpenIntent.RefreshNow)
        runCurrent()
        assertEquals(0, h.lineCalls)
        h.readTrips = { h.trips }
        allowRetry.complete(Unit)
        runCurrent()
        assertEquals(2, subscriptions)
        assertEquals(listOf("B"), h.engine.inputs.value.periods!!.map { it.id })
        assertEquals(mapOf("B" to 1L), h.engine.inputs.value.state!!.tripRevisions)
    }

    // ---- 额度显示范围：按项 id 解析（额度自适应-架构设计 §6、§9） ----

    private fun quotaRow(node: String, used: Double?, window: String = "5h", pool: String? = null) =
        QuotaItemRow(QuotaItemKey(node, pool, window), nodeDisplayName = node, poolDisplayName = pool?.uppercase(), usedPct = used)

    private fun quotaPanel(h: ExperienceHarness) = Projections.widget(h.engine.inputs.value, h.now, h.zone).quota

    @Test
    fun `显示配置未读到时额度面板 Reading 读到后立即按项解析`() = runTest {
        val h = ExperienceHarness(this)
        h.displayConfig = null
        h.onQuota = { QuotaSnapshot(0, listOf(quotaRow("glm", 43.0), quotaRow("codex-1", 7.0, "1w"))) }
        h.engine.changeEndpoint { h.quotaConfig().also { h.endpoint = it } }
        runCurrent()
        assertEquals(1, h.quotaCalls)
        assertNull(h.engine.inputs.value.quotaDisplay)
        assertEquals(PanelStatus.Reading, quotaPanel(h).status)
        h.setDisplay(QuotaDisplaySettings.DisplayConfig())
        val ready = quotaPanel(h)
        assertEquals(PanelStatus.Ready, ready.status)
        assertEquals(listOf("glm/5h", "codex-1/1w"), ready.cells.map { it.spec.id })
        assertEquals(listOf("glm 5h", "codex-1 1w"), ready.cells.map { it.spec.name })
        assertEquals(2, ready.providedCount)

        // 用户顺序优先，不在顺序里的按发现顺序追加；停用项不出现
        h.setDisplay(QuotaDisplaySettings.DisplayConfig(order = listOf("codex-1/1w"), disabled = setOf("glm/5h")))
        val custom = quotaPanel(h)
        assertEquals(listOf("codex-1/1w"), custom.cells.map { it.spec.id })
        assertEquals(1, custom.providedCount)
        assertEquals(PanelStatus.Ready, custom.status)

        // 全部停用 → Disabled
        h.setDisplay(QuotaDisplaySettings.DisplayConfig(disabled = setOf("glm/5h", "codex-1/1w")))
        assertEquals(PanelStatus.Disabled, quotaPanel(h).status)
    }

    @Test
    fun `上游消失的项立即退出 不保留旧值 changedIds 按 id 只计可见项`() = runTest {
        val h = ExperienceHarness(this)
        h.displayConfig = QuotaDisplaySettings.DisplayConfig(disabled = setOf("codex-1/1w"))
        var round = 0
        h.onQuota = {
            round++
            if (round == 1) QuotaSnapshot(0, listOf(quotaRow("glm", 43.0), quotaRow("codex-1", 7.0, "1w"), quotaRow("kimi", 1.0)))
            else QuotaSnapshot(0, listOf(quotaRow("glm", 50.0), quotaRow("codex-1", 9.0, "1w"), quotaRow("kimi", 1.0)))
        }
        h.engine.changeEndpoint { h.quotaConfig().also { h.endpoint = it } }
        runCurrent()
        assertEquals(listOf("glm/5h", "kimi/5h"), quotaPanel(h).cells.map { it.spec.id })
        h.engine.submit(ResourceKey.Quota(1), OpenIntent.RefreshNow)
        runCurrent()
        val panel = quotaPanel(h)
        // 停用的 codex 仍在且读数有变化；回执只计可见的 glm。
        assertEquals(listOf("glm/5h", "kimi/5h"), panel.cells.map { it.spec.id })
        assertEquals(50.0, panel.cells.first { it.spec.id == "glm/5h" }.row!!.usedPct!!, 0.0)
        assertEquals(1, panel.changedCount)
        assertEquals(listOf("glm/5h", "codex-1/1w"), h.state.quotaEntry!!.snapshot!!.changedIds)
        assertEquals("已更新 1 项", DialogText.quota(panel, h.now, h.zone, showReceipt = true).receiptLine)

        // 再刷一次：kimi 和 codex 消失 → 立即退出，且没有占位/旧值
        h.onQuota = { QuotaSnapshot(0, listOf(quotaRow("glm", 50.0))) }
        h.engine.submit(ResourceKey.Quota(1), OpenIntent.RefreshNow)
        runCurrent()
        val gone = quotaPanel(h)
        assertEquals(listOf("glm/5h"), gone.cells.map { it.spec.id })
        assertEquals(0, gone.changedCount)
        assertEquals(emptyList<String>(), h.state.quotaEntry!!.snapshot!!.changedIds)
    }

    @Test
    fun `命名冲突按快照全量项计算 不受启停影响 自定义名优先`() = runTest {
        val h = ExperienceHarness(this)
        h.displayConfig = QuotaDisplaySettings.DisplayConfig()
        h.onQuota = {
            QuotaSnapshot(
                0,
                listOf(
                    QuotaItemRow(QuotaItemKey("ag-mfe", "gemini", "5h"), poolDisplayName = "Gemini", usedPct = 1.0),
                    QuotaItemRow(QuotaItemKey("ag-mfr", "gemini", "5h"), poolDisplayName = "Gemini", usedPct = 2.0),
                ),
            )
        }
        h.engine.changeEndpoint { h.quotaConfig().also { h.endpoint = it } }
        runCurrent()
        assertEquals(listOf("ag-mfe Gemini", "ag-mfr Gemini"), quotaPanel(h).cells.map { it.spec.base })
        h.setDisplay(QuotaDisplaySettings.DisplayConfig(disabled = setOf("ag-mfr/gemini/5h")))
        assertEquals(listOf("ag-mfe Gemini"), quotaPanel(h).cells.map { it.spec.base })
        h.setDisplay(QuotaDisplaySettings.DisplayConfig(disabled = setOf("ag-mfr/gemini/5h"), aliases = mapOf("ag-mfe/gemini/5h" to "我的")))
        assertEquals(listOf("我的"), quotaPanel(h).cells.map { it.spec.base })
    }

    @Test
    fun `设置仅获已核对的全量项并拒绝已消失或旧凭证的改名`() = runTest {
        val h = ExperienceHarness(this)
        val row = quotaRow("glm", 43.0)
        h.displayConfig = QuotaDisplaySettings.DisplayConfig(disabled = setOf(row.key.id))
        h.endpoint = EndpointRead.Missing(2)
        h.state = h.state.copy(endpointRevision = 1, quotaEntry = Entry(snapshot = QuotaSnapshot(h.now, listOf(row))))
        h.beforeUpdate = { throw IOException("state unavailable") }
        h.engine.reconcile()
        assertTrue(h.engine.inputs.value.quotaDisplay!!.items.isEmpty())

        h.beforeUpdate = {}
        h.onQuota = { QuotaSnapshot(0, listOf(row)) }
        h.engine.changeEndpoint { h.quotaConfig(3).also { h.endpoint = it } }
        runCurrent()
        val spec = h.engine.inputs.value.quotaDisplay!!.items.single()
        assertFalse(spec.enabled)
        assertEquals("glm", spec.defaultBase)

        h.engine.editQuotaDisplay(2, row.key.id, null) { error("旧凭证不得改名") }
        h.engine.editQuotaDisplay(3, row.key.id, null) {
            checkNotNull(h.displayConfig).copy(aliases = mapOf(row.key.id to "我的额度"))
        }
        val aliased = h.engine.inputs.value.quotaDisplay!!.items.single()
        assertEquals("我的额度", aliased.base)
        assertEquals("glm", aliased.defaultBase)

        h.onQuota = { QuotaSnapshot(0, items = emptyList()) }
        h.engine.submit(ResourceKey.Quota(3), OpenIntent.RefreshNow)
        runCurrent()
        assertTrue(h.engine.inputs.value.quotaDisplay!!.items.isEmpty())
        h.engine.editQuotaDisplay(3, row.key.id, null) { error("已消失的项不得改名") }
    }

    @Test
    fun `改名乐观更新写入失败时回滚 成功时发布事务返回值`() = runTest {
        val h = ExperienceHarness(this)
        val row = quotaRow("glm", 43.0)
        val config = QuotaDisplaySettings.DisplayConfig()
        h.displayConfig = config
        h.onQuota = { QuotaSnapshot(0, listOf(row)) }
        h.engine.changeEndpoint { h.quotaConfig().also { h.endpoint = it } }
        runCurrent()
        fun spec() = h.engine.inputs.value.quotaDisplay!!.items.single()
        val rename: (QuotaDisplaySettings.DisplayConfig) -> QuotaDisplaySettings.DisplayConfig =
            { current -> with(QuotaDisplaySettings) { current.withAlias(row.key.id, "  新名称  ") } }
        val failure = runCatching {
            h.engine.editQuotaDisplay(1, row.key.id, rename) {
                assertEquals("新名称", spec().base)
                throw IOException("write failed")
            }
        }
        assertTrue(failure.exceptionOrNull() is IOException)
        assertEquals("glm", spec().base)
        h.engine.editQuotaDisplay(1, row.key.id, rename) {
            assertEquals("新名称", spec().base)
            rename(config.copy(disabled = setOf(row.key.id)))
        }
        assertEquals("新名称", spec().base)
        assertFalse(spec().enabled)
    }

    @Test
    fun `readConfig 读到显示设置后立即解析`() = runTest {
        val h = ExperienceHarness(this)
        h.displayConfig = QuotaDisplaySettings.DisplayConfig(order = listOf("codex-1/1w"))
        h.onQuota = { QuotaSnapshot(0, listOf(quotaRow("glm", 43.0), quotaRow("codex-1", 7.0, "1w"))) }
        h.engine.changeEndpoint { h.quotaConfig().also { h.endpoint = it } }
        runCurrent()
        assertEquals(listOf("codex-1/1w", "glm/5h"), quotaPanel(h).cells.map { it.spec.id })
        assertEquals(PanelStatus.Ready, quotaPanel(h).status)
    }

    @Test
    fun `遗留 Pending 自动标记在对账时清除 且切走可取消手刷`() = runTest {
        val h = ExperienceHarness(this)
        val trip = h.manual("t1", lines = 1)
        val key = ResourceKey.Bus(trip.id, h.now, trip.revision)
        h.trips = listOf(trip)
        // 模拟旧版本遗留的 SlotWork.Pending 缓存条目
        h.state = UiState(
            tripRevisions = mapOf(trip.id to trip.revision),
            busEntries = listOf(BusEntry(key, Entry(), autoWork = SlotWork.Pending)),
        )
        val gate = CompletableDeferred<Unit>()
        var cancelled = false
        h.onLine = {
            try {
                gate.await()
                h.lineResult()
            } catch (e: kotlinx.coroutines.CancellationException) {
                cancelled = true
                throw e
            }
        }
        h.engine.reconcile()
        assertEquals(null, h.bus(key).autoWork)
        // 手动刷新后立即撤销：不再被旧 Claimed 语义拦截，在途查询被取消
        h.engine.submit(key, OpenIntent.RefreshNow)
        runCurrent()
        assertEquals(null, h.bus(key).autoWork)
        h.engine.cancel(key)
        runCurrent()
        assertTrue(cancelled)
        assertNull(h.bus(key).entry.attempt)
    }

    @Test
    fun `额度失败退避以 commit 时刻而非网络返回时刻为起点`() = runTest {
        val h = ExperienceHarness(this)
        h.endpoint = h.quotaConfig()
        val netReturnAt = h.now
        h.onQuota = { throw IOException("network fail") }

        var injectWriteFail = true
        h.beforeUpdate = {
            if (h.quotaCalls > 0 && injectWriteFail) {
                injectWriteFail = false
                // 首次写回失败且时钟跨过初始退避窗口（6 分钟 > 5 分钟初始退避）
                h.now += 6 * 60_000L
                throw IOException("transient store error")
            }
        }

        h.engine.submit(null, OpenIntent.RefreshNow)
        advanceTimeBy(2_000L)
        runCurrent()

        val commitAt = netReturnAt + 6 * 60_000L
        val failure = h.state.quotaEntry?.lastFailure
        assertEquals(ErrorKind.NET, failure?.kind)
        assertEquals("failure timestamp must use commit time", commitAt, failure?.at)
        assertEquals(
            "backoff must start from commit time",
            commitAt + 5 * 60_000L,
            h.state.quotaEntry?.nextAttemptAt,
        )

        // 即使当前已远超 netReturnAt + backoff，但仍在 commitAt + backoff 之内，对账不得立刻重发请求
        h.now = commitAt + 10_000L
        h.engine.reconcile()
        runCurrent()
        assertEquals(1, h.quotaCalls)
    }
}
