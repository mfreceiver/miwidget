@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package com.mar.miwidget.work

import com.mar.miwidget.client.chelaile.BusEta
import com.mar.miwidget.client.chelaile.LineRealtime
import com.mar.miwidget.config.BusTrackingPrefs
import com.mar.miwidget.config.TripConfig
import com.mar.miwidget.config.TripLine
import com.mar.miwidget.data.BusConfig
import com.mar.miwidget.data.BusLineCfg
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.time.ZoneId

/** 关注引擎：纯函数判定 + 控制器会话（虚拟时钟下跑完整轮询）。 */
class BusTrackingEngineTest {

    @After
    fun resetStore() {
        BusTrackingStore.reset()
    }

    // ---- 纯函数：一轮判定 ----

    @Test
    fun `evaluateTrackingRound 闭区间边界与 waitMinutes 舍入边界`() {
        val cfg = BusConfig.cfgOf(am)!!
        val b8 = cfg.lines[0]
        val l183 = cfg.lines[1]
        // 下界：150s 四舍五入为 3 分 → 命中；149s → 2 分 → 不提醒
        assertEquals(RoundOutcome.Hit(listOf(TrackingHit("B8", 3))), evaluateTrackingRound(listOf(b8), listOf(ok(150)), 3, 8))
        assertEquals(RoundOutcome.NoHit(2), evaluateTrackingRound(listOf(b8), listOf(ok(149)), 3, 8))
        // 上界：509s → 8 分 → 命中；510s → 9 分 → 不提醒
        assertEquals(RoundOutcome.Hit(listOf(TrackingHit("B8", 8))), evaluateTrackingRound(listOf(b8), listOf(ok(509)), 3, 8))
        assertEquals(RoundOutcome.NoHit(9), evaluateTrackingRound(listOf(b8), listOf(ok(510)), 3, 8))
        // 0 分（进站）只在区间包含 0 时命中
        assertEquals(RoundOutcome.NoHit(0), evaluateTrackingRound(listOf(b8), listOf(ok(20)), 3, 8))
        assertEquals(RoundOutcome.Hit(listOf(TrackingHit("B8", 0))), evaluateTrackingRound(listOf(b8), listOf(ok(20)), 0, 8))
        // travelTime < 0 的 eta 忽略；没有有效 eta → NoHit(null)
        assertEquals(RoundOutcome.NoHit(null), evaluateTrackingRound(listOf(b8), listOf(ok(-1)), 3, 8))
        assertEquals(RoundOutcome.NoHit(null), evaluateTrackingRound(listOf(b8), listOf(ok()), 3, 8))
    }

    @Test
    fun `evaluateTrackingRound 收集全部成功线路的命中并按分钟 线路名排序 失败线路忽略`() {
        val cfg = BusConfig.cfgOf(am)!!
        val b8 = cfg.lines[0]
        val l183 = cfg.lines[1]
        // B8：60s(1 分,不在区间) 240s(4) 300s(5)；183路：420s(7) 600s(10,不在区间)
        val mixed = evaluateTrackingRound(listOf(b8, l183), listOf(ok(60, 240, 300), ok(420, 600)), 3, 8)
        assertEquals(
            RoundOutcome.Hit(listOf(TrackingHit("B8", 4), TrackingHit("B8", 5), TrackingHit("183路", 7))),
            mixed,
        )
        // 同分钟按线路名排序（"183路" < "B8"）
        assertEquals(
            RoundOutcome.Hit(listOf(TrackingHit("183路", 5), TrackingHit("B8", 5))),
            evaluateTrackingRound(listOf(b8, l183), listOf(ok(300), ok(300)), 3, 8),
        )
        // 全线均失败 → AllFailed；部分失败 → 只按成功线路判定
        assertEquals(RoundOutcome.AllFailed, evaluateTrackingRound(listOf(b8, l183), listOf(fail(), fail()), 3, 8))
        assertEquals(RoundOutcome.AllFailed, evaluateTrackingRound(emptyList(), emptyList(), 3, 8))
        assertEquals(
            RoundOutcome.Hit(listOf(TrackingHit("183路", 5))),
            evaluateTrackingRound(listOf(b8, l183), listOf(fail(), ok(300)), 3, 8),
        )
        assertEquals(RoundOutcome.NoHit(10), evaluateTrackingRound(listOf(b8, l183), listOf(fail(), ok(600)), 3, 8))
        // 成功线路全部没车：nearest 为 null，但不算全线失败
        assertEquals(RoundOutcome.NoHit(null), evaluateTrackingRound(listOf(b8, l183), listOf(fail(), ok()), 3, 8))
    }

    // ---- 控制器会话 ----

    @Test
    fun `第一次查询直接命中 立即通知并自动停止 不再有后续轮次`() = runTest {
        val h = Harness(this)
        h.answer = { cfg -> if (cfg.line == "B8") ok(300) else ok(420) } // 5 分 / 7 分
        assertTrue(h.controller.startOrReplace(am, BusTrackingPrefs()))
        assertEquals(
            TrackingState(
                phase = TrackingPhase.TRACKING, tripId = "am", tripName = "上班", tripRevision = 0,
                minMinutes = 3, maxMinutes = 8, intervalMinutes = 1, startedAt = BASE,
            ),
            BusTrackingStore.state.value,
        )
        runCurrent()
        assertEquals(2, h.calls.size)
        val (state, hits) = h.rec.arrivals.single()
        assertEquals("am", state.tripId)
        assertEquals(BASE, state.lastCheckedAt)
        assertEquals(listOf(TrackingHit("B8", 5), TrackingHit("183路", 7)), hits)
        // 早停排空队列时两条线路都已返回：摘要必须完整（否则通知 / 关注栏会缺一条线）
        assertEquals(listOf("B8", "183路"), state.watch.map { it.line })
        assertEquals(listOf(5, 7), state.watch.map { it.minutes })
        assertEquals(BASE, state.polledAt)
        val stopped = h.rec.stopped.single()
        assertEquals("hit", stopped.second)
        assertTrue(stopped.first.isActive)
        assertEquals(TrackingState(), BusTrackingStore.state.value)
        assertFalse(BusTrackingStore.state.value.isActive)
        // 命中即停：之后不再有任何请求与回调
        advanceTimeBy(10 * 60_000L)
        runCurrent()
        assertEquals(2, h.calls.size)
        assertEquals(1, h.rec.arrivals.size)
        assertEquals(1, h.rec.stopped.size)
    }

    @Test
    fun `未命中按固定间隔轮询 命中后停止 间隔内不查询`() = runTest {
        val h = Harness(this)
        // pm 只有一条线：每轮 1 次请求；10 分 → 9 分 → 8 分（命中）
        val answers = intArrayOf(600, 540, 480)
        h.answer = { ok(answers[h.calls.size - 1]) }
        assertTrue(h.controller.startOrReplace(pm, BusTrackingPrefs()))
        runCurrent()
        assertEquals(1, h.calls.size)
        val afterFirst = BusTrackingStore.state.value
        assertEquals(TrackingPhase.TRACKING, afterFirst.phase)
        assertEquals(0, afterFirst.consecutiveFailures)
        assertEquals(h.at(0), afterFirst.startedAt)
        assertEquals(h.at(0), afterFirst.lastCheckedAt)
        assertTrue(h.rec.arrivals.isEmpty())
        assertTrue(h.rec.stopped.isEmpty())
        // 间隔（1 分）内不查询
        advanceTimeBy(59_999L)
        runCurrent()
        assertEquals(1, h.calls.size)
        advanceTimeBy(1L)
        runCurrent()
        assertEquals(2, h.calls.size)
        assertEquals(h.at(1), BusTrackingStore.state.value.lastCheckedAt)
        assertTrue(BusTrackingStore.state.value.isActive)
        // 第 3 轮命中 → 停止
        advanceTimeBy(60_000L)
        runCurrent()
        assertEquals(3, h.calls.size)
        assertEquals(listOf(TrackingHit("B8", 8)), h.rec.arrivals.single().second)
        assertEquals(h.at(2), h.rec.arrivals.single().first.lastCheckedAt)
        assertEquals("hit", h.rec.stopped.single().second)
        assertEquals(TrackingState(), BusTrackingStore.state.value)
        advanceTimeBy(60_000L)
        runCurrent()
        assertEquals(3, h.calls.size)
    }

    @Test
    fun `部分线路失败按成功线路判定 并清零连续失败计数`() = runTest {
        val h = Harness(this)
        // am 每轮 2 次请求（B8、183路 顺序固定）：第 1 轮全线失败；第 2 轮 B8 失败、183路 成功（10 分未命中）；第 3 轮再次全线失败
        h.answer = { cfg ->
            val call = h.calls.size - 1
            if (call in 0..1 || call >= 4 || cfg.line == "B8") fail() else ok(600)
        }
        assertTrue(h.controller.startOrReplace(am, BusTrackingPrefs()))
        fun round() {
            advanceTimeBy(60_000L)
            runCurrent()
        }
        runCurrent()
        assertEquals(1, BusTrackingStore.state.value.consecutiveFailures)
        assertEquals(TrackingPhase.TRACKING, BusTrackingStore.state.value.phase)
        round()
        assertEquals(2, h.calls.size / 2)
        assertEquals(0, BusTrackingStore.state.value.consecutiveFailures)
        assertEquals(TrackingPhase.TRACKING, BusTrackingStore.state.value.phase)
        assertTrue(h.rec.arrivals.isEmpty())
        assertTrue(h.rec.errors.isEmpty())
        round()
        assertEquals(3, h.calls.size / 2)
        // 计数从 0 重新开始：只是 1，不会进入异常
        assertEquals(1, BusTrackingStore.state.value.consecutiveFailures)
        assertEquals(TrackingPhase.TRACKING, BusTrackingStore.state.value.phase)
        assertTrue(h.rec.errors.isEmpty())
        assertEquals(0, h.rec.errorCleared)
        assertTrue(h.rec.stopped.isEmpty())
        h.controller.stop("test")
    }

    @Test
    fun `连续三次全线失败转为异常并只发一次高优通知 第四次不重复 第五次恢复`() = runTest {
        val h = Harness(this)
        // pm 每轮 1 次请求：前 4 轮失败，第 5 轮成功（10 分，未命中）
        h.answer = { if (h.calls.size <= 4) fail() else ok(600) }
        fun round() {
            advanceTimeBy(60_000L)
            runCurrent()
        }
        fun state() = BusTrackingStore.state.value
        assertTrue(h.controller.startOrReplace(pm, BusTrackingPrefs()))
        runCurrent()
        assertEquals(1, state().consecutiveFailures)
        assertEquals(TrackingPhase.TRACKING, state().phase)
        assertTrue(h.rec.errors.isEmpty())
        round()
        assertEquals(2, state().consecutiveFailures)
        assertEquals(TrackingPhase.TRACKING, state().phase)
        assertTrue(h.rec.errors.isEmpty())
        // 第 3 次：转异常，发 1 次高优异常通知
        round()
        assertEquals(3, state().consecutiveFailures)
        assertEquals(TrackingPhase.ERROR, state().phase)
        assertTrue(state().errorAlertSent)
        assertTrue(state().isActive)
        assertEquals(listOf(3), h.rec.errors.map { it.consecutiveFailures })
        assertEquals(TrackingPhase.ERROR, h.rec.errors.single().phase)
        assertEquals("pm", h.rec.errors.single().tripId)
        assertEquals(0, h.rec.errorCleared)
        assertTrue(h.rec.stopped.isEmpty())
        // 第 4 次：保持异常继续重试，不重复通知
        round()
        assertEquals(4, state().consecutiveFailures)
        assertEquals(TrackingPhase.ERROR, state().phase)
        assertEquals(1, h.rec.errors.size)
        assertTrue(h.rec.stopped.isEmpty())
        // 第 5 次：成功即恢复，清零计数并撤掉异常通知
        round()
        assertEquals(0, state().consecutiveFailures)
        assertEquals(TrackingPhase.TRACKING, state().phase)
        assertFalse(state().errorAlertSent)
        assertEquals(1, h.rec.errorCleared)
        assertEquals(1, h.rec.errors.size)
        assertTrue(state().isActive)
        assertEquals(h.at(4), state().lastCheckedAt)
        h.controller.stop("test")
        runCurrent()
        assertEquals("test", h.rec.stopped.single().second)
    }

