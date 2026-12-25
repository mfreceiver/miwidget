package com.mar.miwidget.ui.dialog

import com.mar.miwidget.config.BusTrackingPrefs
import com.mar.miwidget.data.ArrivalPhase
import com.mar.miwidget.data.Signal
import com.mar.miwidget.ui.ArrivalLine
import com.mar.miwidget.ui.Ink
import com.mar.miwidget.work.TrackedBus
import com.mar.miwidget.work.TrackedBusStatus
import com.mar.miwidget.work.TrackingPhase
import com.mar.miwidget.work.TrackingState
import com.mar.miwidget.work.TrackingStopNotice
import com.mar.miwidget.work.WatchBus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

/** 到站行铃铛（按车关注）的纯函数推导。 */
class BusBellTest {
    private fun row(
        minutes: Int,
        phase: ArrivalPhase = ArrivalPhase.Upcoming,
        busId: String? = "a1",
        line: String = "B8",
    ) = ArrivalLine(
        line = line, predictedAt = 0, minutes = minutes, phase = phase, signal = Signal.Normal,
        label = "", accessibilityLabel = "", ink = Ink.Blue, arrivalClock = null, stationShort = null, busId = busId,
    )

    private val prefs = BusTrackingPrefs(3, 8, 1)
    private val byBus = TrackingState(
        phase = TrackingPhase.TRACKING, tripId = "am", tripName = "上班",
        trackedBuses = listOf(TrackedBus("B8", "a1", 0)),
    )

    @Test
    fun `没有车辆标识的行不显示铃铛`() {
        assertNull(busBell(row(12, busId = null), "am", null, prefs))
        assertNull(busBell(row(12, busId = null), "am", byBus, prefs))
    }

    @Test
    fun `未进入目标区间的车可以标记 区间内 正好上限 已到站 已过期都置灰`() {
        val far = busBell(row(12), "am", null, prefs)!!
        assertTrue(far.enabled)
        assertFalse(far.tracked)
        assertEquals("关注B8这辆车", far.onClickLabel)
        // 3 ≤ 分钟 ≤ 8（含正好上限）都在区间内；低于下限（1–2 分）同样置灰，但文案不同（整行程铃铛也不会为它响）
        for (m in listOf(3, 5, 8)) {
            val bell = busBell(row(m), "am", null, prefs)!!
            assertFalse("minutes=$m", bell.enabled)
            assertTrue(bell.stateDescription.contains("目标区间"))
        }
        val close = busBell(row(2), "am", null, prefs)!!
        assertFalse(close.enabled)
        assertEquals("只剩2分，已低于提醒下限3分，不能标记", close.stateDescription)
        val arrived = busBell(row(0, ArrivalPhase.Arrived), "am", null, prefs)!!
        assertFalse(arrived.enabled)
        assertEquals("已到站，不能标记", arrived.stateDescription)
        val expired = busBell(row(9, ArrivalPhase.Expired), "am", null, prefs)!!
        assertFalse(expired.enabled)
        assertEquals("预测已过期，不能标记", expired.stateDescription)
    }

    @Test
    fun `已标记的车可点取消 满三辆后其余置灰 别的行程的会话不影响本行程`() {
        val tracked = busBell(row(5), "am", byBus, prefs)!!
        assertTrue(tracked.tracked)
        assertTrue(tracked.enabled)
        assertEquals("取消关注B8这辆车", tracked.onClickLabel)
        // 别的行程正在关注 / 没有会话：本行程这辆车照常可标记
        assertTrue(busBell(row(12), "am", byBus.copy(tripId = "pm", trackedBuses = emptyList()), prefs)!!.enabled)
        assertTrue(busBell(row(12), "am", TrackingState(), prefs)!!.enabled)
        assertTrue(busBell(row(12), "am", null, prefs)!!.enabled)
        // 同行程已满 3 辆：未标记的车置灰；已标记的仍可取消
        val full = byBus.copy(
            trackedBuses = listOf(TrackedBus("B8", "a1", 0), TrackedBus("B8", "a2", 0), TrackedBus("183路", "b1", 1)),
        )
        val other = busBell(row(12, busId = "a3"), "am", full, prefs)!!
        assertFalse(other.enabled)
        assertEquals("最多同时关注3辆车", other.stateDescription)
        assertTrue(busBell(row(5), "am", full, prefs)!!.enabled)
        // 没有选中行程：不认任何会话
        assertFalse(busBell(row(5), null, byBus, prefs)!!.tracked)
        // 同一辆车标识但线路不同：不算已标记
        assertFalse(busBell(row(5, line = "183路"), "am", byBus, prefs)!!.tracked)
    }

