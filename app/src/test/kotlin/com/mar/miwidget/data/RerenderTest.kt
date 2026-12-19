@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package com.mar.miwidget.data

import com.mar.miwidget.config.QuotaDisplaySettings
import com.mar.miwidget.work.ExperienceHarness
import com.mar.miwidget.ui.strip.StripText
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class RerenderTest {
    @Test
    fun `恰好30分钟 due`() = runTest {
        val h = ExperienceHarness(this)
        h.endpoint = h.quotaConfig()
        h.engine.admit(ResourceKey.Quota(1), OpenIntent.RefreshNow)
        runCurrent()
        val deadline = h.now + Freshness.QUOTA_FRESH_MS
        assertEquals(deadline, h.state.quotaEntry!!.nextAttemptAt)
        assertFalse(quotaRefreshDue(h.state, deadline - 1))
        assertTrue(quotaRefreshDue(h.state, deadline))
        h.now = deadline
        h.engine.reconcile(fetch = true)
        runCurrent()
        assertEquals(2, h.quotaCalls)
    }

    @Test
    fun `首次失败有退避且重绘不改 deadline`() = runTest {
        val h = ExperienceHarness(this)
        h.endpoint = h.quotaConfig()
        h.onQuota = { throw IOException() }
        var sampled = 0
        h.jitter = { sampled++; it / 10 }
        h.engine.reconcile(fetch = true)
        runCurrent()
        val entry = h.state.quotaEntry!!
        assertNull(entry.snapshot)
        assertEquals(h.now + 330_000, entry.nextAttemptAt)
        assertEquals(1, sampled)
        assertEquals(entry.nextAttemptAt, h.plans.last().nextFetchAt)
        repeat(3) { h.engine.render() }
        assertEquals(1, sampled)
        assertEquals(entry, h.state.quotaEntry)
        assertEquals(entry.nextAttemptAt, h.plans.last().nextFetchAt)
    }

    @Test
    fun `连续失败封顶手动可查`() = runTest {
        val h = ExperienceHarness(this)
        h.endpoint = h.quotaConfig()
        h.onQuota = { throw IOException() }
        h.jitter = { it / 10 }
        val key = ResourceKey.Quota(1)
        repeat(6) {
            h.engine.admit(key, OpenIntent.RefreshNow)
            runCurrent()
        }
        val entry = h.state.quotaEntry!!
        assertEquals(h.now + 3_600_000, entry.nextAttemptAt)
        assertEquals(6, entry.consecutiveFailures)
        assertEquals(6, h.quotaCalls)
        h.engine.admit(key, OpenIntent.OpenIfStale)
        h.engine.reconcile(fetch = true)
        runCurrent()
        assertEquals(6, h.quotaCalls)
    }

    @Test
    fun `冷启动纯重绘恢复已存数据并保留联网闹钟`() = runTest {
        val h = ExperienceHarness(this)
        h.displayConfig = QuotaDisplaySettings.DisplayConfig()
        val deadline = h.now + Freshness.QUOTA_FRESH_MS
        h.endpoint = h.quotaConfig(5)
        h.state = UiState(endpointRevision = 5, quotaEntry = Entry(
            snapshot = QuotaSnapshot(h.now, listOf(QuotaItemRow(QuotaItemKey("glm", window = "5h"), usedPct = 10.0))),
            nextAttemptAt = deadline,
        ))

        h.engine.render()
        runCurrent()
        val frame = h.engine.inputs.value
        assertEquals(PanelStatus.Ready, Projections.widget(frame, h.now, h.zone).quota.status)
        assertEquals(1L, frame.renderEpoch)
        assertEquals(listOf(false), h.fetchScheduleChanges)
        assertEquals(h.now + Freshness.QUOTA_AGE_NOTICE_MS, h.plans.single().nextRenderAt)
        assertEquals(0, h.quotaCalls)
        assertEquals(0, h.lineCalls)

        h.engine.reconcile()
        assertEquals(listOf(false, true), h.fetchScheduleChanges)
        assertEquals(deadline, h.plans.last().nextFetchAt)
    }

    @Test
    fun `纯 render 不发请求`() = runTest {
        val h = ExperienceHarness(this)
        h.endpoint = h.quotaConfig()
        h.trips = listOf(TestPeriods.trips.first())
        h.engine.reconcile()
        val before = h.state
        val next = h.plans.last()
        assertEquals(h.now, next.nextFetchAt)
        // 没有公交自动闹钟，额度尚无读数也没有重绘边界
        assertNull(next.nextRenderAt)
        h.engine.render()
        runCurrent()
        assertEquals(0, h.quotaCalls)
        assertEquals(0, h.lineCalls)
        assertEquals(before, h.state)
        assertEquals(next, h.plans.last())
        assertEquals(1L, h.engine.inputs.value.renderEpoch)
    }
    @Test
    fun `额度旧值边界只重绘并保留联网闹钟`() = runTest {
        val h = ExperienceHarness(this)
        h.endpoint = h.quotaConfig(5)
        val queriedAt = h.now
        h.state = UiState(endpointRevision = 5, quotaEntry = Entry(
            snapshot = QuotaSnapshot(queriedAt, listOf(QuotaItemRow(QuotaItemKey("glm", window = "5h"), usedPct = 10.0))),
            nextAttemptAt = queriedAt + Freshness.QUOTA_FRESH_MS,
        ))
        h.engine.reconcile()
        h.setDisplay(QuotaDisplaySettings.DisplayConfig())
        val boundary = queriedAt + Freshness.QUOTA_AGE_NOTICE_MS
        assertEquals(boundary, h.plans.last().nextRenderAt)
        fun panel(at: Long) = Projections.widget(h.engine.inputs.value, at, h.zone).quota
        assertNull(StripText.quotaPanelStatus(panel(boundary - 1), boundary - 1))
        assertEquals("40 分钟前查询", StripText.quotaPanelStatus(panel(boundary), boundary)?.text)

        h.now = boundary
        h.engine.render()
        runCurrent()
        assertNull(h.plans.last().nextRenderAt)
        assertEquals(queriedAt + Freshness.QUOTA_FRESH_MS, h.plans.last().nextFetchAt)
        assertEquals(0, h.quotaCalls)
        assertEquals(1L, h.engine.inputs.value.renderEpoch)
    }

    @Test
    fun `展示的公交预测准点到站 结束宽限后只变为过期 不再有公交闹钟`() = runTest {
        val h = ExperienceHarness(this)
        val trip = TestPeriods.trips.first().copy(revision = 4)
        val period = trip.toPeriod()
        h.trips = listOf(trip)
        // 自动调度已停用：手动选定定时行程时，键起点就是当日时点 07:20（UTC），与当前时刻无关
        val active = UiSchedule.slotOn(java.time.LocalDate.of(2026, 11, 2), period, h.zone, h.now)
        assertEquals(java.time.Instant.parse("2026-11-02T07:20:00Z").toEpochMilli(), active.start)
        assertEquals(active.start, active.end)
        val key = ResourceKey.Bus(trip.id, active.start, trip.revision)
        val arrival = h.now + 120_000L
        val expiry = arrival + 60_001L
        h.state = UiState(
            busMigrated = true, tripRevisions = mapOf(trip.id to trip.revision),
            busEntries = listOf(BusEntry(key, Entry(snapshot = BusSnapshot(
                period, key.slotStart, h.now, "车站", rows = listOf(BusRow("B8", 120, arrivalTime = arrival)),
            )))),
        )
        h.engine.reconcile()
        // 桌面不再展示公交预测：到站 / 过期都不再安排重绘或拉取闹钟
        assertNull(h.plans.last().nextRenderAt)
        assertNull(h.plans.last().nextFetchAt)

        fun panel(at: Long) = Projections.dialog(h.engine.inputs.value, DialogSelection(trip = key), at, h.zone).bus
        assertEquals(ArrivalPhase.Upcoming, panel(h.now).arrivals.single().phase)
        assertEquals(ArrivalPhase.Arrived, panel(arrival).arrivals.single().phase)
        h.now = expiry
        h.engine.render()
        runCurrent()
        val expired = panel(h.now)
        assertEquals(ArrivalPhase.Expired, expired.arrivals.single().phase)
        assertEquals("预测已过期", com.mar.miwidget.ui.DialogText.arrivalLabel(expired.arrivals.single(), compact = false))
        assertEquals("已过期", com.mar.miwidget.ui.DialogText.arrivalLabel(expired.arrivals.single(), compact = true))
        assertNull(h.plans.last().nextRenderAt)
        assertNull(h.plans.last().nextFetchAt)
        assertEquals(0, h.lineCalls)
    }
}