    @Test
    fun `满三十分钟自动停止 超时后不再发起请求`() = runTest {
        val h = Harness(this)
        h.answer = { ok(600) }
        assertTrue(h.controller.startOrReplace(pm, BusTrackingPrefs(intervalMinutes = 2)))
        runCurrent()
        assertEquals(1, h.calls.size)
        // 0、2、…、28 分共 15 轮
        advanceTimeBy(28 * 60_000L)
        runCurrent()
        assertEquals(15, h.calls.size)
        assertEquals(h.at(28), BusTrackingStore.state.value.lastCheckedAt)
        assertTrue(BusTrackingStore.state.value.isActive)
        // 29 分：没有请求；30 分整：不再发请求，直接结束
        advanceTimeBy(60_000L)
        runCurrent()
        assertEquals(15, h.calls.size)
        assertTrue(BusTrackingStore.state.value.isActive)
        advanceTimeBy(60_000L)
        runCurrent()
        assertEquals(15, h.calls.size)
        assertEquals("timeout", h.rec.stopped.single().second)
        assertEquals(h.at(28), h.rec.stopped.single().first.lastCheckedAt)
        assertEquals(TrackingState(), BusTrackingStore.state.value)
        advanceTimeBy(10 * 60_000L)
        runCurrent()
        assertEquals(15, h.calls.size)
        assertEquals(1, h.rec.stopped.size)
    }

    @Test
    fun `行程被修改或删除 下一轮请求前自动停止 读失败或其他行程变化不受影响`() = runTest {
        val h = Harness(this)
        h.answer = { ok(600) }
        fun round() {
            advanceTimeBy(60_000L)
            runCurrent()
        }
        // 版本变化（编辑）
        assertTrue(h.controller.startOrReplace(pm, BusTrackingPrefs()))
        runCurrent()
        assertEquals(1, h.calls.size)
        h.trips = listOf(am, pm.copy(revision = 1))
        round()
        assertEquals(1, h.calls.size)
        assertEquals("trip changed", h.rec.stopped.single().second)
        assertEquals(TrackingState(), BusTrackingStore.state.value)
        // 删除
        h.rec.stopped.clear()
        h.trips = listOf(am, pm)
        assertTrue(h.controller.startOrReplace(pm, BusTrackingPrefs()))
        runCurrent()
        assertEquals(2, h.calls.size)
        h.trips = listOf(am)
        round()
        assertEquals(2, h.calls.size)
        assertEquals("trip changed", h.rec.stopped.single().second)
        // 线路清空
        h.rec.stopped.clear()
        h.trips = listOf(am, pm)
        assertTrue(h.controller.startOrReplace(pm, BusTrackingPrefs()))
        runCurrent()
        assertEquals(3, h.calls.size)
        h.trips = listOf(am, pm.copy(lines = emptyList()))
        round()
        assertEquals(3, h.calls.size)
        assertEquals("trip changed", h.rec.stopped.single().second)
        // 读失败（null）：跳过校验，继续跟踪
        h.rec.stopped.clear()
        h.trips = listOf(am, pm)
        assertTrue(h.controller.startOrReplace(pm, BusTrackingPrefs()))
        runCurrent()
        assertEquals(4, h.calls.size)
        h.trips = null
        round()
        assertEquals(5, h.calls.size)
        assertTrue(BusTrackingStore.state.value.isActive)
        assertTrue(h.rec.stopped.isEmpty())
        // 其他行程变化不影响本行程
        h.trips = listOf(am.copy(revision = 7), pm)
        round()
        assertEquals(6, h.calls.size)
        assertTrue(BusTrackingStore.state.value.isActive)
        // 订阅配置流：直接回调同样立即停止；已停止 / 未变化都返回 false
        assertTrue(h.controller.onTripsChanged(listOf(am)))
        runCurrent()
        assertEquals("trip changed", h.rec.stopped.single().second)
        assertFalse(h.controller.onTripsChanged(emptyList()))
        assertTrue(h.controller.startOrReplace(pm, BusTrackingPrefs()))
        runCurrent()
        assertEquals(7, h.calls.size)
        assertFalse(h.controller.onTripsChanged(listOf(am, pm)))
        assertTrue(BusTrackingStore.state.value.isActive)
        h.controller.stop("test")
        assertEquals(TrackingState(), BusTrackingStore.state.value)
    }

    @Test
    fun `切换行程 立即取消旧会话在途请求且迟到结果不误报`() = runTest {
        val h = Harness(this)
        val gate = CompletableDeferred<Unit>()
        var cancelledCount = 0
        // am（两个方向后缀 -1 的线路）的请求挂起：观察是否真正收到协程取消；pm 立即返回 5 分
        h.answer = { cfg ->
            if (cfg.lineId.endsWith("-1")) {
                try {
                    gate.await()
                } catch (e: CancellationException) {
                    cancelledCount++
                    throw e
                }
            }
            ok(300)
        }
        assertTrue(h.controller.startOrReplace(am, BusTrackingPrefs()))
        runCurrent()
        assertEquals(2, h.calls.size)
        assertEquals("am", BusTrackingStore.state.value.tripId)
        assertEquals(0L, BusTrackingStore.state.value.lastCheckedAt)
        assertTrue(h.rec.arrivals.isEmpty())
        assertEquals(0, cancelledCount)
        // 旧请求仍挂着时切到 pm：立即取消 am 两条在途请求，pm 第 1 轮直接命中并停止
        assertTrue(h.controller.startOrReplace(pm, BusTrackingPrefs()))
        runCurrent()
        assertEquals(2, cancelledCount)
        assertEquals(3, h.calls.size)
        assertEquals("pm", h.rec.arrivals.single().first.tripId)
        assertEquals(listOf(TrackingHit("B8", 5)), h.rec.arrivals.single().second)
        assertEquals("hit", h.rec.stopped.single().second)
        assertEquals(TrackingState(), BusTrackingStore.state.value)
        gate.complete(Unit)
        runCurrent()
        assertEquals(1, h.rec.arrivals.size)
        assertEquals(1, h.rec.stopped.size)
        assertTrue(h.rec.changed.none { it.tripId == "am" && it.lastCheckedAt != 0L })
        advanceTimeBy(10 * 60_000L)
        runCurrent()
        assertEquals(3, h.calls.size)
    }

    @Test
    fun `停止与慢线路拖延 命中立即发通知并取消其余慢线路`() = runTest {
        val h = Harness(this)
        var slowCancelled = false
        h.answer = { cfg ->
            if (cfg.line == "B8") {
                ok(300) // 5 分立即命中
            } else {
                try {
                    awaitCancellation()
                } catch (e: CancellationException) {
                    slowCancelled = true
                    throw e
                }
            }
        }
        assertTrue(h.controller.startOrReplace(am, BusTrackingPrefs()))
        runCurrent()
        // 不等慢线 183路，B8 命中立即出通知并取消 183路
        assertTrue(slowCancelled)
        assertEquals(listOf(TrackingHit("B8", 5)), h.rec.arrivals.single().second)
        assertEquals("hit", h.rec.stopped.single().second)
        assertEquals(TrackingState(), BusTrackingStore.state.value)

        // stop() 同样立即取消在途请求
        val h2 = Harness(this)
        var stoppedCancel = false
        h2.answer = {
            try {
                awaitCancellation()
            } catch (e: CancellationException) {
                stoppedCancel = true
                throw e
            }
        }
        assertTrue(h2.controller.startOrReplace(pm, BusTrackingPrefs()))
        runCurrent()
        assertFalse(stoppedCancel)
        h2.controller.stop("user")
        runCurrent()
        assertTrue(stoppedCancel)
        assertEquals("user", h2.rec.stopped.single().second)
    }

    @Test
    fun `慢请求跨过三十分钟硬截止时超时停止 不发晚到命中通知`() = runTest {
        val h = Harness(this)
        var lateCancelled = false
        // 0 分查第 1 轮（29m50s 才完成？不，第 29 轮在 29m00s 启动，若第 30 轮在 29m50s 启动并耗时 20s → 30m10s > 30m00s）
        // 这里用 interval=1，前 29 轮耗时 0s 返回未命中；第 30 轮（29m00s）挂起 120s 才想返回命中，必须在 30m00s 被硬截止截断
        var round = 0
        h.answer = {
            round++
            if (round <= 29) {
                ok(600)
            } else {
                try {
                    delay(120_000L)
                    ok(300)
                } catch (e: CancellationException) {
                    lateCancelled = true
                    throw e
                }
            }
        }
        assertTrue(h.controller.startOrReplace(pm, BusTrackingPrefs(intervalMinutes = 1)))
        runCurrent()
        advanceTimeBy(29 * 60_000L)
        runCurrent()
        assertEquals(30, round) // 0..29 分共发起 30 次
        assertTrue(BusTrackingStore.state.value.isActive)
        // 推进到 30 分钟硬截止：挂起中的第 30 次被取消，停止原因为 timeout，不发命中通知
        advanceTimeBy(60_000L)
        runCurrent()
        assertTrue(lateCancelled)
        assertTrue(h.rec.arrivals.isEmpty())
        assertEquals("timeout", h.rec.stopped.single().second)
        assertEquals(TrackingState(), BusTrackingStore.state.value)
    }

    @Test
    fun `轮询节拍按本轮起查时间对齐 不被查询耗时拖慢`() = runTest {
        val h = Harness(this)
        // 每轮查询耗时 10 秒，间隔 1 分钟：第 1 轮在 0s 起查、10s 完成；第 2 轮应在 60s 起查（完成后 50s），而非 70s
        h.answer = {
            delay(10_000L)
            if (h.calls.size == 1) ok(600) else ok(300)
        }
        assertTrue(h.controller.startOrReplace(pm, BusTrackingPrefs(intervalMinutes = 1)))
        runCurrent()
        advanceTimeBy(10_000L)
        runCurrent()
        assertEquals(1, h.calls.size)
        assertEquals(BASE + 10_000L, BusTrackingStore.state.value.lastCheckedAt)
        // 推进 49_999ms（共 59_999ms）：未到 60s 起查点
        advanceTimeBy(49_999L)
        runCurrent()
        assertEquals(1, h.calls.size)
        // 再推进 1ms（共 60_000ms）：准时发起第 2 轮
        advanceTimeBy(1L)
        runCurrent()
        assertEquals(2, h.calls.size)
        advanceTimeBy(10_000L)
        runCurrent()
        assertEquals(listOf(TrackingHit("B8", 5)), h.rec.arrivals.single().second)
        assertEquals("hit", h.rec.stopped.single().second)
    }

