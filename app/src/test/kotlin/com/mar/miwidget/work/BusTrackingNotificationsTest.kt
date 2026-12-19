package com.mar.miwidget.work

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 静默收尾通知与常驻通知之间的会话判定（纯函数）。 */
class BusTrackingNotificationsTest {

    private fun active(tripId: String, startedAt: Long) = TrackingState(
        phase = TrackingPhase.TRACKING,
        tripId = tripId,
        startedAt = startedAt,
    )

    @Test
    fun `静默收尾通知记下归属 同场迟到的常驻通知不撤 新会话才撤`() {
        val marker = SessionNoticeMarker()
        // 冷启动第一场会话首轮即全部过站：2004 先投出（此前本进程没投过任何会话通知）
        marker.onEndedPosted(100L)
        // 同场迟到的常驻通知（如首条 StateChanged 晚于 2004 入队，或投递期间改了预设触发的刷新）：
        // 不得把它当作「上一场」而撤掉刚投出的 2004
        assertFalse(marker.onOngoingPosted(100L))
        // 换到新会话：新会话首条常驻通知投出后撤上一场的 2004
        assertTrue(marker.onOngoingPosted(200L))
        // 新会话之后的刷新不动任何收尾通知
        assertFalse(marker.onOngoingPosted(200L))
    }

    @Test
    fun `没投过静默收尾通知时 首条常驻通知照常撤掉上个进程留下的收尾通知`() {
        val marker = SessionNoticeMarker()
        // 上个进程可能留下了 2004；本进程第一场会话的首条常驻通知取代它
        assertTrue(marker.onOngoingPosted(100L))
        assertFalse(marker.onOngoingPosted(100L))
    }

    @Test
    fun `结束中的会话被更新的关注会话取代后不再补发静默收尾通知`() {
        val ended = active("t1", 100L)
        // 没有活动会话（正常收尾路径）：照常投递
        assertFalse(BusTrackingNotifications.supersededByNewerSession(null, ended))
        assertFalse(BusTrackingNotifications.supersededByNewerSession(TrackingState(), ended))
        // 同一场会话（结束前状态尚未清空）：不算取代
        assertFalse(BusTrackingNotifications.supersededByNewerSession(active("t1", 100L), ended))
        // 用户已开始新的关注：不再补发
        assertTrue(BusTrackingNotifications.supersededByNewerSession(active("t2", 200L), ended))
    }
}