    @Test
    fun `关注栏 关注中三段 未关注只有静态参数 权限中止只留原因`() {
        val zone = ZoneId.of("Asia/Shanghai")
        val polledAt = ZonedDateTime.of(2026, 12, 16, 13, 33, 0, 0, zone).toInstant().toEpochMilli()
        // 活动（按车 N=1）：身份 / 实时状态 / 右侧更新时间与参数
        val active = trackingBarText(
            byBus.copy(polledAt = polledAt, watch = listOf(WatchBus("B8", "a1", 26, 6, TrackedBusStatus.APPROACHING))),
            prefs, zone = zone,
        )
        assertTrue(active.active)
        assertEquals("标记 1 辆 · 上班", active.title)
        assertEquals("B8 还有6站 26分", active.status)
        assertEquals("13:33 更新\n8 分内提醒\n每 1 分查询", active.meta)
        assertFalse(active.permissionStopped)
        assertEquals(Ink.Blue, active.tone)
        // 整行程：身份 / 各线最近一辆 / 右侧更新时间与参数
        val whole = trackingBarText(
            TrackingState(
                phase = TrackingPhase.TRACKING, tripId = "am", tripName = "上班", minMinutes = 3, maxMinutes = 8, intervalMinutes = 1,
                polledAt = polledAt, watch = listOf(WatchBus("B8", "a1", 5)),
            ),
            prefs, zone = zone,
        )
        assertEquals("关注整个行程 · 上班", whole.title)
        assertEquals("B8 5分", whole.status)
        assertEquals("13:33 更新\n3–8 分提醒\n每 1 分查询", whole.meta)
        // polledAt == 0：状态「查询中…」，meta 无时间
        val pending = trackingBarText(byBus, prefs, zone = zone)
        assertEquals("标记 1 辆 · 上班", pending.title)
        assertEquals("查询中…", pending.status)
        assertEquals("8 分内提醒\n每 1 分查询", pending.meta)
        // 按车首轮全线失败：状态给「查询失败」，仍然没有「HH:mm 更新」（与通知的判定一致）
        val failedFirst = trackingBarText(
            byBus.copy(watch = listOf(WatchBus("B8", "a1", null, null, null, failed = true))),
            prefs, zone = zone,
        )
        assertEquals("B8 查询失败", failedFirst.status)
        assertEquals("8 分内提醒\n每 1 分查询", failedFirst.meta)
        // ERROR：status = 失败文案，meta 不带「HH:mm 更新」（避免与连续失败自相矛盾）
        val error = trackingBarText(byBus.copy(phase = TrackingPhase.ERROR, consecutiveFailures = 3, polledAt = polledAt), prefs, zone = zone)
        assertTrue(error.active)
        assertEquals("关注异常 · 上班", error.title)
        assertEquals("连续 3 次查询失败，仍在每1分重试", error.status)
        assertEquals("8 分内提醒\n每 1 分查询", error.meta)
        assertEquals(Ink.Amber, error.tone)
        // 未关注：title 未在关注，status 空，meta 全静态（措辞与活动态整行程参数一致，开关前后不跳变）
        val idle = trackingBarText(null, prefs, zone = zone)
        assertFalse(idle.active)
        assertEquals("未在关注", idle.title)
        assertEquals("", idle.status)
        assertEquals("3–8 分提醒\n每 1 分查询", idle.meta)
        assertEquals(Ink.Secondary, idle.tone)
        assertEquals(idle, trackingBarText(TrackingState(), prefs, zone = zone))
        // 权限中止：status = 原因，meta 空
        val notice = TrackingStopNotice("am", "上班", emptyList(), "已命中，但通知权限或到站渠道已关闭，提醒未发出", 0L)
        val stopped = trackingBarText(TrackingState(), prefs, notice, zone)
        assertTrue(stopped.permissionStopped)
        assertEquals("上班 · 提醒未发出", stopped.title)
        assertEquals(notice.message, stopped.status)
        assertEquals("", stopped.meta)
        assertEquals(Ink.Amber, stopped.tone)
    }