    @Test
    fun `读配置耗时不压缩起查间隔 且读配置跨过三十分钟直接超时`() = runTest {
        val h = Harness(this)
        var readIndex = 0
        h.readTripsOverride = {
            readIndex++
            // 第 1 轮读配置耗时 10s，第 2 轮耗时 0s：两次真实 HTTP 间隔仍必须 ≥ 60s（10s 和 70s）
            if (readIndex == 1) delay(10_000L)
            h.trips
        }
        h.answer = { ok(600) }
        assertTrue(h.controller.startOrReplace(pm, BusTrackingPrefs(intervalMinutes = 1)))
        runCurrent()
        assertEquals(0, h.calls.size)
        advanceTimeBy(10_000L)
        runCurrent()
        assertEquals(listOf(10_000L), h.callTimes)
        // 50s 后（总第 60s）不应发起第 2 轮，必须到第 70s 才发起
        advanceTimeBy(59_999L)
        runCurrent()
        assertEquals(1, h.calls.size)
        advanceTimeBy(1L)
        runCurrent()
        assertEquals(listOf(10_000L, 70_000L), h.callTimes)
        h.controller.stop("done")

        // 读配置自身跨过 30 分钟硬截止：在 30:00 立刻取消并超时结束，不发 HTTP
        val h2 = Harness(this)
        var readCancelled = false
        var round = 0
        h2.readTripsOverride = {
            round++
            if (round < 30) h2.trips else try {
                delay(120_000L)
                h2.trips
            } catch (e: CancellationException) {
                readCancelled = true
                throw e
            }
        }
        h2.answer = { ok(600) }
        assertTrue(h2.controller.startOrReplace(pm, BusTrackingPrefs(intervalMinutes = 1)))
        runCurrent()
        advanceTimeBy(29 * 60_000L)
        runCurrent()
        assertEquals(29, h2.calls.size)
        advanceTimeBy(60_000L)
        runCurrent()
        assertTrue(readCancelled)
        assertEquals(29, h2.calls.size)
        assertEquals("timeout", h2.rec.stopped.single().second)
        assertEquals(TrackingState(), BusTrackingStore.state.value)
    }

    @Test
    fun `版本化预设乱序到达不丢失新配置 且早停提交前收窄区间不跳间隔`() = runTest {
        val h = Harness(this)
        h.answer = { ok(720) } // 12 分（高于 4..10 / 2..6，不触发命中停服）
        // 新预设（v2）在旧启动读到的 v1 之前到达：v1 不得覆盖 v2
        h.controller.updatePrefs(BusTrackingPrefs(4, 10, 2), version = 2L)
        assertTrue(h.controller.startOrReplace(pm, BusTrackingPrefs(3, 8, 1), prefsStorageVersion = 1L))
        runCurrent()
        val started = BusTrackingStore.state.value
        assertEquals(4, started.minMinutes)
        assertEquals(10, started.maxMinutes)
        assertEquals(2, started.intervalMinutes)
        // 旧流或同版本 v2 到达不得重复刷新或覆盖
        val changedBefore = h.rec.changed.size
        h.controller.updatePrefs(BusTrackingPrefs(1, 2, 1), version = 1L)
        h.controller.updatePrefs(BusTrackingPrefs(4, 10, 2), version = 2L)
        runCurrent()
        assertEquals(2, BusTrackingStore.state.value.intervalMinutes)
        assertEquals(changedBefore, h.rec.changed.size)
        // 启动后流的首个快照正好是更新的 v3（不丢弃首发）：立即生效
        h.controller.updatePrefs(BusTrackingPrefs(2, 6, 3), version = 3L)
        runCurrent()
        assertEquals(3, BusTrackingStore.state.value.intervalMinutes)
        assertEquals(changedBefore + 1, h.rec.changed.size)
        h.controller.stop("test")

        // 真实触发 EarlyHit 撤销分支：B8 返回 7 分触发早停并取消 183路；183路取消清理时把区间收窄为 3..5；
        // EarlyHit 在控制锁内复核发现 7 分不再命中：不得误报，也不得跳过 1 分钟等待立即重查
        val h2 = Harness(this)
        var b8Calls = 0
        h2.answer = { cfg ->
            if (cfg.line == "B8") {
                b8Calls++
                if (b8Calls == 1) ok(420) else ok(240) // 第 1 轮 7 分（早停后被收窄拦截），第 2 轮 4 分命中
            } else {
                try {
                    awaitCancellation()
                } finally {
                    // 在 EarlyHit 已选定但尚未重新进入 controlLock 提交的窗口内收窄区间
                    h2.updateNow(BusTrackingPrefs(3, 5, 1))
                }
            }
        }
        assertTrue(h2.controller.startOrReplace(am, BusTrackingPrefs(3, 8, 1)))
        runCurrent()
        assertTrue(h2.rec.arrivals.isEmpty())
        assertEquals(1, b8Calls)
        assertTrue(BusTrackingStore.state.value.isActive)
        // 59_999ms 内不得跳过间隔发起第 2 轮
        advanceTimeBy(59_999L)
        runCurrent()
        assertEquals(1, b8Calls)
        // 满 60_000ms 才按正常节拍发起第 2 轮（4 分命中）
        advanceTimeBy(1L)
        runCurrent()
        assertEquals(2, b8Calls)
        assertEquals(1, h2.rec.arrivals.size)
        assertEquals(listOf(TrackingHit("B8", 4)), h2.rec.arrivals.single().second)
        assertEquals("hit", h2.rec.stopped.single().second)
    }

    @Test
    fun `早停命中轮也发布已返回线路的摘要与起查时刻 被取消的慢线不进 watch`() = runTest {
        val h = Harness(this)
        // B8 返回 5 分命中 → 早停；183路 一直不返回、被取消
        h.answer = { cfg -> if (cfg.line == "B8") busOk("b8" to 300) else awaitCancellation() }
        assertTrue(h.controller.startOrReplace(am, BusTrackingPrefs(3, 8, 1)))
        runCurrent()
        // 命中后会话结束；结束前发布的快照必须带本轮摘要与起查时刻，否则通知与关注栏会一直停在「查询中…」
        val published = h.rec.changed.filter { it.tripId == am.id && it.watch.isNotEmpty() }
        assertTrue(published.isNotEmpty())
        val last = published.last()
        assertEquals(listOf(WatchBus("B8", "b8", 5, 2)), last.watch)
        assertEquals(h.at(0), last.polledAt)
        // 被取消的慢线不能冒充「查询失败」或「暂无车」
        assertTrue(last.watch.none { it.failed })
        assertTrue(last.watch.none { it.line == "183路" })
        // 展示层：早停轮之后不再是「查询中…」，而是已返回线路的车况
        assertEquals("B8 还有2站 5分", BusTrackingNotifications.watchText(last.watch.single()))
    }

    @Test
    fun `早停命中轮里已返回的失败线路也要进摘要 显示查询失败`() = runTest {
        val h = Harness(this)
        // 两条线路都已返回：B8 命中触发早停，183路 失败也必须留在摘要里
        h.answer = { cfg -> if (cfg.line == "B8") busOk("b8" to 300) else fail() }
        assertTrue(h.controller.startOrReplace(am, BusTrackingPrefs(3, 8, 1)))
        runCurrent()
        val (state, hits) = h.rec.arrivals.single()
        assertEquals(listOf(TrackingHit("B8", 5)), hits)
        assertEquals(listOf("B8", "183路"), state.watch.map { it.line })
        assertEquals(listOf(false, true), state.watch.map { it.failed })
        assertEquals("B8 还有2站 5分 · 183路 查询失败", BusTrackingNotifications.trackingStatus(state))
    }

    @Test
    fun `读配置期间调长间隔 起查前复核新间隔不早发`() = runTest {
        val h = Harness(this)
        var readRound = 0
        h.readTripsOverride = {
            readRound++
            if (readRound == 2) delay(5_000L)
            h.trips
        }
        h.answer = { ok(600) }
        assertTrue(h.controller.startOrReplace(pm, BusTrackingPrefs(3, 8, 1)))
        runCurrent()
        assertEquals(listOf(0L), h.callTimes)
        // 60s 到点进入第 2 轮 readTrips（耗时 5s）；在 readTrips 期间把间隔调长为 5 分钟
        advanceTimeBy(60_000L)
        runCurrent()
        h.controller.updatePrefs(BusTrackingPrefs(3, 8, 5))
        advanceTimeBy(5_000L)
        runCurrent()
        // 65s 读盘结束时，新间隔要求 300s 才能再查：不得在 65s 发第 2 轮 HTTP
        assertEquals(1, h.calls.size)
        advanceTimeBy(234_999L) // 共 299_999ms
        runCurrent()
        assertEquals(1, h.calls.size)
        advanceTimeBy(1L) // 300_000ms 到点
        runCurrent()
        assertEquals(listOf(0L, 300_000L), h.callTimes)
        h.controller.stop("test")
    }

    @Test
    fun `服务协调器 旧会话结束不误停新启动 stopSelfResult失败不撤前台 超时后已出队START也不得重启`() = runTest {
        val mainQueue = ArrayDeque<() -> Unit>()
        fun drainMain() {
            while (mainQueue.isNotEmpty()) mainQueue.removeFirst().invoke()
        }
        var fgActive = false
        var stopSelfResultReturn = true
        val stopSelfCalls = ArrayList<Int>()
        val stopSelfResultCalls = ArrayList<Int>()
        val finishedReasons = ArrayList<String>()
        var sessionActive = false
        var startGate: CompletableDeferred<Unit>? = null
        val startedIds = ArrayList<String?>()

        val coord = TrackingServiceCoordinator(
            scope = this,
            postMain = { mainQueue.addLast(it) },
            startForeground = {
                fgActive = true
                true
            },
            stopForeground = { fgActive = false },
            stopSelf = { stopSelfCalls += it },
            stopSelfResult = { id ->
                stopSelfResultCalls += id
                stopSelfResultReturn
            },
            isSessionActive = { sessionActive },
            onStartTrip = { tripId ->
                startGate?.await()
                startedIds += tripId
                sessionActive = tripId != null
            },
            onStopSession = {
                sessionActive = false
            },
            onFinishSync = { reason ->
                finishedReasons += reason
                sessionActive = false
                fgActive = false
            },
        )

        // 1. 旧会话 A 正在运行（startId=1）；新命令 START B（startId=2）到达，同时旧会话结束触发 onSessionStopped
        coord.onStartCommand(BusTrackingService.ACTION_START, "A", startId = 1)
        runCurrent()
        drainMain()
        assertTrue(sessionActive)
        assertTrue(fgActive)

        startGate = CompletableDeferred()
        coord.onStartCommand(BusTrackingService.ACTION_START, "B", startId = 2)
        // 旧会话在 B 还没执行前结束并回调 onSessionStopped：主线程检查有 pendingCommands > 0，不得撤前台或 stopSelf
        sessionActive = false
        coord.onSessionStopped()
        drainMain()
        assertTrue(fgActive)
        assertTrue(stopSelfResultCalls.isEmpty())

        startGate.complete(Unit)
        runCurrent()
        drainMain()
        assertEquals(listOf<String?>("A", "B"), startedIds)
        assertTrue(sessionActive)
        assertTrue(fgActive)

        // 2. stopSelfResult 返回 false（系统已收尚未送达的更新请求）：不得撤前台通知
        stopSelfResultReturn = false
        coord.onStartCommand(BusTrackingService.ACTION_STOP, null, startId = 3)
        runCurrent()
        drainMain()
        assertEquals(listOf(3), stopSelfResultCalls)
        assertTrue(fgActive)

        // 3. stopSelfResult 返回 true：正常撤前台停服
        stopSelfResultReturn = true
        coord.onStartCommand(BusTrackingService.ACTION_STOP, null, startId = 4)
        runCurrent()
        drainMain()
        assertFalse(fgActive)
        assertEquals(listOf(3, 4), stopSelfResultCalls)
        coord.onDestroy()

        // 4. 真实控制器交错：START 已出队并读完配置、正挂在调用 engine.toggle 前时，onTimeout 触发关停，恢复后 toggle 不得启动新会话
        val h = Harness(this)
        h.answer = { ok(600) }
        val preToggleGate = CompletableDeferred<Unit>()
        var toggleAttempted = false
        var toggleResult: Boolean? = null
        lateinit var realCoord: TrackingServiceCoordinator
        realCoord = TrackingServiceCoordinator(
            scope = this,
            postMain = { mainQueue.addLast(it) },
            startForeground = { fgActive = true; true },
            stopForeground = { fgActive = false },
            stopSelf = { stopSelfCalls += it },
            stopSelfResult = { true },
            isSessionActive = { BusTrackingStore.state.value.isActive },
            onStartTrip = {
                // 模拟读盘已结束、即将调用 engine.toggle 前被系统超时打断
                preToggleGate.await()
                toggleAttempted = true
                toggleResult = h.controller.toggle(pm, BusTrackingPrefs())
            },
            onStopSession = { reason -> h.controller.stop(reason) },
            onFinishSync = { reason ->
                runBlocking { h.controller.shutdown(reason) }
                BusTrackingStore.reset()
                fgActive = false
            },
        )
        realCoord.onStartCommand(BusTrackingService.ACTION_START, "pm", startId = 10)
        runCurrent() // Cmd.Start 已出队并挂在 preToggleGate
        realCoord.onTimeout(startId = 10)
        preToggleGate.complete(Unit)
        runCurrent()
        drainMain()
        assertEquals(TrackingState(), BusTrackingStore.state.value)
        assertEquals(0, h.calls.size)
        assertFalse(fgActive)
        // 即使外层再次直接调用已关停控制器的 toggle，也必须拒绝返回 false
        assertFalse(h.controller.toggle(pm, BusTrackingPrefs()))
        assertEquals(TrackingState(), BusTrackingStore.state.value)
        assertEquals(0, h.calls.size)
        assertTrue(!toggleAttempted || toggleResult == false)

        // 独立覆盖：未关停的控制器上，已取消的协程即使抵达 toggle() 也必须在锁内被 ensureActive() 拦截，不得启动会话
        val hCancel = Harness(this)
        hCancel.answer = { ok(600) }
        val cancelGate = CompletableDeferred<Unit>()
        var cancelCaught = false
        var toggleThrewCancellation = false
        val job = launch {
            try {
                cancelGate.await()
            } catch (_: CancellationException) {
                cancelCaught = true
                // 刻意继续调用 toggle（控制器未调用 shutdown），验证 Mutex 无竞争时 ensureActive() 仍生效
                try {
                    hCancel.controller.toggle(pm, BusTrackingPrefs())
                } catch (_: CancellationException) {
                    toggleThrewCancellation = true
                }
            }
        }
        runCurrent()
        job.cancel()
        runCurrent()
        assertTrue(cancelCaught)
        assertTrue(toggleThrewCancellation)
        assertEquals(TrackingState(), BusTrackingStore.state.value)
        assertEquals(0, hCancel.calls.size)
    }

    @Test
    fun `并发 toggle 按控制锁串行 不会出现 START 后 STOP 失效`() = runTest {
        val h = Harness(this)
        h.answer = {
            delay(5_000L)
            ok(600)
        }
        val d1 = async { h.controller.toggle(pm, BusTrackingPrefs()) }
        val d2 = async { h.controller.toggle(pm, BusTrackingPrefs()) }
        runCurrent()
        assertTrue(d1.await())
        assertFalse(d2.await())
        assertEquals(TrackingState(), BusTrackingStore.state.value)
        assertEquals(listOf("toggle"), h.rec.stopped.map { it.second })
        advanceTimeBy(120_000L)
        runCurrent()
        assertEquals(0, h.calls.size)
    }

    @Test
    fun `同一行程再点即停止 点另一行程则替换`() = runTest {
        val h = Harness(this)
        h.answer = { ok(600) }
        assertTrue(h.controller.toggle(pm, BusTrackingPrefs()))
        assertEquals("pm", BusTrackingStore.state.value.tripId)
        runCurrent()
        assertEquals(1, h.calls.size)
        // 再点同一行程：停止
        assertFalse(h.controller.toggle(pm, BusTrackingPrefs()))
        runCurrent()
        assertEquals("toggle", h.rec.stopped.single().second)
        assertEquals(TrackingState(), BusTrackingStore.state.value)
        advanceTimeBy(60_000L)
        runCurrent()
        assertEquals(1, h.calls.size)
        // 点另一行程：替换（不回调 onStopped，常驻通知跟着状态刷新），新预设随之生效
        assertTrue(h.controller.toggle(pm, BusTrackingPrefs()))
        runCurrent()
        assertTrue(h.controller.toggle(am, BusTrackingPrefs(intervalMinutes = 3)))
        assertEquals("am", BusTrackingStore.state.value.tripId)
        assertEquals(3, BusTrackingStore.state.value.intervalMinutes)
        assertEquals(1, h.rec.stopped.size)
        runCurrent()
        assertEquals(2 + 2, h.calls.size)
        advanceTimeBy(60_000L)
        runCurrent()
        assertEquals(4, h.calls.size)
        advanceTimeBy(2 * 60_000L)
        runCurrent()
        assertEquals(6, h.calls.size)
        h.controller.stop("test")
        runCurrent()
        assertEquals(listOf("toggle", "test"), h.rec.stopped.map { it.second })
    }

    @Test
    fun `没有有效线路拒绝启动 且不打断正在进行的关注`() = runTest {
        val h = Harness(this)
        val empty = am.copy(lines = emptyList())
        assertFalse(h.controller.startOrReplace(empty, BusTrackingPrefs()))
        assertEquals(TrackingState(), BusTrackingStore.state.value)
        assertTrue(h.calls.isEmpty())
        assertTrue(h.rec.changed.isEmpty())
        // 正在关注 pm 时，空行程的启动请求被拒绝，pm 不受影响
        assertTrue(h.controller.startOrReplace(pm, BusTrackingPrefs()))
        runCurrent()
        val before = BusTrackingStore.state.value
        assertFalse(h.controller.startOrReplace(empty, BusTrackingPrefs()))
        assertEquals(before, BusTrackingStore.state.value)
        assertTrue(h.rec.stopped.isEmpty())
        advanceTimeBy(60_000L)
        runCurrent()
        assertEquals(2, h.calls.size)
        assertTrue(BusTrackingStore.state.value.isActive)
        h.controller.stop("test")
    }

    @Test
    fun `运行中更新预设 不中断跟踪 下一轮按新间隔生效 停止后更新无副作用`() = runTest {
        val h = Harness(this)
        h.answer = { ok(600) }
        assertTrue(h.controller.startOrReplace(pm, BusTrackingPrefs()))
        runCurrent()
        assertEquals(1, h.calls.size)
        val changedBefore = h.rec.changed.size
        h.controller.updatePrefs(BusTrackingPrefs(minMinutes = 1, maxMinutes = 2, intervalMinutes = 5))
        runCurrent()
        val updated = BusTrackingStore.state.value
        assertEquals(TrackingPhase.TRACKING, updated.phase)
        assertEquals(1, updated.minMinutes)
        assertEquals(2, updated.maxMinutes)
        assertEquals(5, updated.intervalMinutes)
        assertEquals(h.at(0), updated.startedAt)
        assertEquals(changedBefore + 1, h.rec.changed.size)
        assertTrue(h.rec.stopped.isEmpty())
        // 新间隔立即生效：原本 1 分后的第 2 轮被顺延，4 分时还没有请求，5 分整才有
        advanceTimeBy(4 * 60_000L)
        runCurrent()
        assertEquals(1, h.calls.size)
        advanceTimeBy(60_000L)
        runCurrent()
        assertEquals(2, h.calls.size)
        assertEquals(h.at(5), BusTrackingStore.state.value.lastCheckedAt)
        // 等待中改为 2 分：到期时刻按新间隔重算（5 + 2 = 7 分），顺延生效
        h.controller.updatePrefs(BusTrackingPrefs(minMinutes = 1, maxMinutes = 2, intervalMinutes = 2))
        runCurrent()
        assertEquals(2, h.calls.size)
        advanceTimeBy(2 * 60_000L)
        runCurrent()
        assertEquals(3, h.calls.size)
        assertEquals(h.at(7), BusTrackingStore.state.value.lastCheckedAt)
        // 加长到 5 分后在 3 分时改回 1 分：到期时刻（8 分）已过 → 立即进入下一轮
        h.controller.updatePrefs(BusTrackingPrefs(minMinutes = 1, maxMinutes = 2, intervalMinutes = 5))
        advanceTimeBy(3 * 60_000L)
        runCurrent()
        assertEquals(3, h.calls.size)
        h.controller.updatePrefs(BusTrackingPrefs(minMinutes = 1, maxMinutes = 2, intervalMinutes = 1))
        runCurrent()
        assertEquals(4, h.calls.size)
        assertEquals(h.at(10), BusTrackingStore.state.value.lastCheckedAt)
        // 非法值先归一化（对调颠倒区间、间隔最小 1）；区间不含 10 分，仍不命中
        h.controller.updatePrefs(BusTrackingPrefs(45, 30, 0))
        val normalized = BusTrackingStore.state.value
        assertEquals(BusTrackingPrefs(30, 45, 1), BusTrackingPrefs(normalized.minMinutes, normalized.maxMinutes, normalized.intervalMinutes))
        assertTrue(BusTrackingStore.state.value.isActive)
        advanceTimeBy(60_000L)
        runCurrent()
        assertEquals(5, h.calls.size)
        assertEquals(h.at(11), BusTrackingStore.state.value.lastCheckedAt)
        // 停止后再更新：状态保持空闲，不产生回调
        h.controller.stop("test")
        runCurrent()
        val changedAfterStop = h.rec.changed.size
        h.controller.updatePrefs(BusTrackingPrefs(5, 6, 7))
        runCurrent()
        assertEquals(TrackingState(), BusTrackingStore.state.value)
        assertEquals(changedAfterStop, h.rec.changed.size)
        // 重复停止是幂等的
        h.controller.stop("again")
        runCurrent()
        assertEquals(1, h.rec.stopped.size)
    }

    @Test
    fun `通知文案 常驻 到站 异常随状态切换`() {
        val tracking = TrackingState(
            phase = TrackingPhase.TRACKING, tripId = "am", tripName = "上班",
            minMinutes = 3, maxMinutes = 8, intervalMinutes = 1,
        )
        // 首轮查询尚未完成：标题退回身份，折叠正文「查询中…」，参数只在展开态
        assertEquals("关注整个行程 · 上班", BusTrackingNotifications.ongoingTitle(tracking))
        assertEquals("查询中…", BusTrackingNotifications.ongoingText(tracking))
        assertEquals("查询中…\n3–8 分提醒 · 每 1 分查询", BusTrackingNotifications.ongoingBigText(tracking))
        assertEquals(null, BusTrackingNotifications.ongoingWhen(tracking))
        // 未在关注（phase 仍带行程）：标题维持「正在关注」占位，正文空
        assertEquals("正在关注 · 上班", BusTrackingNotifications.ongoingTitle(tracking.copy(phase = TrackingPhase.IDLE)))
        val error = tracking.copy(phase = TrackingPhase.ERROR, consecutiveFailures = 3, errorAlertSent = true)
        assertEquals("关注异常 · 上班", BusTrackingNotifications.ongoingTitle(error))
        assertEquals("连续 3 次查询失败，仍在每1分重试", BusTrackingNotifications.ongoingText(error))
        // ERROR 展开态不带参数行
        assertEquals(BusTrackingNotifications.ongoingText(error), BusTrackingNotifications.ongoingBigText(error))
        assertEquals("上班 · 车辆即将到站", BusTrackingNotifications.arrivalTitle(tracking))
        assertEquals("B8 5分 · 183路 进站", BusTrackingNotifications.arrivalText(listOf(TrackingHit("B8", 5), TrackingHit("183路", 0))))
        assertEquals("上班 · 查询连续失败", BusTrackingNotifications.errorTitle(error))
        assertEquals("已连续 3 次查询失败，将继续按每 1 分钟尝试", BusTrackingNotifications.errorText(error))
        assertEquals(2001, BusTrackingNotifications.NOTIF_ID_ONGOING)
        assertEquals(2002, BusTrackingNotifications.NOTIF_ID_ARRIVAL)
        assertEquals(2003, BusTrackingNotifications.NOTIF_ID_ERROR)
    }

    // ---- 按车关注：纯函数 ----