    @Test
    fun `chipTrackingState 只有整行程实心 按车只记标记数 其它行程与无会话全为空`() {
        // 按车：不实心，记标记数
        assertEquals(ChipTrackingState(wholeTrip = false, markedBuses = 1), chipTrackingState(byBus, "am"))
        assertEquals(
            ChipTrackingState(wholeTrip = false, markedBuses = 3),
            chipTrackingState(byBus.copy(trackedBuses = listOf(TrackedBus("B8", "a1", 0), TrackedBus("B8", "a2", 0), TrackedBus("183路", "b1", 1))), "am"),
        )
        // 整行程：实心，无标记数
        val whole = byBus.copy(trackedBuses = emptyList())
        assertEquals(ChipTrackingState(wholeTrip = true, markedBuses = 0), chipTrackingState(whole, "am"))
        // 不同行程 / 未活跃 / 无会话
        assertEquals(ChipTrackingState(false, 0), chipTrackingState(byBus, "pm"))
        assertEquals(ChipTrackingState(false, 0), chipTrackingState(whole, "pm"))
        assertEquals(ChipTrackingState(false, 0), chipTrackingState(TrackingState(), "am"))
        assertEquals(ChipTrackingState(false, 0), chipTrackingState(null, "am"))
    }

    @Test
    fun `tripBellAction 按车同行程升级为整行程 整行程同行程停止 其余启动`() {
        assertEquals(TripBellAction.START, tripBellAction(byBus, "am"))
        assertEquals(TripBellAction.STOP, tripBellAction(byBus.copy(trackedBuses = emptyList()), "am"))
        assertEquals(TripBellAction.START, tripBellAction(TrackingState(), "am"))
        assertEquals(TripBellAction.START, tripBellAction(null, "am"))
        assertEquals(TripBellAction.START, tripBellAction(byBus.copy(tripId = "pm"), "am"))
    }

    @Test
    fun `pinTracked 标记行稳定置顶 其余行原顺序不变`() {
        val r1 = row(12, busId = "a1")
        val r2 = row(5, busId = "b1", line = "183路")
        val r3 = row(7, busId = "a2")
        val r4 = row(20, busId = null)
        val rows = listOf(r1, r2, r3, r4)
        val two = byBus.copy(trackedBuses = listOf(TrackedBus("B8", "a2", 0), TrackedBus("183路", "b1", 1)))
        // 标记顺序（a2, b1）与列表顺序无关：命中的行按原相对顺序 r2, r3 置顶，其余 r1, r4 原顺序跟在后面
        assertEquals(listOf(r2, r3, r1, r4), pinTracked(rows, "am", two))
        // 只标记一辆
        assertEquals(listOf(r3, r1, r2, r4), pinTracked(rows, "am", byBus.copy(trackedBuses = listOf(TrackedBus("B8", "a2", 0)))))
        assertEquals(listOf(r2, r1, r3, r4), pinTracked(rows, "am", two.copy(trackedBuses = listOf(TrackedBus("183路", "b1", 1)))))
        // 标记第一行：顺序不变
        assertEquals(rows, pinTracked(rows, "am", byBus))
    }

    @Test
    fun `pinTracked 非按车 未关注 行程不匹配 未选行程或没有命中行时原样返回`() {
        val r1 = row(12, busId = "a1")
        val r2 = row(5, busId = "a2")
        val rows = listOf(r1, r2)
        assertSame(rows, pinTracked(rows, "am", byBus.copy(trackedBuses = emptyList())))
        assertSame(rows, pinTracked(rows, "am", TrackingState()))
        assertSame(rows, pinTracked(rows, "am", null))
        assertSame(rows, pinTracked(rows, "pm", byBus))
        assertSame(rows, pinTracked(rows, null, byBus))
        assertSame(rows, pinTracked(rows, "am", byBus.copy(trackedBuses = listOf(TrackedBus("B8", "zz", 0)))))
    }

    @Test
    fun `showBellColumn 仅在启用且至少一行有车辆标识时预留`() {
        assertTrue(showBellColumn(listOf(row(12), row(5, busId = null)), true))
        assertFalse(showBellColumn(listOf(row(12, busId = null)), true))
        assertFalse(showBellColumn(listOf(row(12)), false))
        assertFalse(showBellColumn(emptyList(), true))
    }

    @Test
    fun `isTrackedBus 要求按车会话 同行程 且 busId 与线路均相等`() {
        assertTrue(isTrackedBus(row(5, busId = "a1"), "am", byBus))
        assertFalse(isTrackedBus(row(5, busId = "a1"), "pm", byBus))
        assertFalse(isTrackedBus(row(5, busId = "a1"), null, byBus))
        assertFalse(isTrackedBus(row(5, busId = "a1"), "am", byBus.copy(trackedBuses = emptyList())))
        assertFalse(isTrackedBus(row(5, busId = "a2"), "am", byBus))
        assertFalse(isTrackedBus(row(5, busId = "a1", line = "183路"), "am", byBus))
        assertFalse(isTrackedBus(row(5, busId = null), "am", byBus))
        assertFalse(isTrackedBus(row(5, busId = "a1"), "am", null))
    }
}