    @Test
    fun `evaluateBusRound 只看标记车 命中只看上限 过站 查不到与线路失败分开记`() {
        val cfg = BusConfig.cfgOf(am)!!
        val b8 = cfg.lines[0]
        val l183 = cfg.lines[1]
        val a1 = TrackedBus("B8", "a1", 0)
        val b1 = TrackedBus("183路", "b1", 1)
        // 只取标记车所在线路，保持行程配置顺序；下标缺失时按线路显示名匹配
        assertEquals(listOf(0 to b8, 1 to l183), trackedLines(cfg, listOf(b1, a1)))
        assertEquals(listOf(0 to b8), trackedLines(cfg, listOf(TrackedBus("B8", "z"))))
        assertEquals(emptyList<Pair<Int, BusLineCfg>>(), trackedLines(cfg, listOf(TrackedBus(" nonexistent ", "z", 0))))

        // B8：a1 240s（4 分）命中，另一辆未标记的 x（600s）不参与；183路：b1 900s（15 分）未命中但记录位置
        val r = evaluateBusRound(cfg, listOf(a1, b1), listOf(busOk("a1" to 240, "x" to 600), busOk("b1" to 900)), 8)
        assertEquals(listOf(TrackingHit("B8", 4, b8.stationShort, "a1", 2)), r.hits)
        assertEquals(BusWatch(TrackedBusStatus.APPROACHING, stopsAway = 2, minutes = 4), r.statuses["a1"])
        assertEquals(BusWatch(TrackedBusStatus.APPROACHING, stopsAway = 2, minutes = 15), r.statuses["b1"])
        assertFalse(r.allFailed)
        assertEquals(listOf(WatchBus("B8", "a1", 4, 2, TrackedBusStatus.APPROACHING), WatchBus("183路", "b1", 15, 2, TrackedBusStatus.APPROACHING)), byBusWatch(listOf(a1, b1), r.statuses))

        // 命中只看上限：低于下限（2 分）与正好上限（480s → 8 分）都命中；超过上限（510s → 9 分）不命中
        assertTrue(evaluateBusRound(cfg, listOf(a1), listOf(busOk("a1" to 120)), 8).hits.isNotEmpty())
        assertTrue(evaluateBusRound(cfg, listOf(a1), listOf(busOk("a1" to 480)), 8).hits.isNotEmpty())
        assertTrue(evaluateBusRound(cfg, listOf(a1), listOf(busOk("a1" to 510)), 8).hits.isEmpty())
        assertTrue(TrackingState(trackedBuses = listOf(a1)).acceptsHit(1))
        assertFalse(TrackingState(trackedBuses = listOf(a1)).acceptsHit(9))
        assertFalse(TrackingState(minMinutes = 3, maxMinutes = 8).acceptsHit(2))

        // 过站：出现在上游过站列表 → PASSED，不响铃；本轮查不到 → MISSING（连续轮数累加）
        val passed = evaluateBusRound(cfg, listOf(a1), listOf(busOk(passed = listOf("a1"))), 8)
        assertEquals(BusWatch(TrackedBusStatus.PASSED, stopsAway = 0), passed.statuses["a1"])
        assertTrue(passed.hits.isEmpty())
        val missing1 = evaluateBusRound(cfg, listOf(a1), listOf(busOk("x" to 600)), 8)
        assertEquals(BusWatch(TrackedBusStatus.MISSING, missingRounds = 1), missing1.statuses["a1"])
        val missing2 = evaluateBusRound(cfg, listOf(a1), listOf(busOk("x" to 600)), 8, missing1.statuses)
        assertEquals(BusWatch(TrackedBusStatus.MISSING, missingRounds = 2), missing2.statuses["a1"])
        assertTrue(missing2.statuses.getValue("a1").gone)
        // 上一次不是 MISSING → 从 1 重新计数
        assertEquals(BusWatch(TrackedBusStatus.MISSING, missingRounds = 1), evaluateBusRound(cfg, listOf(a1), listOf(busOk()), 8, r.statuses).statuses["a1"])

        // 线路失败：沿用上一轮状态，不计入「查不到」；全线失败才 allFailed
        val failed = evaluateBusRound(cfg, listOf(a1, b1), listOf(fail(), busOk("b1" to 900)), 8, r.statuses)
        assertEquals(r.statuses["a1"], failed.statuses["a1"])
        assertFalse(failed.allFailed)
        assertTrue(evaluateBusRound(cfg, listOf(a1, b1), listOf(fail(), fail()), 8).allFailed)

        // 线路失败的车记入 failed：摘要写「查询失败」，不拿上一轮的位置、也不写成「暂无车」
        assertEquals(emptySet<String>(), r.failed)
        assertEquals(setOf("a1"), failed.failed)
        assertEquals(
            listOf(
                WatchBus("B8", "a1", 4, 2, TrackedBusStatus.APPROACHING, failed = true),
                WatchBus("183路", "b1", 15, 2, TrackedBusStatus.APPROACHING),
            ),
            byBusWatch(listOf(a1, b1), failed.statuses, failed.failed),
        )
        assertEquals("B8 查询失败", BusTrackingNotifications.watchText(byBusWatch(listOf(a1, b1), failed.statuses, failed.failed)[0]))
        // 首轮即失败：没有上一轮状态（null），同样不能显示成「暂无车」；同轮成功的线路照常带出位置
        val firstFail = evaluateBusRound(cfg, listOf(a1, b1), listOf(fail(), busOk("b1" to 900)), 8)
        assertEquals(setOf("a1"), firstFail.failed)
        assertEquals(null, firstFail.statuses["a1"])
        val firstWatch = byBusWatch(listOf(a1, b1), firstFail.statuses, firstFail.failed)
        assertEquals(listOf(WatchBus("B8", "a1", null, null, null, failed = true), WatchBus("183路", "b1", 15, 2, TrackedBusStatus.APPROACHING)), firstWatch)
        assertEquals("B8 查询失败", BusTrackingNotifications.watchText(firstWatch[0]))
        assertTrue(BusTrackingNotifications.watchText(firstWatch[1]).startsWith("183路 还有2站 "))

        // 多车命中：按分钟、线路名升序（"183路" < "B8"）
        val two = evaluateBusRound(cfg, listOf(a1, b1), listOf(busOk("a1" to 300), busOk("b1" to 300)), 8)
        assertEquals(listOf(TrackingHit("183路", 5, l183.stationShort, "b1", 2), TrackingHit("B8", 5, b8.stationShort, "a1", 2)), two.hits)
    }

    @Test
    fun `标记车不在行程线路上 入口拒绝 漏进会话按查不到计轮两轮后失联`() {
        val cfg = BusConfig.cfgOf(am)!!
        // 带下标：下标处的线路名必须相符（不符 = 行程被改过的旧快照）；不带下标：取第一条同名线路
        assertEquals(0, trackedLineIndex(cfg, TrackedBus("B8", "a1", 0)))
        assertEquals(1, trackedLineIndex(cfg, TrackedBus("183路", "b1", 1)))
        assertEquals(0, trackedLineIndex(cfg, TrackedBus("B8", "a1")))
        assertEquals(null, trackedLineIndex(cfg, TrackedBus("B8", "a1", 1)))
        assertEquals(null, trackedLineIndex(cfg, TrackedBus("B8", "a1", 9)))
        assertEquals(null, trackedLineIndex(cfg, TrackedBus(" nonexistent ", "z")))

        // 漏进会话的失配车：不占任何线路（本轮零请求、不算失败），按「查不到」计轮，两轮后失联 → 会话静默结束
        val stale = TrackedBus("B8", "a1", 1)
        assertTrue(trackedLines(cfg, listOf(stale)).isEmpty())
        val m1 = evaluateBusRound(cfg, listOf(stale), emptyList(), 8)
        assertFalse(m1.allFailed)
        assertTrue(m1.hits.isEmpty())
        assertEquals(BusWatch(TrackedBusStatus.MISSING, missingRounds = 1), m1.statuses["a1"])
        val m2 = evaluateBusRound(cfg, listOf(stale), emptyList(), 8, m1.statuses)
        assertEquals(BusWatch(TrackedBusStatus.MISSING, missingRounds = 2), m2.statuses["a1"])
        assertTrue(m2.statuses.getValue("a1").gone)
        assertEquals("B8 暂未查到", BusTrackingNotifications.watchText(byBusWatch(listOf(stale), m2.statuses).single()))
    }

    // ---- 按车关注：会话 ----

    @Test
    fun `标记车辆 新起按车会话首轮立即查询 只查该车所在线路 进入上限即响铃并停止`() = runTest {
        val h = Harness(this)
        val cfg = BusConfig.cfgOf(am)!!
        val a1 = TrackedBus("B8", "a1", 0)
        h.answer = { busOk("a1" to 900) }
        assertTrue(h.controller.toggleBus(am, a1, BusTrackingPrefs(intervalMinutes = 1)))
        runCurrent()
        // 只查 B8，不查 183路；最近一轮查询时刻 = 本轮起查时刻；各车位置已带出
        assertEquals(listOf(cfg.lines[0]), h.calls)
        val s = BusTrackingStore.state.value
        assertEquals("am", s.tripId)
        assertEquals(listOf(a1), s.trackedBuses)
        assertTrue(s.isByBus)
        assertEquals(h.at(0), s.polledAt)
        assertEquals(BusWatch(TrackedBusStatus.APPROACHING, stopsAway = 2, minutes = 15), s.busStatuses["a1"])
        assertEquals(listOf(WatchBus("B8", "a1", 15, 2, TrackedBusStatus.APPROACHING)), s.watch)
        assertTrue(h.rec.arrivals.isEmpty())
        // 下一轮：a1 到 7 分 → 命中（带站数），响铃并停止；之后不再查询
        h.answer = { busOk("a1" to 420) }
        advanceTimeBy(60_000L)
        runCurrent()
        assertEquals(2, h.calls.size)
        assertEquals(listOf(TrackingHit("B8", 7, cfg.lines[0].stationShort, "a1", 2)), h.rec.arrivals.single().second)
        assertEquals("hit", h.rec.stopped.single().second)
        assertEquals(TrackingState(), BusTrackingStore.state.value)
        advanceTimeBy(5 * 60_000L)
        runCurrent()
        assertEquals(2, h.calls.size)
    }

    @Test
    fun `已在区间内或正好上限的车 标记后首轮即命中响铃并结束`() = runTest {
        val cfg = BusConfig.cfgOf(am)!!
        // 正好等于上限（480s → 8 分）
        val h = Harness(this)
        h.answer = { busOk("a1" to 480) }
        assertTrue(h.controller.toggleBus(am, TrackedBus("B8", "a1", 0), BusTrackingPrefs()))
        runCurrent()
        assertEquals(listOf(TrackingHit("B8", 8, cfg.lines[0].stationShort, "a1", 2)), h.rec.arrivals.single().second)
        assertEquals(TrackingState(), BusTrackingStore.state.value)
        // 低于下限（120s → 2 分）：按车会话不看下限，同样立即命中
        val h2 = Harness(this)
        h2.answer = { busOk("a1" to 120) }
        assertTrue(h2.controller.toggleBus(am, TrackedBus("B8", "a1", 0), BusTrackingPrefs()))
        runCurrent()
        assertEquals(2, h2.rec.arrivals.single().second.single().minutes)
        assertEquals(1, h2.rec.stopped.size)
    }

    @Test
    fun `标记车过站或连续两轮查不到 不响铃 直接以 all buses gone 结束 线路失败不计入查不到`() = runTest {
        val h = Harness(this)
        val a1 = TrackedBus("B8", "a1", 0)
        h.answer = { busOk("a1" to 900) }
        assertTrue(h.controller.toggleBus(am, a1, BusTrackingPrefs(intervalMinutes = 1)))
        runCurrent()
        // 第 2 轮全线失败：状态沿用、不算查不到；第 3 轮仍查不到 → MISSING(1)；第 4 轮 → MISSING(2) 即失联 → 静默结束
        h.answer = { fail() }
        advanceTimeBy(60_000L)
        runCurrent()
        assertEquals(TrackedBusStatus.APPROACHING, BusTrackingStore.state.value.busStatuses.getValue("a1").status)
        assertEquals(1, BusTrackingStore.state.value.consecutiveFailures)
        h.answer = { busOk("x" to 600) }
        advanceTimeBy(60_000L)
        runCurrent()
        assertTrue(BusTrackingStore.state.value.isActive)
        assertEquals(BusWatch(TrackedBusStatus.MISSING, missingRounds = 1), BusTrackingStore.state.value.busStatuses["a1"])
        advanceTimeBy(60_000L)
        runCurrent()
        assertEquals(BusTrackingController.STOP_ALL_BUSES_GONE, h.rec.stopped.single().second)
        assertEquals(BusWatch(TrackedBusStatus.MISSING, missingRounds = 2), h.rec.stopped.single().first.busStatuses["a1"])
        assertEquals(TrackingState(), BusTrackingStore.state.value)
        assertTrue("静默结束不得响铃", h.rec.arrivals.isEmpty())
        assertEquals(4, h.calls.size)
        advanceTimeBy(5 * 60_000L)
        runCurrent()
        assertEquals(4, h.calls.size)

        // 过站：同样静默结束
        val h2 = Harness(this)
        h2.answer = { busOk("a1" to 900) }
        assertTrue(h2.controller.toggleBus(am, a1, BusTrackingPrefs(intervalMinutes = 1)))
        runCurrent()
        h2.answer = { busOk(passed = listOf("a1")) }
        advanceTimeBy(60_000L)
        runCurrent()
        assertEquals(listOf(BusTrackingController.STOP_ALL_BUSES_GONE), h2.rec.stopped.map { it.second })
        assertTrue(h2.rec.arrivals.isEmpty())
    }

    @Test
    fun `按车会话 静默收尾通知在会话结束前投递 投递期间会话保持活动`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val seen = ArrayList<Pair<Boolean, TrackingState>>()
        val h = SilentEndHarness(this) { state ->
            seen += BusTrackingStore.state.value.isActive to state
            gate.await()
        }
        h.answer = { busOk(passed = listOf("a1")) }
        assertTrue(h.controller.toggleBus(am, TrackedBus("B8", "a1", 0), BusTrackingPrefs(intervalMinutes = 1)))
        runCurrent()
        // 首轮即全部过站：先请求投递静默收尾通知。此刻会话仍然活动（停服判定不会抢先销毁服务实例），也还没有回调停服
        assertEquals(1, seen.size)
        assertTrue(seen.single().first)
        assertTrue(BusTrackingStore.state.value.isActive)
        assertEquals(listOf(WatchBus("B8", "a1", null, 0, TrackedBusStatus.PASSED)), seen.single().second.watch)
        assertTrue(h.rec.stopped.isEmpty())
        // 投递完成才结束会话：按「全部过站」停服，不响铃
        gate.complete(Unit)
        runCurrent()
        assertEquals(listOf(BusTrackingController.STOP_ALL_BUSES_GONE), h.rec.stopped.map { it.second })
        assertFalse(BusTrackingStore.state.value.isActive)
        assertTrue(h.rec.arrivals.isEmpty())
        assertEquals(1, seen.size)
    }

    @Test
    fun `按车会话 投递静默收尾期间被新会话取代 旧会话的收尾不影响新会话`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val seen = ArrayList<TrackingState>()
        val h = SilentEndHarness(this) { state ->
            seen += state
            gate.await()
        }
        val a1 = TrackedBus("B8", "a1", 0)
        val a2 = TrackedBus("B8", "a2", 0)
        h.answer = { busOk("a2" to 900, passed = listOf("a1")) }
        assertTrue(h.controller.toggleBus(am, a1, BusTrackingPrefs(intervalMinutes = 1)))
        runCurrent()
        assertEquals(listOf(a1), seen.single().trackedBuses)
        // 投递还没返回时用户又标记一辆：换成新的按车会话并立即查了一轮
        assertTrue(h.controller.toggleBus(am, a2, BusTrackingPrefs(intervalMinutes = 1)))
        runCurrent()
        assertEquals(listOf(a1, a2), BusTrackingStore.state.value.trackedBuses)
        assertTrue(BusTrackingStore.state.value.isActive)
        // 旧会话的投递此时才返回：不得把新会话结束掉
        gate.complete(Unit)
        runCurrent()
        assertTrue(BusTrackingStore.state.value.isActive)
        assertEquals(listOf(a1, a2), BusTrackingStore.state.value.trackedBuses)
        assertTrue(h.rec.stopped.none { it.second == BusTrackingController.STOP_ALL_BUSES_GONE })
        assertEquals(1, seen.size)
        assertTrue(h.rec.arrivals.isEmpty())
    }

    @Test
    fun `按车会话 投递静默收尾抛错或超时 都照常按全部过站结束`() = runTest {
        val h = SilentEndHarness(this) { throw IllegalStateException("notify failed") }
        h.answer = { busOk(passed = listOf("a1")) }
        assertTrue(h.controller.toggleBus(am, TrackedBus("B8", "a1", 0), BusTrackingPrefs(intervalMinutes = 1)))
        runCurrent()
        assertEquals(listOf(BusTrackingController.STOP_ALL_BUSES_GONE), h.rec.stopped.map { it.second })
        assertFalse(BusTrackingStore.state.value.isActive)

        val h2 = SilentEndHarness(this) { awaitCancellation() }
        h2.answer = { busOk(passed = listOf("a1")) }
        assertTrue(h2.controller.toggleBus(am, TrackedBus("B8", "a1", 0), BusTrackingPrefs(intervalMinutes = 1)))
        runCurrent()
        // 通知执行器卡住：到期前会话保持活动（通知仍可能送达）
        assertTrue(BusTrackingStore.state.value.isActive)
        assertTrue(h2.rec.stopped.isEmpty())
        advanceTimeBy(BusTrackingController.ENDED_NOTIFY_TIMEOUT_MS)
        runCurrent()
        assertEquals(listOf(BusTrackingController.STOP_ALL_BUSES_GONE), h2.rec.stopped.map { it.second })
        assertFalse(BusTrackingStore.state.value.isActive)
        assertTrue(h2.rec.arrivals.isEmpty())
    }

    @Test
    fun `按车会话 通知器自行抛出取消异常 会话照常按全部过站结束`() = runTest {
        // 执行器拒绝任务等情况通知器会抛 CancellationException，但会话协程本身没有被取消：
        // 不得让 run 随之退出（会话会一直挂着、前台服务常驻），必须照常结束会话
        val h = SilentEndHarness(this) { throw CancellationException("task was rejected") }
        h.answer = { busOk(passed = listOf("a1")) }
        assertTrue(h.controller.toggleBus(am, TrackedBus("B8", "a1", 0), BusTrackingPrefs(intervalMinutes = 1)))
        runCurrent()
        assertEquals(listOf(BusTrackingController.STOP_ALL_BUSES_GONE), h.rec.stopped.map { it.second })
        assertFalse(BusTrackingStore.state.value.isActive)
        assertTrue(h.rec.arrivals.isEmpty())
    }

    @Test
    fun `按车会话 线路失败的车摘要写查询失败 全线失败不推进查询时刻 恢复后回到正常摘要`() = runTest {
        val h = Harness(this)
        val a1 = TrackedBus("B8", "a1", 0)
        val b1 = TrackedBus("183路", "b1", 1)
        val prefs = BusTrackingPrefs(intervalMinutes = 1)
        // 首轮全线失败：没有「HH:mm 查询」，车写「查询失败」而不是「暂无车」
        h.answer = { fail() }
        assertTrue(h.controller.toggleBus(am, a1, prefs))
        runCurrent()
        var s = BusTrackingStore.state.value
        // polledAt 为 0 表示按车会话还没有任何有效轮询（按车全线失败轮不推进；整行程的失败轮仍推进时刻）
        assertEquals(0L, s.polledAt)
        assertEquals(listOf(WatchBus("B8", "a1", null, null, null, failed = true)), s.watch)
        assertEquals("B8 查询失败", BusTrackingNotifications.watchText(s.watch.single()))
        // 下一轮成功：推进查询时刻、恢复正常摘要
        h.answer = { busOk("a1" to 900, "b1" to 900) }
        advanceTimeBy(60_000L)
        runCurrent()
        s = BusTrackingStore.state.value
        assertEquals(h.at(1), s.polledAt)
        assertEquals(listOf(WatchBus("B8", "a1", 15, 2, TrackedBusStatus.APPROACHING)), s.watch)
        // 加一辆 183路 的车（立即重查）；下一轮 183路 失败、B8 正常：b1 写「查询失败」且位置沿用，查询时刻照常推进
        assertTrue(h.controller.toggleBus(am, b1, prefs))
        runCurrent()
        h.answer = { if (it.line == "B8") busOk("a1" to 900) else fail() }
        advanceTimeBy(60_000L)
        runCurrent()
        s = BusTrackingStore.state.value
        assertEquals(h.at(2), s.polledAt)
        assertEquals("183路 查询失败", BusTrackingNotifications.watchText(s.watch[1]))
        assertTrue(BusTrackingNotifications.watchText(s.watch[0]).startsWith("B8 还有2站 "))
        assertEquals(BusWatch(TrackedBusStatus.APPROACHING, stopsAway = 2, minutes = 15), s.busStatuses["b1"])
        // 再下一轮全线失败：查询时刻停在上一次成功的第 2 分钟，不拿失败的时刻给旧位置盖章
        h.answer = { fail() }
        advanceTimeBy(60_000L)
        runCurrent()
        s = BusTrackingStore.state.value
        assertTrue(s.isActive)
        assertEquals(h.at(2), s.polledAt)
        assertEquals(1, s.consecutiveFailures)
        // 位置沿用上一轮（供恢复后继续判定），摘要一律写「查询失败」
        assertEquals(
            listOf(
                WatchBus("B8", "a1", 15, 2, TrackedBusStatus.APPROACHING, failed = true),
                WatchBus("183路", "b1", 15, 2, TrackedBusStatus.APPROACHING, failed = true),
            ),
            s.watch,
        )
        assertEquals(listOf("B8 查询失败", "183路 查询失败"), s.watch.map { BusTrackingNotifications.watchText(it) })
        assertTrue(h.rec.arrivals.isEmpty())
    }

    @Test
    fun `失配的标记车被入口拒绝 增删标记车以操作时刻重算上限 满员点第四辆不重算`() = runTest {
        val h = Harness(this)
        val a1 = TrackedBus("B8", "a1", 0)
        val a2 = TrackedBus("B8", "a2", 0)
        val b1 = TrackedBus("183路", "b1", 1)
        val b2 = TrackedBus("183路", "b2", 1)
        val prefs = BusTrackingPrefs(intervalMinutes = 1)
        h.answer = { busOk("a1" to 900, "a2" to 900, "b1" to 900, "b2" to 900) }
        // 失配：下标处的线路名不符（行程被改过）/ 行程里没有这条线 → 拒绝：不起会话、不发请求、不回调停服
        assertFalse(h.controller.toggleBus(am, TrackedBus("B8", "a1", 1), prefs))
        assertFalse(h.controller.toggleBus(am, TrackedBus(" nonexistent ", "z"), prefs))
        runCurrent()
        assertEquals(TrackingState(), BusTrackingStore.state.value)
        assertTrue(h.calls.isEmpty())
        assertTrue(h.rec.stopped.isEmpty())

        assertTrue(h.controller.toggleBus(am, a1, prefs))
        runCurrent()
        assertEquals(listOf(0L), h.callTimes.toList())
        // 首个会话在第 0–19 分钟各查一轮
        advanceTimeBy(20 * 60_000L)
        assertEquals(20, h.calls.size)
        // 第 20 分钟再加一辆：换新会话，30 分钟上限从这次操作重新起算（→ 第 50 分钟）
        assertTrue(h.controller.toggleBus(am, a2, prefs))
        runCurrent()
        assertEquals(listOf(a1, a2), BusTrackingStore.state.value.trackedBuses)
        assertTrue(h.rec.stopped.isEmpty())
        // 加到三辆；第 25 分钟点第四辆：不加、不重查，也不重算上限
        assertTrue(h.controller.toggleBus(am, b1, prefs))
        runCurrent()
        advanceTimeBy(5 * 60_000L)
        assertTrue(h.controller.toggleBus(am, b2, prefs))
        runCurrent()
        assertEquals(listOf(a1, a2, b1), BusTrackingStore.state.value.trackedBuses)
        // 一直查到第 49 分钟；第 50 分钟（第 20 分钟那次操作 + 30 分钟）到点超时，之后不再查询
        advanceTimeBy(40 * 60_000L)
        runCurrent()
        assertEquals("timeout", h.rec.stopped.single().second)
        assertEquals(49 * 60_000L, h.callTimes.last())
        assertTrue("no query at/after the deadline: ${h.callTimes.last()}", h.callTimes.all { it < 50 * 60_000L })
        assertEquals(TrackingState(), BusTrackingStore.state.value)
        assertTrue(h.rec.arrivals.isEmpty())
    }

    @Test
    fun `标记车最多三辆 取消最后一辆即停 整行程会话点铃铛转为按车会话 其它行程的会话被替换`() = runTest {
        val h = Harness(this)
        val cfg = BusConfig.cfgOf(am)!!
        val a1 = TrackedBus("B8", "a1", 0)
        val a2 = TrackedBus("B8", "a2", 0)
        val b1 = TrackedBus("183路", "b1", 1)
        val b2 = TrackedBus("183路", "b2", 1)
        h.answer = { busOk("a1" to 900, "a2" to 900, "b1" to 900, "b2" to 900) }
        // 整行程会话进行中 → 标记一辆车：转为按车会话（同一行程，不回调 onStopped）
        assertTrue(h.controller.toggle(am, BusTrackingPrefs(intervalMinutes = 1)))
        runCurrent()
        assertEquals(2, h.calls.size)
        assertTrue(h.controller.toggleBus(am, a1, BusTrackingPrefs(intervalMinutes = 1)))
        runCurrent()
        assertEquals(listOf(a1), BusTrackingStore.state.value.trackedBuses)
        assertTrue(h.rec.stopped.isEmpty())
        assertEquals(2 + 1, h.calls.size)
        // 加到三辆；第四辆不加（返回 true，会话不变）
        assertTrue(h.controller.toggleBus(am, a2, BusTrackingPrefs(intervalMinutes = 1)))
        runCurrent()
        assertTrue(h.controller.toggleBus(am, b1, BusTrackingPrefs(intervalMinutes = 1)))
        runCurrent()
        assertEquals(listOf(a1, a2, b1), BusTrackingStore.state.value.trackedBuses)
        // 每次操作都是新会话：立即查一轮，只查 B8 + 183路
        assertEquals(2 + 1 + 1 + 2, h.calls.size)
        // 第四辆不加：会话不变，返回 true，也不为此多查一轮
        assertTrue(h.controller.toggleBus(am, b2, BusTrackingPrefs(intervalMinutes = 1)))
        runCurrent()
        assertEquals(listOf(a1, a2, b1), BusTrackingStore.state.value.trackedBuses)
        assertEquals(2 + 1 + 1 + 2, h.calls.size)
        // 取消：再点已标记的车 → 移除；移除最后一辆 → 停止
        assertTrue(h.controller.toggleBus(am, a1, BusTrackingPrefs(intervalMinutes = 1)))
        assertEquals(listOf(a2, b1), BusTrackingStore.state.value.trackedBuses)
        assertTrue(h.controller.toggleBus(am, b1, BusTrackingPrefs(intervalMinutes = 1)))
        assertFalse(h.controller.toggleBus(am, a2, BusTrackingPrefs(intervalMinutes = 1)))
        assertEquals(TrackingState(), BusTrackingStore.state.value)
        runCurrent()
        assertEquals(listOf("unmarked all"), h.rec.stopped.map { it.second })
        // 其它行程正在整行程关注时标记本行程的车 → 会话被替换为本行程的按车会话
        runCurrent()
        assertTrue(h.controller.toggle(pm, BusTrackingPrefs(intervalMinutes = 1)))
        runCurrent()
        assertTrue(h.controller.toggleBus(am, a1, BusTrackingPrefs(intervalMinutes = 1)))
        runCurrent()
        assertEquals("am", BusTrackingStore.state.value.tripId)
        assertEquals(listOf(a1), BusTrackingStore.state.value.trackedBuses)
        assertTrue(h.rec.stopped.size == 1)
        assertTrue(cfg.lines.isNotEmpty())
    }

    @Test
    fun `按车会话期间 toggle 同行程 升级为整行程会话 不回调停止并立即重查 整行程期间仍停止`() = runTest {
        val h = Harness(this)
        val a1 = TrackedBus("B8", "a1", 0)
        h.answer = { busOk("a1" to 900) }
        assertTrue(h.controller.toggleBus(am, a1, BusTrackingPrefs(intervalMinutes = 1)))
        runCurrent()
        assertTrue(BusTrackingStore.state.value.isByBus)
        val callsAfterMark = h.calls.size
        // 同行程 ACTION_START：不再悄悄停服，而是替换为整行程会话（立即重查 B8 + 183路 两条线）
        assertTrue(h.controller.toggle(am, BusTrackingPrefs(intervalMinutes = 1)))
        runCurrent()
        val upgraded = BusTrackingStore.state.value
        assertTrue(upgraded.isActive)
        assertEquals("am", upgraded.tripId)
        assertFalse(upgraded.isByBus)
        assertTrue(upgraded.trackedBuses.isEmpty())
        assertTrue(h.rec.stopped.isEmpty())
        assertEquals(callsAfterMark + 2, h.calls.size)
        // 整行程会话期间再 toggle 同行程：仍为停止（既有行为不回归）
        assertFalse(h.controller.toggle(am, BusTrackingPrefs(intervalMinutes = 1)))
        runCurrent()
        assertEquals(TrackingState(), BusTrackingStore.state.value)
        assertEquals(listOf("toggle"), h.rec.stopped.map { it.second })
    }

    @Test
    fun `服务协调器 标记车辆命令串行执行 缺少车辆或行程时不下发`() = runTest {
        val mainQueue = ArrayDeque<() -> Unit>()
        val toggled = ArrayList<Pair<String, TrackedBus>>()
        var sessionActive = false
        var foregroundCalls = 0
        val coord = TrackingServiceCoordinator(
            scope = this,
            postMain = { mainQueue.addLast(it) },
            startForeground = {
                foregroundCalls += 1
                true
            },
            stopForeground = {},
            stopSelf = {},
            stopSelfResult = { true },
            isSessionActive = { sessionActive },
            onStartTrip = { sessionActive = true },
            onStopSession = { sessionActive = false },
            onToggleBus = { tripId, bus ->
                toggled += tripId to bus
                sessionActive = true
            },
            onFinishSync = { sessionActive = false },
        )
        coord.onStartCommand(BusTrackingService.ACTION_TOGGLE_BUS, "am", startId = 1, bus = TrackedBus("B8", "a1", 0))
        runCurrent()
        assertEquals(listOf("am" to TrackedBus("B8", "a1", 0)), toggled)
        // 缺车辆 / 缺行程：不下发
        coord.onStartCommand(BusTrackingService.ACTION_TOGGLE_BUS, "am", startId = 2, bus = null)
        coord.onStartCommand(BusTrackingService.ACTION_TOGGLE_BUS, null, startId = 3, bus = TrackedBus("B8", "a1", 0))
        runCurrent()
        while (mainQueue.isNotEmpty()) mainQueue.removeFirst().invoke()
        assertEquals(1, toggled.size)
        // 服务由 startForegroundService 拉起：每条标记命令都先进入前台（含参数残缺的），再校验参数
        assertEquals(3, foregroundCalls)
        coord.onDestroy()
    }

    @Test
    fun `常驻摘要带最近一轮查询时刻与各车位置 按车命中带站数 静默收尾有独立文案`() {
        val zone = ZoneId.of("Asia/Shanghai")
        val polledAt = java.time.ZonedDateTime.of(2026, 12, 13, 21, 35, 0, 0, zone).toInstant().toEpochMilli()
        val byBus = TrackingState(
            phase = TrackingPhase.TRACKING, tripId = "am", tripName = "上班",
            minMinutes = 3, maxMinutes = 8, intervalMinutes = 1,
            trackedBuses = listOf(TrackedBus("B8", "a1", 0), TrackedBus("183路", "b1", 1), TrackedBus("B8", "a2", 0)),
            polledAt = polledAt,
            watch = listOf(
                WatchBus("B8", "a1", 5, 2, TrackedBusStatus.APPROACHING),
                WatchBus("183路", "b1", status = TrackedBusStatus.PASSED),
                WatchBus("B8", "a2", status = TrackedBusStatus.MISSING),
            ),
        )
        // 按车 N>1：标题退回身份，折叠正文逐车列位置；参数只在展开态，查询时刻交给 setWhen
        assertEquals("标记 3 辆 · 上班", BusTrackingNotifications.ongoingTitle(byBus))
        assertEquals("B8 还有2站 5分 · 183路 已过站 · B8 暂未查到", BusTrackingNotifications.ongoingText(byBus))
        assertEquals("B8 还有2站 5分 · 183路 已过站 · B8 暂未查到\n8 分内提醒 · 每 1 分查询", BusTrackingNotifications.ongoingBigText(byBus))
        assertEquals(polledAt, BusTrackingNotifications.ongoingWhen(byBus)!!)
        // 首轮未查完 → 查询中…；未在关注 → 正文空、展开态只有参数（无前导换行）
        assertEquals("查询中…", BusTrackingNotifications.ongoingText(byBus.copy(polledAt = 0L, watch = emptyList())))
        assertEquals("", BusTrackingNotifications.ongoingText(TrackingState()))
        assertEquals("3–8 分提醒 · 每 1 分查询", BusTrackingNotifications.ongoingBigText(TrackingState()))
        assertNull(BusTrackingNotifications.ongoingWhen(TrackingState()))
        // 整行程会话：标题不上车况；正文每条线路最近一辆（下一站到 / 无车 / 查询失败）
        val whole = TrackingState(
            phase = TrackingPhase.TRACKING, tripId = "am", tripName = "上班", minMinutes = 3, maxMinutes = 8, intervalMinutes = 1,
            polledAt = polledAt,
            watch = listOf(WatchBus("B8", "a1", 5, 0), WatchBus("183路", minutes = null), WatchBus("B7", failed = true)),
        )
        assertEquals("关注整个行程 · 上班", BusTrackingNotifications.ongoingTitle(whole))
        assertEquals("B8 5分 · 183路 暂无车 · B7 查询失败", BusTrackingNotifications.ongoingText(whole))
        assertEquals("B8 5分 · 183路 暂无车 · B7 查询失败\n3–8 分提醒 · 每 1 分查询", BusTrackingNotifications.ongoingBigText(whole))
        assertEquals(polledAt, BusTrackingNotifications.ongoingWhen(whole)!!)
        // 命中文案：按车命中带站数，0 分显示进站；整行程命中不带站数
        assertEquals("B8 还有2站 5分 · 183路 进站", BusTrackingNotifications.arrivalText(listOf(TrackingHit("B8", 5, stopsAway = 2), TrackingHit("183路", 0))))
        assertEquals("B8 5分 · 183路 进站", BusTrackingNotifications.arrivalText(listOf(TrackingHit("B8", 5), TrackingHit("183路", 0))))
        // 静默收尾
        val gone = byBus.copy(watch = listOf(WatchBus("B8", "a1", status = TrackedBusStatus.PASSED), WatchBus("183路", "b1", status = TrackedBusStatus.MISSING)))
        assertEquals("上班 · 关注已结束", BusTrackingNotifications.endedTitle(gone))
        assertEquals("B8 已过站 · 183路 暂未查到 · 标记的车辆已过站或已查不到，未再提醒", BusTrackingNotifications.endedText(gone))
        assertEquals(2004, BusTrackingNotifications.NOTIF_ID_ENDED)
    }

    @Test
    fun `常驻通知三段文案 单关注对象标题放车况 折叠正文不带参数 参数只在展开态`() {
        val zone = ZoneId.of("Asia/Shanghai")
        val polledAt = java.time.ZonedDateTime.of(2026, 12, 16, 13, 33, 0, 0, zone).toInstant().toEpochMilli()
        val base = TrackingState(
            phase = TrackingPhase.TRACKING, tripId = "gym", tripName = "健身回来",
            minMinutes = 5, maxMinutes = 20, intervalMinutes = 3,
        )
        // 按车 N=1：标题 = 这辆车的实时状态，折叠正文 = 身份（不含参数），展开态追加参数行
        val single = base.copy(
            trackedBuses = listOf(TrackedBus("1路", "c1", 0)),
            polledAt = polledAt,
            watch = listOf(WatchBus("1路", "c1", 26, 6, TrackedBusStatus.APPROACHING)),
        )
        assertEquals("1路 还有6站 26分", BusTrackingNotifications.ongoingTitle(single))
        assertEquals("标记 1 辆 · 健身回来", BusTrackingNotifications.ongoingText(single))
        assertFalse(BusTrackingNotifications.ongoingText(single).contains("提醒"))
        assertEquals("标记 1 辆 · 健身回来\n20 分内提醒 · 每 3 分查询", BusTrackingNotifications.ongoingBigText(single))
        assertEquals(polledAt, BusTrackingNotifications.ongoingWhen(single)!!)
        // 按车 N=2：标题退回身份，正文两条车况
        val duo = single.copy(
            trackedBuses = listOf(TrackedBus("1路", "c1", 0), TrackedBus("1路", "c2", 0)),
            watch = listOf(WatchBus("1路", "c1", 26, 6), WatchBus("1路", "c2", 31, 7)),
        )
        assertEquals("标记 2 辆 · 健身回来", BusTrackingNotifications.ongoingTitle(duo))
        assertEquals("1路 还有6站 26分 · 1路 还有7站 31分", BusTrackingNotifications.ongoingText(duo))
        // 整行程只有 1 条线：标题仍是身份（不上车况）；多线：正文 = 各线最近一辆
        val wholeOne = base.copy(polledAt = polledAt, watch = listOf(WatchBus("1路", "c1", 26, 6)))
        assertEquals("关注整个行程 · 健身回来", BusTrackingNotifications.ongoingTitle(wholeOne))
        assertEquals("1路 还有6站 26分", BusTrackingNotifications.ongoingText(wholeOne))
        assertEquals("1路 还有6站 26分\n5–20 分提醒 · 每 3 分查询", BusTrackingNotifications.ongoingBigText(wholeOne))
        val wholeTwo = wholeOne.copy(watch = listOf(WatchBus("1路", "c1", 26), WatchBus("B8", "d1", 7)))
        assertEquals("关注整个行程 · 健身回来", BusTrackingNotifications.ongoingTitle(wholeTwo))
        assertEquals("1路 26分 · B8 7分", BusTrackingNotifications.ongoingText(wholeTwo))
        // 按车 N=1 线路失败且未进 ERROR：标题写「线路 查询失败」
        val failed = single.copy(consecutiveFailures = 1, watch = listOf(WatchBus("1路", "c1", failed = true)))
        assertEquals("1路 查询失败", BusTrackingNotifications.ongoingTitle(failed))
        assertEquals("标记 1 辆 · 健身回来", BusTrackingNotifications.ongoingText(failed))
        // 首轮起就全线失败：polledAt 仍为 0，但 watch 已带「查询失败」，不能再说「查询中」，也没有可显示的时间戳
        val failedFirstRound = failed.copy(polledAt = 0L)
        assertEquals("1路 查询失败", BusTrackingNotifications.ongoingTitle(failedFirstRound))
        assertEquals("标记 1 辆 · 健身回来", BusTrackingNotifications.ongoingText(failedFirstRound))
        assertNull(BusTrackingNotifications.ongoingWhen(failedFirstRound))
        val duoFailedFirstRound = duo.copy(
            polledAt = 0L,
            consecutiveFailures = 1,
            watch = listOf(WatchBus("1路", "c1", failed = true), WatchBus("1路", "c2", failed = true)),
        )
        assertEquals("1路 查询失败 · 1路 查询失败", BusTrackingNotifications.ongoingText(duoFailedFirstRound))
        assertFalse(BusTrackingNotifications.ongoingText(duoFailedFirstRound).contains("查询中"))
        // 查询中：标题 = 身份，正文「查询中…」，展开态含参数行
        val pending = single.copy(polledAt = 0L, watch = emptyList())
        assertEquals("标记 1 辆 · 健身回来", BusTrackingNotifications.ongoingTitle(pending))
        assertEquals("查询中…", BusTrackingNotifications.ongoingText(pending))
        assertEquals("查询中…\n20 分内提醒 · 每 3 分查询", BusTrackingNotifications.ongoingBigText(pending))
        // polledAt > 0 但 watch 为空：正文回落身份，不出现空正文 / 前导换行
        val emptyWatch = single.copy(watch = emptyList())
        assertEquals("标记 1 辆 · 健身回来", BusTrackingNotifications.ongoingText(emptyWatch))
        assertEquals("标记 1 辆 · 健身回来\n20 分内提醒 · 每 3 分查询", BusTrackingNotifications.ongoingBigText(emptyWatch))
        assertFalse(BusTrackingNotifications.ongoingBigText(emptyWatch).startsWith("\n"))
        // ERROR：标题 / 正文不变，展开态不带参数行
        val error = single.copy(phase = TrackingPhase.ERROR, consecutiveFailures = 3, errorAlertSent = true)
        assertEquals("关注异常 · 健身回来", BusTrackingNotifications.ongoingTitle(error))
        assertEquals("连续 3 次查询失败，仍在每3分重试", BusTrackingNotifications.ongoingText(error))
        assertEquals(BusTrackingNotifications.ongoingText(error), BusTrackingNotifications.ongoingBigText(error))
        assertFalse(BusTrackingNotifications.ongoingBigText(error).contains("\n"))
        // 未在关注：正文空，展开态 = 参数（无前导换行）
        assertEquals("", BusTrackingNotifications.ongoingText(TrackingState()))
        assertEquals("3–8 分提醒 · 每 1 分查询", BusTrackingNotifications.ongoingBigText(TrackingState()))
        assertFalse(BusTrackingNotifications.ongoingBigText(TrackingState()).startsWith("\n"))
    }

    @Test
    fun `ongoingWhen 取最近一轮轮询时刻 尚未查询过为 null`() {
        val active = TrackingState(phase = TrackingPhase.TRACKING, tripId = "am", tripName = "上班", polledAt = 1_700_000_000_000L)
        assertEquals(1_700_000_000_000L, BusTrackingNotifications.ongoingWhen(active)!!)
        assertNull(BusTrackingNotifications.ongoingWhen(active.copy(polledAt = 0L)))
        assertNull(BusTrackingNotifications.ongoingWhen(active.copy(polledAt = -1L)))
        assertNull(BusTrackingNotifications.ongoingWhen(TrackingState()))
    }

    private class Recorder : BusTrackingListener {
        val changed = ArrayList<TrackingState>()
        val arrivals = ArrayList<Pair<TrackingState, List<TrackingHit>>>()
        val errors = ArrayList<TrackingState>()
        var errorCleared = 0
        val stopped = ArrayList<Pair<TrackingState, String>>()

        override fun onStateChanged(state: TrackingState) {
            changed += state
        }

        override fun onArrival(state: TrackingState, hits: List<TrackingHit>) {
            arrivals += state to hits
        }

        override fun onError(state: TrackingState) {
            errors += state
        }

        override fun onErrorCleared() {
            errorCleared++
        }

        override fun onStopped(last: TrackingState, reason: String) {
            stopped += last to reason
        }
    }

    /** 控制器 + 记录型监听；[now] 跟随虚拟时钟，起点 [BASE]。 */
    private class Harness(private val scope: TestScope) {
        var trips: List<TripConfig>? = listOf(am, pm)
        var readTripsOverride: (suspend () -> List<TripConfig>?)? = null
        var answer: suspend (BusLineCfg) -> Result<LineRealtime> = { ok(600) }
        val calls = ArrayList<BusLineCfg>()
        val callTimes = ArrayList<Long>()
        val rec = Recorder()
        val controller = BusTrackingController(
            scope = scope,
            queryBusLine = { cfg ->
                calls += cfg
                callTimes += scope.testScheduler.currentTime
                answer(cfg).getOrThrow()
            },
            readTrips = { readTripsOverride?.invoke() ?: trips },
            listener = rec,
            now = { BASE + scope.testScheduler.currentTime },
        )

        fun at(minutes: Long): Long = BASE + minutes * 60_000L

        fun updateNow(prefs: BusTrackingPrefs) {
            scope.launch(start = CoroutineStart.UNDISPATCHED) { controller.updatePrefs(prefs) }
        }
    }

    /** 与 [Harness] 相同，但静默收尾通知交给 [deliver]（可挂起 / 抛错），用来验证投递与会话结束的先后。 */
    private class SilentEndHarness(scope: TestScope, deliver: suspend (TrackingState) -> Unit) {
        var answer: suspend (BusLineCfg) -> Result<LineRealtime> = { ok(600) }
        val rec = Recorder()
        val controller = BusTrackingController(
            scope = scope,
            queryBusLine = { answer(it).getOrThrow() },
            readTrips = { listOf(am, pm) },
            notifier = object : BusTrackingNotifier {
                override suspend fun onStateChanged(state: TrackingState): NotifyResult {
                    rec.onStateChanged(state)
                    return NotifyResult.Submitted
                }

                override suspend fun onArrival(state: TrackingState, hits: List<TrackingHit>): NotifyResult {
                    rec.onArrival(state, hits)
                    return NotifyResult.Submitted
                }

                override suspend fun onError(state: TrackingState): NotifyResult {
                    rec.onError(state)
                    return NotifyResult.Submitted
                }

                override suspend fun onErrorCleared() = rec.onErrorCleared()
                override suspend fun onStopped(last: TrackingState, reason: String) = rec.onStopped(last, reason)
                override suspend fun onEndedSilently(state: TrackingState) = deliver(state)
            },
            now = { BASE + scope.testScheduler.currentTime },
        )
    }

    private companion object {
        val BASE = 1_700_000_000_000L

        fun line(name: String, id: String) = TripLine(
            name = name, lineId = id, targetOrder = 5, direction = "1", fromStation = "测试站",
            stationId = "020-90001", lat = 23.0, lng = 113.0,
        )

        /** 两条线（-1 方向）；revision = 0。 */
        val am = TripConfig(
            "am", "上班", 7, 20, listOf(line("B8", "020-00001-1"), line("183路", "020-00002-1")),
            stationLabel = "测试站A",
        )

        /** 一条线（-0 方向）；revision = 0。 */
        val pm = TripConfig("pm", "下班", 17, 30, listOf(line("B8", "020-00001-0")), stationLabel = "测试站B")

        fun rt(vararg travelTimes: Int) = LineRealtime(
            lineId = "L", lineName = "n", direction = 0, endStationName = "e", targetOrder = 1, realData = true,
            etas = travelTimes.map { BusEta(it, 0L, null) },
        )

        fun ok(vararg travelTimes: Int): Result<LineRealtime> = Result.success(rt(*travelTimes))

        fun fail(): Result<LineRealtime> = Result.failure(IOException("network down"))

        /** 带车辆标识的结果：`busId to travelTime`（每辆距站 2 站）；[passed] 为上游给出的已过站车辆。 */
        fun busOk(vararg buses: Pair<String, Int>, passed: List<String> = emptyList()): Result<LineRealtime> = Result.success(
            LineRealtime(
                lineId = "L", lineName = "n", direction = 0, endStationName = "e", targetOrder = 1, realData = true,
                etas = buses.map { (id, t) -> BusEta(t, 0L, null, busId = id, stopsAway = 2) },
                passedBuses = passed,
            ),
        )
    }
}
